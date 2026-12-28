# GEN Uydu — DVB-S2 Demodülatör Altyapısı (v5)

Kendi DVB-S2 (QPSK, normal frame, pilotlu/pilotsuz otomatik) çözücü zincirimiz. Python referans
uygulaması `tools/dvbs2.py` (+ standart tablolar `tools/dvbs2_tables.py`),
kanıtı `tools/test_dvbs2.py` ve uçtan uca görüntü demosu
`tools/demo_goruntu.py`. Tablolar ve sabitler gr-dvbs2 (GPL) kaynaklarından
alındı; zincirin kendisi bu projede sıfırdan yazıldı ve altındaki tuzakların
hepsi ölçümle bulundu/düzeltildi.

## Zincir

```
TX (referans)                          RX (demodülatör)
─────────────                          ─────────────────
TS baytları                            IQ örnekleri (RTL-SDR / dosya / SAT>IP'den türetilen)
  → BBHEADER (72 bit + CRC-8 0xAB,     → matched filter (RRC β=0,2)
      yansıtmalı, LSB-first ekleme)      → CFO kestirimi (s⁴ FFT tepe noktası)
  → BB scrambler (0x4A80)              → kaba zamanlama (güç varyansı minimumu)
  → BCH g=∏M(α²ⁱ⁻¹) (t=8/10/12)      → Gardner zamanlama + 4. kuvvet PLL
  → LDPC (11 standart oran tablosu)   → PLHEADER korelasyonu (senkron + sektör)
  → bit interleaver yerine doğrudan   → sembol descramble (RN15+RN14)
  → sembol karıştırıcı (RN)            → LLR (sembol gücünden σ² kestirimi)
  → PLHEADER (BCH(64,8)+scrambler)    → LDPC min-sum (normalize 0,85)
  → QPSK mapping → RRC dalga formu    → BCH (Berlekamp-Massey + Chien)
                                       → BB descramble → UPL ile TS kesimi
```

## Ölçümle bulunan tuzaklar

1. **BBHEADER:** alanlar 8 bit mod-adaptasyon baytından sonra MSB-first;
   CRC-8 standart değil — yansıtmalı döngü (poly 0xAB) ve bitler LSB-first
   ekleniyor. UPL/DFL konumları gr-dvbs2 `bbheader_bb_impl.cc` ile birebir.
2. **Gardner işareti:** hata işaretinin negatif olduğu deneyle doğrulandı
   (pozitif işaret zamanlamayı kaydırıyor).
3. **PLL 4. kuvvet ofseti:** QPSK köşegenleri nedeniyle `4φ − π` kullanılmalı;
   aksi halde korelasyon 90·cos45° ≈ 60'ta takılı kalıyor.
4. **Senkron fazı:** korelasyon açısının kendisi döndürme fazıdır
   (`exp(−i·φ)`), 90° adımları değil. Sürekli faz PLL'den geliyor.
5. **Kaba zamanlama ölçütü:** `mean|s|⁴` geçiş noktalarında yanıltıcı şekilde
   büyüyor (lineer interpolasyon şişmesi). Doğru ölçüt: güç varyansı
   minimumu (merkezlerde sabit zarf). Bu tek düzeltme ilk kareyi kurtardı.
6. **İlk sembol atlama:** zamanlama döngüsü ilk sembolü kaçırabiliyor;
   başa 8 sıfır sembol dolgusu + ilk-pencere PLHEADER araması bunu gideriyor.
7. **Sektör düzeltmesi:** kare başlığı fazı yalnızca kilitli karelerde
   güvenilir; 90° katlarına kırpılmazsa PLL geçiş hatası veriyi karıştırır.
8. **Ardışık kare arama:** global senkron en güçlü kareyi bulur; demodülatör
   ilk kareden itibaren her karenin PLHEADER'ını komşuluğunda arayarak ilerler
   (ppm kaymasına dayanıklı).
9. **Pilotlu başlık:** pilot açıkken PLHEADER koduna tip biti (1) girer ve
   kodlanmış 64 bit değişir; tek tip şablonla korelasyon ~26'ya düşer ve
   sahte senkron çıkar. Çözüm: iki tip de denenir (en iyi korelasyon kazanır).
10. **Pilot sembolün değeri:** eksen üzerindeki pilotlar 4. kuvvet PLL'i her
    sembolde −45° sürükler (36 pilot = kilit kaybı, hata tam 2,0). Gerçek
    standart pilotları QPSK köşegeninden seçer (gr-dvbs2 `m_bpsk[0][0]` π/4);
    TX referansı da öyle üretir, RX pilotları konumdan atar.
11. **Ölçeklenebilirlik tuzağı:** skaler interpolasyonda `np.interp` +
    her çağrıda `arange(len)` üretmek demodülasyonu 50× yavaşlatıyordu
    (doğrudan indeksleme + yerel float listeleriyle IQ testi 467 sn → 10 sn).

## Doğrulama sonuçları

- GF(2¹⁶) minimal polinomları: 12/12 eşleşme.
- BCH: t=12/10/8 için 0, 1 ve t hata düzeltme OK.
- LDPC: temiz LLR'de 1 iterasyon; AWGN Es/N0 = 6 dB'de 5, 4,5 dB'de 14 iterasyon, birebir.
- IQ döngüsü (3 çerçeve TS): temiz / SNR 12 dB + CFO 1500 Hz /
  SNR 9 dB + CFO −3000 Hz + 25 ppm → üçü de bayt bayt birebir.
- Görüntü demosu: 320×180 PNG (48.945 bayt, 9 çerçeve), SNR 10 dB,
  CFO +2000 Hz, 20 ppm → SHA-256 birebir (`samples/cozulmus-goruntu.png`).
- Yayın demosu: gerçek H.264 MPEG-TS yayını (194.956 bayt, 33 çerçeve),
  pilotlu + SNR 8 dB + CFO −2500 Hz + 40 ppm → TS bayt bayt birebir;
  ffmpeg çözülen TS'ten 60 karenin tamamını oynattı
  (`samples/cozulmus-yayin-kare.png`, `tools/demo_yayin.py`).

## Kapsam ve sınırlar

- QPSK + normal frame + tek akış (TS/CCM). Pilotlu ve pilotsuz frame'ler
  desteklenir (alıcı modu otomatik dener ve kilitler). 8PSK, kısa frame ve
  çoklu akış (MIS) henüz yok.
- **Bit interleaver:** QPSK için standart permütasyon kimliktir (EN 302 307
  Tablo 15; SatDump alıcısında da "No interleaving" olarak işaretli ve
  gr-dvbs2 TX ile birebir aynı çift sıralaması kullanılır). Satır permütasyonu
  yalnızca ≥8PSK modülasyonlarında uygulanır.
- MODCOD biliniyor varsayılıyor (PLHEADER çözümü eklenebilir; kod tabloda hazır).
- Python referansı artık hızlıdır (doğrudan indekslemeli zamanlama döngüsü;
  33 çerçevelik yayın demosu ~30 sn). Yine de gerçek zamanlı ürün yolu
  Kotlin çekirdeğidir (aşağıda).

## Android/Kotlin çekirdeği (v6)

`android/app/src/main/java/com/genuydu/receiver/domain/dvbs2/` — Python
referansının birebir Kotlin portu:

| Dosya | İçerik |
|---|---|
| `Dvbs2Tables.kt` | `dvbs2_tables.py`'den otomatik üretilmiş standart tablolar (11 oran, LDPC adresleri, BCH minimal polinomları, PLHEADER sabitleri) |
| `Gf16.kt` | GF(2¹⁶) + BCH kodlayıcı (LFSR) ve çözücü (sendrom + Berlekamp-Massey + Chien) |
| `Ldpc.kt` | Tablo genişletme, sistematik kodlama, normalize min-sum çözme (ölçek 0,85, tavan 100 — Python ile aynı) |
| `Dvbs2Modem.kt` | Skramblerlar, PLHEADER, BBFRAME, RRC, FFT+CFO, Gardner+PLL, çift-tipli senkron, pilotlu/pilotsuz demodülasyon; TX tarafı test içindir |
| `Dvbs2LiveReceiver.kt` | RTL-SDR IQ yakalama döngüsü: blok blok `captureIq` → demodülasyon → TS kuyruğu + TsParser kanal keşfi |

Ürün akışı (tamamı internetsiz): Ayarlar → RTL-SDR kartı → cihaz seç →
**"Kendi Alıcıyla Canlı Yayın"** → `ReceiverState.startNativeLiveTv`
(en düşük hızlı transponder, LNB IF hesabı, FS seçimi) →
`Dvbs2LiveReceiver` → `PlayerController.playLiveQueue` (ExoPlayer).
Kanal listesi çözülen TS üzerinden `TsParser` ile canlı güncellenir.

Kotlin kanıtı: `Dvbs2Test.kt` (JVM birim testleri) Python'daki kanıtların
birebir karşılığıdır — GF minimal polinomlar 12/12, BCH t=8/10/12 düzeltme,
LDPC sendrom+temiz/gürültülü çözme, BBFRAME CRC, pilot haritası ve iki IQ
döngüsü (temiz+CFO, pilotlu+gürültü+ppm). **Not:** Bu çekirdek sandbox'ta
JVM olmadığı için derlenemedi; ilk cihaz doğrulaması Android Studio'da
`./gradlew :app:testDebugUnitTest` ile yapılmalıdır.

Canlı yol sınırı: RTL-SDR ~3,2 MHz anlık bant genişliğiyle yalnızca
≤ ~1,5 Msps taşıyıcıları çözer; yüksek hızlı transponderlar için yerel
ağdaki SAT>IP sunucusu (yine internetsiz) yoludur.
- Fizik: tablet tek başına Ku bandı (11 GHz) DVB-S2 alamaz. Girdi her zaman
  tabak LNB IF (950–2150 MHz) + RTL-SDR IQ, SAT>IP sunucusu, USB DVB tuner
  veya IQ dosyasıdır (bkz. `docs/ANDROID-ALTYAPI.md`, `docs/TEK-KABLO-SDR.md`).

## Akış (streaming) demodülatörü — V7

`StreamDemod` (tools/dvbs2.py) batch demodülatörün durum tutan hâlidir:
eşleme filtresi kuyruğu, CFO kestirimi/kilidi, Gardner+PLL durumu ve kare
durum makinesi beslemeler arasında korunur; `feed(re, im)` TS baytları
döndürür, `flush()` kalanı kapatır. Batch ile birebir eşitlik testle
kanıtlıdır (`test_dvbs2.py stream`, iki pilot modu × iki blok boyutu).

Deneyle bulunan akış tuzakları (batch'te gizliydi):
- **Global argmax ilk kareyi atlar:** tam arabellekte en güçlü başlık ikinci
  kare olabilir; ilk güçlüyü global argmax seçmek ilk karenin başlığını
  sessizce düşürür. Çözüm: edinimde yerel-maksimum adayları sırayla dene,
  LDPC ile doğrula; hiç kilitlenilmediyse yalnızca ilk kare penceresinde
  argmax kullan (batch davranışı).
- **Kilitli takip şarttır:** her karede global en güçlü başlık zamanla
  kayan konumlarda yanlış kilide kayabilir. Çözüm: kilit sonrası her kare
  beklenen konumdan ~3000 sembol geriye ait pencerede aranır (batch'teki
  sıralı senkron ile aynı mantık); pencere zayıflarsa yeniden edinime düşülür.
- **Zamanlama sınırı:** Gardner ilk sembolü atladığında ilk başlık −1
  konumuna düşer; batch'teki 8 sıfır sembol dolgusu akışta da gerekli
  (başlangıç arabelleğine eklenir).
- **Kırpma kuralı:** veri yetersizken güçlü başlık adayında başa kırpma
  yapılmamalı — başlık kaybolur. Aday konumu korunur, veri beklenir.

Canlı program `tools/canli_alici.py` bu akışı HTTP yayıncısına bağlar
(IQ dosyası / `rtl_sdr` borusu → TS → kanal listesi → TS/HLS servisleri).

## Çalıştırma

```bash
pip install numpy          # demo PNG için ayrıca imageio-ffmpeg (varsa)
python3 tools/test_dvbs2.py        # gf / bch / ldpc / iq / stream bölümleri
python3 tools/canli_alici.py --tarama   # IF bandı taşıyıcı taraması (rtl_sdr gerekir)
python3 tools/model_yayin.py          # sıfırdan model TS + bozuk IQ üret
python3 tools/canli_alici.py --dosya samples/model-yayin.raw --format uint8 --fs 2000000 --sr 1000000 --rate 3/4  # offline canlı oynatım
python3 tools/test_dvbs2.py iq     # yalnızca IQ döngüsü (~10 sn)
python3 tools/demo_goruntu.py      # görüntü IQ → PNG (SHA-256 kanıtlı)
python3 tools/demo_yayin.py        # H.264 yayın IQ → TS → kare (SHA-256 kanıtlı)
```
