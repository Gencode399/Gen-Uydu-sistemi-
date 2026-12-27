package com.genuydu.receiver.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.genuydu.receiver.data.Channel
import com.genuydu.receiver.data.SourceType

/** Kaynak rozeti: SANAL / SAT>IP / USB / TS / HTTP */
@Composable
fun SourceBadge(source: SourceType, modifier: Modifier = Modifier) {
    val label = when (source) {
        SourceType.VIRTUAL -> "SANAL"
        SourceType.SATIP -> "SAT>IP"
        SourceType.USB -> "USB"
        SourceType.TS_FILE -> "TS DOSYA"
        SourceType.HTTP -> "HTTP"
    }
    val color = when (source) {
        SourceType.VIRTUAL -> Color(0xFF8E9BB5)
        SourceType.SATIP -> Color(0xFF4FC3F7)
        SourceType.USB -> Color(0xFFFFB300)
        SourceType.TS_FILE -> Color(0xFF81C784)
        SourceType.HTTP -> Color(0xFFBA68C8)
    }
    Text(
        text = label,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        color = Color.Black,
        modifier = modifier
            .background(color, RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                title,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
fun ChipRowItem(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) }
    )
}

/** PIN giris diyalogu (kilitli kanallar icin). */
@Composable
fun PinDialog(channel: Channel, onDismiss: () -> Unit, onUnlock: (String) -> Boolean) {
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Kanal Kilitli") },
        text = {
            Column {
                Text("\"${channel.name}\" kilitli. Devam etmek için PIN girin:")
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = pin,
                    onValueChange = { pin = it.filter { c -> c.isDigit() }.take(8) },
                    label = { Text("PIN") },
                    singleLine = true,
                    isError = error
                )
                if (error) {
                    Text(
                        "PIN hatalı, tekrar deneyin.",
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                error = !onUnlock(pin)
            }) { Text("Aç") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Vazgeç") }
        }
    )
}

/** Ust bilgi cubugu deseninde kucuk bilgi etiketi. */
@Composable
fun InfoTag(label: String, value: String) {
    Row(modifier = Modifier.padding(end = 12.dp)) {
        Text("$label: ", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun SpacerWidth(w: Int = 8) {
    Spacer(Modifier.width(w.dp))
}
