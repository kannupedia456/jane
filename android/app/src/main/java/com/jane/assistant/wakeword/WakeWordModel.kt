package com.jane.assistant.wakeword

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer

/**
 * Loads the "Hey Nova" ONNX wake-word classifier and runs inference.
 *
 * This is the final stage of the OpenWakeWord pipeline. Its input is a window
 * of audio embeddings produced by the upstream embedding model (Google
 * speech_embedding), NOT raw log-mel features.
 *
 * Model contract (verified from the graph):
 *  - input:  [1, 16, 96]  (batch, frames, features) — 16 × 96-dim embeddings.
 *  - output: [1, 1]        sigmoid confidence in [0, 1].
 *
 * The model is a small MLP (Gemm + LayerNorm + ReLU + Sigmoid) with no hidden
 * state, so inference is stateless and cheap enough to run per chunk.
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
                readOutput(result)
            } finally {
                result.close()
            }
        } finally {
            inputTensor.close()
        }
    }

    /**
     * Reads the single tensor output of the model. Throws a descriptive
     * exception instead of silently returning 0 when the output cannot be
     * read, so a broken inference surface is visible rather than hidden.
     */
    private fun readOutput(result: OrtSession.Result): Float {
        val value = result.get(outputName)
            ?: throw IllegalStateException("Model output '$outputName' not found in result")
        val tensor = value as? OnnxTensor
            ?: throw IllegalStateException("Model output '$outputName' is not a tensor (${value.javaClass.simpleName})")
        val fb = tensor.floatBuffer
        if (fb.remaining() < 1) {
            throw IllegalStateException("Model output buffer is empty")
        }
        val v = fb.get()
        if (v.isNaN() || v.isInfinite()) {
            throw IllegalStateException("Model output is not finite: $v")
        }
        return v
    }

    /**
     * Self-test: feed a known all-zero input and return the raw output.
     * A healthy model returns a small positive value (~0.004 for this
     * architecture); 0.0 or NaN indicates broken inference.
     */
    fun selfTest(): Float = predict(FloatArray(FRAMES * FEATURES))

    fun close() {
        runCatching { session.close() }
    }

    companion object {
        const val FRAMES = 16
        const val FEATURES = 96

        private const val MODEL_ASSET = "models/hey_nova.onnx"

        fun load(context: Context): WakeWordModel {
            val bytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
            val env = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions()
            val session = env.createSession(bytes, options)
            return WakeWordModel(env, session)
        }
    }
}
