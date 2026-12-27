# GenUydu Özel Altyapısı — GenDL Dili + GenLP Protokolü + FM

Bu doküman, sistemin kendine özel katmanlarını anlatır. Amaç: başka hazır
teknolojiye bağımlı olmadan, internetsiz, tek tabletle çalışan bir düzen.

## 1) GenDL — Kendi Tanımlama Dilimiz

Uyduları, frekansları ve kanalları düz metin scriptle tanımlarsınız;
uygulama bunu okuyup cihazın iç veritabanına işler (tekrar çalıştırmada
çoğaltmaz).

```text
# Yorum satırı
uydu "Türksat 42E" konum 42E diseqc 1 {
  transponder 11794 V 30000 FEC 3/4 "TRT HD Paketi" {
    kanal "TRT 1 HD" favori
    kanal "TRT Spor HD"
  }
  transponder 12207 H 27500 FEC 3/4 "ATV" {
    kanal "ATV HD"
  }
}
kaynak satip 192.168.1.50 554
```

Kurallar:
- `uydu "<ad>" konum <42E|7E|19.2E...> [diseqc <1-4>] {` — uydu bloğu açar.
- `transponder <MHz> <V|H> <sembol> FEC <3/4|5/6|AUTO...> ["ad"] [{]` — frekans.
- `kanal "<ad>" [favori]` — transponder bloğu içinde kanal.
- `kaynak satip <ip> [port]` — SAT>IP sunucu adresini de scriptle kaydedin.
- `}` — bloğu kapatır. `#` ile başlayan satır yorumdur.

Kullanım: Tablette **Ayarlar → GenDL Scripti Yükle** ile dosyayı seçin.
Hazır örnek: `samples/ornek.genuz`. Ayrıştırıcı hem Kotlin'de
(`domain/GenDlParser.kt`) hem Python'da (`tools/gendl.py`) birebir var;
testler: `tools/test_genuz.py`, `GenUzTest.kt`.

## 2) GenLP — Kendi Yerel Protokolümüz (tablet ↔ TV)

Hazır medya protokollerinin (RTSP/HLS) katman yükü olmadan, LAN üzerinde
hafif ve hızlı bir binary protokol:

```
+--------+---------+--------+------------+----------------+----------+---------+
| "GU"   | versiyon| tip    | payloadBoy | sira (seq)     | payload  | CRC16   |
| 2 bayt | 1 bayt  | 1 bayt | u32 BE     | u32 BE         | değişken | 2 bayt  |
+--------+---------+--------+------------+----------------+----------+---------+
CRC: CRC16-CCITT (poly 0x1021, init 0xFFFF), başlık+payload üzerinden.
```

Mesaj tipleri: `1 HELLO`, `2 HELLO_ACK`, `3 CHANNEL_LIST_REQ`,
`4 CHANNEL_LIST` (JSON), `5 STREAM_OPEN` (kanal no),
`6 STREAM_DATA` (kanal no + TS), `7 STREAM_END`, `8 ERROR`,
`9 PLAY_URL` (SAT>IP adresi — TV oynatıcısı açar).

Kullanım: Tablette **Ayarlar → GenLP Sunucusu (TCP 9090)**. TV tarafı
istemcisi (örnek mantık: `tools/genlp.py`) bu porta bağlanır. Aynı işi
tarayıcı üzerinden yapan HTTP sunucusu da vardır (LocalTvServer, 8080).

## 3) FM Radyo — Kulaklık Anteniyle, Cihazsız ve İnternetsiz

Telefon/tabletlerin bazılarında FM alıcı çipi bulunur; kulaklık kablosu
anten görevi görür. **Ayarlar → FM Radyo (Kulaklık Anteniyle)** desteği
denetler ve cihazın FM uygulamasını açar. İnternet gerekmez, başka cihaz
gerekmez — kulaklık yeterli.

**Sınır (önemli):** FM yalnızca 88–108 MHz radyo yayınını alır. Uydu TV
(11 GHz, DVB-S2) FM ile alınamaz; kulaklık jakının o banda erişimi yoktur.
İkisi farklı dünyadır — bu sistemde FM radyo içindir, uydu zinciri ayrıdır.

## 4) Sistemin tamamı (tek tablet bakışı)

```
┌──────────────────────── TABLET ───────────────────────┐
│ GenDL scriptleri · SQLite kanal listesi · Tarama       │
│ SAT>IP istemcisi · USB tuner · SDR spektrum bulucu     │
│ LocalTvServer (HTTP 8080) · GenLP sunucu (TCP 9090)    │
│ FM (varsa)                                             │
└──────────────┬──────────────────────┬──────────────────┘
        tek Ethernet/Wi-Fi        kulaklık (FM anteni)
               ▼                      ▼
              TV                    FM yayınları
```

- Başka kutu yok: tablet beyni + TV ekranı.
- İnternet yok: her şey LAN'da ve cihazda.
- Sinyal tarafı dürüstlüğü: uydu görüntüsü için SAT>IP/USB tuner (gerçek
  donanım) gerekir; SDR bulucu frekansları keşfeder. Bkz. `TEK-KABLO-SDR.md`.
