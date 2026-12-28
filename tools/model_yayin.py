#!/usr/bin/env python3
"""
GEN Uydu — kendi model yayınımızı sıfırdan üretir.

Adım 1: ffmpeg lavfi testsrc2 ile hareketli görüntü + zaman damgası içeren
        H.264 MPEG-TS üretir (samples/model-yayin.ts) — yoksa oluşturur.
Adım 2: Bu TS'i kendi DVB-S2 vericimizle (tools/dvbs2.py) pilotlu, bozuk
        (SNR/CFO/ppm) IQ dalga formuna çevirir (uint8 raw).

Kullanım:
  python3 tools/model_yayin.py                    # varsayılan bozukluklarla üret
  python3 tools/model_yayin.py --out /tmp/model.raw --snr 10 --cfo 1200
Sonra:
  python3 tools/canli_alici.py --dosya samples/model-yayin.raw \
      --format uint8 --fs 2000000 --sr 1000000 --rate 3/4
"""
import argparse
import os
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
import dvbs2 as D

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
DEFAULT_TS = os.path.join(ROOT, "samples", "model-yayin.ts")


def get_ffmpeg():
    try:
        import imageio_ffmpeg
        return imageio_ffmpeg.get_ffmpeg_exe()
    except Exception:
        import shutil
        exe = shutil.which("ffmpeg")
        if not exe:
            raise RuntimeError("ffmpeg bulunamadı (imageio-ffmpeg kurun veya PATH'e ekleyin)")
        return exe


def ensure_model_ts(path, seconds=16, bitrate="450k"):
    if os.path.exists(path) and os.path.getsize(path) > 188 * 10:
        return path
    ff = get_ffmpeg()
    os.makedirs(os.path.dirname(path), exist_ok=True)
    cmd = [ff, "-y", "-v", "error",
           "-f", "lavfi", "-i",
           f"testsrc2=size=640x360:rate=25:duration={seconds}",
           "-c:v", "libx264", "-b:v", bitrate, "-maxrate", "520k",
           "-bufsize", "1M", "-g", "25", "-pix_fmt", "yuv420p",
           "-f", "mpegts", path]
    print("Model TS üretiliyor:", " ".join(cmd))
    subprocess.run(cmd, check=True)
    print(f"Model TS hazır: {path} ({os.path.getsize(path)} bayt)")
    return path


def build_iq(ts_path, out_path, rate="3/4", sr=1_000_000, fs=2_000_000,
             snr_db=8.0, cfo_hz=-2500.0, ppm=40.0, pilots=True):
    ts = open(ts_path, "rb").read()
    info = D.RATES[rate]
    per_frame = ((info["kbch"] - 80) // 8 // 188) * 188
    nframes = (len(ts) + per_frame - 1) // per_frame
    payloads = []
    for f in range(nframes):
        chunk = ts[f * per_frame:(f + 1) * per_frame]
        chunk = chunk + b"\xff" * (per_frame - len(chunk))
        payloads.append(D.ts_to_bbframe_bits(bytes(chunk), rate))
    print(f"{nframes} DVB-S2 karesi modüle ediliyor "
          f"(pilots={pilots} SNR={snr_db} CFO={cfo_hz} ppm={ppm})...")
    iq = D.tx_waveform(payloads, rate, sr, fs, snr_db=snr_db,
                       cfo_hz=cfo_hz, ppm=ppm, pilots=pilots)
    u8 = np.empty(len(iq) * 2, dtype=np.uint8)
    u8[0::2] = np.clip(np.round(iq.real * 127.5 + 127.5), 0, 255)
    u8[1::2] = np.clip(np.round(iq.imag * 127.5 + 127.5), 0, 255)
    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    u8.tofile(out_path)
    print(f"IQ yazıldı: {out_path} ({os.path.getsize(out_path)} bayt, "
          f"{len(iq)} örnek)")
    return out_path


def main():
    ap = argparse.ArgumentParser(description="GEN Uydu model yayını üretici")
    ap.add_argument("--ts", default=DEFAULT_TS)
    ap.add_argument("--out", default=os.path.join(ROOT, "samples", "model-yayin.raw"))
    ap.add_argument("--seconds", type=int, default=16)
    ap.add_argument("--rate", default="3/4")
    ap.add_argument("--sr", type=int, default=1_000_000)
    ap.add_argument("--fs", type=int, default=2_000_000)
    ap.add_argument("--snr", type=float, default=8.0)
    ap.add_argument("--cfo", type=float, default=-2500.0)
    ap.add_argument("--ppm", type=float, default=40.0)
    ap.add_argument("--no-pilots", action="store_true")
    args = ap.parse_args()

    ensure_model_ts(args.ts, seconds=args.seconds)
    build_iq(args.ts, args.out, rate=args.rate, sr=args.sr, fs=args.fs,
             snr_db=args.snr, cfo_hz=args.cfo, ppm=args.ppm,
             pilots=not args.no_pilots)
    print("Bitti. Canlı alıcıyla oynatın:")
    print(f"  python3 tools/canli_alici.py --dosya {args.out} --format uint8 "
          f"--fs {args.fs} --sr {args.sr} --rate {args.rate}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
