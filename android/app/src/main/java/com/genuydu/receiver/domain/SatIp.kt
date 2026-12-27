package com.genuydu.receiver.domain

import com.genuydu.receiver.data.Transponder
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * SAT>IP istemcisi (EN 50585).
 *
 * Evdeki bir SAT>IP sunucusu (tuner'li Linux kutu / SAT>IP router / PC +
 * minisatip) LAN üzerinden tuner'ı kullanmamızı sağlar: RTSP ile frekansı
 * söyleriz, sunucu RTP/UDP ile MPEG-TS gönderir. İnternet gerekmez; aynı
 * ev ağı yeterlidir.
 *
 * Örnek adres: rtsp://192.168.1.50/?src=1&freq=11794&pol=v&ro=0.35&msys=dvbs2&sr=30000&fec=34
 *  - freq: MHz, sr: tam kSym/s, pol: v/h, fec: 12/23/34/56/78/auto (EN 50585)
 */
object SatIpUrl {

    fun build(host: String, port: Int, tp: Transponder, pids: List<Int>? = null): String {
        // EN 50585: freq MHz, sr tam kSym/s olarak gonderilir (eski kHz/S carpani
        // minisatip gibi sunucularda yanlis frekansa kilitlenmeye yol aciyordu).
        val sb = StringBuilder("rtsp://$host:$port/?src=1")
        sb.append("&freq=").append(tp.freqMhz)
        sb.append("&pol=").append(tp.polarization.code)
        sb.append("&ro=0.35&msys=dvbs2")
        sb.append("&sr=").append(tp.symbolRate)
        sb.append("&fec=").append(tp.fec.satIpCode)
        if (!pids.isNullOrEmpty()) {
            sb.append("&pids=").append(pids.joinToString(","))
        }
        return sb.toString()
    }
}

/**
 * Minimal RTSP el sıkışması + RTP/UDP yakalama.
 * Amaç: tarama sırasında her transponder'da birkaç saniye TS akışı toplayıp
 * TsParser'a beslemek (kanal keşfi). Oynatma için aynı adres ExoPlayer'a
 * (RtspMediaSource) verilir; böylece iki yol da gerçek protokolü kullanır.
 */
class SatIpTuner(private val host: String, private val port: Int = 554) {

    /**
     * Belirli bir transponder'a tune olur, [seconds] boyunca gelen TS
     * paketlerini [onTs] ile geri çağırır. En az bir paket alınırsa true döner.
     */
    fun capture(
        tp: Transponder,
        seconds: Int = 8,
        cancelled: AtomicBoolean = AtomicBoolean(false),
        onTs: (ByteArray) -> Unit
    ): Boolean {
        val baseUrl = SatIpUrl.build(host, port, tp)
        var socket: Socket? = null
        var udp: DatagramSocket? = null
        var gotAny = false
        try {
            socket = Socket()
            socket.connect(InetSocketAddress(host, port), 5000)
            socket.soTimeout = 5000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val writer = socket.getOutputStream()

            fun send(lines: List<String>) {
                val msg = lines.joinToString("\r\n") + "\r\n\r\n"
                writer.write(msg.toByteArray(Charsets.UTF_8))
                writer.flush()
            }

            fun readResponse(): Triple<Int, Map<String, String>, String> {
                var status = -1
                val headers = HashMap<String, String>()
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (status < 0) {
                        val parts = line.split(" ")
                        status = parts.getOrNull(1)?.toIntOrNull() ?: -1
                    } else {
                        val idx = line.indexOf(':')
                        if (idx > 0) {
                            headers[line.substring(0, idx).trim().lowercase()] =
                                line.substring(idx + 1).trim()
                        }
                    }
                }
                // Gövdeyi (SDP vb.) Content-Length kadar tüket; aksi halde akış kayar.
                var body = ""
                val clen = headers["content-length"]?.toIntOrNull() ?: 0
                if (clen > 0) {
                    val chars = CharArray(clen)
                    var read = 0
                    while (read < clen) {
                        val n = reader.read(chars, read, clen - read)
                        if (n < 0) break
                        read += n
                    }
                    body = String(chars, 0, read)
                }
                return Triple(status, headers, body)
            }

            fun resolveControl(control: String): String {
                val c = control.trim()
                if (c.isEmpty() || c == "*") return baseUrl
                if (c.startsWith("rtsp://", ignoreCase = true)) return c
                val query = baseUrl.substringAfter("?", "")
                val withQuery = if (c.contains("?") || query.isEmpty()) c else "$c?$query"
                return "rtsp://$host:$port/$withQuery"
            }

            var cseq = 0
            send(listOf("OPTIONS $baseUrl RTSP/1.0", "CSeq: ${++cseq}"))
            readResponse()

            send(listOf("DESCRIBE $baseUrl RTSP/1.0", "CSeq: ${++cseq}", "Accept: application/sdp"))
            val (describeStatus, _, sdpBody) = readResponse()
            // SDP içindeki a=control: satırı SETUP adresini verir (varsa kullan,
            // yoksa bazı sunucular doğrudan taban adresle SETUP kabul eder).
            var controlUrl = baseUrl
            if (describeStatus in 200..299) {
                for (line in sdpBody.lines()) {
                    if (line.startsWith("a=control:", ignoreCase = true)) {
                        controlUrl = resolveControl(line.substringAfter(':').trim())
                        break
                    }
                }
            }

            udp = DatagramSocket()
            val clientPort = udp.localPort
            val transport = "RTP/AVP;unicast;client_port=$clientPort-$clientPort"
            send(
                listOf(
                    "SETUP $controlUrl RTSP/1.0",
                    "CSeq: ${++cseq}",
                    "Transport: $transport"
                )
            )
            val (setupStatus, setupHeaders, _) = readResponse()
            if (setupStatus !in 200..299) return false
            val session = setupHeaders["session"]?.substringBefore(";")?.trim()

            val playLines = mutableListOf(
                "PLAY $controlUrl RTSP/1.0",
                "CSeq: ${++cseq}"
            )
            if (!session.isNullOrEmpty()) playLines += "Session: $session"
            send(playLines)
            val (playStatus, _, _) = readResponse()
            if (playStatus !in 200..299) return false

            udp.soTimeout = 2000
            val deadline = System.currentTimeMillis() + seconds * 1000L
            val rtpBuf = ByteArray(65536)
            var carry = ByteArray(0)
            while (System.currentTimeMillis() < deadline && !cancelled.get()) {
                val packet = DatagramPacket(rtpBuf, rtpBuf.size)
                try {
                    udp.receive(packet)
                } catch (e: java.net.SocketTimeoutException) {
                    continue
                }
                val ts = rtpToTs(packet.data, packet.offset, packet.length) ?: continue
                if (ts.isEmpty()) continue
                gotAny = true
                carry += ts
                val whole = (carry.size / 188) * 188
                if (whole > 0) {
                    onTs(carry.copyOfRange(0, whole))
                    carry = carry.copyOfRange(whole, carry.size)
                }
            }

            runCatching {
                val lines = mutableListOf(
                    "TEARDOWN $controlUrl RTSP/1.0",
                    "CSeq: ${++cseq}"
                )
                if (!session.isNullOrEmpty()) lines += "Session: $session"
                send(lines)
            }
        } catch (e: Exception) {
            return gotAny
        } finally {
            runCatching { udp?.close() }
            runCatching { socket?.close() }
        }
        return gotAny
    }

    /** RTP başlığını atar, TS yükünü döner (hata varsa null). */
    private fun rtpToTs(data: ByteArray, offset: Int, length: Int): ByteArray? {
        if (length < 12) return null
        val b0 = data[offset].toInt() and 0xFF
        val cc = b0 and 0x0F
        val hasExt = (b0 and 0x10) != 0
        var headerLen = 12 + cc * 4
        if (hasExt) {
            if (length < headerLen + 4) return null
            val extWords = ((data[offset + headerLen + 2].toInt() and 0xFF) shl 8) or
                (data[offset + headerLen + 3].toInt() and 0xFF)
            headerLen += 4 + extWords * 4
        }
        if (headerLen >= length) return null
        return data.copyOfRange(offset + headerLen, offset + length)
    }

    /** SAT>IP adresinin canlı olup olmadığını hızlı deneme (OPTIONS). */
    fun probe(): Boolean {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(host, port), 3000)
                val out = s.getOutputStream()
                val url = "rtsp://$host:$port/"
                out.write("OPTIONS $url RTSP/1.0\r\nCSeq: 1\r\n\r\n".toByteArray(Charsets.UTF_8))
                out.flush()
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                val line = reader.readLine() ?: return false
                line.contains("200")
            }
        } catch (e: Exception) {
            false
        }
    }
}
