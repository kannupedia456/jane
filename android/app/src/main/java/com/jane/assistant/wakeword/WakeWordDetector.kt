package com.jane.assistant.wakeword

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Continuously evaluates microphone audio against the "Hey Jane" model.
 *
 * Pipeline:
 *   PCM → log-mel (96 bins) → sliding window of 16 frames → ONNX classifier
 *   → sigmoid confidence → threshold + consecutive confirmation → [onDetected].
 *
 * The detector is single-threaded: audio arrives on the capture thread, so all
 * state is touched from one thread. [pause]/[resume] are called from the main
 * thread while capture is stopped, which is safe.
 */
class WakeWordDetector(
    private val model: WakeWordModel,
    private val onDetected: () -> Unit,
) {
    private val mel = MelFilterbank(AudioCapture.SAMPLE_RATE, N_FFT, N_MELS)
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private val frameBuffer = FloatArray(N_FFT)
    private var frameFill = 0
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
        frameFill = 0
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
        frameFill = 0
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
        for (s in samples) {
            frameBuffer[frameFill++] = s
            if (frameFill == N_FFT) {
                frameFill = 0
                val magnitude = RealFft.magnitudeSpectrum(frameBuffer)
                pendingFrames.addLast(mel.frameFeatures(magnitude))
                if (pendingFrames.size > WakeWordModel.FRAMES) {
                    pendingFrames.removeFirst()
                }
                if (pendingFrames.size == WakeWordModel.FRAMES) {
                    evaluate()
                }
            }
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

        val confidence = model.predict(features)
        if (confidence >= threshold) {
            consecutiveHit++
            if (consecutiveHit >= CONFIRMATION_HITS) {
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
        const val N_FFT = 512
        const val N_MELS = 96
        const val DEFAULT_THRESHOLD = 0.5f

        /** Consecutive above-threshold frames required before firing. */
        const val CONFIRMATION_HITS = 2

        /** Debounce after a detection so one utterance fires once. */
        const val COOLDOWN_MS = 3000L
    }
}
