package com.jane.assistant.wakeword

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession

/**
 * Shared helpers for reading ONNX Runtime tensor outputs into flat Kotlin
 * arrays, so the three wake-word models (melspectrogram, embedding, classifier)
 * don't duplicate the buffer-reading boilerplate.
 */
object OnnxTensorReader {

    /** Reads the single tensor output of [result] as (shape, flat floats). */
    fun readFloatTensor(result: OrtSession.Result, outputName: String): Pair<LongArray, FloatArray> {
        val value = result.get(outputName)
            ?: throw IllegalStateException("Model output '$outputName' not found in result")
        val tensor = value as? OnnxTensor
            ?: throw IllegalStateException("Model output '$outputName' is not a tensor (${value.javaClass.simpleName})")
        val shape = tensor.info.shape
        val fb = tensor.floatBuffer
        if (fb.remaining() == 0) {
            throw IllegalStateException("Model output buffer is empty")
        }
        val floats = FloatArray(fb.remaining())
        fb.get(floats)
        return shape to floats
    }

    /** Runs [session] with [inputTensor] and reads the named output tensor. */
    fun runAndRead(
        session: OrtSession,
        inputName: String,
        outputName: String,
        inputTensor: OnnxTensor,
    ): Pair<LongArray, FloatArray> {
        val result = session.run(mapOf(inputName to inputTensor))
        return try {
            readFloatTensor(result, outputName)
        } finally {
            result.close()
        }
    }
}
