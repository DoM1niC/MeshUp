package eu.threedns.meshup.ui.stories

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.ui.components.rememberLocalImage

/**
 * Linkvorschau eines Status (vom Verfasser, wie an Nachrichten): Bild, Titel, Beschreibung und Domain – breite Bilder groß
 * darüber, quadratische klein daneben wie im Chat (LinkCard). Lesbar auf jedem Hintergrund ([StoryChrome]): halbdurchsichtig
 * dunkel mit weißer Schrift über Fotos, Videos und kräftigen Farben, auf hellen Textstatus hell mit dunkler Schrift. Ein
 * Tipp öffnet den Link ([onOpen]) – er blättert nicht weiter (die Karte verbraucht den Tipp, der Betrachter läuft nur weiter).
 */
@Composable
fun StoryLinkCard(story: StoryEntity, chrome: StoryChrome, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val url = story.linkUrl ?: return
    val image = rememberLocalImage(story.linkImagePath, 720)
    val host = remember(url) { runCatching { java.net.URI(url).host?.removePrefix("www.") }.getOrNull() ?: url }
    val wide = image != null && image.width.toFloat() / image.height.coerceAtLeast(1) >= 1.3f
    val shape = RoundedCornerShape(14.dp)
    val surface = if (chrome.light) Color.White.copy(alpha = 0.72f) else Color.Black.copy(alpha = 0.45f)
    val texts: @Composable () -> Unit = {
        story.linkTitle?.let {
            Text(it, color = chrome.content, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        story.linkDescription?.let {
            Text(it, color = chrome.secondary, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text(host, color = chrome.secondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Column(
        modifier
            .widthIn(max = 420.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(surface)
            .border(1.dp, chrome.fieldBorder.copy(alpha = 0.35f), shape)
            .clickable(role = Role.Button) { onOpen(url) },
    ) {
        if (wide) {
            Image(
                image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                // Nicht höher als bei 1,6 : 1 – auf einem Textstatus bleibt Platz für den Text.
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio((image.width.toFloat() / image.height).coerceIn(1.6f, 2.4f)),
            )
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) { texts() }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (image != null) {
                    Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(80.dp))
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)) { texts() }
            }
        }
    }
}
