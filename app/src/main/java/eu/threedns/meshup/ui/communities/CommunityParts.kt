package eu.threedns.meshup.ui.communities

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.ui.home.ChatListPreview
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.TextFold

/*
 * Bausteine der Communitys (Übersicht, Seite, Hinzufügen): Bild als abgerundetes Quadrat (wie bei WhatsApp, Gruppen bleiben
 * rund), Megafon auf getönter Fläche für die Ankündigungen und eine Chat-Zeile im Gruppenstil der Einstellungen.
 */

/** Bild einer Community: abgerundetes Quadrat, ohne Bild das Gruppen-Symbol. */
@Composable
fun CommunityAvatar(path: String?, size: Dp, name: String?, colorKey: String?, modifier: Modifier = Modifier) {
    Avatar(path, size, modifier, group = true, name = name, colorKey = colorKey, icon = Icons.Filled.Groups, shape = RoundedCornerShape(size * 0.28f))
}

/** „Ankündigungen“: Megafon auf getönter Fläche in der Form des Community-Bilds. */
@Composable
fun AnnouncementIcon(size: Dp = 40.dp) {
    Box(
        Modifier
            .size(size)
            .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(size * 0.28f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Filled.Campaign, null, Modifier.size(size * 0.55f), tint = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

/**
 * Ein Chat der Community als Zeile einer Gruppe (Fläche wie [settingsItemSurface]): links [leading] (Megafon bzw. Gruppenbild),
 * Name, letzte Nachricht, Zeit und Zahl der Ungelesenen; [trailing] statt der Zeit etwa ein Menü.
 */
/**
 * [text] mit den Treffern von [query] hervorgehoben wie in der Nachrichtensuche der Chatliste – gefaltet gesucht (util.TextFold:
 * „sud“ markiert „Süd“), markiert wird die Stelle im Originaltext.
 */
@Composable
fun highlighted(text: String, query: String): AnnotatedString {
    val color = MeshTheme.chat.unreadBadge
    return remember(text, query, color) {
        if (query.isBlank()) {
            AnnotatedString(text)
        } else {
            buildAnnotatedString {
                append(text)
                for (m in TextFold.findAll(text, query)) addStyle(SpanStyle(color = color, fontWeight = FontWeight.SemiBold), m.start, m.end)
            }
        }
    }
}

@Composable
fun CommunityChatRow(
    title: String,
    row: ChatListRow?,
    today: Long,
    leading: @Composable () -> Unit,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    /** Suchtext: im Namen hervorgehoben ([highlighted]); leer = keine Hervorhebung. */
    highlight: String = "",
) {
    val colors = MeshTheme.chat
    val c = row?.conversation
    val unread = (c?.unreadCount ?: 0) > 0
    Row(
        settingsItemSurface()
            .then(if (onClick != null || onLongClick != null) Modifier.combinedClickable(onClick = { onClick?.invoke() }, onLongClick = onLongClick) else Modifier)
            .padding(start = 16.dp, end = if (trailing != null) 8.dp else 16.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Der Name nimmt den ganzen freien Platz: So steht die Zeit immer rechtsbündig – mit einem zweiten Gewicht daneben
                // bekam der Name nur die Hälfte, und die Zeit rückte je nach Länge des Namens anders ein.
                Text(highlighted(title, highlight), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                val time = if (row?.lastKind != null) row.conversation.lastActivity else 0L
                if (time > 0) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        remember(time, today) { Format.listTime(time, today) },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (unread) colors.unreadBadge else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    when {
                        subtitle != null -> Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        row != null && row.lastKind != null -> ChatListPreview(row)
                        else -> Text(stringResource(R.string.community_no_messages), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
                if (unread) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier
                            .widthIn(min = 22.dp)
                            .height(22.dp)
                            .background(colors.unreadBadge, RoundedCornerShape(50))
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val n = c?.unreadCount ?: 0
                        Text(if (n > 99) "99+" else "$n", color = colors.onUnreadBadge, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(4.dp))
            trailing()
        }
    }
}

/**
 * Gruppenbild einer Zeile (rund wie in der Chatliste); [path] = Bild einer nicht beigetretenen Gruppe (Vorschaubild aus dem
 * Community-Stand bzw. von der Bridge), wenn es keinen Chat gibt.
 */
@Composable
fun CommunityGroupAvatar(row: ChatListRow?, title: String, key: String, size: Dp = 40.dp, path: String? = null) {
    Avatar(row?.conversation?.avatarPath ?: path, size, group = true, name = title, colorKey = key)
}
