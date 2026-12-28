package com.genuydu.receiver

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.genuydu.receiver.data.BundledChannels
import com.genuydu.receiver.data.UyduDb
import com.genuydu.receiver.ui.ChannelsScreen
import com.genuydu.receiver.ui.FormFactor
import com.genuydu.receiver.ui.FmRadioScreen
import com.genuydu.receiver.ui.GenUyduTheme
import com.genuydu.receiver.ui.LiveTvScreen
import com.genuydu.receiver.ui.ReceiverState
import com.genuydu.receiver.ui.ScanScreen
import com.genuydu.receiver.ui.SettingsScreen
import com.genuydu.receiver.ui.SourceBadge
import com.genuydu.receiver.ui.TranspondersScreen
import com.genuydu.receiver.ui.formFactorOf
import com.genuydu.receiver.ui.isLargeScreen
import com.genuydu.receiver.data.SourceType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.content.Intent
import android.net.Uri

private enum class Tab(val label: String) {
    LIVE("Canlı TV"),
    CHANNELS("Kanallar"),
    SCAN("Tarama"),
    FREQUENCIES("Frekanslar"),
    RADIO("Radyo"),
    SETTINGS("Ayarlar")
}

private fun tabIcon(t: Tab): ImageVector = when (t) {
    Tab.LIVE -> Icons.Filled.Home
    Tab.CHANNELS -> Icons.Filled.List
    Tab.SCAN -> Icons.Filled.Search
    Tab.FREQUENCIES -> Icons.Filled.Build
    Tab.RADIO -> Icons.Filled.PlayArrow
    Tab.SETTINGS -> Icons.Filled.Settings
}

class MainActivity : ComponentActivity() {

    /** TV ana ekran kartindan gelen derin baglanti (genuydu://kanal/N veya canli). */
    private val deepLinkUri = mutableStateOf<Uri?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        deepLinkUri.value = intent.data
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        deepLinkUri.value = intent.data
        setContent {
            GenUyduTheme {
                val context = LocalContext.current
                val db = remember { UyduDb(context) }
                val state = remember { ReceiverState(context, db) }
                val form = remember(context) { formFactorOf(context) }
                var tab by rememberSaveable { mutableStateOf(Tab.LIVE) }

                // TV ana ekran kartından gelindiyse ilgili kanalı aç.
                val linkUri = deepLinkUri.value
                LaunchedEffect(linkUri, state.channels.size) {
                    val uri = deepLinkUri.value
                    if (uri != null) {
                        when (uri.host) {
                            "canli" -> {
                                tab = Tab.LIVE
                                deepLinkUri.value = null
                            }
                            "kanal" -> {
                                val no = uri.pathSegments.firstOrNull()?.toIntOrNull()
                                if (no != null && state.channels.isNotEmpty()) {
                                    state.selectByNumber(no)
                                    tab = Tab.LIVE
                                    deepLinkUri.value = null
                                }
                            }
                            else -> deepLinkUri.value = null
                        }
                    }
                }

                LaunchedEffect(Unit) {
                    // İlk açılışta hazır uydu/frekans/kanal listesini yükle (internetsiz).
                    db.seedIfEmpty()
                    // APK icine gomulu dahili yayinlari (assets/yayinlar) kanallara ekle.
                    runCatching { BundledChannels.ensure(context, db) }
                    state.refresh()
                }
                DisposableEffect(Unit) {
                    onDispose { state.release() }
                }

                // Uyarlanabilir iskelet: telefon=alt cubuk, tablet/TV=yan menu.
                // TV'de ust bar gizlenir (kumanda odakli, genis alan birakilir).
                Scaffold(
                    topBar = { if (form != FormFactor.TV) TopBar(state) },
                    bottomBar = {
                        if (form == FormFactor.PHONE) {
                            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                                Tab.entries.forEach { t ->
                                    NavigationBarItem(
                                        selected = tab == t,
                                        onClick = { tab = t },
                                        icon = {
                                            Icon(
                                                tabIcon(t),
                                                contentDescription = t.label
                                            )
                                        },
                                        label = { Text(t.label) }
                                    )
                                }
                            }
                        }
                    }
                ) { padding ->
                    Row(modifier = Modifier.fillMaxSize().padding(padding)) {
                        if (form.isLargeScreen) {
                            NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                                Spacer(Modifier.height(12.dp))
                                Tab.entries.forEach { t ->
                                    NavigationRailItem(
                                        selected = tab == t,
                                        onClick = { tab = t },
                                        icon = {
                                            Icon(
                                                tabIcon(t),
                                                contentDescription = t.label
                                            )
                                        },
                                        label = { Text(t.label) }
                                    )
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background)
                        ) {
                            when (tab) {
                                Tab.LIVE -> LiveTvScreen(state)
                                Tab.CHANNELS -> ChannelsScreen(state) { tab = Tab.LIVE }
                                Tab.SCAN -> ScanScreen(state)
                                Tab.FREQUENCIES -> TranspondersScreen(state)
                                Tab.RADIO -> FmRadioScreen()
                                Tab.SETTINGS -> SettingsScreen(state)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TopBar(state: ReceiverState) {
    val nowText = remember {
        SimpleDateFormat("d MMMM yyyy · HH:mm", Locale("tr", "TR")).format(Date())
    }
    val current = state.currentChannel
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF0B1424))
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Logo kutusu
            Box(
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.secondary, androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    "GEN UYDU",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Black,
                    color = Color(0xFF1A1200),
                    letterSpacing = 1.sp
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    current?.let { "${it.number} · ${it.name}" } ?: "Kanal seçilmedi",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    nowText,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            current?.let { SourceBadge(it.source) }
            Spacer(Modifier.width(10.dp))
            Text(
                "${state.channels.size} kanal",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.width(4.dp))
            if (state.usbStream != null) {
                SourceBadge(SourceType.USB)
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}
