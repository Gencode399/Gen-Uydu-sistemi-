package com.genuydu.receiver

import com.genuydu.receiver.domain.dvbs2.BbFrame
import com.genuydu.receiver.domain.dvbs2.Bch
import com.genuydu.receiver.domain.dvbs2.Dvbs2Rx
import com.genuydu.receiver.domain.dvbs2.Dvbs2Tables
import com.genuydu.receiver.domain.dvbs2.Dvbs2Tx
import com.genuydu.receiver.domain.dvbs2.Gf16
import com.genuydu.receiver.domain.dvbs2.LdpcCache
import com.genuydu.receiver.domain.dvbs2.PilotMask
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * DVB-S2 çekirdeği testleri (tools/test_dvbs2.py ile aynı kanıtlar):
 * GF minimal polinomlar, BCH düzeltme, LDPC sendrom+çözme, BBFRAME,
 * pilot haritası ve IQ döngüsü (TX -> IQ -> demodülasyon -> TS birebir).
 */
class Dvbs2Test {

    @Test
    fun gfMinpolyMatchesTables() {
        val gf = Gf16.GF
        for (i in 0 until 12) {
            val mine = gf.minpoly(2 * i + 1)
            assertArrayEquals("M(alpha^${2 * i + 1})", Dvbs2Tables.BCH_MINPOLYS[i], mine)
        }
        // α ilkel eleman: mertebesi 65535
        var x = 1
        var order = 0
        do {
            x = gf.mul(x, 2)
            order++
        } while (x != 1 && order < 70000)
        assertEquals(65535, order)
    }

    @Test
    fun bchRoundtripAndCorrection() {
        val rng = Random(42)
        // t başına bir oran seç
        val cases = listOf(12 to "1/4", 10 to "2/3", 8 to "8/9")
        for ((t, label) in cases) {
            val kbch = Dvbs2Tables.RATES.getValue(label).kbch
            val data = IntArray(kbch) { rng.nextInt(2) }
            val encoded = Bch.encode(data, t)
            assertEquals(kbch + 16 * t, encoded.size)
            for (flips in intArrayOf(0, 1, t)) {
                val rx = encoded.copyOf()
                val pos = (0 until rx.size).shuffled(Random(100 + flips)).take(flips)
                for (p in pos) rx[p] = rx[p] xor 1
                val (decoded, nerr) = Bch.decode(rx, t, kbch)
                assertNotNull("t=$t flips=$flips", decoded)
                assertArrayEquals(data, decoded!!)
                assertEquals(flips, nerr)
            }
        }
    }

    @Test
    fun ldpcSyndromeAndCleanDecode() {
        val rng = Random(7)
        val ldpc = LdpcCache.get("3/4")
        val data = IntArray(ldpc.nbch) { rng.nextInt(2) }
        val cw = ldpc.encode(data)
        assertTrue(ldpc.syndromeZero(cw))

        // Temiz LLR
        val llrClean = DoubleArray(cw.size) { if (cw[it] == 0) 8.0 else -8.0 }
        val decClean = ldpc.decode(llrClean, maxIter = 60)
        assertTrue(decClean.ok)
        assertArrayEquals(cw, decClean.bits)

        // Gürültülü LLR: genlik 1 + %4 işaret çevirme (tohumlu, deterministik)
        val rngN = Random(123)
        val llrNoisy = DoubleArray(cw.size) { i ->
            var v = if (cw[i] == 0) 1.0 else -1.0
            if (rngN.nextDouble() < 0.04) v = -v
            v + rngN.nextGaussian() * 0.25
        }
        val decNoisy = ldpc.decode(llrNoisy, maxIter = 60)
        assertTrue("gürültülü decode başarısız", decNoisy.ok)
        assertArrayEquals(cw, decNoisy.bits)
    }

    @Test
    fun bbframeRoundtrip() {
        val info = Dvbs2Tables.RATES.getValue("3/4")
        val ts = ByteArray(188 * 10) { i ->
            if (i % 188 == 0) 0x47.toByte() else ((i * 31) and 0xFF).toByte()
        }
        val bits = BbFrame.tsToBits(ts, info)
        assertEquals(info.kbch, bits.size)
        // CRC kontrolü: ilk 72 bit üzerinden hesaplanan CRC, 72..80'deki LSB-first diziye eşit
        val crc = BbFrame.crc8Bits(bits)
        for (n in 0 until 8) assertEquals((crc ushr n) and 1, bits[72 + n])
        assertArrayEquals(ts, BbFrame.bitsToTs(bits))
    }

    @Test
    fun pilotMaskShape() {
        val mask = PilotMask.dataMask
        assertEquals(33192, mask.size)
        assertEquals(32400, mask.count { it })
        assertEquals(792, mask.count { !it })
    }

    private fun syntheticTs(bytes: Int): ByteArray {
        val out = ByteArray(bytes)
        for (i in out.indices) {
            out[i] = if (i % 188 == 0) 0x47.toByte()
            else ((i * 7 + i / 188 * 13) and 0xFF).toByte()
        }
        return out
    }

    @Test
    fun iqLoopbackCleanCfo() {
        val info = Dvbs2Tables.RATES.getValue("3/4")
        val perFrame = BbFrame.tsBytesPerFrame(info)
        val ts = syntheticTs(perFrame)
        val payload = BbFrame.tsToBits(ts, info)
        val (re, im) = Dvbs2Tx.waveform(
            listOf(payload), "3/4", 1_000_000, 2_000_000,
            snrDb = null, cfoHz = 1500.0, ppm = 0.0, pilots = false
        )
        val res = Dvbs2Rx.demodulate(re, im, 2_000_000, 1_000_000, "3/4")
        assertEquals(1, res.stats.frames)
        assertArrayEquals(ts, res.tsBytes)
    }

    @Test
    fun iqLoopbackPilotsNoisy() {
        val info = Dvbs2Tables.RATES.getValue("3/4")
        val perFrame = BbFrame.tsBytesPerFrame(info)
        val ts = syntheticTs(perFrame)
        val payload = BbFrame.tsToBits(ts, info)
        val (re, im) = Dvbs2Tx.waveform(
            listOf(payload), "3/4", 1_000_000, 2_000_000,
            snrDb = 10.0, cfoHz = -2200.0, ppm = 25.0, pilots = true
        )
        val res = Dvbs2Rx.demodulate(re, im, 2_000_000, 1_000_000, "3/4")
        assertEquals(true, res.stats.pilots)
        assertEquals(1, res.stats.frames)
        assertArrayEquals(ts, res.tsBytes)
    }
}
