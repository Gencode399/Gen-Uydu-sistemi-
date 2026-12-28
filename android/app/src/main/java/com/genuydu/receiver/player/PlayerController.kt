package com.genuydu.receiver.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.genuydu.receiver.data.Channel
import com.genuydu.receiver.data.SourceType
import com.genuydu.receiver.usb.QueueDataSource
import com.genuydu.receiver.usb.UsbTsStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ExoPlayer yoneticisi. Kanal kaynagina gore dogru MediaSource'u secer:
 *  - SATIP   -> RTSP (SAT>IP sunucusu)
 *  - USB     -> kuyruktan canli TS (QueueDataSource)
 *  - TS_FILE -> content:// uzerinden Progressive (TS/MP4)
 *  - HTTP    -> HLS (.m3u8) veya Progressive
 *  - VIRTUAL -> oynatici durur; ekranda "sanal mod" karti gosterilir
 *               (sahte goruntu uretmek yerine durust davranir)
 */
class PlayerController(context: Context) {

    private val appContext = context.applicationContext
    val player: ExoPlayer = ExoPlayer.Builder(appContext).build()

    /** Su an calan kanal gercek medyaya mi sahip? */
    var hasRealMedia: Boolean = false
        private set

    private var usbStream: UsbTsStream? = null

    fun playChannel(channel: Channel) {
        stopUsb()
        hasRealMedia = false
        when (channel.source) {
            SourceType.SATIP -> {
                val url = channel.streamUrl ?: run {
                    player.stop()
                    return
                }
                val source = RtspMediaSource.Factory().createMediaSource(MediaItem.fromUri(url))
                player.setMediaSource(source)
                player.prepare()
                player.play()
                hasRealMedia = true
            }
            SourceType.TS_FILE -> {
                val uri = channel.fileUri?.let { Uri.parse(it) } ?: run {
                    player.stop()
                    return
                }
                val factory = DefaultDataSource.Factory(appContext)
                val source = ProgressiveMediaSource.Factory(factory)
                    .createMediaSource(MediaItem.fromUri(uri))
                player.setMediaSource(source)
                player.prepare()
                player.play()
                hasRealMedia = true
            }
            SourceType.HTTP -> {
                val url = channel.streamUrl ?: run {
                    player.stop()
                    return
                }
                val httpFactory = DefaultHttpDataSource.Factory()
                val source = if (url.contains(".m3u8")) {
                    HlsMediaSource.Factory(httpFactory).createMediaSource(MediaItem.fromUri(url))
                } else {
                    ProgressiveMediaSource.Factory(httpFactory)
                        .createMediaSource(MediaItem.fromUri(url))
                }
                player.setMediaSource(source)
                player.prepare()
                player.play()
                hasRealMedia = true
            }
            SourceType.USB -> {
                // USB kanallari icin akis, kullanici USB cihaz secip baslatinca acilir.
                player.stop()
            }
            SourceType.VIRTUAL -> {
                player.stop()
            }
        }
    }

    /** Canli USB TS akisini oynatmaya basla (UsbTsStream kuyrugundan). */
    fun playUsbStream(stream: UsbTsStream) {
        stopUsb()
        usbStream = stream
        stream.start()
        val factory = ProgressiveMediaSource.Factory {
            QueueDataSource(stream.queue, stream.finished)
        }
        val source = factory.createMediaSource(MediaItem.fromUri("usbts://live"))
        player.setMediaSource(source)
        player.prepare()
        player.play()
        hasRealMedia = true
    }

    /**
     * Kendi DVB-S2 çekirdeğimizin ürettiği canlı TS kuyruğunu oynatır
     * (internetsiz yol: RTL-SDR IQ -> demodülasyon -> bu kuyruk).
     */
    fun playLiveQueue(queue: LinkedBlockingQueue<ByteArray>, finished: AtomicBoolean) {
        stopUsb()
        val factory = ProgressiveMediaSource.Factory {
            QueueDataSource(queue, finished)
        }
        val source = factory.createMediaSource(MediaItem.fromUri("dvbs2://live"))
        player.setMediaSource(source)
        player.prepare()
        player.play()
        hasRealMedia = true
    }

    fun stop() {
        player.stop()
        hasRealMedia = false
    }

    private fun stopUsb() {
        usbStream?.stop()
        usbStream = null
    }

    fun release() {
        stopUsb()
        player.release()
    }
}
