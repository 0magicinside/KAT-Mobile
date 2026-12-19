package app.katmobile

import android.content.Context
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal data class FinePoint(
    val time: Long, val session: Long, val hz: Long, val gain: LabGain, val sample: TuneSample,
    val burst: Boolean, val automatic: Boolean, val marked: Boolean = false, val recommended: Boolean = false,
    val trace: String? = null, val resultType: String? = null, val protocol: String? = null, val spread: Double? = null
) {
    fun trial() = spread?.let { TuneTrial(gain, sample, it, time) }
    fun bins(): IntArray? = trace?.takeIf { it.length == 128 }?.map { 33 - it.code }?.toIntArray()
    fun date() = (if (recommended && resultType == null) "Saved " else "") + fineTime(time)
    fun elapsed() = "+%.1f s".format(Locale.US, (time - session).coerceAtLeast(0L) / 1000.0)
    fun stamp() = if (recommended && resultType == null) date() else date() + "  " + elapsed()
    val label get() = when {
        recommended -> resultType ?: "BEST"
        marked -> "MARK"
        sample.clipped -> "CLIP"
        burst -> "BURST"
        else -> "STEADY"
    } + (protocol?.let { " · $it" } ?: "")
}

// Retain the strongest stable trial per protocol family and hardware setting.
internal fun rankedFinePoints(points: List<FinePoint>) = points
    .filter { it.trial()?.valid == true }
    .sortedByDescending { it.trial()!!.score }
    .distinctBy { protocolFamily(it.protocol) to it.gain }

internal fun fineTime(time: Long) = SimpleDateFormat("dd.MM.yyyy · HH:mm:ss.SSS", Locale.getDefault()).format(Date(time))

internal fun IntArray.packTrace() = joinToString("") { (33 - it.coerceIn(-100, 0)).toChar().toString() }

internal class FineHistory(context: Context) {
    private val prefs = context.getSharedPreferences("rf_lab", 0)
    private val gson = StateFormat.gson
    var points by mutableStateOf(runCatching {
        gson.fromJson(prefs.getString("fine_v1", "[]"), Array<FinePoint>::class.java).toList()
    }.getOrDefault(emptyList()))
        private set

    fun add(point: FinePoint) {
        // Preserve user marks and final selections independently of the rolling log.
        val pinned = point.marked || point.recommended
        var left = if (pinned) 40 else 160
        points = (listOf(point) + points).filter {
            (it.marked || it.recommended) != pinned || left-- > 0
        }
        if (pinned) flush()
    }
    // `rf_lab` is sealed by the vault (LockedFiles), which clears it on lock and, on unlock, refuses
    // a file that changed while locked — so a write here while locked would leave the vault
    // unopenable. Nothing is written until the app is unlocked again.
    fun flush() {
        if (AppLock.locked) return
        prefs.edit().putString("fine_v1", gson.toJson(points)).apply()
    }
    fun deleteSession(session: Long) {
        points = points.filterNot { it.session == session }
        flush()
    }
    fun clear() { points = emptyList(); flush() }
}

@Composable internal fun FinePlots(spectrum: IntArray?, trend: List<FinePoint>) {
    val grid = Dim.copy(alpha = .18f)
    val line = Green
    val secondary = Cyan
    val background = Bg
    if (spectrum != null) {
        Text("SPECTRUM   /   ±625 kHz   ·   PEAK", fontSize = 11.sp, color = Cyan, fontFamily = MeterFont)
        Canvas(Modifier.fillMaxWidth().height(102.dp).background(background)) {
            val w = size.width
            val h = size.height
            for (i in 1..7) drawLine(if (i == 4) secondary else grid, Offset(w*i/8,0f), Offset(w*i/8,h))
            for (i in 1..3) drawLine(grid, Offset(0f,h*i/4), Offset(w,h*i/4))
            val path = Path()
            spectrum.forEachIndexed { i, value ->
                val x = (i + .5f) * w / spectrum.size
                val y = h * (-value / 100f)
                if (i == 0) path.moveTo(x,y) else path.lineTo(x,y)
                drawLine(line.copy(alpha = .12f), Offset(x,y), Offset(x,h), w/spectrum.size)
            }
            drawPath(path, line, style = androidx.compose.ui.graphics.drawscope.Stroke(1.4.dp.toPx()))
        }
    }
    Text("LEVEL   /   0 to −80 dBFS   ·   ticks = gain changes", fontSize = 11.sp, color = Dim)
    Canvas(Modifier.fillMaxWidth().height(58.dp).background(background)) {
        val h = size.height
        drawLine(grid, Offset(0f,h/2), Offset(size.width,h/2))
        var prior: Offset? = null
        trend.forEachIndexed { i, point ->
            val xy = Offset((i + .5f) * size.width / trend.size, h * (-point.sample.level / 80).toFloat().coerceIn(0f,1f))
            if (i > 0 && trend[i-1].gain != point.gain)
                drawLine(secondary, Offset(xy.x,0f), Offset(xy.x,h), 1.dp.toPx())
            else prior?.let { drawLine(line, it, xy, 1.5.dp.toPx()) }
            drawCircle(if (point.marked) secondary else line, if (point.marked) 4.dp.toPx() else 1.7.dp.toPx(), xy)
            prior = xy
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun FineLog(history: FineHistory, busy: Boolean, onClear: () -> Unit, onDelete: (Long) -> Unit, onPick: (FinePoint) -> Unit) {
    var clear by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Long?>(null) }
    deleting?.let { id ->
        val count = history.points.count { it.session == id }
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete session?") },
            text = { Text("${fineTime(id)}\nRemove all $count entries from this test, including marks and results across all protocols? Other sessions and profiles will stay.") },
            confirmButton = { TextButton({
                history.deleteSession(id)
                onDelete(id)
                deleting = null
            }, enabled = !busy) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } })
    }
    var selected by remember { mutableStateOf<FinePoint?>(null) }
    var filter by remember { mutableStateOf<String?>(null) }
    val names = history.points.mapNotNull { protocolFamily(it.protocol) }.distinct()
    val active = filter?.takeIf { it in names }
    val visible = history.points.filter { it.matchesProtocol(active) }
    var limit by remember(active) { mutableIntStateOf(6) }
    val reveal = remember { BringIntoViewRequester() }
    var firstAdded by remember(active) { mutableIntStateOf(-1) }
    if (clear) AlertDialog(onDismissRequest = { clear = false }, title = { Text("Clear Fine Tune history?") },
        text = { Text("Removes Fine Tune readings and marks only." + if (busy) " Reception continues with a fresh history." else " Profiles and antenna comparisons stay in place.") },
        confirmButton = { TextButton({ history.clear(); onClear(); clear = false }) { Text("Clear") } },
        dismissButton = { TextButton({ clear = false }) { Text("Cancel") } })
    selected?.let { point ->
        AlertDialog(onDismissRequest = { selected = null }, title = { Text("${point.hz.labMHz()} MHz · ${point.label}") },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(point.stamp())
                point.trial()?.let { Text("Score ${it.score.labDb()} · variation ${it.range.labDb()} dB") }
                point.bins()?.let { bins ->
                    FinePlots(bins, history.points.filter {
                        it.session == point.session && it.time <= point.time && !it.recommended
                    }.take(60).asReversed())
                }
                Text("${point.gain} · ${if (point.automatic) "Auto" else "Fixed"}")
                Text("Level ${point.sample.level.labDb()} dBFS\nNearby ${point.sample.floor.labDb()} dBFS\nMargin ${point.sample.margin.labDb()} dB")
                if (!point.sample.usable) Text("Unreliable reading · cannot apply")
            } }, confirmButton = { TextButton({ selected = null; onPick(point) }, enabled = point.sample.usable && !busy) { Text("Load reading") } },
            dismissButton = { TextButton({ selected = null }) { Text("Close") } })
    }
    Frame("HISTORY   /   ${visible.size}") {
        if (names.isNotEmpty()) ProtocolTabs(names, active) { filter = it }
        OutlinedButton({ clear = true }, Modifier.fillMaxWidth()) { Text(if (active == null) "Clear history" else "Clear all history") }
        Text("Last 160 readings and 40 marks or results. Stop to load a reading.", color = Dim, fontSize = 12.sp)
        visible.take(limit).forEachIndexed { index, point ->
            HorizontalDivider(color = Dim.copy(alpha = .15f))
            if (index == 0 || visible[index - 1].session != point.session) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("SESSION\n${fineTime(point.session).substringBeforeLast('.')}", Modifier.weight(1f),
                        fontSize = 12.sp, color = Cyan)
                    TextButton({ deleting = point.session }, enabled = !busy) { Text("Delete session") }
                }
            }
            val target = if (index == firstAdded) {
                LaunchedEffect(index) {
                    reveal.bringIntoView()
                    firstAdded = -1
                }
                Modifier.bringIntoViewRequester(reveal)
            } else Modifier
            Column(target.fillMaxWidth().clickable { selected = point }.padding(vertical = 6.dp)) {
                Text("${point.label} · ${point.hz.labMHz()} MHz · ${point.sample.level.labDb()} dBFS",
                    fontFamily = MeterFont, color = if (point.recommended || point.marked) Green else Cyan, fontSize = 13.sp)
                Text(point.stamp(), color = Dim, fontSize = 12.sp)
                Text(point.gain.toString(), color = Dim, fontSize = 12.sp)
            }
        }
        if (visible.size > limit) {
            OutlinedButton(onClick = {
                firstAdded = limit
                limit += 12
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Text("Show more  ·  $limit / ${visible.size}")
            }
        }
    }
}
