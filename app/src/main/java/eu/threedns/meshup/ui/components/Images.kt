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
import eu.threedns.meshup.files.OrientedImages
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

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

@Composable
fun rememberLocalImage(path: String?, maxPx: Int): ImageBitmap? {
    var bitmap by remember(path, maxPx) { mutableStateOf(path?.let { ImageCache.peek(it, maxPx) }) }
    LaunchedEffect(path, maxPx) {
        if (path != null && bitmap == null) bitmap = ImageCache.load(path, maxPx)
    }
    return bitmap
}

/**
 * Rundes Profilbild. Ohne Bild: Initialen auf einer festen Farbe je Kontakt (wie bei WhatsApp),
 * ohne Namen der graue Platzhalter – mit [icon] dieses Symbol (z. B. das Megafon einer Broadcast-Liste).
 * [initialsColors] (Hintergrund, Schrift) ersetzt die Farbe je Kontakt, etwa durch den Akzent-Ton im Anrufbildschirm.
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
    val image = rememberLocalImage(path, px.coerceAtLeast(64))
    val colors = MeshTheme.chat
    val initials = if (image == null && !group && icon == null) initialsOf(name) else null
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
