package com.genuydu.receiver.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.os.Handler
import android.os.Looper
import com.genuydu.receiver.data.SettingsKeys
import com.genuydu.receiver.domain.GenDlApplier
import com.genuydu.receiver.domain.GenDlParser
import com.genuydu.receiver.domain.LanDiscovery
import com.genuydu.receiver.fm.FmRadioHelper
import com.genuydu.receiver.usb.UsbTunerManager
import android.hardware.usb.UsbDevice
import com.genuydu.receiver.domain.testRtlSdrDevice
import com.genuydu.receiver.tv.TvHomePublisher
import com.genuydu.receiver.usb.RtlSdrDriver
import androidx.compose.material3.RadioButton

@Composable
fun SettingsScreen(state: ReceiverState) {
    val context = LocalContext.current

    var pin by remember { mutableStateOf("") }
    var pinMessage by remember { mutableStateOf("") }
    var satipHost by remember { mutableStateOf(state.db.getSetting(SettingsKeys.SATIP_HOST, "192.168.1.50")) }
    var satipPort by remember { mutableStateOf(state.db.getSetting(SettingsKeys.SATIP_PORT, "554")) }
    var backupMessage by remember { mutableStateOf("") }
    var usbInfo by remember { mutableStateOf("") }
    var tvRunning by remember { mutableStateOf(state.tvServer.running) }
    var tvInfo by remember { mutableStateOf("") }
    var discoveredText by remember { mutableStateOf("") }
    var discoveredServers by remember { mutableStateOf<List<LanDiscovery.DiscoveredServer>>(emptyList()) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var genLpRunning by remember { mutableStateOf(state.genLpServer.running) }
    var genInfo by remember { mutableStateOf("") }
    var fmInfo by remember { mutableStateOf("") }
    var tvHomeInfo by remember { mutableStateOf("") }
    var sdrInfo by remember { mutableStateOf("") }
    var sdrDevices by remember { mutableStateOf<List<UsbDevice>>(emptyList()) }
    var sdrSelected by remember { mutableStateOf<UsbDevice?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(state.db.exportJson().toByteArray(Charsets.UTF_8))
                }
                backupMessage = "Yedek kaydedildi: uydular, frekanslar ve kanallar."
            }.onFailure {
                backupMessage = "Yedek kaydedilemedi: ${it.message}"
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                val text = context.contentResolver.openInputStream(uri)?.bufferedReader()
                    ?.use { it.readText() } ?: error("Dosya okunamadı")
                val count = state.db.importJson(text)
                state.refresh()
                backupMessage = "Geri yüklendi: $count kanal eklendi."
            }.onFailure {
                backupMessage = "Geri yükleme başarısız: ${it.message}"
            }
        }
    }

    val genDlLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                val text = context.contentResolver.openInputStream(uri)?.bufferedReader()
                    ?.use { it.readText() } ?: error("Dosya okunamadi")
                val script = GenDlParser.parse(text)
                val result = GenDlApplier.apply(state.db, script)
                state.refresh()
                genInfo = "GenDL uygulandi: ${result.satellitesAdded} uydu, " +
                    "${result.transpondersAdded} frekans, ${result.channelsAdded} kanal eklendi." +
                    if (result.satipHost.isNotBlank()) " SAT>IP: ${result.satipHost}" else ""
            }.onFailure {
                genInfo = "GenDL hatasi: ${it.message}"
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Text("Ayarlar", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(14.dp))

        SectionCard(title = "Kanal Kilidi (PIN)") {
            if (state.hasPin()) {
                Text("PIN aktif. Kilitli kanallar PIN ile açılır.", fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                Button(onClick = {
                    state.db.setSetting(SettingsKeys.PIN, "")
                    pinMessage = "PIN kaldırıldı."
                }) { Text("PIN'i Kaldır") }
            } else {
                Text(
                    "Kanallar ekranından kanala kilit koyun; açılışta bu PIN sorulur.",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Row {
                    OutlinedTextField(
                        value = pin,
                        onValueChange = { pin = it.filter { c -> c.isDigit() }.take(8) },
                        label = { Text("4 haneli PIN") }, singleLine = true,
                        modifier = Modifier.width(180.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Button(onClick = {
                        if (pin.length >= 4) {
                            state.db.setSetting(SettingsKeys.PIN, pin)
                            pinMessage = "PIN kaydedildi."
                            pin = ""
                        } else {
                            pinMessage = "En az 4 haneli PIN girin."
                        }
                    }) { Text("Kaydet") }
                }
            }
            if (pinMessage.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(pinMessage, fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary)
            }
        }

        Spacer(Modifier.height(14.dp))

        SectionCard(title = "SAT>IP Sunucusu (LAN)") {
            Text(
                "Evdeki SAT>IP sunucusunun adresi. Tarama ve oynatma bu adresi kullanır. " +
                    "İnternet gerekmez; cihazlar aynı ev ağında olmalıdır.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 18.sp
            )
            Spacer(Modifier.height(8.dp))
            Row {
                OutlinedTextField(
                    value = satipHost, onValueChange = { satipHost = it },
                    label = { Text("Sunucu IP (ör. 192.168.1.50)") }, singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                OutlinedTextField(
                    value = satipPort, onValueChange = { satipPort = it.filter { c -> c.isDigit() } },
                    label = { Text("Port") }, singleLine = true, modifier = Modifier.width(100.dp)
                )
            }
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                state.db.setSetting(SettingsKeys.SATIP_HOST, satipHost.trim())
                state.db.setSetting(SettingsKeys.SATIP_PORT, satipPort)
                Toast.makeText(context, "SAT>IP ayarı kaydedildi", Toast.LENGTH_SHORT).show()
            }) { Text("Kaydet") }
        }

        Spacer(Modifier.height(14.dp))

        SectionCard(title = "USB Tuner Durumu") {
            Text(
                "Tablete takılı aday USB tuner cihazları listeler. Destek için cihazın " +
                    "TS akışını USB üzerinden vermesi (stream modu) gerekir.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 18.sp
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                val devices = UsbTunerManager.listCandidateDevices(context)
                usbInfo = if (devices.isEmpty())
                    "Aday cihaz bulunamadı. OTG adaptörü ve desteklenen tuneri kontrol edin."
                else devices.joinToString("\n") { "· ${UsbTunerManager.describe(it)}" }
            }) { Text("Cihazları Denetle") }
            if (usbInfo.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(usbInfo, fontSize = 13.sp, lineHeight = 19.sp)
            }
        }

        Spacer(Modifier.height(14.dp))

        SectionCard(title = "Yedekleme") {
            Text(
                "Uydu, frekans ve kanal listenizi JSON dosyası olarak saklayın; " +
                    "başka tablete/TV kutusuna taşıyın.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 18.sp
            )
            Spacer(Modifier.height(8.dp))
            Row {
                Button(onClick = { exportLauncher.launch("gen-uydu-yedek.json") }) {
                    Text("Dışa Aktar")
                }
                Spacer(Modifier.width(10.dp))
                Button(onClick = {
                    importLauncher.launch(arrayOf("application/json", "*/*"))
                }) { Text("İçe Aktar") }
            }
            if (backupMessage.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(backupMessage, fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary)
            }
        }

        Spacer(Modifier.height(14.dp))

        SectionCard(title = "Tek Kablo TV Sunucusu") {
            Text(
                "Tableti bir Ethernet kablosuyla ağa/TV'ye bağlayın (veya aynı Wi-Fi'da olun). " +
                    "Sunucu açılınca TV tarayıcısından ya da VLC/Kodi'den kanal listesine ve yayınlara erişilir. İnternet gerekmez.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 18.sp
            )
            Spacer(Modifier.height(8.dp))
            Row {
                Button(onClick = {
                    val ok = state.tvServer.start()
                    tvRunning = state.tvServer.running
                    tvInfo = if (ok)
                        "Çalışıyor: ${state.tvServer.baseUrl()} adresini TV tarayıcısında açın."
                    else "Sunucu açılamadı (port meşgul olabilir)."
                }) { Text("Sunucuyu Başlat") }
                Spacer(Modifier.width(10.dp))
                Button(onClick = {
                    state.tvServer.stop()
                    tvRunning = false
                    tvInfo = "Sunucu durduruldu."
                }) { Text("Durdur") }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                if (tvRunning) "Durum: Çalışıyor · ${state.tvServer.baseUrl()}" else "Durum: Kapalı",
                fontSize = 13.sp, fontWeight = FontWeight.Bold
            )
            if (tvInfo.isNotBlank()) {
                Text(tvInfo, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                "Uçlar: /channels.json · /channels.m3u · /stream/{numara}",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(14.dp))

        SectionCard(title = "Ağda SAT>IP Sunucusu Bul") {
            Text(
                "Yerel ağda SSDP ile SAT>IP sunucuları aranır. Bulunursa dokunarak adresi kaydedin; " +
                    "yoksa yukarıdaki SAT>IP kartından IP'yi elle girin.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 18.sp
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                discoveredText = "Aranıyor... (birkaç saniye)"
                Thread {
                    val found = LanDiscovery.discoverSatIpServers()
                    mainHandler.post {
                        discoveredServers = found
                        discoveredText = if (found.isEmpty())
                            "Sunucu bulunamadı. Ağda SAT>IP servisinin çalıştığını kontrol edin " +
                                "(minisatip/Enigma2 SAT>IP eklentisi gibi)."
                        else "${found.size} sunucu bulundu:"
                    }
                }.apply { isDaemon = true }.start()
            }) { Text("Ağda Ara") }
            if (discoveredText.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(discoveredText, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            for (srv in discoveredServers) {
                Spacer(Modifier.height(6.dp))
                Button(onClick = {
                    state.db.setSetting(SettingsKeys.SATIP_HOST, srv.host)
                    state.db.setSetting(SettingsKeys.SATIP_PORT, srv.port.toString())
                    satipHost = srv.host
                    satipPort = srv.port.toString()
                    Toast.makeText(context, "Kaydedildi: ${srv.host}", Toast.LENGTH_SHORT).show()
                }) { Text("Kullan: ${srv.host}") }
            }
        }

        Spacer(Modifier.height(14.dp))

        SectionCard(title = "GenDL Scripti (Ozel Dilimiz)") {
            Text(
                "Kendi dilimizde yazilmis scriptle uydu/frekans/kanal tanimlarini tek dosyada yukleyin. " +
                    "Ornek: samples/ornek.genuz (bkz. docs/GENUZ-ALTYAPI.md).",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 18.sp
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                genDlLauncher.launch(arrayOf("*/*"))
            }) { Text(".genuz Scripti Yukle") }
            if (genInfo.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(genInfo, fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary)
            }
        }

        Spacer(Modifier.height(14.dp))

        SectionCard(title = "GenLP Sunucusu (Ozel Protokol, TCP 9090)") {
            Text(
                "Tablet-TV arasi ozel binary protokolumuz. TV tarafindaki istemci " +
                    "(ornek istemci mantigi repoda: tools/genlp.py) bu porta baglanir; " +
                    "kanal listesi ve TS akisi ozel cercevelerle tasinir.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 18.sp
            )
            Spacer(Modifier.height(8.dp))
            Row {
                Button(onClick = {
                    val ok = state.genLpServer.start()
                    genLpRunning = state.genLpServer.running
                    genInfo = if (ok) "GenLP calisiyor (port 9090)." else "GenLP acilamadi (port mesgul?)."
                }) { Text("GenLP Baslat") }
                Spacer(Modifier.width(10.dp))
                Button(onClick = {
                    state.genLpServer.stop()
                    genLpRunning = false
                    genInfo = "GenLP durduruldu."
                }) { Text("Durdur") }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                if (genLpRunning) "Durum: GenLP calisiyor (TCP 9090)" else "Durum: GenLP kapali",
                fontSize = 13.sp, fontWeight = FontWeight.Bold
            )
        }

        Spacer(Modifier.height(14.dp))

        SectionCard(title = "FM Radyo (Kulaklik Anteniyle)") {
            Text(
                "Cihazda FM cipi varsa kulaklik kablosu anten gorevi gorur ve internetsiz " +
                    "FM yayinlari alinir. Uydu TV bandi farklidir; FM yalnizca radyo kanallarini alir.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 18.sp
            )
            Spacer(Modifier.height(8.dp))
            Row {
                Button(onClick = {
                    fmInfo = FmRadioHelper.describe(context)
                }) { Text("Destegi Denetle") }
                Spacer(Modifier.width(10.dp))
                Button(onClick = {
                    fmInfo = FmRadioHelper.openFmApp(context)
                }) { Text("FM Radyoyu Ac") }
            }
            if (fmInfo.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(fmInfo, fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary, lineHeight = 17.sp)
            }
        }

        Spacer(Modifier.height(14.dp))

        SectionCard(title = "Android TV Ana Ekranı") {
            Text(
                "Kanal listenizi Android TV / Google TV ana ekranında \"Gen Uydu\" kanalı olarak kartlar halinde gösterir. " +
                    "Karta dokununca uygulama açılır ve o kanal oynar. İnternet gerekmez; yayınlar yerel ağdan gelir.",
                fontSize = 13.sp
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                Thread {
                    val result = TvHomePublisher.publish(context, state.channels)
                    mainHandler.post { tvHomeInfo = result.message }
                }.apply { isDaemon = true; name = "tv-publish" }.start()
            }) { Text("Ana Ekrana Yayınla") }
            if (tvHomeInfo.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(tvHomeInfo, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        SectionCard(title = "RTL-SDR USB Alıcısı (Canlı Spektrum)") {
            Text(
                "USB RTL2832U çubuğu + LNB akışıyla uydu IF bandının (950–2150 MHz) canlı spektrumunu tarar ve " +
                    "sinyal taşıyan frekansları bulur. Kendi DVB-S2 çekirdeğimiz (v5/v6) düşük hızlı " +
                    "taşıyıcılarda IQ'yu doğrudan çözüp yayını internetsiz oynatır; kanal çözümlemesi " +
                    "SAT>IP/USB tuner yoluyla da yapılır.",
                fontSize = 13.sp
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                sdrDevices = UsbTunerManager.listCandidateDevices(context)
                sdrInfo = if (sdrDevices.isEmpty()) "USB cihaz bulunamadı. OTG adaptörü takın."
                else "${sdrDevices.size} USB cihaz listelendi; birini seçin."
            }) { Text("RTL-SDR Cihazlarını Listele") }
            for (dev in sdrDevices) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = sdrSelected == dev, onClick = { sdrSelected = dev })
                    Text(
                        UsbTunerManager.describe(dev) + if (RtlSdrDriver.isRtlSdr(dev)) " · RTL2832U" else "",
                        fontSize = 13.sp
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Button(onClick = {
                val dev = sdrSelected
                if (dev == null) {
                    sdrInfo = "Önce cihaz seçin."
                } else {
                    UsbTunerManager.requestPermission(context, dev) { granted ->
                        if (!granted) {
                            mainHandler.post { sdrInfo = "USB izni verilmedi." }
                        } else {
                            mainHandler.post { sdrInfo = "Bağlanılıyor ve test ediliyor..." }
                            Thread {
                                val msg = testRtlSdrDevice(context, dev)
                                mainHandler.post { sdrInfo = msg }
                            }.apply { isDaemon = true; name = "sdr-test" }.start()
                        }
                    }
                }
            }) { Text("Bağlan ve Test Et") }
            Spacer(Modifier.height(6.dp))
            Button(onClick = {
                val dev = sdrSelected
                if (dev == null) {
                    sdrInfo = "Önce cihaz seçin."
                } else {
                    UsbTunerManager.requestPermission(context, dev) { granted ->
                        if (!granted) {
                            mainHandler.post { sdrInfo = "USB izni verilmedi." }
                        } else {
                            mainHandler.post { sdrInfo = state.startNativeLiveTv(dev) }
                        }
                    }
                }
            }) { Text("Kendi Alıcıyla Canlı Yayın (İnternetsiz)") }
            Spacer(Modifier.height(6.dp))
            Button(onClick = {
                state.stopNativeLive()
                sdrInfo = "Canlı yayın durduruldu."
            }) { Text("Canlı Yayını Durdur") }
            if (sdrInfo.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(sdrInfo, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        SectionCard(title = "Hakkında ve Önemli Bilgi") {
            Text(
                "Gen Uydu v1.0 — internetsiz çalışan Android uydu alıcı yazılımı.\n\n" +
                    "Donanım gerçeği: Tablet tek başına uydu sinyali (Ku bandı) alamaz; " +
                    "bunun için çanak anten + LNB + DVB-S2 tuner gerekir. Bu uygulama üç yolla çalışır:\n" +
                    "1) Sanal tarama: hazır frekanslar ve liste yönetimi (tünersiz deneme).\n" +
                    "2) SAT>IP: evdeki tuner sunucusundan LAN üzerinden gerçek yayın.\n" +
                    "3) USB tuner: desteklenen USB DVB-S2 cihazdan doğrudan TS akışı.\n" +
                    "Ayrıca .ts dosyalarını çözümleyerek kanal listesi çıkarabilir.\n\n" +
                    "TV bağlantısı: Uygulamayı Android TV kutusunda/tablette çalıştırıp " +
                    "HDMI/Chromecast ile televizyona aktarabilirsiniz. Frekanslar zamanla " +
                    "değişebilir; güncel listeler için yayıncıların duyurularına bakın.",
                fontSize = 13.sp, lineHeight = 19.sp
            )
        }
    }
}
