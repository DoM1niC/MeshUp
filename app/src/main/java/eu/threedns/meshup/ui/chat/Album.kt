package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.ui.components.Format
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpSize
import eu.threedns.meshup.ui.components.rememberCoverImage
import eu.threedns.meshup.ui.theme.MeshTheme

/**
 * Album im Chat wie bei WhatsApp: zwei Bilder nebeneinander, drei als eins breit plus zwei,
 * ab vier ein 2×2-Raster mit „+N" auf der letzten Kachel. Zeit und Häkchen unten rechts.
 * [items] in zeitlicher Reihenfolge; [metaRow] trägt Zeit und gemeinsamen Status; [fileMime] liefert den Typ der
 * Dateien – nur Videos tragen das Abspielsymbol, Fotos in Originalqualität sind ebenfalls Dateien.
 */
@Composable
fun AlbumContent(items: List<MessageRow>, metaRow: MessageRow, fileMime: (String) -> String?, onItem: (String) -> Unit) {
    val gap = 2.dp
    val shown = items.take(4)
    val more = items.size - shown.size
    // Kachelgrößen (das Vorschaubild wird genau darauf dekodiert): halbe bzw. ganze Breite.
    val half = (AlbumWidth - gap) / 2
    Box(
        Modifier
            .width(AlbumWidth)
            .clip(mediaShape())
            // Die Lücken zwischen den Kacheln: dunkel schwarz, hell in der Farbe des Chats – nicht in der (blauen) Blasenfarbe,
            // die sonst als Linien durchschiene.
            .background(if (MeshTheme.chat.onBubble.luminance() > 0.5f) Color.Black else MeshTheme.chat.wallpaper),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            when (shown.size) {
                2 -> Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    shown.forEach { AlbumTile(it, Modifier.weight(1f).aspectRatio(0.75f), DpSize(half, half / 0.75f), 0, fileMime, onItem) }
                }
                3 -> {
                    AlbumTile(shown[0], Modifier.fillMaxWidth().aspectRatio(1.6f), DpSize(AlbumWidth, AlbumWidth / 1.6f), 0, fileMime, onItem)
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        shown.drop(1).forEach { AlbumTile(it, Modifier.weight(1f).aspectRatio(1f), DpSize(half, half), 0, fileMime, onItem) }
                    }
                }
                else -> shown.chunked(2).forEachIndexed { rowIndex, pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        pair.forEachIndexed { i, row ->
                            val last = rowIndex == 1 && i == 1
                            AlbumTile(row, Modifier.weight(1f).aspectRatio(1f), DpSize(half, half), if (last) more else 0, fileMime, onItem)
                        }
                    }
                }
            }
        }
        MetaOnMedia(
            metaRow,
            Modifier
                .align(Alignment.BottomEnd)
                .padding(6.dp),
        )
    }
}

private val AlbumWidth = 280.dp

/** Eine Kachel des Albums; [tile] = ihre Größe – das Vorschaubild wird genau darauf dekodiert. */
@Composable
private fun AlbumTile(row: MessageRow, modifier: Modifier, tile: DpSize, more: Int, fileMime: (String) -> String?, onItem: (String) -> Unit) {
    val m = row.message
    val video = LightboxRules.tileIsVideo(m.kind, m.fileId?.let(fileMime), m.mediaDuration)
    val density = LocalDensity.current
    val image = rememberCoverImage(m.mediaPath, with(density) { tile.width.roundToPx() }, with(density) { tile.height.roundToPx() })
    Box(
        modifier
            .background(Color.Black.copy(alpha = 0.08f))
            .clickable { onItem(m.id) },
    ) {
        if (image != null) {
            Image(image, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        } else if (ChatRepository.isUnsent(m) && m.kind == MessageKind.IMAGE) {
            Icon(Icons.Outlined.BrokenImage, null, tint = MeshTheme.chat.metaIn, modifier = Modifier.align(Alignment.Center).size(36.dp))
        }
        if (video) {
            Icon(
                Icons.Filled.PlayCircle,
                null,
                tint = Color.White.copy(alpha = 0.9f),
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(40.dp),
            )
            if (m.mediaDuration > 0 && more == 0) {
                // Dauer auf derselben Pille wie Zeit und Häkchen – auf hellen Bildern sonst kaum lesbar.
                MediaPill(
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp),
                ) {
                    Icon(Icons.Filled.Videocam, null, tint = Color.White, modifier = Modifier.size(14.dp))
                    Text(" " + Format.duration(m.mediaDuration), color = Color.White, fontSize = 12.sp)
                }
            }
        }
        // Fehlgeschlagener Teil: kleines rotes Ausrufezeichen auf der Kachel (das große steht neben dem Album).
        if (ChatRepository.isFailed(m) && more == 0) {
            Icon(
                Icons.Filled.Error,
                null,
                tint = MeshTheme.chat.missed,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .background(Color.White, CircleShape)
                    .size(20.dp),
            )
        }
        if (more > 0) {
            Box(
                Modifier
                    .matchParentSize()
                    .background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) { Text("+$more", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
}

/**
 * Teile, die als Album erscheinen: Fotos und Videos derselben Album-ID ohne eigene Bildunterschrift
 * (wie bei WhatsApp stehen Bilder mit Text einzeln).
 */
fun albumCandidate(row: MessageRow): Boolean {
    val m = row.message
    return m.albumId != null && !m.deleted && m.text.isNullOrBlank() &&
        ((m.kind == MessageKind.IMAGE && (m.mediaPath != null || ChatRepository.isUnsent(m))) || m.kind == MessageKind.FILE)
}

/**
 * Zeile für Zeit und Häkchen des Albums: Zeit des letzten Teils, schlechtester Status aller Teile;
 * der Stern, sobald ein Teil markiert ist.
 */
fun albumMetaRow(items: List<MessageRow>): MessageRow {
    val first = items.first()
    val statuses = items.map { it.message.status }
    val status = if (MessageStatus.FAILED in statuses) MessageStatus.FAILED else statuses.min()
    val starredAt = items.maxOf { it.message.starredAt }
    return first.copy(message = first.message.copy(status = status, timestamp = items.maxOf { it.message.timestamp }, starredAt = starredAt))
}
