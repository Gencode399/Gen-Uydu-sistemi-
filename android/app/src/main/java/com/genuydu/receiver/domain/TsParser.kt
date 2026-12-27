package com.genuydu.receiver.domain

/**
 * MPEG-TS PSI/SI ayristirici (PAT / PMT / SDT / EIT).
 *
 * Uydu tuner'indan (USB DVB-S2 / SAT>IP / TS dosyasi) gelen 188 baytlik
 * MPEG-TS paketlerini dinler; PAT -> PMT eslemesini, SDT'den kanal
 * isimlerini/saglayicilari ve EIT'ten "su an yayinda" bilgisini cikarir.
 *
 * Calisma mantigi (uydu alicilarinin kanal taramasinin kalbi):
 *  PID 0x0000 (PAT) : hangi programin hangi PMT PID'inde oldugunu soyler
 *  PMT PID'leri    : her kanal icin ses/goruntu PID'lerini soyler
 *  PID 0x0011 (SDT) : kanal isimleri + yayinci adi
 *  PID 0x0012 (EIT) : su an/sonraki program bilgisi (EPG)
 *
 * Bu sinif saf Kotlin'dir (Android bagimliligi yok) - JVM birim testleri
 * tools/test_tsparser.py ile ayni senaryolarla dogrulanmistir.
 */
class TsParser {

    data class Service(
        val serviceId: Int,
        var name: String = "",
        var provider: String = "",
        var serviceType: Int = 1,
        var pmtPid: Int = -1,
        var videoPid: Int = -1,
        var audioPid: Int = -1,
        var nowEvent: String = "",
        var nextEvent: String = ""
    )

    companion object {
        private val VIDEO_TYPES = setOf(0x01, 0x02, 0x10, 0x1B, 0x24, 0x42)
        private val AUDIO_TYPES = setOf(0x03, 0x04, 0x06, 0x0F, 0x11, 0x81, 0x84, 0x87)
        private const val PACKET = 188
    }

    private var buf = ByteArray(8192)
    private var len = 0

    private val sections = HashMap<Int, ByteArray>()
    val services = LinkedHashMap<Int, Service>()
    private val pmtPidToService = HashMap<Int, Int>()
    var nitPid: Int = -1
    var transportStreamId: Int = -1

    /** Akis halinde besle; senkron kaybi varsa kendini toparlar. */
    fun feed(data: ByteArray) {
        ensure(len + data.size)
        System.arraycopy(data, 0, buf, len, data.size)
        len += data.size
        while (true) {
            val idx = indexOfSync()
            if (idx < 0) {
                len = 0
                return
            }
            if (idx > 0) consume(idx)
            if (len < PACKET) return
            if (len >= 2 * PACKET && buf[PACKET] != 0x47.toByte()) {
                // yanlis hizalama: bir sonraki senkron baytini ara
                var found = -1
                for (i in 1 until len) {
                    if (buf[i] == 0x47.toByte()) { found = i; break }
                }
                if (found < 0) {
                    len = 0
                    return
                }
                consume(found)
                continue
            }
            val packet = buf.copyOfRange(0, PACKET)
            consume(PACKET)
            handlePacket(packet)
        }
    }

    fun channelList(): List<Service> =
        services.values.filter { it.pmtPid >= 0 }.sortedBy { it.serviceId }

    // ------------------------------------------------------------------ yardimcilar
    private fun ensure(capacity: Int) {
        if (capacity <= buf.size) return
        var newSize = buf.size
        while (newSize < capacity) newSize *= 2
        buf = buf.copyOf(newSize)
    }

    private fun consume(n: Int) {
        if (n >= len) {
            len = 0
            return
        }
        System.arraycopy(buf, n, buf, 0, len - n)
        len -= n
    }

    private fun indexOfSync(): Int {
        for (i in 0 until len) if (buf[i] == 0x47.toByte()) return i
        return -1
    }

    private fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF

    // ------------------------------------------------------------------ paket
    private fun handlePacket(pkt: ByteArray) {
        val pusi = (u8(pkt, 1) shr 6) and 1
        val pid = ((u8(pkt, 1) and 0x1F) shl 8) or u8(pkt, 2)
        val afc = (u8(pkt, 3) shr 4) and 0x3
        if (afc == 0 || afc == 2) return
        var off = 4
        if (afc == 3) {
            off += 1 + u8(pkt, 4)
            if (off >= PACKET) return
        }
        if (pid != 0 && pid != 0x11 && pid != 0x12 && pid !in pmtPidToService) return
        val payload = pkt.copyOfRange(off, PACKET)
        if (pusi == 1) {
            val pointer = u8(payload, 0)
            if (1 + pointer > payload.size) return
            val prev = sections.remove(pid)
            if (prev != null && pointer > 0) {
                parseSection(pid, prev + payload.copyOfRange(1, 1 + pointer))
            }
            sections[pid] = payload.copyOfRange(1 + pointer, payload.size)
            tryParse(pid)
        } else {
            val cur = sections[pid] ?: return
            val merged = cur + payload
            sections[pid] = merged
            tryParse(pid)
        }
    }

    private fun tryParse(pid: Int) {
        var cur = sections[pid] ?: return
        while (cur.size >= 3) {
            val seclen = ((u8(cur, 1) and 0x0F) shl 8) or u8(cur, 2)
            val total = 3 + seclen
            if (cur.size < total) break
            parseSection(pid, cur.copyOfRange(0, total))
            cur = cur.copyOfRange(total, cur.size)
            sections[pid] = cur
        }
    }

    // ------------------------------------------------------------------ bolumler
    private fun parseSection(pid: Int, s: ByteArray) {
        if (s.size < 3) return
        val tid = u8(s, 0)
        when {
            pid == 0 && tid == 0x00 -> parsePat(s)
            pid == 0x11 && (tid == 0x42 || tid == 0x46 || tid == 0x4A) -> parseSdt(s)
            pid == 0x12 && (tid == 0x4E || tid == 0x4F) -> parseEit(s)
            tid == 0x02 && pid in pmtPidToService -> parsePmt(s)
        }
    }

    private fun service(sid: Int): Service =
        services.getOrPut(sid) { Service(sid) }

    private fun parsePat(s: ByteArray) {
        if (s.size < 12) return
        transportStreamId = (u8(s, 3) shl 8) or u8(s, 4)
        val seclen = ((u8(s, 1) and 0x0F) shl 8) or u8(s, 2)
        val end = minOf(s.size, 3 + seclen - 4)
        var i = 8
        while (i + 4 <= end) {
            val program = (u8(s, i) shl 8) or u8(s, i + 1)
            val pid = ((u8(s, i + 2) and 0x1F) shl 8) or u8(s, i + 3)
            if (program == 0) {
                nitPid = pid
            } else {
                service(program).pmtPid = pid
                pmtPidToService[pid] = program
            }
            i += 4
        }
    }

    private fun parsePmt(s: ByteArray) {
        if (s.size < 12) return
        val sid = (u8(s, 3) shl 8) or u8(s, 4)
        val svc = service(sid)
        val seclen = ((u8(s, 1) and 0x0F) shl 8) or u8(s, 2)
        val end = minOf(s.size, 3 + seclen - 4)
        val programInfoLen = ((u8(s, 10) and 0x0F) shl 8) or u8(s, 11)
        var i = 12 + programInfoLen
        while (i + 5 <= end) {
            val stype = u8(s, i)
            val epid = ((u8(s, i + 1) and 0x1F) shl 8) or u8(s, i + 2)
            val esInfoLen = ((u8(s, i + 3) and 0x0F) shl 8) or u8(s, i + 4)
            if (stype in VIDEO_TYPES && svc.videoPid < 0) svc.videoPid = epid
            else if (stype in AUDIO_TYPES && svc.audioPid < 0) svc.audioPid = epid
            i += 5 + esInfoLen
        }
    }

    private fun parseSdt(s: ByteArray) {
        if (s.size < 11) return
        val seclen = ((u8(s, 1) and 0x0F) shl 8) or u8(s, 2)
        val end = minOf(s.size, 3 + seclen - 4)
        var i = 11
        while (i + 5 <= end) {
            val sid = (u8(s, i) shl 8) or u8(s, i + 1)
            val descLen = ((u8(s, i + 3) and 0x0F) shl 8) or u8(s, i + 4)
            val dStart = i + 5
            val dEnd = minOf(end, dStart + descLen)
            val svc = service(sid)
            var j = dStart
            while (j + 2 <= dEnd) {
                val tag = u8(s, j)
                val ln = u8(s, j + 1)
                val bodyEnd = minOf(dEnd, j + 2 + ln)
                if (tag == 0x48 && bodyEnd - (j + 2) >= 2) {
                    val body = s.copyOfRange(j + 2, bodyEnd)
                    svc.serviceType = u8(body, 0)
                    val plen = u8(body, 1)
                    if (2 + plen <= body.size) {
                        svc.provider = dvbString(body.copyOfRange(2, 2 + plen))
                        val rest = body.copyOfRange(2 + plen, body.size)
                        if (rest.isNotEmpty()) {
                            val nlen = u8(rest, 0)
                            val nameBytes = rest.copyOfRange(1, minOf(rest.size, 1 + nlen))
                            svc.name = dvbString(nameBytes)
                        }
                    }
                }
                j += 2 + ln
            }
            i = dStart + descLen
        }
    }

    private fun parseEit(s: ByteArray) {
        if (s.size < 14) return
        val sid = (u8(s, 3) shl 8) or u8(s, 4)
        val seclen = ((u8(s, 1) and 0x0F) shl 8) or u8(s, 2)
        val end = minOf(s.size, 3 + seclen - 4)
        val isNext = (u8(s, 5) and 0x01) == 0 // current_next_flag: 0 = next
        var i = 14
        while (i + 12 <= end) {
            val descLen = ((u8(s, i + 10) and 0x0F) shl 8) or u8(s, i + 11)
            val dStart = i + 12
            val dEnd = minOf(end, dStart + descLen)
            var eventName = ""
            var j = dStart
            while (j + 2 <= dEnd) {
                val tag = u8(s, j)
                val ln = u8(s, j + 1)
                val bodyEnd = minOf(dEnd, j + 2 + ln)
                if (tag == 0x4D && bodyEnd - (j + 2) >= 5) {
                    val body = s.copyOfRange(j + 2, bodyEnd)
                    val nlen = u8(body, 3)
                    eventName = dvbString(body.copyOfRange(4, minOf(body.size, 4 + nlen)))
                }
                j += 2 + ln
            }
            if (eventName.isNotEmpty()) {
                val svc = service(sid)
                if (isNext) {
                    if (svc.nextEvent.isEmpty()) svc.nextEvent = eventName
                } else {
                    if (svc.nowEvent.isEmpty()) svc.nowEvent = eventName
                }
            }
            i = dStart + descLen
        }
    }

    companion object {
        /** DVB metin kodlamasi: 0x05=UTF-8 uzunluklu, 0x10=UCS-2 uzunluklu, digerleri latin-1. */
        fun dvbString(data: ByteArray): String {
            if (data.isEmpty()) return ""
            val b0 = data[0].toInt() and 0xFF
            return when {
                b0 == 0x05 && data.size >= 2 -> {
                    val n = data[1].toInt() and 0xFF
                    String(data, 2, minOf(n, data.size - 2), Charsets.UTF_8)
                }
                b0 == 0x10 && data.size >= 2 -> {
                    val n = data[1].toInt() and 0xFF
                    String(data, 2, minOf(n * 2, data.size - 2), Charsets.UTF_16BE)
                }
                b0 in 1..0x1F && data.size > 2 ->
                    String(data, 1, data.size - 1, Charsets.ISO_8859_1).trim { it <= ' ' }
                else -> String(data, Charsets.ISO_8859_1).trim { it <= ' ' }
            }
        }
    }
}
