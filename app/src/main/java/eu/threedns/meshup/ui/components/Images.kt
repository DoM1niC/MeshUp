package eu.threedns.meshup.ui.components

import android.graphics.BitmapFactory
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Kleiner Bild-Cache für lokale Dateien — Avatare, Banner, Fotos im Chat. */
object ImageCache {
    private val cache = object : LruCache<String, ImageBitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    fun peek(path: String, maxPx: Int): ImageBitmap? = cache.get("$path@$maxPx")

    suspend fun load(path: String, maxPx: Int): ImageBitmap? {
        val key = "$path@$maxPx"
        cache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                if (bounds.outWidth <= 0) return@runCatching null
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
                BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
            }.getOrNull()?.also { cache.put(key, it) }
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

/** Rundes Profilbild; ohne Bild der graue Platzhalter wie bei WhatsApp. */
@Composable
fun Avatar(path: String?, size: Dp, modifier: Modifier = Modifier, group: Boolean = false) {
    val px = with(LocalDensity.current) { size.roundToPx() }
    val image = rememberLocalImage(path, px.coerceAtLeast(64))
    val colors = MeshTheme.chat
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(colors.avatarPlaceholder),
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) {
            Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size))
        } else {
            Icon(
                if (group) Icons.Filled.Group else Icons.Filled.Person,
                contentDescription = null,
                tint = colors.onAvatarPlaceholder,
                modifier = Modifier.size(size * 0.62f),
            )
        }
    }
}

val AvatarSmall = 40.dp
val AvatarList = 52.dp
