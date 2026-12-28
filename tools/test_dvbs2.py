#!/usr/bin/env python3
"""DVB-S2 zincir testleri (asama asama): python3 tools/test_dvbs2.py [bolum]"""
import os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
import dvbs2 as D
from dvbs2_tables import BCH_MINPOLYS, RATES

def gf_check():
    # primitiflik: alpha'nin mertebesi 65535 olmali
    assert D.GF.pow(2, 65535) == 1 and D.GF.pow(2, 65535 // 3) != 1 and D.GF.pow(2, 65535 // 5) != 1 and D.GF.pow(2, 65535 // 17) != 1
    ok = 0
    for i in range(12):
        mp = D.GF.minpoly(2 * i + 1)
        expect = BCH_MINPOLYS[i]
        # katsayi uzunluklari farkli olabilir (bas katsayi 1); esitlik tam liste uzerinden
        m = max(len(mp), len(expect))
        mp_p = mp + [0] * (m - len(mp)); ex_p = expect + [0] * (m - len(expect))
        if mp_p == ex_p: ok += 1
        else: print(f"  minpoly {2*i+1}: hesap={mp} beklenen={expect}")
    print(f"GF minpoly eslesmesi: {ok}/12")
    return ok == 12

def bch_check():
    rng = np.random.default_rng(7)
    ok_all = True
    for t, kbch in [(12, 48408), (10, 43040), (8, 57472)]:
        data = [int(x) for x in rng.integers(0, 2, kbch)]
        cw = D.bch_encode(data, t)
        assert len(cw) == kbch + 16 * t
        # sendrom sifir mi (kodlayici dogrulamasi)
        nz = np.any(D._syndromes(np.array(cw), 2 * t))
        if nz: print(f"  BCH t={t}: kodlayici sendromu SIFIR DEGIL!"); ok_all = False
        for nerr in [0, 1, t]:
            rx = list(cw)
            pos = rng.choice(len(rx), size=nerr, replace=False) if nerr else []
            for p in pos: rx[p] ^= 1
            dec, ne = D.bch_decode(rx, t, kbch)
            good = dec == data
            print(f"  BCH t={t} hata={nerr}: {'OK' if good else 'BASARISIZ'}")
            ok_all = ok_all and good
    return ok_all

def ldpc_check():
    rng = np.random.default_rng(11)
    info = RATES["3/4"]
    ldpc = D.get_ldpc("3/4")
    data = rng.integers(0, 2, info["nbch"])
    cw = ldpc.encode(data)
    print("  encode syndrome sıfır:", ldpc.syndrome_zero(cw))
    # kusursuz LLR
    llr = np.where(cw == 0, 8.0, -8.0)
    dec, ok, it = ldpc.decode(llr, max_iter=10)
    print(f"  temiz LLR decode: ok={ok} iter={it} birebir={np.array_equal(dec, cw)}")
    # AWGN (QPSK, Es/N0 ~ 4.5 dB)
    for snr_db in [6.0, 4.5]:
        esn0 = 10 ** (snr_db / 10)
        sigma = np.sqrt(1.0 / (2 * esn0))
        sym = np.exp(1j * D.QPSK_ANG[(cw.reshape(-1,2)[:,0]<<1) | cw.reshape(-1,2)[:,1]])
        noisy = sym + sigma * (rng.standard_normal(len(sym)) + 1j * rng.standard_normal(len(sym)))
        a1 = 1 / np.sqrt(2)
        llr = np.empty(64800)
        llr[0::2] = 2 * a1 * noisy.real / sigma**2 * 0.5
        llr[1::2] = 2 * a1 * noisy.imag / sigma**2 * 0.5
        dec, ok, it = ldpc.decode(llr, max_iter=60)
        print(f"  AWGN Es/N0={snr_db}dB: ok={ok} iter={it} birebir={np.array_equal(dec, cw)}")

def iq_check():
    ts = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "samples", "ornek-trt-kanallari.ts"), "rb").read()
    rate, sr, fs = "3/4", 1_000_000, 2_000_000
    info = RATES[rate]
    per_frame = ((info["kbch"] - 80) // 8 // 188) * 188
    nframes = 3
    payloads, expect = [], bytearray()
    for f in range(nframes):
        chunk = ts[f*per_frame:(f+1)*per_frame]
        chunk = chunk + b"\xff" * (per_frame - len(chunk))
        expect += chunk
        payloads.append(D.ts_to_bbframe_bits(bytes(chunk), rate))
    for snr, cfo, ppm in [(None, 0.0, 0.0), (12.0, 1500.0, 0.0), (9.0, -3000.0, 25.0)]:
        iq = D.tx_waveform(payloads, rate, sr, fs, snr_db=snr, cfo_hz=cfo, ppm=ppm)
        got, stats = D.demodulate(iq, fs, sr, rate, debug=True)
        ok = bytes(expect) == got[:len(expect)]
        frames_ok = got[:len(expect)] == bytes(expect)
        print(f"IQ snr={snr} cfo={cfo} ppm={ppm}: ok={ok} frames={stats.get('frames')} len={len(got)} (beklenen {len(expect)})")
        if not ok and got:
            # ilk uyumsuzlugu bul
            for i,(a,b) in enumerate(zip(got, expect)):
                if a != b:
                    print(f"  ilk fark bayt {i}: got={a:#x} exp={b:#x}"); break

def stream_check():
    """StreamDemod: blok blok beslemede batch demodulate ile birebir ayni TS."""
    ts = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "samples", "ornek-trt-kanallari.ts"), "rb").read()
    rate, sr, fs = "3/4", 1_000_000, 2_000_000
    info = RATES[rate]
    per_frame = ((info["kbch"] - 80) // 8 // 188) * 188
    payloads, expect = [], bytearray()
    for f in range(3):
        chunk = ts[f*per_frame:(f+1)*per_frame]
        chunk = chunk + b"\xff" * (per_frame - len(chunk))
        expect += chunk
        payloads.append(D.ts_to_bbframe_bits(bytes(chunk), rate))
    expect = bytes(expect)
    all_ok = True
    for pilots, snr, cfo, ppm in [(False, 12.0, 1500.0, 0.0), (True, 9.0, -3000.0, 25.0)]:
        iq = D.tx_waveform(payloads, rate, sr, fs, snr_db=snr, cfo_hz=cfo, ppm=ppm, pilots=pilots)
        batch, _ = D.demodulate(iq, fs, sr, rate)
        sd = D.StreamDemod(fs, sr, rate)
        out = bytearray()
        i = 0
        stride = 16384
        while i < len(iq):
            seg = iq[i:i+stride]
            out += sd.feed(seg.real, seg.imag)
            i += stride
        out += sd.flush()
        ok = bytes(out) == expect and bytes(out) == batch[:len(expect)]
        all_ok = all_ok and ok
        print(f"STREAM pilots={pilots}: ok={ok} len={len(out)} stats_frames={sd.stats['frames']} ldpc_fail={sd.stats['ldpc_fail']}")
    print("stream tamami:", "OK" if all_ok else "FAIL")


if __name__ == "__main__":
    part = sys.argv[1] if len(sys.argv) > 1 else "all"
    if part in ("all", "gf"): gf_check()
    if part in ("all", "bch"): bch_check()
    if part in ("all", "ldpc"): ldpc_check()
    if part in ("all", "iq"): iq_check()
    if part in ("all", "stream"): stream_check()
