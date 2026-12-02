package com.jane.assistant.wakeword

import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow

/**
 * Log-mel spectrogram feature extraction — the OpenWakeWord-style preprocessor
 * that turns raw PCM frames into the 96-dim feature vectors the "Hey Jane"
 * ONNX classifier expects.
 *
 * The classifier's first layer is a LayerNorm over the 96 features, so the
 * absolute scale of the log-mel values is normalised away upstream; what
 * matters is the relative spectral shape.
 */
class MelFilterbank(
    private val sampleRate: Int,
    private val nFft: Int,
    private val nMels: Int,
    private val fMin: Float = 50f,
    private val fMax: Float = 8000f,
) {
    private val nBins = nFft / 2 + 1
    private val filterbank: Array<FloatArray> = buildFilterbank()

    private fun hzToMel(hz: Float): Float = 2595f * log10(1f + hz / 700f)

    private fun melToHz(mel: Float): Float = 700f * (10f.pow(mel / 2595f) - 1f)

    private fun buildFilterbank(): Array<FloatArray> {
        val melLow = hzToMel(fMin)
        val melHigh = hzToMel(fMax)
        val melPoints = FloatArray(nMels + 2) { i -> melLow + (melHigh - melLow) * i / (nMels + 1) }
        val hzPoints = FloatArray(nMels + 2) { i -> melToHz(melPoints[i]) }
        val binPoints = IntArray(nMels + 2) { i ->
            ((nFft + 1) * hzPoints[i] / sampleRate).toInt().coerceIn(0, nBins - 1)
        }

        val fb = Array(nMels) { FloatArray(nBins) }
        for (m in 1..nMels) {
            val left = binPoints[m - 1]
            val center = binPoints[m]
            val right = binPoints[m + 1]
            // Guard against degenerate filters (adjacent mel points mapping to
            // the same FFT bin at high frequencies), which would divide by zero.
            if (center > left) {
                for (k in left until center) {
                    fb[m - 1][k] = (k - left).toFloat() / (center - left)
                }
            }
            if (right > center) {
                for (k in center..right) {
                    fb[m - 1][k] = (right - k).toFloat() / (right - center)
                }
            }
        }
        return fb
    }

    /** Log-mel feature vector (nMels values) for one frame's magnitude spectrum. */
    fun frameFeatures(magnitude: FloatArray): FloatArray {
        val feats = FloatArray(nMels)
        for (m in 0 until nMels) {
            var sum = 0f
            val row = filterbank[m]
            for (k in 0 until nBins) {
                sum += row[k] * magnitude[k]
            }
            feats[m] = ln(sum + 1e-10f)
        }
        return feats
    }
}
