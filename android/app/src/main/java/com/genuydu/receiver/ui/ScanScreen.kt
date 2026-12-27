package com.genuydu.receiver.ui

import android.hardware.usb.UsbDevice
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.genuydu.receiver.data.SettingsKeys
import com.genuydu.receiver.domain.ScanEngine
import com.genuydu.receiver.domain.ScanProgress
import com.genuydu.receiver.domain.ScanProvider
import com.genuydu.receiver.usb.UsbTsStream
import com.genuydu.receiver.usb.UsbTunerManager
import com.genuydu.receiver.domain.SdrLiveScanner

@Composable
fun ScanScreen(state: ReceiverState) {
    val context = LocalContext.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var provider by remember { mutableStateOf(ScanProvider.VIRTUAL) }
    var satelliteId by remember { mutableStateOf<Long?>(null) }
    var checkedTpIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var initialized by remember { mutableStateOf(false) }

    var running by remember { mutableStateOf(false) }
    var progressText by remember { mutableStateOf("") }
    var progressFound by remember { mutableStateOf(0) }
    var progressCurrent by remember { mutableStateOf("") }

    var tsFileUri by remember { mutableStateOf<Uri?>(null) }
    var tsFileName by remember { mutableStateOf("") }

    var satipHost by remember {
        mutableStateOf(state.db.getSetting(SettingsKeys.SATIP_HOST, "192.168.1.50"))
    }
    var satipPort by remember {
        mutableStateOf(state.db.getSetting(SettingsKeys.SATIP_PORT, "554"))
    }

    var usbDevices by remember { mutableStateOf<List<UsbDevice>>(emptyList()) }
    var usbSelected by remember { mutableStateOf<UsbDevice?>(null) }
    var usbStatus by remember { mutableStateOf("") }

    var iqUri by remember { mutableStateOf<Uri?>(null) }
    var iqName by remember { mutableStateOf("") }
    var iqFs by remember { mutableStateOf("4800000") }
    var iqLo by remember { mutableStateOf(10600) }

    if (!initialized && state.satellites.isNotEmpty()) {
        val turksat = state.satellites.firstOrNull { it.name.contains("Türksat", ignoreCase = true) }
            ?: state.satellites.first()
        satelliteId = turksat.id
        checkedTpIds = state.transponders.filter { it.satelliteId == turksat.id }.map { it.id }.toSet()
        initialized = true
    }

    val engine = remember(state.db) { ScanEngine(state.db) }

    fun onEngineProgress(p: ScanProgress) {
        mainHandler.post {
            progressText = p.message
            progressFound = p.foundChannels
            progressCurrent = p.currentTransponder
            if (!p.running) {
                running = false
                state.db.setSetting(SettingsKeys.SATIP_HOST, satipHost)
                state.db.setSetting(SettingsKeys.SATIP_PORT, satipPort)
                state.refresh()
            }
        }
    }

    val tsPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            tsFileUri = uri
            tsFileName = uri.lastPathSegment ?: "secili.ts"
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
    }

    val iqPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            iqUri = uri
            iqName = uri.lastPathSegment ?: "secili.raw"
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
    }

    val selectedTps = state.transponders.filter { it.id in checkedTpIds }

    fun startLiveSdr(dev: UsbDevice) {
        if (running) return
        running = true
        progressText = "Canlı SDR taraması başlıyor..."
        progressFound = 0
        progressCurrent = ""
        val scanner = SdrLiveScanner(state.db)
        scanner.scanBand(
            context, dev, satelliteId,
            externalCancelled = engine.cancelled,
            onProgress = { p -> onEngineProgress(p) }
        )
    }

    fun startScan() {
        if (running) return
        if (selectedTps.isEmpty() && provider != ScanProvider.SDR_IQ) {
            Toast.makeText(context, "Önce en az bir frekans seçin", Toast.LENGTH_SHORT).show()
            return
        }
        engine.resetCancel()
        running = true
        progressFound = 0
        when (provider) {
            ScanProvider.VIRTUAL -> engine.scanVirtual(selectedTps) { onEngineProgress(it) }
            ScanProvider.TS_FILE -> {
                val uri = tsFileUri
                if (uri == null) {
                    Toast.makeText(context, "Önce .ts dosyası seçin", Toast.LENGTH_SHORT).show()
                    running = false
                    return
                }
                val stream = context.contentResolver.openInputStream(uri)
                if (stream == null) {
                    Toast.makeText(context, "Dosya açılamadı", Toast.LENGTH_SHORT).show()
                    running = false
                    return
                }
                engine.scanTsFile(context, selectedTps.first(), uri, stream) { onEngineProgress(it) }
            }
            ScanProvider.SATIP -> engine.scanSatIp(
                selectedTps, satipHost.trim(), satipPort.toIntOrNull() ?: 554
            ) { onEngineProgress(it) }
            ScanProvider.USB -> {
                val dev = usbSelected
                if (dev == null) {
                    Toast.makeText(context, "Önce USB cihaz seçin", Toast.LENGTH_SHORT).show()
                    running = false
                    return
                }
                if (!UsbTunerManager.hasPermission(context, dev)) {
                    UsbTunerManager.requestPermission(context, dev) { granted ->
                        mainHandler.post {
                            if (!granted) {
                                running = false
                                Toast.makeText(context, "USB izni verilmedi", Toast.LENGTH_SHORT).show()
                            } else {
                                val stream = UsbTsStream(context, dev)
                                state.usbStream = stream
                                engine.scanUsb(selectedTps, stream) { onEngineProgress(it) }
                            }
                        }
                    }
                    return
                }
                val stream = UsbTsStream(context, dev)
                state.usbStream = stream
                engine.scanUsb(selectedTps, stream) { onEngineProgress(it) }
            }
            ScanProvider.SDR_IQ -> {
                val uri = iqUri
                val satId = satelliteId
                if (uri == null || satId == null) {
                    Toast.makeText(context, "Önce IQ dosyası seçin ve 2. adımda uyduyu işaretleyin", Toast.LENGTH_SHORT).show()
                    running = false
                    return
                }
                val stream = context.contentResolver.openInputStream(uri)
                if (stream == null) {
                    Toast.makeText(context, "IQ dosyası açılamadı", Toast.LENGTH_SHORT).show()
                    running = false
                    return
                }
                val fs = iqFs.toDoubleOrNull() ?: 4_800_000.0
                engine.scanIqFile(stream, satId, iqLo, fs) { onEngineProgress(it) }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Text("Kanal Tarama", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text(
            "Frekansları seçin, kaynağı belirleyin, taramayı başlatın. " +
                "Sanal tarama tünersiz çalışır; gerçek yayın için SAT>IP ya da USB tuner gerekir.",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            lineHeight = 18.sp
        )
        Spacer(Modifier.height(16.dp))

        SectionCard(title = "1 · Tarama Kaynağı") {
            ProviderRow("Sanal Tarama (tünersiz örnek)", provider == ScanProvider.VIRTUAL) {
                provider = ScanProvider.VIRTUAL
            }
            Text(
                "Hazır frekans listesindeki kanalları oluşturur. İlk deneme için idealdir.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(6.dp))
            ProviderRow("TS Dosyası (internetsiz, gerçek çözümleme)", provider == ScanProvider.TS_FILE) {
                provider = ScanProvider.TS_FILE
            }
            if (provider == ScanProvider.TS_FILE) {
                Text(
                    if (tsFileName.isBlank()) "Dosya seçilmedi." else "Seçili dosya: $tsFileName",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(onClick = {
                    tsPicker.launch(arrayOf("video/mp2t", "application/octet-stream", "*/*"))
                }) { Text(".ts Dosyası Seç") }
            }
            Spacer(Modifier.height(6.dp))
            ProviderRow("SAT>IP (evdeki sunucu, LAN)", provider == ScanProvider.SATIP) {
                provider = ScanProvider.SATIP
            }
            if (provider == ScanProvider.SATIP) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = satipHost, onValueChange = { satipHost = it },
                        label = { Text("Sunucu IP") }, singleLine = true, modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(
                        value = satipPort, onValueChange = { satipPort = it.filter { c -> c.isDigit() } },
                        label = { Text("Port") }, singleLine = true, modifier = Modifier.width(110.dp)
                    )
                }
                Text(
                    "Evdeki SAT>IP sunucusuna (tunerli kutu/router) aynı Wi-Fi'dan bağlanılır. İnternet gerekmez.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(6.dp))
            ProviderRow("USB Tuner (desteklenen cihazlarda)", provider == ScanProvider.USB) {
                provider = ScanProvider.USB
            }
            Spacer(Modifier.height(6.dp))
            ProviderRow("SDR / IQ Dosyası (sinyal bulma)", provider == ScanProvider.SDR_IQ) {
                provider = ScanProvider.SDR_IQ
            }
            if (provider == ScanProvider.SDR_IQ) {
                Text(
                    "LNB IF spektrumunun IQ kaydı (.raw/.iq): taşıyıcılar bulunur, " +
                        "frekanslar 2. adımdaki uyduya transponder olarak eklenir.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = {
                        iqPicker.launch(arrayOf("*/*"))
                    }) { Text("IQ Dosyası Seç") }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        if (iqName.isBlank()) "Dosya seçilmedi." else iqName,
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = iqFs, onValueChange = { iqFs = it.filter { c -> c.isDigit() } },
                        label = { Text("Örnekleme hızı fs (Hz)") }, singleLine = true,
                        modifier = Modifier.width(190.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    ChipRowItem("LO 9750", iqLo == 9750) { iqLo = 9750 }
                    Spacer(Modifier.width(6.dp))
                    ChipRowItem("LO 10600", iqLo == 10600) { iqLo = 10600 }
                }
                Text(
                    "Örnek: samples/ornek-iq.raw (fs=4800000, LO=10600).",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (provider == ScanProvider.USB) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = {
                        usbDevices = UsbTunerManager.listCandidateDevices(context)
                        usbStatus = if (usbDevices.isEmpty())
                            "USB tuner bulunamadı. OTG adaptörü ve desteklenen cihaz gerekli."
                        else "${usbDevices.size} cihaz listelendi; birini seçin."
                    }) { Text("Cihazları Listele") }
                    Spacer(Modifier.width(10.dp))
                    usbSelected?.let { dev ->
                        Text(UsbTunerManager.describe(dev), fontSize = 12.sp)
                    }
                }
                for (dev in usbDevices) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = usbSelected == dev,
                            onClick = { usbSelected = dev }
                        )
                        Text(UsbTunerManager.describe(dev), fontSize = 13.sp)
                    }
                }
                if (usbStatus.isNotBlank()) {
                    Text(usbStatus, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(8.dp))
                Button(onClick = {
                    val dev = usbSelected
                    if (dev == null) {
                        Toast.makeText(context, "Önce RTL-SDR cihazı seçin", Toast.LENGTH_SHORT).show()
                    } else if (running) {
                        Toast.makeText(context, "Tarama sürüyor", Toast.LENGTH_SHORT).show()
                    } else if (!UsbTunerManager.hasPermission(context, dev)) {
                        UsbTunerManager.requestPermission(context, dev) { granted ->
                            if (granted) startLiveSdr(dev)
                            else Toast.makeText(context, "USB izni verilmedi", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        startLiveSdr(dev)
                    }
                }) { Text("Canlı SDR Spektrum Tara (LNB IF)") }
                Text(
                    "RTL-SDR + LNB akışı gerekir. Bulunan taşıyıcılar frekans listesine eklenir (LO=10.6 GHz varsayımı). " +
                        "Bu yol sinyali bulur; kanalları SAT>IP/USB taramasıyla çözün.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        SectionCard(title = "2 · Frekanslar (Transponderlar)") {
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                state.satellites.forEach { sat ->
                    ChipRowItem(
                        label = "${sat.name} ${sat.position}",
                        selected = satelliteId == sat.id,
                        onClick = {
                            satelliteId = sat.id
                            checkedTpIds = state.transponders
                                .filter { it.satelliteId == sat.id }.map { it.id }.toSet()
                        }
                    )
                    Spacer(Modifier.width(6.dp))
                }
            }
            Spacer(Modifier.height(8.dp))
            val tpsOfSat = state.transponders.filter { it.satelliteId == satelliteId }
            if (tpsOfSat.isEmpty()) {
                Text(
                    "Bu uyduda frekans yok. Frekanslar sekmesinden ekleyin ya da hazır frekansları yükleyin.",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Tümünü seç/kaldır:", fontSize = 13.sp)
                    Checkbox(
                        checked = tpsOfSat.all { it.id in checkedTpIds },
                        onCheckedChange = { checked ->
                            checkedTpIds = if (checked) tpsOfSat.map { it.id }.toSet() else emptySet()
                        }
                    )
                    Text("${selectedTps.size} frekans seçili", fontSize = 13.sp)
                }
                for (tp in tpsOfSat) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = tp.id in checkedTpIds,
                            onCheckedChange = { checked ->
                                checkedTpIds = if (checked) checkedTpIds + tp.id else checkedTpIds - tp.id
                            }
                        )
                        Text(tp.displayName, fontSize = 14.sp)
                        Text(
                            "  FEC ${tp.fec.label}",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        SectionCard(title = "3 · Tarama") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { startScan() }) {
                    Text(if (running) "Taranıyor..." else "Taramayı Başlat")
                }
                Spacer(Modifier.width(10.dp))
                if (running) {
                    Button(onClick = { engine.cancel() }) { Text("İptal Et") }
                }
            }
            Spacer(Modifier.height(10.dp))
            if (running || progressText.isNotBlank()) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
            }
            if (progressCurrent.isNotBlank()) {
                Text("Şu an: $progressCurrent", fontSize = 13.sp)
            }
            Text("Bulunan: $progressFound kanal", fontSize = 13.sp)
            if (progressText.isNotBlank()) {
                Text(progressText, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ProviderRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}
