#!/usr/bin/env python3
"""
Sentetik ornek MPEG-TS akisi uretir.

Bir "sanal uydu yayini"dir: icinde gercek PAT/PMT/SDT/EIT tablolari vardir
(TRT 1 HD, TRT Haber HD, TRT Belgesel HD, Kanal 7 HD). Android
uygulamasindaki "TS Dosyasi Tara" ozelligini ve TsParser.kt'yi internetsiz
test etmek icin birebir kullanilir. Video PID'lerine sahte baytlar konur
(gercek goruntu icermez) - amac kanal kesfi mantigini kanitlamaktir.

Kullanim:
    python3 tools/make_sample_ts.py [cikis.ts]
"""
import random
import struct
import sys

SYNC = 0x47
_crc_table = None


def crc32_mpeg(data: bytes) -> bytes:
    global _crc_table
    if _crc_table is None:
        poly = 0x04C11DB7
        _crc_table = []
        for i in range(256):
            crc = i << 24
            for _ in range(8):
                crc = ((crc << 1) ^ poly) & 0xFFFFFFFF if crc & 0x80000000 else (crc << 1) & 0xFFFFFFFF
            _crc_table.append(crc)
    crc = 0xFFFFFFFF
    for b in data:
        crc = ((crc << 8) & 0xFFFFFFFF) ^ _crc_table[((crc >> 24) ^ b) & 0xFF]
    return struct.pack(">I", crc)


class TsWriter:
    def __init__(self):
        self.out = bytearray()
        self._cc = {}

    def packet(self, pid, payload, pusi=False, adaptation=b""):
        cc = self._cc.get(pid, 0)
        self._cc[pid] = (cc + 1) & 0xF
        afc = 3 if adaptation else 1
        hdr = bytes([SYNC, (0x40 if pusi else 0) | ((pid >> 8) & 0x1F), pid & 0xFF, (afc << 4) | cc])
        body = hdr + adaptation + payload
        if len(body) < 188:
            body += b"\xff" * (188 - len(body))
        self.out += body[:188]

    def section(self, pid, section_bytes):
        # pointer_field = 0 ile tek pakete bol (ornek kucuk bolumler icin yeterli)
        payload = b"\x00" + section_bytes
        if len(payload) > 183:
            need = len(payload) - 183
            adaptation = bytes([need]) + b"\xff" * need
            self.packet(pid, payload, pusi=True, adaptation=adaptation)
        else:
            self.packet(pid, payload, pusi=True)

    def null_packets(self, n):
        for _ in range(n):
            self.packet(0x1FFF, b"\xff" * 184)


def pat_section(tsid, programs):
    # tid(1) bayraklar(2) | tsid(2) version(1) sec(1) last(1) | kayitlar(4'er) | crc(4)
    body = struct.pack(">HBBB", tsid, 0xC1, 0x00, 0x00)
    for prog, pid in programs:
        body += struct.pack(">HH", prog, 0xE000 | pid)
    seclen = len(body) + 4
    sec = bytes([0x00, 0xB0 | (seclen >> 8), seclen & 0xFF]) + body
    return sec + crc32_mpeg(sec)


def pmt_section(sid, pcr_pid, streams):
    # tid | sid(2) ver sec last | pcr(2) program_info_len(2)=0 | ES kayitlari | crc
    body = struct.pack(">HBBBHH", sid, 0xC1, 0x00, 0x00, 0xE000 | pcr_pid, 0xF000)
    for stype, epid in streams:
        body += bytes([stype]) + struct.pack(">H", 0xE000 | epid) + struct.pack(">H", 0xF000)
    seclen = len(body) + 4
    sec = bytes([0x02, 0xB0 | (seclen >> 8), seclen & 0xFF]) + body
    return sec + crc32_mpeg(sec)


def dvb_text(s: str) -> bytes:
    # 0x05 = UTF-8 (1 bayt uzunluk) isaretlemesi
    raw = s.encode("utf-8")
    return b"\x05" + bytes([len(raw)]) + raw


def sdt_section(tsid, onid, services):
    # tid | tsid(2) ver sec last | onid(2) reserved(1) | servis kayitlari | crc
    body = struct.pack(">HBBBHB", tsid, 0xC1, 0x00, 0x00, onid, 0xFF)
    for sid, provider, name, stype in services:
        desc = bytes([0x48])
        payload = bytes([stype])
        pb = dvb_text(provider)
        nb = dvb_text(name)
        payload += bytes([len(pb)]) + pb + bytes([len(nb)]) + nb
        desc += bytes([len(payload)]) + payload
        # sid(2) bayraklar(1: EIT_schedule=1, EIT_present=1 -> 0xC0) desc_len(2, 12 bit) + descriptorlar
        body += struct.pack(">H", sid) + bytes([0xC0]) + struct.pack(">H", 0xF000 | len(desc)) + desc
    seclen = len(body) + 4
    sec = bytes([0x42, 0xB0 | (seclen >> 8), seclen & 0xFF]) + body
    return sec + crc32_mpeg(sec)


def eit_section(sid, tsid, onid, events, is_next=False):
    # tid | sid(2) ver sec last | tsid(2) onid(2) seg_last(1) last_table(1) | olaylar | crc
    ver_byte = 0xC2 if is_next else 0xC1  # version=0/1, current_next: now=1, next=0
    body = struct.pack(">HBBBHHBB", sid, ver_byte, 0x00, 0x00, tsid, onid, 0x00, 0x4E)
    for eid, name, text in events:
        desc = bytes([0x4D])
        nb = dvb_text(name)
        tb = dvb_text(text)
        payload = b"tur" + bytes([len(nb)]) + nb + bytes([len(tb)]) + tb
        desc += bytes([len(payload)]) + payload
        start = struct.pack(">HBBB", 60798, 20, 0, 0)  # MJD + UTC (5 bayt)
        duration = b"\x01\x00\x00"  # 1 saat
        flags = bytes([0x80 | ((len(desc) >> 8) & 0x0F), len(desc) & 0xFF])  # running=4, freeCA=0
        body += struct.pack(">H", eid) + start + duration + flags + desc
    seclen = len(body) + 4
    sec = bytes([0x4E, 0xB0 | (seclen >> 8), seclen & 0xFF]) + body
    return sec + crc32_mpeg(sec)


SERVICES = [
    # sid, ad, yayinci, pmt pid, video pid, audio pid
    (1, "TRT 1 HD", "TRT", 0x100, 0x101, 0x102),
    (2, "TRT Haber HD", "TRT", 0x110, 0x111, 0x112),
    (3, "TRT Belgesel HD", "TRT", 0x120, 0x121, 0x122),
    (7, "Kanal 7 HD", "Kanal 7", 0x130, 0x131, 0x132),
]

EPG = {
    1: ("Milli Mac Ozel", "Turkiye'nin maci oncesi analiz"),
    2: ("Ana Haber", "Gunun gelismeleri"),
    3: ("Belgesel Kusagi", "Vahsi yasam"),
    7: ("Hafta Sonu Keyfi", "Aile filmi"),
}


def build(path):
    w = TsWriter()
    rnd = random.Random(42)
    for _rep in range(6):
        w.section(0x0000, pat_section(1, [(s[0], s[3]) for s in SERVICES]))
        for sid, name, prov, pmt_pid, vpid, apid in SERVICES:
            w.section(pmt_pid, pmt_section(sid, vpid, [(0x1B, vpid), (0x06, apid)]))
        w.section(0x0011, sdt_section(1, 0x42E, [(s[0], s[2], s[1], 0x19) for s in SERVICES]))
        for sid, name, prov, pmt_pid, vpid, apid in SERVICES:
            now_name, now_text = EPG[sid]
            w.section(0x0012, eit_section(sid, 1, 0x42E, [(100, now_name, now_text)], is_next=False))
            w.section(0x0012, eit_section(sid, 1, 0x42E, [(101, "Sonraki Program", "")], is_next=True))
        for _ in range(40):
            sid, name, prov, pmt_pid, vpid, apid = rnd.choice(SERVICES)
            w.packet(vpid, bytes(rnd.randrange(256) for _ in range(184)))
        w.null_packets(10)
    with open(path, "wb") as f:
        f.write(bytes(w.out))
    print(f"yazildi: {path} ({len(w.out)} bayt, {len(w.out)//188} paket)")


if __name__ == "__main__":
    build(sys.argv[1] if len(sys.argv) > 1 else "samples/ornek-trt-kanallari.ts")
