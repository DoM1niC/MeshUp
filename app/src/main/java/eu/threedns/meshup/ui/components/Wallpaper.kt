package eu.threedns.meshup.ui.components

import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Cake
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.LocalCafe
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Pets
import androidx.compose.material.icons.outlined.Spa
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.ui.theme.MeshTheme

/**
 * Chat-Hintergrund mit dezentem Kritzelmuster, angelehnt an WhatsApp. [color]: eigene Farbe statt der des Designs (Hintergrund
 * je Chat, data.ChatWallpapers) – im dunklen Design um [dim] abgedunkelt wie ein Bild, das Muster passt sich ihrer Helligkeit an.
 */
@Composable
fun Modifier.chatWallpaper(image: ImageBitmap? = null, pattern: Boolean = true, dim: Float = 0f, color: Color? = null): Modifier {
    val colors = MeshTheme.chat
    val dark = colors.wallpaper.luminance() < 0.5f
    val base = when {
        color == null -> colors.wallpaper
        dark && dim > 0f -> androidx.compose.ui.graphics.lerp(color, Color.Black, dim.coerceIn(0f, 1f))
        else -> color
    }
    if (image != null) {
        return this
            .background(colors.wallpaper)
            .drawWithCache {
                // Wie ContentScale.Crop: Bild füllt die Fläche, mittig ausgeschnitten.
                val scale = maxOf(size.width / image.width, size.height / image.height)
                val w = (size.width / scale).toInt().coerceAtMost(image.width)
                val h = (size.height / scale).toInt().coerceAtMost(image.height)
                val src = IntOffset((image.width - w) / 2, (image.height - h) / 2)
                onDrawBehind {
                    drawImage(image, srcOffset = src, srcSize = IntSize(w, h), dstSize = IntSize(size.width.toInt(), size.height.toInt()))
                    if (dark && dim > 0f) drawRect(Color.Black.copy(alpha = dim))
                }
            }
    }
    if (!pattern) return this.background(base)
    val painters = listOf(
        Icons.Outlined.ChatBubbleOutline, Icons.Outlined.FavoriteBorder, Icons.Outlined.StarOutline,
        Icons.Outlined.CameraAlt, Icons.Outlined.MusicNote, Icons.Outlined.Cloud, Icons.Outlined.Pets,
        Icons.Outlined.Cake, Icons.Outlined.LocalCafe, Icons.Outlined.EmojiEmotions, Icons.Outlined.Spa,
        Icons.Outlined.WbSunny, Icons.Outlined.Headphones,
    ).map { rememberVectorPainter(it) }
    // Auf eigener Farbe: dunkles Muster auf hellem Grund, helles auf dunklem – so dezent wie im Design.
    val doodle = when {
        color == null -> colors.doodle
        base.luminance() > 0.5f -> Color.Black.copy(alpha = 0.07f)
        else -> Color.White.copy(alpha = 0.05f)
    }
    val tint = ColorFilter.tint(doodle)
    // Das Muster zeichnet über den Rand hinaus (angeschnittene Symbole) – ohne Beschnitt läge es neben der Fläche,
    // etwa im Querformat im seitlichen Rand unter Navigationsleiste oder Kamera-Aussparung.
    return this
        .clipToBounds()
        .background(base)
        .drawWithCache {
            val cell = 58.dp.toPx()
            val icon = 22.dp.toPx()
            onDrawBehind {
                var row = 0
                var y = -cell / 2
                while (y < size.height + cell) {
                    var col = 0
                    var x = if (row % 2 == 0) -cell / 2 else 0f
                    while (x < size.width + cell) {
                        // Deterministisches „Zufallsmuster" je Zelle.
                        val seed = ((row * 73856093) xor (col * 19349663)).let { if (it < 0) -it else it }
                        val painter = painters[seed % painters.size]
                        val angle = (seed / 7 % 50) - 25f
                        val dx = (seed / 13 % 14) - 7f
                        val dy = (seed / 17 % 14) - 7f
                        translate(x + dx, y + dy) {
                            rotate(angle, pivot = Offset(icon / 2, icon / 2)) {
                                with(painter) { draw(Size(icon, icon), colorFilter = tint) }
                            }
                        }
                        x += cell
                        col++
                    }
                    y += cell * 0.86f
                    row++
                }
            }
        }
}
