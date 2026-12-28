package com.genuydu.receiver.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.genuydu.receiver.data.Channel

/**
 * Kanal listesi — forma göre uyarlanır:
 *  - TV: büyük odaklı kartlar (ölçek + kenarlık), overscan payı, D-pad odaklı.
 *  - Tablet: uyarlanabilir kart ızgarası + arama.
 *  - Telefon: yoğun liste satırları (favori/kilit/sil düğmeleriyle).
 */
@Composable
fun ChannelsScreen(state: ReceiverState, onPlay: () -> Unit) {
    val context = LocalContext.current
    val form = remember(context) { formFactorOf(context) }
    val tv = form == FormFactor.TV
    var query by remember { mutableStateOf("") }
    var favoritesOnly by remember { mutableStateOf(false) }
    var toDelete by remember { mutableStateOf<Channel?>(null) }

    val filtered = state.channels.filter { ch ->
        (!favoritesOnly || ch.favorite) &&
            (query.isBlank() || ch.name.contains(query, ignoreCase = true) ||
                ch.provider.contains(query, ignoreCase = true) ||
                ch.number.toString() == query.trim())
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                horizontal = form.edgePaddingDp.dp,
                vertical = if (tv) 28.dp else 16.dp
            )
    ) {
        Text(
            "Kanallar",
            fontSize = if (tv) 40.sp else 24.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            if (tv) {
                "${state.channels.size} kanal · yön tuşlarıyla gezin, OK ile izle"
            } else {
                "${state.channels.size} kanal · dokunarak izle, yıldız ile favorile, kilit ile koru"
            },
            fontSize = if (tv) 18.sp else 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(if (tv) 20.dp else 12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!tv) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Kanal ara (ad, yayinci veya numara)") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "Ara") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(10.dp))
            }
            ChipRowItem("Favoriler", favoritesOnly) { favoritesOnly = !favoritesOnly }
        }
        Spacer(Modifier.height(if (tv) 16.dp else 12.dp))

        if (filtered.isEmpty()) {
            Text(
                "Listede kanal yok. Tarama sekmesinden internetsiz sanal tarama yapabilir " +
                    "ya da Frekanslar sekmesinden hazır frekansları yükleyip tarayabilirsiniz.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = if (tv) 20.sp else 14.sp,
                lineHeight = if (tv) 28.sp else 20.sp
            )
        } else if (form == FormFactor.PHONE) {
            PhoneChannelList(
                state = state,
                channels = filtered,
                modifier = Modifier.weight(1f),
                onPlayChannel = { ch ->
                    state.selectChannel(ch)
                    onPlay()
                },
                onDelete = { toDelete = it }
            )
        } else {
            ChannelGrid(
                state = state,
                channels = filtered,
                tv = tv,
                modifier = Modifier.weight(1f),
                onPlayChannel = { ch ->
                    state.selectChannel(ch)
                    onPlay()
                }
            )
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

private fun channelSubtitle(state: ReceiverState, ch: Channel): String = buildString {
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
}

private fun initialsOf(name: String): String =
    name.split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
        .take(2)
        .joinToString("") { it.first().uppercase() }
        .ifEmpty { "?" }

private fun cardPalette(id: Long): List<Color> {
    val palettes = listOf(
        listOf(Color(0xFF1565C0), Color(0xFF4FC3F7)),
        listOf(Color(0xFF6A1B9A), Color(0xFFBA68C8)),
        listOf(Color(0xFFEF6C00), Color(0xFFFFB300)),
        listOf(Color(0xFF00897B), Color(0xFF4DB6AC)),
        listOf(Color(0xFFC62828), Color(0xFFEF5350))
    )
    val idx = ((id % palettes.size) + palettes.size) % palettes.size
    return palettes[idx.toInt()]
}

/** TV/tablet kart ızgarası: odak ölçeği + turuncu kenarlık, D-pad ile gezinme. */
@Composable
private fun ChannelGrid(
    state: ReceiverState,
    channels: List<Channel>,
    tv: Boolean,
    modifier: Modifier = Modifier,
    onPlayChannel: (Channel) -> Unit
) {
    val firstRequester = remember { FocusRequester() }
    val firstId = channels.firstOrNull()?.id
    LaunchedEffect(firstId) {
        if (tv) runCatching { firstRequester.requestFocus() }
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = if (tv) 260.dp else 176.dp),
        horizontalArrangement = Arrangement.spacedBy(if (tv) 24.dp else 14.dp),
        verticalArrangement = Arrangement.spacedBy(if (tv) 24.dp else 14.dp),
        modifier = modifier
    ) {
        gridItems(channels, key = { it.id }) { ch ->
            val isFirst = ch.id == firstId
            ChannelCard(
                state = state,
                ch = ch,
                tv = tv,
                modifier = if (isFirst) Modifier.focusRequester(firstRequester) else Modifier,
                onClick = { onPlayChannel(ch) }
            )
        }
    }
}

@Composable
private fun ChannelCard(
    state: ReceiverState,
    ch: Channel,
    tv: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val selected = ch.id == state.currentChannel?.id
    var focused by remember(ch.id) { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.07f else 1f, label = "cardScale")
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .background(
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                else MaterialTheme.colorScheme.surface,
                shape
            )
            .border(
                if (focused) 3.dp else 0.dp,
                if (focused) MaterialTheme.colorScheme.secondary else Color.Transparent,
                shape
            )
            .clickable { onClick() }
            .padding(if (tv) 18.dp else 14.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (tv) 104.dp else 72.dp)
                .background(Brush.horizontalGradient(cardPalette(ch.id)), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                initialsOf(ch.name),
                fontSize = if (tv) 42.sp else 28.sp,
                fontWeight = FontWeight.Black,
                color = Color.White
            )
            Text(
                ch.number.toString(),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp),
                fontSize = if (tv) 20.sp else 14.sp,
                fontWeight = FontWeight.Black,
                color = Color.White.copy(alpha = 0.85f)
            )
            if (selected) {
                Text(
                    "İZLENİYOR",
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(10.dp),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                ch.name,
                modifier = Modifier.weight(1f),
                fontSize = if (tv) 22.sp else 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            SourceBadge(ch.source)
        }
        val sub = channelSubtitle(state, ch)
        if (sub.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                sub,
                fontSize = if (tv) 14.sp else 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (ch.nowEvent.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                ch.nowEvent,
                fontSize = if (tv) 15.sp else 13.sp,
                color = MaterialTheme.colorScheme.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (ch.favorite) {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.Star,
                    contentDescription = "Favori",
                    tint = Color(0xFFFFB300),
                    modifier = Modifier.size(if (tv) 18.dp else 14.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    "Favori",
                    fontSize = if (tv) 14.sp else 12.sp,
                    color = Color(0xFFFFB300)
                )
            }
        }
    }
}

/** Telefon listesi: yoğun satırlar + favori/kilit/sil işlemleri. */
@Composable
private fun PhoneChannelList(
    state: ReceiverState,
    channels: List<Channel>,
    modifier: Modifier = Modifier,
    onPlayChannel: (Channel) -> Unit,
    onDelete: (Channel) -> Unit
) {
    LazyColumn(modifier = modifier.fillMaxWidth()) {
        items(channels, key = { it.id }) { ch ->
            val selected = ch.id == state.currentChannel?.id
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                        else MaterialTheme.colorScheme.surface,
                        RoundedCornerShape(10.dp)
                    )
                    .clickable { onPlayChannel(ch) }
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
                    val sub = channelSubtitle(state, ch)
                    if (sub.isNotBlank()) {
                        Text(sub, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (ch.nowEvent.isNotBlank()) {
                        Text(ch.nowEvent, fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary)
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
                IconButton(onClick = { onDelete(ch) }) {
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
