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
)

/**
 * Continuously evaluates microphone audio against the "Hey Nova" model.
 *
 * Pipeline:
 *   PCM → log-mel (96 bins) → sliding window of 16 frames → ONNX classifier
 *   → sigmoid confidence → threshold + consecutive confirmation → [onDetected].
 *
 * The detector is single-threaded: audio arrives on the capture thread, so all
 * state is touched from one thread. [pause]/[resume] are called from the main
 * thread while capture is stopped, which is safe.
 *
 * Temporal window: 16 frames × HOP_SAMPLES (64 ms) ≈ 1.02 s, so a full
 * "Hey Nova" utterance fits inside a single window. Frames overlap 50%
 * (N_FFT = 2 × HOP_SAMPLES).
 */
class WakeWordDetector(
    private val model: WakeWordModel,
    private val onDetected: () -> Unit,
    private val onConfidence: (ConfidenceSample) -> Unit = {},
    private val onAudioRms: (Float) -> Unit = {},
) {
    private val mel = MelFilterbank(AudioCapture.SAMPLE_RATE, N_FFT, N_MELS)
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** Ring buffer of the last N_FFT samples (chronological order via writeIdx). */
    private val ring = FloatArray(N_FFT)
    private var writeIdx = 0

    /** Accumulates HOP_SAMPLES before advancing the window by one frame. */
    private val hopBuf = FloatArray(HOP_SAMPLES)
    private var hopCount = 0

    private val pendingFrames = ArrayDeque<FloatArray>()

    private val running = AtomicBoolean(false)
    @Volatile private var paused = false
    @Volatile private var threshold = DEFAULT_THRESHOLD
    private var cooldownUntilMs = 0L
    private var consecutiveHit = 0

    private val audio = AudioCapture { samples -> onSamples(samples) }

    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return true
        paused = false
        hopCount = 0
        writeIdx = 0
        ring.fill(0f)
        pendingFrames.clear()
        consecutiveHit = 0
        val started = audio.start()
        if (!started) running.set(false)
        return started
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        audio.stop()
        pendingFrames.clear()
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
        hopCount = 0
        writeIdx = 0
        ring.fill(0f)
        pendingFrames.clear()
        if (running.get()) {
            audio.start()
        }
    }

    fun setThreshold(value: Float) {
        threshold = value.coerceIn(0f, 1f)
    }

    /** Release the model and stop capture. Called once when the service dies. */
    fun close() {
        stop()
        model.close()
    }

    private fun onSamples(samples: FloatArray) {
        if (!running.get() || paused) return
        if (samples.isNotEmpty()) {
            var sumSquares = 0.0
            for (sample in samples) sumSquares += sample.toDouble() * sample
            onAudioRms(kotlin.math.sqrt(sumSquares / samples.size).toFloat())
        }
        for (s in samples) {
            hopBuf[hopCount++] = s
            if (hopCount == HOP_SAMPLES) {
                hopCount = 0
                advanceWindow()
            }
        }
    }

    private fun advanceWindow() {
        // Write HOP_SAMPLES new samples into the ring buffer.
        for (i in 0 until HOP_SAMPLES) {
            ring[writeIdx] = hopBuf[i]
            writeIdx = (writeIdx + 1) % N_FFT
        }

        // Snapshot the last N_FFT samples in chronological order.
        val win = FloatArray(N_FFT)
        for (i in 0 until N_FFT) {
            win[i] = ring[(writeIdx + i) % N_FFT]
        }

        val magnitude = RealFft.magnitudeSpectrum(win)
        pendingFrames.addLast(mel.frameFeatures(magnitude))
        if (pendingFrames.size > WakeWordModel.FRAMES) {
            pendingFrames.removeFirst()
        }
        if (pendingFrames.size == WakeWordModel.FRAMES) {
            evaluate()
        }
    }

    private fun evaluate() {
        val now = System.currentTimeMillis()
        if (now < cooldownUntilMs) return

        val features = FloatArray(WakeWordModel.FRAMES * WakeWordModel.FEATURES)
        var idx = 0
        for (frame in pendingFrames) {
            System.arraycopy(frame, 0, features, idx, frame.size)
            idx += frame.size
        }

        val confidence = try {
            model.predict(features)
        } catch (e: Exception) {
            Log.e(TAG, "Inference failed: ${e.message}")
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
        onConfidence(ConfidenceSample(confidence, fMean, fMin, fMax, 0f, null))

        // Diagnostics: log any non-trivial confidence so we can see whether the
        // model is producing any signal at all for the user's voice.
        if (confidence >= LOG_FLOOR) {
            Log.d(TAG, "Hey Nova confidence=$confidence (threshold=$threshold)")
        }

        if (confidence >= threshold) {
            consecutiveHit++
            if (consecutiveHit >= CONFIRMATION_HITS) {
                Log.i(TAG, "Wake word confirmed (confidence=$confidence)")
                consecutiveHit = 0
                paused = true
                cooldownUntilMs = now + COOLDOWN_MS
                // Release the microphone on the main thread (we are on the audio
                // thread; stopping AudioRecord here would deadlock on join) so the
                // SpeechRecognizer owns the mic during the session.
                mainHandler.post { audio.stop() }
                onDetected()
            }
        } else {
            consecutiveHit = 0
        }
    }

    companion object {
        private const val TAG = "JaneWakeWord"

        /** 128 ms FFT window. */
        const val N_FFT = 2048

        /** 64 ms frame stride → 16 frames ≈ 1.02 s total window. */
        const val HOP_SAMPLES = 1024

        const val N_MELS = 96
        const val DEFAULT_THRESHOLD = 0.5f

        /** Consecutive above-threshold frames required before firing. */
        const val CONFIRMATION_HITS = 2

        /** Debounce after a detection so one utterance fires once. */
        const val COOLDOWN_MS = 3000L

        /** Log confidences at/above this value (diagnostics). */
        private const val LOG_FLOOR = 0.15f
    }
}
