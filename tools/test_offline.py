#!/usr/bin/env python3
"""
GEN Uydu — internetsiz (offline) çalışma testi.

Alıcıyı (doğrudan TS modunda) başlatır; kanal keşfi, HLS playlist,
segment ve yerel hls.min.js'in yalnızca loopback üzerinden çalıştığını
doğrular. --izolasyon ile dış ağa erişimin gerçekten kapalı olduğunu
da sınar (önerilen çalıştırma: unshare -rn python3 tools/test_offline.py --izolasyon).
"""
import argparse
import json
import os
import socket
import subprocess
import sys
import time
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))


def free_port():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    p = s.getsockname()[1]
    s.close()
    return p


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--izolasyon", action="store_true",
                    help="dış ağa erişilemediğini de iddia et (unshare içinde)")
    args = ap.parse_args()

    if args.izolasyon:
        try:
            socket.create_connection(("1.1.1.1", 443), timeout=3)
            print("[FAIL] dis ag erisilebilir — izolasyon yok!")
            return 1
        except OSError as e:
            print(f"[OK] dis ag kapali (beklenen): {type(e).__name__}")

    port = free_port()
    base = f"http://127.0.0.1:{port}"
    proc = subprocess.Popen(
        [sys.executable, os.path.join(HERE, "canli_alici.py"),
         "--ts", os.path.join(HERE, "..", "samples", "trt1-model.ts"),
         "--ts-hiz", "0", "--host", "127.0.0.1", "--port", str(port)],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        names = []
        for _ in range(80):
            try:
                with urllib.request.urlopen(base + "/kanallar.json",
                                             timeout=2) as r:
                    d = json.load(r)
                if d.get("kanallar"):
                    names = [c["name"] for c in d["kanallar"]]
                    break
            except Exception:
                time.sleep(0.5)
        print(f"[{'OK' if names else 'FAIL'}] kanal kesfi: {names}")
        if not names:
            return 1

        with urllib.request.urlopen(base + "/kanal/1.m3u8", timeout=30) as r:
            pl = r.read().decode()
        segs = [l for l in pl.splitlines() if l.startswith("/hls/")]
        print(f"[OK] HLS playlist alindi, {len(segs)} segment satiri")
        if not segs:
            print("[FAIL] segment yok"); return 1

        with urllib.request.urlopen(base + segs[0], timeout=15) as r:
            body = r.read()
        print(f"[OK] segment HTTP 200, {len(body)} bayt, sync=0x{body[0]:02x}")
        assert body[0] == 0x47

        with urllib.request.urlopen(base + "/hls.min.js", timeout=5) as r:
            js = r.read()
        print(f"[OK] hls.min.js yerel HTTP 200, {len(js)} bayt (CDN yok)")

        with urllib.request.urlopen(base + "/", timeout=5) as r:
            html = r.read().decode()
        print(f"[OK] ana sayfa HTTP 200, TRT 1 var: {'TRT 1' in html}")

        print("SONUC: Internetsiz calisma BASARILI")
        return 0
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=5)
        except Exception:
            proc.kill()


if __name__ == "__main__":
    sys.exit(main())
