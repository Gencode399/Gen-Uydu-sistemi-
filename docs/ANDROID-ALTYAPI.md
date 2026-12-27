# Android Altyapı Rehberi (v4) — Baştan Sona Kendi Sistemimiz

Bu belge, projenin arkasındaki **kanıtlanmış internet teknolojilerinin** Android'e
taşınma haritasıdır: her parça hangi açık kaynaktan/spec'ten alındı, Android'de
nasıl çalışır, cihazda ne gerekir. Kod referansları dosyalarıyla verilmiştir.

## Mimarinin özeti

```
                    ┌── SAT>IP sunucusu (minisatip, PC'de DVB-S2 kartı) ── LAN/RTSP ──┐
                    │                                                                │
Çanak + LNB ── IF ──┼── USB RTL-SDR (canlı spektrum taraması, sinyal bulma)          ├── Android tablet
(950–2150 MHz)      │                                                                │   (bu uygulama)
                    ├── USB DVB-S2 tuner (demodülasyon + TS) ────────────────────────┤
                    └── TS / IQ dosyası (çevrimdışı çalışma) ────────────────────────┘
                                                                 │
   Tablet (tek kablo, LAN) ── HTTP 8080 (M3U/TS) ──► TV tarayıcı│
                            ── GenLP TCP 9090 (kendi protokolümüz) ──► TV uygulaması
                            ── Android TV ana ekranı kartları (TvProvider) ──► Google TV
```

Fizik sınırı (değişmez): tabletin kulaklık jakı/FM çipi 11 GHz Ku-bandını
alamaz. Uydu sinyali her zaman çanak+LNB'den **IF** (ara frekans, 950–2150 MHz)
olarak gelir; uygulama bu IF'i iki yoldan işler: (1) spektrumunu tarayıp
taşıyıcıları bulur, (2) demodüle TS akışını oynatır.

---

## Yol A — SAT>IP istemcisi (EN 50585) + minisatip sunucusu

**Kaynak:** SAT>IP şartnamesi v1.2.2 (EN 50585); sunucu: `catalinii/minisatip`
(multithread, Linux DVB-S/S2/T/T2/C kartları). Kod: `domain/SatIp.kt`,
`domain/LanDiscovery.kt` (SSDP + RTSP probe).

### URL parametreleri (düzeltildi)
Uygulamanın eski sürümü `freq` ve `sr` değerlerini 1000 ile çarpıyordu
(kHz / S/s). Şartname ve minisatip kaynağı gösteriyor ki doğru biçim:

| Parametre | Biçim | Örnek |
|---|---|---|
| `src` | tuner/fallback numarası | `1` |
| `freq` | **MHz** (ondalıklı olabilir) | `11794` |
| `pol` | `v` / `h` | `v` |
| `ro` | roll-off | `0.35` |
| `msys` | `dvbs2` vb. | `dvbs2` |
| `sr` | **tam kSym/s** (ondalıklı SR 400 hatası verir) | `30000` |
| `fec` | sıkıştırılmış kod | `34` (=3/4), `56`, `23`, `auto` |
| `pids` | `all` veya CSV | `all` |

`mtype` (qpsk/8psk) gönderilmiyor; sunucu varsayılanını kullanır.

### minisatip kurulumu (PC/Raspberry Pi, ev ağı)
```bash
# kaynak derleme (Linux DVB API 5 gerekir)
git clone https://github.com/catalinii/minisatip && cd minisatip
make
sudo make install        # /opt/minisatip/minisatip
sudo ./minisatip -f      # ön planda deneme; durum sayfası http://IP:8080

# systemd servisi (otomatik başlatma)
sudo tee /etc/systemd/system/minisatip.service >/dev/null <<'EOF'
[Unit]
Description=Minisatip SAT>IP server
After=network.target
[Service]
ExecStart=/opt/minisatip/minisatip
Restart=always
[Install]
WantedBy=multi-user.target
EOF
sudo systemctl daemon-reload && sudo systemctl enable --now minisatip
```
Kapılar: **554** RTSP, **8875** HTTP, **1900/udp** SSDP (keşif).
Docker: `docker run --device=/dev/dvb -p 554:554 -p 8875:8875 -p 1900:1900/udp linuxserver/minisatip`
Uygulamada: Ayarlar → SAT>IP host/port veya "Ağda SAT>IP Sunucusu Bul".

---

## Yol B — USB RTL-SDR canlı spektrum (librtlsdr'nin Android taşıması)

**Kaynak:** `rtlsdrblog/rtl-sdr-blog` (librtlsdr.c + tuner_r82xx.c).
Kod: `usb/RtlSdrDriver.kt` (sürücü), `domain/SdrLiveScanner.kt` (tarama),
`tools/rtl2832u.py` (aynı hesapların testli Python prototipi, 30/30 test).

### Donanım bağlantısı
Çanak → LNB (13/18 V besleme gerekir!) → koaksiyal → RTL-SDR USB çubuğu → OTG → tablet.
- LNB beslemesi: çoğu RTL-SDR çubuğunda bias-tee yoktur; **ayrı bir LNB güç
  enjektörü** (inline power injector) veya bias-tee'li çubuk (örn. RTL-SDR Blog V4) gerekir.
- Universal LNB LO: düşük bant 9.75 GHz, yüksek bant 10.6 GHz. Uygulama
  varsayılanı: IF 950–2150 MHz taranır, RF = 10.6 GHz + IF ile kaydedilir.

### Android USB Host izin akışı
```kotlin
UsbTunerManager.requestPermission(context, device) { granted ->
    // Uygulama bir BroadcastReceiver kaydeder (API 33+ için RECEIVER_NOT_EXPORTED),
    // UsbManager.requestPermission(...) çağırır, sistem izin penceresi açar.
}
val driver = RtlSdrDriver.open(context, device)   // endpoint bul + openDevice + claimInterface
driver.open()                                      // baseband + tuner init
driver.captureIq(centerHz, 2_400_000, gainTenths, 350) { iqChunk -> ... }
```
`UsbDeviceConnection.controlTransfer` ile librtlsdr'nin birebir protokolü:
- İstek tipi: OUT `0x40`, IN `0xC0`; request `0`; timeout 300 ms.
- Yazma: `index = (block<<8)|0x10`, `value = register`; okuma: `index = block<<8`.
- Demod: `index = page`, `value = (addr<<8)|0x20`.
- I2C (tuner 0x34): blok 6, ilk bayt register adresi; okuma baytları **bit-tersine** çevrilir.

### Tuner (R820T/R828D) taşınan parçalar
`r82xx_init_array` (27 bayt golge register), `set_tv_standard` + **filtre
kalibrasyonu**, `sysfreq_sel` (Blog hack'i `div_buf_cur=0xa0` dahil),
`set_mux` (21 satırlık frekans aralığı tablosu), `set_pll` (bölen arama +
SDM döngüsü + kilit kontrolü), `set_bandwidth` (IF planı), `set_gain`
(LNA/mixer kazanç adımları; 0..49.6 dB). Örnekleme hızı kuralı: geçerli
hızlar 225001–300000 ve 900001–3200000 Hz; bölen `(xtal·2²²)/rate` (C'de
`TWO_POW` double'dur; karşılığı long aritmetiğiyle birebir sonuç verir).

Bilinen basitleştirmeler (bilerek):
- Blog V4'ün 28.8 MHz upconverter'ı ve HF giriş anahtarı modellenmedi; çubuk
  ham haliyle kullanılır (IF bandı 950 MHz üstü olduğu için sorun değil).
- R828D'nin 345 MHz giriş anahtarı yok; R820T yolu kullanılır.

### Tarama akışı (`SdrLiveScanner`)
`captureIq` her adımda 350 ms IQ toplar → `SdrSpectrumScanner` (Welch PSD +
FFT, `domain/Fft.kt`) taşıyıcıları bulur → RF'ye çevrilir → yinelenenler
atılır → `UyduDb.insertTransponder`. Bulunan frekanslar sonra **SAT>IP/USB
taramasıyla** çözülür; SDR yolu tek başına DVB-S2 demodülasyonu yapmaz.

---

## Yol C — USB DVB-S2 tuner · Yol D — Dosya kaynakları

- **USB tuner:** `usb/UsbTuner.kt` — bulk-in TS akışı Media3 `QueueDataSource`
  ile oynatılır; tarama `ScanEngine.scanUsb` TsParser'a besler.
- **TS dosyası:** `tools/tsparser.py` = `domain/TsParser.kt` (PAT/PMT/SDT/EIT).
- **IQ dosyası:** `tools/iqscan.py` = `domain/SdrSpectrumScanner.kt`.

---

## TV'ye gidiş yolları

1. **Tek kablo HTTP (8080):** `server/LocalTvServer.kt` — TV tarayıcısından
   `http://<tablet-ip>:8080/kanallar.m3u8` açılır; her kanal TS akışıdır.
2. **GenLP (TCP 9090):** kendi protokolümüz; bkz. `docs/GENUZ-ALTYAPI.md`.
3. **Android TV ana ekranı (v4):** `tv/TvHomePublisher.kt` —
   - `androidx.tvprovider:tvprovider:1.0.0`, izin `WRITE_EPG_DATA`.
   - `TYPE_PREVIEW` kanal "Gen Uydu" + her kanal için PreviewProgram kartı.
   - Kart intent'i: `genuydu://kanal/<no>` → `MainActivity` derin bağlantısı
     kanalı seçer ve canlı ekrana geçer.
   - Kurulumda otomatik yayın: `tv/RunOnInstallReceiver.kt`
     (`android.media.tv.action.INITIALIZE_PROGRAMS`).
   - Eski TvInputService **kullanılmaz**: yalnızca OEM'lere ve API 21–25'e açıktır.
   - Ayarlar → "Android TV Ana Ekranı → Ana Ekrana Yayınla".

---

## Kendi dilimiz ve protokolümüz

- **GenDL** (`.genuz` betikleri): `domain/GenDlParser.kt` + `tools/gendl.py`,
  örnek: `samples/ornek.genuz`. Ayarlar → ".genuz Scripti Yükle".
- **GenLP** (TCP 9090, CRC16-CCITT çerçeveleme): `protocol/GenLp.kt` +
  `tools/genlp.py`. Biçim `docs/GENUZ-ALTYAPI.md`'de.

## FM radyo yolu

Tabletinizde FM çipi varsa (cihaza bağlı; çoğu modern tablette yok),
`fm/FmRadioHelper.kt` kulaklık anteniyle 88–108 MHz FM'i fabrika FM
uygulamasına yönlendirir. Uydu sinyali değildir; yalnızca gerçek radyo içindir.

---

## Derleme ve doğrulama

```bash
cd android && ./gradlew :app:assembleDebug   # Android Studio / JDK 17 gerekir
python3 tools/test_tsparser.py   # 5/5
python3 tools/test_iqscan.py     # 5/5
python3 tools/test_genuz.py      # 6/6
python3 tools/test_rtlsdr.py     # 30/30
```
Bu geliştirme ortamında Android SDK bulunmadığından APK burada derlenemez;
Kotlin, Python aynalarıyla ve statik kontrollerle doğrulanmıştır. Cihazda
ilk test listesi: (1) Ayarlar → RTL-SDR "Bağlan ve Test Et" (PLL kilidi +
bayt sayımı), (2) Tarama → USB → "Canlı SDR Spektrum Tara", (3) Ayarlar →
"Ana Ekrana Yayınla" ve TV ana ekran kontrolü.
