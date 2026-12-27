# GEN Uydu — DVB-S2 Demodülatör Altyapısı (v5)

Kendi DVB-S2 (QPSK, normal frame, pilotsuz) çözücü zincirimiz. Python referans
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

## Doğrulama sonuçları

- GF(2¹⁶) minimal polinomları: 12/12 eşleşme.
- BCH: t=12/10/8 için 0, 1 ve t hata düzeltme OK.
- LDPC: temiz LLR'de 1 iterasyon; AWGN Es/N0 = 6 dB'de 5, 4,5 dB'de 14 iterasyon, birebir.
- IQ döngüsü (3 çerçeve TS): temiz / SNR 12 dB + CFO 1500 Hz /
  SNR 9 dB + CFO −3000 Hz + 25 ppm → üçü de bayt bayt birebir.
- Görüntü demosu: 320×180 PNG (48.945 bayt, 9 çerçeve), SNR 10 dB,
  CFO +2000 Hz, 20 ppm → SHA-256 birebir (`samples/cozulmus-goruntu.png`).

## Kapsam ve sınırlar

- QPSK + normal frame + pilotsuz + tek akış (TS/CCM). 8PSK, kısa frame,
  pilotlu frame ve çoklu akış (MIS) henüz yok.
- MODCOD biliniyor varsayılıyor (PLHEADER çözümü eklenebilir; kod tabloda hazır).
- Saf Python referansı yavaş (9 çerçevelik demo ~25 dk). Gerçek zamanlı
  kullanım için Android/Kotlin'e aktarma sıradaki adım: tablo dosyası
  `dvbs2_tables.py`'den Kotlin dizilerine üretilebilir, zincir birebir taşınır.
- Fizik: tablet tek başına Ku bandı (11 GHz) DVB-S2 alamaz. Girdi her zaman
  tabak LNB IF (950–2150 MHz) + RTL-SDR IQ, SAT>IP sunucusu, USB DVB tuner
  veya IQ dosyasıdır (bkz. `docs/ANDROID-ALTYAPI.md`, `docs/TEK-KABLO-SDR.md`).

## Çalıştırma

```bash
pip install numpy          # demo PNG için ayrıca imageio-ffmpeg (varsa)
python3 tools/test_dvbs2.py        # gf / bch / ldpc / iq bölümleri
python3 tools/test_dvbs2.py iq     # yalnızca IQ döngüsü (~8 dk)
python3 tools/demo_goruntu.py      # görüntü IQ → PNG (SHA-256 kanıtlı)
```
