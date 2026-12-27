# Tek Kablo Sistemi + SDR Sinyal Bulma

Hedef: Local ağda çalışan, tek kabloyla TV'ye giden, **kendi kendine sinyal bulup
taranan** bir sistem. Bu doküman mimariyi ve fiziksel sınırları dürüstçe anlatır.

## Neden "kulaklık jakıyla uydu" olmaz? (sayılarla)

| Kanal | Frekans | Bant genişliği | Taşıdığı |
|---|---|---|---|
| Kulaklık jakı (ses) | 20 Hz – 20 kHz | ~20 kHz | Ses |
| FM radyo | 88 – 108 MHz | 200 kHz/kanal | Analog radyo |
| Telefon FM çipi | 88 – 108 MHz | FM | Sadece FM radyo |
| **Uydu TV (Ku)** | **10.700 – 12.750 MHz** (GHz) | **36 MHz/transponder**, 30 Msym/s | DVB-S2 TV |

Uydu sinyali kulaklık kablosundan binlerce kat yüksek frekanstadır; tabletin
içinde bu bandı alan bir devre yoktur. Yazılım olmayan donanımı var edemez —
bu noktada "mühendislik" sihir değil, doğru zinciri kurmaktır.

## Gerçek zincir (tek kablo ne demek?)

```
                 (RF tarafı — anten şart)
  Uydu ──► Çanak ──► LNB ──► IF kablosu (tek koaksiyel)
                              │
                              ├─(a) SAT>IP sunucusu (tunerli kutu/PC) ─┐
                              └─(b) SDR (yazılımsal radyo, USB) ─► IQ  │
                                                                      ▼
                        TABLET: Gen Uydu (beyin: bul, tara, listele, sun)
                              │
                              └─ TEK Ethernet kablosu (ya da Wi-Fi)
                                          │
                                          ▼
                                   TV (tarayıcı / VLC / Kodi)
```

"Tek kablo" = tablet ile TV/ağ arasındaki **tek Ethernet kablosu**. Tablet bir
rauta bağlı bile olmak zorunda değil: TV'ye doğrudan kablo + sabit IP
(örn. tablet `192.168.5.2`, TV `192.168.5.3`) ile de çalışır.

## SDR ile sinyal bulma (bu sürümde var)

LNB, 11 GHz sinyalini 950–2150 MHz (IF) bandına çevirir. SDR bu IF'i IQ
örneklerine döker; uygulama spektrumu çizer ve taşıyıcıları bulur:

1. **Welch spektrum kestirimi:** 4096'lık çerçeveler, Hann penceresi, ortalama PSD.
2. **Gürültü tabanı:** PSD medyanı; eşik = taban + 6 dB.
3. **Taşıyıcı çıkarımı:** Eşiği aşan aralıklar; merkez (centroid) ve bant genişliği.
4. **Frekansa çevirme:** `RF = LO + (fs/2 + ofset)` (LO: 9750 alt / 10600 üst bant).
5. Bulunanlar **transponder olarak otomatik eklenir**; sonra normal tarama yapılır.

Doğrulama: `tools/make_sample_iq.py` + `tools/test_iqscan.py` (5/5) ve
`samples/ornek-iq.raw` dosyası Android'de **Tarama → SDR/IQ** ile denenebilir
(fs=4800000, LO=10600 seçin; 3 taşıyıcı bulunur).

**Dürüst sınır:** SDR cihazları (RTL-SDR sınıfı ~2.4 MS/s, HackRF ~20 MS/s)
36 MHz'lik bir transponder'ın tamamını tek seferde örnekleyemez; spektrum
**süpürerek** taranır. Bulma adımı gerçek ve çalışır; DVB-S2'nin LDPC
demodülasyonu ise ayrı, ağır bir DSP modülüdür (yol haritası). Bu yüzden
**tam görüntü için önerilen yol SAT>IP'dir** (tuner sunucuda zaten var).

## Tek Kablo TV Sunucusu (bu sürümde var)

Ayarlar → **Tek Kablo TV Sunucusu → Başlat**. Tablet şu uçları sunar:

| Uç | İş |
|---|---|
| `GET /` | TV tarayıcısı için kanal sayfası |
| `GET /channels.json` | Makine okunabilir liste |
| `GET /channels.m3u` | VLC/Kodi playlisti |
| `GET /stream/{numara}` | Yayın (HTTP proxy / TS dosya / RTSP yönlendirme) |
| `GET /status.json` | Durum |

Ayrıca **Ağda SAT>IP Bul** (SSDP keşfi) evdeki sunucuyu otomatik bulur.

## Önerilen kurulum (en az masrafla gerçek yayın)

1. Çanağınız/LNB'niz zaten var varsayılır. Yoksa bkz. `DONANIM-REHBERI.md`.
2. LNB kablosunu mevcut uydu alıcınız yerine, **SAT>IP yapabilen** bir cihazın
   girişine takın (Enigma2 kutu + SAT>IP eklentisi, ya da PC + USB tuner + `minisatip`).
3. Tableti aynı ağa bağlayın → Gen Uydu'da **Ağda SAT>IP Bul** → bulunan adresi kaydedin.
4. **Tarama → SAT>IP** ile tüm kanalları bulun.
5. TV'den izlemek için: **Tek Kablo Sunucusu**'nu açın, TV tarayıcısında
   `http://<tablet-ip>:8080` adresine girin (tek Ethernet kablosu yeterli).

Tünere hiç dokunmadan sadece "sinyal bulma" kısmını merak ediyorsanız:
SDR + LNB IF çıktısıyla `ornek-iq.raw` formatında kayıt alıp uygulamada taratın.
