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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.ui.theme.MeshTheme

/** Chat-Hintergrund mit dezentem Kritzelmuster, angelehnt an WhatsApp. */
@Composable
fun Modifier.chatWallpaper(): Modifier {
    val colors = MeshTheme.chat
    val painters = listOf(
        Icons.Outlined.ChatBubbleOutline, Icons.Outlined.FavoriteBorder, Icons.Outlined.StarOutline,
        Icons.Outlined.CameraAlt, Icons.Outlined.MusicNote, Icons.Outlined.Cloud, Icons.Outlined.Pets,
        Icons.Outlined.Cake, Icons.Outlined.LocalCafe, Icons.Outlined.EmojiEmotions, Icons.Outlined.Spa,
        Icons.Outlined.WbSunny, Icons.Outlined.Headphones,
    ).map { rememberVectorPainter(it) }
    val tint = ColorFilter.tint(colors.doodle)
    return this
        .background(colors.wallpaper)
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
