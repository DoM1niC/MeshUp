package eu.threedns.meshup.ui.chat

import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import eu.threedns.meshup.R
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.files.GifMedia
import eu.threedns.meshup.files.P2PDataSource
import eu.threedns.meshup.ui.nav.LocalContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * „GIFs automatisch abspielen“, einmal oben gelesen (der Chat liest die Einstellungen ohnehin) und an die Blasen
 * weitergereicht – sonst sammelte jede Foto-Blase die Einstellungen selbst. null = nicht gesetzt (dann liest die Blase selbst).
 */
internal val LocalGifAutoplay = compositionLocalOf<Boolean?> { null }

/** „GIFs automatisch abspielen“ (Einstellungen → Chats). */
@Composable
internal fun rememberGifAutoplay(): Boolean {
    LocalGifAutoplay.current?.let { return it }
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
        // Schon dekodiert (etwa beim Zurückscrollen): nicht noch einmal ganz entschlüsseln und dekodieren.
        val key = "file:$fileId@$GIF_MAX_PX"
        val decoded = GifCache.take(key) ?: withContext(Dispatchers.IO) {
            runCatching {
                val bytes = ByteArrayOutputStream().also { transfers.export(fileId, it) }.toByteArray()
                decodeGif(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), GIF_MAX_PX).also { GifCache.remember(key, it.memoryBytes() + bytes.size) }
            }.getOrNull()
        }
        value = decoded
        // Nicht mehr zu sehen: zurück in den Cache (solange die Blase sie zeigt, gehört sie ihr allein).
        if (decoded != null) awaitDispose { GifCache.give(key, decoded) }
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
        val f = file ?: run {
            value = null
            return@produceState
        }
        // Je Datei (samt Länge und Änderungszeit) gemerkt, ob sie animiert ist – die allermeisten Fotos sind es nicht, und die
        // Blase öffnete sonst bei jedem Hineinscrollen die Datei; eine animierte bleibt dekodiert im Cache.
        val found = withContext(Dispatchers.IO) { runCatching { findAnimation(f, maxPx) }.getOrNull() }
        value = found?.second
        if (found != null) awaitDispose { GifCache.give(found.first, found.second) }
    }
    return state.value
}

/** Animation in [f] (Schlüssel im [GifCache] und Drawable) bzw. null, wenn die Datei keine ist. Nicht im Hauptthread. */
private fun findAnimation(f: File, maxPx: Int): Pair<String, Drawable>? {
    val id = GifCache.fileKey(f) ?: return null
    if (GifCache.animated(id) == false) return null
    val key = "$id@$maxPx"
    GifCache.take(key)?.let { return key to it }
    val animated = GifCache.animated(id) ?: run {
        val head = ByteArray(32)
        val read = f.inputStream().use { it.read(head) }
        (read >= 6 && GifMedia.looksAnimated(head.copyOf(read))).also { GifCache.setAnimated(id, it) }
    }
    if (!animated) return null
    val drawable = decodeGif(ImageDecoder.createSource(f), maxPx)
    if (drawable !is AnimatedImageDrawable) {
        // Sieht nach Animation aus, hat aber nur ein Bild: künftig gleich das Standbild.
        GifCache.setAnimated(id, false)
        return null
    }
    GifCache.remember(key, drawable.memoryBytes())
    return key to drawable
}

private fun decodeGif(source: ImageDecoder.Source, maxPx: Int): Drawable =
    ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
        if (!GifRules.playable(info.size.width, info.size.height)) throw IOException("Animation zu groß: ${info.size}")
        val longest = max(info.size.width, info.size.height)
        if (longest > maxPx) {
            val scale = maxPx.toFloat() / longest
            decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1), (info.size.height * scale).roundToInt().coerceAtLeast(1))
        }
    }

/** Reine Regeln für Animationen aus Nachrichten – ohne Android, prüfbar. */
internal object GifRules {
    /** Wie ein Foto mit 16 Megapixeln – mehr hat kein GIF und kein Sticker, der abgespielt werden soll. */
    private const val MAX_PIXELS = 4096L * 4096L

    /**
     * Darf eine Animation mit diesen Maßen laufen? Android hält ihre Bilder beim Abspielen in Originalgröße, und in wenigen
     * Kilobyte GIF passen 65535 × 65535 Pixel – das sprengte den Speicher. Zu große zeigen ihr Standbild.
     */
    fun playable(width: Int, height: Int): Boolean = width.toLong() * height <= MAX_PIXELS
}

/** Ungefährer Speicher einer dekodierten Animation (zwei Bilder: das gezeigte und das nächste). */
private fun Drawable.memoryBytes(): Int = (intrinsicWidth.coerceAtLeast(1) * intrinsicHeight.coerceAtLeast(1) * 8).coerceAtLeast(64 * 1024)

/**
 * Kleiner Cache für Animationen im Chat: ob eine Datei animiert ist (je Pfad, Länge und Änderungszeit) und schon dekodierte
 * Animationen. Eine Animation gehört immer nur einer Blase ([take] nimmt sie heraus, [give] legt sie zurück) – ein Drawable
 * läuft nur an einer Stelle zugleich. Begrenzt auf [MAX_BYTES] (geschätzt) und damit auf wenige Dateien.
 */
internal object GifCache {
    private const val MAX_BYTES = 32 * 1024 * 1024

    /** Je Eintrag mindestens so viel – eine Animation aus einer Datei hält diese offen, also nicht zu viele. */
    private const val MIN_ENTRY_BYTES = 2 * 1024 * 1024

    private val animated = LruCache<String, Boolean>(512)
    private val sizes = LruCache<String, Int>(256)
    private val idle = object : LruCache<String, Drawable>(MAX_BYTES) {
        override fun sizeOf(key: String, value: Drawable) = (sizes.get(key) ?: 0).coerceAtLeast(MIN_ENTRY_BYTES)
    }

    /** Pfad mit Länge und Änderungszeit – eine neu geschriebene Datei gilt als andere; null = gibt es nicht. Nicht im Hauptthread. */
    fun fileKey(f: File): String? {
        val length = f.length()
        if (length <= 0L) return null
        return "${f.path}|$length|${f.lastModified()}"
    }

    fun animated(fileKey: String): Boolean? = animated.get(fileKey)

    fun setAnimated(fileKey: String, value: Boolean) {
        animated.put(fileKey, value)
    }

    /** Größe einer neu dekodierten Animation merken (für ihren Platz im Cache). */
    fun remember(key: String, bytes: Int) {
        sizes.put(key, bytes)
    }

    /** Freie Animation zu [key] – aus dem Cache genommen, gehört sie jetzt dem Aufrufer; null = keine. */
    fun take(key: String): Drawable? = idle.remove(key)

    /** Animation zurücklegen, wenn ihre Blase sie nicht mehr zeigt. */
    fun give(key: String, drawable: Drawable) {
        (drawable as? Animatable)?.stop()
        idle.put(key, drawable)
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
            // Bricht Lottie mittendrin ab (abgefangen, safeMode), blieben Verschiebung und Ausschnitt sonst für alles danach.
            val saved = canvas.nativeCanvas.save()
            drawable.draw(canvas.nativeCanvas)
            canvas.nativeCanvas.restoreToCount(saved)
        }
    }
}

/**
 * Player für GIF-Videos eines Chats: höchstens [MAX] zugleich und wiederverwendet – vorher baute jede sichtbare Blase im
 * Hauptthread einen eigenen ExoPlayer. Gebaut wird im Hintergrund (ExoPlayer erlaubt das, solange alles Weitere im
 * Hauptthread läuft); wer keinen bekommt, zeigt das Standbild, bis einer frei wird. Nur auf dem Hauptthread benutzen.
 */
@Stable
internal class GifPlayers(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val all = ArrayList<ExoPlayer>()
    private val free = ArrayList<ExoPlayer>()
    private val queue = ArrayList<Any>()
    private val owners = mutableStateMapOf<Any, ExoPlayer>()
    private var building = 0
    private var released = false

    /** Player für [owner], sobald einer frei ist (Zustand: die Blase setzt sich dann neu zusammen). */
    fun player(owner: Any): ExoPlayer? = owners[owner]

    fun request(owner: Any) {
        if (released || owner in owners || owner in queue) return
        queue += owner
        assign()
    }

    /** Die Blase ist weg: ihr Player hält an, leert sich und geht an die nächste wartende. */
    fun release(owner: Any) {
        queue -= owner
        val p = owners.remove(owner) ?: return
        p.playWhenReady = false
        p.stop()
        p.clearMediaItems()
        free += p
        assign()
    }

    private fun assign() {
        while (queue.isNotEmpty() && free.isNotEmpty()) owners[queue.removeAt(0)] = free.removeAt(free.size - 1)
        repeat(minOf(queue.size, MAX - all.size - building).coerceAtLeast(0)) {
            building++
            scope.launch {
                val p = withContext(Dispatchers.Default) {
                    ExoPlayer.Builder(app, videoRenderers(app, softwareDecoder = false)).setLooper(Looper.getMainLooper()).build()
                }
                building--
                if (released) {
                    p.release()
                    return@launch
                }
                p.volume = 0f
                p.repeatMode = Player.REPEAT_MODE_ONE
                all += p
                free += p
                assign()
            }
        }
    }

    /** Chat geschlossen: alle Player freigeben (auch die noch im Bau – sie geben sich danach selbst frei). */
    fun releaseAll() {
        released = true
        owners.clear()
        queue.clear()
        free.clear()
        all.forEach { it.release() }
        all.clear()
    }

    private companion object {
        const val MAX = 3
    }
}

/** Pool der GIF-Player im offenen Chat; null = keiner (dann baut [GifVideo] selbst einen). */
internal val LocalGifPlayers = compositionLocalOf<GifPlayers?> { null }

/** Pool für die GIF-Videos eines Chats; gibt alle Player frei, wenn der Chat geht. */
@Composable
internal fun rememberGifPlayers(): GifPlayers {
    val context = LocalContext.current
    val pool = remember { GifPlayers(context) }
    DisposableEffect(pool) { onDispose { pool.releaseAll() } }
    return pool
}

/**
 * GIF als Video (etwa aus WhatsApp: kurzes MP4 ohne Ton): stumm in Schleife, ohne Bedienung, das Bild füllt den Rahmen.
 * Den Player leiht die Blase aus dem Pool des Chats ([LocalGifPlayers]), solange sie zu sehen ist; bis zum ersten Bild
 * bleibt das Vorschaubild darunter sichtbar.
 */
@Composable
internal fun GifVideo(fileId: String, mime: String, playing: Boolean, modifier: Modifier = Modifier) {
    // Im Hintergrund nicht weiter dekodieren (bis zu drei Player je Chat liefen sonst durch).
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    @Suppress("NAME_SHADOWING")
    val playing = playing && lifecycle.isAtLeast(Lifecycle.State.STARTED)
    val pool = LocalGifPlayers.current
    if (pool == null) {
        OwnGifVideo(fileId, mime, playing, modifier)
        return
    }
    val transfers = LocalContainer.current.transfers
    val owner = remember { Any() }
    DisposableEffect(pool, owner) {
        pool.request(owner)
        onDispose { pool.release(owner) }
    }
    val player = pool.player(owner) ?: return
    var firstFrame by remember(player, fileId) { mutableStateOf(false) }
    DisposableEffect(player, fileId) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                firstFrame = true
            }
        }
        player.addListener(listener)
        player.setMediaSource(gifSource(transfers, fileId, mime))
        player.prepare()
        onDispose { player.removeListener(listener) }
    }
    LaunchedEffect(player, playing) { player.playWhenReady = playing }
    GifPlayerView(player, firstFrame, modifier)
}

/** Ohne Pool (etwa in der Nachrichteninfo): ein eigener Player, der mit der Blase geht. */
@Composable
private fun OwnGifVideo(fileId: String, mime: String, playing: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val transfers = LocalContainer.current.transfers
    var firstFrame by remember(fileId) { mutableStateOf(false) }
    val player = remember(fileId) {
        ExoPlayer.Builder(context, videoRenderers(context, softwareDecoder = false)).build().apply {
            volume = 0f
            repeatMode = Player.REPEAT_MODE_ONE
            setMediaSource(gifSource(transfers, fileId, mime))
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
    GifPlayerView(player, firstFrame, modifier)
}

private fun gifSource(transfers: FileTransfers, fileId: String, mime: String) =
    ProgressiveMediaSource.Factory(P2PDataSource.Factory(transfers, fileId))
        .createMediaSource(MediaItem.Builder().setUri("meshup-file://$fileId").setMimeType(mime).build())

@Composable
private fun GifPlayerView(player: ExoPlayer, firstFrame: Boolean, modifier: Modifier) {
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
