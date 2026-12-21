package app.katmobile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun DemodulationButton(mode: String, enabled: Boolean, select: (String) -> Unit) {
    var expanded by remember(enabled, mode) { mutableStateOf(false) }
    Box {
        OutlinedButton(
            onClick = { expanded = true }, enabled = enabled,
            modifier = Modifier.testTag("rx-mode"),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
        ) {
            Text(if (enabled) "$mode ▾" else mode, color = Cyan, fontWeight = FontWeight.Bold)
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            sdrModes.forEach { option ->
                val hint = when (option) {
                    "AM" -> "Amplitude · OOK"
                    "FM" -> "Frequency · 2-FSK"
                    else -> "Both AM and FM"
                }
                DropdownMenuItem(
                    text = { Column {
                        Text(if (mode == option) "$option  ✓" else option, fontWeight = FontWeight.Bold)
                        Text(hint, fontSize = 12.sp)
                    }},
                    onClick = { expanded = false; if (option != mode) select(option) },
                    modifier = Modifier.testTag("rx-mode-$option")
                )
            }
        }
    }
}

@Composable
internal fun ModulationBadge(mode: String, selected: String? = null) {
    val color = if (mode == "AM") Green else Cyan
    Surface(color = color.copy(alpha = .12f), shape = RoundedCornerShape(6.dp)) {
        Text(pathLabel(selected,mode), Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun ModulationStrip(counts: ModulationCounts) {
    Row(Modifier.fillMaxWidth().testTag("rx-counts"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        ModulationBadge("AM")
        Text(counts.am.toString(), Modifier.weight(1f), color = Green)
        ModulationBadge("FM")
        Text(counts.fm.toString(), Modifier.weight(1f), color = Cyan)
    }
}
