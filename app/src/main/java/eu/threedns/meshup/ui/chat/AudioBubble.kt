@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.AudioFiles
import eu.threedns.meshup.audio.AudioTags
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.files.TransferInfo
import eu.threedns.meshup.ui.components.rememberLocalImage
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.theme.MeshTheme

/**
 * Musik und andere Tondateien im Chat: Cover (aus den Tags, sonst eine Note in der Akzentfarbe), Titel und Interpret
 * (sonst der Dateiname), Abspielen/Anhalten, Leiste zum Spulen mit Zeit, Geschwindigkeit während der Wiedergabe;
 * darunter Typ und Größe mit „Speichern“ und „Öffnen mit …“. Noch nicht auf dem Gerät: Download-Knopf wie bei anderen
 * Dateien – während des Ladens zeigt er den Fortschritt als Ring und spielt schon ab, was da ist (der Player zieht die
 * nötigen Blöcke vor). Abgespielt wird über den [eu.threedns.meshup.audio.MusicPlayer].
 */
@Composable
internal fun AudioFileContent(row: MessageRow, file: FileStatus, transfer: TransferInfo?, actions: BubbleActions) {
    val m = row.message
    val colors = MeshTheme.chat
    val container = LocalContainer.current
    // Die Stelle tickt fünfmal je Sekunde: gelesen wird sie nur von der Leiste (beim Zeichnen) – die Blase nimmt die eigene
    // Wiedergabe sekundengenau (MusicShown), die übrigen Tondateien im Chat bleiben ganz stehen.
    val musicState = container.musicPlayer.state.collectAsStateWithLifecycle()
    val music = remember(musicState, m.id) { derivedStateOf { musicState.value.takeIf { it.messageId == m.id }?.let(MusicShown::of) } }.value
    val speed by remember(musicState) { derivedStateOf { musicState.value.speed } }
    val unplayable by container.musicPlayer.unplayable.collectAsStateWithLifecycle()
    val complete = file.complete || file.own
    val tags = rememberAudioTags(file.fileId, complete)
    val active = music != null
    val playing = music?.playing == true
    val buffering = music?.buffering == true
    val downloading = !complete && file.wanted
    val loaded = if (complete) 1f else file.haveCount.toFloat() / file.chunkCount.coerceAtLeast(1)
    val broken = file.fileId in unplayable
    val playable = !broken && (complete || downloading)
    val accent = colors.tickRead
    val meta = if (m.outgoing) colors.metaOut else colors.metaIn
    // Ungespielter Rest deckend zwischen Blase und Schrift – wie bei Sprachnachrichten, hell wie dunkel.
    val rest = lerp(if (m.outgoing) colors.bubbleOut else colors.bubbleIn, colors.onBubble, 0.3f)
    val duration = when {
        music != null && music.durationMs > 0 -> music.durationMs
        (tags?.durationMs ?: 0) > 0 -> tags!!.durationMs
        else -> m.mediaDuration
    }
    val progress = rememberVoiceProgress(active, playing && !buffering, { musicState.value.positionMs }, duration, speed)
    val title = AudioFiles.title(tags?.title, file.name)
    val artist = AudioFiles.artist(tags?.artist, tags?.albumArtist)
    // Cover aus der Datei; solange sie lädt, das mitgeschickte Vorschaubild.
    val tagCover = remember(tags) { tags?.cover?.asImageBitmap() }
    val thumbnail = rememberLocalImage(m.mediaPath, 300, exact = true)

    Column(
        Modifier
            .widthIn(min = 260.dp, max = 330.dp)
            .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AudioCover(tagCover ?: thumbnail, accent, 52.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    color = colors.onBubble,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = if (artist == null) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (artist != null) {
                    Text(artist, color = meta, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
            val openWith = actions.onFileOpenWith
            when {
                broken && openWith != null -> AudioButton(Icons.AutoMirrored.Filled.OpenInNew, stringResource(R.string.music_open_with), accent, onClick = openWith)
                complete -> AudioButton(
                    if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    stringResource(if (playing) R.string.chat_pause else R.string.chat_play),
                    accent,
                    spinning = buffering,
                    onClick = actions.onTogglePlay,
                )
                // Lädt: Ring mit Fortschritt; abspielen geht schon (Anhalten des Downloads unten neben dem Fortschritt).
                downloading -> AudioButton(
                    if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    stringResource(if (playing) R.string.chat_pause else R.string.music_play_while_loading),
                    accent,
                    ring = loaded,
                    spinning = buffering,
                    onClick = actions.onTogglePlay,
                )
                else -> AudioButton(Icons.Filled.Download, stringResource(R.string.chat_download), accent, onClick = actions.onFileToggle)
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                AudioSeekBar(
                    progress = { progress.value },
                    loaded = loaded,
                    playedColor = accent,
                    restColor = rest,
                    showThumb = active,
                    enabled = playable,
                    onSeek = actions.onSeek,
                    description = stringResource(R.string.music_seek),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(22.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val time = when {
                        broken -> stringResource(R.string.music_unsupported_short)
                        music != null -> AudioFiles.progress(music.second * 1000L, duration.toLong())
                        duration > 0 -> AudioFiles.duration(duration.toLong())
                        else -> ""
                    }
                    Text(time, fontSize = 11.sp, color = meta, maxLines = 1, modifier = Modifier.weight(1f))
                    if (active) SpeedChip(speed, meta, actions.onSpeed)
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (downloading) transferText(file, transfer) else AudioFiles.details(file.name, file.mime, file.size),
                fontSize = 11.sp,
                color = meta,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (downloading) {
                SmallAction(Icons.Filled.Close, stringResource(R.string.chat_download_pause), meta, actions.onFileToggle)
            } else if (complete) {
                actions.onFileSave?.let { SmallAction(Icons.Outlined.SaveAlt, stringResource(R.string.chat_save), meta, it) }
                actions.onFileOpenWith?.let { SmallAction(Icons.AutoMirrored.Filled.OpenInNew, stringResource(R.string.music_open_with), meta, it) }
            }
            if (m.text.isNullOrBlank()) {
                Spacer(Modifier.width(4.dp))
                MessageMeta(row)
            }
        }
    }
}

/** Was die Blase einer Tondatei von der Wiedergabe zeigt – die Stelle in ganzen Sekunden ([second]). */
internal data class MusicShown(val playing: Boolean, val buffering: Boolean, val durationMs: Int, val second: Int) {
    companion object {
        fun of(s: eu.threedns.meshup.audio.MusicState) = MusicShown(s.playing, s.buffering, s.durationMs, s.positionMs / 1000)
    }
}

/**
 * Ist die Datei Ton? Am MIME bzw. der Endung ([AudioFiles.isAudio]); sagt beides nichts und ist sie fertig, an den
 * ersten Bytes ([eu.threedns.meshup.files.MediaSniffer], gemerkt im Speicher).
 */
@Composable
internal fun rememberIsAudioFile(file: FileStatus): Boolean {
    if (AudioFiles.isAudio(file.mime, file.name)) return true
    if (!AudioFiles.isVague(file.mime) || !(file.complete || file.own)) return false
    val reader = LocalContainer.current.audioTags
    return produceState(false, file.fileId) { value = reader.isAudio(file.fileId) }.value
}

/** Tags der fertigen Datei – gemerkt oder im Hintergrund gelesen; null, solange sie fehlen. */
@Composable
private fun rememberAudioTags(fileId: String, complete: Boolean): AudioTags? {
    val reader = LocalContainer.current.audioTags
    return produceState(reader.cached(fileId), fileId, complete) {
        if (complete && value == null) value = reader.read(fileId)
    }.value
}

/** Cover; ohne eine Note in der Akzentfarbe. */
@Composable
private fun AudioCover(cover: ImageBitmap?, accent: Color, size: Dp) {
    val shape = RoundedCornerShape(10.dp)
    if (cover != null) {
        Image(
            cover,
            stringResource(R.string.music_cover),
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(size)
                .clip(shape),
        )
    } else {
        Box(
            Modifier
                .size(size)
                .clip(shape)
                .background(accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.MusicNote, null, tint = accent, modifier = Modifier.size(size * 0.56f))
        }
    }
}

/** Runder Tonal-Knopf in der Akzentfarbe (wie bei Sprachnachrichten); [ring]: Ladefortschritt, [spinning]: puffert. */
@Composable
private fun AudioButton(
    icon: ImageVector,
    description: String,
    accent: Color,
    ring: Float? = null,
    spinning: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.14f))
            .clickable(onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        val stroke = with(LocalDensity.current) { remember(this) { Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round) } }
        when {
            spinning -> CircularWavyProgressIndicator(color = accent, stroke = stroke, trackStroke = stroke, modifier = Modifier.size(42.dp))
            ring != null -> CircularWavyProgressIndicator(
                progress = { ring.coerceIn(0.02f, 1f) },
                color = accent,
                trackColor = accent.copy(alpha = 0.22f),
                stroke = stroke,
                trackStroke = stroke,
                modifier = Modifier.size(42.dp),
            )
        }
        Icon(icon, null, tint = accent, modifier = Modifier.size(if (ring != null || spinning) 22.dp else 28.dp))
    }
}

/** Kleiner Knopf unten in der Blase („Speichern“, „Öffnen mit …“, Laden anhalten). */
@Composable
private fun SmallAction(icon: ImageVector, description: String, tint: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .size(34.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(19.dp))
    }
}

/** Geschwindigkeit wie bei Sprachnachrichten: antippen schaltet 1× → 1,5× → 2×. */
@Composable
private fun SpeedChip(speed: Float, meta: Color, onClick: () -> Unit) {
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val label = when (speed) {
        1.5f -> "%.1f×".format(locale, speed)
        2f -> "2×"
        else -> "1×"
    }
    val description = stringResource(R.string.voicewave_speed, label)
    Box(
        Modifier
            .size(width = 40.dp, height = 22.dp)
            .clip(RoundedCornerShape(50))
            .background(meta.copy(alpha = 0.55f))
            .semantics { contentDescription = description }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

/**
 * Schlanke Leiste zum Spulen: gespielter Teil in [playedColor], schon geladener heller, der Rest in [restColor].
 * Antippen spult dorthin, Ziehen zeigt die Stelle sofort und spult beim Loslassen (wie die Wellenform der
 * Sprachnachrichten).
 */
@Composable
private fun AudioSeekBar(
    progress: () -> Float,
    loaded: Float,
    playedColor: Color,
    restColor: Color,
    showThumb: Boolean,
    enabled: Boolean,
    onSeek: (Float) -> Unit,
    description: String,
    modifier: Modifier = Modifier,
) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val seek by rememberUpdatedState(onSeek)
    val active by rememberUpdatedState(enabled)
    Spacer(
        modifier
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(progress().coerceIn(0f, 1f), 0f..1f)
                if (enabled) {
                    setProgress { value ->
                        seek(value.coerceIn(0f, 1f))
                        true
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { if (active) seek((it.x / size.width).coerceIn(0f, 1f)) }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { if (active) drag = (it.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = {
                        drag?.let(seek)
                        drag = null
                    },
                    onDragCancel = { drag = null },
                ) { change, _ ->
                    if (drag != null) {
                        change.consume()
                        drag = (change.position.x / size.width).coerceIn(0f, 1f)
                    }
                }
            }
            .drawWithCache {
                val track = 3.dp.toPx()
                val thumb = 6.dp.toPx()
                val thumbDragging = 8.dp.toPx()
                val loadedColor = lerp(restColor, playedColor, 0.35f)
                onDrawBehind {
                    val y = size.height / 2
                    val left = thumb
                    val width = (size.width - 2 * thumb).coerceAtLeast(1f)
                    val dragging = drag
                    val p = (dragging ?: progress()).coerceIn(0f, 1f)
                    drawLine(restColor, Offset(left, y), Offset(left + width, y), track, StrokeCap.Round)
                    if (loaded in 0.001f..0.999f) drawLine(loadedColor, Offset(left, y), Offset(left + width * loaded, y), track, StrokeCap.Round)
                    if (p > 0f) drawLine(playedColor, Offset(left, y), Offset(left + width * p, y), track, StrokeCap.Round)
                    if (showThumb || dragging != null) drawCircle(playedColor, if (dragging != null) thumbDragging else thumb, Offset(left + width * p, y))
                }
            },
    )
}
