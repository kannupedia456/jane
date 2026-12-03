package com.jane.assistant.wakeword

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer

/**
 * Wraps the official OpenWakeWord `melspectrogram.onnx` model (Google
 * speech_embedding front-end). It turns raw 16 kHz PCM samples into a
 * 32-bin mel spectrogram.
 *
 * Model contract (verified from the graph):
 *  - input:  [1, N]  float32 raw PCM samples (int16 values cast to float32,
 *            unnormalised — e.g. ±32768).
 *  - output: [time, 1, 32]  (squeezed to [time, 32]) log-mel spectrogram.
 *
 * The reference implementation applies an arbitrary transform to bring the
 * ONNX output close to Google's native TensorFlow implementation:
 *      spec = spec / 10 + 2
 */
class MelspectrogramModel private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
) {
    private val inputName: String = session.inputNames.first()
    private val outputName: String = session.outputNames.first()

    /**
     * Computes the mel spectrogram of [samples] (raw int16 values as float32).
     * Returns [frames][MEL_BINS] after applying the `/10 + 2` transform.
     */
    fun predict(samples: FloatArray): Array<FloatArray> {
        if (samples.isEmpty()) return emptyArray()
        val inputShape = longArrayOf(1, samples.size.toLong())
        val inputTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(samples), inputShape)
        val (_, data) = try {
            OnnxTensorReader.runAndRead(session, inputName, outputName, inputTensor)
        } finally {
            inputTensor.close()
        }

        val nFrames = data.size / MEL_BINS
        val out = Array(nFrames) { f ->
            FloatArray(MEL_BINS) { b ->
                data[f * MEL_BINS + b] / 10f + 2f
            }
        }
        return out
    }

    fun close() {
        runCatching { session.close() }
    }

    companion object {
        const val MEL_BINS = 32

        private const val MODEL_ASSET = "models/melspectrogram.onnx"

        fun load(context: Context): MelspectrogramModel {
            val bytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
            val env = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions()
            val session = env.createSession(bytes, options)
            return MelspectrogramModel(env, session)
        }
    }
}
