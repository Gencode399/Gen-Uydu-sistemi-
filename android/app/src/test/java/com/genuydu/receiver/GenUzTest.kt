package com.genuydu.receiver

import com.genuydu.receiver.domain.GenDlParser
import com.genuydu.receiver.protocol.GenLp
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** GenLP protokol + GenDL dili testleri (tools/test_genuz.py ile ayni senaryolar). */
class GenUzTest {

    private val script = """
        # Benim uydum
        uydu "Turksat 42E" konum 42E diseqc 1 {
          transponder 11794 V 30000 FEC 3/4 "TRT HD Paketi" {
            kanal "TRT 1 HD"
            kanal "TRT Spor HD" favori
          }
          transponder 12207 H 27500 FEC 3/4 "ATV"
        }
        kaynak satip 192.168.1.50 554
    """.trimIndent()

    @Test
    fun gendlTemel() {
        val s = GenDlParser.parse(script)
        assertEquals(1, s.satellites.size)
        val sat = s.satellites[0]
        assertEquals("Turksat 42E", sat.name)
        assertEquals("42E", sat.position)
        assertEquals(1, sat.diseqc)
        assertEquals(2, sat.transponders.size)
        val tp = sat.transponders[0]
        assertEquals(11794, tp.freqMhz)
        assertEquals("V", tp.pol)
        assertEquals(30000, tp.sr)
        assertEquals("3/4", tp.fecLabel)
        assertEquals("TRT HD Paketi", tp.name)
        assertEquals(listOf("TRT 1 HD", "TRT Spor HD"), tp.channels.map { it.name })
        assertTrue(tp.channels[1].favorite)
        assertEquals("192.168.1.50", s.satipHost)
        assertEquals(554, s.satipPort)
    }

    @Test
    fun gendlHatalar() {
        val bad = listOf(
            "transponder 11794 V 30000\n",
            "uydu \"X\" konum 42E {\n  kanal \"A\"\n}\n",
            "uydu \"X\" konum 42E {\n"
        )
        for (b in bad) {
            try {
                GenDlParser.parse(b)
                fail("hata bekleniyordu: $b")
            } catch (e: GenDlParser.GenDlException) {
                // beklenen
            }
        }
    }

    @Test
    fun genlpRoundTrip() {
        val payload = "GenUydu TV".toByteArray(Charsets.UTF_8)
        val frame = GenLp.encode(GenLp.T_HELLO_ACK, 7, payload)
        val frames = GenLp.Decoder().feed(frame)
        assertEquals(1, frames.size)
        assertEquals(GenLp.T_HELLO_ACK, frames[0].msgType)
        assertEquals(7, frames[0].seq)
        assertArrayEquals(payload, frames[0].payload)
    }

    @Test
    fun genlpParcaliAks() {
        fun u32(v: Int) = byteArrayOf(
            (v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte()
        )
        val data = GenLp.encode(GenLp.T_CHANNEL_LIST_REQ, 1) +
            GenLp.encode(GenLp.T_STREAM_OPEN, 2, u32(42))
        val dec = GenLp.Decoder()
        val frames = mutableListOf<GenLp.Frame>()
        var i = 0
        while (i < data.size) {
            val n = minOf(3, data.size - i)
            frames += dec.feed(data.copyOfRange(i, i + n))
            i += n
        }
        assertEquals(listOf(GenLp.T_CHANNEL_LIST_REQ, GenLp.T_STREAM_OPEN), frames.map { it.msgType })
        assertArrayEquals(u32(42), frames[1].payload)
    }

    @Test
    fun genlpCrcBozumu() {
        val frame = GenLp.encode(GenLp.T_HELLO, 1, "tablet".toByteArray(Charsets.UTF_8))
        frame[14] = (frame[14].toInt() xor 0xFF).toByte()
        try {
            GenLp.Decoder().feed(frame)
            fail("CRC hatasi bekleniyordu")
        } catch (e: GenLp.GenLpException) {
            // beklenen
        }
    }
}
