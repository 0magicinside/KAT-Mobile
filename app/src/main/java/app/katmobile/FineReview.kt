package app.katmobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal fun LabGain.summary() = "LNA $lna · VGA $vga · AMP " + if (amp) "ON" else "OFF"

// Each protocol family competes only against itself. A repeated gain can occupy one slot.
internal fun podium(points: List<FinePoint>): List<FinePoint> =
    rankedFinePoints(points).groupBy { protocolFamily(it.protocol) }.values.flatMap { family ->
        family.take(2).mapIndexed { i, point ->
            point.copy(recommended = true, resultType = if (i == 0) "BEST" else "SECOND BEST")
        }
    }

@Composable internal fun ProfileActions(save: () -> Unit, load: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(save, Modifier.weight(1f), contentPadding = PaddingValues(6.dp)) { Text("Save profile") }
        OutlinedButton(load, Modifier.weight(1f), contentPadding = PaddingValues(6.dp)) { Text("Load profile") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun FineResults(
    results: List<FinePoint>, initial: FinePoint?, dismiss: () -> Unit, select: (FinePoint) -> Unit,
    save: (FinePoint) -> Unit, load: () -> Unit, rx: (FinePoint) -> Unit
) {
    val sections = remember(results) { results.groupBy { protocolFamily(it.protocol) ?: "Raw signal" } }
    var family by remember(results) { mutableStateOf(protocolFamily(initial?.protocol)?.takeIf { it in sections } ?: sections.keys.first()) }
    val options = sections.getValue(family)
    var selected by remember(family, results) { mutableStateOf(options.find { it.gain == initial?.gain } ?: options.first()) }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Use the best gain?") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${selected.hz.labMHz()} MHz · ranked by score", color = Dim, fontSize = 13.sp)
            if (sections.size > 1) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    sections.keys.forEach { name ->
                        FilterChip(family == name, { family = name }, { Text(name) })
                    }
                }
            } else Text(family, color = Cyan, fontWeight = FontWeight.Bold)
            options.forEach { point ->
                val checked = point == selected
                val color = if (checked) Green else Dim
                Column(Modifier.fillMaxWidth().border(1.dp, color, MaterialTheme.shapes.medium)
                    .background(color.copy(alpha = if (checked) .09f else .02f), MaterialTheme.shapes.medium)
                    .clickable { selected = point }.padding(10.dp)) {
                    Text("${point.resultType}  ·  ${point.trial()!!.score.labDb()} pts", color = color, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Text(point.gain.summary(), fontFamily = MeterFont, color = color, fontSize = 13.sp)
                    Text("${point.sample.level.labDb()} dBFS · ${point.sample.margin.labDb()} dB margin", fontSize = 13.sp)
                    Text(point.stamp(), color = Dim, fontSize = 12.sp)
                }
            }
            if (options.size == 1) Text("Only one stable gain in this group.", color = Dim, fontSize = 12.sp)
            Text("Start RX applies the selected gain at 8 MS/s with a 3.5 MHz filter and hopping off.", color = Dim, fontSize = 12.sp)
            Button({ rx(selected) }, Modifier.fillMaxWidth()) { Text("Use & start RX") }
            ProfileActions({ save(selected) }, load)
            OutlinedButton({ select(selected) }, Modifier.fillMaxWidth()) { Text("Load reading") }
        } }, confirmButton = { TextButton(dismiss) { Text("Keep current settings") } })
}

@Composable internal fun LoadFineProfile(close: () -> Unit, load: (FinePreset) -> Unit) {
    val context = LocalContext.current
    val profiles = remember { fineProfiles(context) }
    AlertDialog(onDismissRequest = close, title = { Text("Load profile") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Load frequency, gain and signal filter. Older profiles use raw signal. RX stays stopped.", color = Dim)
            if (profiles.isEmpty()) Text("No saved RX profiles yet.")
            LazyColumn(Modifier.heightIn(max = 340.dp)) {
                items(profiles) { preset ->
                    val (name, radio, selection) = preset
                    OutlinedButton({ load(preset) }, Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(name, color = Green)
                            Text("${radio.frequency.labMHz()} MHz · " + (selection.protocol ?: if (selection.all) "All protocols" else "Raw signal"), color = Cyan)
                            Text(LabGain(radio.lna, radio.vga, radio.amp).summary(), fontSize = 12.sp)
                        }
                    }
                }
            }
        } }, confirmButton = { TextButton(close) { Text("Cancel") } })
}

@Composable internal fun LoadFineSession(points: List<FinePoint>, close: () -> Unit, load: (List<FinePoint>) -> Unit) {
    val sessions = remember(points) { points.groupBy { it.session }.values.sortedByDescending { it.first().session } }
    AlertDialog(onDismissRequest = close, title = { Text("Load session") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Review retained readings. Loading never starts RX.", color = Dim)
            LazyColumn(Modifier.heightIn(max = 370.dp)) {
                items(sessions) { group ->
                    val first = group.first()
                    val count = group.distinctBy { it.time }.size
                    val protocols = group.mapNotNull { protocolFamily(it.protocol) }.distinct()
                    OutlinedButton({ load(group) }, Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(fineTime(first.session), color = Green)
                            Text("${first.hz.labMHz()} MHz · $count timestamps", fontSize = 13.sp)
                            Text(protocols.joinToString().ifEmpty { "Raw signal" }, color = Cyan, fontSize = 12.sp)
                        }
                    }
                }
            }
        } }, confirmButton = { TextButton(close) { Text("Cancel") } })
}
