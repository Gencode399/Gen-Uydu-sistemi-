package com.genuydu.receiver.domain.dvbs2

import kotlin.math.abs

/**
 * DVB-S2 LDPC (normal frame, 64800 bit).
 * Tablo genişletmesi, sistematik kodlama ve normalize min-sum çözme;
 * Python referansındaki (tools/dvbs2.py Ldpc) algoritmanın birebir karşılığıdır.
 * LLR işareti: log(P(bit=0)/P(bit=1)); negatif LLR = bit 1.
 */
class LdpcCodec(rateLabel: String) {

    val info: Dvbs2Tables.RateInfo = Dvbs2Tables.RATES.getValue(rateLabel)
    val nbch: Int = info.nbch
    val plen: Int = FRAME_BITS - nbch

    /** Kenar dizileri: ev[] değişken düğüm, ec[] sağlama düğümü (toplam ne kenar). */
    val ev: IntArray
    val ec: IntArray
    val ne: Int

    private val dArr: IntArray
    private val pArr: IntArray

    /** Sağlama başına kenar indisleri (çözücü döngüsü için). */
    private val checkEdges: Array<IntArray>

    init {
        val q = info.q
        val tab = Dvbs2Tables.LDPC_TAB.getValue(info.tab)
        val dList = mutableListOf<Int>()
        val pList = mutableListOf<Int>()
        var im = 0
        for (row in tab) {
            val w = row[0]
            for (nn in 0 until 360) {
                val base = nn * q
                for (c in 1..w) {
                    pList.add((row[c] + base) % plen)
                    dList.add(im)
                }
                im++
            }
        }
        check(im == nbch) { "LDPC genişletme hatası: im=$im nbch=$nbch" }
        dArr = dList.toIntArray()
        pArr = pList.toIntArray()

        // H satırları: bilgi bitleri + p_j + p_{j-1}
        val rows = Array(plen) { mutableListOf<Int>() }
        for (idx in dList.indices) rows[pList[idx]].add(dList[idx])
        for (j in 0 until plen) {
            rows[j].add(nbch + j)
            if (j > 0) rows[j].add(nbch + j - 1)
        }
        val evList = mutableListOf<Int>()
        val ecList = mutableListOf<Int>()
        val ce = Array(plen) { mutableListOf<Int>() }
        for (c in 0 until plen) {
            for (v in rows[c]) {
                val ei = evList.size
                evList.add(v)
                ecList.add(c)
                ce[c].add(ei)
            }
        }
        ev = evList.toIntArray()
        ec = ecList.toIntArray()
        ne = ev.size
        checkEdges = Array(plen) { ce[it].toIntArray() }
    }

    /** Sistematik kodlama: çıkış = [veri (nbch bit), parity (plen bit)]. */
    fun encode(dataBits: IntArray): IntArray {
        val acc = IntArray(plen)
        for (idx in dArr.indices) {
            if (dataBits[dArr[idx]] != 0) acc[pArr[idx]] = acc[pArr[idx]] xor 1
        }
        val parity = IntArray(plen)
        var run = 0
        for (j in 0 until plen) {
            run = run xor acc[j]
            parity[j] = run
        }
        val out = IntArray(FRAME_BITS)
        dataBits.copyInto(out)
        parity.copyInto(out, nbch)
        return out
    }

    fun syndromeZero(bits: IntArray): Boolean {
        for (c in 0 until plen) {
            var s = 0
            for (ei in checkEdges[c]) s = s xor bits[ev[ei]]
            if (s != 0) return false
        }
        return true
    }

    data class DecodeResult(val bits: IntArray, val ok: Boolean, val iters: Int)

    /**
     * Flooding normalize min-sum. Python ile aynı: ölçek 0,85; büyüklük tavanı 100;
     * eşit minimumlarda ikinci minimum "kesin büyük" değerlerden alınır.
     */
    fun decode(llrIn: DoubleArray, maxIter: Int = 60, scale: Double = 0.85): DecodeResult {
        val lq = llrIn.copyOf()
        val r = DoubleArray(ne)
        val rNew = DoubleArray(ne)
        var hard = IntArray(FRAME_BITS) { if (lq[it] < 0.0) 1 else 0 }
        var scratchQ = DoubleArray(64)
        var scratchS = DoubleArray(64)
        var scratchA = DoubleArray(64)

        for (it in 1..maxIter) {
            for (c in 0 until plen) {
                val edges = checkEdges[c]
                val deg = edges.size
                if (deg > scratchQ.size) {
                    scratchQ = DoubleArray(deg)
                    scratchS = DoubleArray(deg)
                    scratchA = DoubleArray(deg)
                }
                var prod = 1.0
                var min1 = Double.POSITIVE_INFINITY
                var min2 = Double.POSITIVE_INFINITY
                for (k in 0 until deg) {
                    val ei = edges[k]
                    val q = lq[ev[ei]] - r[ei]
                    var s = if (q > 0.0) 1.0 else if (q < 0.0) -1.0 else 0.0
                    if (s == 0.0) s = 1.0
                    val a = abs(q)
                    scratchQ[k] = q
                    scratchS[k] = s
                    scratchA[k] = a
                    prod *= s
                    if (a < min1) {
                        min2 = min1
                        min1 = a
                    } else if (a > min1 && a < min2) {
                        min2 = a
                    }
                }
                for (k in 0 until deg) {
                    val a = scratchA[k]
                    var mag = if (a == min1) min2 else min1
                    if (mag > 100.0) mag = 100.0
                    rNew[edges[k]] = prod * scratchS[k] * mag * scale
                }
            }
            for (ei in 0 until ne) {
                val delta = rNew[ei] - r[ei]
                r[ei] = rNew[ei]
                lq[ev[ei]] = lq[ev[ei]] + delta
            }
            hard = IntArray(FRAME_BITS) { idx -> if (lq[idx] < 0.0) 1 else 0 }
            if (syndromeZero(hard)) return DecodeResult(hard, true, it)
        }
        return DecodeResult(hard, false, maxIter)
    }

    companion object {
        const val FRAME_BITS = 64800
    }
}

/** Oran başına tekil codec (kısa ömürlü alıcı iş parçacığından erişilir). */
object LdpcCache {
    private val cache = mutableMapOf<String, LdpcCodec>()

    @Synchronized
    fun get(rateLabel: String): LdpcCodec =
        cache.getOrPut(rateLabel) { LdpcCodec(rateLabel) }
}
