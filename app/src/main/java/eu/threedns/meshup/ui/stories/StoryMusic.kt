package eu.threedns.meshup.ui.stories

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.MusicWaveform
import eu.threedns.meshup.audio.VoiceAnalyzer
import eu.threedns.meshup.files.ClipRange
import eu.threedns.meshup.files.MediaCompressor
import eu.threedns.meshup.files.Soundtrack
import eu.threedns.meshup.files.VideoTrim
import eu.threedns.meshup.integrations.MusicTrack
import eu.threedns.meshup.ui.chat.TrimEditor
import eu.threedns.meshup.ui.chat.TrimTexts
import eu.threedns.meshup.ui.chat.TrimWindow
import eu.threedns.meshup.ui.components.SingleSoundSource
import eu.threedns.meshup.ui.components.keepScreenOnWhile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.min

/** Geladener Titel aus 3DNS Music: Tondatei, Länge laut Datei und Cover (null = keins). */
class LoadedMusic(val track: MusicTrack, val file: File, val durationMs: Long, val cover: Bitmap?)

/** Musik im Status-Editor: Titel und gewählter Ausschnitt. */
class StoryMusic(val loaded: LoadedMusic, val range: ClipRange) {
    val sound: Soundtrack get() = Soundtrack(loaded.file, range)
}

/** Längen des Ausschnitts. Ohne Android – prüfbar. */
object StoryMusicRules {
    /** Vorschlag zu einem Bild oder Text. */
    const val DEFAULT_MS = 30_000L

    /** Auswahl beim ersten Öffnen: der Anfang des Titels, [wantedMs] lang (Video: so lang wie dieses). */
    fun initial(durationMs: Long, wantedMs: Long, maxMs: Long): ClipRange = VideoTrim.initial(durationMs, min(wantedMs, maxMs))
}

/**
 * Karte mit Cover, Titel und Künstler, die ins Bild bzw. Video eingebrannt wird – so sehen sie alle, auch in älteren Versionen und
 * in anderen Netzen. In Foto- und Video-Status ist sie eine Ebene wie ein Sticker ([ID]): verschieben, vergrößern, drehen.
 */
object MusicCard {
    const val ID = "3dns-music"

    /** Maßstab der Ebene: rund drei Viertel der Bildbreite (ein Sticker hat bei 1 vier Zehntel). */
    const val LAYER_SCALE = 1.9f
    const val LAYER_Y = 0.72f

    private const val WIDTH = 960
    private const val HEIGHT = 240
    private const val PAD = 24f

    fun render(track: MusicTrack, cover: Bitmap?): Bitmap {
        val out = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawRoundRect(RectF(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat()), 52f, 52f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE614171C.toInt() })
        val side = HEIGHT - 2 * PAD
        drawCover(canvas, cover, RectF(PAD, PAD, PAD + side, PAD + side), 32f)
        val left = PAD + side + 32f
        val room = (WIDTH - left - PAD - 8f).toInt()
        // Lange Titel („… (Extended Mix)“) kleiner auf zwei Zeilen statt abgeschnitten.
        val short = TextPaint().apply { textSize = 60f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }.measureText(track.title) <= room
        val title = line(track.title, if (short) 60f else 48f, bold = true, color = android.graphics.Color.WHITE, room, if (short) 1 else 2, Layout.Alignment.ALIGN_NORMAL)
        val artist = track.artist.takeIf { it.isNotBlank() }?.let { line(it, if (short) 46f else 40f, bold = false, color = 0xCCFFFFFF.toInt(), room, 1, Layout.Alignment.ALIGN_NORMAL) }
        val height = title.height + (artist?.let { it.height + 6 } ?: 0)
        var y = (HEIGHT - height) / 2f
        for (l in listOfNotNull(title, artist)) {
            l.drawAt(canvas, left, y)
            y += l.height + 6
        }
        return out
    }

    /** Ohne eigenen Text im Textstatus: großes Cover, darunter Titel und Künstler, [width] Pixel breit. */
    fun renderLarge(track: MusicTrack, cover: Bitmap?, width: Int, textColor: Int): Bitmap {
        val side = width * 0.82f
        val title = line(track.title, width * 0.072f, bold = true, color = textColor, width, 2, Layout.Alignment.ALIGN_CENTER)
        val artist = track.artist.takeIf { it.isNotBlank() }
            ?.let { line(it, width * 0.054f, bold = false, color = (textColor and 0xFFFFFF) or (0xCC shl 24), width, 1, Layout.Alignment.ALIGN_CENTER) }
        val gap = width * 0.06f
        val out = Bitmap.createBitmap(width, (side + gap + title.height + (artist?.let { it.height + gap / 4 } ?: 0f)).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val x = (width - side) / 2
        drawCover(canvas, cover, RectF(x, 0f, x + side, side), side * 0.06f)
        title.drawAt(canvas, 0f, side + gap)
        artist?.drawAt(canvas, 0f, side + gap + title.height + gap / 4)
        return out
    }

    private fun drawCover(canvas: Canvas, cover: Bitmap?, box: RectF, radius: Float) {
        canvas.save()
        canvas.clipPath(Path().apply { addRoundRect(box, radius, radius, Path.Direction.CW) })
        if (cover != null) {
            // Quadratisch aus der Mitte.
            val s = min(cover.width, cover.height)
            val src = Rect((cover.width - s) / 2, (cover.height - s) / 2, (cover.width + s) / 2, (cover.height + s) / 2)
            canvas.drawBitmap(cover, src, box, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        } else {
            canvas.drawColor(0xFF3A4150.toInt())
            val note = line("♪", box.height() * 0.55f, bold = true, color = android.graphics.Color.WHITE, box.width().toInt(), 1, Layout.Alignment.ALIGN_CENTER)
            note.drawAt(canvas, box.left, box.top + (box.height() - note.height) / 2)
        }
        canvas.restore()
    }

    private fun line(text: String, size: Float, bold: Boolean, color: Int, width: Int, lines: Int, align: Layout.Alignment): StaticLayout {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = size
            typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(align)
            .setIncludePad(false)
            .setMaxLines(lines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()
    }

    private fun StaticLayout.drawAt(canvas: Canvas, x: Float, y: Float) {
        canvas.save()
        canvas.translate(x, y)
        draw(canvas)
        canvas.restore()
    }
}

/**
 * Ausschnitt eines Liedes wählen – derselbe Editor wie „Video zuschneiden“ ([TrimEditor]), nur mit Cover statt Bild und Wellenform
 * statt Filmstreifen. Die Auswahl läuft in Schleife. [videoMs]: Länge des Videos, unter das die Musik kommt (0 = Bild oder Text).
 */
@Composable
fun MusicTrimDialog(music: LoadedMusic, initial: ClipRange?, videoMs: Long, maxStatusMs: Long, onDismiss: () -> Unit, onDone: (ClipRange) -> Unit) {
    val max = if (videoMs > 0) min(videoMs, maxStatusMs) else maxStatusMs
    val fresh = remember(music, max) { StoryMusicRules.initial(music.durationMs, if (videoMs > 0) videoMs else StoryMusicRules.DEFAULT_MS, max) }
    val texts = if (videoMs > 0) {
        TrimTexts(R.string.dnsmusic_trim_title, R.string.dnsmusic_trim_video, R.string.dnsmusic_trim_video)
    } else {
        TrimTexts(R.string.dnsmusic_trim_title, R.string.video_trim_limit, R.string.video_trim_limit)
    }
    TrimWindow(onDismiss) {
        TrimEditor(
            source = remember(music.file) { Uri.fromFile(music.file) },
            duration = music.durationMs,
            opening = remember(music, max) { initial?.let { VideoTrim.opening(it, music.durationMs, max) } ?: fresh },
            fresh = fresh,
            maxMs = max,
            texts = texts,
            onDismiss = onDismiss,
            onDone = onDone,
            song = true,
            stage = { playback, playLabel, modifier ->
                val showPlay = !playback.playing && playback.scrubbing == null
                Box(
                    modifier
                        .keepScreenOnWhile(playback.playing && playback.error == null)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClickLabel = playLabel) { playback.toggle(null) },
                    contentAlignment = Alignment.Center,
                ) {
                    val error = playback.error
                    if (error != null) {
                        Text(stringResource(R.string.dnsmusic_unplayable, error), color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp))
                    } else {
                        MusicStage(music, showPlay)
                    }
                }
            },
            strip = { modifier -> MusicStrip(music, modifier) },
        )
    }
}

/** Cover groß, darunter Titel und Künstler; angehalten mit Abspiel-Symbol. */
@Composable
private fun MusicStage(music: LoadedMusic, showPlay: Boolean) {
    Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f, fill = false).widthIn(max = 320.dp).aspectRatio(1f, matchHeightConstraintsFirst = true), contentAlignment = Alignment.Center) {
            CoverImage(music.cover, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(24.dp)))
            if (showPlay) {
                Box(Modifier.size(72.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(40.dp))
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(music.track.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        if (music.track.details.isNotEmpty()) {
            Text(music.track.details, color = Color.White.copy(alpha = 0.7f), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun CoverImage(cover: Bitmap?, modifier: Modifier) {
    Box(modifier.background(Color(0xFF3A4150)), contentAlignment = Alignment.Center) {
        if (cover != null) {
            val image = remember(cover) { cover.asImageBitmap() }
            Image(image, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        } else {
            Icon(Icons.Filled.MusicNote, null, tint = Color.White)
        }
    }
}

/** Wellenform des ganzen Liedes; bis sie gemessen ist (ein paar Sekunden) und bei sehr langen Mixen gleich hohe Balken. */
@Composable
private fun MusicStrip(music: LoadedMusic, modifier: Modifier) {
    val bars by produceState(FloatArray(STRIP_BARS) { FLAT_BAR }, music.file) {
        if (music.durationMs <= MAX_ANALYZED_MS) {
            withContext(Dispatchers.Default) { VoiceAnalyzer.frames(music.file) }?.takeIf { it.isNotEmpty() }?.let { value = MusicWaveform.of(it, STRIP_BARS) }
        }
    }
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier) {
        val slot = size.width / bars.size
        val width = slot * 0.62f
        bars.forEachIndexed { i, level ->
            val height = size.height * 0.86f * level
            drawRoundRect(color, Offset(i * slot + (slot - width) / 2, (size.height - height) / 2), Size(width, height), CornerRadius(width / 2))
        }
    }
}

/** Zeile im Editor zur gewählten Musik: Titel und Ausschnitt; Antippen ändert den Ausschnitt, „×“ nimmt die Musik weg. */
@Composable
fun MusicChip(music: StoryMusic, onEdit: () -> Unit, onRemove: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.18f))
            .clickable(onClickLabel = stringResource(R.string.dnsmusic_trim_title), onClick = onEdit)
            .padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(music.loaded.cover, Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            val track = music.loaded.track
            Text(
                listOf(track.title, track.artist).filter { it.isNotBlank() }.joinToString(" – "),
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(stringResource(R.string.video_trim_clip, VideoTrim.label(music.range)), color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp, maxLines = 1)
        }
        IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, stringResource(R.string.dnsmusic_remove), tint = Color.White) }
    }
}

/** Spielt den gewählten Ausschnitt in Schleife, solange der Editor zu sehen ist; [paused]: eine Auswahl ist offen. */
@Composable
fun MusicLoop(music: StoryMusic, paused: Boolean) {
    val context = LocalContext.current.applicationContext
    val player = remember { ExoPlayer.Builder(context).setMediaSourceFactory(MediaCompressor.exactAudio(context)).build().apply { repeatMode = Player.REPEAT_MODE_ONE } }
    LaunchedEffect(player, music) {
        val clip = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(music.range.startMs).setEndPositionMs(music.range.endMs).build()
        player.setMediaItem(MediaItem.Builder().setUri(Uri.fromFile(music.loaded.file)).setClippingConfiguration(clip).build())
        player.prepare()
    }
    LifecycleResumeEffect(player, paused) {
        player.playWhenReady = !paused
        onPauseOrDispose { player.playWhenReady = false }
    }
    SingleSoundSource(player)
    DisposableEffect(player) { onDispose { player.release() } }
}

private const val STRIP_BARS = 96
private const val FLAT_BAR = 0.35f

/** Längeres misst der Editor nicht aus (Mixe): Das dauerte zu lange. */
private const val MAX_ANALYZED_MS = 20 * 60_000L
