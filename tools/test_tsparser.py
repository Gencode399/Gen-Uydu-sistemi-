#!/usr/bin/env python3
"""TsParser testleri: sentetik ornek akis uzerinden kanal kesfi dogrulamasi."""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from tsparser import TsParser  # noqa: E402
import make_sample_ts  # noqa: E402


def _channels():
    import tempfile
    path = os.path.join(tempfile.mkdtemp(), "ornek.ts")
    make_sample_ts.build(path)
    data = open(path, "rb").read()
    p = TsParser()
    p.feed(data)
    return p


def test_kanal_listesi_bulunur():
    p = _channels()
    names = [s.name for s in p.channel_list()]
    assert names == ["TRT 1 HD", "TRT Haber HD", "TRT Belgesel HD", "Kanal 7 HD"], names


def test_pidler_dogru():
    p = _channels()
    trt1 = p.services[1]
    assert trt1.pmt_pid == 0x100, hex(trt1.pmt_pid)
    assert trt1.video_pid == 0x101, hex(trt1.video_pid)
    assert trt1.audio_pid == 0x102, hex(trt1.audio_pid)
    assert trt1.provider == "TRT"


def test_epg_now_next():
    p = _channels()
    assert p.services[1].now_event == "Milli Mac Ozel", p.services[1].now_event
    assert p.services[1].next_event == "Sonraki Program"
    assert p.services[2].now_event == "Ana Haber"


def test_parcali_besleme_ve_senkron_toparlama():
    import tempfile
    path = os.path.join(tempfile.mkdtemp(), "ornek.ts")
    make_sample_ts.build(path)
    data = open(path, "rb").read()
    p = TsParser()
    # garbage on eki + 7'ser baytlik parcalar halinde besle
    p.feed(b"\x00\x11\x22garbage!")
    for i in range(0, len(data), 7):
        p.feed(data[i:i + 7])
    names = [s.name for s in p.channel_list()]
    assert "TRT 1 HD" in names, names


def test_tsid_ve_kanit():
    p = _channels()
    assert p.transport_stream_id == 1


if __name__ == "__main__":
    test_kanal_listesi_bulunur()
    test_pidler_dogru()
    test_epg_now_next()
    test_parcali_besleme_ve_senkron_toparlama()
    test_tsid_ve_kanit()
    print("TUM TESTLER GECTI (5/5)")
