package com.genuydu.receiver.domain

import android.content.Context
import android.hardware.usb.UsbDevice
import com.genuydu.receiver.data.Fec
import com.genuydu.receiver.data.Polarization
import com.genuydu.receiver.data.Transponder
import com.genuydu.receiver.data.UyduDb
import com.genuydu.receiver.usb.Rtl2832Math
import com.genuydu.receiver.usb.RtlSdrDriver
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/** RTL-SDR bulk IQ baytlarini (uint8 I,Q,ciftleri) float dizilerine cevirir. */
fun iqBytesToFloats(data: ByteArray): Pair<FloatArray, FloatArray> {
    val n = data.size / 2
    val re = FloatArray(n)
    val im = FloatArray(n)
    for (i in 0 until n) {
        re[i] = (data[2 * i].toInt() and 0xFF).toFloat() - 127.5f
        im[i] = (data[2 * i + 1].toInt() and 0xFF).toFloat() - 127.5f
    }
    return re to im
}

/**
 * RTL-SDR cihaziyla canli spektrum taramasi: LNB IF bandini (950-2150 MHz)
 * adim adim ornekler, her adimda FFT ile tasiyici bulur, bulunanlari
 * transponder olarak kaydeder (RF = LNB LO + IF; varsayilan LO 10.6 GHz).
 *
 * Bu yol DVB-S2 demodulasyonu YAPMAZ; yalnizca "sinyal var mi, hangi
 * frekansta" sorusunu yanitlar. Kanal cozumu SAT>IP/USB tuner yoluyladir.
 */
class SdrLiveScanner(private val db: UyduDb) {

    val cancelled = AtomicBoolean(false)

    fun cancel() {
        cancelled.set(true)
    }

    fun scanBand(
        context: Context,
        device: UsbDevice,
        satelliteId: Long,
        loStartMhz: Int = 950,
        loEndMhz: Int = 2150,
        loMHz: Int = 10600,
        fsHz: Int = 2400000,
        gainTenths: Int? = null,
        externalCancelled: AtomicBoolean? = null,
        onProgress: (ScanProgress) -> Unit
    ) {
        Thread {
            cancelled.set(false)
            fun alive() = !cancelled.get() && !(externalCancelled?.get() ?: false)
            onProgress(ScanProgress(message = "RTL-SDR açılıyor: ${device.productName ?: "USB cihaz"}"))
            var driver: RtlSdrDriver? = null
            try {
                val d = RtlSdrDriver.open(context, device)
                if (d == null) {
                    onProgress(ScanProgress(message = "USB baglantisi acilamadi (izin, OTG veya cihaz sorunu).", running = false))
                    return@Thread
                }
                driver = d
                d.open()
                if (d.setSampleRate(fsHz) != 0) {
                    onProgress(ScanProgress(message = "Gecersiz ornekleme hizi: $fsHz Hz", running = false))
                    return@Thread
                }
                onProgress(
                    ScanProgress(
                        message = "Tuner algilandi: ${d.tunerDetected} (${d.tunerProbeInfo}). " +
                            "IF bandi taraniyor: $loStartMhz-$loEndMhz MHz..."
                    )
                )

                val known = db.transponders(satelliteId).map { it.freqMhz }.toMutableSet()
                val stepHz = (fsHz * 0.9).toInt()
                var added = 0
                var steps = 0
                var centerHz = loStartMhz * 1_000_000 + fsHz / 2
                val endHz = loEndMhz * 1_000_000

                while (centerHz <= endHz && alive()) {
                    steps++
                    val baos = ByteArrayOutputStream(4 * 1024 * 1024)
                    d.captureIq(centerHz, fsHz, gainTenths, 350) { chunk ->
                        if (baos.size() < 8 * 1024 * 1024) baos.write(chunk)
                    }
                    val bytes = baos.toByteArray()
                    if (bytes.size >= 16384) {
                        val (re, im) = iqBytesToFloats(bytes)
                        val carriers = SdrSpectrumScanner.scan(re, im, fsHz.toDouble())
                        for (c in carriers) {
                            if (!alive()) break
                            val ifHz = centerHz + c.centerOffsetHz
                            val rfMHz = Math.round((loMHz * 1_000_000.0 + ifHz) / 1_000_000.0).toInt()
                            if (rfMHz !in 3400..14000) continue
                            if (known.any { Math.abs(it - rfMHz) <= 1 }) continue
                            val srKs = Math.round(c.bandwidthHz * 0.85 / 1000.0).toInt().coerceAtLeast(1000)
                            db.insertTransponder(
                                Transponder(
                                    satelliteId = satelliteId,
                                    freqMhz = rfMHz,
                                    polarization = Polarization.V,
                                    symbolRate = srKs,
                                    fec = Fec.AUTO,
                                    name = "Canlı SDR (IF ${"%.1f".format(ifHz / 1e6)} MHz, SNR ${"%.0f".format(c.snrDb)} dB)"
                                )
                            )
                            known.add(rfMHz)
                            added++
                            onProgress(
                                ScanProgress(
                                    currentTransponder = "$rfMHz MHz",
                                    foundChannels = added,
                                    message = "Canlı SDR bulumu: $rfMHz MHz (SR ~$srKs, SNR ${"%.0f".format(c.snrDb)} dB)"
                                )
                            )
                        }
                    }
                    if (steps % 8 == 0) {
                        onProgress(
                            ScanProgress(
                                currentTransponder = "${centerHz / 1_000_000} MHz IF",
                                foundChannels = added,
                                message = "Taranıyor: IF ${centerHz / 1_000_000} MHz (adım $steps)"
                            )
                        )
                    }
                    centerHz += stepHz
                }

                onProgress(
                    ScanProgress(
                        message = if (!alive()) "Canlı SDR tarama iptal edildi ($added transponder)"
                        else "Canlı SDR tarama bitti: $added transponder eklendi. " +
                            "Şimdi bunları SAT>IP/USB taramasıyla tarayın.",
                        foundChannels = added,
                        running = false
                    )
                )
            } catch (e: Exception) {
                onProgress(ScanProgress(message = "Canlı SDR hatası: ${e.message}", running = false))
            } finally {
                driver?.let {
                    runCatching { it.close() }
                    runCatching { it.closeConnection() }
                }
            }
        }.apply { isDaemon = true; name = "scan-live-sdr" }.start()
    }
}

/**
 * Hizli baglanti testi: cihazi acar, tuneri yoklar, 2.4 MHz'de 1090 MHz'e
 * (IF bandi ortasi) tune olur, 0.5 sn IQ yakalar ve ozet doner.
 * Ayarlar ekranindaki "Baglan ve Test Et" butonu bunu kullanir.
 */
fun testRtlSdrDevice(context: Context, device: UsbDevice): String {
    var driver: RtlSdrDriver? = null
    return try {
        val d = RtlSdrDriver.open(context, device)
            ?: return "USB bağlantısı açılamadı (izin/OTG/arüz?)."
        driver = d
        d.open()
        val sr = d.setSampleRate(2400000)
        if (sr != 0) return "Örnekleme hızı ayarlanamadı."
        d.setCenterFreq(1090000000)
        var bytes = 0L
        val stats = d.captureIq(1090000000, 2400000, null, 500) { chunk -> bytes += chunk.size }
        val gains = Rtl2832Math.usableGains()
        buildString {
            append("Bağlantı OK. ")
            append("Tuner algılandı: ${d.tunerDetected} (${d.tunerProbeInfo}). ")
            append("PLL kilidi: ${stats.pllLock}. ")
            append("IF frekansı: ${stats.ifFreq} Hz. ")
            append("Gerçek örnekleme hızı: ${stats.actualRate} Hz. ")
            append("0,5 sn'de ${stats.bytes} bayt IQ (hata: ${stats.errors}). ")
            append("Kazanç seçenekleri: ${gains.size} kademe (${gains.first() / 10.0}..${gains.last() / 10.0} dB).")
            if (!d.tunerDetected) append(" Not: tuner kimliği eşleşmedi; klon çubuk olabilir, yine de IQ akıyorsa sorun yok.")
        }
    } catch (e: Exception) {
        "SDR test hatası: ${e.message}"
    } finally {
        driver?.let {
            runCatching { it.close() }
            runCatching { it.closeConnection() }
        }
    }
}
