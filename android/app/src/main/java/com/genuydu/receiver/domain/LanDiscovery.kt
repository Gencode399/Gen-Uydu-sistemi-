package com.genuydu.receiver.domain

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

/**
 * Yerel agda SAT>IP sunucusu kesfi (SSDP + dogrulama).
 *
 * SAT>IP sunuculari UPnP/SSDP ile kendilerini duyurur. Ilk asamada
 * "ssdp:all" aramasi gonderilir, gelen yonlendirmeler (LOCATION) icindeki
 * aciklama dosyasi (XML) indirilip "satip" izi aranir. Bulunamazsa kullanici
 * IP'yi elle girebilir (Ayarlar). Tum islem LAN icinde kalir; internet yok.
 */
object LanDiscovery {

    data class DiscoveredServer(
        val host: String,
        val port: Int = 554,
        val descriptionUrl: String = "",
        val serverHeader: String = ""
    )

    private const val SSDP_ADDR = "239.255.255.250"
    private const val SSDP_PORT = 1900

    /** SSDP yanit metnini baslik haritasina cevirir (saf fonksiyon, test edilebilir). */
    fun parseSsdpResponse(text: String): Map<String, String> {
        val out = HashMap<String, String>()
        for (line in text.lines()) {
            val idx = line.indexOf(':')
            if (idx > 0) {
                out[line.substring(0, idx).trim().lowercase()] =
                    line.substring(idx + 1).trim()
            }
        }
        return out
    }

    fun messageLooksLikeSatIp(
        headers: Map<String, String>,
        descriptionXml: String = ""
    ): Boolean {
        val haystack = (
            (headers["st"] ?: "") + " " +
                (headers["server"] ?: "") + " " +
                (headers["usn"] ?: "") + " " +
                descriptionXml
            ).lowercase()
        return haystack.contains("satip") || haystack.contains("sat>ip") ||
            haystack.contains("ses-org") || haystack.contains("ses:bat") ||
            haystack.contains("minisatip")
    }

    /**
     * SSDP ile ag taramasi yapar. [timeoutMs] boyunca dinler.
     * Not: Bu cagri bloke edicidir; arka planda thread'den cagirin.
     */
    fun discoverSatIpServers(timeoutMs: Int = 3500): List<DiscoveredServer> {
        val found = LinkedHashMap<String, DiscoveredServer>()
        val socket = DatagramSocket()
        try {
            socket.broadcast = true
            socket.soTimeout = 400
            val targets = listOf("urn:schemas-upnp-org:device:InternetGatewayDevice:1", "ssdp:all")
            val ssdpAddr = InetAddress.getByName(SSDP_ADDR)
            for (st in targets) {
                val msg = """
                    M-SEARCH * HTTP/1.1
                    HOST: $SSDP_ADDR:$SSDP_PORT
                    MAN: "ssdp:discover"
                    MX: 2
                    ST: $st

                """.trimIndent().replace("\n", "\r\n") + "\r\n"
                val packet = DatagramPacket(
                    msg.toByteArray(Charsets.UTF_8), msg.length,
                    InetSocketAddress(ssdpAddr, SSDP_PORT)
                )
                runCatching { socket.send(packet) }
            }
            val deadline = System.currentTimeMillis() + timeoutMs
            val buf = ByteArray(4096)
            while (System.currentTimeMillis() < deadline) {
                val resp = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(resp)
                } catch (e: Exception) {
                    continue
                }
                val text = String(resp.data, 0, resp.length, Charsets.UTF_8)
                val headers = parseSsdpResponse(text)
                val location = headers["location"] ?: continue
                val host = resp.address.hostAddress ?: continue
                if (found.containsKey(host)) continue
                // aciklama dosyasini kontrol et (varsa)
                var xml = ""
                runCatching {
                    val conn = URL(location).openConnection()
                    conn.connectTimeout = 1200
                    conn.readTimeout = 1200
                    xml = conn.getInputStream().bufferedReader().use { it.readText() }
                }
                if (messageLooksLikeSatIp(headers, xml)) {
                    found[host] = DiscoveredServer(
                        host = host,
                        descriptionUrl = location,
                        serverHeader = headers["server"] ?: ""
                    )
                }
            }
        } catch (e: Exception) {
            // ag yoksa bos liste doner; cagiran kullaniciya bilgi gosterir
        } finally {
            runCatching { socket.close() }
        }
        return found.values.toList()
    }

    /** Verilen hostta SAT>IP RTSP kapisi cevap veriyor mu? (hizli probe) */
    fun probeRtsp(host: String, port: Int = 554): Boolean {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(host, port), 1500)
                true
            }
        } catch (e: Exception) {
            false
        }
    }
}
