#!/usr/bin/env python3
"""
GEN Uydu — tüm kanallar için tek tek model üretici.

Her kanal için: gerçek Türksat 42E parametreleri (2026 listeleriyle
doğrulandı) + kanala özel renk/logolu H.264 model TS + aynı MODCOD ile
bozuk IQ (pilotlu, SNR 8, CFO -2500 Hz, 40 ppm; sembol hızı RTL-SDR
sınıfı 1 Msps'e ölçekli — bkz. trt1_model.py dürüst ölçek notu).

Kullanım:
  python3 tools/kanal_modelleri.py --liste        # katalog
  python3 tools/kanal_modelleri.py --kanal atv    # tek kanal üret
  python3 tools/kanal_modelleri.py --tum          # hepsini üret
  python3 tools/kanal_modelleri.py --tum --sadece-ts
Sonra (IQ modeli):  python3 tools/canli_alici.py --kanal atv
      (doğrudan):   python3 tools/canli_alici.py --ts samples/atv-model.ts --ts-dongu
"""
import argparse
import os
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import model_yayin as M
from trt1_model import find_font

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SAMPLES = os.path.join(ROOT, "samples")

# Türksat 42E FTA HD kanalları (freq MHz, pol, SR kSym/s, FEC, hue derecesi)
CHANNELS = [
    dict(slug="trt1",        ad="TRT 1",        provider="TRT",     freq=11794, pol="V", sr=30000, fec="3/4", hue=0),
    dict(slug="trtspor",     ad="TRT Spor",     provider="TRT",     freq=11794, pol="V", sr=30000, fec="3/4", hue=45),
    dict(slug="trtcocuk",    ad="TRT Çocuk",    provider="TRT",     freq=11794, pol="V", sr=30000, fec="3/4", hue=100),
    dict(slug="trtbelgesel", ad="TRT Belgesel", provider="TRT",     freq=11794, pol="V", sr=30000, fec="3/4", hue=170),
    dict(slug="trt2",        ad="TRT 2",        provider="TRT",     freq=11958, pol="V", sr=27500, fec="5/6", hue=210),
    dict(slug="trthaber",    ad="TRT Haber",    provider="TRT",     freq=12226, pol="V", sr=27500, fec="3/4", hue=245),
    dict(slug="atv",         ad="ATV",          provider="ATV",     freq=12207, pol="H", sr=27500, fec="3/4", hue=285),
    dict(slug="show",        ad="Show TV",      provider="Show TV", freq=12303, pol="V", sr=27500, fec="3/4", hue=315),
    dict(slug="kanald",      ad="Kanal D",      provider="Kanal D", freq=12245, pol="H", sr=27500, fec="5/6", hue=25),
    dict(slug="star",        ad="Star TV",      provider="Star TV", freq=12015, pol="H", sr=27500, fec="3/4", hue=335),
    dict(slug="tlc",         ad="TLC",          provider="TLC",     freq=12015, pol="H", sr=27500, fec="3/4", hue=355),
]

MODEL_SR = 1_000_000
MODEL_FS = 2_000_000


def by_slug(slug):
    for ch in CHANNELS:
        if ch["slug"] == slug:
            return ch
    return None


def ts_path(ch):
    return os.path.join(SAMPLES, f"{ch['slug']}-model.ts")


def raw_path(ch):
    return os.path.join(SAMPLES, f"{ch['slug']}-model.raw")


def kare_path(ch):
    return os.path.join(SAMPLES, f"{ch['slug']}-kare.png")


def ensure_ts(ch, seconds=10):
    path = ts_path(ch)
    if os.path.exists(path) and os.path.getsize(path) > 188 * 10:
        return path
    ff = M.get_ffmpeg()
    font = find_font()
    vf_parts = [f"hue=h={ch['hue']}:b=0"]
    if font:
        alta = f"GEN UYDU MODEL | {ch['freq']}{ch['pol']} {ch['sr']} {ch['fec']}"
        vf_parts.append(
            f"drawtext=fontfile={font}:text='{ch['ad']}':fontsize=54:"
            f"fontcolor=white:borderw=2:bordercolor=black:"
            f"box=1:boxcolor=black@0.45:x=w-tw-24:y=24")
        vf_parts.append(
            f"drawtext=fontfile={font}:text='{alta}':fontsize=24:"
            f"fontcolor=yellow:borderw=1:bordercolor=black:x=24:y=h-th-24")
    cmd = [ff, "-y", "-v", "error",
           "-f", "lavfi", "-i",
           f"testsrc2=size=640x360:rate=25:duration={seconds}",
           "-vf", ",".join(vf_parts),
           "-c:v", "libx264", "-b:v", "450k", "-maxrate", "520k",
           "-bufsize", "1M", "-g", "25", "-pix_fmt", "yuv420p",
           "-metadata", f"service_name={ch['ad']}",
           "-metadata", f"service_provider={ch['provider']}",
           "-f", "mpegts", path]
    print(f"[{ch['slug']}] TS üretiliyor ({ch['ad']} {ch['freq']}{ch['pol']} "
          f"{ch['sr']} {ch['fec']})")
    subprocess.run(cmd, check=True)
    return path


def ensure_iq(ch):
    path = raw_path(ch)
    if os.path.exists(path) and os.path.getsize(path) > 1024 * 1024:
        return path
    M.build_iq(ts_path(ch), path, rate=ch["fec"], sr=MODEL_SR, fs=MODEL_FS,
               snr_db=8.0, cfo_hz=-2500.0, ppm=40.0, pilots=True)
    return path


def ensure_kare(ch):
    path = kare_path(ch)
    if os.path.exists(path) and os.path.getsize(path) > 1024:
        return path
    ff = M.get_ffmpeg()
    subprocess.run([ff, "-y", "-v", "error", "-ss", "2",
                    "-i", ts_path(ch), "-frames:v", "1", path],
                   check=True)
    return path


def build_channel(ch, iq=True):
    ensure_ts(ch)
    if iq:
        ensure_iq(ch)
    ensure_kare(ch)
    print(f"[{ch['slug']}] hazır: TS {os.path.getsize(ts_path(ch))}B"
          + (f", IQ {os.path.getsize(raw_path(ch))}B" if iq else ""))


def print_list():
    print(f"{'KOD':<14}{'KANAL':<16}{'TASYYICI':<22}{'FEC':<6}")
    for ch in CHANNELS:
        tp = f"{ch['freq']}{ch['pol']} {ch['sr']}"
        print(f"{ch['slug']:<14}{ch['ad']:<16}{tp:<22}{ch['fec']:<6}")


def main():
    ap = argparse.ArgumentParser(description="GEN Uydu tüm kanal modelleri")
    ap.add_argument("--kanal", help="tek kanal slug (örn atv)")
    ap.add_argument("--tum", action="store_true", help="tüm kanalları üret")
    ap.add_argument("--sadece-ts", action="store_true", help="IQ üretme")
    ap.add_argument("--liste", action="store_true", help="katalogu bas")
    args = ap.parse_args()

    if args.kanal:
        ch = by_slug(args.kanal)
        if ch is None:
            ap.error(f"bilinmeyen kanal: {args.kanal} "
                     f"(bkz --liste)")
        build_channel(ch, iq=not args.sadece_ts)
        return 0
    if args.tum:
        for ch in CHANNELS:
            build_channel(ch, iq=not args.sadece_ts)
        print("Tüm kanallar hazır.")
        return 0
    print_list()
    return 0


if __name__ == "__main__":
    sys.exit(main())
