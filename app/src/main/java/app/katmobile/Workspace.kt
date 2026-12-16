package app.katmobile

import android.app.Activity
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

internal val LocalLiveTile = compositionLocalOf { false }

internal val LocalFrameInset = compositionLocalOf { 0.dp }

internal enum class Tile(val title: String) {
    Radio("Receiver"), Power("Battery & saver"), Spectrum("Spectrum"), Waterfall("Waterfall"),
    Shortcuts("Shortcuts"), Latest("Latest signal"), Session("Session"), History("Recent signals"),
    Level("Live level"), Review("Session review"), Pulses("Pulse spectrum"), Log("Activity log");

    // Only the shortcut strip needs a separate handle beside its buttons.
    val hasFrame get() = this != Shortcuts
}

internal data class Deck(
    val order: List<Tile>, val hidden: Set<Tile> = emptySet(),
    val sizes: Map<Tile, Int> = emptyMap(), val locked: Boolean = false
) {
    val visible get() = order.filterNot { it in hidden }
    fun move(tile: Tile, delta: Int): Deck {
        if (locked || tile !in order) return this
        val at = (order.indexOf(tile) + delta).coerceIn(order.indices)
        return copy(order = order.toMutableList().apply { remove(tile); add(at, tile) })
    }
    fun toggle(tile: Tile): Deck = if (locked || tile == Tile.Radio) this
        else copy(hidden = if (tile in hidden) hidden - tile else hidden + tile)
    fun scaled(tile: Tile, percent: Int): Deck {
        if (locked || tile !in order) return this
        val value = percent.coerceIn(80, 140)
        return copy(sizes = if (value == 100) sizes - tile else sizes + (tile to value))
    }
    fun encode() = order.joinToString(",") { "${it.name}:${it in hidden}:${sizes[it] ?: 100}" } + "|$locked"

    companion object {
        fun initial(flipper: Boolean, focus: Boolean): Deck = run {
            val all = if (flipper) listOf(Tile.Radio, Tile.Level, Tile.Review, Tile.Pulses, Tile.Latest, Tile.Log)
                else listOf(Tile.Radio, Tile.Power, Tile.Spectrum, Tile.Waterfall, Tile.Shortcuts, Tile.Latest, Tile.Session, Tile.History)
            if (!focus) Deck(all) else {
                val first = if (flipper) listOf(Tile.Level, Tile.Pulses) else listOf(Tile.Spectrum, Tile.Waterfall)
                Deck(first + (all - first.toSet()), setOf(Tile.History, Tile.Log, Tile.Session, Tile.Shortcuts).intersect(all.toSet()))
            }
        }
        fun decode(raw: String?, default: Deck): Deck {
            if (raw == null) return default
            return runCatching {
                val rows = raw.substringBefore('|').split(',').map { it.split(':') }
                val order = rows.map { Tile.valueOf(it[0]) }
                require(order.size == default.order.size && order.toSet() == default.order.toSet())
                val hidden = rows.filter { it[1].toBooleanStrict() }.map { Tile.valueOf(it[0]) }.toSet() - Tile.Radio
                val sizes = rows.associate { Tile.valueOf(it[0]) to it[2].toInt().coerceIn(80,140) }
                Deck(order, hidden, sizes.filterValues { it != 100 }, raw.substringAfter('|').toBooleanStrict())
            }.getOrDefault(default)
        }
    }
}

@Stable internal class Workspace(context: Context, val receiver: String, val landscape: Boolean, val focus: Boolean) {
    private val prefs = context.getSharedPreferences("workspace_layouts", Context.MODE_PRIVATE)
    private val key = "$receiver/$landscape/$focus"
    val default = Deck.initial(receiver == "Flipper", focus)
    var deck by mutableStateOf(Deck.decode(prefs.getString(key, null), default))
        private set
    fun save(next: Deck) {
        prefs.edit { putString(key, next.encode()) }
        deck = next
    }
}

@Composable internal fun SizedTile(deck: Deck, tile: Tile, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val requested = (deck.sizes[tile] ?: 100) / 100f
    val width = LocalConfiguration.current.screenWidthDp
    val scale = when (tile) {
        Tile.Spectrum, Tile.Waterfall, Tile.Pulses, Tile.Shortcuts -> requested
        else -> requested.coerceAtMost((width / 330f).coerceAtLeast(1f))
    }
    val extra = ((requested - scale) * 120).coerceAtLeast(0f)
    // Keep the frame and its resize target together when text scaling reaches the width cap.
    val inset = (extra / scale).dp
    Column(Modifier.fillMaxWidth()) {
        CompositionLocalProvider(LocalDensity provides Density(density.density * scale, density.fontScale),
            LocalLiveTile provides true, LocalFrameInset provides inset, content = content)
    }
}

@Composable internal fun FocusSystemBars() {
    val view = LocalView.current
    val window = (LocalContext.current as? Activity)?.window ?: return
    DisposableEffect(window, view) {
        val controller = WindowCompat.getInsetsController(window, view)
        val old = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller.systemBarsBehavior = old
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun TouchGuard(running: Boolean, stop: () -> Unit, unlock: () -> Unit) {
    BackHandler { }
    Box(Modifier.fillMaxSize().pointerInput(Unit) {
        awaitPointerEventScope { while (true) awaitPointerEvent() }
    }) {
        Surface(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp),
            color = Panel, shape = RoundedCornerShape(24.dp), border = BorderStroke(1.dp, Green)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Hold to unlock", color = Green, modifier = Modifier.combinedClickable(
                    onClick = {}, onLongClickLabel = "Unlock touch", onLongClick = unlock
                ).padding(18.dp))
                if (running) TextButton(stop) { Text("Stop RX") }
            }
        }
    }
}
