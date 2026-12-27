#!/usr/bin/env python3
"""RTL2832U/R820T surucu hesaplari icin testler: python3 tools/test_rtlsdr.py"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import rtl2832u as r  # noqa: E402


def main():
    passed = []

    def check(name, cond, detail=""):
        assert cond, f"BASARISIZ: {name} {detail}"
        passed.append(name)
        print(f"  [OK] {name} {detail}")

    # 1) Bit ters cevirme (r82xx_bitrev)
    check("bitrev 0x69", r.bitrev8(0x69) == 0x96, hex(r.bitrev8(0x69)))
    check("bitrev 0x00/0xff", r.bitrev8(0) == 0 and r.bitrev8(0xFF) == 0xFF)
    check("bitrev terslenebilir", all(r.bitrev8(r.bitrev8(b)) == b for b in range(256)))

    # 2) Ornekleme hizi kurallari ve bolen hesabi
    check("rate 2400000 gecerli", r.valid_sample_rate(2400000))
    check("rate 225000 gecersiz", not r.valid_sample_rate(225000))
    check("rate 500000 gecersiz (resampler boslugu)", not r.valid_sample_rate(500000))
    check("rate 3200001 gecersiz", not r.valid_sample_rate(3200001))
    ratio, real = r.rsamp_ratio(28800000, 2400000)
    check("rsamp 2.4M tam", ratio == 0x3000000 and abs(real - 2400000) < 1,
          f"ratio=0x{ratio:x} real={real:.1f}")
    ratio, real = r.rsamp_ratio(28800000, 1024000)
    check("rsamp 1.024M yaklasik", abs(real - 1024000) / 1024000 < 0.01,
          f"ratio=0x{ratio:x} real={real:.1f}")

    # 3) PLL bolenleri: IF 1183.73 MHz (LNB IF bandi), xtal 28.8 MHz
    p = r.pll_values(1183730000, 28800000, vco_fine_tune=2, vco_power_ref=2)
    check("pll mix_div=2", p["mix_div"] == 2, str(p))
    check("pll div_num=0", p["div_num"] == 0)
    check("pll nint=41 ni=7 si=0", p["nint"] == 41 and p["ni"] == 7 and p["si"] == 0)
    check("pll sdm=6666 (C dongusu birebir)", p["sdm"] == 6666)
    # FM bandi 98 MHz + IF 3.57 MHz = 101.57 MHz
    p2 = r.pll_values(101570000, 28800000, vco_fine_tune=2, vco_power_ref=2)
    check("pll fm mix_div=32", p2["mix_div"] == 32, str(p2))

    # 4) Frekans araligi secimi (set_mux)
    check("range 49MHz", r.find_range(49_000_000)[0] == 0)
    check("range 100MHz", r.find_range(100_000_000) == (100, 0x00, 0x02, 0x34, 1, 1, 0))
    check("range 1090MHz", r.find_range(1_090_000_000)[0] == 650)

    # 5) Bant genisligi plani
    check("bw 2.4M plan", r.bandwidth_plan(2400000) == (0x00, 0x8F, 1815000),
          str(r.bandwidth_plan(2400000)))
    check("bw 8M plan", r.bandwidth_plan(8000000) == (0x10, 0x0B, 4570000))

    # 6) Kazanc tablosu (onda biri dB)
    raw = r.gain_table()
    check("gain ham 31 deger", len(raw) == 31 and raw[0] == 0 and raw[1] == 9)
    use = r.usable_gains()
    check("gain kullanilabilir 30 deger artan", len(use) == 30 and
          all(use[i] < use[i + 1] for i in range(len(use) - 1)))
    check("gain max 496 (49.6 dB)", use[-1] == 496)
    check("gain 496 -> (15,14)", r.set_gain_indices(496) == (15, 14, 496))
    check("gain 0 -> (0,0)", r.set_gain_indices(0) == (0, 0, 0))
    check("en yakin 200 -> 197", r.nearest_gain(200) == 197)
    check("en yakin 29.6dB tam", r.nearest_gain(296) == 297 or r.nearest_gain(296) == 280)

    # 7) FIR paketleme
    packed = r.pack_fir(r.FIR_DEFAULT)
    check("fir 20 bayt", len(packed) == 20)
    check("fir ilk 8 bayt int8", list(packed[:8]) == [(v & 0xFF) for v in r.FIR_DEFAULT[:8]])
    check("fir 101 int12 -> 0x06,0x50", packed[8] == 0x06 and packed[9] == 0x50,
          f"{packed[8]:02x} {packed[9]:02x}")

    # 8) Init tablosu boyutu (reg 0x05..0x1f = 27)
    check("init 27 bayt", len(r.INIT_ARRAY) == 27)

    print(f"\nTUM RTLSDR TESTLERI GECTI ({len(passed)}/{len(passed)})")


if __name__ == "__main__":
    main()
