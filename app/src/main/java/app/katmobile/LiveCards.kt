package app.katmobile

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlin.math.*

private class LiveDrag(val tile: Tile, val start: Float, val sizing: Boolean, val initial: Int) {
    var y by mutableFloatStateOf(start)
    var target by mutableStateOf(tile)
    var percent by mutableIntStateOf(initial)
    var scroll by mutableFloatStateOf(0f)
}

private val LocalDrag = compositionLocalOf<LiveDrag?> { null }

private fun LazyListState.targetAt(y: Float): Tile? {
    val item = layoutInfo.visibleItemsInfo.minByOrNull {
        abs(y - y.coerceIn(it.offset.toFloat(), (it.offset + it.size).toFloat()))
    } ?: return null
    return Tile.entries.find { it.name == item.key }
}

@Composable internal fun DashboardFeed(
    work: Workspace, tag: String, spacing: Dp, content: LazyListScope.() -> Unit
) {
    val state = rememberLazyListState()
    var drag by remember(work) { mutableStateOf<LiveDrag?>(null) }
    var anchor by remember(work) { mutableStateOf<Pair<Int,Int>?>(null) }
    LaunchedEffect(work.deck.order, anchor) {
        anchor?.let { (index, offset) ->
            state.scrollToItem(index, offset)
            anchor = null
        }
    }
    val density = LocalDensity.current
    val margin = with(density) { 48.dp.toPx() }
    val haptic = LocalHapticFeedback.current
    val locked = work.deck.locked
    LaunchedEffect(drag) {
        val moving = drag ?: return@LaunchedEffect
        if (moving.sizing) return@LaunchedEffect
        while (true) {
            val edge = state.layoutInfo.viewportEndOffset
            val speed = when {
                moving.y < margin -> -margin / 6
                moving.y > edge - margin -> margin / 6
                else -> 0f
            }
            if (speed != 0f && abs(moving.y - moving.start) > margin / 5) {
                moving.scroll += state.scrollBy(speed)
                state.targetAt(moving.y)?.let { moving.target = it }
            }
            delay(16)
        }
    }
    // The list owns the gesture so edge scrolling can recycle the starting card.
    val gestures = Modifier.pointerInput(work, locked) {
        if (locked) return@pointerInput
        try {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val pos = down.position
                val row = state.layoutInfo.visibleItemsInfo.firstOrNull {
                    pos.y >= it.offset && pos.y <= it.offset + it.size
                } ?: return@awaitEachGesture
                val tile = Tile.entries.find { it.name == row.key } ?: return@awaitEachGesture
                val fromTop = pos.y - row.offset
                val resize = pos.x >= size.width - 34.dp.toPx() &&
                    if (tile == Tile.Shortcuts) abs(fromTop - row.size / 2f) <= 17.dp.toPx()
                    else fromTop > row.size - min(34.dp.toPx(), row.size / 2f)
                if (!resize && fromTop > 44.dp.toPx()) return@awaitEachGesture
                val deck = work.deck
                val motion = LiveDrag(tile, pos.y, resize, deck.sizes[tile] ?: 100)
                if (resize) {
                    down.consume()
                } else {
                    // Leave taps and ordinary scrolling to the child until the hold succeeds.
                    val timeout = viewConfiguration.longPressTimeoutMillis
                    val aborted = withTimeoutOrNull(timeout) {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val pointer = event.changes.singleOrNull()
                            if (pointer == null || pointer.id != down.id || !pointer.pressed || pointer.isConsumed)
                                return@withTimeoutOrNull true
                            if (pointer.uptimeMillis - down.uptimeMillis >= timeout) break
                            if ((pointer.position - pos).getDistance() > viewConfiguration.touchSlop)
                                return@withTimeoutOrNull true
                        }
                        false
                    }
                    if (aborted == true || state.isScrollInProgress) return@awaitEachGesture
                    drag = motion
                    haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                }
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (event.changes.size > 1 || change.isConsumed) break
                    val delta = change.position - pos
                    change.consume()
                    if (drag == null && delta.getDistance() > viewConfiguration.touchSlop) {
                        drag = motion
                        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                    }
                    if (drag != null) {
                        motion.y = change.position.y
                        if (resize) {
                            val distance = if (abs(delta.x) > abs(delta.y)) delta.x else delta.y
                            motion.percent = (motion.initial + distance / 2.dp.toPx()).roundToInt().coerceIn(80,140)
                        } else {
                            state.targetAt(motion.y)?.let { motion.target = it }
                        }
                    }
                    if (!change.pressed) {
                        if (drag != null && work.deck == deck) {
                            val next = if (resize) deck.scaled(tile, motion.percent)
                                else deck.move(tile, deck.order.indexOf(motion.target) - deck.order.indexOf(tile))
                            if (next != deck) {
                                val index = state.firstVisibleItemIndex
                                val offset = state.firstVisibleItemScrollOffset
                                work.save(next)
                                if (!resize) anchor = index to offset
                            }
                        }
                        break
                    }
                }
                drag = null
            }
        } finally { drag = null }
    }
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalDrag provides drag) {
            LazyColumn(modifier = Modifier.fillMaxSize().testTag(tag).then(gestures), state = state,
                verticalArrangement = Arrangement.spacedBy(spacing), contentPadding = PaddingValues(bottom = 24.dp),
                content = content)
        }
        drag?.let { active ->
            val hint = if (active.sizing) "${active.tile.title}   ${active.percent}%"
                else if (active.target == active.tile) active.tile.title
                else (if (work.deck.order.indexOf(active.tile) < work.deck.order.indexOf(active.target)) "Below " else "Above ") + active.target.title
            Text(hint, Modifier.align(Alignment.TopCenter).offset {
                IntOffset(0, (active.y.roundToInt() - 52.dp.roundToPx()).coerceIn(0,
                    (state.layoutInfo.viewportEndOffset - 48.dp.roundToPx()).coerceAtLeast(0)))
            }.background(Green, RoundedCornerShape(22.dp)).padding(horizontal = 18.dp, vertical = 9.dp),
                color = MaterialTheme.colorScheme.onPrimary, fontSize = 14.sp)
        }
    }
}

internal fun LazyListScope.workspaceItem(deck: Deck, tile: Tile, content: @Composable () -> Unit) {
    item(key = tile.name) {
        val motion = LocalDrag.current
        val active = motion?.tile == tile
        val target = motion?.target == tile && !active
        val shape = RoundedCornerShape((LocalLook.current.skin?.radius ?: 18).dp)
        val edge = Green
        val framed = tile.hasFrame
        Box(Modifier.fillMaxWidth().testTag("card-" + tile.name).zIndex(if (active) 1f else 0f).graphicsLayer {
            if (active && motion != null && !motion.sizing) {
                translationY = motion.y - motion.start + motion.scroll
                alpha = .88f
            }
        }.then(if (target || active) Modifier.border(2.dp, edge, shape) else Modifier)) {
            val shown = if (active && motion != null && motion.sizing) deck.scaled(tile, motion.percent) else deck
            val row = if (framed || deck.locked) Modifier else Modifier.padding(end = 34.dp)
            Column(Modifier.fillMaxWidth().then(row), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SizedTile(shown, tile, content)
            }
            if (!deck.locked) {
                val handle = if (framed) Alignment.BottomEnd else Alignment.CenterEnd
                Canvas(Modifier.align(handle).size(34.dp).semantics {
                    contentDescription = "Resize ${tile.title} card"
                }) {
                    val corner = Offset(size.width - 9.dp.toPx(), size.height - 9.dp.toPx())
                    for (i in 1..3) {
                        val d = (4*i).dp.toPx()
                        drawLine(edge, corner - Offset(d,0f), corner - Offset(0f,d), 1.5.dp.toPx())
                    }
                }
            }
        }
    }
}
