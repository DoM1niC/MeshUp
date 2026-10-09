package eu.threedns.meshup.ui.components

import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.data.MediaFiles
import eu.threedns.meshup.files.OrientedImages
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Kleiner Bild-Cache für lokale Dateien — Avatare, Banner, Fotos im Chat, Vollbild. Richtig gedreht: Als Datei bzw. im
 * Original empfangene Fotos tragen ihre Drehung oft nur als EXIF-Orientierung oder im HEIF-Container ([OrientedImages]).
 */
object ImageCache {
    private val cache = object : LruCache<String, ImageBitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    fun peek(path: String, maxPx: Int): ImageBitmap? = cache.get("$path@$maxPx")

    suspend fun load(path: String, maxPx: Int): ImageBitmap? {
        val key = "$path@$maxPx"
        cache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            // Nur in Zweierpotenzen verkleinert: Die lange Seite bleibt mindestens maxPx – Reserve fürs Zoomen.
            runCatching { OrientedImages.decode(File(path), maxPx, sampleOnly = true)?.asImageBitmap() }
                .getOrNull()?.also { cache.put(key, it) }
        }
    }
}

/**
 * Profil- und Gruppenbilder: ein eigener Cache neben [ImageCache]. Dort verdrängten große Fotos im Chat die kleinen
 * Bilder, und Chatliste, Sprachnachrichten oder „Senden an …“ zeigten kurz die Initialen, bis das Bild neu dekodiert war.
 * Dekodiert wird in festen Stufen ([bucket]) – 40, 48 und 52 dp teilen sich eine Fassung –, jedes Bild nur einmal
 * gleichzeitig. Fehlt eine Stufe noch, steht solange eine andere schon geladene da ([peek]). Die Pfade tragen den Hash
 * des Bildes (MediaFiles.saveAvatar): Ein geladenes Bild gilt für seinen Pfad, solange es ihn gibt.
 */
object AvatarImages {
    private val cache = object : LruCache<String, ImageBitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
    private val buckets = intArrayOf(96, 192, 384, 768)
    private val loading = ConcurrentHashMap<String, Deferred<ImageBitmap?>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Kleinste Stufe, die [px] Pixel abdeckt. */
    fun bucket(px: Int): Int = buckets.firstOrNull { px <= it } ?: 1024

    private fun key(path: String, bucket: Int) = "$path@$bucket"

    /** Schon geladen – in der passenden Stufe oder (als Übergang, lieber kurz unscharf als Initialen) in einer anderen. */
    fun peek(path: String, px: Int): ImageBitmap? {
        val wanted = bucket(px)
        cache.get(key(path, wanted))?.let { return it }
        return (buckets + 1024).sortedByDescending { it }.firstNotNullOfOrNull { b -> if (b == wanted) null else cache.get(key(path, b)) }
    }

    /** In der passenden Stufe geladen? */
    fun has(path: String, px: Int): Boolean = cache.get(key(path, bucket(px))) != null

    /** Laden (im Hintergrund); null, wenn die Datei fehlt oder kein Bild ist – dann merkt sich der Cache nichts. */
    suspend fun load(path: String, px: Int): ImageBitmap? {
        val k = key(path, bucket(px))
        cache.get(k)?.let { return it }
        val job = loading.computeIfAbsent(k) {
            scope.async(start = CoroutineStart.LAZY) {
                runCatching { OrientedImages.decode(File(path), bucket(px))?.asImageBitmap() }.getOrNull()?.also { cache.put(k, it) }
            }.also { d ->
                // Fertig (auch ohne Bild): aus der Liste, damit ein späterer Versuch die Datei neu liest.
                d.invokeOnCompletion { loading.remove(k, d) }
            }
        }
        job.start()
        return job.await()
    }
}

@Composable
fun rememberLocalImage(path: String?, maxPx: Int): ImageBitmap? {
    var bitmap by remember(path, maxPx) { mutableStateOf(path?.let { ImageCache.peek(it, maxPx) }) }
    LaunchedEffect(path, maxPx) {
        if (path != null && bitmap == null) bitmap = ImageCache.load(path, maxPx)
    }
    return bitmap
}

/** Bild eines [Avatar]: [image], sobald es da ist; [settled] = fertig versucht (bzw. gar kein Pfad) – erst dann Initialen. */
private class AvatarLoad(val image: ImageBitmap?, val settled: Boolean)

@Composable
private fun rememberAvatarImage(path: String?, px: Int): AvatarLoad {
    var image by remember(path, px) { mutableStateOf(path?.let { AvatarImages.peek(it, px) }) }
    var settled by remember(path, px) { mutableStateOf(path == null || AvatarImages.has(path, px)) }
    LaunchedEffect(path, px) {
        if (path == null) return@LaunchedEffect
        if (!AvatarImages.has(path, px)) AvatarImages.load(path, px)?.let { image = it }
        settled = true
        // Datei (noch) nicht da: Kommt sie unter diesem Pfad an – erstmals geholt oder verloren und neu geholt –, laden. Ein
        // neues Bild hätte einen neuen Pfad; derselbe Pfad meldet sich nur, wenn bisher nichts zu lesen war.
        while (image == null) {
            MediaFiles.avatarStored.first { it == path }
            AvatarImages.load(path, px)?.let { image = it }
        }
    }
    return AvatarLoad(image, settled)
}

/**
 * Rundes Profilbild. Ohne Bild: Initialen auf einer festen Farbe je Kontakt (wie bei WhatsApp),
 * ohne Namen der graue Platzhalter – mit [icon] dieses Symbol (z. B. das Megafon einer Broadcast-Liste).
 * [initialsColors] (Hintergrund, Schrift) ersetzt die Farbe je Kontakt, etwa durch den Akzent-Ton im Anrufbildschirm.
 * Solange ein Bild noch lädt, bleibt der Kreis leer (Platzhalterfarbe) – nicht kurz die Initialen und dann das Foto.
 */
@Composable
fun Avatar(
    path: String?,
    size: Dp,
    modifier: Modifier = Modifier,
    group: Boolean = false,
    name: String? = null,
    colorKey: String? = null,
    icon: ImageVector? = null,
    initialsColors: Pair<Color, Color>? = null,
) {
    val px = with(LocalDensity.current) { size.roundToPx() }
    val load = rememberAvatarImage(path, px.coerceAtLeast(64))
    val image = load.image
    val colors = MeshTheme.chat
    val initials = if (image == null && load.settled && !group && icon == null) initialsOf(name) else null
    val palette = initials?.let { initialsColors ?: colors.initials[Math.floorMod((colorKey ?: name ?: "").hashCode(), colors.initials.size)] }
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(palette?.first ?: colors.avatarPlaceholder),
        contentAlignment = Alignment.Center,
    ) {
        when {
            image != null -> Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size))
            // Lädt noch: nur die Platzhalterfarbe.
            !load.settled -> Unit
            initials != null -> Text(
                initials,
                color = palette!!.second,
                fontSize = with(LocalDensity.current) { (size * if (initials.length > 1) 0.36f else 0.42f).toSp() },
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            else -> Icon(
                icon ?: if (group) Icons.Filled.Group else Icons.Filled.Person,
                contentDescription = null,
                tint = colors.onAvatarPlaceholder,
                modifier = Modifier.size(size * 0.62f),
            )
        }
    }
}

/** „Laura" → „L", „Michael Schüler" → „MS"; Kurzkennungen („~1a2b…") bekommen keine Initialen. */
fun initialsOf(name: String?): String? {
    val words = name?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("~") }
        ?.split(Regex("\\s+"))
        ?.mapNotNull { w -> w.firstOrNull { it.isLetterOrDigit() } }
        ?: return null
    if (words.isEmpty()) return null
    return (if (words.size >= 2) "${words.first()}${words.last()}" else "${words.first()}").uppercase()
}

val AvatarSmall = 40.dp
val AvatarList = 52.dp
