package eu.threedns.meshup.ui.chat

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import java.util.Locale

/** Reine Rechnungen der Videobedienung (Zeitanzeige, Zeitleiste) – ohne Android, daher testbar. */
internal object VideoTime {
    /** „00:04“, ab einer Stunde „1:33:24“ – wie in Videoplayern üblich. */
    fun clock(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) {
            String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        } else {
            String.format(Locale.ROOT, "%02d:%02d", s / 60, s % 60)
        }
    }

    /** Stelle [position] als Anteil 0…1 der Länge [duration]; ohne bekannte Länge 0. */
    fun fraction(position: Long, duration: Long): Float =
        if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f

    /** Zeitpunkt in ms für den Anteil [fraction] der Zeitleiste. */
    fun target(fraction: Float, duration: Long): Long =
        if (duration > 0) (fraction.coerceIn(0f, 1f).toDouble() * duration).toLong() else 0L

    /** Beim Abspielen von vorn beginnen: Das Video ist durchgelaufen oder steht (fast) am Ende. */
    fun restartFromBeginning(ended: Boolean, position: Long, duration: Long): Boolean =
        ended || (duration > 0 && position >= duration - END_TOLERANCE_MS)

    /** So nah am Ende zählt eine Stelle als „am Ende“ (Zeitleiste ganz nach rechts gezogen). */
    private const val END_TOLERANCE_MS = 100L
}

/**
 * Renderer für Videos mit Rückfall auf andere Decoder; mit [softwareDecoder] zuerst Software-Decoder – für Geräte, deren
 * Hardware-Decoder an einer Datei scheitert.
 */
internal fun videoRenderers(context: Context, softwareDecoder: Boolean): DefaultRenderersFactory {
    val renderers = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
    if (softwareDecoder) {
        renderers.setMediaCodecSelector { mime, secure, tunneling ->
            MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling).sortedBy { if (it.softwareOnly) 0 else 1 }
        }
    }
    return renderers
}

/** Schlanke Zeitleiste der Videos: dünne Linie mit rundem Punkt statt des dicken Material-Reglers. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoSeekBar(
    state: SliderState,
    color: Color,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Slider(
        state = state,
        enabled = enabled,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        thumb = {
            Box(
                Modifier
                    .size(14.dp)
                    .background(color, CircleShape),
            )
        },
        track = { s ->
            val fraction = s.coercedValueAsFraction
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .height(3.dp),
            ) {
                drawLine(Color.White.copy(alpha = 0.35f), Offset(0f, size.height / 2), Offset(size.width, size.height / 2), size.height, StrokeCap.Round)
                drawLine(color, Offset(0f, size.height / 2), Offset(size.width * fraction, size.height / 2), size.height, StrokeCap.Round)
            }
        },
        modifier = modifier,
    )
}
