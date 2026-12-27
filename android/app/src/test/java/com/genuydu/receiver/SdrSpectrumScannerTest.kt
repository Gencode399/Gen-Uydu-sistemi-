package com.genuydu.receiver

import com.genuydu.receiver.domain.SdrSpectrumScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * SDR spektrum tarayici testleri (tools/test_iqscan.py ile ayni senaryo).
 * Sentetik IQ: gurultu + hareketli-ortalama ile daraltilmis, frekans kaydirilmis
 * tasıyicilar. Calistirma: ./gradlew :app:testDebugUnitTest
 */
class SdrSpectrumScannerTest {

    private val fs = 4_800_000.0

    private fun gaussian(rng: Random): Double {
        // Box-Muller
        var u1 = rng.nextDouble()
        if (u1 < 1e-12) u1 = 1e-12
        val u2 = rng.nextDouble()
        return sqrt(-2.0 * kotlin.math.ln(u1)) * cos(2.0 * PI * u2)
    }

    private fun makeIq(
        carriers: List<Pair<Int, Int>>, // (merkezOffsetHz, yaklasikBantHz)
        n: Int = 131072
    ): Pair<FloatArray, FloatArray> {
        val rng = Random(7)
        val re = FloatArray(n)
        val im = FloatArray(n)
        // gurultu tabani
        for (i in 0 until n) {
            re[i] = (gaussian(rng) * 0.06).toFloat()
            im[i] = (gaussian(rng) * 0.06).toFloat()
        }
        for ((offsetHz, bwHz) in carriers) {
            // hareketli ortalama ile bant sinirla, sonra frekansa kaydir
            val len = (fs / bwHz).toInt().coerceAtLeast(1)
            val srcRe = DoubleArray(n) { gaussian(rng) }
            val srcIm = DoubleArray(n) { gaussian(rng) }
            val filtRe = DoubleArray(n)
            val filtIm = DoubleArray(n)
            var accRe = 0.0
            var accIm = 0.0
            for (i in 0 until n) {
                accRe += srcRe[i]
                accIm += srcIm[i]
                if (i >= len) {
                    accRe -= srcRe[i - len]
                    accIm -= srcIm[i - len]
                }
                filtRe[i] = accRe / len
                filtIm[i] = accIm / len
            }
            // olcekle: RMS ~0.30
            var power = 0.0
            for (i in 0 until n) power += filtRe[i] * filtRe[i] + filtIm[i] * filtIm[i]
            val rms = sqrt(power / n)
            val scale = if (rms > 0) 0.30 / rms else 0.0
            for (i in 0 until n) {
                val ph = 2.0 * PI * offsetHz * i / fs
                val c = cos(ph)
                val s = sin(ph)
                val vr = filtRe[i] * scale
                val vi = filtIm[i] * scale
                re[i] += (vr * c - vi * s).toFloat()
                im[i] += (vr * s + vi * c).toFloat()
            }
        }
        return re to im
    }

    @Test
    fun ikiTasiyiciBulunur() {
        val (re, im) = makeIq(listOf(-1_200_000 to 360_000, 900_000 to 480_000))
        val found = SdrSpectrumScanner.scan(re, im, fs)
        assertEquals(2, found.size)
        val c1 = found.minByOrNull { kotlin.math.abs(it.centerOffsetHz - (-1_200_000)) }!!
        val c2 = found.minByOrNull { kotlin.math.abs(it.centerOffsetHz - 900_000) }!!
        assertTrue("merkez sapmasi buyuk: ${c1.centerOffsetHz}", kotlin.math.abs(c1.centerOffsetHz + 1_200_000) < 20_000)
        assertTrue("merkez sapmasi buyuk: ${c2.centerOffsetHz}", kotlin.math.abs(c2.centerOffsetHz - 900_000) < 20_000)
        assertTrue(c1.snrDb > 6.0)
        assertTrue(c2.snrDb > 6.0)
    }

    @Test
    fun safGurultudeTasiyiciYok() {
        val (re, im) = makeIq(emptyList())
        val found = SdrSpectrumScanner.scan(re, im, fs)
        assertTrue(found.isEmpty())
    }
}
