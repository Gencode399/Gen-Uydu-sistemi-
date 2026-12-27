#!/usr/bin/env python3
"""
MPEG-TS PSI/SI ayristirici (PAT / PMT / SDT / EIT).

Bu modul, Android uygulamasindaki domain/TsParser.kt'nin birebir Python
karsiligidir. Uydu tuner'indan (USB DVB-S2 / SAT>IP) gelen 188 baytlik
MPEG-TS paketlerini dinler; PAT -> PMT eslemesini, SDT'den kanal
isimlerini/saglayicilari ve EIT'ten "su an yayinda" bilgisini cikarir.

Calisma mantigi (uydu alicilarinin kanal taramasinin kalbi):
  PID 0x0000 (PAT) : hangi programin hangi PMT PID'inde oldugunu soyler
  PMT PID'leri    : her kanal icin ses/goruntu PID'lerini soyler
  PID 0x0011 (SDT) : kanal isimleri + yayinci adi
  PID 0x0012 (EIT) : su an/sonraki program bilgisi (EPG)
"""

VIDEO_TYPES = {0x01, 0x02, 0x10, 0x1B, 0x24, 0x42}
AUDIO_TYPES = {0x03, 0x04, 0x06, 0x0F, 0x11, 0x81, 0x84, 0x87}


def dvb_string(data: bytes) -> str:
    """DVB metin kodlamasini coz (0x05=UTF-8 uzunluklu, 0x10=UCS-2 uzunluklu,
    digerleri ISO-8859 ailesi -> latin-1 olarak cozumleme pratikte yeterlidir)."""
    if not data:
        return ""
    b0 = data[0]
    if b0 == 0x05 and len(data) >= 2:
        n = data[1]
        return data[2:2 + n].decode("utf-8", "replace")
    if b0 == 0x10 and len(data) >= 2:
        n = data[1]
        return data[2:2 + n * 2].decode("utf-16-be", "replace")
    # 0x01..0x1F kod sayfa secicileri: sonraki bayt kalabilir, pratikte atla
    if 0x01 <= b0 <= 0x1F and len(data) > 2:
        return data[1:].decode("latin-1", "replace").strip("\x00").strip()
    return data.decode("latin-1", "replace").strip("\x00").strip()


class Service:
    def __init__(self, service_id):
        self.service_id = service_id
        self.name = ""
        self.provider = ""
        self.service_type = 1
        self.pmt_pid = -1
        self.video_pid = -1
        self.audio_pid = -1
        self.now_event = ""
        self.next_event = ""

    def as_dict(self):
        return {
            "service_id": self.service_id, "name": self.name,
            "provider": self.provider, "service_type": self.service_type,
            "pmt_pid": self.pmt_pid, "video_pid": self.video_pid,
            "audio_pid": self.audio_pid, "now_event": self.now_event,
            "next_event": self.next_event,
        }


class TsParser:
    """Akis halinde beslenen, senkron kaybi varsa kendini toparlayan parser."""

    def __init__(self):
        self._buf = bytearray()
        self._sections = {}          # pid -> bytearray (bolum birlestirme)
        self.services = {}           # service_id -> Service
        self._pmt_pid_to_service = {}  # pmt pid -> service_id
        self.nit_pid = -1
        self.transport_stream_id = -1

    # ------------------------------------------------------------- public
    def feed(self, data: bytes):
        self._buf += data
        while True:
            idx = self._buf.find(b"\x47")
            if idx < 0:
                self._buf.clear()
                return
            if idx > 0:
                del self._buf[:idx]
            if len(self._buf) < 188:
                return
            # senkronu dogrula: sonraki paketin basi da 0x47 olmali ya da elimizde az veri var
            if len(self._buf) >= 188 + 188 and self._buf[188] != 0x47:
                # yanlis hizalama: bir sonraki 0x47'yi ara
                nxt = self._buf.find(b"\x47", 1)
                if nxt < 0:
                    self._buf.clear()
                    return
                del self._buf[:nxt]
                continue
            packet = bytes(self._buf[:188])
            del self._buf[:188]
            self._handle_packet(packet)

    def channel_list(self):
        out = [s for s in self.services.values() if s.pmt_pid >= 0]
        out.sort(key=lambda s: s.service_id)
        return out

    # ------------------------------------------------------------- packet
    def _handle_packet(self, pkt: bytes):
        b1, b2, b3 = pkt[1], pkt[2], pkt[3]
        pusi = (b1 >> 6) & 1
        pid = ((b1 & 0x1F) << 8) | b2
        afc = (b3 >> 4) & 0x3
        if afc == 0 or afc == 2:
            return  # yalniz adaptation field ya da rezerv
        off = 4
        if afc == 3:
            off += 1 + pkt[4]
            if off >= 188:
                return
        payload = pkt[off:]
        if pid != 0 and pid != 0x11 and pid != 0x12 and pid not in self._pmt_pid_to_service:
            return
        if pusi:
            pointer = payload[0]
            prev = self._sections.pop(pid, None)
            if prev:
                self._parse_section(pid, bytes(prev) + payload[1:1 + pointer])
            self._sections[pid] = bytearray(payload[1 + pointer:])
            self._try_parse(pid)
        else:
            buf = self._sections.get(pid)
            if buf is None:
                return
            buf += payload
            self._try_parse(pid)

    def _try_parse(self, pid):
        buf = self._sections.get(pid)
        if buf is None or len(buf) < 3:
            return
        seclen = ((buf[1] & 0x0F) << 8) | buf[2]
        total = 3 + seclen
        if len(buf) >= total:
            self._parse_section(pid, bytes(buf[:total]))
            del buf[:total]
            if buf:
                self._try_parse(pid)

    # ------------------------------------------------------------- sections
    def _parse_section(self, pid, s: bytes):
        if len(s) < 3:
            return
        tid = s[0]
        if pid == 0 and tid == 0x00:
            self._parse_pat(s)
        elif pid == 0x11 and tid in (0x42, 0x46, 0x4A):
            self._parse_sdt(s)
        elif pid == 0x12 and tid in (0x4E, 0x4F):
            self._parse_eit(s)
        elif pid in self._pmt_pid_to_service and tid == 0x02:
            self._parse_pmt(s)

    def _service(self, sid):
        s = self.services.get(sid)
        if s is None:
            s = Service(sid)
            self.services[sid] = s
        return s

    def _parse_pat(self, s: bytes):
        if len(s) < 12:
            return
        self.transport_stream_id = (s[3] << 8) | s[4]
        seclen = ((s[1] & 0x0F) << 8) | s[2]
        end = min(len(s), 3 + seclen - 4)  # son 4 bayt CRC
        i = 8
        while i + 4 <= end:
            program = (s[i] << 8) | s[i + 1]
            pid = ((s[i + 2] & 0x1F) << 8) | s[i + 3]
            if program == 0:
                self.nit_pid = pid
            else:
                svc = self._service(program)
                svc.pmt_pid = pid
                self._pmt_pid_to_service[pid] = program
            i += 4

    def _parse_pmt(self, s: bytes):
        if len(s) < 12:
            return
        sid = (s[3] << 8) | s[4]
        svc = self._service(sid)
        seclen = ((s[1] & 0x0F) << 8) | s[2]
        end = min(len(s), 3 + seclen - 4)
        program_info_len = ((s[10] & 0x0F) << 8) | s[11]
        i = 12 + program_info_len
        while i + 5 <= end:
            stype = s[i]
            epid = ((s[i + 1] & 0x1F) << 8) | s[i + 2]
            es_info_len = ((s[i + 3] & 0x0F) << 8) | s[i + 4]
            if stype in VIDEO_TYPES and svc.video_pid < 0:
                svc.video_pid = epid
            elif stype in AUDIO_TYPES and svc.audio_pid < 0:
                svc.audio_pid = epid
            i += 5 + es_info_len

    def _parse_sdt(self, s: bytes):
        if len(s) < 11:
            return
        seclen = ((s[1] & 0x0F) << 8) | s[2]
        end = min(len(s), 3 + seclen - 4)
        i = 11
        while i + 5 <= end:
            sid = (s[i] << 8) | s[i + 1]
            desc_len = ((s[i + 3] & 0x0F) << 8) | s[i + 4]
            dstart = i + 5
            dend = min(end, dstart + desc_len)
            svc = self._service(sid)
            j = dstart
            while j + 2 <= dend:
                tag = s[j]
                ln = s[j + 1]
                body = s[j + 2:j + 2 + ln]
                if tag == 0x48 and len(body) >= 2:  # service descriptor
                    svc.service_type = body[0]
                    plen = body[1]
                    svc.provider = dvb_string(body[2:2 + plen])
                    rest = body[2 + plen:]
                    if rest:
                        nlen = rest[0]
                        svc.name = dvb_string(rest[1:1 + nlen])
                j += 2 + ln
            i = dstart + desc_len

    def _parse_eit(self, s: bytes):
        if len(s) < 14:
            return
        sid = (s[3] << 8) | s[4]
        seclen = ((s[1] & 0x0F) << 8) | s[2]
        end = min(len(s), 3 + seclen - 4)
        is_next = (s[5] & 0x01) == 0  # current_next_flag: 1=guncel (now), 0=next
        # not: section yapisi: tid(1) bayraklar(2) service_id(2) ver(1) sec(1) last(1)
        #      tsid(2) onid(2) seg_last(1) last_tid(1) -> olaylar 14'ten baslar
        i = 14
        while i + 12 <= end:
            running = (s[i + 10] >> 5) & 0x7
            desc_len = ((s[i + 10] & 0x0F) << 8) | s[i + 11]
            dstart = i + 12
            dend = min(end, dstart + desc_len)
            event_name = ""
            j = dstart
            while j + 2 <= dend:
                tag = s[j]
                ln = s[j + 1]
                body = s[j + 2:j + 2 + ln]
                if tag == 0x4D and len(body) >= 5:  # short event descriptor
                    nlen = body[3]
                    event_name = dvb_string(body[4:4 + nlen])
                j += 2 + ln
            if event_name:
                svc = self._service(sid)
                if is_next:
                    if not svc.next_event:
                        svc.next_event = event_name
                else:
                    if not svc.now_event:
                        svc.now_event = event_name
            i = dstart + desc_len
