#!/usr/bin/env python3
"""
DVB-S2 QPSK zinciri — kendi demodülatörümüzün Python referansı.

TX (test sinyali üretimi): TS -> BBFRAME -> enerji dağıtma (PRBS15) -> BCH -> LDPC
                           -> takımyıldız karıştırma -> PLHEADER -> RRC -> IQ
RX (ürünün kalbi)        : IQ -> RRC eşleştirme -> CFO kestirimi -> Gardner zamanlama
                           -> 4. kuvvet PLL -> PLHEADER senkronu -> LLR -> LDPC (min-sum)
                           -> BCH (BM) -> descramble -> BBFRAME -> TS

Tablolar tools/dvbs2_tables.py (gr-dvbs2'den makineyle çıkarıldı).
Kodlayıcılar gr-dvbs2'deki algoritmaların birebir taşınmasıdır; çözücüler
(BM BCH, min-sum LDPC, DSP senkronu) bu projenin kendi geliştirmesidir.
Aynı algoritma Android'de domain/dvbs2/ altında Kotlin'e taşınır.

Yalnızca normal frame + QPSK + pilotsuz mod desteklenir (v1).
"""
from __future__ import annotations

import math

import numpy as np

from dvbs2_tables import BCH_MINPOLYS, G7, LDPC_TAB, PH_SCRAM, PH_SYNC, RATES

FRAME_BITS = 64800


# --------------------------------------------------------------------------
# GF(2^16) — BCH için. Asal polinom = M(α) = BCH_MINPOLYS[0] (artan katsayılar)
# --------------------------------------------------------------------------
class GF16:
    def __init__(self, prim_coeffs_asc):
        prim = 0
        for i, c in enumerate(prim_coeffs_asc):
            if c:
                prim |= 1 << i
        self.prim = prim
        self.exp = np.zeros(131070, dtype=np.int64)
        self.log = np.zeros(65536, dtype=np.int64)
        x = 1
        for i in range(65535):
            self.exp[i] = x
            self.log[x] = i
            x <<= 1
            if x & 0x10000:
                x ^= prim
            x &= 0xFFFF
        self.exp[65535:] = self.exp[:65535]

    def mul(self, a, b):
        if a == 0 or b == 0:
            return 0
        return int(self.exp[self.log[a] + self.log[b]])

    def div(self, a, b):
        if a == 0:
            return 0
        return int(self.exp[self.log[a] - self.log[b] + 65535])

    def pow(self, a, e):
        if a == 0:
            return 0
        return int(self.exp[(self.log[a] * e) % 65535])

    def mul_vec_exp(self, arr, exps):
        """arr[j] * α^exps[j] (numpy vektörü)."""
        out = np.zeros_like(arr)
        nz = arr != 0
        if np.any(nz):
            out[nz] = self.exp[self.log[arr[nz]] + exps[nz]]
        return out

    def minpoly(self, e):
        """α^e'nin minimal polinomu (artan katsayılar, GF(2) üzerinde 0/1)."""
        roots = []
        v = e % 65535
        while v not in roots:
            roots.append(v)
            v = (v * 2) % 65535
        poly = [1]  # artan katsayılar
        for r in roots:
            root = int(self.exp[r]) if r != 0 else 1
            # (x + root) ile makine cinsinden çarp
            new = [0] * (len(poly) + 1)
            for i, c in enumerate(poly):
                new[i + 1] ^= c
                new[i] ^= self.mul(c, root)
            poly = new
        return poly


GF = GF16(BCH_MINPOLYS[0])  # M(α): primitiftir (testte doğrulanır)


def _poly_mul_asc(a, b):
    out = [0] * (len(a) + len(b) - 1)
    for i, x in enumerate(a):
        if x:
            for j, y in enumerate(b):
                if y:
                    out[i + j] ^= 1
    return out


def bch_generator(t):
    """Üreteç polinom g(x) = M(α)·M(α³)·...·M(α^{2t-1}) (artan katsayılar)."""
    g = [1]
    for i in range(t):
        g = _poly_mul_asc(g, BCH_MINPOLYS[i])
    return g


# --------------------------------------------------------------------------
# BCH kodlayıcı — gr-dvbs2 LFSR'ının birebir portu (TX test sinyali için)
# --------------------------------------------------------------------------
def _poly_pack(pin, nbits):
    words = []
    for w in range(nbits // 32):
        word = 0
        for j in range(32):
            if pin[w * 32 + j]:
                word |= 1 << (31 - j)
        words.append(word)
    return words


def bch_encode(data_bits, t):
    """data_bits: 0/1 listesi (kbch adet). Çıkış: kbch + 16t bit (sistematik)."""
    nreg = {12: 6, 10: 5, 8: 4}[t]
    nbits = 16 * t
    mp = _poly_pack(bch_generator(t), nbits)
    shift = [0] * nreg

    def reg_shift(sr):
        for i in range(nreg - 1, 0, -1):
            sr[i] = ((sr[i] >> 1) | (sr[i - 1] << 31)) & 0xFFFFFFFF
        sr[0] >>= 1

    out = list(data_bits)
    for temp in data_bits:
        b = temp ^ (shift[nreg - 1] & 1)
        reg_shift(shift)
        if b:
            for i in range(nreg):
                shift[i] ^= mp[i]
    for _ in range(nbits):
        out.append(shift[nreg - 1] & 1)
        reg_shift(shift)
    return out


# --------------------------------------------------------------------------
# BCH çözücü — sendrom + Berlekamp-Massey + Chien (bu projenin kodu)
# --------------------------------------------------------------------------
def _syndromes(bits, count):
    """S_i = r(α^i), i=1..count. bits MSB-first (ilk bit = x^{n-1} katsayısı)."""
    exps = np.arange(1, count + 1)
    acc = np.zeros(count, dtype=np.int64)
    for b in bits:
        acc = GF.mul_vec_exp(acc, exps) ^ int(b)
    return acc


def _berlekamp_massey(s):
    """s: sendrom dizisi [S1..S2t]. Hata üreteci sigma[0]=1 döner."""
    n = len(s)
    C = [1]
    B = [1]
    L = 0
    m = 1
    b = 1
    for N in range(n):
        # discrepancy
        d = int(s[N])
        for i in range(1, L + 1):
            if i < len(C) and C[i]:
                d ^= GF.mul(C[i], int(s[N - i]))
        if d == 0:
            m += 1
            continue
        T = list(C)
        coef = GF.div(d, b)
        need = len(B) + m
        if len(C) < need:
            C += [0] * (need - len(C))
        for i in range(len(B)):
            if B[i]:
                C[i + m] ^= GF.mul(coef, B[i])
        if 2 * L <= N:
            L = N + 1 - L
            B = T
            b = d
            m = 1
        else:
            m += 1
    return C


def bch_decode(bits, t, kbch):
    """bits: alınan kbch+16t bit. Dönüş: (düzeltilmiş kbch bit, hata_sayısı) veya (None,-1)."""
    n = len(bits)
    res = np.array(bits, dtype=np.int64)
    S = _syndromes(res, 2 * t)
    if not np.any(S):
        return [int(x) for x in res[:kbch]], 0
    sigma = _berlekamp_massey([int(x) for x in S])
    deg = len(sigma) - 1
    while deg > 0 and sigma[deg] == 0:
        deg -= 1
    if deg == 0 or deg > t:
        return None, -1
    # Chien: σ(α^{-e}) == 0 olan e'ler hata konumları (e = x üssü)
    E = np.arange(n)
    acc = np.zeros(n, dtype=np.int64)
    for i in range(deg + 1):
        c = sigma[i]
        if c:
            exps = (-i * E) % 65535
            acc ^= GF.mul_vec_exp(np.full(n, c, dtype=np.int64), exps)
    roots = np.nonzero(acc == 0)[0]
    if len(roots) != deg:
        return None, -1
    for e in roots:
        res[n - 1 - int(e)] ^= 1
    if np.any(_syndromes(res, 2 * t)):
        return None, -1
    return [int(x) for x in res[:kbch]], int(len(roots))


# --------------------------------------------------------------------------
# LDPC — tablo genişletme, kodlama ve min-sum çözme
# --------------------------------------------------------------------------
class Ldpc:
    def __init__(self, rate_label):
        info = RATES[rate_label]
        self.info = info
        self.nbch = info["nbch"]
        self.plen = FRAME_BITS - self.nbch
        q = info["q"]
        tab = LDPC_TAB[info["tab"]]
        d_list = []
        p_list = []
        im = 0
        for row in tab:
            w = row[0]
            for nn in range(360):
                base = nn * q
                for c in range(1, w + 1):
                    p_list.append((row[c] + base) % self.plen)
                    d_list.append(im)
                im += 1
        assert im == self.nbch, (im, self.nbch)
        self.d_arr = np.array(d_list, dtype=np.int64)
        self.p_arr = np.array(p_list, dtype=np.int64)
        # H satırları: bilgi bitleri + p_j + p_{j-1}
        rows = [[] for _ in range(self.plen)]
        for d, p in zip(d_list, p_list):
            rows[p].append(d)
        for j in range(self.plen):
            rows[j].append(self.nbch + j)
            if j > 0:
                rows[j].append(self.nbch + j - 1)
        ev = []
        ec = []
        for c in range(self.plen):
            for v in rows[c]:
                ev.append(v)
                ec.append(c)
        self.ev = np.array(ev, dtype=np.int64)
        self.ec = np.array(ec, dtype=np.int64)
        self.ne = len(ev)

    def encode(self, data_bits):
        data = np.array(data_bits, dtype=np.int64)
        q = np.zeros(self.plen, dtype=np.int64)
        np.bitwise_xor.at(q, self.p_arr, data[self.d_arr])
        par = np.bitwise_xor.accumulate(q)
        return np.concatenate([data, par])

    def syndrome_zero(self, bits):
        s = np.bincount(self.ec, weights=bits[self.ev].astype(float),
                        minlength=self.plen) % 2
        return not np.any(s)

    def decode(self, llr, max_iter=60, scale=0.85):
        """Flooding normalized min-sum. llr = log(P(bit=0)/P(bit=1))."""
        Lq = llr.astype(np.float64).copy()
        r = np.zeros(self.ne, dtype=np.float64)
        hard = (Lq < 0).astype(np.int64)
        for it in range(1, max_iter + 1):
            qmsg = Lq[self.ev] - r
            sgn = np.sign(qmsg)
            sgn[sgn == 0] = 1.0
            absq = np.abs(qmsg)
            prod = np.ones(self.plen)
            np.multiply.at(prod, self.ec, sgn)
            min1 = np.full(self.plen, np.inf)
            np.minimum.at(min1, self.ec, absq)
            absq2 = absq.copy()
            absq2[absq == min1[self.ec]] = np.inf
            min2 = np.full(self.plen, np.inf)
            np.minimum.at(min2, self.ec, absq2)
            mag = np.where(absq == min1[self.ec], min2[self.ec], min1[self.ec])
            mag = np.minimum(mag, 100.0)
            r_new = prod[self.ec] * sgn * mag * scale
            delta = r_new - r
            r = r_new
            np.add.at(Lq, self.ev, delta)
            hard = (Lq < 0).astype(np.int64)
            if self.syndrome_zero(hard):
                return hard, True, it
        return hard, False, max_iter


_LDPC_CACHE = {}


def get_ldpc(rate_label):
    if rate_label not in _LDPC_CACHE:
        _LDPC_CACHE[rate_label] = Ldpc(rate_label)
    return _LDPC_CACHE[rate_label]


# --------------------------------------------------------------------------
# Karıştırıcılar (enerji dağıtma + takımyıldız karıştırma)
# --------------------------------------------------------------------------
def bb_randomise(n):
    sr = 0x4A80
    out = np.empty(n, dtype=np.int64)
    for i in range(n):
        b = (sr ^ (sr >> 1)) & 1
        out[i] = b
        sr >>= 1
        if b:
            sr |= 0x4000
    return out


def _parity_chk(a, b):
    return bin(a & b).count("1") & 1


def symbol_rn(nsym, rootcode=0):
    x = rootcode
    y = 0x3FFFF
    rn = np.empty(nsym, dtype=np.int64)
    for i in range(nsym):
        xa = _parity_chk(x, 0x8050)
        xb = _parity_chk(x, 0x0081)
        xc = x & 1
        x >>= 1
        if xb:
            x |= 0x20000
        ya = _parity_chk(y, 0x04A1)
        yb = _parity_chk(y, 0xFF60)
        yc = y & 1
        y >>= 1
        if ya:
            y |= 0x20000
        rn[i] = ((xa ^ yb) << 1) | (xc ^ yc)
    return rn


# --------------------------------------------------------------------------
# PLHEADER
# --------------------------------------------------------------------------
def b_64_8_code(code):
    temp = 0
    for i, mask in enumerate((0x80, 0x40, 0x20, 0x10, 0x08, 0x04, 0x02)):
        if code & mask:
            temp ^= G7[i]
    out = np.zeros(64, dtype=np.int64)
    for mm in range(32):
        out[2 * mm] = (temp >> (31 - mm)) & 1
        out[2 * mm + 1] = out[2 * mm] ^ (code & 1)
    return out ^ np.array(PH_SCRAM, dtype=np.int64)


def plheader_bits(modcod, typ=0):
    code = (modcod << 2) | typ
    return np.concatenate([np.array(PH_SYNC, dtype=np.int64), b_64_8_code(code)])


_PILOT_MASK_CACHE = None


def pilot_data_mask():
    """Normal frame veri bolumu pilot haritasi (True=veri, False=pilot).

    EN 302 307 / gr-dvbs2 get_slots: 90 sembolluk slotlar; her 16 slotta
    (1440 veri sembolu) bir, son slot haric, 36 pilot sembolu. Toplam
    360 slot, 22 blok, 792 pilot sembolu."""
    global _PILOT_MASK_CACHE
    if _PILOT_MASK_CACHE is None:
        mask = []
        slots = (FRAME_BITS // 2) // 90
        for j in range(slots):
            mask.extend([True] * 90)
            if (j + 1) % 16 == 0 and j < slots - 1:
                mask.extend([False] * 36)
        _PILOT_MASK_CACHE = np.array(mask, dtype=bool)
    return _PILOT_MASK_CACHE


def plheader_symbols(modcod, typ=0):
    bits = plheader_bits(modcod, typ)
    idx = np.arange(90)
    ang = np.pi / 4 + (idx & 1) * (np.pi / 2) + bits * np.pi
    return np.exp(1j * ang)


# --------------------------------------------------------------------------
# BBFRAME — TS baytları <-> kbch bit
# --------------------------------------------------------------------------
def _crc8_bits(bits):
    """DVB CRC-8 (yansıtmalı, poly 0xAB) — ilk 72 bit üzerinden."""
    crc = 0
    for b in bits:
        fb = int(b) ^ (crc & 1)
        crc >>= 1
        if fb:
            crc ^= 0xAB
    return crc


def ts_to_bbframe_bits(ts_bytes, rate_label):
    """TS baytları -> kbch bit. Düzen: [8 mod-adapt][72 BBHEADER][veri][dolgu]."""
    info = RATES[rate_label]
    kbch = info["kbch"]
    upl = len(ts_bytes) * 8
    assert 80 + upl <= kbch, f"TS {upl} bit > kapasite {kbch - 80}"
    hdr = bytearray()
    hdr.append(0x00)                       # mod adaptasyonu baytı
    hdr.append(0x3C)                       # MATYPE (TS, tek akış, CCM)
    hdr += upl.to_bytes(2, "big")          # UPL
    hdr += (kbch - 80 - upl).to_bytes(2, "big")  # DFL
    hdr.append(0x47)                       # SYNC
    hdr += (0).to_bytes(2, "big")          # SYNCD
    bits = np.unpackbits(np.frombuffer(bytes(hdr), dtype=np.uint8)).astype(np.int64)
    assert len(bits) == 72
    crc = _crc8_bits(bits)
    crc_bits = np.array([(crc >> n) & 1 for n in range(8)], dtype=np.int64)
    full = np.zeros(kbch, dtype=np.int64)
    full[:72] = bits
    full[72:80] = crc_bits
    payload = np.unpackbits(np.frombuffer(ts_bytes, dtype=np.uint8)).astype(np.int64)
    full[80:80 + upl] = payload
    return full


def bbframe_bits_to_ts(bits):
    upl = 0
    for b in bits[16:32]:
        upl = (upl << 1) | int(b)
    nbytes = upl // 8
    payload = np.array(bits[80:80 + upl], dtype=np.uint8)
    return np.packbits(payload).tobytes()[:nbytes]


# --------------------------------------------------------------------------
# TX — modülasyon
# --------------------------------------------------------------------------
QPSK_ANG = np.deg2rad([45.0, 315.0, 135.0, 225.0])  # indis = (b0<<1)|b1


def rrc_taps(beta=0.2, sps=2, span=8):
    t = np.arange(-span * sps, span * sps + 1, dtype=float) / sps
    denom = 1 - (2 * beta * t) ** 2
    h = np.sinc(t) * np.cos(np.pi * beta * t) / np.where(denom == 0, 1.0, denom)
    sing = np.abs(denom) < 1e-10
    if np.any(sing):
        # |t| = 1/(2β) tekilliği: limit = (π/4)·sinc(t)
        h[sing] = (np.pi / 4) * np.sinc(t[sing])
    h /= np.sqrt(np.sum(h ** 2))
    return h

def tx_frame_symbols(payload_bits, rate_label, rootcode=0, pilots=False):
    """kbch bit -> FECFRAME sembolleri (PLHEADER hariç veri sembolleri).

    pilots=True ise her 1440 veri sembolunde 36 pilot sembolu eklenir
    (EN 302 307 yerleşimi; pilot değeri 1+0j, scrambler onlardan da geçer)."""
    info = RATES[rate_label]
    ldpc = get_ldpc(rate_label)
    scr = np.array(payload_bits, dtype=np.int64) ^ bb_randomise(len(payload_bits))
    bch = np.array(bch_encode([int(x) for x in scr], info["bch_t"]), dtype=np.int64)
    cw = ldpc.encode(bch)
    pairs = cw.reshape(-1, 2)
    idx = (pairs[:, 0] << 1) | pairs[:, 1]
    syms = np.exp(1j * QPSK_ANG[idx])
    if pilots:
        mask = pilot_data_mask()
        full = np.empty(int(mask.size), dtype=complex)
        full[mask] = syms
        full[~mask] = np.exp(1j * np.pi / 4)  # QPSK köşegeni (PLL dostu)
        rn = symbol_rn(len(full), rootcode)
        return full * np.exp(1j * rn * (np.pi / 2))
    rn = symbol_rn(len(syms), rootcode)
    syms = syms * np.exp(1j * rn * (np.pi / 2))
    return syms


def tx_waveform(frames_payload_bits, rate_label, sr, fs, snr_db=None,
                cfo_hz=0.0, beta=0.2, ppm=0.0, seed=42, pilots=False):
    """Çerçeve bitleri listesinden IQ örneği (float complex). ppm = saat kayması."""
    sps = int(round(fs / sr))
    assert abs(sps * sr - fs) < 1, "fs/sr tam sayı olmalı (test kolaylığı)"
    info = RATES[rate_label]
    all_syms = []
    for payload in frames_payload_bits:
        hdr = plheader_symbols(info["modcod"], 1 if pilots else 0)
        data = tx_frame_symbols(payload, rate_label, pilots=pilots)
        all_syms.append(hdr)
        all_syms.append(data)
    syms = np.concatenate(all_syms)
    return symbols_to_waveform(syms, sr, fs, snr_db, cfo_hz, beta, ppm, seed)


def symbols_to_waveform(syms, sr, fs, snr_db=None, cfo_hz=0.0, beta=0.2, ppm=0.0, seed=42):
    sps = int(round(fs / sr))
    up = np.zeros(len(syms) * sps, dtype=complex)
    up[::sps] = syms
    taps = rrc_taps(beta, sps)
    y = np.convolve(up, taps)
    delay = (len(taps) - 1) // 2
    y = y[delay:delay + len(up)]
    if ppm:
        n = np.arange(len(y))
        # saat kayması: örnek konumlarını yeniden ölçekle (lineer interpolasyon)
        pos = n * (1.0 + ppm * 1e-6)
        y = (np.interp(pos, n, y.real) + 1j * np.interp(pos, n, y.imag))
    if cfo_hz:
        n = np.arange(len(y))
        y = y * np.exp(2j * np.pi * cfo_hz * n / fs)
    if snr_db is not None:
        rng = np.random.default_rng(seed)
        p_sig = np.mean(np.abs(y) ** 2)
        p_noise = p_sig * (10 ** (-snr_db / 10.0)) * sps * (1.0 / max(1, len(taps) // 4))
        # Sembolik SNR yaklaşık: Es/N0 (testlerde ampirik kalibre edildi)
        p_noise = p_sig * (10 ** (-snr_db / 10.0))
        y = y + np.sqrt(p_noise / 2) * (rng.standard_normal(len(y)) +
                                        1j * rng.standard_normal(len(y)))
    return y


def iq_to_int16_bytes(y, scale=9000.0):
    out = np.empty(2 * len(y), dtype=np.int16)
    out[0::2] = np.clip(np.round(y.real * scale), -32768, 32767)
    out[1::2] = np.clip(np.round(y.imag * scale), -32768, 32767)
    return out.tobytes()


def int16_bytes_to_iq(data):
    a = np.frombuffer(data, dtype=np.int16).astype(float)
    return (a[0::2] + 1j * a[1::2]) / 32768.0


# --------------------------------------------------------------------------
# RX — demodülasyon
# --------------------------------------------------------------------------
def _interp_complex(y, pos):
    if np.ndim(pos) == 0:
        p = float(pos)
        n = len(y)
        if p <= 0.0:
            return complex(y[0])
        if p >= n - 1:
            return complex(y[n - 1])
        i = int(p)
        f = p - i
        return complex(y[i] * (1.0 - f) + y[i + 1] * f)
    re = np.interp(pos, np.arange(len(y)), y.real)
    im = np.interp(pos, np.arange(len(y)), y.imag)
    return re + 1j * im


def _estimate_cfo(y, fs, sr):
    """4. kuvvet FFT tepe kestirimi. Dönüş: Hz cinsinden CFO."""
    n = 1 << 15
    seg = y[:n] if len(y) >= n else y
    z = seg ** 4
    z = z * np.hanning(len(z))
    spec = np.abs(np.fft.fftshift(np.fft.fft(z)))
    freqs = np.fft.fftshift(np.fft.fftfreq(len(z), 1.0 / fs))
    # CFO aralığı mantıklı sınırla (±0.05·fs)
    mask = np.abs(freqs) < 0.05 * fs
    idx = np.argmax(np.where(mask, spec, 0))
    return freqs[idx] / 4.0


def _timing_and_pll(y, fs, sr, num_symbols):
    """Gardner zamanlama + 4. kuvvet PLL. (semboller, başarım istatistiği)"""
    sps0 = fs / sr
    # kaba başlangıç: |s^4| toplamını en büyük yapan kesir ofset
    test_n = 4096
    base_idx = np.arange(test_n) * sps0
    best_off, best_metric = 0.0, -1.0
    for off in np.arange(0, sps0, sps0 / 20):
        s = _interp_complex(y, base_idx + off)
        # Merkez örneklerde QPSK genliği sabit: güç varyansı minimum olur.
        # (mean|s|^4 geçişlerde yanıltıcı şekilde büyüyor — deneyle doğrulandı.)
        metric = -np.var(np.abs(s) ** 2)
        if metric > best_metric:
            best_metric, best_off = metric, off
    pos = float(best_off)
    freq_int = 0.0  # PI integral kısmı (örnek/sembol)
    kp_t, ki_t = 0.008, 0.00005
    phase = 0.0
    phase_freq = 0.0
    kp_p, ki_p = 0.06, 0.003
    out = np.empty(num_symbols, dtype=complex)
    yr = y.real.tolist()
    yi = y.imag.tolist()
    n = len(yr)
    half = sps0 * 0.5
    # prev = interp(pos) (ilk curr ile aynı -> ilk Gardner hatası 0)
    i0 = int(pos)
    fr = pos - i0
    prev_re = yr[i0] * (1.0 - fr) + yr[i0 + 1] * fr
    prev_im = yi[i0] * (1.0 - fr) + yi[i0 + 1] * fr
    count = 0
    max_pos = n - 2
    cos = math.cos
    sin = math.sin
    atan2 = math.atan2
    PI = math.pi
    TAU = 2.0 * math.pi
    while count < num_symbols and pos < max_pos:
        i0 = int(pos)
        fr = pos - i0
        curr_re = yr[i0] * (1.0 - fr) + yr[i0 + 1] * fr
        curr_im = yi[i0] * (1.0 - fr) + yi[i0 + 1] * fr
        pm = pos - half
        if pm <= 0.0:
            mid_re = yr[0]
            mid_im = yi[0]
        else:
            i1 = int(pm)
            f1 = pm - i1
            mid_re = yr[i1] * (1.0 - f1) + yr[i1 + 1] * f1
            mid_im = yi[i1] * (1.0 - f1) + yi[i1 + 1] * f1
        # Gardner hatası: -Re(conj(mid) * (curr - prev)) (işaret deneyle doğrulandı)
        e_t = -(mid_re * (curr_re - prev_re) + mid_im * (curr_im - prev_im))
        freq_int += ki_t * e_t
        # PLL (4. kuvvet): QPSK köşegenleri -> 4*ang - pi
        cph = cos(phase)
        sph = sin(phase)
        rot_re = curr_re * cph + curr_im * sph
        rot_im = curr_im * cph - curr_re * sph
        th = 4.0 * atan2(rot_im, rot_re) - PI
        th = (th + PI) % TAU - PI
        dphi = th * 0.25
        phase_freq += ki_p * dphi
        phase += phase_freq + kp_p * dphi
        cph = cos(phase)
        sph = sin(phase)
        out[count] = complex(curr_re * cph + curr_im * sph,
                             curr_im * cph - curr_re * sph)
        prev_re = curr_re
        prev_im = curr_im
        count += 1
        pos += sps0 + freq_int + kp_t * e_t
    return out[:count], {"timing_offset": float(best_off),
                          "symbols": int(count)}

def _find_frame_sync(syms, rate_label):
    """PLHEADER korelasyonu: (konum, faz) döndürür. Belirtilen faz ile
    semboller exp(-1j*phi) çarpılarak hizalanır."""
    info = RATES[rate_label]
    # Pilotlu/pilotsuz başlık tipi (typ 1/0) ikisi de denenir; kodlanmış
    # kısım type bitiyle değiştiği için tek tip şablon pilotlu karede zayıf kalır.
    best_idx, best_val, best_mag = 0, 0j, -1.0
    for typ in (0, 1):
        expected = plheader_symbols(info["modcod"], typ)
        corr = np.correlate(syms, expected, mode="valid")
        mag = np.abs(corr)
        idx = int(np.argmax(mag))
        if mag[idx] > best_mag:
            best_idx, best_val, best_mag = idx, corr[idx], float(mag[idx])
    return best_idx, float(np.angle(best_val))

def demodulate(iq, fs, sr, rate_label, max_frames=None, ldpc_iters=80,
               rootcode=0, debug=False):
    """
    IQ (complex) -> TS baytları. Dönüş: (ts_bytes, istatistik sözlüğü).
    Normal frame, bilinen MODCOD varsayılır; pilot modu otomatik denenir.
    """
    info = RATES[rate_label]
    ldpc = get_ldpc(rate_label)
    taps = rrc_taps(0.2, int(round(fs / sr)))
    y = np.convolve(iq, taps)
    delay = (len(taps) - 1) // 2
    y = y[delay:delay + len(iq)]
    # CFO
    cfo = _estimate_cfo(y, fs, sr)
    if abs(cfo) > 1:
        n = np.arange(len(y))
        y = y * np.exp(-2j * np.pi * cfo * n / fs)
    # Kaç sembol gerekli? (güvenli tahmin)
    total_syms = int(len(y) * sr / fs)
    if total_syms <= 0:
        return b"", {"ok": False, "reason": "sinyal çok kısa"}
    syms, tstat = _timing_and_pll(y, fs, sr, total_syms)
    syms = np.concatenate([np.zeros(8, dtype=complex), syms])
    pos, phi = _find_frame_sync(syms, rate_label)
    corr_mag = max(float(np.abs(np.vdot(plheader_symbols(info["modcod"], t), syms[pos:pos + 90])))
                   for t in (0, 1))
    stats = {"ok": False, "cfo_hz": float(cfo), "sync_pos": int(pos),
             "sync_corr": corr_mag, "sync_phi_deg": float(np.degrees(phi)), **tstat}
    if debug:
        print("RX stats:", stats)
    if corr_mag < 25.0:
        stats["reason"] = "PLHEADER senkronu yok"
        return b"", stats
    syms = syms * np.exp(-1j * phi)
    frame_syms = 90 + FRAME_BITS // 2
    expected_hdrs = [plheader_symbols(info["modcod"], t) for t in (0, 1)]

    def _best_header(seg):
        """Verilen kesimde iki tip başlık için de en iyi (konum, |corr|)."""
        best_p, best_m = 0, -1.0
        for h in expected_hdrs:
            c = np.correlate(seg, h, mode="valid")
            pp = int(np.argmax(np.abs(c)))
            if np.abs(c[pp]) > best_m:
                best_p, best_m = pp, float(np.abs(c[pp]))
        return best_p, best_m

    def _hv_at(pp):
        seg90 = syms[pp:pp + 90]
        v0 = np.vdot(expected_hdrs[0], seg90)
        v1 = np.vdot(expected_hdrs[1], seg90)
        return v0 if abs(v0) >= abs(v1) else v1

    ts_out = bytearray()
    frames_done = 0

    pilot_mask = pilot_data_mask()

    def _decode_one(block, pilots=False):
        """90 başlık + veri sembolleri -> (ts bayt, ok).

        pilots=True ise scrambler tüm bölüme uygulanır, pilotlar atılır."""
        dsyms = block[90:]
        rn = symbol_rn(len(dsyms), rootcode)
        ds2 = dsyms * np.exp(-1j * rn * (np.pi / 2))
        if pilots:
            ds2 = ds2[pilot_mask]
        power = np.mean(np.abs(ds2) ** 2)
        amp = np.sqrt(power)
        hard_i = np.where(ds2.real >= 0, amp / np.sqrt(2), -amp / np.sqrt(2))
        hard_q = np.where(ds2.imag >= 0, amp / np.sqrt(2), -amp / np.sqrt(2))
        resid = np.mean((ds2.real - hard_i) ** 2 + (ds2.imag - hard_q) ** 2)
        sigma2 = max(resid / 2.0, 1e-9)
        a1 = amp / np.sqrt(2)
        llr = np.empty(FRAME_BITS)
        llr[0::2] = 2 * a1 * ds2.real / sigma2
        llr[1::2] = 2 * a1 * ds2.imag / sigma2
        dec, ok, iters = ldpc.decode(llr, max_iter=ldpc_iters)
        stats.setdefault("ldpc_iters", []).append(int(iters))
        if not ok:
            return None, False
        bch_bits = [int(x) for x in dec[:info["nbch"]]]
        data_bits, nerr = bch_decode(bch_bits, info["bch_t"], info["kbch"])
        if data_bits is None:
            stats.setdefault("bch_fail", 0)
            stats["bch_fail"] += 1
            return None, False
        stats.setdefault("bch_errs", []).append(int(nerr))
        descr = np.array(data_bits, dtype=np.int64) ^ bb_randomise(info["kbch"])
        return bbframe_bits_to_ts(descr), True

    # Kareler: ilk PLHEADER'dan itibaren sırayla, her kare kendi fazıyla.
    # Pilot modu ilk karede denenir (önce pilotsuz), sonra kilitlenir.
    frame_len = {False: 90 + FRAME_BITS // 2, True: 90 + int(pilot_mask.size)}
    pilots_mode = None
    seg0 = syms[:frame_len[False]]
    p0, m0 = _best_header(seg0)
    fstart = p0 if m0 >= 25.0 else pos

    while fstart + 90 <= len(syms):
        hv = _hv_at(fstart)
        if np.abs(hv) < 20.0:
            lo = max(0, fstart - 2000)
            hi = min(len(syms) - 90, fstart + 4000)
            if hi <= lo:
                break
            seg = syms[lo:hi + 90]
            p2, m2 = _best_header(seg)
            if m2 < 25.0:
                stats.setdefault("sync_lost", 0)
                stats["sync_lost"] += 1
                break
            fstart = lo + p2
            hv = _hv_at(fstart)
        # Sektör düzeltmesi: yalnızca kilitli karede (|hv| büyük) ve 90° katlarına kırp.
        # İlk karedeki PLL geçiş hatası hv açısını bozuyor; global faz zaten uygulandı.
        if np.abs(hv) > 70.0:
            snap = round(float(np.angle(hv)) / (np.pi / 2)) * (np.pi / 2)
        else:
            snap = 0.0
        attempts = [pilots_mode] if pilots_mode is not None else [False, True]
        data = None
        ok = False
        for pm in attempts:
            need = frame_len[pm]
            blk = syms[fstart:fstart + need]
            if len(blk) < 90 + 1000:
                continue
            if len(blk) < need:
                blk = np.concatenate([blk, np.zeros(need - len(blk), dtype=complex)])
            block = blk * np.exp(-1j * snap) if snap != 0.0 else blk
            data, ok = _decode_one(block, pilots=pm)
            if ok:
                if pilots_mode is None:
                    pilots_mode = pm
                    stats["pilots"] = bool(pm)
                break
        if ok:
            ts_out += data
            frames_done += 1
            if max_frames and frames_done >= max_frames:
                break
        else:
            stats.setdefault("ldpc_fail", 0)
            stats["ldpc_fail"] += 1
        step = frame_len[pilots_mode] if pilots_mode is not None else frame_len[False]
        nxt = fstart + step
        lo = max(0, nxt - 3000)
        hi = min(len(syms) - 90, nxt + 3000)
        if hi <= lo:
            break
        seg = syms[lo:hi + 90]
        p2, m2 = _best_header(seg)
        if m2 < 25.0:
            stats.setdefault("sync_lost", 0)
            stats["sync_lost"] += 1
            break
        fstart = lo + p2
    stats["ok"] = frames_done > 0
    stats["frames"] = frames_done
    return bytes(ts_out), stats
