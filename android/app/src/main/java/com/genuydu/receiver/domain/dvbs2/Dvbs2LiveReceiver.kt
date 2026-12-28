package com.genuydu.receiver.domain.dvbs2

import android.content.Context
import android.hardware.usb.UsbDevice
import android.util.Log
import com.genuydu.receiver.domain.TsParser
import com.genuydu.receiver.domain.iqBytesToFloats
import com.genuydu.receiver.usb.RtlSdrDriver
import java.io.ByteArrayOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Kendi DVB-S2 alıcımız: RTL-SDR IQ akışı -> Dvbs2Rx.demodulate -> TS kuyruğu.
 *
 * İnternet gerekmez: çanak + LNB koaksiyel çıkışından RTL-SDR ile IF/IQ alınır,
 * çözülen TS hem [TsParser]'a (kanal keşfi) hem oynatıcı kuyruğuna verilir.
 * ExoPlayer bu kuyruğu ProgressiveMediaSource üzerinden oynatır.
 *
 * Sınırlama (dürüstlük): RTL-SDR anlık bant genişliği ~3,2 MHz olduğundan
 * yalnızca düşük sembol hızlı taşıyıcılar (≤ ~1,5 Msps) bu yolla çözülebilir.
 * Yüksek hızlı transponderlar için SAT>IP yolu (yerel ağ, yine internetsiz)
 * kullanılır.
 */
class Dvbs2LiveReceiver(
    private val context: Context,
    private val device: UsbDevice,
    private val config: LiveConfig
) {
    data class LiveConfig(
        /** LNB IF merkez frekansı (Hz), örn. 1194 MHz */
        val ifFreqHz: Int,
        /** Örnekleme hızı (Hz) — geçerli RTL-SDR oranı olmalı */
        val fsHz: Int,
        /** Sembol oranı (Hz) */
        val srHz: Int,
        val gainTenths: Int? = null,
        /** MODCOD etiketi: "3/4" gibi */
        val rateLabel: String = "3/4",
        /** Her yakalama bloğu süresi (ms) */
        val blockMs: Long = 2500,
        val maxFramesPerBlock: Int = -1
    )

    /** Oynatıcıya giden TS bayt kuyruğu (188×14'lük parçalar). */
    val queue = LinkedBlockingQueue<ByteArray>()
    val finished = AtomicBoolean(false)

    @Volatile
    var status: String = "hazir"
        private set

    @Volatile
    var framesDecoded: Int = 0
        private set

    /** Gelen TS üzerinden canlı kanal keşfi. */
    val tsParser = TsParser()

    fun channels(): List<TsParser.Service> = tsParser.channelList()

    private val cancelled = AtomicBoolean(false)
    private var thread: Thread? = null

    fun start() {
        if (thread != null) return
        finished.set(false)
        cancelled.set(false)
        thread = Thread({ runLoop() }, "dvbs2-live").apply { isDaemon = true }
        thread?.start()
    }

    fun stop() {
        cancelled.set(true)
        finished.set(true)
    }

    private fun runLoop() {
        var driver: RtlSdrDriver? = null
        try {
            driver = RtlSdrDriver.open(context, device)
            if (driver == null) {
                status = "RTL-SDR açılamadı (izin/sürücü sorunu)"
                return
            }
            status = "IQ yakalanıyor: IF ${config.ifFreqHz / 1_000_000} MHz, " +
                "FS ${config.fsHz / 1000} kHz, SR ${config.srHz / 1000} ksym/s, MODCOD ${config.rateLabel}"
            while (!cancelled.get()) {
                val baos = ByteArrayOutputStream()
                driver.captureIq(
                    config.ifFreqHz, config.fsHz, config.gainTenths,
                    config.blockMs, cancelled
                ) { chunk -> baos.write(chunk) }
                val raw = baos.toByteArray()
                if (raw.isEmpty()) {
                    if (cancelled.get()) break
                    continue
                }
                val (fre, fim) = iqBytesToFloats(raw)
                val re = DoubleArray(fre.size) { fre[it].toDouble() }
                val im = DoubleArray(fim.size) { fim[it].toDouble() }
                val res = Dvbs2Rx.demodulate(
                    re, im, config.fsHz, config.srHz, config.rateLabel,
                    maxFrames = config.maxFramesPerBlock
                )
                val ts = res.tsBytes
                if (ts.isNotEmpty()) {
                    tsParser.feed(ts)
                    var off = 0
                    while (off < ts.size) {
                        val n = minOf(CHUNK, ts.size - off)
                        queue.offer(ts.copyOfRange(off, off + n))
                        off += n
                    }
                    framesDecoded += res.stats.frames
                }
                status = "kare=${res.stats.frames} toplam=$framesDecoded " +
                    "CFO=${res.stats.cfoHz.toInt()}Hz senkron=${res.stats.syncCorr.toInt()} " +
                    "pilot=${res.stats.pilots} LDPC-hatası=${res.stats.ldpcFail}"
                Log.d(TAG, status)
            }
        } catch (e: Exception) {
            status = "hata: ${e.message}"
            Log.w(TAG, "alıcı döngüsü bitti: ${e.message}")
        } finally {
            runCatching { driver?.close() }
            finished.set(true)
            thread = null
        }
    }

    companion object {
        private const val TAG = "Dvbs2LiveReceiver"
        private const val CHUNK = 188 * 14

        /** Sembol oranına uygun örnekleme hızı (RTL-SDR geçerli aralığında). */
        fun sampleRateFor(srHz: Int): Int =
            (srHz * 2).coerceIn(900_001, 3_000_000)

        /** Transponder frekansından LNB IF merkez frekansı (Hz). */
        fun ifFreqHz(freqMhz: Int): Int {
            val loMhz = if (freqMhz < 11700) 9750 else 10600
            return (freqMhz - loMhz) * 1_000_000
        }
    }
}
