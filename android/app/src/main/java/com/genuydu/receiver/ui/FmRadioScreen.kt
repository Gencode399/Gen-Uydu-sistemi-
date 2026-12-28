package com.genuydu.receiver.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.genuydu.receiver.fm.FmRadioHelper

private fun isHeadsetPlugged(context: Context): Boolean {
    val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        ?: return false
    return runCatching {
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { dev ->
            dev.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
        }
    }.getOrDefault(false)
}

/**
 * Yerel FM API yoklamasi (reflection; dogrudan sinif bagimliligi yok).
 * Cogu cihazda RadioManager ucuncu parti uygulamalara kapalidir; bu
 * durumda guvenilir yol uretici FM uygulamasidir (asagidaki dugme).
 */
private fun probeNativeFm(context: Context): String {
    return try {
        val rm = context.getSystemService("radio")
            ?: return "RadioManager bulunamadi."
        val rmClass = Class.forName("android.hardware.radio.RadioManager")
        val bandFm = runCatching { rmClass.getField("BAND_FM").getInt(null) }
            .getOrDefault(1)
        val method = rm.javaClass.getMethod("listGoodRadioTuners")
        val tuners = method.invoke(rm) as? List<*>
            ?: return "FM modulatoru okunamadi."
        if (tuners.isEmpty()) {
            "FM tuner modulu yok."
        } else {
            val hasFm = tuners.any { tuner ->
                runCatching {
                    tuner!!.javaClass
                        .getMethod("isBandSupported", Int::class.javaPrimitiveType)
                        .invoke(tuner, bandFm) == true
                }.getOrDefault(false)
            }
            if (hasFm) {
                "FM bandi destekleyen modul var; ancak yerel Tuner API cogu cihazda " +
                    "ucuncu uygulamalara kapalidir — asagidaki uretici FM dugmesini kullanin."
            } else {
                "FM bandi destekleyen modul bulunamadi."
            }
        }
    } catch (e: Exception) {
        "Yerel FM API kapali: ${e.javaClass.simpleName}"
    }
}

/**
 * Radyo sekmesi: kulaklik kablo anteni ile gercek FM yayini.
 * Sinyal guclendirme ipuclari + uretici FM uygulamasi baslatma + durum.
 *
 * Dürüst sınır: FM bandı 88–108 MHz'dir; uydu TV (Ku, ~11 GHz) bu yolla
 * alınamaz. Uydu için Wi-Fi üzerinden ev tuneri (SAT>IP) ya da USB
 * tuner gerekir; tabletin kendi çipleri Ku bandını alamaz.
 */
@Composable
fun FmRadioScreen() {
    val context = LocalContext.current
    val form = remember(context) { formFactorOf(context) }
    var headset by remember { mutableStateOf(isHeadsetPlugged(context)) }
    var status by remember { mutableStateOf(FmRadioHelper.describe(context)) }
    var nativeInfo by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                headset = isHeadsetPlugged(context)
            }
        }
        val filter = IntentFilter(AudioManager.ACTION_HEADSET_PLUG)
        runCatching {
            ContextCompat.registerReceiver(
                context, receiver, filter, ContextCompat.RECEIVER_EXPORTED
            )
        }
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                horizontal = form.edgePaddingDp.dp,
                vertical = if (form == FormFactor.TV) 28.dp else 16.dp
            )
    ) {
        Text(
            "FM Radyo",
            fontSize = if (form == FormFactor.TV) 40.sp else 24.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "Kulaklık kablosu anten görevi görür — başka cihaz yok, internet yok. " +
                "Gerçek FM yayınını tabletin kendi FM çipi çeker.",
            fontSize = if (form == FormFactor.TV) 18.sp else 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            lineHeight = if (form == FormFactor.TV) 26.sp else 20.sp
        )
        Spacer(Modifier.height(16.dp))

        // Anten durumu kartı
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(14.dp))
                .padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (headset) "Kulaklık takılı — anten hazır" else "Kulaklık takılı değil",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (headset) Color(0xFF7EE2A0) else Color(0xFFFFB300)
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                if (headset) {
                    "Kablo ne kadar açık ve gergin olursa çekim o kadar iyi olur. " +
                        "Metalik yüzeylere ve şarj kablosuna temas ettirmeyin."
                } else {
                    "Kulaklığı takın: kablo, tabletin FM çipi için anten olur. " +
                        "Bazı cihazlar FM'i yalnızca kulaklık takılıyken açar."
                },
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 19.sp
            )
        }
        Spacer(Modifier.height(14.dp))

        // Cihaz durumu
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(14.dp))
                .padding(16.dp)
        ) {
            Text("Cihaz durumu", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                status,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 20.sp
            )
            nativeInfo?.let { info ->
                Spacer(Modifier.height(8.dp))
                Text(
                    info,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 19.sp
                )
            }
            Spacer(Modifier.height(12.dp))
            Row {
                Button(onClick = { status = FmRadioHelper.openFmApp(context) }) {
                    Text("FM Radyo Uygulamasını Aç")
                }
                Spacer(Modifier.width(10.dp))
                Button(onClick = { nativeInfo = probeNativeFm(context) }) {
                    Text("Dahili FM Denetimi")
                }
            }
        }
        Spacer(Modifier.height(14.dp))

        // Sinyal güçlendirme ipuçları
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(14.dp))
                .padding(16.dp)
        ) {
            Text("Zayıf sinyali güçlendirme ipuçları", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            val tips = listOf(
                "Kulaklık kablosunu düz ve açık tutun; sarılı kablo anten verimini düşürür.",
                "Tableti pencereye yakın, metal dolap ve buzdolabından uzak tutun.",
                "Zayıf istasyonda FM uygulamasındaki MONO modunu açın (stereo yerine mono daha temiz çeker).",
                "Şarj sırasında parazit artabilir; kritik dinlemede şarjsız deneyin.",
                "Uçak modunu açmak paraziti azaltabilir (FM wifi/bluetooth'tan bağımsızdır)."
            )
            tips.forEachIndexed { idx, tip ->
                Text(
                    "${idx + 1}. $tip",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 19.sp
                )
                Spacer(Modifier.height(4.dp))
            }
        }
        Spacer(Modifier.height(14.dp))

        // Dürüst sınır notu
        Text(
            "Not: FM yalnızca 88–108 MHz radyo yayınlarını çeker. Uydu TV (Ku bandı) " +
                "tablet çipleriyle alınamaz; uydu için evdeki SAT>IP tuneri (Wi-Fi) ya da " +
                "USB tuner gerekir. Dahili model kanallar uygulama içinde hazırdır.",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            lineHeight = 18.sp
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                androidx.compose.material.icons.Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.height(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "TV izlemek için: Kanallar sekmesinde dahili TRT 1 / ATV / Kanal D hazır.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
