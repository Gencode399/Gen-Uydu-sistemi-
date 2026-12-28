#!/usr/bin/env python3
"""
GEN Uydu — internetsiz yayın demosu (uçtan uca DVB-S2).

Gerçek bir MPEG-TS yayını (H.264 video + PAT/PMT) üretir, DVB-S2 QPSK 3/4
(pilotlu) ile IQ'ya gömer (SNR/CFO/ppm bozulmalarıyla), kendi
demodülatörümüzle geri çözer; TS'in bayt bayt aynı olduğunu SHA-256 ile,
görüntünün oynadığını ffmpeg ile doğrular ve bir kareyi PNG olarak çıkarır.

Çalıştır:  python3 tools/demo_yayin.py
Çıktı:     samples/cozulmus-yayin-kare.png
"""
import hashlib
import os
import shutil
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
import dvbs2 as D

RATE = "3/4"
SR = 1_000_000
FS = 2_000_000


def ffmpeg_exe():
    try:
        import imageio_ffmpeg
        return imageio_ffmpeg.get_ffmpeg_exe()
    except Exception:
        return shutil.which("ffmpeg")


def make_broadcast_ts(ff, path):
    """4 sn, 320x180 H.264 test yayını (testsrc2: zaman kodu + hareket)."""
    cmd = [ff, "-y", "-v", "error",
           "-f", "lavfi", "-i", "testsrc2=size=320x180:rate=15:duration=4",
           "-c:v", "libx264", "-preset", "ultrafast", "-crf", "28",
           "-g", "15", "-pix_fmt", "yuv420p",
           "-f", "mpegts", path]
    r = subprocess.run(cmd, capture_output=True)
    if r.returncode != 0:
        raise RuntimeError(f"ffmpeg TS üretemedi: {r.stderr.decode()[:500]}")


def main():
    ff = ffmpeg_exe()
    assert ff and os.path.exists(ff), "ffmpeg bulunamadı (imageio-ffmpeg gerekli)"
    here = os.path.dirname(os.path.abspath(__file__))
    samples = os.path.normpath(os.path.join(here, "..", "samples"))
    ts_path = os.path.join(samples, "yayin-ornek.ts")
    make_broadcast_ts(ff, ts_path)
    ts = open(ts_path, "rb").read()
    sha = hashlib.sha256(ts).hexdigest()
    info = D.RATES[RATE]
    per_frame = ((info["kbch"] - 80) // 8 // 188) * 188
    frames = []
    for i in range(0, len(ts), per_frame):
        chunk = ts[i:i + per_frame]
        chunk = chunk + b"\xff" * (per_frame - len(chunk))
        frames.append(D.ts_to_bbframe_bits(chunk, RATE))
    print(f"Yayın TS: {len(ts)} bayt, {len(frames)} DVB-S2 çerçevesi, SHA-256={sha[:16]}…")
    print("TX: QPSK 3/4 pilotlu, SNR=8 dB, CFO=-2500 Hz, 40 ppm")

    iq = D.tx_waveform(frames, RATE, SR, FS, snr_db=8.0, cfo_hz=-2500.0,
                      ppm=40.0, pilots=True)
    print(f"IQ dalga formu: {len(iq)} karmaşık örnek")

    got, stats = D.demodulate(iq, FS, SR, RATE, debug=True)
    print("RX özet:", {k: stats.get(k) for k in
                        ("ok", "frames", "cfo_hz", "pilots", "ldpc_fail", "bch_fail")})
    assert got[:len(ts)] == ts, "TS baytları birebir eşleşmiyor!"
    print("TS bayt bayt birebir ✔  SHA-256:", hashlib.sha256(got[:len(ts)]).hexdigest()[:16], "…")

    # Çözülen TS'i ffmpeg ile gerçekten oynat/çöz ve bir kare çıkar
    dec_path = os.path.join(samples, "cozulmus-yayin.ts")
    with open(dec_path, "wb") as f:
        f.write(got[:len(ts)])
    frame_png = os.path.join(samples, "cozulmus-yayin-kare.png")
    r = subprocess.run([ff, "-y", "-v", "error", "-ss", "2.0", "-i", dec_path,
                        "-frames:v", "1", frame_png], capture_output=True)
    assert r.returncode == 0 and os.path.exists(frame_png), \
        f"kare çıkarılamadı: {r.stderr.decode()[:400]}"
    # Tüm kareleri çözümleyip say (oynatılabilirlik kanıtı)
    r = subprocess.run([ff, "-v", "info", "-i", dec_path, "-f", "null", "-"],
                       capture_output=True, text=True)
    frames_out = [ln for ln in r.stderr.splitlines() if "frame=" in ln]
    print("ffmpeg çözme:", frames_out[-1].strip() if frames_out else "(bilgi yok)")
    print("BAŞARILI: yayın internetsiz, kendi çekirdeğimizle IQ'dan çözüldü ✔")
    print("  kare:", frame_png)


if __name__ == "__main__":
    main()
