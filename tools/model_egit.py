#!/usr/bin/env python3
"""
GEN Uydu — kanala özel demodülatör modeli eğitimi.

"Özel model eğit": StreamDemod'un zamanlama (Gardner) ve faz (PLL)
kazanç çarpanlarını, kanalın gerçek MODCOD'una uygun eğitim sinyalleri
üzerinde sistematik aramayla (ızgara) en iyi kilit/çözme başarısına
göre seçer; profil `samples/profil-<slug>.json` olarak kaydedilir.
canli_alici.py bu profili (--profil veya çok-kanal IQ modunda otomatik)
uygular.

Eğitim verisi:
  A) Kanalın mevcut bozuk IQ'sunun başı (SNR 8, CFO -2500, 40 ppm)
  B) Sert varyant: SNR 6, CFO +6000, -60 ppm ile aynı TS'ten üretilir.

Kullanım:
  python3 tools/model_egit.py --kanal trt1
  python3 tools/model_egit.py --tum        # tüm kanallar (uzun sürer)
"""
import argparse
import itertools
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
import dvbs2 as D
import kanal_modelleri as KM
import model_yayin as M

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def uint8_to_complex(raw_bytes):
    v = np.frombuffer(raw_bytes, dtype=np.uint8).astype(np.float64)
    if len(v) % 2:
        v = v[:-1]
    return (v[0::2] - 127.5) / 127.5 + 1j * (v[1::2] - 127.5) / 127.5


def expected_ts(ch):
    ts = open(KM.ts_path(ch), "rb").read()
    info = D.RATES[ch["fec"]]
    per_frame = ((info["kbch"] - 80) // 8 // 188) * 188
    nframes = (len(ts) + per_frame - 1) // per_frame
    return ts + b"\xff" * (nframes * per_frame - len(ts))


def run_clip(iq, ch, tm, pm, expect):
    sd = D.StreamDemod(KM.MODEL_FS, KM.MODEL_SR, ch["fec"],
                       timing_mult=tm, phase_mult=pm)
    out = bytearray()
    step = 16384
    for i in range(0, len(iq), step):
        seg = iq[i:i + step]
        out += sd.feed(seg.real, seg.imag)
    out += sd.flush()
    matched = 0
    m = min(len(out), len(expect))
    # ilk uyumsuzluğa kadar eşleşen bayt
    a = bytes(out[:m])
    b = expect[:m]
    if a == b:
        matched = m
    else:
        for k in range(m):
            if a[k] != b[k]:
                matched = k
                break
    score = sd.stats["frames"] * 100000 + matched - sd.stats["ldpc_fail"] * 10000
    return score, sd.stats


def build_clips(ch, clip_samples=900_000):
    raw = open(KM.raw_path(ch), "rb").read(2 * clip_samples)
    clip_a = uint8_to_complex(raw)
    # Sert varyant: ilk 8 kare, SNR6 CFO+6000 -60ppm
    ts = open(KM.ts_path(ch), "rb").read()
    info = D.RATES[ch["fec"]]
    per_frame = ((info["kbch"] - 80) // 8 // 188) * 188
    payloads = []
    for f in range(8):
        chunk = ts[f * per_frame:(f + 1) * per_frame]
        chunk = chunk + b"\xff" * (per_frame - len(chunk))
        payloads.append(D.ts_to_bbframe_bits(bytes(chunk), ch["fec"]))
    clip_b = D.tx_waveform(payloads, ch["fec"], KM.MODEL_SR, KM.MODEL_FS,
                           snr_db=6.0, cfo_hz=6000.0, ppm=-60.0, pilots=True)
    return [("A:model-iq", clip_a), ("B:sert", clip_b)]


def train_channel(ch):
    expect = expected_ts(ch)
    clips = build_clips(ch)
    grid = [0.5, 1.0, 2.0]
    results = []
    print(f"[{ch['slug']}] egitim: {len(clips)} sinyal x {len(grid)*len(grid)} profil")
    for tm, pm in itertools.product(grid, grid):
        total = 0
        frames = 0
        fails = 0
        for name, iq in clips:
            sc, st = run_clip(iq, ch, tm, pm, expect)
            total += sc
            frames += st["frames"]
            fails += st["ldpc_fail"]
        results.append((total, tm, pm, frames, fails))
        print(f"  timing x{tm}  phase x{pm}: skor={total} kare={frames} ldpc_hata={fails}")
    results.sort(reverse=True)
    best_score, btm, bpm, bframes, bfails = results[0]
    base = [r for r in results if r[1] == 1.0 and r[2] == 1.0][0]
    profil = {
        "slug": ch["slug"],
        "kanal": ch["ad"],
        "fec": ch["fec"],
        "timing_mult": btm,
        "phase_mult": bpm,
        "en_iyi_skor": best_score,
        "baz_skor": base[0],
        "kare": bframes,
        "ldpc_hata": bfails,
    }
    out = os.path.join(ROOT, "samples", f"profil-{ch['slug']}.json")
    with open(out, "w", encoding="utf-8") as f:
        json.dump(profil, f, ensure_ascii=False, indent=1)
    print(f"[{ch['slug']}] PROFIL: timing x{btm} phase x{bpm} "
          f"(baz {base[0]} -> {best_score}) -> {out}")
    return profil


def main():
    ap = argparse.ArgumentParser(description="GEN Uydu kanal modeli egitimi")
    ap.add_argument("--kanal", default="trt1")
    ap.add_argument("--tum", action="store_true")
    args = ap.parse_args()
    if args.tum:
        for ch in KM.CHANNELS:
            train_channel(ch)
    else:
        ch = KM.by_slug(args.kanal)
        if ch is None:
            ap.error("bilinmeyen kanal (bkz: canli_alici.py --kanallar)")
        train_channel(ch)
    return 0


if __name__ == "__main__":
    sys.exit(main())
