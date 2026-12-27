package com.genuydu.receiver.usb

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import java.util.concurrent.atomic.AtomicBoolean

/**
 * RTL2832U + R820T/R828D tuner surucusu — librtlsdr'nin (rtl-sdr-blog)
 * Android USB Host tasimasi. Tum register yazmalari, PLL/kazanc hesaplarinin
 * birebir aynisidir (bkz. tools/rtl2832u.py + test_rtlsdr.py ayni mantik).
 *
 * USB kontrol transferi bicimi (librtlsdr ile ayni):
 *  - CTRL_IN  = 0x80|0x40 = 0xC0, CTRL_OUT = 0x40, request = 0, timeout 300 ms
 *  - yazma: index = (block << 8) | 0x10, value = register adresi
 *  - okuma: index = (block << 8)
 *  - demod: index = page, value = (addr << 8) | 0x20
 *  - I2C (tuner): blok 6; ilk veri bayti = register adresi; okumalar bit-tersine.
 *
 * Bu surucu yalnizca spektrumu/ IQ yakalar. LNB IF bandini (950-2150 MHz)
 * RTL-SDR Blog V4 gibi genis bantli cubuklar + uygun LNB akisiyle gorebilir;
 * uydu sinyalinin DVB-S2 demodulasyonu ayri SAT>IP/USB tuner yoludur.
 */
object Rtl2832Math {

    const val RTL_XTAL = 28_800_000
    const val TWO_POW22 = 1L shl 22
    const val R820T_I2C_ADDR = 0x34
    const val R828D_I2C_ADDR = 0x74
    const val R82XX_CHECK_VAL = 0x69

    val FIR_DEFAULT = intArrayOf(
        -54, -36, -41, -40, -32, -14, 14, 53,
        101, 156, 215, 273, 327, 372, 404, 421
    )

    /** R820T register ilk degerleri (0x05..0x1f) — r82xx_init_array. */
    val INIT_ARRAY = intArrayOf(
        0x83, 0x30, 0x75, 0xc0, 0x40, 0xd6, 0x6c, 0xf5, 0x63, 0x75, 0x68,
        0x6c, 0x83, 0x80, 0x00, 0x0f, 0x00, 0xc0, 0x30, 0x48, 0xcc, 0x60,
        0x00, 0x54, 0xae, 0x4a, 0xc0
    )

    data class FreqRange(
        val startMhz: Int, val openD: Int, val rfMux: Int, val tfC: Int,
        val cap20p: Int, val cap10p: Int, val cap0p: Int
    )

    /** r82xx freq_ranges tablosu (MHz baslangiclarina gore). */
    val FREQ_RANGES = listOf(
        FreqRange(0, 0x08, 0x02, 0xdf, 2, 1, 0),
        FreqRange(50, 0x08, 0x02, 0xbe, 2, 1, 0),
        FreqRange(55, 0x08, 0x02, 0x8b, 2, 1, 0),
        FreqRange(60, 0x08, 0x02, 0x7b, 2, 1, 0),
        FreqRange(65, 0x08, 0x02, 0x69, 2, 1, 0),
        FreqRange(70, 0x08, 0x02, 0x58, 2, 1, 0),
        FreqRange(75, 0x00, 0x02, 0x44, 2, 1, 0),
        FreqRange(80, 0x00, 0x02, 0x44, 2, 1, 0),
        FreqRange(90, 0x00, 0x02, 0x34, 1, 1, 0),
        FreqRange(100, 0x00, 0x02, 0x34, 1, 1, 0),
        FreqRange(110, 0x00, 0x02, 0x24, 1, 1, 0),
        FreqRange(120, 0x00, 0x02, 0x24, 1, 1, 0),
        FreqRange(140, 0x00, 0x02, 0x14, 1, 1, 0),
        FreqRange(180, 0x00, 0x02, 0x13, 0, 0, 0),
        FreqRange(220, 0x00, 0x02, 0x13, 0, 0, 0),
        FreqRange(250, 0x00, 0x02, 0x11, 0, 0, 0),
        FreqRange(280, 0x00, 0x02, 0x00, 0, 0, 0),
        FreqRange(310, 0x00, 0x41, 0x00, 0, 0, 0),
        FreqRange(450, 0x00, 0x41, 0x00, 0, 0, 0),
        FreqRange(588, 0x00, 0x40, 0x00, 0, 0, 0),
        FreqRange(650, 0x00, 0x40, 0x00, 0, 0, 0)
    )

    val LNA_GAIN_STEPS = intArrayOf(0, 9, 13, 40, 38, 13, 31, 22, 26, 31, 26, 14, 19, 5, 35, 13)
    val MIXER_GAIN_STEPS = intArrayOf(0, 5, 10, 10, 19, 9, 10, 25, 17, 10, 8, 16, 13, 6, 3, -8)
    val IF_LP_BW_TABLE = intArrayOf(
        1700000, 1600000, 1550000, 1450000, 1200000,
        900000, 700000, 550000, 450000, 350000
    )
    const val FILT_HP_BW1 = 350000
    const val FILT_HP_BW2 = 380000

    /** r82xx_bitrev: tek baytin bitlerini ters cevir. */
    fun bitrev8(b: Int): Int {
        val lut = intArrayOf(0x0, 0x8, 0x4, 0xC, 0x2, 0xA, 0x6, 0xE, 0x1, 0x9, 0x5, 0xD, 0x3, 0xB, 0x7, 0xF)
        val v = b and 0xFF
        return (lut[v and 0xF] shl 4) or lut[(v shr 4) and 0xF]
    }

    /** Gecerli ornekleme hizi araligi: 225001..300000 ve 900001..3200000 Hz. */
    fun validSampleRate(rate: Int): Boolean {
        if (rate <= 225000 || rate > 3200000) return false
        if (rate in 300001..900000) return false
        return true
    }

    /** rtlsdr_set_sample_rate boleni -> (rsamp_ratio, gercek_hiz). */
    fun rsampRatio(xtal: Int, rate: Int): Pair<Int, Double> {
        val ratio = (((xtal.toLong() * TWO_POW22) / rate) and 0x0FFFFFFCL).toInt()
        val realRatio = ratio or ((ratio and 0x08000000) shl 1)
        val realRate = (xtal.toLong() * TWO_POW22).toDouble() / realRatio.toDouble()
        return ratio to realRate
    }

    data class PllValues(
        val mixDiv: Int, val divNum: Int, val nint: Int,
        val ni: Int, val si: Int, val sdm: Int, val vcoFraKhz: Int
    )

    /** r82xx_set_pll hesap kismi (divider arama + SDM dongusu), birebir. */
    fun pllValues(freqHz: Int, xtalHz: Int, vcoFineTune: Int, vcoPowerRef: Int = 2): PllValues {
        val vcoMin = 1770000
        val vcoMax = vcoMin * 2
        val freqKhz = (freqHz + 500) / 1000
        val pllRefKhz = (xtalHz + 500) / 1000

        var mixDiv = 2
        var divNum = 0
        while (mixDiv <= 64) {
            if (freqKhz * mixDiv >= vcoMin && freqKhz * mixDiv < vcoMax) {
                var divBuf = mixDiv
                while (divBuf > 2) {
                    divBuf = divBuf shr 1
                    divNum++
                }
                break
            }
            mixDiv = mixDiv shl 1
        }

        if (vcoFineTune > vcoPowerRef) divNum -= 1
        else if (vcoFineTune < vcoPowerRef) divNum += 1

        val vcoFreq = freqHz.toLong() * mixDiv.toLong()
        val nint = (vcoFreq / (2L * xtalHz)).toInt()
        var vcoFra = ((vcoFreq - 2L * xtalHz * nint) / 1000L).toInt()

        val ni = (nint - 13) / 4
        val si = nint - 4 * ni - 13

        val rawFraKhz = vcoFra
        var nSdm = 2
        var sdm = 0
        while (vcoFra > 1) {
            val thresh = 2 * pllRefKhz / nSdm
            if (vcoFra > thresh) {
                sdm += 32768 / (nSdm / 2)
                vcoFra -= thresh
                if (nSdm >= 0x8000) break
            }
            nSdm = nSdm shl 1
        }

        return PllValues(mixDiv, divNum, nint, ni, si, sdm, rawFraKhz)
    }

    /** r82xx_set_mux araligi: LO frekansinin MHz bolumune gore satir secer. */
    fun findRange(freqHz: Int): FreqRange {
        val fMhz = freqHz / 1000000
        var idx = FREQ_RANGES.size - 1
        for (i in 0 until FREQ_RANGES.size - 1) {
            if (fMhz < FREQ_RANGES[i + 1].startMhz) {
                idx = i
                break
            }
        }
        return FREQ_RANGES[idx]
    }

    /**
     * r82xx_set_bandwidth hesabi -> (reg_0a, reg_0b, int_freq).
     * reg_0b'nin 0x10 biti haric; 0xef maskesiyle yazilir.
     */
    fun bandwidthPlan(bwIn: Int): Triple<Int, Int, Int> {
        var bw = bwIn
        if (bw > 7000000) return Triple(0x10, 0x0b, 4570000)
        if (bw > 6000000) return Triple(0x10, 0x2a, 4570000)
        if (bw > IF_LP_BW_TABLE[0] + FILT_HP_BW1 + FILT_HP_BW2) {
            return Triple(0x10, 0x6b, 3570000)
        }

        val reg0a = 0x00
        var reg0b = 0x80
        var intFreq = 2300000
        var realBw = 0

        if (bw > IF_LP_BW_TABLE[0] + FILT_HP_BW1) {
            bw -= FILT_HP_BW2
            intFreq += FILT_HP_BW2
            realBw += FILT_HP_BW2
        } else {
            reg0b = reg0b or 0x20
        }

        if (bw > IF_LP_BW_TABLE[0]) {
            bw -= FILT_HP_BW1
            intFreq += FILT_HP_BW1
            realBw += FILT_HP_BW1
        } else {
            reg0b = reg0b or 0x40
        }

        var i = 0
        while (i < IF_LP_BW_TABLE.size) {
            if (bw > IF_LP_BW_TABLE[i]) break
            i++
        }
        i -= 1
        reg0b = reg0b or (15 - i)
        realBw += IF_LP_BW_TABLE[i]
        intFreq -= realBw / 2
        return Triple(reg0a, reg0b, intFreq)
    }

    /** rtlsdr_get_tuner_gains (ham yuruyus listesi, onda biri dB). */
    fun gainTable(): List<Int> {
        val gains = ArrayList<Int>(31)
        gains.add(0)
        var total = 0
        var lnaI = 0
        var mixerI = 0
        repeat(15) {
            lnaI++
            total += LNA_GAIN_STEPS[lnaI]
            gains.add(total)
            mixerI++
            total += MIXER_GAIN_STEPS[mixerI]
            gains.add(total)
        }
        return gains
    }

    /** Sikstrict artan kullanilabilir kazanc listesi. */
    fun usableGains(): List<Int> {
        val out = ArrayList<Int>()
        for (g in gainTable()) {
            if (out.isEmpty() || g > out[out.size - 1]) out.add(g)
        }
        return out
    }

    fun nearestGain(tenths: Int): Int {
        var best = 0
        var bestDist = Int.MAX_VALUE
        for (g in usableGains()) {
            val d = kotlin.math.abs(g - tenths)
            if (d < bestDist) {
                bestDist = d
                best = g
            }
        }
        return best
    }

    /** r82xx_set_gain(manuel) yuruyusu -> (lna_index, mixer_index, total). */
    fun setGainIndices(tenths: Int): Triple<Int, Int, Int> {
        var total = 0
        var lnaI = 0
        var mixerI = 0
        var i = 0
        while (i < 15) {
            if (total >= tenths) break
            lnaI++
            total += LNA_GAIN_STEPS[lnaI]
            if (total >= tenths) break
            mixerI++
            total += MIXER_GAIN_STEPS[mixerI]
            i++
        }
        return Triple(lnaI, mixerI, total)
    }

    /** rtlsdr_set_fir paketleme: 8x int8 + 8x int12 -> 20 bayt. */
    fun packFir(fir: IntArray = FIR_DEFAULT): ByteArray {
        val out = ByteArray(20)
        for (i in 0 until 8) {
            out[i] = (fir[i] and 0xFF).toByte()
        }
        var i = 0
        while (i < 8) {
            val v0 = fir[8 + i]
            val v1 = fir[8 + i + 1]
            out[8 + (i * 3) / 2] = ((v0 shr 4) and 0xFF).toByte()
            out[8 + (i * 3) / 2 + 1] = (((v0 shl 4) or ((v1 shr 8) and 0x0F)) and 0xFF).toByte()
            out[8 + (i * 3) / 2 + 2] = (v1 and 0xFF).toByte()
            i += 2
        }
        return out
    }
}

/**
 * RTL2832U surucusu. Baglanti sahibi cagiran koddur; surucu close() ile
 * demod gucunu kapatir, connection kapatma cagirandadir.
 */
class RtlSdrDriver(
    private val conn: UsbDeviceConnection,
    private val endpoint: UsbEndpoint
) {
    var rtlXtal = Rtl2832Math.RTL_XTAL
    var tunXtal = Rtl2832Math.RTL_XTAL
    var rate = 0
        private set
    var freq = 0
        private set
    var intFreq = 3570000
        private set
    var hasLock = false
        private set
    var directSampling = false
        private set
    var tunerDetected = false
        private set
    var tunerProbeInfo = ""
        private set

    var claimedInterfaceIndex = -1
        internal set

    private val shadow = IntArray(30)
    private var filCalCode = 0
    private var bw = 0

    companion object {
        private const val CTRL_OUT = 0x40
        private const val CTRL_IN = 0xC0
        private const val CTRL_TIMEOUT = 300

        private const val USBB = 1
        private const val SYSB = 2
        private const val IICB = 6

        private const val USB_SYSCTL = 0x2000
        private const val USB_EPA_CTL = 0x2148
        private const val USB_EPA_MAXPKT = 0x2158
        private const val DEMOD_CTL = 0x3000
        private const val DEMOD_CTL_1 = 0x300b

        fun isRtlSdr(device: UsbDevice): Boolean =
            device.vendorId == 0x0BDA && (device.productId == 0x2832 || device.productId == 0x2838)

        /** Cihaz baglantisini acar; basarisizlikta null doner. */
        fun open(context: Context, device: UsbDevice): RtlSdrDriver? {
            val (ifaceIdx, ep) = UsbTunerManager.bulkInEndpoint(device) ?: return null
            val mgr = UsbTunerManager.usbManager(context)
            val conn = mgr.openDevice(device) ?: return null
            val iface = device.getInterface(ifaceIdx)
            if (!conn.claimInterface(iface, true)) {
                conn.close()
                return null
            }
            val drv = RtlSdrDriver(conn, ep)
            drv.claimedInterfaceIndex = ifaceIdx
            return drv
        }
    }

    fun closeConnection() {
        val idx = claimedInterfaceIndex
        if (idx >= 0) {
            runCatching { conn.releaseInterface(conn.device.getInterface(idx)) }
        }
        runCatching { conn.close() }
    }

    // ---------- USB kontrol transferleri ----------

    private fun ctrlWrite(address: Int, index: Int, value: Int, len: Int): Int {
        val data = if (len == 1) {
            byteArrayOf((value and 0xFF).toByte())
        } else {
            byteArrayOf(((value shr 8) and 0xFF).toByte(), (value and 0xFF).toByte())
        }
        return conn.controlTransfer(CTRL_OUT, 0, address, index, data, data.size, CTRL_TIMEOUT)
    }

    private fun ctrlRead(address: Int, index: Int, len: Int): ByteArray {
        val data = ByteArray(len)
        val n = conn.controlTransfer(CTRL_IN, 0, address, index, data, len, CTRL_TIMEOUT)
        if (n < 0) return ByteArray(len)
        return data
    }

    fun writeReg(block: Int, addr: Int, value: Int, len: Int) {
        ctrlWrite(addr, (block shl 8) or 0x10, value, len)
    }

    fun readReg(block: Int, addr: Int, len: Int): Int {
        val d = ctrlRead(addr, block shl 8, len)
        val b0 = d[0].toInt() and 0xFF
        val b1 = if (len >= 2) d[1].toInt() and 0xFF else 0
        return (b1 shl 8) or b0
    }

    fun demodWriteReg(page: Int, addr: Int, value: Int, len: Int) {
        ctrlWrite((addr shl 8) or 0x20, page, value, len)
    }

    fun demodReadReg(page: Int, addr: Int, len: Int): Int {
        val d = ctrlRead((addr shl 8) or 0x20, page, len)
        val b0 = d[0].toInt() and 0xFF
        val b1 = if (len >= 2) d[1].toInt() and 0xFF else 0
        return (b1 shl 8) or b0
    }

    fun writeArray(block: Int, addr: Int, data: ByteArray): Int =
        conn.controlTransfer(CTRL_OUT, 0, addr, (block shl 8) or 0x10, data, data.size, CTRL_TIMEOUT)

    fun readArray(block: Int, addr: Int, len: Int): ByteArray =
        ctrlRead(addr, block shl 8, len)

    private fun i2cWrite(i2cAddr: Int, data: ByteArray): Int = writeArray(IICB, i2cAddr, data)

    private fun i2cRead(i2cAddr: Int, len: Int): ByteArray = readArray(IICB, i2cAddr, len)

    fun setI2cRepeater(on: Boolean) {
        demodWriteReg(1, 0x01, if (on) 0x18 else 0x10, 1)
    }

    // ---------- R820T tuner I2C + golge registerlar ----------

    private fun shadowStore(reg: Int, values: IntArray) {
        for (i in values.indices) {
            val idx = reg - 5 + i
            if (idx in shadow.indices) shadow[idx] = values[i] and 0xFF
        }
    }

    private fun tWrite(reg: Int, values: IntArray) {
        shadowStore(reg, values)
        val buf = ByteArray(values.size + 1)
        buf[0] = reg.toByte()
        for (i in values.indices) buf[i + 1] = (values[i] and 0xFF).toByte()
        i2cWrite(Rtl2832Math.R820T_I2C_ADDR, buf)
    }

    private fun tWriteReg(reg: Int, value: Int) {
        tWrite(reg, intArrayOf(value))
    }

    private fun tMask(reg: Int, value: Int, mask: Int) {
        val idx = reg - 5
        if (idx !in shadow.indices) return
        val cur = shadow[idx]
        val nv = (cur and mask.inv()) or (value and mask)
        tWriteReg(reg, nv)
    }

    private fun tRead(reg: Int, len: Int): ByteArray {
        i2cWrite(Rtl2832Math.R820T_I2C_ADDR, byteArrayOf(reg.toByte()))
        val raw = i2cRead(Rtl2832Math.R820T_I2C_ADDR, len)
        val out = ByteArray(len)
        for (i in 0 until len) {
            out[i] = Rtl2832Math.bitrev8(raw[i].toInt() and 0xFF).toByte()
        }
        return out
    }

    // ---------- Baslangic dizileri ----------

    /** rtlsdr_init_baseband birebir. */
    fun initBaseband() {
        writeReg(USBB, USB_SYSCTL, 0x09, 1)
        writeReg(USBB, USB_EPA_MAXPKT, 0x0002, 2)
        writeReg(USBB, USB_EPA_CTL, 0x1002, 2)

        writeReg(SYSB, DEMOD_CTL_1, 0x22, 1)
        writeReg(SYSB, DEMOD_CTL, 0xe8, 1)

        demodWriteReg(1, 0x01, 0x14, 1)
        demodWriteReg(1, 0x01, 0x10, 1)

        demodWriteReg(1, 0x15, 0x00, 1)
        demodWriteReg(1, 0x16, 0x0000, 2)
        for (i in 0 until 6) demodWriteReg(1, 0x16 + i, 0x00, 1)

        setFir()

        demodWriteReg(0, 0x19, 0x05, 1)
        demodWriteReg(1, 0x93, 0xf0, 1)
        demodWriteReg(1, 0x94, 0x0f, 1)
        demodWriteReg(1, 0x11, 0x00, 1)
        demodWriteReg(1, 0x04, 0x00, 1)
        demodWriteReg(0, 0x61, 0x60, 1)
        demodWriteReg(0, 0x06, 0x80, 1)
        demodWriteReg(1, 0xb1, 0x1b, 1)
        demodWriteReg(0, 0x0d, 0x83, 1)
    }

    fun setFir() {
        val fir = Rtl2832Math.packFir()
        for (i in fir.indices) {
            demodWriteReg(1, 0x1c + i, fir[i].toInt() and 0xFF, 1)
        }
    }

    /**
     * Tuner kimligini yoklar (reg 0x00). Ham bayt ve bit-ters deger
     * raporlanir; eslesme olmasa da akisi durdurmayiz (klon cubuklar).
     */
    fun detectTuner(): Boolean {
        setI2cRepeater(true)
        i2cWrite(Rtl2832Math.R820T_I2C_ADDR, byteArrayOf(0x00))
        val raw = i2cRead(Rtl2832Math.R820T_I2C_ADDR, 1)[0].toInt() and 0xFF
        val rev = Rtl2832Math.bitrev8(raw)
        tunerProbeInfo = "reg0x00 ham=0x%02X bitrev=0x%02X".format(raw, rev)
        tunerDetected = (rev == Rtl2832Math.R82XX_CHECK_VAL || raw == Rtl2832Math.R82XX_CHECK_VAL)
        setI2cRepeater(false)
        return tunerDetected
    }

    fun tunerInit() {
        for (i in Rtl2832Math.INIT_ARRAY.indices) {
            if (i < shadow.size) shadow[i] = Rtl2832Math.INIT_ARRAY[i]
        }
        tWrite(0x05, Rtl2832Math.INIT_ARRAY)
        setTvStandardDigital()
        sysfreqSelDigital()
    }

    /** r82xx_set_tv_standard (dijital TV, BW<6MHz) + filtre kalibrasyonu. */
    private fun setTvStandardDigital() {
        val hpCor = 0x6b
        tMask(0x0c, 0x00, 0x0f)
        tMask(0x13, 49, 0x3f) // VER_NUM
        tMask(0x1d, 0x00, 0x38)
        intFreq = 3570000

        filCalCode = 0
        var attempt = 0
        while (attempt < 2) {
            tMask(0x0b, hpCor, 0x60)
            tMask(0x0f, 0x04, 0x04)
            tMask(0x10, 0x00, 0x03)
            if (!setPll(56000000)) break
            tMask(0x0b, 0x10, 0x10)
            tMask(0x0b, 0x00, 0x10)
            tMask(0x0f, 0x00, 0x04)
            val d = tRead(0x00, 5)
            filCalCode = d[4].toInt() and 0x0F
            if (filCalCode != 0 && filCalCode != 0x0F) break
            attempt++
        }
        if (filCalCode == 0x0F) filCalCode = 0

        tMask(0x0a, 0x10 or filCalCode, 0x1f)
        tMask(0x0b, hpCor, 0xef)
        tMask(0x07, 0x00, 0x80)
        tMask(0x06, 0x30, 0x30)
        tMask(0x1e, 0x60, 0x60)
        tMask(0x05, 0x80, 0x80)
        tMask(0x1f, 0x00, 0x80)
        tMask(0x0f, 0x00, 0x80)
        tMask(0x19, 0x60, 0x60)
    }

    /** r82xx_sysfreq_sel (SYS_DVBT varsayilani, blog div_buf_cur=0xa0 hack'i dahil). */
    private fun sysfreqSelDigital() {
        val mixerTop = 0x24
        val lnaTop = 0xe5
        tMask(0x1d, lnaTop, 0xc7)
        tMask(0x1c, mixerTop, 0xf8)
        tWriteReg(0x0d, 0x53)
        tWriteReg(0x0e, 0x75)
        tMask(0x05, 0x00, 0x60)
        tMask(0x06, 0x00, 0x08)
        tMask(0x11, 0x38, 0x38)
        tMask(0x17, 0xa0, 0x30)
        tMask(0x0a, 0x40, 0x60)
        tMask(0x1d, 0x00, 0x38)
        tMask(0x1c, 0x00, 0x04)
        tMask(0x06, 0x00, 0x40)
        tMask(0x1a, 0x30, 0x30)
        tMask(0x1d, 0x18, 0x38)
        tMask(0x1c, mixerTop, 0x04)
        tMask(0x1e, 14, 0x1f)
        tMask(0x1a, 0x20, 0x30)
    }

    /** r82xx_set_pll birebir; kilit durumu doner. */
    fun setPll(freqHz: Int): Boolean {
        tMask(0x10, 0x00, 0x10)
        tMask(0x1a, 0x00, 0x0c)
        tMask(0x12, 0x06, 0xff)

        val data5 = tRead(0x00, 5)
        val fineTune = (data5[4].toInt() and 0x30) shr 4
        val v = Rtl2832Math.pllValues(freqHz, tunXtal, fineTune, vcoPowerRef = 2)

        tMask(0x10, v.divNum shl 5, 0xe0)
        tWriteReg(0x14, v.ni + (v.si shl 6))
        // pw_sdm: ham vco_fra sifirsa SDM kapali (C ile ayni); vcoFraKhz ham degerdir.
        val pwVal = if (v.vcoFraKhz == 0) 0x08 else 0x00
        tMask(0x12, pwVal, 0x18)
        tWriteReg(0x16, v.sdm shr 8)
        tWriteReg(0x15, v.sdm and 0xFF)

        var locked = false
        var i = 0
        while (i < 2) {
            val d = tRead(0x00, 3)
            if ((d[2].toInt() and 0x40) != 0) {
                locked = true
                break
            }
            if (i == 0) tMask(0x12, 0x06, 0xff)
            i++
        }
        if (locked) tMask(0x1a, 0x08, 0x08)
        hasLock = locked
        return locked
    }

    /** r82xx_set_mux birebir (XTAL_HIGH_CAP_0P secimiyle). */
    private fun setMux(loFreqHz: Int) {
        val range = Rtl2832Math.findRange(loFreqHz)
        tMask(0x17, range.openD, 0x08)
        tMask(0x1a, range.rfMux, 0xc3)
        tWriteReg(0x1b, range.tfC)
        tMask(0x10, range.cap0p, 0x0b)
        tMask(0x08, 0x00, 0x3f)
        tMask(0x09, 0x00, 0x3f)
    }

    fun setVgaGain() {
        tMask(0x0c, 0x08, 0x9f)
    }

    /** r82xx_set_gain(manual) birebir; [tenths] onda biri dB. */
    fun setGainTenths(tenths: Int) {
        val (lnaIndex, mixerIndex, _) = Rtl2832Math.setGainIndices(tenths)
        tMask(0x05, 0x10, 0x10)
        tMask(0x07, 0x00, 0x10)
        tRead(0x00, 4)
        setVgaGain()
        tMask(0x05, lnaIndex, 0x0F)
        tMask(0x07, mixerIndex, 0x0F)
    }

    fun setBandwidth(bwHz: Int): Int {
        val (reg0a, reg0b, newIntFreq) = Rtl2832Math.bandwidthPlan(bwHz)
        tMask(0x0a, reg0a, 0x10)
        tMask(0x0b, reg0b, 0xef)
        intFreq = newIntFreq
        return intFreq
    }

    /** rtlsdr_set_if_freq: IF ofsetini demod reg 0x19..0x1b'ye yazar (ppm=0). */
    fun setIfFreq(freqHz: Int) {
        val ifFreq = -(((freqHz.toLong() * Rtl2832Math.TWO_POW22) / rtlXtal).toInt())
        demodWriteReg(1, 0x19, (ifFreq shr 16) and 0x3F, 1)
        demodWriteReg(1, 0x1a, (ifFreq shr 8) and 0xFF, 1)
        demodWriteReg(1, 0x1b, ifFreq and 0xFF, 1)
    }

    fun setSampleFreqCorrection(ppm: Int) {
        val offs = ppm * (-1) * (1 shl 24) / 1000000
        demodWriteReg(1, 0x3f, offs and 0xFF, 1)
        demodWriteReg(1, 0x3e, (offs shr 8) and 0x3F, 1)
    }

    /**
     * rtlsdr_set_sample_rate birebir. Gecersiz hizda -1 doner.
     * Not: C'deki r820t_set_bw'in ara frekansa yeniden tune adimi burada
     * atlanir; cagiran setCenterFreq'i hemen sonra cagirir, son durum ayni.
     */
    fun setSampleRate(rateHz: Int): Int {
        if (!Rtl2832Math.validSampleRate(rateHz)) return -1
        val (ratio, realRate) = Rtl2832Math.rsampRatio(rtlXtal, rateHz)
        rate = realRate.toInt()
        val useBw = if (bw > 0) bw else rate
        setI2cRepeater(true)
        setBandwidth(useBw)
        setI2cRepeater(false)
        demodWriteReg(1, 0x9f, (ratio shr 16) and 0xFFFF, 2)
        demodWriteReg(1, 0xa1, ratio and 0xFFFF, 2)
        setSampleFreqCorrection(0)
        demodWriteReg(1, 0x01, 0x14, 1)
        demodWriteReg(1, 0x01, 0x10, 1)
        return 0
    }

    fun setBandwidthHz(bandwidth: Int) {
        bw = bandwidth
    }

    /** r820t_set_freq: mux + VGA + PLL (LO = hedef + int_freq). */
    private fun tunerSetFreq(targetHz: Int): Int {
        val lo = targetHz + intFreq
        setMux(lo)
        setVgaGain()
        return if (setPll(lo)) 0 else -1
    }

    /**
     * rtlsdr_set_center_freq (R820T yolu): 24 MHz alti dogrudan ornekleme
     * (direct sampling), ustu tuner PLL. Blog V4 upconverter davranisi
     * burada modellenmez (bkz. docs/ANDROID-ALTYAPI.md).
     */
    fun setCenterFreq(targetHz: Int): Int {
        hasLock = false
        var r = 0
        if (targetHz < 24000000) {
            directSampling = true
            setI2cRepeater(false)
            setIfFreq(targetHz)
        } else {
            directSampling = false
            setI2cRepeater(true)
            r = tunerSetFreq(targetHz)
        }
        freq = if (r == 0) targetHz else 0
        return r
    }

    /** Tam acilis: baseband + tuner ilk degerler. */
    fun open() {
        initBaseband()
        detectTuner()
        tunerInit()
    }

    /** Demod gucunu kapatir (baglantiyi kapatmak cagiranin isi). */
    fun close() {
        runCatching {
            setI2cRepeater(true)
            writeReg(SYSB, DEMOD_CTL, 0x20, 1)
            setI2cRepeater(false)
        }
    }

    data class CaptureStats(
        val bytes: Long,
        val errors: Int,
        val pllLock: Boolean,
        val actualRate: Int,
        val ifFreq: Int,
        val centerHz: Int,
        val directSampling: Boolean
    )

    /**
     * Belirli merkez frekansta [durationMs] boyunca IQ yakalar;
     * her bulk paketi [sink]'e kopyalanarak verilir.
     */
    fun captureIq(
        centerHz: Int,
        rateHz: Int,
        gainTenths: Int?,
        durationMs: Long,
        cancelled: AtomicBoolean = AtomicBoolean(false),
        sink: (ByteArray) -> Unit
    ): CaptureStats {
        setSampleRate(rateHz)
        setCenterFreq(centerHz)
        if (gainTenths != null) setGainTenths(gainTenths)
        val buf = ByteArray(16384)
        var total = 0L
        var errors = 0
        val deadline = System.currentTimeMillis() + durationMs
        while (System.currentTimeMillis() < deadline && !cancelled.get()) {
            val n = conn.bulkTransfer(endpoint, buf, buf.size, 2000)
            if (n > 0) {
                total += n
                sink(buf.copyOf(n))
            } else if (n < 0) {
                errors++
            }
        }
        return CaptureStats(total, errors, hasLock, rate, intFreq, centerHz, directSampling)
    }
}
