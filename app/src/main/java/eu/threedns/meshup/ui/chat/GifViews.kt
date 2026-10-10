package eu.threedns.meshup.ui.chat

import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import eu.threedns.meshup.R
import eu.threedns.meshup.files.GifMedia
import eu.threedns.meshup.files.P2PDataSource
import eu.threedns.meshup.ui.nav.LocalContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/** „GIFs automatisch abspielen“ (Einstellungen → Chats). */
@Composable
internal fun rememberGifAutoplay(): Boolean {
    val settings by LocalContainer.current.settings.settings.collectAsStateWithLifecycle()
    return settings.gifAutoplay
}

/** So groß wird ein GIF im Chat höchstens entschlüsselt (längere Seite in px) – spart Speicher bei großen Animationen. */
private const val GIF_MAX_PX = 720

/**
 * GIF-Datei einer Datei-Nachricht als Animation: ganz entschlüsselt in den Speicher (nicht als Kopie auf den Speicher des
 * Geräts) und mit ImageDecoder dekodiert, auf höchstens [GIF_MAX_PX] verkleinert. null, solange sie lädt, nicht fertig
 * übertragen ist ([ready]) oder zu groß ist ([GifMedia.MAX_ANIMATED_BYTES]) – dann bleibt das Vorschaubild.
 */
@Composable
internal fun rememberGifDrawable(fileId: String?, ready: Boolean, size: Long): Drawable? {
    val transfers = LocalContainer.current.transfers
    val state = produceState<Drawable?>(null, fileId, ready) {
        if (fileId == null || !ready || size > GifMedia.MAX_ANIMATED_BYTES) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            runCatching {
                val bytes = ByteArrayOutputStream().also { transfers.export(fileId, it) }.toByteArray()
                decodeGif(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), GIF_MAX_PX)
            }.getOrNull()
        }
    }
    return state.value
}

/**
 * Animiertes Bild aus einer Datei (GIF bzw. animiertes WebP), etwa ein Foto in der Blase oder im Vollbild; auf [maxPx]
 * verkleinert. null, wenn die Datei keine Animation ist – dann zeigt der Aufrufer das Standbild wie bisher.
 */
@Composable
internal fun rememberAnimatedImage(file: File?, maxPx: Int = Int.MAX_VALUE): Drawable? {
    val state = produceState<Drawable?>(null, file, maxPx) {
        value = file?.let { f ->
            withContext(Dispatchers.IO) {
                runCatching {
                    val head = ByteArray(32)
                    val read = f.inputStream().use { it.read(head) }
                    if (read >= 6 && GifMedia.looksAnimated(head.copyOf(read))) {
                        decodeGif(ImageDecoder.createSource(f), maxPx).takeIf { it is AnimatedImageDrawable }
                    } else {
                        null
                    }
                }.getOrNull()
            }
        }
    }
    return state.value
}

private fun decodeGif(source: ImageDecoder.Source, maxPx: Int): Drawable =
    ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
        val longest = max(info.size.width, info.size.height)
        if (longest > maxPx) {
            val scale = maxPx.toFloat() / longest
            decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1), (info.size.height * scale).roundToInt().coerceAtLeast(1))
        }
    }

/**
 * Animation zeichnen: läuft in Schleife, solange [playing]; angehalten bleibt das aktuelle Bild stehen (anfangs das erste).
 */
@Composable
internal fun GifImage(drawable: Drawable, playing: Boolean, modifier: Modifier = Modifier, contentScale: ContentScale = ContentScale.Crop) {
    val painter = remember(drawable) { DrawablePainter(drawable) }
    LaunchedEffect(drawable, playing) {
        (drawable as? AnimatedImageDrawable)?.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
        val anim = drawable as? Animatable ?: return@LaunchedEffect
        if (playing) anim.start() else anim.stop()
    }
    Image(painter, null, modifier, contentScale = contentScale)
}

/**
 * Drawable als Painter: Jedes neue Bild der Animation (invalidateSelf) zeichnet neu, ohne neu zusammenzusetzen. Aufgaben
 * der Animation laufen über den Haupt-Looper; beim Verlassen hält sie an.
 */
private class DrawablePainter(private val drawable: Drawable) : Painter(), RememberObserver {
    private var frame by mutableIntStateOf(0)
    private val handler = Handler(Looper.getMainLooper())
    private val callback = object : Drawable.Callback {
        override fun invalidateDrawable(who: Drawable) {
            frame++
        }

        override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) {
            handler.postAtTime(what, `when`)
        }

        override fun unscheduleDrawable(who: Drawable, what: Runnable) {
            handler.removeCallbacks(what)
        }
    }

    override fun onRemembered() {
        drawable.callback = callback
        drawable.setVisible(true, true)
    }

    override fun onForgotten() {
        (drawable as? Animatable)?.stop()
        drawable.setVisible(false, false)
        drawable.callback = null
    }

    override fun onAbandoned() = onForgotten()

    override val intrinsicSize: Size
        get() = if (drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0) Size(drawable.intrinsicWidth.toFloat(), drawable.intrinsicHeight.toFloat()) else Size.Unspecified

    override fun DrawScope.onDraw() {
        frame // gelesen: Ein neues Bild der Animation zeichnet neu.
        drawIntoCanvas { canvas ->
            drawable.setBounds(0, 0, size.width.roundToInt(), size.height.roundToInt())
            drawable.draw(canvas.nativeCanvas)
        }
    }
}

/**
 * GIF als Video (etwa aus WhatsApp: kurzes MP4 ohne Ton): stumm in Schleife, ohne Bedienung, das Bild füllt den Rahmen.
 * Der Player entsteht erst hier (nur für sichtbare Blasen) und geht mit ihnen; bis zum ersten Bild bleibt das
 * Vorschaubild darunter sichtbar.
 */
@Composable
internal fun GifVideo(fileId: String, mime: String, playing: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val transfers = LocalContainer.current.transfers
    var firstFrame by remember(fileId) { mutableStateOf(false) }
    val player = remember(fileId) {
        ExoPlayer.Builder(context, videoRenderers(context, softwareDecoder = false)).build().apply {
            volume = 0f
            repeatMode = Player.REPEAT_MODE_ONE
            setMediaSource(
                ProgressiveMediaSource.Factory(P2PDataSource.Factory(transfers, fileId))
                    .createMediaSource(MediaItem.Builder().setUri("meshup-file://$fileId").setMimeType(mime).build()),
            )
            prepare()
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                firstFrame = true
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(player, playing) { player.playWhenReady = playing }
    AndroidView(
        factory = { ctx -> LayoutInflater.from(ctx).inflate(R.layout.gif_video_player, null) as PlayerView },
        update = { it.player = player },
        onRelease = { it.player = null },
        modifier = modifier.alpha(if (firstFrame) 1f else 0f),
    )
}

/** Runder „GIF“-Knopf mitten auf dem Standbild (Autoplay aus): ein Tipp spielt ab. */
@Composable
internal fun GifPlayBadge(modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(56.dp)
            .background(Color.Black.copy(alpha = 0.5f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(stringResource(R.string.chat_gif), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

/** Kleine „GIF“-Kennung in der Pille unten links (statt Dauer und Größe). */
@Composable
internal fun GifLabel() {
    Text(stringResource(R.string.chat_gif), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 2.dp))
}
