package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.ui.components.navigationBottom
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.os.CancellationSignal
import android.util.LruCache
import android.util.Size
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.files.DeviceMedia
import eu.threedns.meshup.files.DeviceMediaStore
import eu.threedns.meshup.files.ImageAlpha
import eu.threedns.meshup.files.OrientedImages
import eu.threedns.meshup.files.withWhiteBackground
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/**
 * Vorschaubilder der Galerie über ContentResolver.loadThumbnail – Android hält sie ohnehin vorrätig –,
 * dazu ein kleiner Speicher-Cache, damit beim Zurückwischen und beim nächsten Öffnen nichts flackert. Durchsichtige
 * PNG und WebP dekodiert die App selbst und legt sie auf Weiß ([transparent]); im System-Vorschaubild wären sie schwarz.
 */
object MediaThumbnails {
    private val cache = object : LruCache<String, ImageBitmap>(cacheBytes()) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    // Wenige Threads: Beim schnellen Wischen sollen nicht Dutzende Vorschaubilder gleichzeitig entstehen.
    private val pool = Executors.newFixedThreadPool(3) { Thread(it, "MeshUp-Vorschau").apply { isDaemon = true } }

    private fun cacheBytes(): Int = (Runtime.getRuntime().maxMemory() / 8).coerceAtMost(32L * 1024 * 1024).toInt()

    private fun key(item: DeviceMedia) = "${item.id}:${item.modifiedSec}"

    fun peek(item: DeviceMedia): ImageBitmap? = cache.get(key(item))

    /** Vorschaubild mit mindestens etwa [px] Pixeln; null = nicht lesbar. Abbrechen bricht auch das Laden ab. */
    suspend fun load(resolver: ContentResolver, item: DeviceMedia, px: Int): ImageBitmap? {
        peek(item)?.let { return it }
        return suspendCancellableCoroutine { cont ->
            val signal = CancellationSignal()
            cont.invokeOnCancellation { signal.cancel() }
            pool.execute {
                // Inzwischen aus dem Bild gewischt: gar nicht erst laden.
                if (!cont.isActive) return@execute
                val bitmap = try {
                    (transparent(resolver, item, px, signal) ?: resolver.loadThumbnail(item.uri, Size(px, px), signal)).asImageBitmap()
                } catch (e: Exception) {
                    null // abgebrochen, Datei kaputt oder nicht mehr freigegeben
                }
                if (bitmap != null) cache.put(key(item), bitmap)
                cont.resume(bitmap)
            }
        }
    }

    /**
     * Die Vorschaubilder des Systems sind JPEGs: Durchsichtiges einer PNG oder WebP (Logo, Sticker, Grafik) erscheint
     * darin schwarz. Nur für solche Bilder mit Alphakanal ([ImageAlpha], liest nur den Dateikopf) ein eigenes kleines
     * Vorschaubild, verkleinert schon beim Dekodieren und auf Weiß gelegt – wie das Foto später im Chat. Alle anderen
     * behalten das schnelle des Systems (null), ebenso, wenn das eigene scheitert.
     */
    private fun transparent(resolver: ContentResolver, item: DeviceMedia, px: Int, signal: CancellationSignal): Bitmap? {
        if (item.video || !ImageAlpha.candidate(item.mime)) return null
        val alpha = runCatching { resolver.openInputStream(item.uri)?.use { ImageAlpha.mayHaveAlpha(it) } }.getOrNull() ?: return null
        if (!alpha || signal.isCanceled) return null
        val decoded = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, item.uri)) { decoder, info, _ ->
                // Software: withWhiteBackground liest die Pixel.
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                // Bewegte WebP: das erste Bild genügt; abgeschnittene Datei: zeigen, was da ist.
                decoder.setOnPartialImageListener { true }
                // Die Kachel zeigt die Mitte als Quadrat: die kürzere Seite muss reichen, nur das Quadrat wird behalten
                // (spart Speicher im Cache, auch bei sehr langen Bildern).
                val (w, h) = OrientedImages.fitOutside(info.size.width, info.size.height, px)
                if (w < info.size.width) decoder.setTargetSize(w, h)
                val side = minOf(w, h)
                decoder.crop = Rect((w - side) / 2, (h - side) / 2, (w - side) / 2 + side, (h - side) / 2 + side)
            }
        }.getOrNull() ?: return null
        val white = decoded.withWhiteBackground()
        if (white !== decoded) decoded.recycle()
        return white
    }
}

/** Die Galerie im Anhänge-Blatt: seitenweise geladen, neueste zuerst. */
@Stable
class RecentMediaState(private val store: DeviceMediaStore, private val imagesOnly: Boolean) {
    var items by mutableStateOf<List<DeviceMedia>>(emptyList())
        private set

    /** Die erste Seite ist da – erst dann darf „Keine Fotos“ erscheinen. */
    var loaded by mutableStateOf(false)
        private set
    private var complete = false
    private val mutex = Mutex()

    /** Neu laden (nach einer Freigabe, zurück in der App) – so viele, wie schon geladen waren. */
    suspend fun reload() = mutex.withLock {
        val count = maxOf(items.size, PAGE_SIZE)
        val fresh = store.page(null, count, imagesOnly)
        items = fresh
        complete = fresh.size < count
        loaded = true
    }

    /** Nächste Seite, wenn das Raster ans Ende kommt. */
    suspend fun loadMore() {
        if (complete || !loaded || mutex.isLocked) return
        mutex.withLock {
            if (complete) return
            val next = store.page(items.lastOrNull(), PAGE_SIZE, imagesOnly)
            // Doppelte Schlüssel brächten das Raster zum Absturz – falls sich der MediaStore zwischendurch ändert.
            if (next.isNotEmpty()) items = (items + next).distinctBy { it.id }
            complete = next.size < PAGE_SIZE
        }
    }

    /** Zugriff entzogen: nichts mehr zeigen. */
    fun clear() {
        items = emptyList()
        complete = false
        loaded = false
    }

    companion object {
        const val PAGE_SIZE = 60
    }
}

private val TileShape = RoundedCornerShape(4.dp)

/** Ein Foto oder Video im Raster; [number] > 0 = an dieser Stelle ausgewählt, [selecting] = Mehrfachauswahl läuft. */
@Composable
fun MediaTile(item: DeviceMedia, thumbPx: Int, number: Int, selecting: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val thumb by produceState(MediaThumbnails.peek(item), item.id, item.modifiedSec) {
        if (value == null) value = MediaThumbnails.load(resolver, item, thumbPx)
    }
    val appear by animateFloatAsState(if (thumb != null) 1f else 0f, label = "vorschau")
    val selected = number > 0
    val inset by animateDpAsState(if (selected) 10.dp else 0.dp, label = "auswahl")
    val description = if (item.video) stringResource(R.string.chat_attach_video_duration, videoDuration(item.durationMs)) else stringResource(R.string.chat_photo)
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(TileShape)
            .background(if (selected) MeshTheme.chat.selection else MaterialTheme.colorScheme.surfaceContainerHighest)
            .combinedClickable(
                onLongClickLabel = stringResource(R.string.chat_attach_select),
                onLongClick = onLongClick,
                onClick = onClick,
            )
            .semantics {
                contentDescription = description
                this.selected = selected
            },
    ) {
        Box(
            Modifier
                .matchParentSize()
                .padding(inset)
                .clip(RoundedCornerShape(if (selected) 6.dp else 0.dp)),
        ) {
            thumb?.let {
                Image(
                    it,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .matchParentSize()
                        .alpha(appear),
                )
            }
            if (item.video) VideoBadge(item.durationMs, Modifier.align(Alignment.BottomStart))
        }
        if (selecting) {
            SelectionMark(
                number,
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp),
            )
        }
    }
}

/** Unten im Vorschaubild: Videosymbol und Dauer auf einem dunklen Verlauf. */
@Composable
private fun VideoBadge(durationMs: Long, modifier: Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f))))
            .padding(start = 5.dp, end = 6.dp, top = 10.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Videocam, null, tint = Color.White, modifier = Modifier.size(16.dp))
        Spacer(Modifier.weight(1f))
        if (durationMs > 0) {
            Text(videoDuration(durationMs), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

/** Kreis oben rechts: leer = auswählbar, mit Nummer = ausgewählt (Reihenfolge im Album). */
@Composable
private fun SelectionMark(number: Int, modifier: Modifier) {
    val colors = MeshTheme.chat
    Box(
        modifier
            .size(24.dp)
            .clip(CircleShape)
            .background(if (number > 0) colors.unreadBadge else Color.Black.copy(alpha = 0.25f))
            .border(2.dp, Color.White, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (number > 0) Text("$number", color = colors.onUnreadBadge, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

/** Erste Kachel: Foto mit der Kamera aufnehmen. */
@Composable
fun CameraTile(onClick: () -> Unit) {
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(TileShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(AttachColors.Camera),
                contentAlignment = Alignment.Center,
            ) { Icon(AttachIcons.Camera, null, tint = Color.White, modifier = Modifier.size(24.dp)) }
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.chat_camera),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Neben der Kamera, solange die App keine Fotos sehen darf: „Zugriff auf Fotos erlauben“ – oder, wenn
 * Android nicht mehr fragt ([blocked]), der Weg in die App-Einstellungen.
 */
@Composable
fun MediaAccessTile(blocked: Boolean, minHeight: Dp, onClick: () -> Unit) {
    HintTile(
        title = stringResource(if (blocked) R.string.chat_attach_media_settings else R.string.chat_attach_media_allow),
        text = stringResource(if (blocked) R.string.chat_attach_media_settings_hint else R.string.chat_attach_media_allow_hint),
        minHeight = minHeight,
        onClick = onClick,
    )
}

/** Zugriff da, aber keine Fotos oder Videos auf dem Gerät. */
@Composable
fun MediaEmptyTile(minHeight: Dp) {
    HintTile(title = stringResource(R.string.chat_attach_media_empty), text = null, minHeight = minHeight, onClick = null)
}

@Composable
private fun HintTile(title: String, text: String?, minHeight: Dp, onClick: (() -> Unit)?) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
            .clip(TileShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Outlined.PhotoLibrary,
            null,
            tint = if (onClick != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(28.dp),
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (onClick != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            if (text != null) {
                Text(text, fontSize = 12.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Ab Android 14 bei Teilfreigabe: Hinweis über dem Raster und der Weg, mehr freizugeben. */
@Composable
fun PartialAccessHint(onMore: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Info, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            stringResource(R.string.chat_attach_media_partial),
            fontSize = 13.sp,
            lineHeight = 17.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onMore) { Text(stringResource(R.string.chat_attach_media_more)) }
    }
}

/** Kopfzeile über dem Raster in voller Höhe, sobald die Aktionen weggescrollt sind. */
@Composable
fun MediaHeader(onCollapse: () -> Unit) {
    // Inhaltsfarbe ausdrücklich: Im Farbschema der App gleicht surfaceContainer surfaceVariant (sonst grauer Titel).
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onCollapse) { Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.chat_attach_collapse)) }
            Text(stringResource(R.string.chat_attach_media_title), style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** Höhe der Auswahlleiste ohne den Platz für die Navigationsleiste. */
val SelectionBarHeight = 64.dp

/** Unten während der Mehrfachauswahl: Anzahl, Auswahl aufheben, Senden (öffnet den Sendedialog als Album). */
@Composable
fun SelectionBar(count: Int, onClear: () -> Unit, onSend: () -> Unit) {
    val colors = MeshTheme.chat
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 6.dp,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBottom)
                .height(SelectionBarHeight)
                .padding(start = 4.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClear) { Icon(Icons.Filled.Close, stringResource(R.string.chat_attach_clear_selection)) }
            Text(
                pluralStringResource(R.plurals.chat_attach_selected, count, count),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            Box {
                val description = stringResource(R.string.chat_attach_send_selection)
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(colors.sendButton)
                        .clickable(role = Role.Button, onClick = onSend)
                        .semantics { contentDescription = description },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.AutoMirrored.Filled.Send, null, tint = colors.onSendButton) }
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, colors.sendButton, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Text("$count", color = MaterialTheme.colorScheme.onSurface, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
            }
        }
    }
}

/** „0:07“, „12:30“, „1:02:03“. */
fun videoDuration(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
