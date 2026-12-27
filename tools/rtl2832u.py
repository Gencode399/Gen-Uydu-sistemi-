#!/usr/bin/env python3
"""
RTL2832U + R820T/R828D surucu cekirdegi — librtlsdr (rtl-sdr-blog) kaynaginin
birebir Python tasimasi (saf hesap kismi; USB transferleri yok).

Neden bu dosya var?
  Android USB surucumuz (usb/RtlSdrDriver.kt) bu fonksiyonlari birebir uygular.
  Burada ayni mantigi calistirip test ederek (tests/test_rtlsdr.py) surucu
  hesaplarinin dogrulugunu (ornekleme hizi bolumu, PLL bolenleri, kazanc
  tablosu, bant genisligi plani, FIR paketleme) cihaz olmadan dogrulariz.

Kaynak: https://github.com/rtlsdrblog/rtl-sdr-blog (librtlsdr.c + tuner_r82xx.c)
USB kontrol transferi bicimi:
  CTRL_IN  = 0xC0 (vendor | in),  CTRL_OUT = 0x40 (vendor | out), timeout 300ms
  index = (block << 8) | 0x10 (yazma) / (block << 8) (okuma); value = register adresi
  Demod: index = page, value = (addr << 8) | 0x20
  I2C (tuner 0x34 = R820T, 0x74 = R828D): blok IICB=6, ilk veri bayti = reg adresi.
  Tuner okumalari bit-tersine cevrilir (r82xx_bitrev).
"""
from __future__ import annotations

RTL_XTAL = 28_800_000
TWO_POW22 = 1 << 22
R820T_I2C_ADDR = 0x34
R828D_I2C_ADDR = 0x74
R82XX_CHECK_VAL = 0x69

# librtlsdr: fir_default (16 deger: 8x int8 + 8x int12)
FIR_DEFAULT = [-54, -36, -41, -40, -32, -14, 14, 53,
               101, 156, 215, 273, 327, 372, 404, 421]

# tuner_r82xx.c: r82xx_init_array (reg 0x05..0x1f, 27 bayt)
INIT_ARRAY = [
    0x83, 0x30, 0x75, 0xc0, 0x40, 0xd6, 0x6c, 0xf5, 0x63, 0x75, 0x68,
    0x6c, 0x83, 0x80, 0x00, 0x0f, 0x00, 0xc0, 0x30, 0x48, 0xcc, 0x60,
    0x00, 0x54, 0xae, 0x4a, 0xc0,
]

# tuner_r82xx.c: freq_ranges — (startMHz, open_d, rf_mux_ploy, tf_c, cap20p, cap10p, cap0p)
FREQ_RANGES = [
    (0,   0x08, 0x02, 0xdf, 2, 1, 0),
    (50,  0x08, 0x02, 0xbe, 2, 1, 0),
    (55,  0x08, 0x02, 0x8b, 2, 1, 0),
    (60,  0x08, 0x02, 0x7b, 2, 1, 0),
    (65,  0x08, 0x02, 0x69, 2, 1, 0),
    (70,  0x08, 0x02, 0x58, 2, 1, 0),
    (75,  0x00, 0x02, 0x44, 2, 1, 0),
    (80,  0x00, 0x02, 0x44, 2, 1, 0),
    (90,  0x00, 0x02, 0x34, 1, 1, 0),
    (100, 0x00, 0x02, 0x34, 1, 1, 0),
    (110, 0x00, 0x02, 0x24, 1, 1, 0),
    (120, 0x00, 0x02, 0x24, 1, 1, 0),
    (140, 0x00, 0x02, 0x14, 1, 1, 0),
    (180, 0x00, 0x02, 0x13, 0, 0, 0),
    (220, 0x00, 0x02, 0x13, 0, 0, 0),
    (250, 0x00, 0x02, 0x11, 0, 0, 0),
    (280, 0x00, 0x02, 0x00, 0, 0, 0),
    (310, 0x00, 0x41, 0x00, 0, 0, 0),
    (450, 0x00, 0x41, 0x00, 0, 0, 0),
    (588, 0x00, 0x40, 0x00, 0, 0, 0),
    (650, 0x00, 0x40, 0x00, 0, 0, 0),
]

LNA_GAIN_STEPS = [0, 9, 13, 40, 38, 13, 31, 22, 26, 31, 26, 14, 19, 5, 35, 13]
MIXER_GAIN_STEPS = [0, 5, 10, 10, 19, 9, 10, 25, 17, 10, 8, 16, 13, 6, 3, -8]
IF_LP_BW_TABLE = [1700000, 1600000, 1550000, 1450000, 1200000,
                  900000, 700000, 550000, 450000, 350000]
FILT_HP_BW1 = 350000
FILT_HP_BW2 = 380000


def bitrev8(b: int) -> int:
    """r82xx_bitrev: tek baytin bitlerini ters cevir."""
    lut = [0x0, 0x8, 0x4, 0xC, 0x2, 0xA, 0x6, 0xE, 0x1, 0x9, 0x5, 0xD, 0x3, 0xB, 0x7, 0xF]
    b &= 0xFF
    return (lut[b & 0xF] << 4) | lut[(b >> 4) & 0xF]


def valid_sample_rate(rate: int) -> bool:
    """librtlsdr kuralı: 225001..300000 ve 900001..3200000 gecerli."""
    if rate <= 225000 or rate > 3200000:
        return False
    if 300000 < rate <= 900000:
        return False
    return True


def rsamp_ratio(xtal: int, rate: int) -> tuple[int, float]:
    """
    rtlsdr_set_sample_rate hesabi:
      rsamp_ratio = (xtal * 2^22) / rate, alt 2 bit sifirlanir
      real_rsamp  = rsamp | ((rsamp & 0x08000000) << 1)   (bit 27 tasinmasi)
      real_rate   = (xtal * 2^22) / real_rsamp
    Donus: (rsamp_ratio, real_rate)
    """
    ratio = ((xtal * TWO_POW22) // rate) & 0x0FFFFFFC
    real_ratio = ratio | ((ratio & 0x08000000) << 1)
    real_rate = (xtal * TWO_POW22) / real_ratio
    return ratio, real_rate


def pll_values(freq_hz: int, xtal_hz: int, vco_fine_tune: int,
               vco_power_ref: int = 2) -> dict:
    """
    r82xx_set_pll hesap kismi (register yazmalari haric):
    divider arama + nint/ni/si + sigma-delta (SDM) dongusu.
    vco_fine_tune: tuner reg 0x00 okumasindan (data[4] & 0x30) >> 4.
    Blog V4/R828D icin vco_power_ref=1, digerlerinde 2.
    """
    vco_min, vco_max = 1770000, 1770000 * 2  # kHz
    freq_khz = (freq_hz + 500) // 1000
    pll_ref_khz = (xtal_hz + 500) // 1000

    mix_div = 2
    div_num = 0
    while mix_div <= 64:
        if vco_min <= freq_khz * mix_div < vco_max:
            div_buf = mix_div
            while div_buf > 2:
                div_buf >>= 1
                div_num += 1
            break
        mix_div <<= 1

    if vco_fine_tune > vco_power_ref:
        div_num -= 1
    elif vco_fine_tune < vco_power_ref:
        div_num += 1

    vco_freq = freq_hz * mix_div
    nint = vco_freq // (2 * xtal_hz)
    vco_fra = (vco_freq - 2 * xtal_hz * nint) // 1000  # kHz

    ni = (nint - 13) // 4
    si = nint - 4 * ni - 13

    n_sdm = 2
    sdm = 0
    fra = vco_fra
    while fra > 1:
        if fra > (2 * pll_ref_khz // n_sdm):
            sdm += 32768 // (n_sdm // 2)
            fra -= 2 * pll_ref_khz // n_sdm
            if n_sdm >= 0x8000:
                break
        n_sdm <<= 1

    return {"mix_div": mix_div, "div_num": div_num, "nint": nint,
            "ni": ni, "si": si, "sdm": sdm, "vco_fra_khz": vco_fra}


def find_range(freq_hz: int) -> tuple:
    """r82xx_set_mux: lo_freq'un MHz bolumune gore uygun freq_range satiri."""
    f_mhz = freq_hz // 1000000
    idx = 0
    for i in range(len(FREQ_RANGES) - 1):
        if f_mhz < FREQ_RANGES[i + 1][0]:
            idx = i
            break
    else:
        idx = len(FREQ_RANGES) - 1
    return FREQ_RANGES[idx]


def bandwidth_plan(bw: int) -> tuple[int, int, int]:
    """
    r82xx_set_bandwidth hesap kismi -> (reg_0a, reg_0b, int_freq).
    reg_0b'nin 0x10 biti (kalibrasyon sonuc kodu) burada 0 kabul edilir;
    gercek surucu fil_cal_code'u ekler.
    """
    orig_bw = bw
    if bw > 7000000:
        return 0x10, 0x0b, 4570000
    if bw > 6000000:
        return 0x10, 0x2a, 4570000
    if bw > IF_LP_BW_TABLE[0] + FILT_HP_BW1 + FILT_HP_BW2:
        return 0x10, 0x6b, 3570000

    reg_0a = 0x00
    reg_0b = 0x80
    int_freq = 2300000
    real_bw = 0

    if bw > IF_LP_BW_TABLE[0] + FILT_HP_BW1:
        bw -= FILT_HP_BW2
        int_freq += FILT_HP_BW2
        real_bw += FILT_HP_BW2
    else:
        reg_0b |= 0x20

    if bw > IF_LP_BW_TABLE[0]:
        bw -= FILT_HP_BW1
        int_freq += FILT_HP_BW1
        real_bw += FILT_HP_BW1
    else:
        reg_0b |= 0x40

    i = 0
    while i < len(IF_LP_BW_TABLE):
        if bw > IF_LP_BW_TABLE[i]:
            break
        i += 1
    i -= 1
    reg_0b |= (15 - i)
    real_bw += IF_LP_BW_TABLE[i]
    int_freq -= real_bw // 2
    _ = orig_bw
    return reg_0a, reg_0b, int_freq


def gain_table() -> list[int]:
    """
    rtlsdr_get_tuner_gains (R820T): LNA ve mixer adimlarinin carpisik
    toplamlari (onda biri dB). Ham liste son adimda azalabildigi icin
    (mixer son adim -8) kullanilabilir liste icin usable_gains() kullan.
    """
    gains = [0]
    total = 0
    lna_i = mixer_i = 0
    for _ in range(15):
        lna_i += 1
        total += LNA_GAIN_STEPS[lna_i]
        gains.append(total)
        mixer_i += 1
        total += MIXER_GAIN_STEPS[mixer_i]
        gains.append(total)
    return gains


def usable_gains() -> list[int]:
    """Sikstrict artan (kullanicinin sececegi) kazanc listesi."""
    out = []
    for g in gain_table():
        if not out or g > out[-1]:
            out.append(g)
    return out


def nearest_gain(tenths: int) -> int:
    """Istenen kazanca en yakin kullanilabilir deger."""
    return min(usable_gains(), key=lambda g: (abs(g - tenths), g))


def set_gain_indices(tenths: int) -> tuple[int, int, int]:
    """r82xx_set_gain(manual) yuruyusu -> (lna_index, mixer_index, total)."""
    total = 0
    lna_i = mixer_i = 0
    for _ in range(15):
        if total >= tenths:
            break
        lna_i += 1
        total += LNA_GAIN_STEPS[lna_i]
        if total >= tenths:
            break
        mixer_i += 1
        total += MIXER_GAIN_STEPS[mixer_i]
    return lna_i, mixer_i, total


def pack_fir(fir: list[int]) -> bytes:
    """
    rtlsdr_set_fir paketleme: ilk 8 katsayi int8, son 8 katsayi int12
    (toplam 20 bayt; demod reg 0x1c'den baslayarak yazilir).
    """
    out = bytearray(20)
    for i in range(8):
        v = fir[i]
        if v < -128 or v > 127:
            raise ValueError("int8 katsayi araligi disi")
        out[i] = v & 0xFF
    for i in range(0, 8, 2):
        v0, v1 = fir[8 + i], fir[8 + i + 1]
        if not (-2048 <= v0 <= 2047 and -2048 <= v1 <= 2047):
            raise ValueError("int12 katsayi araligi disi")
        out[8 + (i * 3) // 2] = (v0 >> 4) & 0xFF
        out[8 + (i * 3) // 2 + 1] = ((v0 << 4) | ((v1 >> 8) & 0x0F)) & 0xFF
        out[8 + (i * 3) // 2 + 2] = v1 & 0xFF
    return bytes(out)
