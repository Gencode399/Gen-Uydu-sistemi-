package com.genuydu.receiver

import com.genuydu.receiver.usb.Rtl2832Math
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Rtl2832Math saf hesap testleri (tools/test_rtlsdr.py ile ayni degerler).
 * Android bagimliligi olmayan kisim JVM'de dogrulanir.
 */
class RtlSdrDriverTest {

    @Test
    fun bitrev() {
        assertEquals(0x96, Rtl2832Math.bitrev8(0x69))
        assertEquals(0, Rtl2832Math.bitrev8(0))
        assertEquals(0xFF, Rtl2832Math.bitrev8(0xFF))
        for (b in 0..255) {
            assertEquals(b, Rtl2832Math.bitrev8(Rtl2832Math.bitrev8(b)))
        }
    }

    @Test
    fun sampleRateRules() {
        assertTrue(Rtl2832Math.validSampleRate(2400000))
        assertTrue(!Rtl2832Math.validSampleRate(225000))
        assertTrue(!Rtl2832Math.validSampleRate(500000))
        assertTrue(!Rtl2832Math.validSampleRate(3200001))
        val (ratio, real) = Rtl2832Math.rsampRatio(28800000, 2400000)
        assertEquals(0x3000000, ratio)
        assertEquals(2400000.0, real, 1.0)
    }

    @Test
    fun pllValuesIf1183() {
        val p = Rtl2832Math.pllValues(1183730000, 28800000, 2, 2)
        assertEquals(2, p.mixDiv)
        assertEquals(0, p.divNum)
        assertEquals(41, p.nint)
        assertEquals(7, p.ni)
        assertEquals(0, p.si)
        assertEquals(6666, p.sdm)
        assertEquals(5860, p.vcoFraKhz)
    }

    @Test
    fun pllValuesFm() {
        val p = Rtl2832Math.pllValues(101570000, 28800000, 2, 2)
        assertEquals(32, p.mixDiv)
    }

    @Test
    fun ranges() {
        assertEquals(0, Rtl2832Math.findRange(49_000_000).startMhz)
        assertEquals(100, Rtl2832Math.findRange(100_000_000).startMhz)
        assertEquals(0x34, Rtl2832Math.findRange(100_000_000).tfC)
        assertEquals(650, Rtl2832Math.findRange(1_090_000_000).startMhz)
    }

    @Test
    fun bandwidthPlans() {
        assertEquals(Triple(0x00, 0x8F, 1815000), Rtl2832Math.bandwidthPlan(2400000))
        assertEquals(Triple(0x10, 0x0B, 4570000), Rtl2832Math.bandwidthPlan(8000000))
    }

    @Test
    fun gains() {
        val raw = Rtl2832Math.gainTable()
        assertEquals(31, raw.size)
        assertEquals(0, raw[0])
        assertEquals(9, raw[1])
        val use = Rtl2832Math.usableGains()
        assertEquals(30, use.size)
        assertEquals(496, use.last())
        for (i in 0 until use.size - 1) assertTrue(use[i] < use[i + 1])
        assertEquals(Triple(15, 14, 496), Rtl2832Math.setGainIndices(496))
        assertEquals(Triple(0, 0, 0), Rtl2832Math.setGainIndices(0))
        assertEquals(197, Rtl2832Math.nearestGain(200))
    }

    @Test
    fun firPacking() {
        val packed = Rtl2832Math.packFir()
        assertEquals(20, packed.size)
        assertEquals((-54 and 0xFF).toByte(), packed[0])
        assertEquals(0x06.toByte(), packed[8])
        assertEquals(0x50.toByte(), packed[9])
    }

    @Test
    fun initArraySize() {
        assertEquals(27, Rtl2832Math.INIT_ARRAY.size)
    }
}
