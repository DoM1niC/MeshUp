package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.audio.VoiceWaveform
import kotlin.math.max
import kotlin.math.min

/** Balken wie bei WhatsApp und Telegram: schmal, rund, mit Abstand; Stille als Punkt. */
private val BarWidth = 3.dp
private val BarGap = 2.dp
private val ThumbRadius = 6.dp
private val ThumbRadiusDragging = 8.dp

/**
 * Wellenform in der Blase einer Sprachnachricht. Gespielter Teil in [playedColor], der Rest in
 * [restColor]; der Balken unter der Abspielposition färbt sich anteilig – zusammen mit [progress]
 * (je Bild gelesen, siehe [rememberVoiceProgress]) läuft der Fortschritt fließend. Antippen spult
 * dorthin, Ziehen zeigt die Stelle sofort und spult beim Loslassen. [levels] kommen aus
 * [VoiceWaveform.forDisplay] und werden auf so viele Balken gebracht, wie in die Breite passen.
 */
@Composable
fun VoiceWaveformBars(
    levels: FloatArray,
    progress: () -> Float,
    playedColor: Color,
    restColor: Color,
    showThumb: Boolean,
    onSeek: (Float) -> Unit,
    description: String,
    modifier: Modifier = Modifier,
    barWidth: Dp = BarWidth,
    barGap: Dp = BarGap,
) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val seek by rememberUpdatedState(onSeek)
    Spacer(
        modifier
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(progress().coerceIn(0f, 1f), 0f..1f)
                setProgress { value ->
                    seek(value.coerceIn(0f, 1f))
                    true
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { seek((it.x / size.width).coerceIn(0f, 1f)) }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { drag = (it.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = {
                        drag?.let(seek)
                        drag = null
                    },
                    onDragCancel = { drag = null },
                ) { change, _ ->
                    change.consume()
                    drag = (change.position.x / size.width).coerceIn(0f, 1f)
                }
            }
            .drawWithCache {
                val bar = barWidth.toPx()
                val gap = barGap.toPx()
                val count = max(1, ((size.width + gap) / (bar + gap)).toInt())
                val bars = VoiceWaveform.resample(levels, count)
                // Übrigen Platz gleichmäßig verteilen, damit die Reihe bündig abschließt.
                val step = if (count > 1) (size.width - bar) / (count - 1) else 0f
                onDrawBehind {
                    val dragging = drag
                    val p = (dragging ?: progress()).coerceIn(0f, 1f)
                    val px = p * size.width
                    drawBars(bars, bar, step, restColor)
                    if (px > 0f) clipRect(right = px) { drawBars(bars, bar, step, playedColor) }
                    if (showThumb || dragging != null) {
                        val r = (if (dragging != null) ThumbRadiusDragging else ThumbRadius).toPx()
                        drawCircle(playedColor, r, Offset(px.coerceIn(r, size.width - r), size.height / 2))
                    }
                }
            },
    )
}

private fun DrawScope.drawBars(bars: FloatArray, bar: Float, step: Float, color: Color) {
    val radius = CornerRadius(bar / 2)
    for (i in bars.indices) {
        val h = max(bar, bars[i] * size.height)
        drawRoundRect(color, Offset(i * step, (size.height - h) / 2), Size(bar, h), radius)
    }
}

/**
 * Mitlaufende Wellenform während der Aufnahme: neuester Pegel rechts, zwischen zwei Messungen
 * (alle [VoiceWaveform.FRAME_MS] ms) gleitet alles weich nach links; ältere Balken blenden links aus.
 */
@Composable
fun LiveVoiceWaveform(levels: FloatArray, color: Color, modifier: Modifier = Modifier) {
    val latest by rememberUpdatedState(levels)
    val shift = remember { mutableFloatStateOf(0f) }
    val since = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        var seen: FloatArray? = null
        while (true) {
            withFrameMillis { now ->
                val current = latest
                if (current !== seen) {
                    seen = current
                    since.longValue = now
                }
                shift.floatValue = ((now - since.longValue).toFloat() / VoiceWaveform.FRAME_MS).coerceIn(0f, 1f)
            }
        }
    }
    Spacer(
        modifier.drawWithCache {
            val bar = BarWidth.toPx()
            val slot = bar + BarGap.toPx()
            val fade = size.width * 0.22f
            onDrawBehind {
                val values = latest
                val s = shift.floatValue
                val visible = min(values.size, (size.width / slot).toInt() + 2)
                for (k in 0 until visible) {
                    val level = values[values.size - 1 - k]
                    val x = size.width - bar - (k + s) * slot
                    if (x < -bar) break
                    // Der neueste Balken wächst kurz heran.
                    val grow = if (k == 0) 0.45f + 0.55f * min(1f, s * 3f) else 1f
                    val h = max(bar, level * size.height * grow)
                    val alpha = if (x < fade) (x / fade).coerceIn(0f, 1f) * 0.85f + 0.15f else 1f
                    drawRoundRect(color.copy(alpha = color.alpha * alpha), Offset(x, (size.height - h) / 2), Size(bar, h), CornerRadius(bar / 2))
                }
            }
        },
    )
}

/**
 * Fortschritt 0..1 einer Sprachnachricht, je Bild weitergerechnet: Der Player meldet die Position nur
 * alle 50 ms, dazwischen läuft die Anzeige mit der Wiedergabegeschwindigkeit weiter. Kleine
 * Rücksprünge (nächste Meldung knapp hinter der Schätzung) werden geschluckt, Spulen nicht.
 */
@Composable
fun rememberVoiceProgress(active: Boolean, playing: Boolean, positionMs: Int, durationMs: Int, speed: Float): State<Float> {
    val progress = remember { mutableFloatStateOf(0f) }
    val position by rememberUpdatedState(positionMs)
    LaunchedEffect(active, playing, durationMs, speed) {
        if (!active || durationMs <= 0) {
            progress.floatValue = 0f
            return@LaunchedEffect
        }
        if (!playing) {
            snapshotFlow { position }.collect { progress.floatValue = (it.toFloat() / durationMs).coerceIn(0f, 1f) }
            return@LaunchedEffect
        }
        var anchor = position
        var anchorAt = withFrameMillis { it }
        var shown = anchor.toFloat()
        while (true) {
            withFrameMillis { now ->
                if (position != anchor) {
                    anchor = position
                    anchorAt = now
                }
                val estimate = anchor + (now - anchorAt) * speed
                shown = if (estimate < shown && shown - estimate < MAX_JITTER_MS) shown else estimate
                progress.floatValue = (shown / durationMs).coerceIn(0f, 1f)
            }
        }
    }
    return progress
}

private const val MAX_JITTER_MS = 250f
