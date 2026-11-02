package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.DonutLarge
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.rememberLocalImage
import eu.threedns.meshup.ui.stories.StoryChrome
import eu.threedns.meshup.ui.theme.MeshTheme

/** Breite der Vorschau eines geteilten Status (Hochformat 9:16 wie der Status selbst). */
private val PreviewWidth = 168.dp
private val PreviewShape = RoundedCornerShape(10.dp)
private val TextShadow = Shadow(Color.Black.copy(alpha = 0.6f), Offset(0f, 1f), 4f)

/**
 * Geteilter Status im Chat (data.SharedStories) wie bei Instagram: hochformatige Vorschau, oben der Verfasser, unten die
 * Bildunterschrift; antippen öffnet ihn im Betrachter ([onClick], während der Auswahl markiert es). [story] = der Status auf
 * diesem Gerät, solange er sich öffnen lässt, [author] = Name und Bild dazu („Dein Status“ bei eigenen). Ohne Status:
 * „Status nicht verfügbar“ – ohne Namen des Verfassers, damit niemand erfährt, von wem ein Status ist, den er nicht sehen darf.
 */
@Composable
internal fun SharedStoryContent(row: MessageRow, story: StoryEntity?, author: PollPerson?, onClick: () -> Unit) {
    Column(Modifier.width(PreviewWidth).padding(start = 1.dp, end = 1.dp, top = 1.dp)) {
        if (story != null && author != null) StoryPreview(story, author, onClick) else UnavailableStory(row.message.outgoing, onClick)
        if (LocalMetaInside.current) Box(Modifier.fillMaxWidth().padding(top = 3.dp, end = 4.dp, bottom = 1.dp), contentAlignment = Alignment.CenterEnd) { MessageMeta(row) }
    }
}

@Composable
private fun StoryPreview(story: StoryEntity, author: PollPerson, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(9f / 16f)
            .clip(PreviewShape)
            .background(if (story.kind == StoryKind.TEXT) Color(story.background) else Color.Black)
            .clickable(onClickLabel = stringResource(R.string.story_shared_open), role = Role.Button, onClick = onClick),
    ) {
        if (story.kind == StoryKind.TEXT) {
            // Lesbar auf hellem wie dunklem Hintergrund – wie im Betrachter.
            val chrome = StoryChrome.of(story.kind, story.background, dimmed = false)
            Text(
                previewText(story.text.orEmpty()),
                color = chrome.content,
                fontSize = 15.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center,
                maxLines = 9,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 12.dp),
            )
        } else {
            val thumb = rememberLocalImage(story.mediaPath, 480)
            if (thumb != null) Image(thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (story.kind == StoryKind.VIDEO) {
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(44.dp)
                        .background(Color.Black.copy(alpha = 0.45f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(28.dp)) }
            }
        }
        // Oben der Verfasser auf weichem Verlauf.
        Row(
            Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.5f), Color.Transparent)))
                .padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Avatar(author.avatarPath, 24.dp, name = author.avatarName, colorKey = author.colorKey)
            Text(
                author.name,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = LocalTextStyle.current.copy(shadow = TextShadow),
            )
        }
        // Unten die Bildunterschrift bei Foto und Video.
        val caption = story.text?.takeIf { story.kind != StoryKind.TEXT && it.isNotBlank() }
        if (caption != null) {
            Text(
                previewText(caption),
                color = Color.White,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = LocalTextStyle.current.copy(shadow = TextShadow),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f))))
                    .padding(start = 8.dp, end = 8.dp, top = 14.dp, bottom = 8.dp),
            )
        }
    }
}

@Composable
private fun UnavailableStory(outgoing: Boolean, onClick: () -> Unit) {
    val colors = MeshTheme.chat
    Column(
        Modifier
            .fillMaxWidth()
            .clip(PreviewShape)
            .background(if (outgoing) colors.quoteOut else colors.quoteIn)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.DonutLarge, null, tint = colors.metaIn, modifier = Modifier.size(28.dp))
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.story_shared_unavailable),
            color = colors.onBubble,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Text(stringResource(R.string.story_shared_unavailable_hint), color = colors.metaIn, fontSize = 12.sp, textAlign = TextAlign.Center)
    }
}
