#!/usr/bin/env python3
"""
Sentetik IQ ornegi uretir: gurultu tabanina 3 tasiyici (transponder taklidi)
gomer. Uygulamadaki SDR spektrum tarayicisini tunersiz/anten siz test etmek
icin kullanilir ("sinyal bulma" asamasinin kaniti).

Kullanim:
    python3 tools/make_sample_iq.py [cikis.raw]
Bilinen tasiyicilar (ornek hizinda, merkezden ofset):
    -1.20 MHz / 360 kHz,  +0.45 MHz / 240 kHz,  +1.65 MHz / 600 kHz
Ornekleme hizi: 4.8 MHz (gercek hatta LNB IF bandinin bir kesiti)
"""
import sys

import numpy as np

FS = 4_800_000
N = 131_072
CARRIERS = [(-1_200_000, 360_000), (450_000, 240_000), (1_650_000, 600_000)]


def make_carrier(rng, n, fs, center_hz, bw_hz, rms):
    white = rng.standard_normal(n) + 1j * rng.standard_normal(n)
    spec = np.fft.fft(white)
    freqs = np.fft.fftfreq(n, d=1.0 / fs)
    keep = np.abs(freqs - center_hz) <= bw_hz / 2
    spec = spec * keep
    sig = np.fft.ifft(spec)
    cur = math_rms(sig)
    return sig * (rms / cur) if cur > 0 else sig


def math_rms(x):
    return float(np.sqrt(np.mean(np.abs(x) ** 2)))


def build(path):
    rng = np.random.default_rng(7)
    sig = (rng.standard_normal(N) + 1j * rng.standard_normal(N)) * 0.06
    for center, bw in CARRIERS:
        sig = sig + make_carrier(rng, N, FS, center, bw, rms=0.30)
    sig = np.clip(sig, -0.95, 0.95)
    inter = np.empty(N * 2, dtype="<i2")
    inter[0::2] = np.round(sig.real * 32767).astype("<i2")
    inter[1::2] = np.round(sig.imag * 32767).astype("<i2")
    inter.tofile(path)
    print(f"yazildi: {path} ({N} IQ ornegi, {N*4} bayt, fs={FS} Hz)")
    print("gomulu tasiyicilar (offset Hz, bw Hz):", CARRIERS)


if __name__ == "__main__":
    build(sys.argv[1] if len(sys.argv) > 1 else "samples/ornek-iq.raw")
