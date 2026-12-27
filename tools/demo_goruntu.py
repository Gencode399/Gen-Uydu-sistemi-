#!/usr/bin/env python3
"""
GEN Uydu — görüntü çözme demosu (uçtan uca DVB-S2 döngüsü).

Bir PNG görüntü üretir, baytlarını TS çerçevelerine böler, DVB-S2
QPSK 3/4 ile IQ dalga formuna çevirir (SNR + CFO + ppm bozukluklarıyla),
sonra kendi demodülatörümüzle (matched filter -> CFO kestirimi ->
Gardner zamanlama + PLL -> PLHEADER senkron -> LDPC -> BCH -> descramble)
IQ'dan geri çözer ve PNG'nin bayt bayt aynı olduğunu SHA-256 ile doğrular.

Çalıştır:  python3 tools/demo_goruntu.py
Çıktı:    samples/cozulmus-goruntu.png  (+ gönderilen orijinal)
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
SNR_DB = 10.0
CFO_HZ = 2000.0
PPM = 20.0


def test_pattern(w=320, h=180):
    """Renk çubukları + gri basamak + daire + çerçeve içeren test deseni."""
    img = np.zeros((h, w, 3), dtype=np.uint8)
    bars = [(255, 255, 255), (255, 255, 0), (0, 255, 255), (0, 255, 0),
            (255, 0, 255), (255, 0, 0), (0, 0, 255), (0, 0, 0)]
    bw = w // len(bars)
    for i, c in enumerate(bars):
        img[: int(h * 0.62), i * bw:(i + 1) * bw] = c
    # alt: gri basamak
    steps = np.linspace(0, 255, w).astype(np.uint8)
    img[int(h * 0.62):int(h * 0.82), :] = steps[None, :, None]
    # alt: renk degradeleri
    grad = np.zeros((h - int(h * 0.82), w, 3), dtype=np.uint8)
    xs = np.linspace(0, 255, w).astype(np.uint8)
    grad[:, :, 0] = xs[None, :]
    grad[:, :, 1] = (255 - xs)[None, :]
    grad[:, :, 2] = ((xs.astype(int) * 7) % 256).astype(np.uint8)[None, :]
    img[int(h * 0.82):, :] = grad
    # merkez daire + artı işareti
    yy, xx = np.mgrid[0:h, 0:w]
    r = np.sqrt((xx - w / 2) ** 2 + (yy - h * 0.31) ** 2)
    ring = (np.abs(r - 34) < 3)
    img[ring] = (0, 0, 0)
    img[int(h * 0.31) - 2:int(h * 0.31) + 3, int(w / 2) - 42:int(w / 2) + 43] = (0, 0, 0)
    img[int(h * 0.31) - 42:int(h * 0.31) + 43, int(w / 2) - 2:int(w / 2) + 3] = (0, 0, 0)
    # ince dama tahtası bandı (orta-alt)
    band = img[int(h*0.62):int(h*0.82), w//2:]
    yy2, xx2 = np.mgrid[0:band.shape[0], 0:band.shape[1]]
    chk = (((xx2 // 8) + (yy2 // 8)) % 2).astype(np.uint8) * 255
    band[:, :, 0] = chk; band[:, :, 1] = 255 - chk; band[:, :, 2] = chk
    img[int(h*0.62):int(h*0.82), w//2:] = band
    # sabit tohumlu doku gürültüsü (PNG boyutunu büyütür, çok çerçeveli demo)
    rng = np.random.default_rng(7)
    noise = rng.integers(-28, 29, (h, w, 1))
    region = img[int(h*0.55):, :].astype(int) + noise[int(h*0.55):]
    img[int(h*0.55):, :] = np.clip(region, 0, 255).astype(np.uint8)
    # çerçeve
    img[:3, :] = 0; img[-3:, :] = 0; img[:, :3] = 0; img[:, -3:] = 0
    return img


def rgb_to_png_bytes(img):
    """ffmpeg (imageio-ffmpeg veya PATH) ile PNG'ye çevir; yoksa BMP döndür."""
    h, w = img.shape[:2]
    exe = None
    try:
        import imageio_ffmpeg
        exe = imageio_ffmpeg.get_ffmpeg_exe()
    except Exception:
        exe = shutil.which("ffmpeg")
    if exe and os.path.exists(exe):
        p = subprocess.run(
            [exe, "-y", "-v", "error", "-f", "rawvideo", "-pix_fmt", "rgb24",
             "-s", f"{w}x{h}", "-i", "pipe:0", "-frames:v", "1",
             "-c:v", "png", "-f", "image2pipe", "pipe:1"],
            input=img.tobytes(), capture_output=True)
        if p.returncode == 0 and p.stdout:
            return p.stdout, ".png"
    # Saf Python BMP (24-bit) yedeği
    row = (w * 3 + 3) & ~3
    pix = bytearray()
    for y in range(h - 1, -1, -1):
        r = img[y, :, ::-1].tobytes()
        pix += r + b"\x00" * (row - w * 3)
    hdr = b"BM" + (54 + len(pix)).to_bytes(4, "little") + b"\x00" * 4
    hdr += (54).to_bytes(4, "little") + (40).to_bytes(4, "little")
    hdr += w.to_bytes(4, "little", signed=True) + h.to_bytes(4, "little", signed=True)
    hdr += (1).to_bytes(2, "little") + (24).to_bytes(2, "little")
    hdr += b"\x00" * 24 + len(pix).to_bytes(4, "little") + b"\x00" * 16
    return bytes(hdr) + bytes(pix), ".bmp"


def main():
    img = test_pattern()
    payload, ext = rgb_to_png_bytes(img)
    sha = hashlib.sha256(payload).hexdigest()
    blob = b"GENUYDU1" + len(payload).to_bytes(4, "big") + payload
    info = D.RATES[RATE]
    per_frame = ((info["kbch"] - 80) // 8 // 188) * 188
    frames = []
    for i in range(0, len(blob), per_frame):
        chunk = blob[i:i + per_frame]
        chunk = chunk + b"\x00" * (per_frame - len(chunk))
        frames.append(D.ts_to_bbframe_bits(chunk, RATE))
    print(f"Görüntü: {len(payload)} bayt ({ext}), {len(frames)} DVB-S2 çerçevesi, "
          f"SHA-256={sha[:16]}…")
    print(f"TX: QPSK {RATE}, SR={SR}, SNR={SNR_DB} dB, CFO={CFO_HZ} Hz, {PPM} ppm")

    iq = D.tx_waveform(frames, RATE, SR, FS, snr_db=SNR_DB, cfo_hz=CFO_HZ, ppm=PPM)
    print(f"IQ dalga formu: {len(iq)} karmaşık örnek")

    got, stats = D.demodulate(iq, FS, SR, RATE, debug=True)
    print("RX özet:", {k: stats.get(k) for k in ("ok", "frames", "cfo_hz", "ldpc_iters")})
    assert got[:8] == b"GENUYDU1", "sihirli başlık bulunamadı — demodülasyon başarısız"
    n = int.from_bytes(got[8:12], "big")
    decoded = got[12:12 + n]
    got_sha = hashlib.sha256(decoded).hexdigest()
    print(f"Çözülen görüntü: {len(decoded)} bayt, SHA-256={got_sha[:16]}…")
    assert got_sha == sha, "SHA-256 uyuşmuyor!"
    out_dir = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "samples")
    orig_path = os.path.join(out_dir, "gonderilen-goruntu" + ext)
    dec_path = os.path.join(out_dir, "cozulmus-goruntu" + ext)
    with open(orig_path, "wb") as f:
        f.write(payload)
    with open(dec_path, "wb") as f:
        f.write(decoded)
    print("BAŞARILI: görüntü IQ üzerinden bayt bayt aynı çözüldü ✔")
    print("  gönderilen:", orig_path)
    print("  çözülen:  ", dec_path)


if __name__ == "__main__":
    main()
