@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.SettingsInputAntenna
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.PlaybackState
import eu.threedns.meshup.audio.VoiceWaveform
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.files.TransferInfo
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.theme.MeshTheme
import java.util.Locale

/** Anteil der Bildschirmbreite für die ganze Blase – wie bei WhatsApp gut drei Viertel. */
private const val VoiceWidthShare = 0.78f

/** Inhalt der Blase: nicht schmaler (kleine Handys) und nicht breiter (Tablets, quer) als das. */
private val VoiceMinWidth = 240.dp
private val VoiceMaxWidth = 406.dp

private val VoiceAvatarSize = 48.dp
private val PlaySize = 40.dp

/** Grün wie bei WhatsApp: Mikrofon und Punkt an eingehenden Sprachnachrichten, die man noch nicht abgespielt hat. */
private val VoiceNewLight = Color(0xFF1DAA61)
private val VoiceNewDark = Color(0xFF21C063)

/** Blau der WhatsApp-Haken – für „abgespielt“, wenn die Akzentfarbe selbst grün ist (sonst die Akzentfarbe). */
private val VoiceHeardFallback = Color(0xFF53BDEB)

/**
 * Sprachnachricht wie bei WhatsApp: rundes Profilbild mit Mikrofon (eigene links, fremde rechts – in Gruppen das des
 * Absenders), großer Abspielknopf ohne Kreis, Wellenform mit Positions-Punkt über die ganze übrige Breite; darunter links
 * Dauer bzw. Position, rechts Uhrzeit und Haken. Beim Abspielen steht statt des Bilds die Tempo-Pille (1× → 1,5× → 2×).
 *
 * Das Mikrofon zeigt wie bei WhatsApp, ob abgespielt wurde: eingehend grün, bis man sie abspielt; eigene grau, bis alle
 * Empfänger sie abgespielt haben ([heard], aus deren Quittungen); danach blau – hier in der Akzentfarbe. Funksprüche
 * tragen statt des Mikrofons die Antenne. Die Blase ist an die Bildschirmbreite gekoppelt (höchstens [maxWidth]).
 */
@Composable
internal fun VoiceContent(
    row: MessageRow,
    avatar: String?,
    avatarName: String?,
    playback: PlaybackState,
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
    val active = playback.messageId == m.id
    val playing = active && playback.playing
    val dark = colors.onBubble.luminance() > 0.5f
    val fresh = !m.outgoing && !m.played
    val green = if (dark) VoiceNewDark else VoiceNewLight
    val heardColor = remember(colors.tickRead) { if (isGreenish(colors.tickRead)) VoiceHeardFallback else colors.tickRead }
    val badge = when {
        fresh -> green
        // Grau wie die Haken, etwas kräftiger: auf der kleinen Scheibe sonst zu blass.
        m.outgoing && !heard -> lerp(colors.tick, colors.onBubble, 0.3f)
        else -> heardColor
    }
    // Punkt und gespielter Teil: grün, solange ungehört, sonst in der Akzentfarbe.
    val accent = if (fresh) green else colors.tickRead
    val meta = if (m.outgoing) colors.metaOut else colors.metaIn
    val bubble = if (m.outgoing) colors.bubbleOut else colors.bubbleIn
    // Ungespielter Rest deckend zwischen Blase und Schrift – passt zu eigener und fremder Blase, hell wie dunkel.
    val rest = lerp(bubble, colors.onBubble, 0.3f)
    // Abspielknopf neutral wie bei WhatsApp, etwas kräftiger als Uhrzeit und Haken.
    val control = lerp(meta, colors.onBubble, 0.3f)
    val levels = remember(m.waveform) { VoiceWaveform.forDisplay(m.waveform) }
    val duration = if (active && playback.durationMs > 0) playback.durationMs else m.mediaDuration
    val progress = rememberVoiceProgress(active, playing, playback.positionMs, duration, playback.speed)
    val width = voiceWidth(maxWidth)
    // Für TalkBack am Profilbild; eigene ohne (alle) Quittungen bleiben ohne Angabe – ob abgespielt, ist dann unbekannt.
    val state = when {
        fresh -> stringResource(R.string.voicewave_not_played)
        !m.outgoing || heard -> stringResource(R.string.voicewave_played)
        else -> null
    }

    val side: @Composable () -> Unit = {
        VoiceSide(
            outgoing = m.outgoing,
            radio = m.radio,
            avatar = avatar,
            avatarName = avatarName,
            colorKey = m.senderKey,
            playing = playing,
            speed = playback.speed,
            badge = badge,
            halo = bubble,
            pill = lerp(bubble, colors.onBubble, 0.45f),
            state = state,
            onSpeed = actions.onSpeed,
        )
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            // Mindestens die Wunschbreite; ist die Blase breiter (langer Absendername), füllt sie aus.
            .widthIn(min = width)
            .fillMaxWidth()
            .padding(start = 2.dp, end = 4.dp, top = 4.dp),
    ) {
        if (m.outgoing) {
            side()
            Spacer(Modifier.width(2.dp))
        }
        Column(Modifier.weight(1f)) {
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
                        CircularWavyProgressIndicator(color = accent, modifier = Modifier.size(32.dp))
                    }
                    else -> PlayButton(
                        icon = if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        description = stringResource(if (playing) R.string.chat_pause else R.string.chat_play),
                        tint = control,
                        onClick = actions.onTogglePlay,
                    )
                }
                VoiceWaveformBars(
                    levels = levels,
                    progress = { progress.value },
                    playedColor = accent,
                    restColor = rest,
                    // Der Punkt steht wie bei WhatsApp immer da – vor dem Abspielen am Anfang.
                    showThumb = true,
                    onSeek = actions.onSeek,
                    description = stringResource(R.string.voicewave_description, Format.duration(m.mediaDuration)),
                    barWidth = 2.5.dp,
                    barGap = 2.dp,
                    modifier = Modifier
                        .weight(1f)
                        .height(28.dp),
                )
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = PlaySize),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val time = when {
                    pending && downloading -> transferText(file, transfer)
                    pending && file != null && !file.complete -> Format.duration(m.mediaDuration) + " · " +
                        stringResource(R.string.voicefile_tap_to_load, Format.bytes(file.size))
                    active && playback.positionMs > 0 -> Format.duration(playback.positionMs)
                    else -> Format.duration(m.mediaDuration)
                }
                Text(
                    if (m.radio) time + " · " + stringResource(R.string.radio_badge) else time,
                    fontSize = 11.sp,
                    color = meta,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                if (active && playback.earpiece) {
                    Text(stringResource(R.string.chat_earpiece), fontSize = 11.sp, color = meta, modifier = Modifier.padding(end = 8.dp))
                }
                MessageMeta(row)
            }
        }
        if (!m.outgoing) {
            Spacer(Modifier.width(8.dp))
            side()
        }
    }
}

/** Inhaltsbreite: Anteil am Bildschirm abzüglich Zipfel und Innenabstand der Blase, begrenzt wie oben. */
@Composable
private fun voiceWidth(maxWidth: Dp): Dp {
    val screen = LocalConfiguration.current.screenWidthDp.dp
    val inset = 14.dp
    return (screen * VoiceWidthShare - inset).coerceIn(VoiceMinWidth, VoiceMaxWidth).coerceAtMost(maxWidth)
}

/** Profilbild mit Mikrofon (bzw. Antenne) außen unten am Bild; während der Wiedergabe die Tempo-Pille. */
@Composable
private fun VoiceSide(
    outgoing: Boolean,
    radio: Boolean,
    avatar: String?,
    avatarName: String?,
    colorKey: String,
    playing: Boolean,
    speed: Float,
    badge: Color,
    halo: Color,
    pill: Color,
    state: String?,
    onSpeed: () -> Unit,
) {
    Box(
        Modifier
            .size(VoiceAvatarSize)
            .then(if (!playing && state != null) Modifier.semantics { contentDescription = state } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (playing) {
            val label = speedLabel(speed)
            val description = stringResource(R.string.voicewave_speed, label)
            Box(
                Modifier
                    .size(width = 44.dp, height = 28.dp)
                    .clip(RoundedCornerShape(50))
                    .background(pill)
                    .semantics { contentDescription = description }
                    .clickable(onClick = onSpeed),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        } else {
            Avatar(avatar, VoiceAvatarSize, name = avatarName, colorKey = colorKey)
            // Wie bei WhatsApp außen unten am Bild – auf einer runden Scheibe in der Blasenfarbe: Nur ein Rand um das
            // Mikrofon ging auf bunten Fotos unter, auf der Scheibe ist es auf jedem Bild gleich gut zu sehen.
            val icon = if (radio) Icons.Outlined.SettingsInputAntenna else Icons.Filled.Mic
            Box(
                Modifier
                    .align(if (outgoing) Alignment.BottomStart else Alignment.BottomEnd)
                    .offset(x = if (outgoing) (-2).dp else 2.dp, y = 3.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(halo),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, tint = badge, modifier = Modifier.size(16.dp))
            }
        }
    }
}

/** Abspielen/Anhalten wie bei WhatsApp: großes Dreieck ohne Kreis dahinter, die Fläche zum Antippen bleibt rund. */
@Composable
private fun PlayButton(icon: ImageVector, description: String, tint: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .size(PlaySize)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, tint = tint, modifier = Modifier.size(38.dp))
    }
}

private fun speedLabel(speed: Float) = when (speed) {
    1.5f -> "%.1f×".format(Locale.getDefault(), speed)
    2f -> "2×"
    else -> "1×"
}

/** Grünliche Akzentfarbe? Dann taugt sie nicht für „abgespielt“ neben dem Grün für „neu“. */
private fun isGreenish(color: Color): Boolean {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(color.toArgb(), hsv)
    return hsv[0] in 75f..170f && hsv[1] > 0.25f
}
