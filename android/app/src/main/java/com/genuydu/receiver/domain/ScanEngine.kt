package com.genuydu.receiver.domain

import android.content.Context
import android.net.Uri
import com.genuydu.receiver.data.Channel
import com.genuydu.receiver.data.Presets
import com.genuydu.receiver.data.SourceType
import com.genuydu.receiver.data.Transponder
import com.genuydu.receiver.data.UyduDb
import com.genuydu.receiver.usb.UsbTsStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

enum class ScanProvider { VIRTUAL, TS_FILE, SATIP, USB, SDR_IQ }

data class ScanProgress(
    val currentTransponder: String = "",
    val foundChannels: Int = 0,
    val message: String = "",
    val running: Boolean = true
)

/**
 * Kanal tarama motoru. Dort kaynak destekler:
 *  1) VIRTUAL : tuner'siz ornek tarama (hazir frekans listesindeki kanallari uretir)
 *  2) TS_FILE : .ts dosyasini PAT/PMT/SDT ile cozer (internetsiz, her tablette calisir)
 *  3) SATIP   : evdeki SAT>IP sunucusuna tune olur, RTP/UDP TS akisini cozer
 *  4) USB     : USB tuner'dan bulk TS okur, cozer (cihaza/stream moduna bagli)
 *
 * Tum tarama isleri arka planda thread'de kosar; geri cagirma UI thread'ine
 * cagrana aittir (ekran tarafinda Handler ile postalanir).
 */
class ScanEngine(private val db: UyduDb) {

    val cancelled = AtomicBoolean(false)

    fun scanVirtual(
        transponders: List<Transponder>,
        onProgress: (ScanProgress) -> Unit
    ) {
        Thread {
            var found = 0
            for (tp in transponders) {
                if (cancelled.get()) break
                onProgress(ScanProgress(tp.displayName, found, "Taranıyor: ${tp.displayName}"))
                Thread.sleep(450)
                for (name in Presets.virtualChannelsFor(tp)) {
                    if (cancelled.get()) break
                    db.upsertScannedChannel(
                        Channel(
                            number = db.maxChannelNumber() + 1,
                            name = name,
                            satelliteId = tp.satelliteId,
                            transponderId = tp.id,
                            source = SourceType.VIRTUAL
                        )
                    )
                    found++
                }
                onProgress(ScanProgress(tp.displayName, found, "Bulundu: $found kanal"))
            }
            onProgress(
                ScanProgress(
                    message = if (cancelled.get()) "Tarama iptal edildi ($found kanal bulundu)"
                    else "Tarama bitti: $found kanal bulundu",
                    foundChannels = found,
                    running = false
                )
            )
        }.apply { isDaemon = true; name = "scan-virtual" }.start()
    }

    fun scanTsFile(
        context: Context,
        transponder: Transponder,
        uri: Uri,
        inputStream: InputStream,
        onProgress: (ScanProgress) -> Unit
    ) {
        Thread {
            var found = 0
            onProgress(ScanProgress(transponder.displayName, 0, "TS dosyası çözülüyor..."))
            try {
                val parser = TsParser()
                val buf = ByteArray(64 * 1024)
                var totalBytes = 0L
                while (true) {
                    if (cancelled.get()) break
                    val n = inputStream.read(buf)
                    if (n < 0) break
                    if (n == 0) continue
                    parser.feed(buf.copyOfRange(0, n))
                    totalBytes += n
                }
                found = persistServices(
                    transponder, parser.channelList(), SourceType.TS_FILE,
                    fileUri = uri.toString()
                )
                onProgress(
                    ScanProgress(
                        transponder.displayName, found,
                        "Dosya çözüldü ($totalBytes bayt): $found kanal",
                        running = false
                    )
                )
            } catch (e: Exception) {
                onProgress(
                    ScanProgress(
                        transponder.displayName, 0,
                        "Hata: ${e.message ?: "dosya okunamadı"}", running = false
                    )
                )
            } finally {
                runCatching { inputStream.close() }
            }
        }.apply { isDaemon = true; name = "scan-tsfile" }.start()
    }

    fun scanSatIp(
        transponders: List<Transponder>,
        host: String,
        port: Int,
        secondsPerTransponder: Int = 8,
        onProgress: (ScanProgress) -> Unit
    ) {
        Thread {
            var found = 0
            val tuner = SatIpTuner(host, port)
            onProgress(ScanProgress(message = "SAT>IP sunucusuna bağlanılıyor: $host:$port"))
            if (!tuner.probe()) {
                onProgress(
                    ScanProgress(
                        message = "SAT>IP sunucusuna ulaşılamadı ($host:$port). " +
                            "Aynı Wi-Fi/LAN'da olduğunuzu ve sunucunun açık olduğunu kontrol edin.",
                        running = false
                    )
                )
                return@Thread
            }
            for (tp in transponders) {
                if (cancelled.get()) break
                onProgress(ScanProgress(tp.displayName, found, "Tune olunuyor: ${tp.displayName}"))
                val parser = TsParser()
                val ok = tuner.capture(tp, secondsPerTransponder, cancelled) { chunk ->
                    parser.feed(chunk)
                }
                if (!ok) {
                    onProgress(ScanProgress(tp.displayName, found, "Sinyal yok: ${tp.displayName}"))
                    continue
                }
                val n = persistServices(
                    tp, parser.channelList(), SourceType.SATIP,
                    streamUrl = SatIpUrl.build(host, port, tp)
                )
                found += n
                onProgress(ScanProgress(tp.displayName, found, "Bulundu: $found kanal"))
            }
            onProgress(
                ScanProgress(
                    message = if (cancelled.get()) "Tarama iptal edildi ($found kanal)"
                    else "SAT>IP taraması bitti: $found kanal",
                    foundChannels = found,
                    running = false
                )
            )
        }.apply { isDaemon = true; name = "scan-satip" }.start()
    }

    fun scanUsb(
        transponders: List<Transponder>,
        stream: UsbTsStream,
        secondsPerTransponder: Int = 10,
        onProgress: (ScanProgress) -> Unit
    ) {
        Thread {
            var found = 0
            stream.start()
            // ilk verinin gelmesi icin kisa bekleme
            Thread.sleep(800)
            for (tp in transponders) {
                if (cancelled.get()) break
                onProgress(ScanProgress(tp.displayName, found, "USB dinleniyor: ${tp.displayName}"))
                stream.beginCapture()
                Thread.sleep(secondsPerTransponder * 1000L)
                val bytes = stream.endCapture()
                if (bytes.isEmpty()) {
                    onProgress(ScanProgress(tp.displayName, found, "Veri alınamadı (tuner stream modunda olmayabilir)"))
                    continue
                }
                val parser = TsParser()
                parser.feed(bytes)
                val n = persistServices(tp, parser.channelList(), SourceType.USB)
                found += n
                onProgress(ScanProgress(tp.displayName, found, "Bulundu: $found kanal"))
            }
            onProgress(
                ScanProgress(
                    message = if (cancelled.get()) "Tarama iptal edildi ($found kanal)"
                    else "USB taraması bitti: $found kanal",
                    foundChannels = found,
                    running = false
                )
            )
        }.apply { isDaemon = true; name = "scan-usb" }.start()
    }

    /**
     * SDR spektrum taramasi: IQ dosyasindaki tasiyicilari bulur, RF frekansina
     * cevirir ve transponder olarak kaydeder.
     *
     * RF = LO + IF, IF merkez = fs/2 + merkezOfset. Ornegin LO=10600 MHz,
     * IF=1194 MHz -> RF 11794 MHz. Sembol orani banttan tahmin edilir
     * (SR ~ bant/1.2). Polarizasyon spektrumdan bilinemez; varsayilan V.
     */
    fun scanIqFile(
        inputStream: InputStream,
        satelliteId: Long,
        loMHz: Int,
        fsHz: Double,
        onProgress: (ScanProgress) -> Unit
    ) {
        Thread {
            onProgress(ScanProgress(message = "SDR spektrumu çözümleniyor..."))
            try {
                val (re, im) = SdrSpectrumScanner.readIqInt16(inputStream)
                val carriers = SdrSpectrumScanner.scan(re, im, fsHz)
                val existing = db.transponders(satelliteId)
                var added = 0
                for (c in carriers) {
                    if (cancelled.get()) break
                    val ifHz = fsHz / 2.0 + c.centerOffsetHz
                    val rfMHz = ((loMHz * 1_000_000.0 + ifHz) / 1_000_000.0).let { Math.round(it).toInt() }
                    if (rfMHz !in 9000..14000) continue
                    val srKs = Math.round(c.bandwidthHz * 0.85 / 1000.0).toInt().coerceAtLeast(1000)
                    if (existing.any { Math.abs(it.freqMhz - rfMHz) <= 1 }) continue
                    db.insertTransponder(
                        Transponder(
                            satelliteId = satelliteId,
                            freqMhz = rfMHz,
                            polarization = com.genuydu.receiver.data.Polarization.V,
                            symbolRate = srKs,
                            fec = com.genuydu.receiver.data.Fec.AUTO,
                            name = "SDR bulumu (SNR ${String.format("%.0f", c.snrDb)} dB)"
                        )
                    )
                    added++
                    onProgress(ScanProgress("$rfMHz MHz", added, "Bulundu: $rfMHz MHz (SR ~$srKs)"))
                }
                onProgress(
                    ScanProgress(
                        message = if (cancelled.get()) "SDR tarama iptal edildi ($added transponder)"
                        else "SDR tarama bitti: $added transponder frekanslara eklendi. " +
                            "Şimdi bunları normal (SAT>IP/USB) taramayla tarayın.",
                        foundChannels = added,
                        running = false
                    )
                )
            } catch (e: Exception) {
                onProgress(
                    ScanProgress(
                        message = "SDR tarama hatası: ${e.message ?: "IQ okunamadı"}",
                        running = false
                    )
                )
            } finally {
                runCatching { inputStream.close() }
            }
        }.apply { isDaemon = true; name = "scan-sdr" }.start()
    }

    /** TsParser sonucunu veritabanina yazar; eklenen/guncellenen kanal sayisini doner. */
    private fun persistServices(
        tp: Transponder,
        services: List<TsParser.Service>,
        source: SourceType,
        streamUrl: String? = null,
        fileUri: String? = null
    ): Int {
        var count = 0
        for (svc in services) {
            if (svc.serviceType == 2) continue // radyo servisi: v1'de TV listesine almiyoruz
            db.upsertScannedChannel(
                Channel(
                    number = db.maxChannelNumber() + 1,
                    name = svc.name.ifBlank { "Kanal ${svc.serviceId}" },
                    satelliteId = tp.satelliteId,
                    transponderId = tp.id,
                    serviceId = svc.serviceId,
                    pmtPid = svc.pmtPid,
                    videoPid = svc.videoPid,
                    audioPid = svc.audioPid,
                    provider = svc.provider,
                    source = source,
                    streamUrl = streamUrl,
                    fileUri = fileUri,
                    nowEvent = svc.nowEvent,
                    nextEvent = svc.nextEvent
                )
            )
            count++
        }
        return count
    }

    fun cancel() {
        cancelled.set(true)
    }

    fun resetCancel() {
        cancelled.set(false)
    }
}
