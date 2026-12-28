package com.genuydu.receiver.domain.dvbs2

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.atan2
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * DVB-S2 QPSK modem çekirdeği — Python referansının (tools/dvbs2.py) birebir
 * Kotlin karşılığıdır. Kapsam: normal frame, QPSK, pilotlu/pilotsuz (otomatik),
 * bilinen MODCOD. Giriş/çıkış: IQ (re/im DoubleArray) <-> TS baytları.
 *
 * TX tarafı (frameSymbols/waveform) test ve döngü kanıtları içindir;
 * ürün yolu RX (demodulate) kullanır.
 */

const val FRAME_BITS = 64800
const val DATA_SYMBOLS = FRAME_BITS / 2 // 32400

// ---------------------------------------------------------------------------
// Karıştırıcılar (enerji dağıtma PRBS15 + takımyıldız karıştırma)
// ---------------------------------------------------------------------------
object Scramblers {

    fun bbRandomise(n: Int): IntArray {
        var sr = 0x4A80
        val out = IntArray(n)
        for (i in 0 until n) {
            val b = (sr xor (sr shr 1)) and 1
            out[i] = b
            sr = sr shr 1
            if (b != 0) sr = sr or 0x4000
        }
        return out
    }

    private fun parityChk(a: Int, b: Int): Int = Integer.bitCount(a and b) and 1

    fun symbolRn(nsym: Int, rootcode: Int = 0): IntArray {
        var x = rootcode
        var y = 0x3FFFF
        val rn = IntArray(nsym)
        for (i in 0 until nsym) {
            val xa = parityChk(x, 0x8050)
            val xb = parityChk(x, 0x0081)
            val xc = x and 1
            x = x shr 1
            if (xb != 0) x = x or 0x20000
            val ya = parityChk(y, 0x04A1)
            val yb = parityChk(y, 0xFF60)
            val yc = y and 1
            y = y shr 1
            if (ya != 0) y = y or 0x20000
            rn[i] = ((xa xor yb) shl 1) or (xc xor yc)
        }
        return rn
    }
}

// ---------------------------------------------------------------------------
// Pilot haritası (EN 302 307: 90'lık slotlar, her 16 slotta 36 pilot)
// ---------------------------------------------------------------------------
object PilotMask {
    val dataMask: BooleanArray by lazy {
        val mask = mutableListOf<Boolean>()
        val slots = DATA_SYMBOLS / 90 // 360
        for (j in 0 until slots) {
            repeat(90) { mask.add(true) }
            if ((j + 1) % 16 == 0 && j < slots - 1) repeat(36) { mask.add(false) }
        }
        mask.toBooleanArray()
    }

    val totalSymbols: Int get() = dataMask.size // 33192 (32400 veri + 792 pilot)
}

// ---------------------------------------------------------------------------
// PLHEADER (BCH(64,8) + karıştırma)
// ---------------------------------------------------------------------------
object PlHeader {

    private fun b648Code(code: Int): IntArray {
        var temp = 0
        val masks = intArrayOf(0x80, 0x40, 0x20, 0x10, 0x08, 0x04, 0x02)
        for (i in masks.indices) {
            if (code and masks[i] != 0) temp = temp xor Dvbs2Tables.G7[i]
        }
        val out = IntArray(64)
        for (mm in 0 until 32) {
            out[2 * mm] = (temp ushr (31 - mm)) and 1
            out[2 * mm + 1] = out[2 * mm] xor (code and 1)
        }
        for (i in 0 until 64) out[i] = out[i] xor Dvbs2Tables.PH_SCRAM[i]
        return out
    }

    fun bits(modcod: Int, typ: Int = 0): IntArray {
        val code = (modcod shl 2) or typ
        val coded = b648Code(code)
        val out = IntArray(90)
        Dvbs2Tables.PH_SYNC.copyInto(out)
        coded.copyInto(out, 26)
        return out
    }

    /** (re, im) sembol dizisi: açı = π/4 + (i&1)·π/2 + bit·π */
    fun symbols(modcod: Int, typ: Int = 0): Pair<DoubleArray, DoubleArray> {
        val b = bits(modcod, typ)
        val re = DoubleArray(90)
        val im = DoubleArray(90)
        for (i in 0 until 90) {
            val ang = PI / 4 + (i and 1) * (PI / 2) + b[i] * PI
            re[i] = cos(ang)
            im[i] = sin(ang)
        }
        return re to im
    }
}

// ---------------------------------------------------------------------------
// BBHEADER + BBFRAME (TS <-> kbch bit)
// ---------------------------------------------------------------------------
object BbFrame {

    /** DVB CRC-8 (yansıtmalı, poly 0xAB) — 72 başlık biti üzerinden. */
    fun crc8Bits(bits: IntArray, offset: Int = 0, count: Int = 72): Int {
        var crc = 0
        for (i in offset until offset + count) {
            val fb = bits[i] xor (crc and 1)
            crc = crc ushr 1
            if (fb != 0) crc = crc xor 0xAB
        }
        return crc
    }

    fun tsToBits(tsBytes: ByteArray, rate: Dvbs2Tables.RateInfo): IntArray {
        val kbch = rate.kbch
        val upl = tsBytes.size * 8
        require(80 + upl <= kbch) { "TS kapasiteyi aşıyor: $upl > ${kbch - 80}" }
        val hdr = ByteArray(9)
        hdr[0] = 0x00
        hdr[1] = 0x3C // MATYPE (TS, tek akış, CCM)
        hdr[2] = (upl ushr 8).toByte()
        hdr[3] = upl.toByte()
        val dfl = kbch - 80 - upl
        hdr[4] = (dfl ushr 8).toByte()
        hdr[5] = dfl.toByte()
        hdr[6] = 0x47 // SYNC
        hdr[7] = 0
        hdr[8] = 0
        val bits72 = IntArray(72)
        for (i in 0 until 72) {
            bits72[i] = (hdr[i / 8].toInt() ushr (7 - i % 8)) and 1
        }
        val crc = crc8Bits(bits72)
        val full = IntArray(kbch)
        bits72.copyInto(full)
        for (n in 0 until 8) full[72 + n] = (crc ushr n) and 1 // LSB-first ekleme
        for (i in tsBytes.indices) {
            val byte = tsBytes[i].toInt() and 0xFF
            for (j in 0 until 8) full[80 + i * 8 + j] = (byte ushr (7 - j)) and 1
        }
        return full
    }

    fun bitsToTs(bits: IntArray): ByteArray {
        var upl = 0
        for (i in 16 until 32) upl = (upl shl 1) or bits[i]
        val nbytes = upl / 8
        val out = ByteArray(nbytes)
        for (i in 0 until nbytes) {
            var v = 0
            for (j in 0 until 8) v = (v shl 1) or bits[80 + i * 8 + j]
            out[i] = v.toByte()
        }
        return out
    }

    /** TS bayt kapasitesi (188'in katı): bir normal karede taşınabilen bayt. */
    fun tsBytesPerFrame(rate: Dvbs2Tables.RateInfo): Int =
        ((rate.kbch - 80) / 8 / 188) * 188
}

// ---------------------------------------------------------------------------
// RRC süzgeç katları
// ---------------------------------------------------------------------------
object Rrc {
    fun taps(beta: Double = 0.2, sps: Int = 2, span: Int = 8): DoubleArray {
        val count = 2 * span * sps + 1
        val h = DoubleArray(count)
        fun sinc(x: Double): Double = if (x == 0.0) 1.0 else sin(PI * x) / (PI * x)
        for (k in 0 until count) {
            val t = (k - span * sps).toDouble() / sps
            val denom = 1.0 - (2 * beta * t) * (2 * beta * t)
            h[k] = if (abs(denom) < 1e-10) {
                (PI / 4) * sinc(t) // tekillik: limit değeri
            } else {
                sinc(t) * cos(PI * beta * t) / denom
            }
        }
        var e = 0.0
        for (v in h) e += v * v
        val norm = sqrt(e)
        for (k in h.indices) h[k] /= norm
        return h
    }

    /** Tam evrişimin ortasından kırpılmış (aynı uzunlukta) evrişim. */
    fun convSame(re: DoubleArray, im: DoubleArray, taps: DoubleArray): Pair<DoubleArray, DoubleArray> {
        val n = re.size
        val delay = taps.size / 2
        val outRe = DoubleArray(n)
        val outIm = DoubleArray(n)
        for (i in 0 until n) {
            var sr = 0.0
            var si = 0.0
            for (k in taps.indices) {
                val src = i + k - delay
                if (src in 0 until n) {
                    val t = taps[k]
                    sr += t * re[src]
                    si += t * im[src]
                }
            }
            outRe[i] = sr
            outIm[i] = si
        }
        return outRe to outIm
    }
}

// ---------------------------------------------------------------------------
// Radix-2 FFT (iteratif, yerinde) — CFO kestirimi için
// ---------------------------------------------------------------------------
object Fft {
    fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                var tmp = re[i]; re[i] = re[j]; re[j] = tmp
                tmp = im[i]; im[i] = im[j]; im[j] = tmp
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wr = cos(ang)
            val wi = sin(ang)
            val half = len / 2
            for (i in 0 until n step len) {
                var cwr = 1.0
                var cwi = 0.0
                for (k in 0 until half) {
                    val ur = re[i + k]
                    val ui = im[i + k]
                    val vr0 = re[i + k + half]
                    val vi0 = im[i + k + half]
                    val vr = vr0 * cwr - vi0 * cwi
                    val vi = vr0 * cwi + vi0 * cwr
                    re[i + k] = ur + vr
                    im[i + k] = ui + vi
                    re[i + k + half] = ur - vr
                    im[i + k + half] = ui - vi
                    val nwr = cwr * wr - cwi * wi
                    cwi = cwr * wi + cwi * wr
                    cwr = nwr
                }
            }
            len = len shl 1
        }
    }
}

// ---------------------------------------------------------------------------
// TX (test/doğrulama yolu) — Python tx_frame_symbols + symbols_to_waveform
// ---------------------------------------------------------------------------
object Dvbs2Tx {

    private val qpskAng = DoubleArray(4) { idx ->
        doubleArrayOf(45.0, 315.0, 135.0, 225.0)[idx] * PI / 180.0
    }

    /** kbch bit -> veri bölümü sembolleri (PLHEADER hariç), scrambler uygulanmış. */
    fun frameSymbols(
        payloadBits: IntArray,
        rateLabel: String,
        rootcode: Int = 0,
        pilots: Boolean = false
    ): Pair<DoubleArray, DoubleArray> {
        val info = Dvbs2Tables.RATES.getValue(rateLabel)
        val ldpc = LdpcCache.get(rateLabel)
        val scrBits = payloadBits.copyOf()
        val rnd = Scramblers.bbRandomise(scrBits.size)
        for (i in scrBits.indices) scrBits[i] = scrBits[i] xor rnd[i]
        val bch = Bch.encode(scrBits, info.bchT)
        val cw = ldpc.encode(bch)
        val nSym = DATA_SYMBOLS
        val baseRe = DoubleArray(nSym)
        val baseIm = DoubleArray(nSym)
        for (i in 0 until nSym) {
            val idx = (cw[2 * i] shl 1) or cw[2 * i + 1]
            val a = qpskAng[idx]
            baseRe[i] = cos(a)
            baseIm[i] = sin(a)
        }
        if (!pilots) {
            val rn = Scramblers.symbolRn(nSym, rootcode)
            rotate90(baseRe, baseIm, rn)
            return baseRe to baseIm
        }
        val mask = PilotMask.dataMask
        val fullRe = DoubleArray(mask.size)
        val fullIm = DoubleArray(mask.size)
        var di = 0
        val pRe = cos(PI / 4)
        val pIm = sin(PI / 4)
        for (i in mask.indices) {
            if (mask[i]) {
                fullRe[i] = baseRe[di]
                fullIm[i] = baseIm[di]
                di++
            } else {
                fullRe[i] = pRe
                fullIm[i] = pIm
            }
        }
        val rn = Scramblers.symbolRn(fullRe.size, rootcode)
        rotate90(fullRe, fullIm, rn)
        return fullRe to fullIm
    }

    private fun rotate90(re: DoubleArray, im: DoubleArray, rn: IntArray) {
        for (i in re.indices) {
            val r = rn[i]
            if (r == 0) continue
            val x = re[i]
            val y = im[i]
            when (r) {
                1 -> { re[i] = -y; im[i] = x }
                2 -> { re[i] = -x; im[i] = -y }
                else -> { re[i] = y; im[i] = -x }
            }
        }
    }

    fun waveform(
        framesPayloadBits: List<IntArray>,
        rateLabel: String,
        sr: Int,
        fs: Int,
        snrDb: Double? = null,
        cfoHz: Double = 0.0,
        ppm: Double = 0.0,
        seed: Long = 42,
        pilots: Boolean = false
    ): Pair<DoubleArray, DoubleArray> {
        val sps = (fs.toDouble() / sr).roundToInt()
        require(kotlin.math.abs(sps * sr - fs) < 1) { "fs/sr tam sayı olmalı" }
        val info = Dvbs2Tables.RATES.getValue(rateLabel)
        val allRe = mutableListOf<Double>()
        val allIm = mutableListOf<Double>()
        for (payload in framesPayloadBits) {
            val hdr = PlHeader.symbols(info.modcod, if (pilots) 1 else 0)
            val data = frameSymbols(payload, rateLabel, pilots = pilots)
            hdr.first.forEachIndexed { i, v -> allRe.add(v); allIm.add(hdr.second[i]) }
            data.first.forEachIndexed { i, v -> allRe.add(v); allIm.add(data.second[i]) }
        }
        return symbolsToWaveform(allRe.toDoubleArray(), allIm.toDoubleArray(), sr, fs, snrDb, cfoHz, ppm, seed)
    }

    fun symbolsToWaveform(
        symRe: DoubleArray, symIm: DoubleArray, sr: Int, fs: Int,
        snrDb: Double? = null, cfoHz: Double = 0.0, ppm: Double = 0.0, seed: Long = 42
    ): Pair<DoubleArray, DoubleArray> {
        val sps = (fs.toDouble() / sr).roundToInt()
        var upRe = DoubleArray(symRe.size * sps)
        var upIm = DoubleArray(symIm.size * sps)
        for (i in symRe.indices) {
            upRe[i * sps] = symRe[i]
            upIm[i * sps] = symIm[i]
        }
        val taps = Rrc.taps(0.2, sps)
        val conv = Rrc.convSame(upRe, upIm, taps)
        upRe = conv.first
        upIm = conv.second
        if (ppm != 0.0) {
            val n = upRe.size
            val pos = DoubleArray(n) { it * (1.0 + ppm * 1e-6) }
            upRe = interpArray(upRe, pos)
            upIm = interpArray(upIm, pos)
        }
        if (cfoHz != 0.0) {
            val n = upRe.size
            for (i in 0 until n) {
                val a = 2.0 * PI * cfoHz * i / fs
                val c = cos(a)
                val s = sin(a)
                val x = upRe[i]
                val y = upIm[i]
                upRe[i] = x * c - y * s
                upIm[i] = x * s + y * c
            }
        }
        if (snrDb != null) {
            val rng = java.util.Random(seed)
            var pSig = 0.0
            for (i in upRe.indices) pSig += upRe[i] * upRe[i] + upIm[i] * upIm[i]
            pSig /= upRe.size
            val pNoise = pSig * Math.pow(10.0, -snrDb / 10.0)
            val sigma = sqrt(pNoise / 2.0)
            for (i in upRe.indices) {
                upRe[i] += sigma * rng.nextGaussian()
                upIm[i] += sigma * rng.nextGaussian()
            }
        }
        return upRe to upIm
    }

    /** Lineer interpolasyon (uçlarda kenetleme) — tek bileşen için. */
    fun interpArray(y: DoubleArray, pos: DoubleArray): DoubleArray {
        val n = y.size
        val out = DoubleArray(pos.size)
        for (k in pos.indices) {
            val p = pos[k]
            out[k] = when {
                p <= 0.0 -> y[0]
                p >= n - 1 -> y[n - 1]
                else -> {
                    val i = p.toInt()
                    val f = p - i
                    y[i] * (1.0 - f) + y[i + 1] * f
                }
            }
        }
        return out
    }
}

// ---------------------------------------------------------------------------
// RX — demodülatör (ürünün kalbi)
// ---------------------------------------------------------------------------
object Dvbs2Rx {

    data class Stats(
        var ok: Boolean = false,
        var frames: Int = 0,
        var cfoHz: Double = 0.0,
        var syncPos: Int = 0,
        var syncCorr: Double = 0.0,
        var syncPhiDeg: Double = 0.0,
        var timingOffset: Double = 0.0,
        var symbols: Int = 0,
        var pilots: Boolean? = null,
        var ldpcFail: Int = 0,
        var bchFail: Int = 0,
        var syncLost: Int = 0,
        val ldpcIters: MutableList<Int> = mutableListOf(),
        val bchErrs: MutableList<Int> = mutableListOf()
    )

    data class DemodResult(val tsBytes: ByteArray, val stats: Stats)

    data class TimingResult(val re: DoubleArray, val im: DoubleArray, val timingOffset: Double)

    /** 4. kuvvet FFT tepe kestirimi (Hz). */
    fun estimateCfo(re: DoubleArray, im: DoubleArray, fs: Int, sr: Int): Double {
        var n = 1
        val limit = minOf(32768, re.size)
        while (n * 2 <= limit) n *= 2
        if (n < 16) return 0.0
        val fre = DoubleArray(n)
        val fim = DoubleArray(n)
        for (i in 0 until n) {
            val x = re[i]
            val y = im[i]
            var zr = x * x - y * y
            var zi = 2.0 * x * y
            val wr = zr * zr - zi * zi
            zi = 2.0 * zr * zi
            zr = wr
            var win = 1.0
            if (n > 1) win = 0.5 * (1.0 - cos(2.0 * PI * i / (n - 1)))
            fre[i] = zr * win
            fim[i] = zi * win
        }
        Fft.fft(fre, fim)
        var bestIdx = 0
        var bestMag = -1.0
        var bestFreq = 0.0
        val maxFreq = 0.05 * fs
        for (k in 0 until n) {
            val f = if (k * 2 <= n) k else k - n
            val freq = f.toDouble() * fs / n
            if (abs(freq) >= maxFreq) continue
            val mag = fre[k] * fre[k] + fim[k] * fim[k]
            if (mag > bestMag) {
                bestMag = mag
                bestIdx = k
                bestFreq = freq
            }
        }
        return bestFreq / 4.0
    }

    /** Gardner zamanlama + 4. kuvvet PLL (Python optimizeli sürümün birebiri). */
    fun timingAndPll(re: DoubleArray, im: DoubleArray, fs: Int, sr: Int, numSymbols: Int): TimingResult {
        val sps0 = fs.toDouble() / sr
        val n = re.size
        // Kaba başlangıç: güç varyansı minimumu (merkezlerde sabit zarf)
        val testN = minOf(4096, (n / sps0).toInt().coerceAtLeast(16))
        var bestOff = 0.0
        var bestMetric = Double.NEGATIVE_INFINITY
        for (k in 0 until 20) {
            val off = sps0 * k / 20.0
            var mean = 0.0
            var mean2 = 0.0
            for (i in 0 until testN) {
                val p = i * sps0 + off
                val (sr0, si0) = interpAt(re, im, p, n)
                val pw = sr0 * sr0 + si0 * si0
                mean += pw
                mean2 += pw * pw
            }
            mean /= testN
            mean2 /= testN
            val variance = mean2 - mean * mean
            if (-variance > bestMetric) {
                bestMetric = -variance
                bestOff = off
            }
        }
        var pos = bestOff
        var freqInt = 0.0
        val kpT = 0.008
        val kiT = 0.00005
        var phase = 0.0
        var phaseFreq = 0.0
        val kpP = 0.06
        val kiP = 0.003
        val outRe = DoubleArray(numSymbols)
        val outIm = DoubleArray(numSymbols)
        val half = sps0 * 0.5
        var (prevRe, prevIm) = interpAt(re, im, pos, n)
        var count = 0
        val maxPos = (n - 2).toDouble()
        while (count < numSymbols && pos < maxPos) {
            val (currRe, currIm) = interpAt(re, im, pos, n)
            val pm = pos - half
            val (midRe, midIm) = if (pm <= 0.0) re[0] to im[0] else interpAt(re, im, pm, n)
            val eT = -(midRe * (currRe - prevRe) + midIm * (currIm - prevIm))
            freqInt += kiT * eT
            val cph0 = cos(phase)
            val sph0 = sin(phase)
            val rotRe = currRe * cph0 + currIm * sph0
            val rotIm = currIm * cph0 - currRe * sph0
            var th = 4.0 * kotlin.math.atan2(rotIm, rotRe) - PI
            th = (th + PI) % (2.0 * PI) - PI
            val dphi = th * 0.25
            phaseFreq += kiP * dphi
            phase += phaseFreq + kpP * dphi
            val cph = cos(phase)
            val sph = sin(phase)
            outRe[count] = currRe * cph + currIm * sph
            outIm[count] = currIm * cph - currRe * sph
            prevRe = currRe
            prevIm = currIm
            count++
            pos += sps0 + freqInt + kpT * eT
        }
        return TimingResult(outRe.copyOf(count), outIm.copyOf(count), bestOff)
    }

    private fun interpAt(re: DoubleArray, im: DoubleArray, p: Double, n: Int): Pair<Double, Double> {
        if (p <= 0.0) return re[0] to im[0]
        if (p >= n - 1) return re[n - 1] to im[n - 1]
        val i = p.toInt()
        val f = p - i
        val g = 1.0 - f
        return (re[i] * g + re[i + 1] * f) to (im[i] * g + im[i + 1] * f)
    }

    private data class Corr(val pos: Int, val re: Double, val im: Double) {
        val mag: Double get() = sqrt(re * re + im * im)
    }

    /** [from, to) aralığında başlık korelasyonu en büyüğü (konum, karmaşık değer). */
    private fun bestCorr(
        re: DoubleArray, im: DoubleArray, from: Int, to: Int,
        hdrRe: DoubleArray, hdrIm: DoubleArray
    ): Corr {
        var best = Corr(from.coerceAtLeast(0), 0.0, 0.0)
        val last = minOf(to, re.size) - 90
        var start = maxOf(from, 0)
        if (last < start) return best
        while (start <= last) {
            var cr = 0.0
            var ci = 0.0
            for (m in 0 until 90) {
                val hr = hdrRe[m]
                val hi = hdrIm[m]
                val sr = re[start + m]
                val si = im[start + m]
                cr += hr * sr + hi * si
                ci += hr * si - hi * sr
            }
            val mag2 = cr * cr + ci * ci
            if (start == from || mag2 > best.re * best.re + best.im * best.im) {
                best = Corr(start, cr, ci)
            }
            start++
        }
        return best
    }

    /** Global PLHEADER senkronu: (konum, faz). İki tip de denenir. */
    fun findFrameSync(re: DoubleArray, im: DoubleArray, rateLabel: String): Pair<Int, Double> {
        val info = Dvbs2Tables.RATES.getValue(rateLabel)
        var best: Corr? = null
        for (typ in 0..1) {
            val (hr, hi) = PlHeader.symbols(info.modcod, typ)
            val c = bestCorr(re, im, 0, re.size, hr, hi)
            if (best == null || c.mag > best.mag) best = c
        }
        val b = best!!
        return b.pos to kotlin.math.atan2(b.im, b.re)
    }

    /**
     * IQ -> TS. Python demodulate() ile aynı akış:
     * matched filter -> CFO -> Gardner+PLL -> kare kare senkron -> LDPC -> BCH.
     * Pilot modu ilk karede denenir ve kilitlenir.
     */
    fun demodulate(
        inRe: DoubleArray,
        inIm: DoubleArray,
        fs: Int,
        sr: Int,
        rateLabel: String,
        maxFrames: Int = -1,
        ldpcIters: Int = 80,
        rootcode: Int = 0
    ): DemodResult {
        val info = Dvbs2Tables.RATES.getValue(rateLabel)
        val ldpc = LdpcCache.get(rateLabel)
        val stats = Stats()
        val sps = (fs.toDouble() / sr).roundToInt().coerceAtLeast(1)
        val taps = Rrc.taps(0.2, sps)
        val mf = Rrc.convSame(inRe, inIm, taps)
        var yRe = mf.first
        var yIm = mf.second
        val cfo = estimateCfo(yRe, yIm, fs, sr)
        stats.cfoHz = cfo
        if (abs(cfo) > 1.0) {
            for (i in yRe.indices) {
                val a = -2.0 * PI * cfo * i / fs
                val c = cos(a)
                val s = sin(a)
                val x = yRe[i]
                val y = yIm[i]
                yRe[i] = x * c - y * s
                yIm[i] = x * s + y * c
            }
        }
        val totalSyms = (yRe.size.toDouble() * sr / fs).toInt()
        if (totalSyms <= 0) return DemodResult(ByteArray(0), stats)
        val timing = timingAndPll(yRe, yIm, fs, sr, totalSyms)
        stats.timingOffset = timing.timingOffset
        stats.symbols = timing.re.size
        // Baştaki 8 sıfır sembol: zamanlama döngüsünün ilk sembolü atlama ihtimaline karşı
        val symRe = DoubleArray(timing.re.size + 8)
        val symIm = DoubleArray(timing.im.size + 8)
        timing.re.copyInto(symRe, 8)
        timing.im.copyInto(symIm, 8)
        val (pos, phi) = findFrameSync(symRe, symIm, rateLabel)
        stats.syncPos = pos
        stats.syncPhiDeg = phi * 180.0 / PI

        val hdrs = Array(2) { PlHeader.symbols(info.modcod, it) }
        fun hdrCorrAt(p: Int): Double {
            var best = 0.0
            for ((hr, hi) in hdrs) {
                var cr = 0.0
                var ci = 0.0
                for (m in 0 until 90) {
                    val sr0 = symRe[p + m]
                    val si0 = symIm[p + m]
                    cr += hr[m] * sr0 + hi[m] * si0
                    ci += hr[m] * si0 - hi[m] * sr0
                }
                val mg = sqrt(cr * cr + ci * ci)
                if (mg > best) best = mg
            }
            return best
        }
        fun hvAt(p: Int): Pair<Double, Double> {
            var bestRe = 0.0
            var bestIm = 0.0
            var bestMag = -1.0
            for ((hr, hi) in hdrs) {
                var cr = 0.0
                var ci = 0.0
                for (m in 0 until 90) {
                    val sr0 = symRe[p + m]
                    val si0 = symIm[p + m]
                    cr += hr[m] * sr0 + hi[m] * si0
                    ci += hr[m] * si0 - hi[m] * sr0
                }
                val mg = sqrt(cr * cr + ci * ci)
                if (mg > bestMag) {
                    bestMag = mg
                    bestRe = cr
                    bestIm = ci
                }
            }
            return bestRe to bestIm
        }
        fun bestHeader(from: Int, to: Int): Pair<Int, Double> {
            var bp = from
            var bm = -1.0
            for ((hr, hi) in hdrs) {
                val c = bestCorr(symRe, symIm, from, to, hr, hi)
                if (c.mag > bm) {
                    bm = c.mag
                    bp = c.pos
                }
            }
            return bp to bm
        }

        stats.syncCorr = if (pos + 90 <= symRe.size) hdrCorrAt(pos) else 0.0
        if (stats.syncCorr < 25.0) {
            return DemodResult(ByteArray(0), stats)
        }
        // Global faz düzeltmesi
        val cph = cos(-phi)
        val sph = sin(-phi)
        for (i in symRe.indices) {
            val x = symRe[i]
            val y = symIm[i]
            symRe[i] = x * cph - y * sph
            symIm[i] = x * sph + y * cph
        }

        val pilotMask = PilotMask.dataMask
        val frameLen = mapOf(false to 90 + DATA_SYMBOLS, true to 90 + pilotMask.size)
        val tsOut = mutableListOf<Byte>()
        var framesDone = 0
        var pilotsMode: Boolean? = null

        fun decodeOne(blkRe: DoubleArray, blkIm: DoubleArray, pilots: Boolean): Pair<ByteArray?, Boolean> {
            val dsRe0 = blkRe.copyOfRange(90, blkRe.size)
            val dsIm0 = blkIm.copyOfRange(90, blkIm.size)
            val rn = Scramblers.symbolRn(dsRe0.size, rootcode)
            val dsRe = DoubleArray(dsRe0.size)
            val dsIm = DoubleArray(dsIm0.size)
            for (i in dsRe0.indices) {
                val r = rn[i]
                val x = dsRe0[i]
                val y = dsIm0[i]
                when (r) {
                    0 -> { dsRe[i] = x; dsIm[i] = y }
                    1 -> { dsRe[i] = y; dsIm[i] = -x }
                    2 -> { dsRe[i] = -x; dsIm[i] = -y }
                    else -> { dsRe[i] = -y; dsIm[i] = x }
                }
            }
            val dataRe: DoubleArray
            val dataIm: DoubleArray
            if (pilots) {
                dataRe = DoubleArray(DATA_SYMBOLS)
                dataIm = DoubleArray(DATA_SYMBOLS)
                var di = 0
                for (i in pilotMask.indices) {
                    if (pilotMask[i]) {
                        dataRe[di] = dsRe[i]
                        dataIm[di] = dsIm[i]
                        di++
                    }
                }
            } else {
                dataRe = dsRe
                dataIm = dsIm
            }
            var power = 0.0
            for (i in dataRe.indices) power += dataRe[i] * dataRe[i] + dataIm[i] * dataIm[i]
            power /= dataRe.size
            val amp = sqrt(power)
            val a1 = amp / sqrt(2.0)
            var resid = 0.0
            for (i in dataRe.indices) {
                val hardI = if (dataRe[i] >= 0) a1 else -a1
                val hardQ = if (dataIm[i] >= 0) a1 else -a1
                resid += (dataRe[i] - hardI) * (dataRe[i] - hardI) +
                    (dataIm[i] - hardQ) * (dataIm[i] - hardQ)
            }
            resid /= dataRe.size
            val sigma2 = maxOf(resid / 2.0, 1e-9)
            val llr = DoubleArray(FRAME_BITS)
            val scale = 2.0 * a1 / sigma2
            for (i in dataRe.indices) {
                llr[2 * i] = scale * dataRe[i]
                llr[2 * i + 1] = scale * dataIm[i]
            }
            val dec = ldpc.decode(llr, maxIter = ldpcIters)
            stats.ldpcIters.add(dec.iters)
            if (!dec.ok) return null to false
            val bchBits = dec.bits.copyOfRange(0, info.nbch)
            val (dataBits, nerr) = Bch.decode(bchBits, info.bchT, info.kbch)
            if (dataBits == null) {
                stats.bchFail++
                return null to false
            }
            stats.bchErrs.add(nerr)
            val rnd = Scramblers.bbRandomise(info.kbch)
            val descr = IntArray(info.kbch) { dataBits[it] xor rnd[it] }
            return BbFrame.bitsToTs(descr) to true
        }

        var fstart = run {
            val segEnd = minOf(frameLen.getValue(false), symRe.size)
            val (p0, m0) = bestHeader(0, segEnd)
            if (m0 >= 25.0) p0 else pos
        }

        while (fstart + 90 <= symRe.size) {
            var hv = hvAt(fstart)
            if (sqrt(hv.first * hv.first + hv.second * hv.second) < 20.0) {
                val lo = maxOf(0, fstart - 2000)
                val hi = minOf(symRe.size - 90, fstart + 4000)
                if (hi <= lo) break
                val (p2, m2) = bestHeader(lo, hi + 90)
                if (m2 < 25.0) {
                    stats.syncLost++
                    break
                }
                fstart = p2
                hv = hvAt(fstart)
            }
            val hvMag = sqrt(hv.first * hv.first + hv.second * hv.second)
            val snap = if (hvMag > 70.0) {
                val ang = kotlin.math.atan2(hv.second, hv.first)
                kotlin.math.round(ang / (PI / 2)) * (PI / 2)
            } else 0.0
            val attempts = if (pilotsMode != null) listOf(pilotsMode!!) else listOf(false, true)
            var dataBytes: ByteArray? = null
            var ok = false
            for (pm in attempts) {
                val need = frameLen.getValue(pm)
                val avail = symRe.size - fstart
                if (avail < 90 + 1000) continue
                val blkRe = DoubleArray(need)
                val blkIm = DoubleArray(need)
                val copyN = minOf(avail, need)
                System.arraycopy(symRe, fstart, blkRe, 0, copyN)
                System.arraycopy(symIm, fstart, blkIm, 0, copyN)
                if (snap != 0.0) {
                    val c = cos(-snap)
                    val s = sin(-snap)
                    for (i in blkRe.indices) {
                        val x = blkRe[i]
                        val y = blkIm[i]
                        blkRe[i] = x * c - y * s
                        blkIm[i] = x * s + y * c
                    }
                }
                val (tb, tok) = decodeOne(blkRe, blkIm, pm)
                if (tok) {
                    dataBytes = tb
                    ok = true
                    if (pilotsMode == null) {
                        pilotsMode = pm
                        stats.pilots = pm
                    }
                    break
                }
            }
            if (ok && dataBytes != null) {
                for (b in dataBytes) tsOut.add(b)
                framesDone++
                if (maxFrames > 0 && framesDone >= maxFrames) break
            } else {
                stats.ldpcFail++
            }
            val step = frameLen.getValue(pilotsMode ?: false)
            val nxt = fstart + step
            val lo = maxOf(0, nxt - 3000)
            val hi = minOf(symRe.size - 90, nxt + 3000)
            if (hi <= lo) break
            val (p2, m2) = bestHeader(lo, hi + 90)
            if (m2 < 25.0) {
                stats.syncLost++
                break
            }
            fstart = p2
        }
        stats.ok = framesDone > 0
        stats.frames = framesDone
        val out = ByteArray(tsOut.size)
        for (i in tsOut.indices) out[i] = tsOut[i]
        return DemodResult(out, stats)
    }
}
