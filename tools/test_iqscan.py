#!/usr/bin/env python3
"""SDR spektrum tarayici testleri: sentetik IQ'da tasiyici bulma dogrulamasi."""
import os
import sys
import tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import iqscan  # noqa: E402
import make_sample_iq  # noqa: E402


def _scan():
    path = os.path.join(tempfile.mkdtemp(), "ornek.raw")
    make_sample_iq.build(path)
    iq = iqscan.load_iq_int16(path)
    return iqscan.scan_iq(iq, make_sample_iq.FS)


def test_3_tasiyici_bulunur():
    found = _scan()
    assert len(found) == 3, f"beklenen 3, bulunan {len(found)}: {found}"


def test_merkez_frekanslar_dogru():
    found = _scan()
    for (want_center, _want_bw) in make_sample_iq.CARRIERS:
        best = min(found, key=lambda c: abs(c[0] - want_center))
        assert abs(best[0] - want_center) < 12000, f"merkez sapti: {best} vs {want_center}"


def test_bant_genislikleri_tahmini():
    found = _scan()
    for (want_center, want_bw) in make_sample_iq.CARRIERS:
        best = min(found, key=lambda c: abs(c[0] - want_center))
        ratio = best[1] / want_bw
        assert 0.55 < ratio < 1.8, f"bw tahmini zayif: {best[1]} vs {want_bw}"


def test_snr_esigi():
    found = _scan()
    for _c, _b, snr in found:
        assert snr > 6.0, f"SNR dusuk: {snr}"


def test_saf_gurultude_tasiyici_yok():
    import numpy as np
    rng = np.random.default_rng(1)
    iq = (rng.standard_normal(131072) + 1j * rng.standard_normal(131072)) * 0.1
    found = iqscan.scan_iq(iq, make_sample_iq.FS)
    assert found == [], f"saf gurultude sahte tasiyici: {found}"


if __name__ == "__main__":
    test_3_tasiyici_bulunur()
    test_merkez_frekanslar_dogru()
    test_bant_genislikleri_tahmini()
    test_snr_esigi()
    test_saf_gurultude_tasiyici_yok()
    print("TUM IQ TESTLERI GECTI (5/5)")
