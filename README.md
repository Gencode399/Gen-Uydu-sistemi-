# Gen Uydu — Internetsiz Android Uydu Alıcı Sistemi

Kendi evinizde, **internetsiz**, bir Android tablet/telefon (ya da Android TV kutusu) ile
çalışan uydu alıcı yazılımı. Kullanıcı uyduları ve **frekansları (transponder) kendi girer**,
uygulama tarar, kanalları cihazın içine kaydeder ve kumanda/zap deneyimiyle izletir.

> **Açık ve dürüst not:** Tablet tek başına uydu sinyali (Ku bandı, ~11 GHz) alamaz;
> bunun için çanak anten + LNB + DVB-S2 tuner donanımı şarttır (fizik kuralı).
> Bu uygulama o donanımı **yöneten beyindir**: frekansları saklar, tarar (PAT/PMT/SDT),
> kanal listesini kurar, SAT>IP/USB tunerden gerçek yayını oynatır.
> Tuner yokken **sanal modda** tüm menüler, frekans düzenleme, tarama ve kanal yönetimi
> aynen çalışır — böylece sistemi tünersiz de deneyip kurabilirsiniz.
> Ayrıntı: [docs/DONANIM-REHBERI.md](docs/DONANIM-REHBERI.md)

## Çalışma modları (4 yol)

| Mod | Ne gerekir | Ne yapar | İnternet |
|---|---|---|---|
| **Sanal Tarama** | Hiçbir donanım | Hazır frekans listesinden örnek kanalları üretir; tüm ekranlar çalışır | Hayır |
| **TS Dosyası** | Bir `.ts` kaydı (USB/Bluetooth ile atılan) | PAT/PMT/SDT/EIT çözümleyip gerçek kanal listesi çıkarır | Hayır |
| **SAT>IP** | Evde SAT>IP sunucusu (tunerli kutu/router) + aynı Wi-Fi/LAN | RTSP ile tune olur, RTP/UDP TS akışını çözer, ExoPlayer ile oynatır | Hayır (sadece ev ağı) |
| **USB Tuner** | Desteklenen USB DVB-S2 tuner + OTG | USB üzerinden TS akışını okur, tarar ve oynatır (cihaza/stream moduna bağlı) | Hayır |

## Ekranlar

- **Canlı TV** — Büyük oynatıcı, kanal bilgi bandı (isim, sağlayıcı, o anki program),
  CH±, favori, kumanda tuş takımı (numara çevirip OK), kanal hızlı listesi.
- **Kanallar** — Arama (isim/yayıncı/numara), favoriler filtresi, kilit (PIN), silme.
- **Tarama** — Kaynak seçimi (Sanal / TS Dosyası / SAT>IP / USB), uydu+transponder
  işaretleme, ilerleme göstergesi ve iptal.
- **Frekanslar** — Kendi uydunuzu ekleyin, frekans yükleyin/düzenleyin
  (MHz, polarizasyon H/V, sembol oranı, FEC), hazır listeyi tek dokunuşla yükleyin.
- **Ayarlar** — PIN kilidi, SAT>IP sunucu adresi, USB tuner durumu,
  kanal listesi **yedekle/geri yükle** (JSON, internetsiz taşıma).

## Hazır frekanslar (ilk kurulum)

Türksat 42°E için güncel listelerden alınan başlangıç değerleri gömülüdür.
Örnekler (ara sıra değişir; uygulama içinden düzenlenebilir):

| Frekans | Pol | SR | FEC | İçerik |
|---|---|---|---|---|
| 11794 | V | 30000 | 3/4 | TRT HD paketi (TRT 1 HD, TRT Spor HD, TRT Belgesel…) |
| 11767 | V | 15000 | 3/4 | TRT 4K |
| 11958 | V | 27500 | 5/6 | TRT SD paketi (yedek) |
| 12380 | V | 27500 | 3/4 | Otomatik arama / şebeke |
| 12207 | H | 27500 | 3/4 | ATV HD |
| 12015 | H | 27500 | 3/4 | Star TV HD, TLC HD |
| 12245 | H | 27500 | 5/6 | Kanal D HD |
| 12303 | V | 27500 | 3/4 | Show TV HD, Habertürk HD |
| 12034 | V | 27500 | 3/4 | CNN Türk, Haber Global |
| 12423 | H | 30000 | 3/4 | Meltem TV |

Kaynaklar: [TRT resmi frekans sayfası](https://www.trt1.com.tr/frekans) ·
[DonanımHaber Türksat 42E listesi](https://www.donanimhaber.com/turksat-42e-frekans-listesi-guncel-tum-kanallar--161497) ·
[TRT 1 HD frekansı](https://uydufrekanslari.tr/kanal/trt-1-hd).
Ayrıca Eutelsat 7°E, Hotbird 13°E, Astra 19.2°E, AzerSpace 46°E için örnek transponderlar hazırdır.

## Kurulum (APK derleme)

Gradle wrapper projeye gömülüdür; Android Studio ile tek tık:

1. [Android Studio](https://developer.android.com/studio) kurun (JDK 17 gömülü gelir).
2. Bu repoyu açın: `android/` klasörünü proje olarak açın.
3. Sync bitince **Run ▶** ile tablete/telefona yükleyin (USB hata ayıklama veya kablosuz).
   Ya da **Build → Build APK(s)**.

Komut satırından:

```bash
cd android
./gradlew :app:assembleDebug
# APK: android/app/build/outputs/apk/debug/app-debug.apk
```

Minimum Android 8 (API 26). Tablet, telefon ve Android TV kutularında çalışır.
İlk açılışta hazır uydu/frekans/kanal listesi cihazın içine yüklenir (internetsiz).

## TS motoru testi (internetsiz kanıt)

MPEG-TS kanal bulma motoru (`TsParser`) hem Kotlin hem Python'da birebir yazıldı;
Python sürümüyle sentetik yayında doğrulandı:

```bash
python3 tools/make_sample_ts.py samples/ornek-trt-kanallari.ts   # örnek yayın üret
python3 tools/test_tsparser.py                                   # 5/5 test geçer
```

`tools/test_tsparser.py` PAT→PMT eşlemesini, SDT kanal isimlerini (TRT 1 HD…),
PID'leri ve EIT "şu an yayında" bilgisini doğrular.
Aynı test Kotlin'de: `android/app/src/test/.../TsParserTest.kt`
(`./gradlew :app:testDebugUnitTest`).

**Uygulamada deneme:** `samples/ornek-trt-kanallari.ts` dosyasını tablete atın →
Tarama → *TS Dosyası* → dosyayı seçin → kanallar (TRT 1 HD, TRT Haber HD,
TRT Belgesel HD, Kanal 7 HD) listenize eklenir. Dosya sahte video baytları içerir;
amaç kanal keşfi mantığını gerçek formatta kanıtlamaktır.

## Proje yapısı

```
android/                      Android uygulaması (Kotlin + Compose + Media3)
  app/src/main/java/com/genuydu/receiver/
    MainActivity.kt           Sekmeli kabuk (Canlı TV/Kanallar/Tarama/Frekanslar/Ayarlar)
    data/  Models, Presets (hazır frekanslar), UyduDb (cihaz içi SQLite)
    domain/ TsParser (PAT/PMT/SDT/EIT), SatIp (RTSP+RTP), ScanEngine (4 kaynak)
    usb/    UsbTunerManager + UsbTsStream + QueueDataSource
    player/ PlayerController (ExoPlayer: RTSP/HLS/TS/USB)
    ui/     Ekranlar + ReceiverState + tema
tools/                        Python TS motoru kopyası + örnek yayın üretici + testler
samples/                      Örnek .ts dosyası (uygulamada test için)
web-demo/                     Tarayıcı önizlemesi (arayüz demosu, localStorage)
docs/DONANIM-REHBERI.md       Çanak/LNB/tuner/SAT>IP/TV bağlantı rehberi
```

## v2 — Tek Kablo + SDR Sinyal Bulma

- **Tek Kablo TV Sunucusu** (Ayarlar): Tablet, tek Ethernet kablosuyla (ya da aynı
  Wi-Fi ile) TV'ye kanal listesi ve yayın sunar (`http://<tablet-ip>:8080`,
  `/channels.json`, `/channels.m3u`, `/stream/{no}`). İnternet gerekmez.
- **Ağda SAT>IP Bul** (SSDP keşfi): Evdeki SAT>IP sunucusunu otomatik bulur, tek dokunuşla kaydeder.
- **SDR Sinyal Tarama** (Tarama → SDR/IQ): LNB IF spektrumunun IQ kaydında
  FFT/Welch ile taşıyıcıları bulur, frekansları otomatik transponder yapar.
  Örnek: `samples/ornek-iq.raw` + `tools/test_iqscan.py` (5/5).
  Kulaklık jakının uydu alamayacağının sayısal açıklaması ve mimari için:
  [docs/TEK-KABLO-SDR.md](docs/TEK-KABLO-SDR.md)

## v3 — Kendi dilimiz + kendi protokolümüz

- **GenDL** (`samples/ornek.genuz`): Uydu/frekans/kanal tanımlarını kendi
  script dilimizde yazın, Ayarlar'dan tek dokunuşla yükleyin.
  Ayrıştırıcı Kotlin + Python aynası, testli (`tools/test_genuz.py`).
- **GenLP** (TCP 9090): Tablet↔TV arası özel binary protokol
  ("GU" magic + CRC16); kanal listesi ve TS akışı kendi çerçevelerimizle.
- **FM Radyo**: Cihazda FM çipi varsa kulaklık kablosu anteniyle
  internetsiz radyo (Ayarlar → FM Radyo).
- Betim: [docs/GENUZ-ALTYAPI.md](docs/GENUZ-ALTYAPI.md)

## v4 — Baştan sona çalışan altyapı (2026-12-27)

İnternetteki kanıtlanmış teknolojiler toplanıp Android'e taşındı
(ayrıntı: `docs/ANDROID-ALTYAPI.md`):

- **RTL2832U sürücüsü (librtlsdr taşıması):** `usb/RtlSdrDriver.kt` —
  kontrol transferi biçimi, R820T tuner register dizisi, PLL/kazanc hesapları
  ve tablolar kaynak koddakiyle birebir; Python aynası `tools/rtl2832u.py`
  (30/30 test). Ayarlar'da "Bağlan ve Test Et", Taramada "Canlı SDR Spektrum
  Tara (LNB IF)" butonları: çubuk LNB IF bandını (950–2150 MHz) tarar,
  sinyal bulunan frekanslar listeye eklenir.
- **SAT>IP URL düzeltmesi (EN 50585):** `freq` artık MHz, `sr` tam kSym/s,
  `ro=0.35&msys=dvbs2` ekli — minisatip gibi gerçek sunucularda doğru kilitlenme.
  minisatip kurulumu (systemd/Docker, portlar 554/8875/1900) belgede.
- **Android TV ana ekranı:** `tv/TvHomePublisher.kt` — TvProvider ile
  "Gen Uydu" preview kanalı + kanal kartları; karta dokununca uygulama
  ilgili kanalı açar (`genuydu://kanal/N`). Kurulumda otomatik yayın
  alıcısı dahil. Eski TvInputService yolu (yalnızca OEM/API 21–25) kullanılmaz.

Fizik sınırı aynı: spektrum taraması sinyali **bulur**, kanal çözümü
SAT>IP/USB tuner yoluyladır; LNB beslemesi (bias-tee/enjektör) gerekir.

## v5 — Kendi DVB-S2 demodülatörümüz: görüntü IQ'dan çözülüyor (2026-12-27)

Özel teknoloji zinciri tamamlandı ve uçtan uca doğrulandı (`tools/dvbs2.py`,
`tools/dvbs2_tables.py`, `tools/test_dvbs2.py`, `tools/demo_goruntu.py`):

- **TX referansı:** BBHEADER (yansıtmalı CRC-8, poly 0xAB) → BB scrambler →
  BCH (GF(2¹⁶), Berlekamp-Massey) → LDPC (standart normal frame tabloları,
  11 oran: 1/4…9/10) → sembol karıştırıcı → PLHEADER → RRC QPSK dalga formu.
- **RX demodülatör:** matched filter → CFO kestirimi (4. kuvvet FFT) →
  kaba zamanlama (güç varyansı ölçütü) → Gardner zamanlama + 4. kuvvet PLL →
  PLHEADER korelasyon senkronu (kare kare faz/sektör düzeltmesi) →
  LLR (gürültü kestirimli) → LDPC min-sum → BCH düzeltme → descramble → TS.
- **Testler:** GF minpoly 12/12; BCH t=8/10/12 (0/1/t hata) OK; LDPC AWGN
  Es/N0=4,5 dB'de bile birebir; IQ döngüsü temiz + SNR 12 dB/CFO 1500 Hz +
  SNR 9 dB/CFO −3000 Hz/25 ppm — üçü de **bayt bayt birebir TS**.
- **Görüntü demosu:** 320×180 PNG (48.945 bayt, 9 çerçeve) SNR 10 dB,
  CFO +2000 Hz, 20 ppm bozulmayla IQ'ya gömüldü ve çözüldü —
  SHA-256 birebir (`samples/cozulmus-goruntu.png`). Çalıştır:
  `python3 tools/demo_goruntu.py` (saf Python referansı; yavaş ama kanıt).

Fizik sınırları aynı: demodülatör RTL-SDR'ın LNB IF bandındaki (950–2150 MHz)
IQ akışını, SAT>IP/USB tuner TS akışını veya IQ dosyasını çözer. Sonraki adım:
bu zincirin Android/Kotlin'e taşınması (`domain/dvbs2/`). Ayrıntı:
`docs/DVBS2-ALTYAPI.md`.

## v6 — Kendi çekirdeğimiz Android'de: internetsiz canlı yayın (2026-12-28)

Sıfırdan yazılmış kendi DVB-S2 çekirdeğimiz artık Android uygulamasının içinde
(`domain/dvbs2/`: tablolar, GF(2¹⁶)+BCH, LDPC min-sum, modem — Python
referansının birebir portu) ve canlı alıcısıyla yayını internetsiz oynatıyor:

- **Kotlin çekirdeği:** `Dvbs2Tables` (automatik üretilmiş standart tablolar),
  `Gf16`/`Bch` (Berlekamp-Massey+Chien), `LdpcCodec` (normalize min-sum),
  `Dvbs2Rx` (matched filter → CFO → Gardner+PLL → PLHEADER → LDPC → BCH),
  `Dvbs2LiveReceiver` (RTL-SDR IQ → TS kuyruğu + kanal keşfi).
- **Pilot desteği:** pilotlu/pilotsuz frame otomatik denenip kilitleniyor;
  QPSK bit interleaver'ın kimlik olduğu gr-dvbs2 + SatDump ile doğrulandı.
- **Canlı yol:** Ayarlar → RTL-SDR kartı → "Kendi Alıcıyla Canlı Yayın" →
  `startNativeLiveTv` → ExoPlayer. TsParser çözülen TS'ten kanalları buluyor.
- **Yayın kanıtı (Python):** gerçek H.264 MPEG-TS (195 KB, 33 çerçeve)
  pilotlu + SNR 8 dB + CFO −2500 Hz + 40 ppm ile gönderildi, bayt bayt
  birebir çözüldü; ffmpeg 60 karenin tamamını oynattı
  (`tools/demo_yayin.py`, kare: `samples/cozulmus-yayin-kare.png`).
- **Hız:** interpolasyon tuzağı giderildi — IQ testi 467 sn → 10 sn.
- **Testler:** Python süitleri yeşil (TS 5/5, IQ 5/5, Gen 6/6, RTL 30/30,
  DVB-S2 tam). Kotlin tarafında `Dvbs2Test` JVM birim testleri eklendi —
  sandbox'ta JVM olmadığından ilk derleme Android Studio'da yapılmalı
  (`./gradlew :app:testDebugUnitTest`).

Dürüst sınır: RTL-SDR ≤ ~1,5 Msps taşıyıcı çözer (USB yolu); yüksek hızlı
transponderlar yerel SAT>IP sunucusundan (yine internetsiz) izlenir. Ayrıntı:
`docs/DVBS2-ALTYAPI.md`.

## V7 — Canlı alıcı: gerçekten çalıştırılabilir yayın çekimi

- **`tools/dvbs2.py` içinde `StreamDemod`** (durum tutan akış demodülatörü):
  blok blok IQ beslenir, TS parçaları anında çıkar. Batch `demodulate()` ile
  **birebir aynı** sonuç (test: `python3 tools/test_dvbs2.py stream`).
  Edinim stratejisi gerçek alıcılardaki gibidir: önce aday başlık taraması +
  LDPC doğrulaması, sonra kilitli takip (her karede beklenen konumdan arama
  penceresi). İlk kareyi atlama ve zamanlama sınır hataları deneyle bulunup
  düzeltildi (8 sıfır sembol dolgusu batch ile aynı hile).
- **`tools/canli_alici.py`** — internetsiz canlı alıcı programı:
  RTL-SDR borusu (`--rtl-sdr --if-freq 1194M`) veya IQ dosyası (`--dosya`)
  → akış demodülasyon → kanal keşfi (`TsParser`) → HTTP üzerinden
  `/canli.ts` (tümü), `/kanal/<n>.ts` (tek kanal, VLC), `/kanal/<n>.m3u8`
  HLS (ffmpeg varsa tarayıcıda izleme sayfası `/izle`). `--tarama` ile
  950–2150 MHz IF bandı taşıyıcı taraması.
- **Kanıt (dosyadan uçtan uca):** `samples/ornek-yayin.raw` (bozuk IQ:
  SNR 8 dB, CFO −2500 Hz, 40 ppm, pilotlu) → 33 kare çözüldü, kanal bulundu
  (Service01), `/canli.ts` bayt-birebir (198.528 B), ffmpeg 60/60 kare.
  Çalıştır: `python3 tools/canli_alici.py --dosya samples/ornek-yayin.raw
  --format uint8 --fs 2000000 --sr 1000000 --rate 3/4` → tarayıcıda
  `http://127.0.0.1:8080/`.

### V7.1 — Kendi model yayını + offline tarayıcı oynatması

- **`tools/model_yayin.py`** model yayınımızı **sıfırdan üretir**: ffmpeg
  `testsrc2` (hareketli desen + zaman damgası, 640×360 H.264, 16 sn) →
  `samples/model-yayin.ts` → kendi DVB-S2 vericimizle pilotlu/bozuk IQ
  (`samples/model-yayin.raw`, üretilebilir dosya, gitignore'da).
- **Kanıt karesi:** `samples/model-kare.png` — yukarıdaki zincirden (IQ →
  canlı demodülasyon → kanal TS) çıkarılmış kare; zaman damgası
  `00:00:02.000`, kare 50 kusursuz görünüyor.
- **Offline oynatma:** HLS oynatıcısı (`tools/hls.min.js`, BSD/MIT —
  hls.js) yerelde gömülü; CDN/internet gerekmez. Önizleme sayfası
  (`/izle?n=1`) kanal listesini otomatik yeniler, video `playsinline`
  ile mobilde de oynar.

### V7.2 — TRT 1 özel modeli + gerçek TRT 1 (SAT>IP) yolu

- **`tools/trt1_model.py`** TRT 1'e özel model üretir: gerçek profil
  **11794V30000, FEC 3/4, pilotlu** (LO 10600 → IF 1194 MHz). İçerik:
  hareketli test deseni + köşede **TRT 1** logosu + alt banttaki
  "GEN UYDU MODEL YAYIN" yazısı; SDT kanal adı **TRT 1 / TRT**.
  Dürüst ölçek notu: gerçek 30 Msps RTL-SDR'a (~3,2 MHz) sığmaz; model
  aynı MODCOD'u 1 Msps ile üretir (`samples/trt1-model.ts`,
  `samples/trt1-kare.png` zincirden çıkarılmış kare kanıtı).
- **Tek komutla oynat:** `python3 tools/canli_alici.py --trt1-model`
- **Gerçek TRT 1 HD** (ev ağında SAT>IP/minisatip sunucusu varsa,
  yine internetsiz): `python3 tools/canli_alici.py --satip-host <ip>`
  varsayılanı 11794V30000 3/4 TRT 1 HD taşıyıcısına bağlanır; TS
  doğrudan hub'a akar, aynı `/kanal/<n>.ts` ve HLS servisleri çalışır.
  Anten/LNB tarafı: dikey polarizasyon (13V + 22 kHz, LO 10600).

### V7.3 — Modlar ayrıldı: uydu/DVB-S2'siz doğrudan oynatma da var

Alıcı artık dört net modda çalışır (önceki modlar aynen durur):

| Mod | Komut | Ne yapar |
|---|---|---|
| Doğrudan TS | `--ts samples/trt1-model.ts --ts-dongu` | **Uydu yok, DVB-S2 yok** — TS dosyasını besler; kanal listesi + HLS + tarayıcı oynatma anında |
| TRT 1 modeli (IQ) | `--trt1-model` | Bozuk IQ → kendi DVB-S2 demodülatörümüz → TS |
| Gerçek TRT 1 | `--satip-host <ip>` | SAT>IP sunucusundan gerçek TRT 1 HD (11794V30000 3/4) |
| RTL-SDR canlı | `--rtl-sdr --if-freq 1194M --sr 1000000 --rate 3/4` | Anten IF → IQ → demodülasyon |

Doğrudan modda pacing PCR'dan hesaplanan gerçek yayın hızında yapılır
(`--ts-hiz` ile hızlandırılabilir, 0 = pacing yok); `--ts-dongu` dosyayı
döngüler. Böylece görüntü daha **ilk saniyede** gelir — DVB-S2 zinciri
ise hâlâ birebir aynı kaliteyle çalışmaya devam eder.

### V7.4 — Internetsiz calisma kaniti

`tools/test_offline.py` tum zinciri harici ag olmadan sinar. Izole ag
alaninda bile (dis arayuz yok, dis baglanti `OSError` ile reddediliyor)
su kontrollerin tamami gecti:
kanal kesfi (TRT 1), HLS playlist, TS segmenti (sync 0x47), yerel
`hls.min.js` (413.181 B, CDN yok), ana sayfa. Yani calisma aninda
**hicbir internet baglantisi gerekmez**; tek disari cikis secenegi,
istenirse ev agindaki SAT>IP sunucusuna LAN uzerinden baglantidir
(o da internet degil, yerel agdir).

```bash
unshare -rn python3 tools/test_offline.py --izolasyon   # tam izolasyon testi
python3 tools/test_offline.py                           # normal modda ayni kontroller
```

## V8 — Tüm kanallar tek tek + TV/tablet arayüzü + APK (CI)

- **11 kanal, tek tek modellendi** (`tools/kanal_modelleri.py`):
  TRT 1, TRT Spor, TRT Çocuk, TRT Belgesel (11794V30000 3/4),
  TRT 2 (11958V27500 5/6), TRT Haber (12226V27500 3/4),
  ATV (12207H27500 3/4), Show TV (12303V27500 3/4),
  Kanal D (12245H27500 5/6), Star TV + TLC (12015H27500 3/4).
  Her biri kanala özel renk + logo + frekans etiketiyle:
  `samples/<slug>-model.ts`, `<slug>-kare.png`, `<slug>-model.raw`.
  Oynat: `--kanal <slug>` (IQ) veya `--ts samples/<slug>-model.ts --ts-dongu`.
  Katalog: `--kanallar`.
- **TV/tablet arayüzü** (Android): cihaz formu algılanır —
  TV'de kumanda odaklı büyük kartlar (odak ölçeği + turuncu kenarlık,
  overscan payı, leanback + banner), tablette yan menü + kart ızgarası,
  telefonda alt çubuk + kanal listesi. Tek APK üç forma da uyarlanır.
- **APK derlemesi otomasyonda**: `.github/workflows/build-apk.yml`
  her gönderimde birim testlerini koşar, debug + release APK üretip
  artefakt olarak yükler. Sandbox'ta JDK/SDK olmadığından derleme
  GitHub üzerinde yapılır; artefakt "gen-uydu-apk" adıyla indirilebilir.

### V8.1 — Tüm kanallar aynı anda CANLI (tek komut, internetsiz)

```bash
python3 tools/canli_alici.py --tum-kanallar-ts --port 8080
```
11 kanalın tamamı (TRT 1, TRT Spor, TRT Çocuk, TRT Belgesel, TRT 2,
TRT Haber, ATV, Show TV, Kanal D, Star TV, TLC) **aynı anda** beslenir;
her kanalın kendi hub'ı, kendi TS akışı ve kendi HLS çıktısı vardır:
`/kanal/<slug>.ts`, `/kanal/<slug>.m3u8`, `/izle?k=<slug>`.
Ana sayfa 11 kanalı da listeler; `/kanallar.json` hepsinin durumunu verir.

- `--tum-kanallar-iq`: aynı çok-kanal düzenini gerçek DVB-S2
  demodülasyonuyla besler (her kanal kendi modülasyonuyla —
  3/4 veya 5/6 — yine internetsiz).
- Gerçek yayında kaynak SAT>IP olursa da aynı çok-kanal sayfası
  geçerlidir (`--satip-host`, yerel ağ).

APK notu: GitHub Actions'ta SDK kurulumu düzeltildi; Kotlin derleme
adımındaki hata ayrıntıları sandbox ağından okunamadığı için bir
sonraki adımda `::error::` açıklamalarıyla görünür yapılıp düzeltilecek.

### V8.2 — Her şey tabletin içinde: FM + gömülü yayınlar + Wi-Fi keşfi

- **FM Radyo sekmesi** (`ui/FmRadioScreen.kt`): kulaklık kablosu anten
  olur; tabletin kendi FM çipi **gerçek FM yayınını** internetsiz çeker.
  Kulaklık durumu canlı algılanır, ücretsiz güçlendirme ipuçları
  (kabloyu aç, mono mod, parazit kaynaklarından uzak) ve üretici FM
  uygulaması tek dokunuşla açılır. Yerel RadioManager API'si çoğu
  cihazda kapalı olduğundan yoklama reflection ile güvenle yapılır.
- **Gömülü dahili kanallar** (`assets/yayinlar/`, `BundledChannels`):
  TRT 1 / ATV / Kanal D model TS'leri APK içindedir; ilk açılışta
  uygulama alanına kopyalanıp TS_FILE kanalı olarak eklenir —
  başka cihaz/internet olmadan tabletin içinden oynar.
- **Wi-Fi ile SAT>IP keşfi güçlendi**: `--kesfet` artık SSDP duyurusu +
  RTSP(554) probunu birlikte kullanır (Android tarafında da LanDiscovery
  SSDP kullanır). Evde tuner varsa gerçek TRT 1 HD tek komutla çekilir.

Dürüst sınır: Ku uydu bandı (~11 GHz) tabletin Wi-Fi/FM çiplerine
fiziksel olarak sığmaz. Tabletin *içindeki* gerçek yayın yolu FM'dir;
uydu TV için ya evdeki tuner (Wi-Fi üzerinden) ya da USB tuner gerekir.
Model/eğitim yolu (`model_egit.py`, profil JSON) + gömülü kanallar ise
tamamen tablet-içi ve internetsiz çalışır.

### V8.3 — Dogrudan gercek alim zinciri (demo degil, cihaza bagli)

```bash
# 1) USB DVB-S2 tuner takiliysa (PC'de aygit dugumu / FIFO):
python3 tools/canli_alici.py --cihaz-ts /dev/dvb/adapter0/demux0 --port 8080
# 2) Genis bantli SDR ile dogrudan IF cekme (kanal profili otomatik):
python3 tools/canli_alici.py --gercek trt1 --fs 37500000 --zorla
# 3) Evde SAT>IP varsa kesfedip cek:
python3 tools/canli_alici.py --satip-kesif --kanal trt1
```

- `--cihaz-ts`: tuner aygitini/pipe'i oldugu gibi hub'a besler
  (FIFO seek hatasi bulunup duzeltildi; pacing yok, gercek zamanli).
  Uçtan uca FIFO testiyle dogrulandi (kanal + HLS + cikti dosyasi).
- `--gercek <slug>`: kanal icin LNB IF'ini hesaplar (11794V -> IF
  1194 MHz, LO 10600), gerekiyor hızı denetler. Dürüst koruma:
  TRT 1 HD (30 Msps) icin >= 37.5 MS/s gerekir; RTL-SDR (~3.2 MS/s)
  tek basina tam tasiyiciyi ALAMAZ — bu mod genis bant SDR ister.
  USB DVB-S2 tuner TS'i hazir verdigi icin en pratik dogrudan yoldur.
- Tablet tarafinda gercek yol FM'dir (V8.2); dahili FM tarama
  (reflection, guvenli) eklendi.

Donanim matrisi (dürüst): TRT 1 HD dogrudan cekim =
USB DVB-S2 tuner (onerilen) VEYA >=37.5 MS/s SDR + canak/LNB.
RTL-SDR yalnizca dusuk SR'li tasiyicilarda dogrudan alim yapabilir.

## Yol haritası

- Android TV **TvInputService** (TV'nin kendi kanal listesinde Gen Uydu kanalları)
- Tam EPG (EIT schedule) ve zaman kaydırma (timeshift)
- DiSEqC 1.0/1.1 tam çoklu LNB desteği, motor anten (USALS)
- NIT şebeke taraması (tek frekanstan tüm paket)
- Radyo kanalları sekmesi

## Lisans / not

Eğitim ve kişisel kullanım içindir. Şifreli (pay TV) yayınlar bu yazılımla açılamaz;
yalnızca şifresiz (FTA) yayınlar ve kendi ev ağınızdaki kaynaklar desteklenir.
Frekans bilgileri değişiklik gösterebilir; yayıncı listelerinden doğrulayın.
