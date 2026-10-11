package eu.threedns.meshup.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Griff und Berührungsfläche des Schnellscrollers. */
private val ThumbHeight = 52.dp
private val TouchWidth = 28.dp
private val BubbleSize = 64.dp

/** So lange bleibt der Griff nach dem Scrollen zu sehen. */
private const val HIDE_AFTER_MS = 1500L

/**
 * Schnellscroller für lange Listen wie in den Kontakten der Pixel-Handys: Beim Scrollen erscheint rechts ein Griff; ihn
 * ziehen springt durch die ganze Liste, daneben zeigt eine Blase den Buchstaben des Abschnitts ([labelAt]: Titel zum Eintrag
 * mit diesem Index, null = keine Blase). Erst ab gut drei Bildschirmlängen; ruht die Liste, verschwindet er wieder und
 * nimmt dann auch keine Berührungen. [bottom]: frei unten (etwa über einer schwebenden Leiste). Gehört an den rechten
 * Rand einer Box über der Liste. Für Bedienungshilfen unsichtbar – die Liste selbst ist zugänglich.
 */
@Composable
fun FastScroller(state: LazyListState, labelAt: (Int) -> String?, modifier: Modifier = Modifier, top: Dp = 8.dp, bottom: Dp = 8.dp) {
    val long by remember(state) {
        derivedStateOf {
            val info = state.layoutInfo
            info.totalItemsCount > 0 && info.totalItemsCount > info.visibleItemsInfo.size * 3
        }
    }
    if (!long) return
    var dragging by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    val active = dragging || state.isScrollInProgress
    LaunchedEffect(active) {
        if (active) {
            shown = true
        } else {
            delay(HIDE_AFTER_MS)
            shown = false
        }
    }
    val alpha by animateFloatAsState(if (shown) 1f else 0f, label = "fastScroller")
    if (alpha == 0f && !shown) return
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    var dragFraction by remember { mutableFloatStateOf(0f) }
    val fraction by remember(state) {
        derivedStateOf {
            val info = state.layoutInfo
            val range = (info.totalItemsCount - info.visibleItemsInfo.size).coerceAtLeast(1)
            (state.firstVisibleItemIndex.toFloat() / range).coerceIn(0f, 1f)
        }
    }
    val label by rememberUpdatedState(labelAt)
    BoxWithConstraints(
        modifier
            .fillMaxHeight()
            .padding(top = top, bottom = bottom)
            .width(TouchWidth)
            .graphicsLayer { this.alpha = alpha }
            .clearAndSetSemantics {},
    ) {
        val thumbPx = with(density) { ThumbHeight.toPx() }
        val trackPx = (constraints.maxHeight - thumbPx).coerceAtLeast(1f)
        val at = if (dragging) dragFraction else fraction
        val thumbTop = at * trackPx
        Box(
            Modifier
                .matchParentSize()
                .pointerInput(state, trackPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        // Nur den Griff fassen (großzügig) – daneben bleibt die Berührung bei der Liste.
                        val grabTop = (if (dragging) dragFraction else fraction) * trackPx
                        if (!shown || abs(down.position.y - (grabTop + thumbPx / 2)) > thumbPx) return@awaitEachGesture
                        down.consume()
                        val grab = down.position.y - grabTop
                        dragFraction = grabTop / trackPx
                        dragging = true
                        var lastLabel: String? = null
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            change.consume()
                            dragFraction = ((change.position.y - grab) / trackPx).coerceIn(0f, 1f)
                            val info = state.layoutInfo
                            val range = (info.totalItemsCount - info.visibleItemsInfo.size).coerceAtLeast(0)
                            val index = (dragFraction * range).roundToInt()
                            scope.launch { state.scrollToItem(index) }
                            val now = label(index)
                            if (now != null && now != lastLabel) {
                                if (lastLabel != null) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                lastLabel = now
                            }
                        }
                        dragging = false
                    }
                },
        )
        val width by animateDpAsState(if (dragging) 8.dp else 5.dp, label = "thumb")
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(0, thumbTop.roundToInt()) }
                .padding(end = 4.dp)
                .size(width, ThumbHeight)
                .background(
                    if (dragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    RoundedCornerShape(50),
                ),
        )
        if (dragging) {
            val info = state.layoutInfo
            val range = (info.totalItemsCount - info.visibleItemsInfo.size).coerceAtLeast(0)
            labelAt((dragFraction * range).roundToInt())?.let { text ->
                val bubblePx = with(density) { BubbleSize.toPx() }
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .offset { IntOffset(-with(density) { (TouchWidth + 8.dp).roundToPx() }, (thumbTop + thumbPx / 2 - bubblePx / 2).roundToInt()) }
                        .size(BubbleSize)
                        // Tropfen wie bei Android: rund, die Ecke zum Griff hin spitz.
                        .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(50, 50, 8, 50)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
        }
    }
}
