package app.katmobile

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable internal fun labControlShape(): CornerBasedShape {
    val radius = LocalLook.current.skin?.radius?.dp ?: 10.dp
    return when (LocalStyle.current.finish) {
        Finish.Cyber -> CutCornerShape(radius.coerceAtMost(12.dp))
        Finish.Minimal -> RoundedCornerShape(radius.coerceAtMost(9.dp))
        Finish.Oled -> CircleShape
        Finish.Classic -> RoundedCornerShape(4.dp)
    }
}

@Composable internal fun LabSurface(content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val accent = Green
    val panel = Panel
    val soft = androidx.compose.ui.graphics.lerp(panel, accent, .12f)
    val corner = if (LocalStyle.current.finish == Finish.Oled) MaterialTheme.shapes.large else labControlShape()
    MaterialTheme(colorScheme = colors.copy(
        surface = panel, surfaceContainer = panel, surfaceContainerHigh = panel,
        surfaceContainerHighest = soft, surfaceTint = accent, onSurfaceVariant = Dim,
        secondaryContainer = soft, onSecondaryContainer = colors.onSurface,
        outline = Dim.copy(alpha=.55f), outlineVariant = Dim.copy(alpha=.24f)
    ), shapes = MaterialTheme.shapes.copy(small = corner, medium = corner, extraLarge = corner)) {
        Surface(color = Bg, modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().vaultBackdrop().safeDrawingPadding().imePadding()
                .padding(bottom = 84.dp),
                contentAlignment = Alignment.TopCenter) { content() }
        }
    }
}

@Composable internal fun LabStop(cancel: () -> Unit) {
    val accent = Green
    val fill = androidx.compose.ui.graphics.lerp(Panel, accent, if (LocalStyle.current.finish == Finish.Oled) .06f else .12f)
    OutlinedButton(cancel, Modifier.fillMaxWidth().padding(top = 6.dp, bottom = labScrollEnd).heightIn(min = 50.dp),
        shape = labControlShape(), border = BorderStroke(1.dp, accent.copy(alpha = .78f)),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = fill, contentColor = MaterialTheme.colorScheme.onSurface)) {
        Box(Modifier.size(14.dp).background(accent, RoundedCornerShape(2.dp)))
        Spacer(Modifier.width(10.dp))
        Text("STOP", fontFamily = MeterFont, fontWeight = FontWeight.Bold, letterSpacing = 2.sp, fontSize = 16.sp)
    }
}

@Composable internal fun LabButton(enabled: Boolean = true, back: Boolean = false, click: () -> Unit) {
    val finish = LocalStyle.current.finish
    val tint = if (enabled) Green else Dim
    val shape = labControlShape()
    OutlinedButton(click, enabled = enabled, shape = shape, border = BorderStroke(1.dp,tint.copy(alpha=.6f)),
        contentPadding = PaddingValues(horizontal=10.dp, vertical=5.dp)) {
        if (back) Text("← ", fontSize = 18.sp, color = tint)
        Canvas(Modifier.size(24.dp).background(tint.copy(alpha=.12f), CircleShape)) {
            val r = size.width / 2
            drawCircle(tint, r*.13f)
            drawLine(tint,center,Offset(r,r*1.65f),r*.12f)
            for (i in 1..(if (finish == Finish.Minimal) 1 else 2)) {
                val a = r * .34f * i
                for (angle in listOf(-45f,135f)) drawArc(tint, angle, 90f, false,
                    Offset(r-a,r-a), androidx.compose.ui.geometry.Size(2*a,2*a),style=Stroke(r*.1f))
            }
        }
        Spacer(Modifier.width(6.dp))
        Text("RF Lab", color = tint, fontWeight = FontWeight.Bold)
    }
}

@Composable internal fun ProtocolSelect(all: Boolean, target: String?, recent: List<String>, change: (Boolean, String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Toggle("Use all protocols", all, true) { change(it, null) }
    OutlinedButton({ open = true }, Modifier.fillMaxWidth()) {
        Text(target ?: "Select protocol", Modifier.weight(1f))
        Text("⌄")
    }
    if (!all && target == null) Text("Raw signal · includes unknown signals", color = Dim, fontSize = 12.sp)
    if (open) {
        val names = remember { (listOf("Princeton / EV1527", "Nexus / TFA TH", "Rubicson / Solight TE44", "CAME", "Nice FLO") +
            recent + NativeDecoder.protocols.mapNotNull { protocolFamily(it.name) }.sorted()).distinct()
            .filter { it.isNotBlank() && !it.equals("Unknown",true) } }
        var query by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { open = false }, title = { Text("Select protocol") },
            text = { Column {
                OutlinedTextField(query, { query = it.take(48) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search protocols") })
                TextButton({ change(false,null); open = false }) { Text("Raw signal") }
                val matches = names.filter { it.contains(query.trim(),true) }
                if (matches.isEmpty()) Text("No matching protocol")
                key(query) { LazyColumn(Modifier.heightIn(max=340.dp)) {
                    itemsIndexed(matches) { _, name ->
                        TextButton({ change(false,name); open = false }, Modifier.fillMaxWidth()) {
                            Text(name, Modifier.weight(1f), color = if (target == name) Green else Cyan)
                        }
                    }
                } }
            } }, confirmButton = { TextButton({ open = false }) { Text("Cancel") } })
    }
}

@Composable internal fun GainManager(plan: SweepPlan, close: () -> Unit, save: (SweepPlan) -> Unit) {
    var draft by remember { mutableStateOf(plan) }
    var seconds by remember { mutableStateOf((plan.customMs / 1000.0).toString()) }
    var editing by remember { mutableStateOf<Int?>(null) }
    var confirm by remember { mutableStateOf(false) }
    val ms = seconds.replace(',', '.').toBigDecimalOrNull()?.movePointRight(3)?.toInt() ?: 0
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Reset gain manager?") },
        text = { Text("Restore Quick, Normal speed and the original custom pairs. Apply to save.") },
        confirmButton = { TextButton({ draft = SweepPlan(); seconds = "1.5"; confirm = false }) { Text("Reset") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } })
    editing?.let { index ->
        val pair = draft.custom.getOrNull(index) ?: LabGain(24,26,true)
        var g by remember(index) { mutableStateOf(pair) }
        val duplicate = draft.custom.withIndex().any { (i, v) -> i != index && v.lna == g.lna && v.vga == g.vga }
        AlertDialog(onDismissRequest = { editing = null }, title = { Text(if (index < 0) "Add gain" else "Edit gain") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Choice("LNA", "${g.lna} dB", (0..40 step 8).map { "$it dB" }, true) { g = g.copy(lna = it.substringBefore(' ').toInt()) }
                Choice("VGA", "${g.vga} dB", (0..62 step 2).map { "$it dB" }, true) { g = g.copy(vga = it.substringBefore(' ').toInt()) }
                Toggle("Allow AMP comparison", g.amp, true) { g = g.copy(amp = it) }
                if (duplicate) Text("This pair already exists.", color = MaterialTheme.colorScheme.error)
                if (index >= 0) TextButton({
                    draft = draft.copy(custom = draft.custom.filterIndexed { i, _ -> i != index })
                    editing = null
                }, enabled = draft.custom.size > 1) { Text("Remove pair") }
            } }, confirmButton = { TextButton({
                val list = draft.custom.toMutableList()
                if (index < 0) list.add(g) else list[index] = g
                draft = draft.copy(custom = list.sortedWith(byGain))
                editing = null
            }, enabled = !duplicate) { Text("Save pair") } },
            dismissButton = { TextButton({ editing = null }) { Text("Cancel") } })
    }
    AlertDialog(onDismissRequest = close, title = { Text("Gain Manager") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Choice("Plan", draft.mode.name, GainMode.entries.map { it.name }, true) { draft = draft.copy(mode = GainMode.valueOf(it)) }
            Text("${draft.pairs().size} LNA / VGA pairs · high to low and back", color = Cyan, fontSize = 13.sp)
            Choice("Speed", draft.speed.name, ScanSpeed.entries.map { it.name }, true) { draft = draft.copy(speed = ScanSpeed.valueOf(it)) }
            if (draft.speed == ScanSpeed.Custom) OutlinedTextField(seconds, {
                if (it.matches(Regex("[0-9]{0,2}([.,][0-9]{0,3})?"))) seconds = it
            }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                isError = ms !in 500..60000, label = { Text("Seconds · 0.5–60") })
            val dwell = if (draft.speed == ScanSpeed.Custom) ms else draft.millis
            Text("${(dwell + 124) / 125 * 125} ms per setting + settling", color = Dim, fontSize = 13.sp)
            if (draft.mode == GainMode.Extreme) {
                Text("6 LNA × 32 VGA · up to 384 settings", color = Green, fontSize = 13.sp)
                Text("AMP off first. Compare AMP adds an on trial when headroom allows. All neighboring gains are already included.", color = Dim, fontSize = 12.sp)
            } else {
                Toggle("Smart Sweep", draft.smart, true) { draft = draft.copy(smart = it) }
                Text("Check nearby gains on the next pass.", color = Dim, fontSize = 12.sp)
            }
            if (draft.mode == GainMode.Custom) {
                OutlinedButton({ editing = -1 }, Modifier.fillMaxWidth(), enabled = draft.custom.size < 192) { Text("Add gain") }
                draft.custom.forEachIndexed { i, gain ->
                    TextButton({ editing = i }, Modifier.fillMaxWidth()) {
                        Text("${gain.lna} / ${gain.vga} · AMP ${if (gain.amp) "auto" else "off"}", Modifier.weight(1f))
                        Text("Edit")
                    }
                }
            }
            TextButton({ confirm = true }) { Text("Reset defaults") }
        } },
        confirmButton = { TextButton({ save(draft.copy(customMs = if (ms in 500..60000) ms else draft.customMs)) },
            enabled = draft.speed != ScanSpeed.Custom || ms in 500..60000) { Text("Apply") } },
        dismissButton = { TextButton(close) { Text("Cancel") } })
}
