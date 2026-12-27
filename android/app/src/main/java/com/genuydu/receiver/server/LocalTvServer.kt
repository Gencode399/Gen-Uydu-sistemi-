package com.genuydu.receiver.server

import android.content.Context
import android.net.Uri
import com.genuydu.receiver.data.Channel
import com.genuydu.receiver.data.SourceType
import com.genuydu.receiver.data.UyduDb
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL

/**
 * Tek Kablo TV sunucusu.
 *
 * Tablet bu sunucuyu acar; ayni agdaki (ya da dogrudan Ethernet kablosuyla
 * bagli) TV/telefon tarayiciyla http://<tablet-ip>:8080 adresine girer ve
 * kanal listesini gorur, yayini izler. Internet gerekmez; tek kablo
 * (Ethernet) ya da ev Wi-Fi'si yeterlidir.
 *
 * Uclar:
 *  GET /                   TV tarayicisi icin kanal sayfasi (HTML)
 *  GET /channels.json      Kanal listesi (JSON)
 *  GET /channels.m3u       VLC/Kodi icin playlist
 *  GET /stream/{numara}    Kanal akisi (HTTP proxy / TS dosya / RTSP yonlendirme)
 *  GET /status.json        Sunucu durumu
 */
class LocalTvServer(
    private val context: Context,
    private val db: UyduDb,
    private val port: Int = DEFAULT_PORT
) {
    companion object {
        const val DEFAULT_PORT = 8080
    }

    @Volatile
    var running: Boolean = false
        private set

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    fun start(): Boolean {
        if (running) return true
        val ss = try {
            ServerSocket(port).apply { reuseAddress = true }
        } catch (e: Exception) {
            return false
        }
        serverSocket = ss
        running = true
        acceptThread = Thread {
            while (running) {
                val client = try {
                    ss.accept()
                } catch (e: Exception) {
                    break
                }
                Thread { handle(client) }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true; name = "tv-server" }
        acceptThread?.start()
        return true
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread = null
    }

    fun lanIp(): String = lanIpAddress() ?: "ağ arabirimi bulunamadı"
    fun baseUrl(): String = "http://${lanIp()}:$port"

    // ------------------------------------------------------------------ istek yonetimi
    private fun handle(client: Socket) {
        try {
            client.soTimeout = 15000
            val reader = client.getInputStream().bufferedReader()
            val requestLine = reader.readLine() ?: return
            // basliklari tuket
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
            }
            val parts = requestLine.split(" ")
            val path = parts.getOrNull(1) ?: "/"
            val out = client.getOutputStream()
            when {
                path == "/" || path == "/index.html" -> sendHtml(out, indexPage())
                path == "/channels.json" -> sendText(out, "application/json", channelsJson())
                path == "/channels.m3u" -> sendText(out, "audio/x-mpegurl", playlist())
                path == "/status.json" -> sendText(out, "application/json", statusJson())
                path.startsWith("/stream/") -> {
                    val number = path.removePrefix("/stream/").substringBefore("?").toIntOrNull()
                    val channel = number?.let { n -> db.channels().firstOrNull { it.number == n } }
                    if (channel == null) {
                        sendText(out, "text/plain", "Kanal bulunamadi", 404)
                    } else {
                        serveStream(out, channel)
                    }
                }
                else -> sendText(out, "text/plain", "Bulunamadi: $path", 404)
            }
            out.flush()
        } catch (e: Exception) {
            // istemci erken kapattisa sessizce gec
        } finally {
            runCatching { client.close() }
        }
    }

    private fun serveStream(out: OutputStream, channel: Channel) {
        when (channel.source) {
            SourceType.HTTP -> {
                val url = channel.streamUrl ?: return sendText(out, "text/plain", "Adres yok", 404)
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                }
                try {
                    val type = conn.contentType ?: "video/mp2t"
                    writeHeaders(out, 200, type)
                    conn.inputStream.use { input -> input.copyTo(out) }
                } catch (e: Exception) {
                    // akis koptuysa baglantiyi kapat; TV yeniden baglanir
                } finally {
                    conn.disconnect()
                }
            }
            SourceType.TS_FILE -> {
                val uriText = channel.fileUri ?: return sendText(out, "text/plain", "Dosya yok", 404)
                try {
                    val input = context.contentResolver.openInputStream(Uri.parse(uriText))
                        ?: return sendText(out, "text/plain", "Dosya acilamadi", 500)
                    input.use { ins ->
                        writeHeaders(out, 200, "video/mp2t")
                        ins.copyTo(out)
                    }
                } catch (e: Exception) {
                    sendText(out, "text/plain", "Dosya okunamadi", 500)
                }
            }
            SourceType.SATIP -> {
                val url = channel.streamUrl ?: return sendText(out, "text/plain", "Adres yok", 404)
                // RTSP'yi TV/VLC kendi oynatir: yonlendirme gonder
                val headers = "HTTP/1.1 302 Found\r\nLocation: $url\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                out.write(headers.toByteArray(Charsets.UTF_8))
            }
            else -> {
                sendText(
                    out, "text/plain",
                    "Bu kanal ${channel.source.name} kaynaklidir; dogrudan akis yok. " +
                        "Sanal kanallar icin Tarama ekranindan SAT>IP/USB/TS kaynagi kullanin.",
                    409
                )
            }
        }
    }

    // ------------------------------------------------------------------ sayfalar
    private fun indexPage(): String {
        val channels = db.channels()
        val items = channels.joinToString("") { ch ->
            val href = when (ch.source) {
                SourceType.SATIP -> ch.streamUrl ?: "/stream/${ch.number}"
                else -> "/stream/${ch.number}"
            }
            """
            <tr>
              <td>${ch.number}</td>
              <td><b>${escapeHtml(ch.name)}</b><br><small>${escapeHtml(ch.provider)}</small></td>
              <td>${ch.source.name}</td>
              <td><a href="$href">Izle</a></td>
            </tr>
            """.trimIndent()
        }
        return """
        <!doctype html>
        <html lang="tr"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>Gen Uydu TV</title>
        <style>
          body{font-family:system-ui,sans-serif;background:#070D18;color:#E8EEF7;margin:0;padding:20px}
          h1{color:#FFB300} table{border-collapse:collapse;width:100%}
          th,td{border-bottom:1px solid #22345c;padding:10px;text-align:left}
          a{color:#4FC3F7;font-weight:bold} small{color:#A9BCD6}
        </style></head>
        <body>
        <h1>GEN UYDU — Kanal Listesi</h1>
        <p>Kaynak: bu tablet (yerel ag). ${channels.size} kanal.</p>
        <table><tr><th>No</th><th>Kanal</th><th>Kaynak</th><th></th></tr>
        $items
        </table>
        <p><small>Playlist: <a href="/channels.m3u">channels.m3u</a> (VLC/Kodi ile acin)</small></p>
        </body></html>
        """.trimIndent()
    }

    private fun channelsJson(): String {
        val arr = JSONArray()
        for (ch in db.channels()) {
            val o = JSONObject()
            o.put("number", ch.number)
            o.put("name", ch.name)
            o.put("provider", ch.provider)
            o.put("source", ch.source.name)
            o.put("stream", if (ch.source == SourceType.SATIP) ch.streamUrl ?: "" else "/stream/${ch.number}")
            o.put("now", ch.nowEvent)
            arr.put(o)
        }
        return arr.toString()
    }

    private fun playlist(): String {
        val sb = StringBuilder("#EXTM3U\n")
        for (ch in db.channels()) {
            sb.append("#EXTINF:-1 tvg-id=\"${ch.number}\" group=\"GenUydu\",${ch.name}\n")
            when (ch.source) {
                SourceType.SATIP -> sb.append(ch.streamUrl ?: "").append("\n")
                SourceType.HTTP, SourceType.TS_FILE -> sb.append("http://${lanIp()}:$port/stream/${ch.number}\n")
                else -> sb.append("# sanal kanal: ${ch.name} (tuner gerekli)\n")
            }
        }
        return sb.toString()
    }

    private fun statusJson(): String {
        val o = JSONObject()
        o.put("running", running)
        o.put("port", port)
        o.put("ip", lanIp())
        o.put("channels", db.channels().size)
        return o.toString()
    }

    // ------------------------------------------------------------------ yardimcilar
    private fun writeHeaders(out: OutputStream, code: Int, contentType: String) {
        val reason = if (code == 200) "OK" else "Error"
        val head = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: $contentType\r\n" +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.UTF_8))
    }

    private fun sendText(out: OutputStream, contentType: String, body: String, code: Int = 200) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = if (code == 200) "OK" else "Error"
        val head = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: $contentType; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.UTF_8))
        out.write(bytes)
    }

    private fun sendHtml(out: OutputStream, html: String) =
        sendText(out, "text/html", html)

    private fun escapeHtml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    /** Cihazin LAN IPv4 adresini bulur (Wi-Fi/Ethernet oncelikli). */
    fun lanIpAddress(): String? {
            var fallback: String? = null
            val ifaces = try {
                NetworkInterface.getNetworkInterfaces().toList()
            } catch (e: Exception) {
                emptyList()
            }
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val name = iface.displayName.lowercase()
                        if (name.contains("wlan") || name.contains("eth") || name.contains("ap")) {
                            return addr.hostAddress
                        }
                        if (fallback == null) fallback = addr.hostAddress
                    }
                }
            }
            return fallback
        }
}
