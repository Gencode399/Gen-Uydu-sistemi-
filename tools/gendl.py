#!/usr/bin/env python3
"""
GenDL — Gen Uydu Tanimlama Dili.

Uydulari, frekanslari ve kanallari duzyazi script ile tanimlama dili.
Ornek (samples/ornek.genuz):

    # yorum satiri
    uydu "Turksat 42E" konum 42E diseqc 1 {
      transponder 11794 V 30000 FEC 3/4 "TRT HD Paketi" {
        kanal "TRT 1 HD"
        kanal "TRT Spor HD" favori
      }
      transponder 12207 H 27500 FEC 3/4 "ATV"
    }
    kaynak satip 192.168.1.50 554

Gramer (satir tabanli, kaseli bloklar):
  uydu "<ad>" konum <konum> [diseqc <n>] "{"        -> uydu blogu ac
  transponder <MHz> <V|H> <Sembol> FEC <x/y|AUTO> ["<ad>"] ["{"]  -> frekans
  kanal "<ad>" [favori]                             -> kanal (transponder icinde)
  kaynak satip <ip> [port]                          -> SAT>IP sunucu onerisi
  "}"                                               -> blog kapat

Bu modul Android'deki domain/GenDlParser.kt'nin birebir karsiligidir.
"""
import re


class GenDlError(Exception):
    def __init__(self, line_no, message):
        super().__init__(f"satir {line_no}: {message}")
        self.line_no = line_no
        self.message = message


class GdlChannel:
    def __init__(self, name, favorite=False):
        self.name = name
        self.favorite = favorite


class GdlTransponder:
    def __init__(self, freq_mhz, pol, sr, fec, name):
        self.freq_mhz = freq_mhz
        self.pol = pol
        self.sr = sr
        self.fec = fec
        self.name = name
        self.channels = []


class GdlSatellite:
    def __init__(self, name, position, diseqc=0):
        self.name = name
        self.position = position
        self.diseqc = diseqc
        self.transponders = []


class GenDlScript:
    def __init__(self):
        self.satellites = []
        self.satip_host = ""
        self.satip_port = 554


_STR = r'"((?:[^"\\]|\\.)*)"'


def _unquote(s):
    return s.replace('\\"', '"').replace("\\\\", "\\")


def parse(text: str) -> GenDlScript:
    script = GenDlScript()
    current_sat = None
    current_tp = None
    lines = text.splitlines()
    for idx, raw in enumerate(lines, start=1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        if line == "}":
            if current_tp is not None:
                current_tp = None
            elif current_sat is not None:
                current_sat = None
            else:
                raise GenDlError(idx, "beklenmeyen '}'")
            continue
        if line.startswith("uydu "):
            m = re.match(rf'uydu\s+{_STR}\s+konum\s+(\S+)(?:\s+diseqc\s+(\d+))?\s*(.*)$', line)
            if not m:
                raise GenDlError(idx, 'bicim: uydu "Ad" konum 42E [diseqc 1] {')
            current_sat = GdlSatellite(_unquote(m.group(1)), m.group(2),
                                       int(m.group(3)) if m.group(3) else 0)
            script.satellites.append(current_sat)
            current_tp = None
            continue
        if line.startswith("transponder "):
            if current_sat is None:
                raise GenDlError(idx, "transponder uydu blogu icinde olmali")
            m = re.match(rf'transponder\s+(\d+)\s+([VH])\s+(\d+)(?:\s+FEC\s+(\S+))?(?:\s+{_STR})?\s*(.*)$', line)
            if not m:
                raise GenDlError(idx, "bicim: transponder 11794 V 30000 FEC 3/4 \"Ad\"")
            fec = m.group(4) or "AUTO"
            if fec != "AUTO" and not re.fullmatch(r"\d+/\d+", fec):
                raise GenDlError(idx, f"gecersiz FEC: {fec} (orn. 3/4 veya AUTO)")
            tp = GdlTransponder(int(m.group(1)), m.group(2), int(m.group(3)), fec,
                                _unquote(m.group(5)) if m.group(5) else "")
            current_sat.transponders.append(tp)
            current_tp = tp if m.group(6).strip() == "{" else None
            continue
        if line.startswith("kanal "):
            if current_tp is None:
                raise GenDlError(idx, "kanal transponder blogu icinde olmali")
            m = re.match(rf'kanal\s+{_STR}\s*(favori)?\s*$', line)
            if not m:
                raise GenDlError(idx, 'bicim: kanal "Ad" [favori]')
            current_tp.channels.append(GdlChannel(_unquote(m.group(1)), bool(m.group(2))))
            continue
        if line.startswith("kaynak satip"):
            m = re.match(r"kaynak\s+satip\s+(\S+)(?:\s+(\d+))?\s*$", line)
            if not m:
                raise GenDlError(idx, "bicim: kaynak satip <ip> [port]")
            script.satip_host = m.group(1)
            script.satip_port = int(m.group(2)) if m.group(2) else 554
            continue
        raise GenDlError(idx, f"bilinmeyen satir: {line[:40]}")
    if current_sat is not None:
        raise GenDlError(len(lines), "kapatilmamis uydu blogu ('}' eksik)")
    return script
