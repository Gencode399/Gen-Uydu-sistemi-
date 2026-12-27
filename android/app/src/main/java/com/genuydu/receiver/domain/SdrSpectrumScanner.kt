package com.genuydu.receiver.domain

import java.io.InputStream
import kotlin.math.log10
import kotlin.math.max

/**
 * SDR spektrum tarayici (transponder bulucu) — tools/iqscan.py'nin Kotlin karsiligi.
 *
 * Mantik (Welch yontemi):
 *  1) IQ ornekleri 4096'lik cerceveler, Hann penceresi
 *  2) Her cercevenin FFT gucu ortalanir -> ortalama spektrum (PSD)
 *  3) Gurultu tabani = medyan; esik = taban + 6 dB
 *  4) Esigi asan araliklar tasiyici: merkez = agirlikli merkez (centroid),
 *     bant genisligi aralik genisligi, SNR = tepe/taban
 *
 * Gercek hatta bu blok, LNB IF ciktisini (950-2150 MHz) SDR ile ornekleyip
 * "hangi frekansta transponder var" sorusunu yanitlar (sinyal bulma adimi).
 * DVB-S2 demodulasyonu (LDPC cozme) sonraki asamadaki ayri modul isidir.
 */
object SdrSpectrumScanner {

    const val FRAME = 4096
    const val HOP = 2048
    private const val THRESHOLD_DB = 6.0
    private const val MIN_WIDTH_BINS = 3
    private const val MERGE_GAP_BINS = 2

    data class DetectedCarrier(
        /** Bant merkezine gore ofset (Hz; 0 = ornekleme araliginin merkezi) */
        val centerOffsetHz: Double,
        /** Tahmini dolu bant genisligi (Hz) */
        val bandwidthHz: Double,
        /** Tepe/gurultu-taban orani (dB) */
        val snrDb: Double
    )

    /** Interleaved int16 IQ akisini Float ciftlerine cevirir. */
    fun readIqInt16(input: InputStream, maxBytes: Int = 64 * 1024 * 1024): Pair<FloatArray, FloatArray> {
        val bytes = input.readBytes()
        val usable = minOf(bytes.size, maxBytes)
        val n = usable / 4 // I(2) + Q(2)
        val re = FloatArray(n)
        val im = FloatArray(n)
        for (i in 0 until n) {
            val o = i * 4
            val iv = (bytes[o].toInt() and 0xFF) or (bytes[o + 1].toInt() shl 8)
            val qv = (bytes[o + 2].toInt() and 0xFF) or (bytes[o + 3].toInt() shl 8)
            val iShort = if (iv >= 32768) iv - 65536 else iv
            val qShort = if (qv >= 32768) qv - 65536 else qv
            re[i] = iShort / 32768f
            im[i] = qShort / 32768f
        }
        return re to im
    }

    /** Kompleks IQ dizilerinden ortalanmis guc spektrumu (fftshift'li). */
    fun welchPsd(re: FloatArray, im: FloatArray): DoubleArray {
        val n = FRAME
        val hann = DoubleArray(n) { k ->
            0.5 * (1.0 - kotlin.math.cos(2.0 * Math.PI * k / (n - 1)))
        }
        val acc = DoubleArray(n)
        var frames = 0
        var start = 0
        while (start + n <= re.size) {
            val segRe = DoubleArray(n)
            val segIm = DoubleArray(n)
            for (k in 0 until n) {
                segRe[k] = re[start + k].toDouble() * hann[k]
                segIm[k] = im[start + k].toDouble() * hann[k]
            }
            val (fre, fim) = Fft.fft(segRe, segIm)
            for (k in 0 until n) acc[k] += fre[k] * fre[k] + fim[k] * fim[k]
            frames++
            start += HOP
        }
        if (frames == 0) return acc
        // fftshift: negatif frekans yarisi basa
        val half = n / 2
        val out = DoubleArray(n)
        for (k in 0 until n) {
            out[k] = acc[(k + half) % n] / frames
        }
        return out
    }

    fun detectCarriers(psd: DoubleArray, fsHz: Double): List<DetectedCarrier> {
        val n = psd.size
        if (n == 0) return emptyList()
        val sorted = psd.copyOf().sorted()
        val floor = sorted[n / 2]
        if (floor <= 0.0) return emptyList()
        val threshold = floor * 10.0.pow(THRESHOLD_DB / 10.0)
        val mask = BooleanArray(n) { psd[it] > threshold }

        // esigi asan aralıklari bul (MERGE_GAP_BINS kadar boslugu koprule)
        val regions = mutableListOf<Pair<Int, Int>>()
        var i = 0
        while (i < n) {
            if (!mask[i]) {
                i++
                continue
            }
            var last = i
            var gap = 0
            var j = i
            while (j + 1 < n) {
                if (mask[j + 1]) {
                    last = j + 1
                    gap = 0
                } else {
                    gap++
                    if (gap > MERGE_GAP_BINS) break
                }
                j++
            }
            regions.add(i to last)
            i = last + 1
        }

        val binHz = fsHz / n
        val out = mutableListOf<DetectedCarrier>()
        for ((a, b) in regions) {
            val widthBins = b - a + 1
            if (widthBins < MIN_WIDTH_BINS) continue
            var wSum = 0.0
            var weighted = 0.0
            var peak = 0.0
            for (k in a..b) {
                val w = max(psd[k] - floor, 0.0)
                wSum += w
                weighted += k * w
                if (psd[k] > peak) peak = psd[k]
            }
            if (wSum <= 0.0) continue
            val centroidBin = weighted / wSum
            out += DetectedCarrier(
                centerOffsetHz = (centroidBin - n / 2.0) * binHz,
                bandwidthHz = widthBins * binHz,
                snrDb = 10.0 * log10(peak / floor)
            )
        }
        out.sortBy { it.centerOffsetHz }
        return out
    }

    fun scan(re: FloatArray, im: FloatArray, fsHz: Double): List<DetectedCarrier> =
        detectCarriers(welchPsd(re, im), fsHz)

    private fun Double.pow(p: Double): Double = Math.pow(this, p)
}
