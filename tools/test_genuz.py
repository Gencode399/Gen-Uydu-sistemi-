#!/usr/bin/env python3
"""GenLP protokol + GenDL dili testleri."""
import os
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import genlp  # noqa: E402
import gendl  # noqa: E402

SCRIPT = '''
# Benim uydum
uydu "Turksat 42E" konum 42E diseqc 1 {
  transponder 11794 V 30000 FEC 3/4 "TRT HD Paketi" {
    kanal "TRT 1 HD"
    kanal "TRT Spor HD" favori
  }
  transponder 12207 H 27500 FEC 3/4 "ATV"
}
kaynak satip 192.168.1.50 554
'''


def test_gendl_temel_ayristirma():
    s = gendl.parse(SCRIPT)
    assert len(s.satellites) == 1
    sat = s.satellites[0]
    assert sat.name == "Turksat 42E" and sat.position == "42E" and sat.diseqc == 1
    assert len(sat.transponders) == 2
    tp = sat.transponders[0]
    assert tp.freq_mhz == 11794 and tp.pol == "V" and tp.sr == 30000 and tp.fec == "3/4"
    assert tp.name == "TRT HD Paketi"
    assert [c.name for c in tp.channels] == ["TRT 1 HD", "TRT Spor HD"]
    assert tp.channels[1].favorite is True
    assert sat.transponders[1].freq_mhz == 12207 and sat.transponders[1].pol == "H"
    assert s.satip_host == "192.168.1.50" and s.satip_port == 554


def test_gendl_hatalar():
    bad_scripts = [
        'transponder 11794 V 30000\n',                    # uydu disi
        'uydu "X" konum 42E {\n  kanal "A"\n}\n',         # kanal transponder disi
        'uydu "X" konum 42E {\n',                          # kapanmamis blok
        'uydu "X" konum 42E {\n  transponder abc V 30000\n}\n',  # gecersiz sayi
    ]
    for bad in bad_scripts:
        try:
            gendl.parse(bad)
            raise AssertionError(f"hata bekleniyordu: {bad!r}")
        except gendl.GenDlError:
            pass


def test_genlp_gidis_donus():
    payload = "GenUydu TV".encode("utf-8")
    frame = genlp.encode(genlp.T_HELLO_ACK, 7, payload)
    frames = genlp.Decoder().feed(frame)
    assert len(frames) == 1
    assert frames[0].msg_type == genlp.T_HELLO_ACK
    assert frames[0].seq == 7
    assert frames[0].payload == payload


def test_genlp_parcali_akis():
    data = genlp.encode(genlp.T_CHANNEL_LIST_REQ, 1, b"") + \
        genlp.encode(genlp.T_STREAM_OPEN, 2, struct.pack(">I", 42))
    dec = genlp.Decoder()
    frames = []
    for i in range(0, len(data), 3):
        frames += dec.feed(data[i:i + 3])
    assert [f.msg_type for f in frames] == [genlp.T_CHANNEL_LIST_REQ, genlp.T_STREAM_OPEN]
    assert frames[1].payload == struct.pack(">I", 42)


def test_genlp_crc_bozumu():
    frame = bytearray(genlp.encode(genlp.T_HELLO, 1, b"tablet"))
    frame[14] ^= 0xFF  # payload baytini boz
    try:
        genlp.Decoder().feed(bytes(frame))
        raise AssertionError("CRC hatasi bekleniyordu")
    except genlp.GenLpError:
        pass


def test_genlp_stream_data():
    ts = bytes([0x47] + [0x11] * 187)
    payload = struct.pack(">I", 1) + ts
    frames = genlp.Decoder().feed(genlp.encode(genlp.T_STREAM_DATA, 3, payload))
    assert frames[0].payload[4:] == ts


if __name__ == "__main__":
    test_gendl_temel_ayristirma()
    test_gendl_hatalar()
    test_genlp_gidis_donus()
    test_genlp_parcali_akis()
    test_genlp_crc_bozumu()
    test_genlp_stream_data()
    print("TUM GEN tests GECTI (6/6)")
