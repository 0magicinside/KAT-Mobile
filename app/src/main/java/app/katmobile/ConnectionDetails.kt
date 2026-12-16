package app.katmobile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Locale

@Composable internal fun ConnectionDetails(book: LinkBook, refresh: () -> Unit, clearHistory: () -> Unit, session: RxSession? = null, close: () -> Unit) {
    val clock = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    AlertDialog(
        onDismissRequest = close,
        containerColor = Panel,
        title = { Text(if (session == null) "Device connection" else if (session.ended) "Last reception" else "Receiver health") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (session != null) {
                    HealthPanel(session)
                    HorizontalDivider()
                }
                Text("USB", color = Cyan, fontFamily = MeterFont)
                if (book.usb.isEmpty()) {
                    Text("Waiting for a supported receiver", fontWeight = FontWeight.SemiBold)
                    Text("Connect a USB data cable or an OTG adapter. Android checks automatically.", color = Dim)
                }
                book.usb.forEach { device ->
                    Column {
                        Text(device.name, fontWeight = FontWeight.SemiBold)
                        Text(device.detail, color = when (device.access) {
                            Access.GRANTED -> Green
                            Access.DENIED -> MaterialTheme.colorScheme.error
                            Access.NEEDED -> Dim
                        })
                    }
                }
                if (book.usb.any { it.access != Access.GRANTED }) {
                    Text("Choose Start RX on the receiver screen and allow USB access when Android asks.", color = Dim)
                }
                HorizontalDivider()
                Text("FLIPPER ZERO  ·  BLUETOOTH", color = Cyan, fontFamily = MeterFont, fontSize = 12.sp)
                Text(when (book.ble) {
                    BleLink.CONNECTED -> "Connected"
                    BleLink.CONNECTING -> "Connecting…"
                    BleLink.OFF -> "Not connected"
                })
                if (book.events.isNotEmpty()) {
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("THIS SESSION", Modifier.weight(1f), color = Cyan, fontFamily = MeterFont, fontSize = 12.sp)
                        TextButton(onClick = clearHistory) { Text("Clear") }
                    }
                    book.events.forEach { event ->
                        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(clock.format(event.time), color = Dim, fontSize = 11.sp, fontFamily = MeterFont)
                            Text(event.message, Modifier.weight(1f), fontSize = 13.sp)
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = refresh) { Text("Refresh USB") } },
        confirmButton = { TextButton(onClick = close) { Text("Done") } }
    )
}
