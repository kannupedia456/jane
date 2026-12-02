package com.jane.assistant.wakeword

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer

/**
 * Loads the "Hey Jane" ONNX classifier and runs inference.
 *
 * Model contract (verified from the graph):
 *  - input:  [1, 16, 96]  (batch, frames, features) — 16 log-mel frames of
 *            96 bins each.
 *  - output: [1, 1]        sigmoid confidence in [0, 1].
 *
 * The model is a small MLP (Gemm + LayerNorm + ReLU + Sigmoid) with no hidden
 * state, so inference is stateless and cheap enough to run per frame.
 */
class WakeWordModel private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
) {
    private val inputName: String = session.inputNames.first()
    private val outputName: String = session.outputNames.first()

    /** Runs one forward pass. [features] must contain FRAMES * FEATURES floats. */
    fun predict(features: FloatArray): Float {
        val inputShape = longArrayOf(1, FRAMES.toLong(), FEATURES.toLong())
        val inputTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(features), inputShape)
        return try {
            val result = session.run(mapOf(inputName to inputTensor))
            try {
                val value = result.get(outputName) as? OnnxTensor ?: return 0f
                val fb = value.floatBuffer
                if (fb.remaining() > 0) fb.get() else 0f
            } finally {
                result.close()
            }
        } finally {
            inputTensor.close()
        }
    }

    fun close() {
        runCatching { session.close() }
    }

    companion object {
        const val FRAMES = 16
        const val FEATURES = 96

        private const val MODEL_ASSET = "models/hey_jane.onnx"

        fun load(context: Context): WakeWordModel {
            val bytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
            val env = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions()
            val session = env.createSession(bytes, options)
            return WakeWordModel(env, session)
        }
    }
}
