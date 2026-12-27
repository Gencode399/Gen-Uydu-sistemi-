package com.genuydu.receiver

import com.genuydu.receiver.domain.TsParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TsParser birim testleri. tools/test_tsparser.py ile ayni senaryolarin
 * Kotlin karsiligidir: sentetik PAT/PMT/SDT/EIT akisindan kanal kesfi.
 * Calistirma: Android Studio'da app -> test kaynaklari veya
 * ./gradlew :app:testDebugUnitTest
 */
class TsParserTest {

    // ------------------------------------------------------------ TS uretici (test yardimcisi)
    private class TsBuilder {
        val out = mutableListOf<Byte>()
        private val cc = HashMap<Int, Int>()

        fun packet(pid: Int, payload: ByteArray, pusi: Boolean = false) {
            val counter = cc.getOrDefault(pid, 0)
            cc[pid] = (counter + 1) and 0xF
            val hdr = byteArrayOf(
                0x47,
                ((if (pusi) 0x40 else 0) or ((pid shr 8) and 0x1F)).toByte(),
                (pid and 0xFF).toByte(),
                (0x10 or counter).toByte()
            )
            val body = hdr + payload
            val padded = if (body.size < 188) body + ByteArray(188 - body.size) { 0xFF.toByte() } else body
            for (b in padded.copyOfRange(0, 188)) out.add(b)
        }

        fun section(pid: Int, sectionBytes: ByteArray) {
            packet(pid, byteArrayOf(0) + sectionBytes, pusi = true)
        }

        fun nullPackets(n: Int) = repeat(n) { packet(0x1FFF, ByteArray(184) { 0xFF.toByte() }) }

        fun bytes(): ByteArray = out.toByteArray()
    }

    private fun dvbText(s: String): ByteArray {
        val raw = s.toByteArray(Charsets.UTF_8)
        return byteArrayOf(0x05, raw.size.toByte()) + raw
    }

    private fun section(tableId: Int, body: ByteArray): ByteArray {
        val seclen = body.size + 4 // + CRC (parser dogrulamaz, 4 sifir yeterli)
        val head = byteArrayOf(
            tableId.toByte(),
            (0xB0 or (seclen shr 8)).toByte(),
            (seclen and 0xFF).toByte()
        )
        return head + body + ByteArray(4)
    }

    private fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), (v and 0xFF).toByte())

    private fun pat(tsid: Int, vararg programs: Pair<Int, Int>): ByteArray {
        var body = u16(tsid) + byteArrayOf(0xC1.toByte(), 0, 0)
        for ((program, pid) in programs) body += u16(program) + u16(0xE000 or pid)
        return section(0x00, body)
    }

    private fun pmt(sid: Int, pcrPid: Int, vararg streams: Pair<Int, Int>): ByteArray {
        var body = u16(sid) + byteArrayOf(0xC1.toByte(), 0, 0) + u16(0xE000 or pcrPid) + u16(0xF000)
        for ((type, epid) in streams) {
            body += byteArrayOf(type.toByte()) + u16(0xE000 or epid) + u16(0xF000)
        }
        return section(0x02, body)
    }

    private fun sdt(tsid: Int, onid: Int, vararg services: Triple<Int, String, String>): ByteArray {
        var body = u16(tsid) + byteArrayOf(0xC1.toByte(), 0, 0) + u16(onid) + byteArrayOf(0xFF.toByte())
        for ((sid, provider, name) in services) {
            val pb = dvbText(provider)
            val nb = dvbText(name)
            var payload = byteArrayOf(0x19, pb.size.toByte()) + pb + byteArrayOf(nb.size.toByte()) + nb
            val desc = byteArrayOf(0x48, payload.size.toByte()) + payload
            body += u16(sid) + byteArrayOf(0xC0.toByte()) + u16(0xF000 or desc.size) + desc
        }
        return section(0x42, body)
    }

    private fun eitNow(sid: Int, eventName: String): ByteArray {
        var body = u16(sid) + byteArrayOf(0xC1.toByte(), 0, 0) + u16(1) + u16(0x42E) +
            byteArrayOf(0, 0x4E)
        val nb = dvbText(eventName)
        val payload = "tur".toByteArray(Charsets.US_ASCII) + byteArrayOf(nb.size.toByte()) + nb +
            byteArrayOf(0)
        val desc = byteArrayOf(0x4D, payload.size.toByte()) + payload
        body += u16(100) + byteArrayOf(0xEF.toByte(), 0x5E, 20, 0, 0) + // MJD + UTC (5 bayt)
            byteArrayOf(1, 0, 0) + // sure: 1 saat
            byteArrayOf((0x80 or ((desc.size shr 8) and 0x0F)).toByte(), (desc.size and 0xFF).toByte()) +
            desc
        return section(0x4E, body)
    }

    private fun sampleStream(): ByteArray {
        val b = TsBuilder()
        repeat(3) {
            b.section(0x0000, pat(1, 1 to 0x100, 2 to 0x110))
            b.section(0x100, pmt(1, 0x101, 0x1B to 0x101, 0x06 to 0x102))
            b.section(0x110, pmt(2, 0x111, 0x1B to 0x111, 0x06 to 0x112))
            b.section(
                0x0011,
                sdt(1, 0x42E, Triple(1, "TRT", "TRT 1 HD"), Triple(2, "TRT", "TRT Haber HD"))
            )
            b.section(0x0012, eitNow(1, "Milli Mac Ozel"))
            repeat(20) { b.packet(0x101, ByteArray(184) { (it * 7).toByte() }) }
            b.nullPackets(5)
        }
        return b.bytes()
    }

    // ------------------------------------------------------------ testler
    @Test
    fun kanalListesiVeIsimler() {
        val parser = TsParser()
        parser.feed(sampleStream())
        val names = parser.channelList().map { it.name }
        assertEquals(listOf("TRT 1 HD", "TRT Haber HD"), names)
    }

    @Test
    fun pidlerDogru() {
        val parser = TsParser()
        parser.feed(sampleStream())
        val trt1 = parser.services.getValue(1)
        assertEquals(0x100, trt1.pmtPid)
        assertEquals(0x101, trt1.videoPid)
        assertEquals(0x102, trt1.audioPid)
        assertEquals("TRT", trt1.provider)
    }

    @Test
    fun epgNowOkunur() {
        val parser = TsParser()
        parser.feed(sampleStream())
        assertEquals("Milli Mac Ozel", parser.services.getValue(1).nowEvent)
    }

    @Test
    fun parcaliBeslemeVeSenkronToparlama() {
        val parser = TsParser()
        val garbage = byteArrayOf(0, 0x11, 0x22) + "garbage!".toByteArray(Charsets.US_ASCII)
        parser.feed(garbage)
        val data = sampleStream()
        var i = 0
        while (i < data.size) {
            val n = minOf(7, data.size - i)
            parser.feed(data.copyOfRange(i, i + n))
            i += n
        }
        assertTrue(parser.channelList().any { it.name == "TRT 1 HD" })
    }
}
