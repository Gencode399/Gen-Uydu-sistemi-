# Donanım Rehberi — Çanak, LNB, Tuner, TV Bağlantısı

Bu rehber, Gen Uydu yazılımının **gerçek yayın** alabilmesi için gereken donanımı
ve bağlantı şekillerini açıklar. Web önizlemesi ve sanal modun aksine gerçek yayında
aşağıdaki zincirin tamamı gerekir:

```
Uydu → Çanak anten → LNB → (koaksiyel kablo) → DVB-S2 TUNER → Gen Uydu uygulaması → Ekran/TV
```

Yazılım kısmı (uygulama) tablonun beyin tarafıdır; RF tarafı donanımla çözülür.

## 1) Çanak ve LNB

- **Türksat 42°E için:** Türkiye'nin her yerinde 80–90 cm offset çanak yeterlidir
  (yağmurlu bölgelerde 100 cm). Çanak güneydoğu yönüne, yaklaşık 38–40° eğimle bakılır.
- **Universal LNB (9750/10600 MHz):** Ev kullanım standardı; uygulama bunu varsayar.
- **Çok uydu:** Tek LNB ile tek uydu; 2 uydu için DiSEqC şalteri (2→1) ve LNB başına
  ayar, 3+ uydu için motorlu anten ya da çok çıkışlı (monoblok) LNB gerekir.
  Uygulama DiSEqC port bilgisini uydu kaydında tutar.
- Kablo: RG-6 (ince) yerine **RG-11 ya da kalın RG-6**, ek yerlerinde konnektörler
  su geçirmez bantla izole edilmelidir. Sinyal zafiyeti sorunlarının %80'i kablo/ek yeridir.

## 2) Tuner seçenekleri (üç yol)

### A) SAT>IP sunucusu — önerilen yol (en güvenilir)

Evdeki LAN'da duran, tuneri ağa açan bir cihaz; tablet ona Wi-Fi ile bağlanır.
İnternet gerekmez.

Seçenekler:
- Tunerli Linux uydu kutusu + **SAT>IP sunucu yazılımı** (örn. OpenPLi/Enigma2'li
  kutularda bulunan SAT>IP eklentisi, ya da PC'de `minisatip` servisi + USB tuner).
- SAT>IP destekli yönlendirici/switch cihazları (yerli pazarda az bulunur, ithal).
- PC'de çalışan sunucu: Linux PC + DVB-S2 USB tuner + `minisatip` →
  evdeki herkes (tablet/TV/telefon) aynı tuneri ağdan kullanır.

Avantajı: Tablet modelinden bağımsız çalışır; tuner sürücü sorunu yaşamazsınız.
Gen Uydu'da: **Ayarlar → SAT>IP adresi**, sonra **Tarama → SAT>IP**.

### B) USB DVB-S2 tuner (doğrudan tablet)

- Tabletinizde **USB Host (OTG)** desteği olmalı; çoğu modern tablette vardır.
- **Kritik uyarı:** Piyasadaki ucuz USB tunerlerin çoğu yalnızca Windows/Linux
  sürücüsüyle çalışır; Android'de TS akışını kendiliğinden veren ("stream modu")
  cihazlar göreceli olarak azdır. Satın almadan önce üreticiye/magazaya
  "Android TS stream modu destekliyor mu?" diye sorun.
- Bazı tunerler satıcı/kernel sürücüsü ister (root'lu cihazlarda çalışabilesi ihtimali).
- Güç: Tuner + LNB beslemesi USB'den yetersiz olabilir; **hub + harici güç** önerilir.
- Gen Uydu'da: **Tarama → USB Tuner → Cihazları Listele** (uygulama aday cihazları
  bulk-in ucuna göre süzer, izin ister).

### C) Dahili tunerli Android cihaz

- Dahili DVB-S2 tunerli Android TV kutuları (bazı modellerde SAT girişi vardır).
  Bunlarda tuner üretici sürücüsüyle çalışır; Gen Uydu'nun USB/SAT>IP yolu
  yine de geçerlidir. Tam TvInput entegrasyonu yol haritasındadır.

## 3) TV'ye bağlama

- **HDMI:** Tablet/kutuyu HDMI ile TV'ye bağlayın; uygulama tam ekranda çalışır.
- **Chromecast/ekran yansıtma:** Tabletten cast ile TV'ye gönderin (telefonunuzun
  "ekran yansıt" özelliği de olur).
- **Aynı liste birden çok cihazda:** Ayarlar → **Dışa Aktar (JSON)** ile listenizi
  dosyaya saklayın, diğer cihazda **İçe Aktar** deyin. İnternet gerekmez;
  dosya USB/Bluetooth ile taşınabilir.

## 4) Sorun giderme hızlı liste

| Belirti | Olası sebep | Çözüm |
|---|---|---|
| Sanal tarama kanalları listede ama görüntü yok | Tuner bağlı değil (beklenen davranış) | SAT>IP veya USB tuner bağlayın |
| SAT>IP "ulaşılamadı" | Farklı ağda olma, sunucu kapalı | Aynı Wi-Fi; sunucu IP/port kontrolü |
| Tarama "sinyal yok" diyor | Çanak yönü kaymış, LNB/kablo arızası | Çanak ayarı, kablo ve konnektör kontrolü |
| Frekans güncel değil | Yayıncı frekans değiştirmiş | Frekanslar sekmesinden yeni değeri girin / tarayın |
| USB cihaz listede yok | OTG yok, güç yetersiz, cihaz stream modu vermiyor | OTG uyumu + güçlü hub; SAT>IP yolunu deneyin |

## 5) Maliyet özeti (tahmini, 2026 TR piyasası)

- 80–90 cm offset çanak + universal LNB: başlangıç setleri
- SAT>IP için: zaten var olan uydu kutusu/PC + USB tuner, ya da minisatip'li mini PC
- OTG adaptör / USB-C hub (güçlü): küçük kalem

Çanağınız ve mevcut uydu alıcınız varsa başlangıç yatırımı çoğu zaman yalnızca
bir tuner adaptörüdür.
