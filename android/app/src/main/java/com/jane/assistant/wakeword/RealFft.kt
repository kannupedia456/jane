package com.jane.assistant.wakeword

/**
 * Iterative radix-2 Cooley-Tukey FFT over real-input frames.
 *
 * Only used to produce the magnitude spectrum for the mel filterbank; kept
 * dependency-free so the wake-word pipeline needs no extra native libraries.
 */
internal object RealFft {

    /**
     * In-place complex FFT. [re] and [im] must be equal length and a power of
     * two. On return they hold the complex spectrum.
     */
    fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        require(n > 0 && (n and (n - 1)) == 0) { "FFT size must be a power of two" }

        // Bit-reversal permutation.
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }

        var len = 2
        while (len <= n) {
            val angle = -2.0 * Math.PI / len
            val wRe = Math.cos(angle).toFloat()
            val wIm = Math.sin(angle).toFloat()
            var i = 0
            while (i < n) {
                var curRe = 1f
                var curIm = 0f
                for (k in 0 until len / 2) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + len / 2] * curRe - im[i + k + len / 2] * curIm
                    val vIm = re[i + k + len / 2] * curIm + im[i + k + len / 2] * curRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + len / 2] = uRe - vRe
                    im[i + k + len / 2] = uIm - vIm
                    val nextRe = curRe * wRe - curIm * wIm
                    val nextIm = curRe * wIm + curIm * wRe
                    curRe = nextRe
                    curIm = nextIm
                }
                i += len
            }
            len = len shl 1
        }
    }

    /**
     * Magnitude spectrum of a real frame: [n/2 + 1] bins (DC .. Nyquist).
     */
    fun magnitudeSpectrum(frame: FloatArray): FloatArray {
        val n = frame.size
        val re = frame.copyOf()
        val im = FloatArray(n)
        fft(re, im)
        val half = n / 2
        val mag = FloatArray(half + 1)
        for (i in 0..half) {
            mag[i] = Math.sqrt((re[i] * re[i] + im[i] * im[i]).toDouble()).toFloat()
        }
        return mag
    }
}
