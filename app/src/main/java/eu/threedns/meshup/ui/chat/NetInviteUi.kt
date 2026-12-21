package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.files.OrientedImages
import eu.threedns.meshup.networks.NetGroupInvites
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Einladung in eine Gruppe bzw. Community eines Netzes (Bridge-Link 1.28, groupinvite.v1, networks.NetGroupInvites) als Karte wie bei
 * WhatsApp: Bild der Gruppe (sonst ein Platzhalter), Name, „Einladung zur WhatsApp-Gruppe“, der Text des Einladenden, Ablauf und
 * „Beitreten“. Abgelaufen ist der Knopf gesperrt („Abgelaufen“), eigene Einladungen haben keinen. Beitreten fragt die Bridge
 * (join_invite) und öffnet danach den Chat der Gruppe ([BubbleActions.onOpenChat]); muss ein Admin erst freigeben bzw. scheitert es,
 * kommt eine Meldung ([BubbleActions.onNotice]).
 */
@Composable
internal fun NetInviteContent(row: MessageRow, invite: NetGroupInvites.Invite, actions: BubbleActions, maxWidth: Dp) {
    val m = row.message
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    val colors = MeshTheme.chat
    val now = remember(m.id) { System.currentTimeMillis() }
    val expired = invite.expired(now)
    val joinable = NetGroupInvites.joinable(invite, m.outgoing, now)
    var busy by remember { mutableStateOf(false) }
    val picture by produceState<ImageBitmap?>(null, m.mediaPath) {
        value = m.mediaPath?.let { path -> withContext(Dispatchers.IO) { runCatching { OrientedImages.decode(File(path), 1024)?.asImageBitmap() }.getOrNull() } }
    }
    val network = actions.network ?: stringResource(R.string.net_invite_network_fallback)
    val label = stringResource(if (invite.parent) R.string.net_invite_community else R.string.net_invite_group, network)
    val join: () -> Unit = join@{
        if (actions.selecting) {
            actions.onClick()
            return@join
        }
        if (busy || !joinable) return@join
        busy = true
        scope.launch {
            val conv = container.db.conversations().get(m.conversationId)
            val result = if (conv == null) Result.failure(IllegalStateException(Strings.get(R.string.net_error_unknown))) else container.networks.joinInvite(conv, invite)
            busy = false
            result.fold(
                onSuccess = { id -> if (id != null) actions.onOpenChat(id, invite.parent) else actions.onNotice(Strings.get(R.string.net_invite_pending)) },
                onFailure = { actions.onNotice(it.message ?: Strings.get(R.string.net_error_unknown)) },
            )
        }
    }
    Column(Modifier.widthIn(min = 220.dp, max = (maxWidth - 16.dp).coerceAtLeast(220.dp)).width(268.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(52.dp).clip(CircleShape).background(colors.metaIn.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                val p = picture
                if (p != null) {
                    Image(p, null, Modifier.size(52.dp), contentScale = ContentScale.Crop)
                } else {
                    Icon(Icons.Outlined.Groups, null, Modifier.size(28.dp), tint = colors.metaIn)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    invite.name ?: stringResource(R.string.net_invite_unnamed),
                    color = colors.onBubble,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(label, color = colors.metaIn, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        invite.caption?.let { caption ->
            Text(
                caption,
                color = colors.onBubble,
                fontSize = 15.sp,
                modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 4.dp),
            )
        }
        if (invite.expiresAt > 0) {
            Row(Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Schedule, null, Modifier.size(14.dp), tint = colors.metaIn)
                Spacer(Modifier.width(4.dp))
                Text(
                    if (expired) stringResource(R.string.net_invite_expired) else stringResource(R.string.net_invite_until, Format.fullDateTime(invite.expiresAt)),
                    color = colors.metaIn,
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        CardMeta(row, true)
        HorizontalDivider(color = colors.metaIn.copy(alpha = 0.22f))
        val button = when {
            m.outgoing -> stringResource(R.string.net_invite_own)
            expired -> stringResource(R.string.net_invite_expired_button)
            busy -> stringResource(R.string.net_invite_joining)
            else -> stringResource(R.string.net_invite_join)
        }
        val description = "$label ${invite.name.orEmpty()}: $button"
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(bottomStart = 6.dp, bottomEnd = 6.dp))
                .clickable(enabled = (joinable && !busy) || actions.selecting, role = Role.Button, onClick = join)
                .semantics { contentDescription = description }
                .padding(vertical = 10.dp, horizontal = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                button,
                color = if (joinable && !busy) colors.tickRead else colors.metaIn,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Einladungslink des Netzes in einer Textnachricht (Bridge-Link 1.28, caps.inviteLinks, etwa „https://chat.whatsapp.com/…“): unter dem
 * Text ein Knopf „Gruppe beitreten“ – join_invite mit dem Link. Eigene Nachrichten bekommen keinen.
 */
@Composable
internal fun NetInviteLinkButton(row: MessageRow, link: String, actions: BubbleActions) {
    val m = row.message
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    val colors = MeshTheme.chat
    var busy by remember { mutableStateOf(false) }
    val join: () -> Unit = join@{
        if (actions.selecting) {
            actions.onClick()
            return@join
        }
        if (busy) return@join
        busy = true
        scope.launch {
            val conv = container.db.conversations().get(m.conversationId)
            val result = if (conv == null) Result.failure(IllegalStateException(Strings.get(R.string.net_error_unknown))) else container.networks.joinInvite(conv, null, link)
            busy = false
            result.fold(
                onSuccess = { id -> if (id != null) actions.onOpenChat(id, false) else actions.onNotice(Strings.get(R.string.net_invite_pending)) },
                onFailure = { actions.onNotice(it.message ?: Strings.get(R.string.net_error_unknown)) },
            )
        }
    }
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(Modifier.padding(top = 4.dp), color = colors.metaIn.copy(alpha = 0.22f))
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .clickable(enabled = !busy, role = Role.Button, onClick = join)
                .padding(vertical = 8.dp, horizontal = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Groups, null, Modifier.size(18.dp), tint = colors.tickRead)
            Spacer(Modifier.width(6.dp))
            Text(
                stringResource(if (busy) R.string.net_invite_joining else R.string.net_invite_link_join),
                color = colors.tickRead,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}
