package eu.threedns.meshup.ui.stories

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.ui.chat.ChatViewModel
import eu.threedns.meshup.ui.components.rememberLocalImage

/**
 * Linkvorschau eines Status (vom Verfasser, wie an Nachrichten): Bild, Titel, Beschreibung und Domain – breite Bilder groß
 * darüber, quadratische klein daneben wie im Chat (LinkCard). [compact]: immer klein daneben und einzeilig – über Fotos und
 * Videos und wo die Höhe knapp ist, damit sie Bild und Text nicht verdeckt. Ein Tipp öffnet den Link ([onOpen]) – er blättert nicht weiter
 * (die Karte verbraucht den Tipp, der Betrachter läuft nur weiter). Mit [onHide] hat sie ein „×“: über einem Foto bzw. Video
 * blendet es die Karte aus, damit man das Bild darunter sieht (nur im Betrachter, am Status ändert sich nichts). Aussehen
 * siehe [LinkCardBody].
 */
@Composable
fun StoryLinkCard(
    story: StoryEntity,
    chrome: StoryChrome,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    onHide: (() -> Unit)? = null,
) {
    val url = story.linkUrl ?: return
    val image = rememberLocalImage(story.linkImagePath, 720)
    LinkCardBody(url, story.linkTitle, story.linkDescription, image, chrome, modifier, compact, onClick = { onOpen(url) }, onClose = onHide, closeLabel = R.string.story_link_hide)
}

/**
 * Linkvorschau als Entwurf im Status-Editor (Text-Status und Bildunterschrift): die kleine Karte – mit Tastatur bliebe neben
 * der großen kein Platz für den Text –, dazu „×“ zum Verwerfen und, solange sie lädt, eine Ladeanzeige.
 */
@Composable
fun StoryLinkDraftCard(state: ChatViewModel.DraftPreview, chrome: StoryChrome, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val p = state.preview
    val image = p?.image?.let { bytes ->
        remember(bytes) { runCatching { android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull() }
    }
    val title = p?.title ?: if (state.loading) stringResource(R.string.chat_preview_loading) else null
    LinkCardBody(p?.url ?: state.url, title, p?.description, image, chrome, modifier, compact = true, loading = state.loading && p == null, onClose = onClose)
}

/**
 * Die Karte selbst, lesbar auf jedem Hintergrund ([StoryChrome]) und farblich dazu passend: halbdurchsichtig dunkel mit
 * weißer Schrift über Fotos, Videos und kräftigen Farben (dort ein dunklerer Ton derselben Farbe), auf hellen Textstatus hell
 * mit dunkler Schrift.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LinkCardBody(
    url: String,
    title: String?,
    description: String?,
    image: ImageBitmap?,
    chrome: StoryChrome,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    loading: Boolean = false,
    onClick: (() -> Unit)? = null,
    onClose: (() -> Unit)? = null,
    closeLabel: Int = R.string.chat_preview_remove,
) {
    val host = remember(url) { runCatching { java.net.URI(url).host?.removePrefix("www.") }.getOrNull() ?: url }
    val wide = !compact && image != null && image.width.toFloat() / image.height.coerceAtLeast(1) >= 1.3f
    val lines = if (compact) 1 else 2
    val side = if (compact) 72.dp else 80.dp
    val shape = RoundedCornerShape(if (compact) 14.dp else 18.dp)
    val surface = if (chrome.light) Color.White.copy(alpha = 0.72f) else Color.Black.copy(alpha = 0.45f)
    val texts: @Composable () -> Unit = {
        title?.let {
            Text(it, color = chrome.content, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 19.sp, maxLines = lines, overflow = TextOverflow.Ellipsis)
        }
        description?.takeIf { it.isNotBlank() }?.let {
            Text(it, color = chrome.secondary, fontSize = 13.sp, lineHeight = 17.sp, maxLines = lines, overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.padding(top = if (compact) 0.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Link, null, tint = chrome.secondary, modifier = Modifier.padding(end = 4.dp).size(14.dp))
            Text(host, color = chrome.secondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    // Rechts Platz für das „×“ (Entwurf verwerfen bzw. Karte im Betrachter ausblenden).
    val textPadding = Modifier.padding(start = 12.dp, end = if (onClose != null) 40.dp else 12.dp, top = 8.dp, bottom = 8.dp)
    Box(
        modifier
            .widthIn(max = if (compact) 420.dp else 340.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(surface)
            .border(1.dp, chrome.fieldBorder.copy(alpha = 0.35f), shape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
    ) {
        if (wide) {
            Column {
                Image(
                    image,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    // Nicht höher als bei 1,6 : 1 – auf einem Textstatus bleibt Platz für den Text.
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio((image.width.toFloat() / image.height).coerceIn(1.6f, 2.4f)),
                )
                Column(textPadding) { texts() }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                when {
                    image != null -> Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(side))
                    loading -> Box(Modifier.size(side).background(chrome.content.copy(alpha = 0.08f)), contentAlignment = Alignment.Center) {
                        LoadingIndicator(Modifier.size(32.dp), color = chrome.content)
                    }
                }
                Column(Modifier.weight(1f).then(textPadding)) { texts() }
            }
        }
        if (onClose != null) {
            IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).size(40.dp)) {
                Icon(
                    Icons.Filled.Close,
                    stringResource(closeLabel),
                    tint = chrome.content,
                    modifier = Modifier
                        .size(26.dp)
                        .background(surface, RoundedCornerShape(50))
                        .padding(4.dp),
                )
            }
        }
    }
}
