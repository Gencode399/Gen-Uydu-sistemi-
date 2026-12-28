#!/usr/bin/env python3
"""
GEN Uydu — Canlı Alıcı (internetsiz yayın çekirdeği).

RTL-SDR IQ akışını (dosya veya canlı rtl_sdr borusu) kendi DVB-S2
demodülatörümüzle çözer, TS'i kanal kanal HTTP üzerinden yayınlar:
  GET /                 kanal listesi sayfası
  GET /kanallar.json    kanal + durum bilgisi
  GET /canli.ts         tüm çözülmüş TS akışı (VLC/ffplay)
  GET /kanal/<n>.ts     n. kanalın süzülmüş TS akışı
  GET /kanal/<n>.m3u8   n. kanal HLS (tarayıcıda izle; ffmpeg gerekir)

Kullanım:
  # RTL-SDR ile canlı (çanak+LNB koaksiyeli RTL-SDR'a bağlı, IF frekansı ver):
  python3 tools/canli_alici.py --rtl-sdr --if-freq 1194M --sr 1000000 --rate 3/4
  # Önce taşıyıcı tara:
  python3 tools/canli_alici.py --tarama
  # IQ dosyasından:
  python3 tools/canli_alici.py --dosya kayit.raw --format uint8 \
      --fs 2048000 --sr 1000000 --rate 3/4
Sonra tarayıcıda http://127.0.0.1:8080 (veya VLC'de /kanal/1.ts adresi).
"""
import argparse
import html
import json
import os
import queue
import re
import shutil
import socket
from concurrent.futures import ThreadPoolExecutor
import subprocess
import sys
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, unquote

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
import dvbs2 as D
import kanal_modelleri as KM
from tsparser import TsParser

HERE = os.path.dirname(os.path.abspath(__file__))

# TRT 1 HD hazır profili: 11794V30000 3/4 (IF 1194 MHz @ LO 10600)
TRT1_MODEL_RAW = os.path.join(HERE, "..", "samples", "trt1-model.raw")


def satip_url(host, freq=11794, pol="v", sr=30000, fec="34", port=554):
    """EN50585 SAT>IP adresi; varsayılan TRT 1 HD (11794V30000 3/4)."""
    return (f"rtsp://{host}:{port}/?src=1&freq={freq}&pol={pol}"
            f"&ro=0.35&msys=dvbs2&sr={sr}&fec={fec}")


# ---------------------------------------------------------------------------
def parse_freq(s):
    """'1194M' / '1.194G' / '2048000' -> Hz (int)"""
    s = str(s).strip()
    mult = 1
    if s[-1:] in "Mm":
        mult = 1_000_000
        s = s[:-1]
    elif s[-1:] in "Gg":
        mult = 1_000_000_000
        s = s[:-1]
    elif s[-1:] in "Kk":
        mult = 1_000
        s = s[:-1]
    return int(float(s) * mult)


def uint8_to_iq(raw):
    v = np.frombuffer(raw, dtype=np.uint8).astype(np.float64)
    if len(v) % 2:
        v = v[:-1]
    re = (v[0::2] - 127.5) / 127.5
    im = (v[1::2] - 127.5) / 127.5
    return re, im


# ---------------------------------------------------------------------------
def load_profile(slug):
    """samples/profil-<slug>.json varsa (timing_mult, phase_mult) dondurur."""
    if not slug:
        return 1.0, 1.0
    p = os.path.join(HERE, "..", "samples", f"profil-{slug}.json")
    if os.path.exists(p):
        try:
            with open(p, encoding="utf-8") as f:
                d = json.load(f)
            return float(d.get("timing_mult", 1.0)), float(d.get("phase_mult", 1.0))
        except Exception:
            pass
    return 1.0, 1.0


def _local_subnet_prefix():
    try:
        sk = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sk.connect(("192.168.0.1", 80))
        ip = sk.getsockname()[0]
        sk.close()
    except OSError:
        ip = socket.gethostbyname(socket.gethostname())
    return ".".join(ip.split(".")[:3]) + ".", ip


def _probe_satip(ip):
    try:
        with socket.create_connection((ip, 554), timeout=0.4) as c:
            c.sendall(b"OPTIONS rtsp://127.0.0.1/ RTSP/1.0\r\nCSeq: 1\r\n\r\n")
            return ip if b"RTSP" in c.recv(256) else None
    except OSError:
        return None


def _ssdp_probe(timeout=2.5):
    """SSDP cok-yayini ile SAT>IP duyurularini dinler (Wi-Fi LAN)."""
    found = []
    msg = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n"
           "MAN: \"ssdp:discover\"\r\nMX: 1\r\nST: ssdp:all\r\n\r\n").encode()
    try:
        sk = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sk.settimeout(0.5)
        sk.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        sk.sendto(msg, ("239.255.255.250", 1900))
        end = time.time() + timeout
        while time.time() < end:
            try:
                data, addr = sk.recvfrom(65536)
            except socket.timeout:
                continue
            txt = data.decode("utf-8", "ignore").lower()
            if "satip" in txt or "sat>ip" in txt or "minisatip" in txt:
                if addr[0] not in found:
                    found.append(addr[0])
        sk.close()
    except OSError:
        pass
    return found


def discover_satip(workers=48):
    """Yerel /24 agda SAT>IP sunucularini bulur: SSDP duyurusu + RTSP(554) probu."""
    prefix, mine = _local_subnet_prefix()
    ips = [f"{prefix}{i}" for i in range(1, 255) if f"{prefix}{i}" != mine]
    found = []
    with ThreadPoolExecutor(max_workers=workers) as ex:
        for r in ex.map(_probe_satip, ips):
            if r:
                found.append(r)
    for ip in _ssdp_probe():
        if ip not in found:
            found.append(ip)
    return found, mine


def l_band(freq_mhz, pol):
    """Universal LNB: >=11700 MHz yuksek bant LO 10600 (22kHz), alti LO 9750."""
    lo = 10600 if freq_mhz >= 11700 else 9750
    return lo, freq_mhz - lo


class TsHub:
    """Çözülmüş TS için halka tampon + kanal ayrıştırıcı + bekleyen istemciler."""

    def __init__(self, cap_bytes=16 * 1024 * 1024):
        self.parser = TsParser()
        self.buf = bytearray()
        self.buf_start = 0
        self.cap = cap_bytes
        self.cond = threading.Condition()
        self.closed = False
        self.total_frames = 0

    def push(self, data):
        if not data:
            return
        self.parser.feed(data)
        with self.cond:
            self.buf += data
            if len(self.buf) > self.cap:
                drop = ((len(self.buf) - self.cap) // 188) * 188
                del self.buf[:drop]
                self.buf_start += drop
            self.cond.notify_all()

    def close(self):
        with self.cond:
            self.closed = True
            self.cond.notify_all()

    def channels(self):
        return self.parser.channel_list()

    def get_chunk(self, offset, timeout=2.0):
        """offset mutlak konum; veri gelince (veri, yeni_offset) bloklar."""
        with self.cond:
            while True:
                if offset < self.buf_start:
                    offset = self.buf_start
                end = self.buf_start + len(self.buf)
                if offset < end:
                    i = offset - self.buf_start
                    return bytes(self.buf[i:]), end
                if self.closed:
                    return b"", offset
                self.cond.wait(timeout)


def find_ffmpeg():
    exe = shutil.which("ffmpeg")
    if exe:
        return exe
    try:
        import imageio_ffmpeg
        return imageio_ffmpeg.get_ffmpeg_exe()
    except Exception:
        return None


class HlsSession:
    """Kanal başına ffmpeg HLS dönüştürücü (tembel başlatma, boşta kapanır)."""

    def __init__(self, hub, service_id, ff):
        self.hub = hub
        self.service_id = service_id
        self.dir = tempfile.mkdtemp(prefix=f"genhls{service_id}_")
        self.out_m3u8 = os.path.join(self.dir, "index.m3u8")
        self.q = queue.Queue(maxsize=8192)
        self.last_used = time.time()
        self.stop_flag = threading.Event()
        cmd = [ff, "-y", "-v", "error", "-i", "pipe:0",
               "-c", "copy", "-f", "hls", "-hls_time", "2",
               "-hls_list_size", "6", "-hls_flags", "delete_segments",
               "-hls_segment_filename", os.path.join(self.dir, "seg%03d.ts"),
               self.out_m3u8]
        self.proc = subprocess.Popen(cmd, stdin=subprocess.PIPE,
                                     stdout=subprocess.DEVNULL,
                                     stderr=subprocess.DEVNULL)
        self.writer = threading.Thread(target=self._feed, daemon=True,
                                       name=f"hls-{service_id}")
        self.writer.start()

    def _feed(self):
        try:
            for chunk in filtered_chunks_hub(self.hub, self.service_id, self.stop_flag):
                self.proc.stdin.write(chunk)
                self.proc.stdin.flush()
        except (BrokenPipeError, ValueError, OSError):
            pass
        finally:
            try:
                self.proc.stdin.close()
            except Exception:
                pass

    def playlist(self):
        self.last_used = time.time()
        if os.path.exists(self.out_m3u8):
            with open(self.out_m3u8, "rb") as f:
                return f.read()
        return None

    def close(self):
        self.stop_flag.set()
        try:
            self.proc.terminate()
        except Exception:
            pass


def filtered_chunks_hub(hub, service_id, stop_flag):
    offset = hub.buf_start
    rem = bytearray()
    while not stop_flag.is_set():
        chunk, offset = hub.get_chunk(offset, timeout=1.0)
        if not chunk:
            if hub.closed:
                break
            continue
        rem += chunk
        svc = hub.parser.services.get(service_id)
        allowed = {0, 1}
        if svc is not None:
            for pid in (svc.pmt_pid, svc.video_pid, svc.audio_pid):
                if pid is not None and pid >= 0:
                    allowed.add(pid)
        out = bytearray()
        while len(rem) >= 188:
            if rem[0] != 0x47:
                i = rem.find(b"\x47", 1)
                if i < 0:
                    rem.clear()
                    break
                del rem[:i]
                continue
            pid = ((rem[1] & 0x1F) << 8) | rem[2]
            if pid in allowed:
                out += rem[:188]
            del rem[:188]
        if out:
            yield bytes(out)


# ---------------------------------------------------------------------------
class App:
    def __init__(self):
        self.hub = TsHub()
        self.hubs = {}      # slug -> TsHub (tum-kanallar modu)
        self.demods = {}    # slug -> StreamDemod
        self.multi = False
        self.demod = None
        self.ff = find_ffmpeg()
        self.hls = {}  # (service_id) -> HlsSession
        self.hls_lock = threading.Lock()
        self.stop_event = threading.Event()
        self.source_desc = "-"
        self.proc_holder = []  # rtl_sdr

    def hls_session(self, service_id, hub=None, key=None):
        if not self.ff:
            return None
        key = str(key if key is not None else service_id)
        with self.hls_lock:
            s = self.hls.get(key)
            if s is not None and s.proc.poll() is not None:
                s.close()
                del self.hls[key]
                s = None
            if s is None:
                s = HlsSession(hub or self.hub, service_id, self.ff)
                self.hls[key] = s
            s.last_used = time.time()
            return s

    def reap_hls(self):
        while not self.stop_event.is_set():
            time.sleep(5)
            now = time.time()
            with self.hls_lock:
                for sid, s in list(self.hls.items()):
                    if now - s.last_used > 60:
                        s.close()
                        del self.hls[sid]


APP = App()


# ---------------------------------------------------------------------------
def channel_name(svc):
    return svc.name or f"Kanal {svc.service_id}"


def make_handler():
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt, *args):
            pass

        def send_body(self, code, ctype, body):
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            if body:
                self.wfile.write(body)

        def do_GET(self):
            path = urlparse(self.path).path
            try:
                if path == "/" or path == "/index.html":
                    self.index()
                elif path == "/kanallar.json":
                    self.channels_json()
                elif path == "/canli.ts":
                    self.stream_ts(None)
                elif path.startswith("/kanal/") and path.endswith(".ts"):
                    self.stream_ts(path[len("/kanal/"):-3])
                elif path.startswith("/kanal/") and path.endswith(".m3u8"):
                    self.hls_playlist(path[len("/kanal/"):-5])
                elif path.startswith("/hls/"):
                    self.hls_segment(path)
                elif path == "/hls.min.js":
                    p = os.path.join(HERE, "hls.min.js")
                    if os.path.exists(p):
                        self.send_body(200, "application/javascript",
                                       open(p, "rb").read())
                    else:
                        self.send_body(404, "text/plain", b"yok")
                elif path.startswith("/izle"):
                    self.watch_page()
                else:
                    self.send_body(404, "text/plain", b"bulunamadi")
            except (BrokenPipeError, ConnectionResetError):
                pass

        # ------------------------------------------------------------ sayfalar
        def index_multi(self):
            rows = ""
            for ch in KM.CHANNELS:
                hub = APP.hubs.get(ch["slug"])
                svcs = hub.channels() if hub else []
                nm = html.escape(ch["ad"])
                tp = f"{ch['freq']}{ch['pol']} SR{ch['sr']} FEC{ch['fec']}"
                durum = "yayinda" if svcs else "aciyor..."
                rows += (
                    f'<div class="k"><div class="ka">{nm}'
                    f' <span style="color:#8ea6c0;font-size:12px">{html.escape(tp)}</span>'
                    f' <span style="color:#7ee2a0;font-size:12px">{durum}</span></div>'
                    f'<div class="kl"><a class="b" href="/izle?k={ch["slug"]}">Tarayicida izle</a> '
                    f'<a class="b s" href="/kanal/{ch["slug"]}.ts">TS (VLC)</a></div></div>'
                )
            body = f"""<!doctype html><html lang="tr"><head><meta charset="utf-8">
<meta http-equiv="refresh" content="6">
<title>GEN Uydu - Tum Kanallar Canli</title><style>
body{{background:#0b1220;color:#e5edf7;font-family:system-ui,sans-serif;margin:24px}}
h1{{font-size:20px}} .k{{background:#16233a;border-radius:10px;padding:12px 16px;margin:10px 0}}
.ka{{font-weight:700;font-size:16px}} .kl{{margin-top:8px}}
a.b{{background:#2f7cf6;color:#fff;text-decoration:none;padding:7px 12px;border-radius:8px}}
a.s{{background:#334155}} .durum{{color:#9fb3c8;font-size:13px;margin:14px 0}}
</style></head><body>
<h1>GEN Uydu - Tum Kanallar (canli, internetsiz)</h1>
<div class="durum">Kaynak: {html.escape(APP.source_desc)}</div>
{rows}
</body></html>"""
            self.send_body(200, "text/html; charset=utf-8", body.encode())

        def index(self):
            chans = APP.hub.channels()
            if getattr(APP, "multi", False):
                self.index_multi()
                return
            rows = ""
            if not chans:
                rows = ("<p>Henüz kanal yok — sinyal çözülüyor. "
                        "Birkaç saniye bekleyin (ilk kareler senkron için).</p>")
            for i, svc in enumerate(chans, 1):
                nm = html.escape(channel_name(svc))
                rows += (f'<div class="k">'
                         f'<div class="ka">{nm}</div>'
                         f'<div class="kl">'
                         f'<a class="b" href="/izle?n={i}">Tarayıcıda izle</a> '
                         f'<a class="b s" href="/kanal/{i}.ts">TS (VLC)</a>'
                         f"</div></div>")
            st = APP.demod.stats if APP.demod else {}
            body = f"""<!doctype html><html lang="tr"><head><meta charset="utf-8">
<meta http-equiv="refresh" content="6">
<title>GEN Uydu — Canlı Alıcı</title><style>
body{{background:#0b1220;color:#e5edf7;font-family:system-ui,sans-serif;margin:24px}}
h1{{font-size:20px}} .k{{background:#16233a;border-radius:10px;padding:12px 16px;margin:10px 0}}
.ka{{font-weight:700;font-size:16px}} .kl{{margin-top:8px}}
a.b{{background:#2f7cf6;color:#fff;text-decoration:none;padding:7px 12px;border-radius:8px}}
a.s{{background:#334155}} .durum{{color:#9fb3c8;font-size:13px;margin:14px 0}}
</style></head><body>
<h1>GEN Uydu — Canlı Alıcı (internetsiz)</h1>
<div class="durum">Kaynak: {html.escape(APP.source_desc)} ·
kare: {st.get('frames', 0)} · CFO: {st.get('cfo_hz', 0):.0f} Hz ·
pilot: {st.get('pilots')} · LDPC hatası: {st.get('ldpc_fail', 0)} · ffmpeg: {'var' if APP.ff else 'yok'}</div>
{rows}
<p class="durum">TS bağlantısını VLC'de açabilirsiniz: <b>/canli.ts</b> (tümü) veya
<b>/kanal/&lt;n&gt;.ts</b> (tek kanal).</p>
</body></html>"""
            self.send_body(200, "text/html; charset=utf-8", body.encode())

        def watch_page(self):
            from urllib.parse import parse_qs
            qs = parse_qs(urlparse(self.path).query)
            n = qs.get("n", ["1"])[0]
            kk = qs.get("k", [None])[0]
            target = kk if kk else n
            body = f"""<!doctype html><html lang="tr"><head><meta charset="utf-8">
<title>GEN Uydu — İzle</title><style>body{{background:#000;color:#fff;font-family:system-ui;margin:0}}
video{{width:100%;height:100vh;background:#000}}</style></head><body>
<video id="v" controls autoplay muted playsinline></video>
<script src="/hls.min.js"></script><script>
var v=document.getElementById('v'), url='/kanal/{html.escape(target)}.m3u8';
if (window.Hls && Hls.isSupported()) {{ var h=new Hls({{liveSyncDurationCount:3}}); h.loadSource(url); h.attachMedia(v); h.on(Hls.Events.ERROR,function(e,d){{ if(d.fatal&&d.type===Hls.ErrorTypes.NETWORK_ERROR) h.startLoad(); }}); }}
else if (v.canPlayType('application/vnd.apple.mpegurl')) {{ v.src=url; }}
else {{ document.body.insertAdjacentHTML('beforeend','<p style="padding:16px">Bu tarayıcı HLS oynatamıyor; VLC ile /kanal/{html.escape(target)}.ts adresini açın.</p>'); }}
</script></body></html>"""
            self.send_body(200, "text/html; charset=utf-8", body.encode())

        def channels_json(self):
            if getattr(APP, "multi", False):
                out = {"durum": {}, "kaynak": APP.source_desc,
                       "ffmpeg": bool(APP.ff), "kanallar": []}
                for ch in KM.CHANNELS:
                    hub = APP.hubs.get(ch["slug"])
                    svcs = hub.channels() if hub else []
                    dm = APP.demods.get(ch["slug"])
                    entry = {
                        "slug": ch["slug"], "name": ch["ad"],
                        "provider": ch["provider"],
                        "freq": f"{ch['freq']}{ch['pol']}", "sr": ch["sr"],
                        "fec": ch["fec"], "sira": 0,
                        "ts": f"/kanal/{ch['slug']}.ts",
                        "hls": f"/kanal/{ch['slug']}.m3u8",
                        "hazir": bool(svcs),
                    }
                    if dm is not None:
                        entry["frames"] = dm.stats["frames"]
                        entry["cfo_hz"] = dm.stats["cfo_hz"]
                    out["kanallar"].append(entry)
                self.send_body(200, "application/json",
                               json.dumps(out, ensure_ascii=False).encode())
                return
            chans = APP.hub.channels()
            st = dict(APP.demod.stats) if APP.demod else {}
            st.pop("ldpc_iters", None)
            st.pop("bch_errs", None)
            out = {"durum": st, "kaynak": APP.source_desc,
                   "ffmpeg": bool(APP.ff),
                   "kanallar": []}
            for i, svc in enumerate(chans, 1):
                d = svc.as_dict()
                d["name"] = channel_name(svc)
                d["sira"] = i
                d["ts"] = f"/kanal/{i}.ts"
                d["hls"] = f"/kanal/{i}.m3u8"
                out["kanallar"].append(d)
            self.send_body(200, "application/json",
                           json.dumps(out, ensure_ascii=False).encode())

        # ------------------------------------------------------------ akışlar
        def stream_ts(self, idx_s):
            hub = APP.hub
            if idx_s is None:
                sid = None
            elif idx_s in APP.hubs:
                hub = APP.hubs[idx_s]
                svcs = hub.channels()
                sid = svcs[0].service_id if svcs else 1
            else:
                chans = APP.hub.channels()
                try:
                    n = int(idx_s)
                except ValueError:
                    self.send_body(400, "text/plain", b"gecersiz kanal")
                    return
                if n < 1 or n > len(chans):
                    self.send_body(404, "text/plain", b"kanal yok (henuz cozulemedi)")
                    return
                sid = chans[n - 1].service_id
            self.close_connection = True
            self.send_response(200)
            self.send_header("Content-Type", "video/mp2t")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Connection", "close")
            self.end_headers()
            if sid is None:
                offset = APP.hub.buf_start
                while True:
                    chunk, offset = hub.get_chunk(offset)
                    if not chunk:
                        if hub.closed:
                            break
                        continue
                    self.wfile.write(chunk)
                    self.wfile.flush()
            else:
                for chunk in filtered_chunks_hub(hub, sid, APP.stop_event):
                    self.wfile.write(chunk)
                    self.wfile.flush()

        def hls_playlist(self, idx_s):
            if not APP.ff:
                self.send_body(503, "text/plain",
                               b"ffmpeg bulunamadi; TS baglantisini kullanin")
                return
            hub = APP.hub
            key = idx_s
            if idx_s in APP.hubs:
                hub = APP.hubs[idx_s]
                svcs = hub.channels()
                sid = svcs[0].service_id if svcs else 1
            else:
                chans = APP.hub.channels()
                try:
                    n = int(idx_s)
                except ValueError:
                    self.send_body(400, "text/plain", b"gecersiz")
                    return
                if n < 1 or n > len(chans):
                    self.send_body(404, "text/plain", b"kanal yok")
                    return
                sid = chans[n - 1].service_id
                key = str(sid)
            s = APP.hls_session(sid, hub=hub, key=key)
            for _ in range(50):
                pl = s.playlist()
                if pl:
                    txt = pl.decode("utf-8", "replace")
                    txt = re.sub(r"(?m)^(seg\d+\.ts)$", rf"/hls/{key}/\1", txt)
                    self.send_body(200, "application/vnd.apple.mpegurl",
                                   txt.encode())
                    return
                time.sleep(0.2)
            self.send_body(503, "text/plain", b"HLS henuz hazir degil, tekrar deneyin")

        def hls_segment(self, path):
            # /hls/<sid>/<seg>.ts
            parts = path.strip("/").split("/")
            if len(parts) != 3:
                self.send_body(404, "text/plain", b"yok")
                return
            key = parts[1]
            name = os.path.basename(unquote(parts[2]))
            with APP.hls_lock:
                s = APP.hls.get(key)
            if s is None:
                self.send_body(404, "text/plain", b"oturum yok")
                return
            s.last_used = time.time()
            fp = os.path.join(s.dir, name)
            if not os.path.exists(fp):
                self.send_body(404, "text/plain", b"yok")
                return
            self.send_body(200, "video/mp2t", open(fp, "rb").read())

    return Handler


# ---------------------------------------------------------------------------
# Kaynaklar
# ---------------------------------------------------------------------------
def file_source(path, fmt, block_samples=262144):
    itemsize = {"uint8": 2, "int16": 4, "float32": 8}[fmt]
    with open(path, "rb") as f:
        while not APP.stop_event.is_set():
            raw = f.read(block_samples * itemsize)
            if not raw:
                break
            yield convert_iq(raw, fmt)


def convert_iq(raw, fmt):
    if fmt == "uint8":
        return uint8_to_iq(raw)
    if fmt == "int16":
        v = np.frombuffer(raw, dtype="<i2").astype(np.float64) / 32768.0
    else:
        v = np.frombuffer(raw, dtype="<f4").astype(np.float64)
    if len(v) % 2:
        v = v[:-1]
    return v[0::2], v[1::2]


def rtl_sdr_source(if_hz, fs, gain):
    if shutil.which("rtl_sdr") is None:
        raise RuntimeError(
            "rtl_sdr bulunamadı. Kurulum: 'sudo apt install rtl-sdr' veya "
            "RTL-SDR blog sürücü paketini kurun; ya da --dosya ile IQ dosyası verin.")
    cmd = ["rtl_sdr", "-f", str(if_hz), "-s", str(fs)]
    if gain is not None:
        cmd += ["-g", str(gain)]
    cmd += ["-"]
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE,
                            stderr=subprocess.DEVNULL)
    APP.proc_holder.append(proc)
    try:
        while not APP.stop_event.is_set():
            raw = proc.stdout.read(262144)
            if not raw:
                break
            yield uint8_to_iq(raw)
    finally:
        try:
            proc.terminate()
        except Exception:
            pass


def satip_thread(url, out_file=None):
    """SAT>IP sunucusundan gelen TS'i (ffmpeg ile) hub'a basar."""
    ff = find_ffmpeg()
    if not ff:
        print("[satip] ffmpeg bulunamadi", file=sys.stderr)
        APP.hub.close()
        return
    cmd = [ff, "-v", "error", "-rtsp_transport", "tcp", "-i", url,
           "-c", "copy", "-f", "mpegts", "pipe:1"]
    print("[satip] baglaniliyor:", url)
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE,
                            stderr=subprocess.DEVNULL)
    APP.proc_holder.append(proc)
    try:
        while not APP.stop_event.is_set():
            chunk = proc.stdout.read(65536)
            if not chunk:
                break
            APP.hub.push(chunk)
            if out_file:
                out_file.write(chunk)
    except Exception as e:
        print(f"[satip] hata: {e}", file=sys.stderr)
    finally:
        try:
            proc.terminate()
        except Exception:
            pass
        APP.hub.close()
        if out_file:
            out_file.close()


def _pcrs_in(data):
    out = []
    for i in range(0, len(data) - 187, 188):
        if data[i] != 0x47:
            continue
        afc = (data[i + 3] >> 4) & 3
        if afc in (2, 3) and i + 12 < len(data):
            afl = data[i + 4]
            if afl >= 7 and (data[i + 5] & 0x10):
                b = data[i + 6:i + 12]
                out.append((b[0] << 25) | (b[1] << 17) | (b[2] << 9)
                           | (b[3] << 1) | (b[4] >> 7))
    return out


def ts_duration(path):
    """TS suresi tahmini (ilk/son PCR farki, saniye). FIFO/cihazda None."""
    if not os.path.isfile(path):
        return None
    try:
        size = os.path.getsize(path)
        with open(path, "rb") as f:
            first = _pcrs_in(f.read(188 * 256))
            f.seek(max(0, size - 188 * 256))
            last = _pcrs_in(f.read(188 * 256))
    except Exception:
        return None
    if first and last:
        d = (last[-1] - first[0]) / 90000.0
        if d > 0:
            return d
    return None


def ts_file_thread(path, out_file=None, speed=1.0, loop=False, hub=None):
    hub = hub or APP.hub
    """TS dosyasini dogrudan hub'a besler — uydu yok, DVB-S2 yok.

    speed=1: gerçek zamanlı hıza pacing; speed=0: pacing yok (tam hız);
    loop=True: dosya bitince başa dön."""
    dur = ts_duration(path) if speed > 0 else None
    size = os.path.getsize(path)
    bps = (size / dur) if dur else 65536.0
    if speed > 0:
        bps *= speed
    try:
        while not APP.stop_event.is_set():
            sent = 0
            start = time.time()
            with open(path, "rb") as f:
                while not APP.stop_event.is_set():
                    chunk = f.read(65536)
                    if not chunk:
                        break
                    hub.push(chunk)
                    if out_file:
                        out_file.write(chunk)
                    sent += len(chunk)
                    if speed > 0:
                        bekle = start + sent / bps - time.time()
                        if bekle > 0:
                            time.sleep(min(bekle, 0.25))
            if not loop:
                break
    except Exception as e:
        print(f"[ts] hata: {e}", file=sys.stderr)
    finally:
        hub.close()
        if out_file:
            out_file.close()


def reader_thread(source, demod, out_file=None, hub=None):
    hub = hub or APP.hub
    try:
        for re, im in source:
            if APP.stop_event.is_set():
                break
            ts = demod.feed(re, im)
            if ts:
                hub.push(ts)
                if out_file:
                    out_file.write(ts)
        ts = demod.flush()
        if ts:
            hub.push(ts)
            if out_file:
                out_file.write(ts)
    except Exception as e:
        print(f"[alıcı] hata: {e}", file=sys.stderr)
    finally:
        hub.close()
        if out_file:
            out_file.close()


# ---------------------------------------------------------------------------
# Tarama modu (rtl_sdr ile IF bandı)
# ---------------------------------------------------------------------------
def run_scan(args):
    if shutil.which("rtl_sdr") is None:
        print("rtl_sdr bulunamadı — önce kurun (apt install rtl-sdr).")
        return 2
    fs = args.fs
    lo = args.lo_mhz * 1_000_000
    step = int(fs * 0.9)
    dur_samples = int(fs * 0.35)
    win = np.hanning(8192)
    fc = 950_000_000
    found = []
    print("IF bandı taranıyor (950–2150 MHz)...")
    while fc <= 2_150_000_000:
        with tempfile.NamedTemporaryFile(delete=True) as tf:
            cmd = ["rtl_sdr", "-f", str(fc), "-s", str(fs),
                   "-n", str(dur_samples)]
            if args.gain is not None:
                cmd += ["-g", str(args.gain)]
            cmd += [tf.name]
            subprocess.run(cmd, stderr=subprocess.DEVNULL, timeout=30)
            raw = open(tf.name, "rb").read()
        if len(raw) >= 16384:
            re, im = uint8_to_iq(raw)
            iq = re + 1j * im
            # Welch PSD
            acc = None
            cnt = 0
            for i in range(0, len(iq) - 8192, 8192):
                seg = iq[i:i + 8192] * win
                p = np.abs(np.fft.fftshift(np.fft.fft(seg))) ** 2
                acc = p if acc is None else acc + p
                cnt += 1
            if cnt:
                psd = acc / cnt
                db = 10 * np.log10(psd + 1e-12)
                thr = np.median(db) + 12
                above = db > thr
                freqs = np.fft.fftshift(np.fft.fftfreq(8192, 1.0 / fs))
                i = 0
                while i < len(above):
                    if above[i]:
                        j = i
                        while j < len(above) and above[j]:
                            j += 1
                        k = i + int(np.argmax(db[i:j]))
                        off = freqs[k]
                        bw = (j - i) * fs / 8192
                        if bw > 50_000:
                            rf = lo + fc + off
                            found.append((fc + off, rf, bw, db[k]))
                            print(f"  taşıyıcı: IF {fc/1e6:.2f} MHz "
                                  f"(RF {rf/1e6:.2f} MHz) BW ~{bw/1000:.0f} kHz "
                                  f"tepe {db[k]:.0f} dB")
                        i = j
                    else:
                        i += 1
        fc += step
    print(f"Tarama bitti: {len(found)} taşıyıcı.")
    print("Kullanım: --rtl-sdr --if-freq <IF Hz> --sr <sembol Hz> --rate <örn 3/4>")
    return 0


# ---------------------------------------------------------------------------
def main():
    ap = argparse.ArgumentParser(description="GEN Uydu canlı alıcı (internetsiz)")
    ap.add_argument("--dosya", help="RTL-SDR IQ dosyası (raw)")
    ap.add_argument("--format", default="uint8",
                    choices=["uint8", "int16", "float32"])
    ap.add_argument("--rtl-sdr", action="store_true",
                    help="rtl_sdr borusundan canlı IQ")
    ap.add_argument("--if-freq", help="IF merkez frekansı (Hz veya 1194M gibi)")
    ap.add_argument("--fs", type=int, default=2048000)
    ap.add_argument("--sr", type=int, default=1000000)
    ap.add_argument("--rate", default="3/4")
    ap.add_argument("--gain", type=int, default=None)
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=8080)
    ap.add_argument("--sure", type=float, default=0,
                    help="saniye sonra otomatik kapan (0=sürekli)")
    ap.add_argument("--cikti", help="çözülen TS'i dosyaya da yaz")
    ap.add_argument("--tarama", action="store_true", help="IF bandı taraması")
    ap.add_argument("--trt1-model", action="store_true",
                    help="TRT 1 modeli: samples/trt1-model.raw (FS2M SR1M 3/4)")
    ap.add_argument("--satip-host", help="SAT>IP sunucu IP (örn 192.168.1.50)")
    ap.add_argument("--satip-freq", type=int, default=11794)
    ap.add_argument("--satip-pol", default="v")
    ap.add_argument("--satip-sr", type=int, default=30000)
    ap.add_argument("--satip-fec", default="34")
    ap.add_argument("--kanal", help="kanal modeli slug (örn atv) — IQ dosyasi")
    ap.add_argument("--kanallar", action="store_true",
                    help="kanal katalogunu goster")
    ap.add_argument("--tum-kanallar-ts", action="store_true",
                    help="tum kanallari dogrudan TS ile canli cek (internetsiz)")
    ap.add_argument("--tum-kanallar-iq", action="store_true",
                    help="tum kanallari IQ DVB-S2 demodulasyonu ile canli cek")
    ap.add_argument("--kesfet", action="store_true",
                    help="yerel agda SAT>IP sunucularini kesfet")
    ap.add_argument("--satip-kesif", action="store_true",
                    help="SAT>IP'yi kesfedip kanali dogrudan canli cek")
    ap.add_argument("--profil", help="egitilmis demod profil slug'i (samples/profil-<slug>.json)")
    ap.add_argument("--gercek", metavar="SLUG",
                    help="gercek yayin: kanalin IF'ine RTL-SDR ile dogrudan cek (orn trt1)")
    ap.add_argument("--cihaz-ts", metavar="YOL",
                    help="USB tuner cihazi/pipe TS girisi (orn /dev/dvb/... veya FIFO)")
    ap.add_argument("--zorla", action="store_true",
                    help="bant genisligi uyari/guard'ini atla (genis bant SDR)")
    ap.add_argument("--ts", help="Dogrudan TS dosyasi (uydu/DVB-S2 yok)")
    ap.add_argument("--ts-hiz", type=float, default=1.0,
                    help="TS pacing hizi (1=gercek zaman, 0=pacing yok)")
    ap.add_argument("--ts-dongu", action="store_true",
                    help="TS dosyasini dongule")
    ap.add_argument("--lo-mhz", type=int, default=10600)
    args = ap.parse_args()

    if args.tarama:
        return run_scan(args)

    if args.kanallar:
        KM.print_list()
        print("\nIQ modeli:  --kanal <slug>   Dogrudan TS: --ts samples/<slug>-model.ts --ts-dongu")
        return 0

    if args.kesfet and not args.satip_kesif:
        found, mine = discover_satip()
        print(f"Yerel IP: {mine}")
        if found:
            print("SAT>IP sunuculari:", ", ".join(found))
            print("Cekmek icin: --satip-host " + found[0])
        else:
            print("SAT>IP sunucusu bulunamadi (ev aginda minisatip vb. calisiyor mu kontrol edin).")
        return 0

    if args.satip_kesif:
        found, mine = discover_satip()
        if not found:
            print("SAT>IP sunucusu bulunamadi; --satip-host <ip> ile dogrudan deneyin.")
            return 2
        ch = KM.by_slug(args.kanal or "trt1")
        args.satip_host = found[0]
        args.satip_freq = ch["freq"]
        args.satip_pol = ch["pol"].lower()
        args.satip_sr = ch["sr"]
        args.satip_fec = ch["fec"].replace("/", "")
        print(f"SAT>IP bulundu: {found[0]} -> {ch['ad']} "
              f"{args.satip_freq}{args.satip_pol.upper()}{args.satip_sr} FEC{args.satip_fec} canli cekiliyor")

    satip_url_str = None
    ts_direct = None
    device_ts = None
    if args.gercek:
        ch = KM.by_slug(args.gercek)
        if ch is None:
            ap.error(f"bilinmeyen kanal '{args.gercek}' (bkz: --kanallar)")
        lo, if_mhz = l_band(ch["freq"], ch["pol"])
        need_fs = int(ch["sr"] * 1000 * 1.25)
        if args.fs < need_fs and not args.zorla:
            print(f"{ch['ad']} GERCEK alim: SR {ch['sr']} kSym/s icin >= {need_fs/1e6:.1f} MS/s ornekleme gerekir.")
            print(f"RTL-SDR en cok ~3.2 MS/s alabilir; IF {if_mhz} MHz (LO {lo}) secildi ama bu hizda tasiyici SIGMAZ.")
            print("Secenekler:")
            print("  1) Genis bantli SDR (HackRF/BladeRF/USRP): --gercek " + args.gercek + f" --fs {need_fs} --zorla")
            print("  2) USB DVB-S2 tuner: tunerin TS'ini --cihaz-ts <cihaz/pipe> ile besle")
            print("  3) Evde varsa SAT>IP: --satip-kesif")
            return 2
        args.rate = ch["fec"]
        args.sr = ch["sr"] * 1000
        source = rtl_sdr_source(if_mhz * 1_000_000, args.fs, args.gain)
        APP.source_desc = (f"GERCEK {ch['ad']} {ch['freq']}{ch['pol']} "
                           f"SR{ch['sr']} FEC{ch['fec']} IF {if_mhz}MHz LO{lo} FS={args.fs}")
    elif args.cihaz_ts:
        device_ts = args.cihaz_ts
        APP.source_desc = f"Dogrudan tuner cihazi TS: {args.cihaz_ts}"
    elif args.tum_kanallar_ts or args.tum_kanallar_iq:
        APP.multi = True
        APP.source_desc = ("Tum kanallar CANLI internetsiz: "
                           + ("dogrudan TS" if args.tum_kanallar_ts
                              else "IQ DVB-S2 demodulasyon"))
    elif args.satip_host:
        satip_url_str = satip_url(args.satip_host, args.satip_freq,
                                  args.satip_pol, args.satip_sr,
                                  args.satip_fec)
        APP.source_desc = (f"SAT>IP {args.satip_host} "
                           f"{args.satip_freq}{args.satip_pol.upper()} "
                           f"SR{args.satip_sr} FEC{args.satip_fec}")
    elif args.kanal or args.trt1_model:
        slug = args.kanal or "trt1"
        ch = KM.by_slug(slug)
        if ch is None:
            ap.error(f"bilinmeyen kanal '{slug}' (bkz: --kanallar)")
        args.fs, args.sr, args.rate = KM.MODEL_FS, KM.MODEL_SR, ch["fec"]
        source = file_source(KM.raw_path(ch), "uint8")
        APP.source_desc = (f"{ch['ad']} modeli (IQ) "
                           f"{ch['freq']}{ch['pol']} SR{ch['sr']} FEC{ch['fec']} "
                           f"FS={args.fs} SR={args.sr} MODCOD={args.rate}")
    elif args.ts:
        ts_direct = args.ts
        APP.source_desc = f"TS dosyasi (uydu/DVB-S2 yok): {args.ts}"
    elif args.rtl_sdr:
        if not args.if_freq:
            ap.error("--rtl-sdr için --if-freq gerekli (örn 1194M)")
        if_hz = parse_freq(args.if_freq)
        source = rtl_sdr_source(if_hz, args.fs, args.gain)
        APP.source_desc = f"rtl_sdr IF={if_hz/1e6:.1f}MHz FS={args.fs} SR={args.sr} MODCOD={args.rate}"
    elif args.dosya:
        source = file_source(args.dosya, args.format)
        APP.source_desc = f"dosya {args.dosya} ({args.format}) FS={args.fs} SR={args.sr} MODCOD={args.rate}"
    else:
        ap.error("--dosya, --rtl-sdr, --trt1-model veya --satip-host gerekli")

    out_file = open(args.cikti, "wb") if args.cikti else None
    APP.stop_event = threading.Event()
    if device_ts is not None:
        t = threading.Thread(target=ts_file_thread,
                             args=(device_ts, out_file, 0.0, bool(args.ts_dongu)),
                             daemon=True, name="cihaz")
    elif APP.multi:
        for ch in KM.CHANNELS:
            hub = TsHub()
            APP.hubs[ch["slug"]] = hub
            if args.tum_kanallar_ts:
                th = threading.Thread(target=ts_file_thread,
                                      args=(KM.ts_path(ch), None, 1.0, True, hub),
                                      daemon=True, name=f"ts-{ch['slug']}")
            else:
                _tm, _pm = load_profile(ch["slug"])
                dm = D.StreamDemod(KM.MODEL_FS, KM.MODEL_SR, ch["fec"],
                                   timing_mult=_tm, phase_mult=_pm)
                APP.demods[ch["slug"]] = dm
                th = threading.Thread(target=reader_thread,
                                      args=(file_source(KM.raw_path(ch), "uint8"), dm, None, hub),
                                      daemon=True, name=f"iq-{ch['slug']}")
            th.start()
        t = threading.current_thread()
    elif satip_url_str is not None:
        t = threading.Thread(target=satip_thread,
                             args=(satip_url_str, out_file),
                             daemon=True, name="satip")
    elif ts_direct is not None:
        t = threading.Thread(target=ts_file_thread,
                             args=(ts_direct, out_file, args.ts_hiz,
                                   args.ts_dongu),
                             daemon=True, name="tsfile")
    else:
        _tm, _pm = load_profile(args.profil or args.kanal) if (args.profil or args.kanal) else (1.0, 1.0)
        APP.demod = D.StreamDemod(args.fs, args.sr, args.rate,
                                  timing_mult=_tm, phase_mult=_pm)
        t = threading.Thread(target=reader_thread,
                             args=(source, APP.demod, out_file),
                             daemon=True, name="demod")
    reap = threading.Thread(target=APP.reap_hls, daemon=True, name="hls-reap")
    reap.start()
    if not APP.multi:
        t.start()

    server = ThreadingHTTPServer((args.host, args.port), make_handler())
    print(f"Canlı alıcı çalışıyor: http://{args.host}:{args.port}/")
    print(f"Kaynak: {APP.source_desc}")
    print("Kapatmak için Ctrl+C.")

    def shutdown():
        APP.stop_event.set()
        for p in APP.proc_holder:
            try:
                p.terminate()
            except Exception:
                pass
        server.shutdown()

    if args.sure > 0:
        threading.Timer(args.sure, shutdown).start()
    try:
        server.serve_forever(poll_interval=0.5)
    except KeyboardInterrupt:
        shutdown()
    finally:
        APP.stop_event.set()
        if not APP.multi:
            t.join(timeout=5)
        APP.hub.close()
        server.server_close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
