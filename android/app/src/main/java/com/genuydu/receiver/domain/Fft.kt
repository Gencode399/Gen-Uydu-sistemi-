package com.genuydu.receiver.domain

import kotlin.math.cos
import kotlin.math.sin

/**
 * Yinelemeli radix-2 FFT (Cooley-Tukey). Uzunluk 2'nin kuvveti olmali.
 * Spektrum tarayicinin (SdrSpectrumScanner) kalbi; DSP'nin standart blokudur.
 */
object Fft {

    fun fft(reIn: DoubleArray, imIn: DoubleArray): Pair<DoubleArray, DoubleArray> {
        val n = reIn.size
        require(n == imIn.size && (n and (n - 1)) == 0) { "FFT uzunlugu 2'nin kuvveti olmali" }
        val re = reIn.copyOf()
        val im = imIn.copyOf()

        // bit-reversal permutasyonu
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }

        var len = 2
        while (len <= n) {
            val ang = -2.0 * Math.PI / len
            val wlenRe = cos(ang)
            val wlenIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                val half = len / 2
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                    val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nwRe = wRe * wlenRe - wIm * wlenIm
                    val nwIm = wRe * wlenIm + wIm * wlenRe
                    wRe = nwRe
                    wIm = nwIm
                }
                i += len
            }
            len = len shl 1
        }
        return re to im
    }
}
