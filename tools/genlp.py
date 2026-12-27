#!/usr/bin/env python3
"""
GenLP — Gen Yerel Protokolu (tablet <-> TV, LAN uzerinde, internetsiz).

Hicbir hazir akis protokolune dayanmayan, bu sistem icin ozel tasarlanmis
binary cerceve formati:

  +--------+---------+--------+------------+----------------+---------+
  | "GU"   | versiyon| tip    | payloadLen | sira (seq)     | payload |
  | 2 bayt | 1 bayt  | 1 bayt | u32 BE     | u32 BE         | N bayt  |
  +--------+---------+--------+------------+----------------+---------+
  ... ardindan CRC16-CCITT (poly 0x1021, init 0xFFFF) 2 bayt BE
  (CRC, baslik+payload uzerinden hesaplanir)

Tipler:
  1 HELLO         cihaz adi (utf8)
  2 HELLO_ACK     sunucu adi (utf8)
  3 CHANNEL_LIST_REQ   (bos)
  4 CHANNEL_LIST  JSON kanal listesi (utf8)
  5 STREAM_OPEN   kanal numarasi (u32 BE)
  6 STREAM_DATA   kanal numarasi u32 BE + TS verisi
  7 STREAM_END    kanal numarasi u32 BE + sebep 1 bayt (0=normal)
  8 ERROR         hata mesaji (utf8)
  9 PLAY_URL      kanal numarasi u32 BE + URL (utf8)  [SAT>IP RTSP icin]

Bu modul Android'deki protocol/GenLp.kt'nin birebir karsiligidir.
"""
import struct

MAGIC = b"GU"
VERSION = 1
HEADER_LEN = 12  # magic2 + ver1 + tip1 + len4 + seq4
CRC_LEN = 2

T_HELLO = 1
T_HELLO_ACK = 2
T_CHANNEL_LIST_REQ = 3
T_CHANNEL_LIST = 4
T_STREAM_OPEN = 5
T_STREAM_DATA = 6
T_STREAM_END = 7
T_ERROR = 8
T_PLAY_URL = 9


class GenLpError(Exception):
    pass


def crc16_ccitt(data: bytes) -> int:
    crc = 0xFFFF
    for b in data:
        crc ^= b << 8
        for _ in range(8):
            if crc & 0x8000:
                crc = ((crc << 1) ^ 0x1021) & 0xFFFF
            else:
                crc = (crc << 1) & 0xFFFF
    return crc


def encode(msg_type: int, seq: int, payload: bytes = b"") -> bytes:
    header = MAGIC + bytes([VERSION, msg_type]) + struct.pack(">II", len(payload), seq)
    crc = crc16_ccitt(header + payload)
    return header + payload + struct.pack(">H", crc)


class Frame:
    def __init__(self, msg_type, seq, payload):
        self.msg_type = msg_type
        self.seq = seq
        self.payload = payload

    def __repr__(self):
        return f"Frame(t={self.msg_type}, seq={self.seq}, len={len(self.payload)})"


class Decoder:
    """Akis halinde parcalanmis veriden cerceveler cikarir."""

    def __init__(self):
        self._buf = bytearray()

    def feed(self, data: bytes):
        self._buf += data
        frames = []
        while True:
            if len(self._buf) < HEADER_LEN:
                break
            if bytes(self._buf[0:2]) != MAGIC:
                raise GenLpError("magic uyumsuz (GU bekleniyor)")
            ver = self._buf[2]
            if ver != VERSION:
                raise GenLpError(f"surum uyumsuz: {ver}")
            msg_type = self._buf[3]
            (plen, seq) = struct.unpack(">II", bytes(self._buf[4:12]))
            total = HEADER_LEN + plen + CRC_LEN
            if len(self._buf) < total:
                break
            raw = bytes(self._buf[:total])
            del self._buf[:total]
            got_crc = struct.unpack(">H", raw[-2:])[0]
            want_crc = crc16_ccitt(raw[:-2])
            if got_crc != want_crc:
                raise GenLpError("CRC hatasi (veri bozulmus)")
            frames.append(Frame(msg_type, seq, raw[HEADER_LEN:HEADER_LEN + plen]))
        return frames
