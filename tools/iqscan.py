#!/usr/bin/env python3
"""
SDR spektrum tarayici (transponder bulucu).

Bu modul, Android uygulamasindaki domain/SdrSpectrumScanner.kt'nin
birebir Python karsiligidir.

Calisma mantigi (Welch yontemiyle spektrum kestirimi):
  1) IQ ornekleri 4096'lik cerceveler halinde Hann penceresiyle bolunur.
  2) Her cercevenin FFT gucu ortalanir -> ortalama spektrum (PSD).
  3) Gurultu tabani = PSD'nin medyani; esik = taban + 6 dB.
  4) Esigi asan araliklar "tasiyici" sayilir; merkez frekans agirlikli
     merkez (centroid), bant genisligi aralik genisligi, SNR = tepe/taban.

Gercek hatta bu, LNB'nin IF ciktisini (950-2150 MHz) SDR ile ornekleyip
hangi frekansta transponder oldugunu bulmak icin kullanilan tekniktir
("sinyal bulma"). DVB-S2 demodulasyonu (LDPC/cozme) ayri bir asama olup
yol haritasindadir; buradaki gorev sinyali bulmak ve kataloglamaktir.
"""
import math

import numpy as np

FRAME = 4096
HOP = 2048
THRESHOLD_DB = 6.0
MIN_WIDTH_BINS = 3
MERGE_GAP_BINS = 2


def welch_psd(iq: np.ndarray) -> np.ndarray:
    """Kompleks IQ dizisinden ortalanmis guc spektrumu (fftshift'li)."""
    win = np.hanning(FRAME)
    acc = np.zeros(FRAME)
    count = 0
    for start in range(0, max(0, len(iq) - FRAME + 1), HOP):
        seg = iq[start:start + FRAME] * win
        spec = np.fft.fft(seg)
        acc += (spec.real ** 2 + spec.imag ** 2)
        count += 1
    if count == 0:
        return acc
    return np.fft.fftshift(acc / count)


def detect_carriers(psd: np.ndarray, fs_hz: float):
    """PSD'den tasiyici listesi uretir: (merkez_offset_hz, bant_genisligi_hz, snr_db)."""
    n = len(psd)
    if n == 0:
        return []
    floor = float(np.median(psd))
    if floor <= 0:
        return []
    thr = floor * (10.0 ** (THRESHOLD_DB / 10.0))
    mask = psd > thr

    # esigi asan araliklar (kucuk bosluklari koprule)
    regions = []
    i = 0
    while i < n:
        if not mask[i]:
            i += 1
            continue
        j = i
        gap = 0
        last = i
        while j + 1 < n:
            if mask[j + 1]:
                last = j + 1
                gap = 0
            else:
                gap += 1
                if gap > MERGE_GAP_BINS:
                    break
            j += 1
        regions.append((i, last))
        i = last + 1

    bin_hz = fs_hz / n
    out = []
    for a, b in regions:
        width_bins = b - a + 1
        if width_bins < MIN_WIDTH_BINS:
            continue
        seg = psd[a:b + 1]
        weights = np.maximum(seg - floor, 0.0)
        wsum = weights.sum()
        if wsum <= 0:
            continue
        centroid_bin = float((np.arange(a, b + 1) * weights).sum() / wsum)
        peak = float(seg.max())
        out.append((
            (centroid_bin - n / 2) * bin_hz,      # merkez ofseti (Hz, 0 = bant merkezi)
            width_bins * bin_hz,                   # dolu bant genisligi (Hz)
            10.0 * math.log10(peak / floor),       # SNR (dB)
        ))
    out.sort(key=lambda c: c[0])
    return out


def scan_iq(iq: np.ndarray, fs_hz: float):
    return detect_carriers(welch_psd(iq), fs_hz)


def load_iq_int16(path: str) -> np.ndarray:
    """I/Q interleaved int16 (little-endian) dosyayi float komplekse cevirir."""
    raw = np.fromfile(path, dtype="<i2")
    if raw.size % 2:
        raw = raw[:-1]
    iq = raw[0::2].astype(np.float64) / 32768.0
    qq = raw[1::2].astype(np.float64) / 32768.0
    return iq + 1j * qq
