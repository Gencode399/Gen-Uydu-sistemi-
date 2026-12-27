package com.genuydu.receiver.server

import android.content.Context
import android.net.Uri
import com.genuydu.receiver.data.SourceType
import com.genuydu.receiver.data.UyduDb
import com.genuydu.receiver.protocol.GenLp
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.Socket
import java.net.URL

/**
 * GenLP sunucusu (TCP 9090).
 *
 * Kendi ozel protokolumuzle TV istemcisine konusur:
 *  HELLO -> HELLO_ACK, CHANNEL_LIST_REQ -> CHANNEL_LIST (JSON),
 *  STREAM_OPEN -> STREAM_DATA cerceveleri (TS) ya da PLAY_URL (SAT>IP RTSP).
 *
 * HTTP tabanli LocalTvServer'in yaninda calisir; TV uygulamasi hangisini
 * isterse onu kullanir. Betim: docs/GENUZ-ALTYAPI.md
 */
class GenLpServer(
    private val context: Context,
    private val db: UyduDb,
    private val port: Int = DEFAULT_PORT
) {
    companion object {
        const val DEFAULT_PORT = 9090
    }

    @Volatile
    var running: Boolean = false
        private set

    private var serverSocket: ServerSocket? = null

    fun start(): Boolean {
        if (running) return true
        val ss = try {
            ServerSocket(port).apply { reuseAddress = true }
        } catch (e: Exception) {
            return false
        }
        serverSocket = ss
        running = true
        Thread {
            while (running) {
                val client = try {
                    ss.accept()
                } catch (e: Exception) {
                    break
                }
                Thread { handleClient(client) }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true; name = "genlp-server" }.start()
        return true
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun handleClient(client: Socket) {
        val decoder = GenLp.Decoder()
        var seqCounter = 1000
        try {
            val input = client.getInputStream()
            val out = client.getOutputStream()
            val buf = ByteArray(8192)
            fun send(type: Int, payload: ByteArray) {
                synchronized(out) {
                    out.write(GenLp.encode(type, seqCounter++, payload))
                    out.flush()
                }
            }
            loop@ while (true) {
                val n = try {
                    input.read(buf)
                } catch (e: Exception) {
                    break
                }
                if (n < 0) break
                val frames = try {
                    decoder.feed(buf.copyOfRange(0, n))
                } catch (e: GenLp.GenLpException) {
                    send(GenLp.T_ERROR, e.message?.toByteArray(Charsets.UTF_8) ?: byteArrayOf())
                    break
                }
                for (frame in frames) {
                    when (frame.msgType) {
                        GenLp.T_HELLO -> {
                            send(GenLp.T_HELLO_ACK, "GenUydu".toByteArray(Charsets.UTF_8))
                        }
                        GenLp.T_CHANNEL_LIST_REQ -> {
                            send(GenLp.T_CHANNEL_LIST, channelsJson().toByteArray(Charsets.UTF_8))
                        }
                        GenLp.T_STREAM_OPEN -> {
                            if (frame.payload.size < 4) {
                                send(GenLp.T_ERROR, "gecersiz STREAM_OPEN".toByteArray(Charsets.UTF_8))
                                continue
                            }
                            val number = GenLp.u32be(frame.payload, 0)
                            val channel = db.channels().firstOrNull { it.number == number }
                            if (channel == null) {
                                send(GenLp.T_ERROR, "kanal bulunamadi: $number".toByteArray(Charsets.UTF_8))
                                continue
                            }
                            streamChannel(channel, ::send)
                        }
                        else -> {
                            send(GenLp.T_ERROR, "bilinmeyen tip: ${frame.msgType}".toByteArray(Charsets.UTF_8))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            // istemci kapatti
        } finally {
            runCatching { client.close() }
        }
    }

    private fun streamError(send: (Int, ByteArray) -> Unit, msg: String) =
        send(GenLp.T_ERROR, msg.toByteArray(Charsets.UTF_8))

    private fun streamChannel(
        channel: com.genuydu.receiver.data.Channel,
        send: (Int, ByteArray) -> Unit
    ) {
        fun dataFrame(bytes: ByteArray, offset: Int, length: Int) {
            val payload = ByteArray(4 + length)
            payload[0] = (channel.number shr 24).toByte()
            payload[1] = (channel.number shr 16).toByte()
            payload[2] = (channel.number shr 8).toByte()
            payload[3] = channel.number.toByte()
            System.arraycopy(bytes, offset, payload, 4, length)
            send(GenLp.T_STREAM_DATA, payload)
        }
        fun endFrame() {
            val payload = ByteArray(5)
            payload[0] = (channel.number shr 24).toByte()
            payload[1] = (channel.number shr 16).toByte()
            payload[2] = (channel.number shr 8).toByte()
            payload[3] = channel.number.toByte()
            payload[4] = 0
            send(GenLp.T_STREAM_END, payload)
        }

        when (channel.source) {
            SourceType.TS_FILE -> {
                val uriText = channel.fileUri
                if (uriText.isNullOrBlank()) {
                    streamError(send, "dosya adresi yok")
                    return
                }
                try {
                    val ins = context.contentResolver.openInputStream(Uri.parse(uriText))
                    if (ins == null) {
                        streamError(send, "dosya acilamadi")
                        return
                    }
                    ins.use { input ->
                        val chunk = ByteArray(188 * 7)
                        while (true) {
                            val n = input.read(chunk)
                            if (n < 0) break
                            if (n > 0) dataFrame(chunk, 0, n)
                        }
                    }
                    endFrame()
                } catch (e: Exception) {
                    streamError(send, "dosya okunamadi: ${e.message}")
                }
            }
            SourceType.HTTP -> {
                val url = channel.streamUrl
                if (url.isNullOrBlank()) {
                    streamError(send, "adres yok")
                    return
                }
                try {
                    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 8000
                        readTimeout = 30000
                        instanceFollowRedirects = true
                    }
                    try {
                        val input = conn.inputStream
                        val chunk = ByteArray(188 * 7)
                        while (true) {
                            val n = input.read(chunk)
                            if (n < 0) break
                            if (n > 0) dataFrame(chunk, 0, n)
                        }
                        endFrame()
                    } finally {
                        conn.disconnect()
                    }
                } catch (e: Exception) {
                    streamError(send, "akis hatasi: ${e.message}")
                }
            }
            SourceType.SATIP -> {
                val url = channel.streamUrl
                if (url.isNullOrBlank()) {
                    streamError(send, "SAT>IP adresi yok")
                    return
                }
                val payload = ByteArray(4) + url.toByteArray(Charsets.UTF_8)
                payload[0] = (channel.number shr 24).toByte()
                payload[1] = (channel.number shr 16).toByte()
                payload[2] = (channel.number shr 8).toByte()
                payload[3] = channel.number.toByte()
                send(GenLp.T_PLAY_URL, payload)
            }
            else -> streamError(send, "bu kanal icin dogrudan akis yok (${channel.source.name})")
        }
    }

    private fun channelsJson(): String {
        val root = JSONObject()
        val arr = JSONArray()
        for (ch in db.channels()) {
            val o = JSONObject()
            o.put("number", ch.number)
            o.put("name", ch.name)
            o.put("provider", ch.provider)
            o.put("source", ch.source.name)
            o.put("now", ch.nowEvent)
            if (ch.source == SourceType.SATIP && !ch.streamUrl.isNullOrBlank()) {
                o.put("url", ch.streamUrl)
            }
            arr.put(o)
        }
        root.put("channels", arr)
        return root.toString()
    }
}
