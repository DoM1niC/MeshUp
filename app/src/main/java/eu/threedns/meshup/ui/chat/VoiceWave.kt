package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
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
import eu.threedns.meshup.audio.LiveLevels
import eu.threedns.meshup.audio.VoiceWaveform
import kotlin.math.max
import kotlin.math.min

/** Balken wie bei WhatsApp und Telegram: schmal, rund, mit Abstand; Stille als Punkt. */
private val BarWidth = 3.dp
private val BarGap = 2.dp

/**
 * Wellenform in der Blase einer Sprachnachricht. Gespielter Teil in [playedColor], der Rest in
 * [restColor]; der Balken unter der Abspielposition färbt sich anteilig – zusammen mit [progress]
 * (je Bild gelesen, siehe [rememberVoiceProgress]) läuft der Fortschritt fließend. Ohne Punkt an der
 * Position: Die Färbung selbst zeigt sie. Antippen spult dorthin, Ziehen zeigt die Stelle sofort und
 * spult beim Loslassen. [levels] kommen aus [VoiceWaveform.forDisplay] und werden auf so viele
 * Balken gebracht, wie in die Breite passen.
 */
@Composable
fun VoiceWaveformBars(
    levels: FloatArray,
    progress: () -> Float,
    playedColor: Color,
    restColor: Color,
    onSeek: (Float) -> Unit,
    description: String,
    modifier: Modifier = Modifier,
    barWidth: Dp = BarWidth,
    barGap: Dp = BarGap,
    keepBarCount: Boolean = false,
) {
    var drag by remember { mutableStateOf<Float?>(null) }
    // Höchste bisherige Balkenzahl: Wird die Leiste schmaler (etwa für die Tempo-Pille), rücken die Balken zusammen, statt
    // dass die Wellenform neu verteilt wird und springt.
    val maxCount = remember { IntArray(1) }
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
                val fits = max(1, ((size.width + gap) / (bar + gap)).toInt())
                val count = if (keepBarCount) max(fits, maxCount[0]).also { maxCount[0] = it } else fits
                val bars = VoiceWaveform.resample(levels, count)
                // Übrigen Platz gleichmäßig verteilen, damit die Reihe bündig abschließt.
                val step = if (count > 1) (size.width - bar) / (count - 1) else 0f
                onDrawBehind {
                    val px = (drag ?: progress()).coerceIn(0f, 1f) * size.width
                    drawBars(bars, bar, step, restColor)
                    if (px > 0f) clipRect(right = px) { drawBars(bars, bar, step, playedColor) }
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
 * Mitlaufende Wellenform während der Aufnahme: neuester Pegel rechts, alles gleitet gleichmäßig nach links;
 * ältere Balken blenden links aus. [levels] wird nur beim Zeichnen gelesen – neue Pegel zeichnen die Leiste
 * neu, ohne dass das Eingabefeld (oder gar der Chat) neu zusammengesetzt wird.
 *
 * Die Laufposition (in Messungen) läuft mit der Bildzeit weiter und wird nur sanft an die Zahl der bisherigen
 * Messungen angeglichen: Kommt eine etwas früher oder später als nach [VoiceWaveform.FRAME_MS] ms, ändert sich
 * kaum das Tempo, statt dass die Leiste stehen bleibt oder springt.
 */
@Composable
fun LiveVoiceWaveform(levels: () -> LiveLevels, color: Color, modifier: Modifier = Modifier) {
    val latest by rememberUpdatedState(levels)
    val position = remember { mutableFloatStateOf(-1f) }
    LaunchedEffect(Unit) {
        var last = -1L
        while (true) {
            withFrameMillis { now ->
                // Im Mittel liegt die Position eine halbe Messung hinter der nächsten.
                val target = latest().count + 0.5f
                var p = position.floatValue
                if (last < 0) {
                    p = target
                } else {
                    val dt = (now - last).coerceIn(0L, 100L).toFloat()
                    p += dt / VoiceWaveform.FRAME_MS
                    p += (target - p) * min(1f, dt / LIVE_CATCH_UP_MS)
                    p = p.coerceIn(target - LIVE_MAX_DRIFT, target + LIVE_MAX_DRIFT)
                }
                last = now
                position.floatValue = p
            }
        }
    }
    Spacer(
        modifier
            .clipToBounds()
            .drawWithCache {
                val bar = BarWidth.toPx()
                val slot = bar + BarGap.toPx()
                val fade = size.width * 0.22f
                onDrawBehind {
                    val p = position.floatValue
                    if (p < 0f) return@onDrawBehind
                    val live = latest()
                    val values = live.values
                    val first = live.count - values.size
                    for (j in values.indices.reversed()) {
                        // Alter in Messungen: 0 = gerade eingetroffen, ganz rechts.
                        val age = p - (first + j + 1)
                        val x = size.width - bar - age * slot
                        if (x >= size.width) continue
                        if (x < -bar) break
                        // Neue Balken wachsen kurz heran.
                        val grow = 0.45f + 0.55f * (age * 3f).coerceIn(0f, 1f)
                        val h = max(bar, values[j] * size.height * grow)
                        val alpha = if (x < fade) (x / fade).coerceIn(0f, 1f) * 0.85f + 0.15f else 1f
                        drawRoundRect(color.copy(alpha = color.alpha * alpha), Offset(x, (size.height - h) / 2), Size(bar, h), CornerRadius(bar / 2))
                    }
                }
            },
    )
}

/** So schnell (ms) gleicht die Live-Wellenform Abweichungen vom Messtakt aus – langsam genug, dass Schwankungen nicht ruckeln. */
private const val LIVE_CATCH_UP_MS = 300f

/** Weiter (in Messungen) darf die Live-Wellenform nicht davonlaufen oder zurückbleiben, etwa nach einem Hänger. */
private const val LIVE_MAX_DRIFT = 2f

/**
 * Fortschritt 0..1 einer Sprachnachricht, je Bild weitergerechnet: Der Player meldet die Position nur
 * alle 50 ms, dazwischen läuft die Anzeige mit der Wiedergabegeschwindigkeit weiter. Kleine
 * Rücksprünge (nächste Meldung knapp hinter der Schätzung) werden geschluckt, Spulen nicht. [positionMs] liest nur der
 * Effekt hier, nie die Zusammensetzung – sonst setzte sich die Blase mit jeder Meldung neu zusammen.
 */
@Composable
fun rememberVoiceProgress(active: Boolean, playing: Boolean, positionMs: () -> Int, durationMs: Int, speed: Float): State<Float> {
    val progress = remember { mutableFloatStateOf(0f) }
    val read by rememberUpdatedState(positionMs)
    LaunchedEffect(active, playing, durationMs, speed) {
        if (!active || durationMs <= 0) {
            progress.floatValue = 0f
            return@LaunchedEffect
        }
        if (!playing) {
            snapshotFlow { read() }.collect { progress.floatValue = (it.toFloat() / durationMs).coerceIn(0f, 1f) }
            return@LaunchedEffect
        }
        var anchor = read()
        var anchorAt = withFrameMillis { it }
        var shown = anchor.toFloat()
        while (true) {
            withFrameMillis { now ->
                val position = read()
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
