package com.jane.assistant.wakeword

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer

/**
 * Wraps the official OpenWakeWord `embedding_model.onnx` (Google
 * speech_embedding CNN). It maps a 76-frame × 32-mel spectrogram patch to a
 * single 96-dim audio embedding.
 *
 * Model contract (verified from the graph):
 *  - input:  [1, 76, 32, 1]  float32 mel spectrogram patch.
 *  - output: [1, 1, 1, 96]   (squeezed to [96]) embedding.
 *
 * These 96-dim embeddings are what the wake-word classifier consumes.
 */
class EmbeddingModel private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
) {
    private val inputName: String = session.inputNames.first()
    private val outputName: String = session.outputNames.first()

    /**
     * Computes one embedding from a [76 × 32] mel patch laid out row-major in
     * [melPatch] (76 * 32 floats). Returns the 96-dim embedding.
     */
    fun predict(melPatch: FloatArray): FloatArray {
        require(melPatch.size == WINDOW_FRAMES * MelspectrogramModel.MEL_BINS) {
            "Embedding input must be ${WINDOW_FRAMES}*${MelspectrogramModel.MEL_BINS} floats, got ${melPatch.size}"
        }
        val inputShape = longArrayOf(1, WINDOW_FRAMES.toLong(), MelspectrogramModel.MEL_BINS.toLong(), 1)
        val inputTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(melPatch), inputShape)
        val (_, data) = try {
            OnnxTensorReader.runAndRead(session, inputName, outputName, inputTensor)
        } finally {
            inputTensor.close()
        }
        if (data.size != EMBEDDING_DIM) {
            throw IllegalStateException("Unexpected embedding output length ${data.size}, expected $EMBEDDING_DIM")
        }
        return data
    }

    fun close() {
        runCatching { session.close() }
    }

    companion object {
        const val WINDOW_FRAMES = 76
        const val EMBEDDING_DIM = 96

        private const val MODEL_ASSET = "models/embedding_model.onnx"

        fun load(context: Context): EmbeddingModel {
            val bytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
            val env = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions()
            val session = env.createSession(bytes, options)
            return EmbeddingModel(env, session)
        }
    }
}
