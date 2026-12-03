package com.jane.assistant.wakeword

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures 16 kHz mono PCM16 from the microphone on a dedicated background
 * thread and forwards each chunk to [onSamples] as raw int16 shorts.
 *
 * The OpenWakeWord feature pipeline expects int16 PCM (the melspectrogram model
 * consumes the raw int16 values cast to float32, unnormalised), so this class
 * delivers shorts rather than normalized floats.
 *
 * Guarantees a single recording session: [start] is a no-op while running and
 * [stop] fully releases the AudioRecord. The caller is responsible for
 * serializing access (the detector pauses capture during speech sessions).
 */
class AudioCapture(
    private val onSamples: (ShortArray) -> Unit,
) {
    private val running = AtomicBoolean(false)
    private var thread: Thread? = null
    private var record: AudioRecord? = null

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return false

        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL, ENCODING)
        if (minBuf <= 0) {
            running.set(false)
            return false
        }

        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                CHANNEL,
                ENCODING,
                minBuf * 2,
            )
        } catch (e: Exception) {
            running.set(false)
            return false
        }

        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            running.set(false)
            return false
        }

        try {
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("AudioRecord did not enter recording state")
            }
        } catch (_: Exception) {
            running.set(false)
            runCatching { rec.release() }
            return false
        }

        record = rec
        thread = Thread({
            val buf = ShortArray(minBuf * 2)
            while (running.get()) {
                try {
                    val read = rec.read(buf, 0, buf.size)
                    if (read > 0) {
                        onSamples(buf.copyOf(read))
                    }
                } catch (e: Exception) {
                    // Never let an audio/processing error escape this thread:
                    // an uncaught exception on a background thread crashes the
                    // whole process. Log and keep the loop alive.
                    android.util.Log.e("JaneAudioCapture", "Capture loop error: ${e.message}")
                }
            }
        }, "JaneWakeWordAudio").apply { start() }

        return true
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        thread?.join(500)
        thread = null
        record?.let { r ->
            runCatching { r.stop() }
            runCatching { r.release() }
        }
        record = null
    }

    companion object {
        const val SAMPLE_RATE = 16000
        private const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
    }
}
