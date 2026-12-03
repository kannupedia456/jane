package com.jane.assistant.wakeword

import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/** A single inference result plus the feature statistics that produced it. */
data class ConfidenceSample(
    val confidence: Float,
    val featureMean: Float,
    val featureMin: Float,
    val featureMax: Float,
    val featureStd: Float,
    val error: String?,
    val melMean: Float = 0f,
    val melMin: Float = 0f,
    val melMax: Float = 0f,
    val embMean: Float = 0f,
    val embMin: Float = 0f,
    val embMax: Float = 0f,
)

/**
 * Continuously evaluates microphone audio against the "Hey Nova" wake-word
 * model, using the complete OpenWakeWord feature pipeline:
 *
 *   PCM 16 kHz int16
 *     → melspectrogram model (STFT kernel=512, stride=160, 32 mels,
 *       transform spec/10+2)
 *     → embedding model (Google speech_embedding CNN): 76-frame mel window
 *       → 96-dim embedding
 *     → stream of embeddings (one per 80 ms chunk)
 *     → last 16 embeddings [1,16,96] → classifier → sigmoid confidence
 *     → threshold + consecutive confirmation → [onDetected].
 *
 * This mirrors the reference streaming state machine in openwakeword/utils.py
 * (`_streaming_features`): raw samples are accumulated in 1280-sample (80 ms)
 * chunks with a 480-sample overlap before mel computation, and one embedding is
 * produced per chunk from the trailing 76-frame mel window.
 *
 * The detector is single-threaded: audio arrives on the capture thread, so all
 * state is touched from one thread. [pause]/[resume] are called from the main
 * thread while capture is stopped, which is safe.
 */
class WakeWordDetector(
    private val melModel: MelspectrogramModel,
    private val embeddingModel: EmbeddingModel,
    private val classifier: WakeWordModel,
    private val onDetected: () -> Unit,
    private val onConfidence: (ConfidenceSample) -> Unit = {},
    private val onAudioRms: (Float) -> Unit = {},
) {
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    // --- Reference streaming state ---
    private val rawSamples = ArrayList<Short>()
    private var accumulatedSamples = 0
    private var remainder = shortArrayOf()
    private val melBuffer = ArrayList<FloatArray>()
    private val featureBuffer = ArrayList<FloatArray>()

    private val running = AtomicBoolean(false)
    @Volatile private var paused = false
    @Volatile private var threshold = DEFAULT_THRESHOLD
    private var cooldownUntilMs = 0L
    private var consecutiveHit = 0

    private val audio = AudioCapture { samples -> onSamples(samples) }

    init {
        // Warmup: the reference initializes the mel buffer to 76 frames of ones
        // so the first real window has enough context.
        repeat(EmbeddingModel.WINDOW_FRAMES) {
            melBuffer.add(FloatArray(MelspectrogramModel.MEL_BINS) { 1f })
        }
    }

    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return true
        paused = false
        resetBuffers()
        consecutiveHit = 0
        val started = audio.start()
        if (!started) running.set(false)
        return started
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        audio.stop()
    }

    /** Pause detection and release the microphone (e.g. during a speech session). */
    fun pause() {
        paused = true
        audio.stop()
    }

    /** Restart detection after [pause] / cooldown. */
    fun resume() {
        paused = false
        consecutiveHit = 0
        resetBuffers()
        if (running.get()) {
            audio.start()
        }
    }

    fun setThreshold(value: Float) {
        threshold = value.coerceIn(0f, 1f)
    }

    /** Release the models and stop capture. Called once when the service dies. */
    fun close() {
        stop()
        melModel.close()
        embeddingModel.close()
        classifier.close()
    }

    private fun resetBuffers() {
        rawSamples.clear()
        accumulatedSamples = 0
        remainder = shortArrayOf()
        melBuffer.clear()
        featureBuffer.clear()
        repeat(EmbeddingModel.WINDOW_FRAMES) {
            melBuffer.add(FloatArray(MelspectrogramModel.MEL_BINS) { 1f })
        }
    }

    private fun addRaw(samples: ShortArray) {
        for (s in samples) rawSamples.add(s)
    }

    /**
     * After a batch is processed, keep only the trailing 480-sample overlap.
     * This is exactly the window the next batch's mel computation needs, so we
     * never silently truncate audio required for inference while still bounding
     * memory (matches the reference, which reads raw_data_buffer[-n-480:]).
     */
    private fun trimRawToOverlap() {
        if (rawSamples.size > MEL_OVERLAP_SAMPLES) {
            val excess = rawSamples.size - MEL_OVERLAP_SAMPLES
            rawSamples.subList(0, excess).clear()
        }
    }

    private fun lastRawSamples(n: Int): FloatArray {
        // In steady state the raw buffer always holds at least n samples (the
        // retained 480 overlap + accumulated chunks). Only the very first batch
        // can be short because there is no prior audio yet — that is expected
        // warmup, not truncation. Anything else is a bug worth surfacing.
        val avail = minOf(n, rawSamples.size)
        if (avail < n && accumulatedSamples > 0) {
            Log.w(TAG, "Raw buffer short: have ${rawSamples.size}, need $n")
        }
        val start = rawSamples.size - avail
        val out = FloatArray(avail)
        for (i in 0 until avail) {
            out[i] = rawSamples[start + i].toFloat()
        }
        return out
    }

    private fun onSamples(samples: ShortArray) {
        if (!running.get() || paused) return
        try {
            if (samples.isNotEmpty()) {
                var sumSquares = 0.0
                for (s in samples) {
                    val norm = s.toDouble() / 32768.0
                    sumSquares += norm * norm
                }
                onAudioRms(kotlin.math.sqrt(sumSquares / samples.size).toFloat())
            }
            stream(samples)
        } catch (e: Exception) {
            // Keep the audio thread alive: an unexpected processing error must
            // not crash the process. The next chunk will continue normally.
            Log.e(TAG, "Processing error: ${e.message}")
        }
    }

    /**
     * The reference `_streaming_features`: chunk raw audio into 1280-sample
     * (80 ms) blocks, compute mel spectrograms, then embeddings.
     */
    private fun stream(x: ShortArray) {
        var combined = x
        if (remainder.isNotEmpty()) {
            combined = ShortArray(remainder.size + x.size) { i ->
                if (i < remainder.size) remainder[i] else x[i - remainder.size]
            }
            remainder = shortArrayOf()
        }

        val total = accumulatedSamples + combined.size
        if (total >= CHUNK_SAMPLES) {
            val rem = total % CHUNK_SAMPLES
            if (rem != 0) {
                val evenLen = combined.size - rem
                addRaw(combined.copyOf(evenLen))
                accumulatedSamples += evenLen
                remainder = combined.copyOfRange(evenLen, combined.size)
            } else {
                addRaw(combined)
                accumulatedSamples += combined.size
            }
        } else {
            addRaw(combined)
            accumulatedSamples += combined.size
        }

        if (accumulatedSamples >= CHUNK_SAMPLES && accumulatedSamples % CHUNK_SAMPLES == 0) {
            computeMelspectrogram(accumulatedSamples)

            val numChunks = accumulatedSamples / CHUNK_SAMPLES
            var i = numChunks - 1
            while (i >= 0) {
                val endOffset = MEL_FRAMES_PER_CHUNK * i
                val start = melBuffer.size - EmbeddingModel.WINDOW_FRAMES - endOffset
                val end = melBuffer.size - endOffset
                if (start >= 0 && end - start == EmbeddingModel.WINDOW_FRAMES) {
                    val patch = FloatArray(EmbeddingModel.WINDOW_FRAMES * MelspectrogramModel.MEL_BINS)
                    var p = 0
                    for (fr in start until end) {
                        val frame = melBuffer[fr]
                        System.arraycopy(frame, 0, patch, p, frame.size)
                        p += frame.size
                    }
                    val emb = try {
                        embeddingModel.predict(patch)
                    } catch (e: Exception) {
                        Log.e(TAG, "Embedding inference failed: ${e.message}")
                        onConfidence(ConfidenceSample(Float.NaN, 0f, 0f, 0f, 0f, e.message))
                        return
                    }
                    featureBuffer.add(emb)
                }
                i--
            }
            accumulatedSamples = 0
            // Retain only the 480-sample overlap needed for the next mel window.
            trimRawToOverlap()
        }

        if (featureBuffer.size > FEATURE_BUFFER_MAX) {
            val excess = featureBuffer.size - FEATURE_BUFFER_MAX
            featureBuffer.subList(0, excess).clear()
        }

        if (featureBuffer.size >= WakeWordModel.FRAMES) {
            evaluate()
        }
    }

    private fun computeMelspectrogram(nSamples: Int) {
        val need = nSamples + MEL_OVERLAP_SAMPLES
        val samples = lastRawSamples(need)
        val frames = try {
            melModel.predict(samples)
        } catch (e: Exception) {
            Log.e(TAG, "Melspectrogram inference failed: ${e.message}")
            onConfidence(ConfidenceSample(Float.NaN, 0f, 0f, 0f, 0f, e.message))
            return
        }
        for (f in frames) melBuffer.add(f)
        if (melBuffer.size > MEL_BUFFER_MAX) {
            val excess = melBuffer.size - MEL_BUFFER_MAX
            melBuffer.subList(0, excess).clear()
        }
    }

    private fun evaluate() {
        val now = System.currentTimeMillis()
        if (now < cooldownUntilMs) return

        val features = FloatArray(WakeWordModel.FRAMES * WakeWordModel.FEATURES)
        val start = featureBuffer.size - WakeWordModel.FRAMES
        var idx = 0
        for (i in start until featureBuffer.size) {
            val emb = featureBuffer[i]
            System.arraycopy(emb, 0, features, idx, emb.size)
            idx += emb.size
        }

        val confidence = try {
            classifier.predict(features)
        } catch (e: Exception) {
            Log.e(TAG, "Classifier inference failed: ${e.message}")
            onConfidence(ConfidenceSample(Float.NaN, 0f, 0f, 0f, 0f, e.message))
            return
        }

        var fMean = 0f
        var fMin = Float.MAX_VALUE
        var fMax = -Float.MAX_VALUE
        for (f in features) {
            fMean += f
            if (f < fMin) fMin = f
            if (f > fMax) fMax = f
        }
        fMean /= features.size

        var mMean = 0f
        var mMin = Float.MAX_VALUE
        var mMax = -Float.MAX_VALUE
        var melCount = 0
        for (fr in melBuffer) {
            for (v in fr) {
                mMean += v
                if (v < mMin) mMin = v
                if (v > mMax) mMax = v
                melCount++
            }
        }
        if (melCount > 0) mMean /= melCount

        var eMean = 0f
        var eMin = Float.MAX_VALUE
        var eMax = -Float.MAX_VALUE
        var embCount = 0
        for (emb in featureBuffer) {
            for (v in emb) {
                eMean += v
                if (v < eMin) eMin = v
                if (v > eMax) eMax = v
                embCount++
            }
        }
        if (embCount > 0) eMean /= embCount

        onConfidence(ConfidenceSample(confidence, fMean, fMin, fMax, 0f, null, mMean, mMin, mMax, eMean, eMin, eMax))

        if (confidence >= LOG_FLOOR) {
            Log.d(TAG, "Hey Nova confidence=$confidence (threshold=$threshold) mel=[$mMean,$mMin,$mMax] emb=[$eMean,$eMin,$eMax]")
        }

        if (confidence >= threshold) {
            consecutiveHit++
            if (consecutiveHit >= CONFIRMATION_HITS) {
                Log.i(TAG, "Wake word confirmed (confidence=$confidence)")
                consecutiveHit = 0
                paused = true
                cooldownUntilMs = now + COOLDOWN_MS
                // Release the microphone on the main thread (we are on the audio
                // thread; stopping AudioRecord here would deadlock on join).
                mainHandler.post { audio.stop() }
                onDetected()
            }
        } else {
            consecutiveHit = 0
        }
    }

    companion object {
        private const val TAG = "JaneWakeWord"

        /** 80 ms of audio @ 16 kHz. */
        const val CHUNK_SAMPLES = 1280

        /** 160 * 3 samples of overlap before each mel computation. */
        const val MEL_OVERLAP_SAMPLES = 480

        /** Mel frames produced per 1280-sample chunk. */
        const val MEL_FRAMES_PER_CHUNK = 8

        /** Reference mel buffer cap (frames). */
        const val MEL_BUFFER_MAX = 970

        /** Reference embedding buffer cap. */
        const val FEATURE_BUFFER_MAX = 120

        const val DEFAULT_THRESHOLD = 0.5f

        /** Consecutive above-threshold frames required before firing. */
        const val CONFIRMATION_HITS = 2

        /** Debounce after a detection so one utterance fires once. */
        const val COOLDOWN_MS = 3000L

        /** Log confidences at/above this value (diagnostics). */
        private const val LOG_FLOOR = 0.15f
    }
}
