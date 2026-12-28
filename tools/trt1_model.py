#!/usr/bin/env python3
"""
GEN Uydu — TRT 1 özel modeli.

TRT 1 HD gerçek parametreleri (uydu 42°E Türksat):
  RF 11794 MHz, dikey (V), LNB LO 10600 -> IF 1194 MHz,
  DVB-S2, SR 30000, FEC 3/4, pilotlar açık.

Dürüst ölçekleme: gerçek 30 Msps taşıyıcı RTL-SDR (~3,2 MHz) bandına
SIĞMAZ. Bu yüzden bu model, aynı MODCOD'u (3/4, pilotlu) RTL-SDR sınıfı
1 Msps sembol hızıyla üretir — zincirin (demodülasyon -> kanal keşfi ->
oynatma) TRT 1'e özel kanıtı. Gerçek TRT 1 için:
  - Yerel ağda SAT>IP sunucusu: canli_alici.py --satip-host <ip>
    (varsayılan: 11794V30000 3/4 TRT 1 HD)
  - veya geniş bantlı SDR (30 Msps örnekleme gerekir).

Kullanım:
  python3 tools/trt1_model.py                 # TS + bozuk IQ üret
  python3 tools/trt1_model.py --bilgi         # sadece parametre özeti
Sonra:
  python3 tools/canli_alici.py --trt1-model   # offline canlı oynatım
"""
import argparse
import glob
import os
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import dvbs2 as D
import model_yayin as M

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
DEFAULT_TS = os.path.join(ROOT, "samples", "trt1-model.ts")
DEFAULT_RAW = os.path.join(ROOT, "samples", "trt1-model.raw")

# TRT 1 HD gerçek profili
TRT1 = {
    "kanal": "TRT 1",
    "rf_mhz": 11794,
    "polarizasyon": "v",
    "lo_mhz": 10600,           # dikey yüksek bant
    "sr": 30000,               # gerçek sembol hızı (kSym/s)
    "fec": "3/4",
    "pilotlar": True,
}
TRT1["if_mhz"] = TRT1["rf_mhz"] - TRT1["lo_mhz"]   # 1194 MHz

# Ölçekli model parametreleri (RTL-SDR sınıfı yakalama)
MODEL = {
    "fs": 2_000_000,
    "sr": 1_000_000,
    "rate": "3/4",
    "snr_db": 8.0,
    "cfo_hz": -2500.0,
    "ppm": 40.0,
    "pilots": True,
}


def find_font():
    for pat in ("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
                "/usr/share/fonts/**/DejaVuSans-Bold.ttf",
                "/usr/share/fonts/**/*.ttf"):
        hits = sorted(glob.glob(pat, recursive=True))
        if hits:
            return hits[0]
    return None


def ensure_trt1_ts(path, seconds=16, bitrate="450k"):
    if os.path.exists(path) and os.path.getsize(path) > 188 * 10:
        return path
    ff = M.get_ffmpeg()
    os.makedirs(os.path.dirname(path), exist_ok=True)
    vf = None
    font = find_font()
    if font:
        vf = (f"drawtext=fontfile={font}:text='TRT 1':fontsize=56:"
              f"fontcolor=white:borderw=2:bordercolor=black:"
              f"box=1:boxcolor=black@0.45:x=w-tw-24:y=24,"
              f"drawtext=fontfile={font}:text='GEN UYDU MODEL YAYIN':"
              f"fontsize=26:fontcolor=yellow:borderw=1:bordercolor=black:"
              f"x=24:y=h-th-24")
    cmd = [ff, "-y", "-v", "error",
           "-f", "lavfi", "-i",
           f"testsrc2=size=640x360:rate=25:duration={seconds}"]
    if vf:
        cmd += ["-vf", vf]
    cmd += ["-c:v", "libx264", "-b:v", bitrate, "-maxrate", "520k",
            "-bufsize", "1M", "-g", "25", "-pix_fmt", "yuv420p",
            "-metadata", "service_name=TRT 1",
            "-metadata", "service_provider=TRT",
            "-f", "mpegts", path]
    print("TRT 1 model TS üretiliyor:", " ".join(cmd))
    subprocess.run(cmd, check=True)
    print(f"Model TS hazır: {path} ({os.path.getsize(path)} bayt)")
    return path


def print_info():
    print("TRT 1 HD profili:")
    print(f"  RF        : {TRT1['rf_mhz']} MHz ({TRT1['polarizasyon'].upper()}, "
          f"LO {TRT1['lo_mhz']} MHz -> IF {TRT1['if_mhz']} MHz)")
    print(f"  Sembol hızı: {TRT1['sr']} kSym/s (gerçek) | model: "
          f"{MODEL['sr']//1000} kSym/s (ölçekli)")
    print(f"  MODCOD    : DVB-S2 {TRT1['fec']}, pilotlar açık")
    print("Gerçek TRT 1 (yerel SAT>IP):")
    print("  python3 tools/canli_alici.py --satip-host <sunucu-ip>")
    print("Model (offline):")
    print("  python3 tools/canli_alici.py --trt1-model")


def main():
    ap = argparse.ArgumentParser(description="GEN Uydu TRT 1 modeli")
    ap.add_argument("--ts", default=DEFAULT_TS)
    ap.add_argument("--out", default=DEFAULT_RAW)
    ap.add_argument("--seconds", type=int, default=16)
    ap.add_argument("--bilgi", action="store_true",
                    help="yalnızca profil özetini bas")
    args = ap.parse_args()

    if args.bilgi:
        print_info()
        return 0
    ensure_trt1_ts(args.ts, seconds=args.seconds)
    M.build_iq(args.ts, args.out, rate=MODEL["rate"], sr=MODEL["sr"],
               fs=MODEL["fs"], snr_db=MODEL["snr_db"], cfo_hz=MODEL["cfo_hz"],
               ppm=MODEL["ppm"], pilots=MODEL["pilots"])
    print("Bitti. Oynatmak için:")
    print("  python3 tools/canli_alici.py --trt1-model")
    return 0


if __name__ == "__main__":
    sys.exit(main())
