package com.genuydu.receiver.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.PlayerView
import com.genuydu.receiver.data.SourceType

@Composable
fun LiveTvScreen(state: ReceiverState) {
    val channels = state.channels
    val current = state.currentChannel

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        val wide = maxWidth > 720.dp
        if (wide) {
            Row(modifier = Modifier.fillMaxSize()) {
                PlayerArea(
                    state = state,
                    modifier = Modifier.weight(1f).fillMaxHeight()
                )
                ControlPanel(
                    state = state,
                    modifier = Modifier.width(340.dp).fillMaxHeight()
                )
            }
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                PlayerArea(
                    state = state,
                    modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                )
                ControlPanel(
                    state = state,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    compact = true
                )
            }
        }
    }

    state.pendingChannel?.let { ch ->
        PinDialog(
            channel = ch,
            onDismiss = { state.cancelPin() },
            onUnlock = { pin -> state.unlockAndPlay(pin) }
        )
    }
    // referanslar: bos liste uyarisini bastir (ekranlar bos duruma hazirlidir)
    if (channels.isEmpty() && current == null) {
        // Tablo bos; kullaniciya Tarama/Frekanslar sekmeleri yol gosterir.
    }
}

@Composable
private fun PlayerArea(state: ReceiverState, modifier: Modifier = Modifier) {
    val current = state.currentChannel
    Box(modifier = modifier.background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = state.player.player
                    useController = false
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        if (!state.hasRealMedia) {
            // Sanal mod karti: sahte goruntu yerine durust bilgi.
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    "GEN UYDU",
                    fontSize = 13.sp,
                    letterSpacing = 4.sp,
                    color = MaterialTheme.colorScheme.secondary,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    current?.name ?: "Kanal secilmedi",
                    fontSize = 40.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                val tp = current?.let { state.transponderOf(it) }
                val sat = current?.let { state.satelliteOf(it) }
                Spacer(Modifier.height(8.dp))
                Text(
                    buildString {
                        sat?.let { append("${it.name} ${it.position}  ") }
                        tp?.let { append("·  ${it.freqMhz} MHz ${it.polarization.name} ${it.symbolRate}") }
                    },
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!current?.nowEvent.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(current!!.nowEvent, fontSize = 15.sp, color = Color.White)
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    if (current?.source == SourceType.USB)
                        "USB akışı için panelden \"USB Akışını Başlat\" düğmesini kullanın."
                    else
                        "Sanal Mod: Tuner bağlı değil. Gerçek yayın için USB DVB-S2 tuner " +
                            "ya da evdeki SAT>IP sunucusu gerekir; Tarama ekranından bağlayın.",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 32.dp),
                    lineHeight = 19.sp
                )
                if (current?.source == SourceType.USB && state.usbStream != null) {
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { state.playUsbNow() }) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                        Text(" USB Akisini Baslat")
                    }
                }
            }
        }

        // Kanal bilgi bandi (ekranin altinda)
        current?.let { ch ->
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(Color(0xCC000000))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    ch.number.toString(),
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.secondary
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(ch.name, fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        if (ch.locked) {
                            Spacer(Modifier.width(8.dp))
                            Icon(Icons.Filled.Lock, contentDescription = "Kilitli", tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(17.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        SourceBadge(ch.source)
                        if (ch.favorite) {
                            Spacer(Modifier.width(6.dp))
                            Icon(Icons.Filled.Star, contentDescription = "Favori", tint = Color(0xFFFFB300), modifier = Modifier.size(18.dp))
                        }
                    }
                    val sub = listOfNotNull(
                        ch.provider.ifBlank { null },
                        ch.nowEvent.ifBlank { null }
                    ).joinToString(" · ")
                    if (sub.isNotBlank()) {
                        Text(sub, fontSize = 13.sp, color = Color(0xFFC7D2E4))
                    }
                }
            }
        }
    }
}

@Composable
private fun ControlPanel(state: ReceiverState, modifier: Modifier = Modifier, compact: Boolean = false) {
    val current = state.currentChannel
    var typed by remember { mutableStateOf("") }
    Column(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surface)
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = { state.channelDown() },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Önceki kanal")
                Text(" Kanal -")
            }
            OutlinedButton(
                onClick = { state.channelUp() },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Sonraki kanal")
                Text(" Kanal +")
            }
            IconButton(onClick = { current?.let { state.toggleFavorite(it) } }) {
                Icon(
                    Icons.Filled.Star,
                    contentDescription = "Favori",
                    tint = if (current?.favorite == true) Color(0xFFFFB300) else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = { state.refresh() }) {
                Icon(Icons.Filled.Refresh, contentDescription = "Yenile")
            }
        }

        if (!compact) {
            Spacer(Modifier.height(10.dp))
            // Kumanda tus takimi
            Text(
                "Kumanda ile kanal numarası:",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            val rows = listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9"),
                listOf("C", "0", "OK")
            )
            for (row in rows) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    for (key in row) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
                                .clickable {
                                    when (key) {
                                        "C" -> typed = ""
                                        "OK" -> {
                                            typed.toIntOrNull()?.let { state.selectByNumber(it) }
                                            typed = ""
                                        }
                                        else -> typed = (typed + key).take(3)
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                key,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            if (typed.isNotEmpty()) {
                Text(
                    "Kanal: $typed  (OK ile git)",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.secondary,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(6.dp))
            }
        }

        Text(
            "Kanallar (${state.channels.size})",
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(6.dp))
        if (state.channels.isEmpty()) {
            Text(
                "Henüz kanal yok. \"Tarama\" sekmesinden frekansları tarayın " +
                    "(internetsiz sanal tarama hazır listeyle çalışır).",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 18.sp
            )
        } else {
            LazyColumn(modifier = Modifier.weight(1f)) {
                items(state.channels, key = { it.id }) { ch ->
                    val selected = ch.id == current?.id
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                                else Color.Transparent,
                                RoundedCornerShape(8.dp)
                            )
                            .clickable { state.selectChannel(ch) }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            ch.number.toString(),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.width(40.dp)
                        )
                        Column(Modifier.weight(1f)) {
                            Text(ch.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            if (ch.provider.isNotBlank() || ch.nowEvent.isNotBlank()) {
                                Text(
                                    listOfNotNull(ch.provider.ifBlank { null }, ch.nowEvent.ifBlank { null })
                                        .joinToString(" · "),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (ch.locked) {
                            Icon(Icons.Filled.Lock, contentDescription = "Kilitli", modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(6.dp))
                        }
                        SourceBadge(ch.source)
                    }
                }
            }
        }
    }
}
