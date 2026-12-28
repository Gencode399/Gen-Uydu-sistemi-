package com.genuydu.receiver.domain.dvbs2

/**
 * GF(2^16) — DVB-S2 BCH için. Asal polinom = M(α) = BCH_MINPOLYS[0].
 * Python referansındaki (tools/dvbs2.py GF16) algoritmanın birebir karşılığıdır.
 */
class Gf16(primCoeffsAsc: IntArray) {

    val prim: Int
    val exp = IntArray(131070)
    val log = IntArray(65536)

    init {
        var p = 0
        for (i in primCoeffsAsc.indices) {
            if (primCoeffsAsc[i] != 0) p = p or (1 shl i)
        }
        prim = p
        var x = 1
        for (i in 0 until 65535) {
            exp[i] = x
            log[x] = i
            x = x shl 1
            if (x and 0x10000 != 0) x = x xor prim
            x = x and 0xFFFF
        }
        for (i in 65535 until 131070) exp[i] = exp[i - 65535]
    }

    fun mul(a: Int, b: Int): Int = if (a == 0 || b == 0) 0 else exp[log[a] + log[b]]

    fun div(a: Int, b: Int): Int = exp[log[a] - log[b] + 65535]

    fun pow(a: Int, e: Int): Int = if (a == 0) 0 else exp[(log[a] * e) % 65535]

    /** α^e'nin minimal polinomu (artan katsayılar, GF(2) üzerinde 0/1). */
    fun minpoly(e: Int): IntArray {
        val roots = mutableListOf<Int>()
        var v = e % 65535
        while (v !in roots) {
            roots.add(v)
            v = (v * 2) % 65535
        }
        var poly = intArrayOf(1)
        for (r in roots) {
            val root = if (r != 0) exp[r] else 1
            val nxt = IntArray(poly.size + 1)
            for (i in poly.indices) {
                val c = poly[i]
                nxt[i] = nxt[i] xor c
                nxt[i] = nxt[i] xor mul(c, root)
            }
            poly = nxt
        }
        return poly
    }

    companion object {
        /** M(α) primitiftir (Python testinde doğrulanmıştır). */
        val GF: Gf16 = Gf16(Dvbs2Tables.BCH_MINPOLYS[0])
    }
}

/**
 * DVB-S2 BCH dış kodu (t = 8/10/12). Kodlayıcı gr-dvbs2 LFSR'ının portu,
 * çözücü sendrom + Berlekamp-Massey + Chien (bu projenin kodu).
 */
object Bch {

    private fun polyMulAsc(a: IntArray, b: IntArray): IntArray {
        val out = IntArray(a.size + b.size - 1)
        for (i in a.indices) {
            if (a[i] != 0) {
                for (j in b.indices) {
                    if (b[j] != 0) out[i + j] = out[i + j] xor 1
                }
            }
        }
        return out
    }

    /** Üreteç polinom g(x) = M(α)·M(α³)·…·M(α^{2t-1}) (artan katsayılar). */
    fun generator(t: Int): IntArray {
        var g = intArrayOf(1)
        for (i in 0 until t) g = polyMulAsc(g, Dvbs2Tables.BCH_MINPOLYS[i])
        return g
    }

    private fun polyPack(pin: IntArray, nbits: Int): UIntArray {
        val words = UIntArray(nbits / 32)
        for (w in words.indices) {
            var word = 0u
            for (j in 0 until 32) {
                if (pin[w * 32 + j] != 0) word = word or (1u shl (31 - j))
            }
            words[w] = word
        }
        return words
    }

    /** Sistematik kodlama: çıkış = [veri (kbch bit), parity (16t bit)]. */
    fun encode(dataBits: IntArray, t: Int): IntArray {
        val nreg = mapOf(12 to 6, 10 to 5, 8 to 4).getValue(t)
        val nbits = 16 * t
        val mp = polyPack(generator(t), nbits)
        val shift = UIntArray(nreg)

        fun regShift(sr: UIntArray) {
            for (i in nreg - 1 downTo 1) {
                sr[i] = ((sr[i] shr 1) or (sr[i - 1] shl 31))
            }
            sr[0] = sr[0] shr 1
        }

        val out = IntArray(dataBits.size + nbits)
        dataBits.copyInto(out)
        var oi = dataBits.size
        for (temp in dataBits) {
            val b = temp xor (shift[nreg - 1].toInt() and 1)
            regShift(shift)
            if (b != 0) {
                for (i in 0 until nreg) shift[i] = shift[i] xor mp[i]
            }
        }
        repeat(nbits) {
            out[oi++] = shift[nreg - 1].toInt() and 1
            regShift(shift)
        }
        return out
    }

    private fun syndromes(bits: IntArray, count: Int): IntArray {
        val gf = Gf16.GF
        val acc = IntArray(count)
        for (b in bits) {
            for (j in 0 until count) {
                acc[j] = gf.mul(acc[j], gf.exp[j + 1]) xor b
            }
        }
        return acc
    }

    private fun berlekampMassey(s: IntArray): IntArray {
        val gf = Gf16.GF
        var c = mutableListOf(1)
        var b = mutableListOf(1)
        var l = 0
        var m = 1
        var bb = 1
        for (n in s.indices) {
            var d = s[n]
            for (i in 1..l) {
                if (i < c.size && c[i] != 0) d = d xor gf.mul(c[i], s[n - i])
            }
            if (d == 0) {
                m++
                continue
            }
            val tList = c.toMutableList()
            val coef = gf.div(d, bb)
            val need = b.size + m
            while (c.size < need) c.add(0)
            for (i in b.indices) {
                if (b[i] != 0) c[i + m] = c[i + m] xor gf.mul(coef, b[i])
            }
            if (2 * l <= n) {
                l = n + 1 - l
                b = tList
                bb = d
                m = 1
            } else {
                m++
            }
        }
        return c.toIntArray()
    }

    /**
     * bits: alınan kbch+16t bit.
     * Dönüş: (düzeltilmiş ilk kbch bit, hata sayısı) veya (null, -1).
     */
    fun decode(bits: IntArray, t: Int, kbch: Int): Pair<IntArray?, Int> {
        val gf = Gf16.GF
        val n = bits.size
        val res = bits.copyOf()
        val syn = syndromes(res, 2 * t)
        if (syn.all { it == 0 }) return res.copyOf(kbch) to 0
        val sigma = berlekampMassey(syn)
        var deg = sigma.size - 1
        while (deg > 0 && sigma[deg] == 0) deg--
        if (deg == 0 || deg > t) return null to -1
        // Chien: σ(α^{-e}) == 0 olan e'ler hata konumları (e = x üssü)
        val roots = mutableListOf<Int>()
        for (e in 0 until n) {
            var acc = 0
            for (i in 0..deg) {
                val coef = sigma[i]
                if (coef != 0) {
                    var ex = (-i * e) % 65535
                    if (ex < 0) ex += 65535
                    acc = acc xor gf.mul(coef, gf.exp[ex])
                }
            }
            if (acc == 0) roots.add(e)
        }
        if (roots.size != deg) return null to -1
        for (e in roots) res[n - 1 - e] = res[n - 1 - e] xor 1
        if (syndromes(res, 2 * t).any { it != 0 }) return null to -1
        return res.copyOf(kbch) to roots.size
    }
}
