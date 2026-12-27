package com.genuydu.receiver.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.genuydu.receiver.data.Fec
import com.genuydu.receiver.data.Polarization
import com.genuydu.receiver.data.Satellite
import com.genuydu.receiver.data.Transponder

@Composable
fun TranspondersScreen(state: ReceiverState) {
    var satelliteId by remember { mutableStateOf<Long?>(null) }
    var showAddSatellite by remember { mutableStateOf(false) }
    var editingTp by remember { mutableStateOf<Transponder?>(null) }
    var showTpEditor by remember { mutableStateOf(false) }
    var newTpSatelliteId by remember { mutableStateOf<Long?>(null) }

    if (satelliteId == null && state.satellites.isNotEmpty()) {
        satelliteId = state.satellites.firstOrNull { it.name.contains("Türksat", ignoreCase = true) }?.id
            ?: state.satellites.first().id
    }
    val selectedSat = state.satellites.firstOrNull { it.id == satelliteId }
    val tps = state.transponders.filter { it.satelliteId == satelliteId }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Text("Uydular ve Frekanslar", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text(
            "Kendi uydunuzu kurun: uydu ekleyin, frekans (transponder) yükleyin. " +
                "Bilgiler cihazda saklanır; internet gerekmez.",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            lineHeight = 18.sp
        )
        Spacer(Modifier.height(14.dp))

        SectionCard(title = "Uydular") {
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                state.satellites.forEach { sat ->
                    ChipRowItem(
                        label = sat.displayName,
                        selected = satelliteId == sat.id,
                        onClick = { satelliteId = sat.id }
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Spacer(Modifier.width(4.dp))
                Button(onClick = { showAddSatellite = true }) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Text(" Uydu Ekle")
                }
            }
            selectedSat?.let { sat ->
                Text(
                    "${sat.name} · Konum ${sat.position} · DiSEqC ${if (sat.diseqc == 0) "yok" else sat.diseqc}",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        SectionCard(title = "Frekanslar (Transponderlar)") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = {
                        newTpSatelliteId = satelliteId
                        editingTp = null
                        showTpEditor = true
                    },
                    enabled = satelliteId != null
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Text(" Frekans Ekle")
                }
                Spacer(Modifier.width(10.dp))
                Button(onClick = {
                    state.db.seedPresets()
                    state.refresh()
                }) { Text("Hazır Frekansları Yükle") }
            }
            Spacer(Modifier.height(10.dp))
            if (tps.isEmpty()) {
                Text(
                    "Bu uyduda frekans yok. \"Frekans Ekle\" ile elle girin " +
                        "(ör. Türksat 11794 V 30000) ya da hazır listeyi yükleyin.",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                for (tp in tps) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(tp.displayName, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                "FEC ${tp.fec.label}" + if (tp.name.isNotBlank()) " · ${tp.name}" else "",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = {
                            editingTp = tp
                            showTpEditor = true
                        }) {
                            Icon(Icons.Filled.Edit, contentDescription = "Düzenle")
                        }
                        IconButton(onClick = {
                            state.db.deleteTransponder(tp.id)
                            state.refresh()
                        }) {
                            Icon(
                                Icons.Filled.Delete, contentDescription = "Sil",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "İpucu: Türksat 42E için TRT paketi 11794 V 30000 3/4, otomatik arama frekansı 12380 V 27500'dür. " +
                    "Frekanslar değişebilir; güncel değeri yayıncı listelerinden doğrulayın.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 17.sp
            )
        }
    }

    if (showAddSatellite) {
        var name by remember { mutableStateOf("") }
        var position by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddSatellite = false },
            title = { Text("Yeni Uydu Ekle") },
            text = {
                Column {
                    OutlinedTextField(
                        value = name, onValueChange = { name = it },
                        label = { Text("Uydu adı (ör. Türksat)") }, singleLine = true
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = position, onValueChange = { position = it },
                        label = { Text("Konum (ör. 42E, 19.2E)") }, singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (name.isNotBlank()) {
                            state.db.insertSatellite(
                                Satellite(name = name.trim(), position = position.trim().ifBlank { "?" })
                            )
                            state.refresh()
                            showAddSatellite = false
                        }
                    }
                ) { Text("Ekle") }
            },
            dismissButton = {
                TextButton(onClick = { showAddSatellite = false }) { Text("Vazgeç") }
            }
        )
    }

    if (showTpEditor) {
        TransponderEditorDialog(
            initial = editingTp,
            onDismiss = { showTpEditor = false },
            onSave = { tp ->
                if (editingTp == null) {
                    state.db.insertTransponder(tp.copy(satelliteId = newTpSatelliteId ?: satelliteId ?: 0))
                } else {
                    state.db.updateTransponder(tp)
                }
                state.refresh()
                showTpEditor = false
            }
        )
    }
}

@Composable
private fun TransponderEditorDialog(
    initial: Transponder?,
    onDismiss: () -> Unit,
    onSave: (Transponder) -> Unit
) {
    var freq by remember { mutableStateOf(initial?.freqMhz?.toString() ?: "") }
    var sr by remember { mutableStateOf(initial?.symbolRate?.toString() ?: "27500") }
    var pol by remember { mutableStateOf(initial?.polarization ?: Polarization.V) }
    var fec by remember { mutableStateOf(initial?.fec ?: Fec.AUTO) }
    var tpName by remember { mutableStateOf(initial?.name ?: "") }
    var error by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Frekans Ekle" else "Frekansı Düzenle") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = freq, onValueChange = { freq = it.filter { c -> c.isDigit() } },
                    label = { Text("Frekans (MHz) — örn. 11794") }, singleLine = true
                )
                Spacer(Modifier.height(8.dp))
                Text("Polarizasyon", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Row {
                    ChipRowItem("Dikey (V)", pol == Polarization.V) { pol = Polarization.V }
                    Spacer(Modifier.width(6.dp))
                    ChipRowItem("Yatay (H)", pol == Polarization.H) { pol = Polarization.H }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = sr, onValueChange = { sr = it.filter { c -> c.isDigit() } },
                    label = { Text("Sembol Oranı (ksym/s) — örn. 30000") }, singleLine = true
                )
                Spacer(Modifier.height(8.dp))
                Text("FEC", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    Fec.entries.forEach { f ->
                        ChipRowItem(f.label, fec == f) { fec = f }
                        Spacer(Modifier.width(6.dp))
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = tpName, onValueChange = { tpName = it },
                    label = { Text("İsim (isteğe bağlı) — örn. TRT Paketi") }, singleLine = true
                )
                if (error.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(error, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val f = freq.toIntOrNull()
                val s = sr.toIntOrNull()
                if (f == null || f !in 950..14000) {
                    error = "Frekans 950-14000 MHz arasında olmalı (Ku bandı genelde 10700-12750)."
                } else if (s == null || s !in 1000..60000) {
                    error = "Sembol oranı 1000-60000 arasında olmalı."
                } else {
                    onSave(
                        Transponder(
                            id = initial?.id ?: 0,
                            satelliteId = initial?.satelliteId ?: 0,
                            freqMhz = f,
                            polarization = pol,
                            symbolRate = s,
                            fec = fec,
                            name = tpName.trim()
                        )
                    )
                }
            }) { Text("Kaydet") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Vazgeç") }
        }
    )
}
