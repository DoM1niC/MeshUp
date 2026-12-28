@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package eu.threedns.meshup.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.SettingsInputAntenna
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.PlaybackState
import eu.threedns.meshup.audio.VoiceWaveform
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.files.TransferInfo
import eu.threedns.meshup.integrations.Transcripts
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.settings.serverProblem
import eu.threedns.meshup.ui.theme.MeshTheme
import java.util.Locale
import kotlinx.coroutines.flow.map

/** Anteil der Bildschirmbreite für die ganze Blase – kompakt, aber breit genug zum Spulen. */
private const val VoiceWidthShare = 0.7f

/** Inhalt der Blase: nicht schmaler (kleine Handys) und nicht breiter (Tablets, quer) als das. */
private val VoiceMinWidth = 220.dp
private val VoiceMaxWidth = 360.dp

private val PlaySize = 44.dp

/**
 * Abstand vom Abspielknopf zum Rand der Blase (deren 3 dp Innenabstand plus [PlayEdge]) und zur Wellenform – gleich
 * viel; rechts endet die Wellenform ebenso weit vor dem Rand. Um Knopf und Abstand ist die Zeile darunter eingerückt.
 */
private val PlayGap = 10.dp
private val PlayEdge = PlayGap - 3.dp

/** Grün wie bei WhatsApp: Mikrofon an eingehenden Sprachnachrichten, die man noch nicht abgespielt hat. */
private val VoiceNewLight = Color(0xFF1DAA61)
private val VoiceNewDark = Color(0xFF21C063)

/** Blau der WhatsApp-Haken – für „abgespielt“, wenn die Akzentfarbe selbst grün ist (sonst die Akzentfarbe). */
private val VoiceHeardFallback = Color(0xFF53BDEB)

/** Ungespielter Teil der Wellenform: dieselbe Farbe wie der gespielte, durchscheinend. */
private const val RestAlpha = 0.32f

/**
 * Sprachnachricht, schlicht und einfarbig: runder gefüllter Abspielknopf in der Akzentfarbe, daneben die Wellenform aus
 * runden Balken in derselben Farbe – gespielt deckend, der Rest durchscheinend, ohne Punkt an der Position. Darunter
 * links das Mikrofon (bzw. bei Funksprüchen die Antenne) und Dauer bzw. Position, rechts Uhrzeit und Haken. Während der
 * Wiedergabe steht rechts neben der Wellenform die Tempo-Pille (1× → 1,5× → 2×). Kein Profilbild.
 *
 * Das Mikrofon zeigt wie bei WhatsApp, ob abgespielt wurde: eingehend grün, bis man sie abspielt; eigene grau, bis alle
 * Empfänger sie abgespielt haben ([heard], aus deren Quittungen); danach blau – hier in der Akzentfarbe. Die Blase ist an
 * die Bildschirmbreite gekoppelt (höchstens [maxWidth]).
 */
@Composable
internal fun VoiceContent(
    row: MessageRow,
    playback: State<PlaybackState>,
    actions: BubbleActions,
    heard: Boolean,
    maxWidth: Dp,
    file: FileStatus? = null,
    transfer: TransferInfo? = null,
) {
    val m = row.message
    // Lange Sprachnachricht (als Datei gekommen, VoiceLimits), noch nicht geladen: Der Knopf lädt statt abzuspielen.
    val pending = m.mediaPath == null && m.fileId != null
    val downloading = pending && file != null && !file.complete && file.wanted
    val colors = MeshTheme.chat
    // Nur die eigene Wiedergabe, die Stelle sekundengenau (VoiceShown): Die Stelle tickt alle 50 ms – so zeichnet sich nur die
    // Blase, die spielt, und die nur einmal je Sekunde neu. Die Wellenform liest die genaue Stelle selbst beim Zeichnen.
    val mine = remember(playback, m.id) { derivedStateOf { playback.value.takeIf { it.messageId == m.id }?.let(VoiceShown::of) } }.value
    val speed by remember(playback) { derivedStateOf { playback.value.speed } }
    val active = mine != null
    val playing = mine?.playing == true
    val dark = colors.onBubble.luminance() > 0.5f
    val fresh = !m.outgoing && !m.played
    val heardColor = voiceHeardColor()
    val badge = when {
        fresh -> if (dark) VoiceNewDark else VoiceNewLight
        // Grau wie die Haken, etwas kräftiger: klein neben der Dauer sonst zu blass.
        m.outgoing && !heard -> lerp(colors.tick, colors.onBubble, 0.3f)
        else -> heardColor
    }
    val meta = if (m.outgoing) colors.metaOut else colors.metaIn
    // Knopf gefüllt in der Akzentfarbe mit Symbol in der Gegenfarbe – dasselbe Paar wie der Zähler ungelesener Nachrichten
    // (hell: Akzent/weiß, dunkel: heller Akzent/fast schwarz, Material You: primary/onPrimary); die Wellenform in derselben Farbe.
    val accent = colors.unreadBadge
    val onAccent = colors.onUnreadBadge
    val levels = remember(m.waveform) { VoiceWaveform.forDisplay(m.waveform) }
    val duration = mine?.durationMs?.takeIf { it > 0 } ?: m.mediaDuration
    val progress = rememberVoiceProgress(active, playing, { playback.value.positionMs }, duration, speed)
    val width = voiceWidth(maxWidth)
    // Für TalkBack am Mikrofon; eigene ohne (alle) Quittungen bleiben ohne Angabe – ob abgespielt, ist dann unbekannt.
    val state = when {
        fresh -> stringResource(R.string.voicewave_not_played)
        !m.outgoing || heard -> stringResource(R.string.voicewave_played)
        else -> null
    }

    val time = when {
        pending && downloading -> transferText(file, transfer)
        pending && file != null && !file.complete -> Format.duration(m.mediaDuration) + " · " +
            stringResource(R.string.voicefile_tap_to_load, Format.bytes(file.size))
        mine != null && mine.started -> Format.duration(mine.second * 1000)
        else -> Format.duration(m.mediaDuration)
    }
    // Eine Zeile (M3 Expressive): Knopf, Wellenform, rechts Dauer mit Mikrofon (abgespielt?) bzw. beim Abspielen das Tempo.
    Column(
        Modifier
            // Mindestens die Wunschbreite; ist die Blase breiter (langer Absendername), füllt sie aus.
            .widthIn(min = width)
            .fillMaxWidth()
            .padding(start = PlayEdge, end = PlayEdge, top = 6.dp, bottom = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            when {
                // Laden bzw. anhalten – wie bei Dateien; fertig geladen wird daraus gleich die Tondatei.
                pending && file?.complete != true -> ProgressButton(
                    downloading,
                    file?.let { it.haveCount.toFloat() / it.chunkCount.coerceAtLeast(1) } ?: 0f,
                    onClick = actions.onFileToggle,
                    dark = false,
                    size = PlaySize,
                )
                pending -> Box(Modifier.size(PlaySize), contentAlignment = Alignment.Center) {
                    CircularWavyProgressIndicator(color = accent, modifier = Modifier.size(34.dp))
                }
                else -> PlayButton(
                    playing = playing,
                    description = stringResource(if (playing) R.string.chat_pause else R.string.chat_play),
                    container = accent,
                    tint = onAccent,
                    onClick = actions.onTogglePlay,
                )
            }
            Spacer(Modifier.width(PlayGap))
            VoiceWaveformBars(
                levels = levels,
                progress = { progress.value },
                playedColor = accent,
                restColor = accent.copy(alpha = RestAlpha),
                onSeek = actions.onSeek,
                description = stringResource(R.string.voicewave_description, Format.duration(m.mediaDuration)),
                barWidth = 3.dp,
                barGap = 2.dp,
                keepBarCount = true,
                modifier = Modifier
                    .weight(1f)
                    .height(30.dp),
            )
            Spacer(Modifier.width(8.dp))
            // Tempo-Pille nur während der Wiedergabe; die Wellenform rückt dafür zusammen.
            AnimatedVisibility(
                visible = playing,
                enter = expandHorizontally(expandFrom = Alignment.Start) + fadeIn(),
                exit = shrinkHorizontally(shrinkTowards = Alignment.Start) + fadeOut(),
            ) {
                Row {
                    SpeedPill(speed, accent, actions.onSpeed)
                    Spacer(Modifier.width(8.dp))
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (m.radio) Icons.Outlined.SettingsInputAntenna else Icons.Filled.Mic,
                        state,
                        tint = badge,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(2.dp))
                    Text(time, fontSize = 12.sp, color = meta, maxLines = 1)
                }
                if (m.radio || mine?.earpiece == true) {
                    Text(
                        stringResource(if (m.radio) R.string.radio_badge else R.string.chat_earpiece),
                        fontSize = 11.sp,
                        color = meta,
                        maxLines = 1,
                    )
                }
            }
        }
        m.mediaPath?.takeIf { !m.viewOnce && !m.deleted }?.let { VoiceTranscript(it, colors.onBubble, meta, accent) }
        // Nachrichteninfo: Zeit und Haken in der Blase (im Chat stehen sie darunter, MessageMeta zeigt dann nichts).
        Box(Modifier.align(Alignment.End)) { MessageMeta(row) }
    }
}

/**
 * Text der Sprachnachricht (integrations.Transcripts): ein Knopf, wenn das Umwandeln eingeschaltet ist, danach der Text – lange
 * gekürzt, Antippen zeigt ihn ganz. Schon Umgewandeltes bleibt auch ohne den Schalter stehen.
 */
@Composable
private fun VoiceTranscript(path: String, color: Color, meta: Color, accent: Color) {
    val container = LocalContainer.current
    val enabled by remember(container) { container.integrations.assistant.map { it.canTranscribe } }
        .collectAsStateWithLifecycle(container.integrations.assistant.value.canTranscribe)
    val state by remember(path) { container.transcripts.state(path) }.collectAsStateWithLifecycle()
    var open by rememberSaveable(path) { mutableStateOf(false) }
    val line = Modifier.padding(start = 3.dp, end = 3.dp, top = 6.dp)
    when (val s = state) {
        Transcripts.State.None -> if (enabled) TranscriptAction(stringResource(R.string.transcribe_action), accent) { container.transcripts.request(path) }
        Transcripts.State.Running -> Row(line, verticalAlignment = Alignment.CenterVertically) {
            CircularWavyProgressIndicator(color = accent, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.transcribe_running), fontSize = 13.sp, color = meta)
        }
        is Transcripts.State.Done -> if (s.text.isEmpty()) {
            Text(stringResource(R.string.transcribe_empty), line, fontSize = 13.sp, color = meta)
        } else {
            var cut by remember(s.text) { mutableStateOf(false) }
            Text(
                s.text,
                Modifier
                    .animateContentSize()
                    .then(if (cut || open) Modifier.clickable(role = Role.Button) { open = !open } else Modifier)
                    .then(line),
                fontSize = 15.sp,
                lineHeight = 20.sp,
                color = color,
                maxLines = if (open) Int.MAX_VALUE else TRANSCRIPT_LINES,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!open) cut = it.hasVisualOverflow },
            )
        }
        is Transcripts.State.Failed -> {
            Text(
                if (s.tooLong) stringResource(R.string.transcribe_too_long) else serverProblem(s.failure, s.detail),
                line,
                fontSize = 13.sp,
                color = meta,
            )
            if (enabled && !s.tooLong) TranscriptAction(stringResource(R.string.transcribe_retry), accent) { container.transcripts.request(path) }
        }
    }
}

/** So viele Zeilen Text zeigt die Blase ungefragt. */
private const val TRANSCRIPT_LINES = 8

@Composable
private fun TranscriptAction(label: String, accent: Color, onClick: () -> Unit) {
    Row(
        Modifier
            .padding(top = 2.dp)
            .clip(RoundedCornerShape(50))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Subtitles, null, tint = accent, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = accent)
    }
}

/**
 * Was die Blase einer Sprachnachricht von der Wiedergabe zeigt – die Stelle nur in ganzen Sekunden ([second]); [started] =
 * schon über den Anfang hinaus. Gleich bleibt gleich: Zwischen zwei Sekunden setzt sich die Blase nicht neu zusammen.
 */
internal data class VoiceShown(
    val playing: Boolean,
    val durationMs: Int,
    val earpiece: Boolean,
    val second: Int,
    val started: Boolean,
) {
    companion object {
        fun of(s: PlaybackState) = VoiceShown(s.playing, s.durationMs, s.earpiece, s.positionMs / 1000, s.positionMs > 0)
    }
}

/** Inhaltsbreite: Anteil am Bildschirm abzüglich Zipfel und Innenabstand der Blase, begrenzt wie oben. */
@Composable
private fun voiceWidth(maxWidth: Dp): Dp {
    val screen = LocalConfiguration.current.screenWidthDp.dp
    val inset = 14.dp
    return (screen * VoiceWidthShare - inset).coerceIn(VoiceMinWidth, VoiceMaxWidth).coerceAtMost(maxWidth)
}

/** Tempo während der Wiedergabe (1× → 1,5× → 2×): Pille in der Akzentfarbe rechts neben der Wellenform. */
@Composable
private fun SpeedPill(speed: Float, accent: Color, onSpeed: () -> Unit) {
    val label = speedLabel(speed)
    val description = stringResource(R.string.voicewave_speed, label)
    Box(
        Modifier
            .size(width = 42.dp, height = 26.dp)
            .clip(RoundedCornerShape(50))
            .background(accent.copy(alpha = 0.16f))
            .semantics { contentDescription = description }
            .clickable(onClick = onSpeed),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

/** Abspielen/Anhalten: gefüllter Knopf in [container] – rund, beim Abspielen ein abgerundetes Quadrat (M3 Expressive). */
@Composable
private fun PlayButton(playing: Boolean, description: String, container: Color, tint: Color, onClick: () -> Unit) {
    val corner by animateDpAsState(if (playing) 14.dp else PlaySize / 2, MaterialTheme.motionScheme.fastSpatialSpec(), label = "playShape")
    Box(
        Modifier
            .size(PlaySize)
            .clip(RoundedCornerShape(corner))
            .background(container)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, description, tint = tint, modifier = Modifier.size(26.dp))
    }
}

private fun speedLabel(speed: Float) = when (speed) {
    1.5f -> "%.1f×".format(Locale.getDefault(), speed)
    2f -> "2×"
    else -> "1×"
}

/** Mikrofon „abgespielt“: blau wie die gelesenen Haken – an der Blase und in der Chatliste. */
@Composable
internal fun voiceHeardColor(): Color {
    val read = MeshTheme.chat.tickRead
    return remember(read) { if (isGreenish(read)) VoiceHeardFallback else read }
}

/** Grünliche Akzentfarbe? Dann taugt sie nicht für „abgespielt“ neben dem Grün für „neu“. */
private fun isGreenish(color: Color): Boolean {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(color.toArgb(), hsv)
    return hsv[0] in 75f..170f && hsv[1] > 0.25f
}
