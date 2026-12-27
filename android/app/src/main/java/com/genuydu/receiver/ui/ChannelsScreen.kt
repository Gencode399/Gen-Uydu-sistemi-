package com.genuydu.receiver.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun ChannelsScreen(state: ReceiverState, onPlay: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var favoritesOnly by remember { mutableStateOf(false) }
    var toDelete by remember { mutableStateOf<com.genuydu.receiver.data.Channel?>(null) }

    val filtered = state.channels.filter { ch ->
        (!favoritesOnly || ch.favorite) &&
            (query.isBlank() || ch.name.contains(query, ignoreCase = true) ||
                ch.provider.contains(query, ignoreCase = true) ||
                ch.number.toString() == query.trim())
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text("Kanal Listesi", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text(
            "${state.channels.size} kanal · dokunarak izle, yıldız ile favorile, kilit ile koru",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Kanal ara (ad, yayinci veya numara)") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "Ara") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(10.dp))
            ChipRowItem("Favoriler", favoritesOnly) { favoritesOnly = !favoritesOnly }
        }
        Spacer(Modifier.height(12.dp))

        if (filtered.isEmpty()) {
            Text(
                "Listede kanal yok. Tarama sekmesinden internetsiz sanal tarama yapabilir " +
                    "ya da Frekanslar sekmesinden hazır frekansları yükleyip tarayabilirsiniz.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 20.sp
            )
        } else {
            LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                items(filtered, key = { it.id }) { ch ->
                    val selected = ch.id == state.currentChannel?.id
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                                else MaterialTheme.colorScheme.surface,
                                RoundedCornerShape(10.dp)
                            )
                            .clickable {
                                state.selectChannel(ch)
                                onPlay()
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            ch.number.toString(),
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.width(48.dp)
                        )
                        Column(Modifier.weight(1f)) {
                            Text(ch.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            val sub = buildString {
                                if (ch.provider.isNotBlank()) append(ch.provider)
                                val tp = state.transponderOf(ch)
                                val sat = state.satelliteOf(ch)
                                if (sat != null) {
                                    if (isNotEmpty()) append(" · ")
                                    append("${sat.name} ${sat.position}")
                                }
                                if (tp != null) {
                                    if (isNotEmpty()) append(" · ")
                                    append("${tp.freqMhz} ${tp.polarization.name} ${tp.symbolRate}")
                                }
                                if (ch.nowEvent.isNotBlank()) {
                                    if (isNotEmpty()) append(" · ")
                                    append(ch.nowEvent)
                                }
                            }
                            if (sub.isNotBlank()) {
                                Text(sub, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        SourceBadge(ch.source)
                        Spacer(Modifier.width(6.dp))
                        IconButton(onClick = { state.toggleFavorite(ch) }) {
                            Icon(
                                Icons.Filled.Star,
                                contentDescription = "Favori",
                                tint = if (ch.favorite) Color(0xFFFFB300) else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { state.toggleLocked(ch) }) {
                            Icon(
                                Icons.Filled.Lock,
                                contentDescription = "Kilitle",
                                tint = if (ch.locked) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(onClick = { toDelete = ch }) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = "Sil",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }

    toDelete?.let { ch ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Kanal Silinsin mi?") },
            text = { Text("${ch.number} · ${ch.name} kalıcı olarak silinecek.") },
            confirmButton = {
                TextButton(onClick = {
                    state.deleteChannel(ch)
                    toDelete = null
                }) { Text("Sil") }
            },
            dismissButton = {
                TextButton(onClick = { toDelete = null }) { Text("Vazgec") }
            }
        )
    }

    state.pendingChannel?.let { ch ->
        PinDialog(
            channel = ch,
            onDismiss = { state.cancelPin() },
            onUnlock = { pin -> state.unlockAndPlay(pin) }
        )
    }
}
