package eu.threedns.meshup.ui.delivery

import eu.threedns.meshup.ui.components.rememberSheetState
import eu.threedns.meshup.ui.components.navigationBottom
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.data.db.RelayStats
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.delivery.DeliveryPath
import eu.threedns.meshup.delivery.DeliveryRoute
import eu.threedns.meshup.delivery.DeliveryTexts
import eu.threedns.meshup.delivery.LinkState
import eu.threedns.meshup.delivery.PendingChat
import eu.threedns.meshup.delivery.PendingInfo
import eu.threedns.meshup.delivery.PendingReasons
import eu.threedns.meshup.delivery.RouteTexts
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.home.title
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.SettingsPage
import eu.threedns.meshup.ui.settings.SettingsPages
import kotlinx.coroutines.flow.flowOf

/** Bis zu so viele Tage bleibt eine eigene Nachricht unterwegs (Gültigkeit der Umschläge). */
internal val TTL_DAYS = (MeshEngine.ENVELOPE_TTL_MS / (24 * 3600_000L)).toInt()

/** Lage (Internet, Mesh-Node, verbundene Geräte), solange das Composable zu sehen ist – alle paar Sekunden neu. */
@Composable
fun rememberLinkState(): LinkState {
    val delivery = LocalContainer.current.delivery
    val initial = remember { delivery.linkState() }
    val state by remember { delivery.links() }.collectAsStateWithLifecycle(initial)
    return state
}

/** Je Empfänger, den [messageId] noch nicht erreicht hat: Grund, seit wann unterwegs, Ablauf – live. */
@Composable
fun rememberPendingInfos(messageId: String, links: LinkState = rememberLinkState()): Map<String, PendingInfo> {
    val delivery = LocalContainer.current.delivery
    val rows by remember(messageId) { delivery.pendingFor(messageId) }.collectAsStateWithLifecycle(emptyList())
    return remember(rows, links) { rows.associate { it.recipientKey to delivery.info(it, links) } }
}

/**
 * „Mesh-Weiterleitung“ erklärt (aus „In der Nähe“): wofür das Handy Nachrichten anderer aufbewahrt, wie viel Platz
 * sie belegen dürfen (mit Weg in die Einstellungen) und welche eigenen Nachrichten noch unterwegs sind – je Chat mit
 * dem wahrscheinlichen Grund. Antippen öffnet den Chat.
 */
@Composable
fun RelayInfoSheet(onDismiss: () -> Unit) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val delivery = container.delivery
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val relay by remember { container.db.envelopes().observeRelayStats() }.collectAsStateWithLifecycle(RelayStats(0, 0))
    val rows by remember { delivery.pending() }.collectAsStateWithLifecycle(emptyList())
    val other by remember { delivery.otherCount() }.collectAsStateWithLifecycle(0)
    val chats by remember { container.repository.chatList() }.collectAsStateWithLifecycle(emptyList())
    val links = rememberLinkState()
    val pending = remember(rows) { PendingReasons.byChat(rows) }
    val keys = remember(pending) { pending.flatMap { it.recipients }.distinct() }
    val contacts by remember(keys) { if (keys.isEmpty()) flowOf(emptyList()) else container.repository.contacts(keys) }
        .collectAsStateWithLifecycle(emptyList())
    val names = remember(contacts) { contacts.associate { it.key to it.displayName() } }
    val chatById = remember(chats) { chats.associateBy { it.conversation.id } }
    // Gesperrte Chats (data.ChatLocks) nur, solange sie entsperrt sind – sonst verriete die Liste ihre Namen.
    val chatsUnlocked by container.appLock.chatsUnlocked.collectAsStateWithLifecycle()
    val shownPending = remember(pending, chatById, chatsUnlocked) {
        pending.filter { chatsUnlocked || chatById[it.conversationId]?.conversation?.locked != true }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSheetState()) {
        LazyColumn(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBottom), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "head") {
                Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Inventory2, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.delivery_info_title), style = MaterialTheme.typography.titleLarge)
                }
                Paragraph(stringResource(R.string.delivery_info_intro))
            }
            item(key = "others") {
                SectionTitle(stringResource(R.string.delivery_info_others_title))
                Text(
                    if (settings.relayEnabled) {
                        pluralStringResource(R.plurals.delivery_info_others_count, relay.count, relay.count, Format.bytes(relay.bytes))
                    } else {
                        stringResource(R.string.delivery_info_others_off)
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
                )
                Paragraph(stringResource(R.string.delivery_info_others_text))
                val limit = if (settings.relayLimitMb >= 1024) "${settings.relayLimitMb / 1024} GB" else "${settings.relayLimitMb} MB"
                LinkRow(stringResource(R.string.settings_relay_storage), stringResource(R.string.delivery_info_storage_value, limit)) {
                    onDismiss()
                    nav.open(SettingsPage(SettingsPages.STORAGE))
                }
            }
            item(key = "own") {
                HorizontalDivider(Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                SectionTitle(stringResource(R.string.delivery_info_own_title))
                Paragraph(stringResource(R.string.delivery_info_own_text, TTL_DAYS))
                if (shownPending.isEmpty()) {
                    Text(
                        stringResource(R.string.delivery_info_own_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
            }
            items(shownPending, key = { "chat-" + it.conversationId }) { chat ->
                val row = chatById[chat.conversationId]
                val group = row?.conversation?.type == ConversationType.GROUP
                val title = row?.title() ?: chat.recipients.firstOrNull()?.let { names[it] ?: ChatRepository.fallbackName(it) } ?: ""
                PendingChatRow(
                    chat = chat,
                    title = title,
                    avatar = if (row != null && group) row.conversation.avatarPath else row?.peerAvatar,
                    group = group,
                    // Einzelchat: der Name im Grund ist der des Chats; in Gruppen der des Mitglieds.
                    nameOf = { key -> if (row?.conversation?.type == ConversationType.DIRECT) title else names[key] ?: ChatRepository.fallbackName(key) },
                    links = links,
                ) {
                    onDismiss()
                    nav.open(Chat(chat.conversationId))
                }
            }
            if (other > 0) {
                item(key = "other") {
                    Text(
                        pluralStringResource(R.plurals.delivery_info_own_other, other, other),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}

/** Ein Chat mit ausstehenden Nachrichten: Anzahl, Grund je Empfänger (in Gruppen höchstens drei), seit wann, Ablauf. */
@Composable
private fun PendingChatRow(
    chat: PendingChat,
    title: String,
    avatar: String?,
    group: Boolean,
    nameOf: (String) -> String,
    links: LinkState,
    onClick: () -> Unit,
) {
    val delivery = LocalContainer.current.delivery
    val now = links.at
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Avatar(avatar, 44.dp, group = group, name = title, colorKey = chat.conversationId)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Text(
                    pluralStringResource(R.plurals.delivery_messages, chat.messages, chat.messages),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val shown = chat.recipients.take(MAX_REASONS)
            shown.forEach { key ->
                val reason = delivery.reason(key, links)
                val text = DeliveryTexts.reason(reason, nameOf(key), now)
                Text(
                    if (group || chat.recipients.size > 1) "${nameOf(key)}: $text" else text,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (chat.recipients.size > shown.size) {
                val more = chat.recipients.size - shown.size
                Text(
                    pluralStringResource(R.plurals.delivery_more_recipients, more, more),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                listOfNotNull(DeliveryTexts.since(now - chat.oldest), DeliveryTexts.expiresIn(chat.expiresAt - now)).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
    }
}

/**
 * Uhr an einer eigenen, noch nicht zugestellten Nachricht angetippt: der wahrscheinliche Grund – im Einzelchat für
 * den Empfänger, in Gruppen je Mitglied, das sie noch nicht hat – und der Weg zur Nachrichteninfo.
 */
@Composable
fun PendingMessageSheet(conversationId: String, messageId: String, onMessageInfo: () -> Unit, onDismiss: () -> Unit) {
    val container = LocalContainer.current
    val links = rememberLinkState()
    val infos = rememberPendingInfos(messageId, links)
    val now = links.at
    val conversation by remember(conversationId) { container.repository.conversation(conversationId) }.collectAsStateWithLifecycle(null)
    val keys = remember(infos.keys) { infos.keys.toList() }
    val contacts by remember(keys) { if (keys.isEmpty()) flowOf(emptyList()) else container.repository.contacts(keys) }
        .collectAsStateWithLifecycle(emptyList())
    val members by remember(conversationId) { container.repository.groupMembers(conversationId) }.collectAsStateWithLifecycle(emptyList())
    // Kommt sie an, während das Blatt offen ist: das sagen, statt „wird vorbereitet“.
    val message by remember(messageId) { container.repository.messageRow(messageId) }.collectAsStateWithLifecycle(null)
    val arrived = infos.isEmpty() && message?.message?.status.let { it == MessageStatus.DELIVERED || it == MessageStatus.READ }
    val single = conversation?.type == ConversationType.DIRECT
    fun nameOf(key: String): String = contacts.firstOrNull { it.key == key }?.displayName()
        ?: members.firstOrNull { it.memberKey == key }?.name?.ifBlank { null }
        ?: ChatRepository.fallbackName(key)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSheetState()) {
        Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBottom).padding(bottom = 12.dp)) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (arrived) Icons.Filled.DoneAll else Icons.Outlined.Schedule, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(if (arrived) R.string.msginfo_delivered else R.string.delivery_pending_title), style = MaterialTheme.typography.titleLarge)
            }
            if (infos.isEmpty()) {
                Paragraph(stringResource(if (arrived) R.string.delivery_pending_arrived else R.string.delivery_pending_preparing))
            }
            val entries = infos.entries.sortedBy { it.value.since }
            entries.take(MAX_SHEET).forEach { (key, info) ->
                val name = nameOf(key)
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (!single) Avatar(contacts.firstOrNull { it.key == key }?.avatarPath, 40.dp, name = name, colorKey = key)
                    Column(Modifier.weight(1f)) {
                        if (!single) Text(name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(DeliveryTexts.reason(info.reason, name, now), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            DeliveryTexts.details(info, now),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
            if (entries.size > MAX_SHEET) {
                val more = entries.size - MAX_SHEET
                Text(
                    pluralStringResource(R.plurals.delivery_more_recipients, more, more),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }
            Text(
                stringResource(R.string.delivery_explain, TTL_DAYS),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp),
            )
            TextButton(onClick = onMessageInfo, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                Icon(Icons.Outlined.Info, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.delivery_pending_message_info))
            }
        }
    }
}

/** Zustellweg in der Nachrichteninfo: kleines Symbol (WLAN, Bluetooth, Mesh-Node, feste Adresse, andere Geräte) und Text. */
@Composable
fun RouteLine(route: DeliveryRoute, modifier: Modifier = Modifier) {
    val icon = when (route) {
        DeliveryRoute.Mailbox -> Icons.Filled.Inbox
        is DeliveryRoute.Relayed -> Icons.Filled.Devices
        is DeliveryRoute.Direct -> when (route.path) {
            DeliveryPath.WIFI -> Icons.Filled.Wifi
            DeliveryPath.BLUETOOTH -> Icons.Filled.Bluetooth
            DeliveryPath.MESH_NODE -> Icons.Filled.Hub
            else -> Icons.Filled.Lan
        }
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(6.dp))
        Text(RouteTexts.route(route), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 2.dp),
    )
}

@Composable
private fun Paragraph(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
    )
}

/** Zeile mit Pfeil, die woandershin führt (z. B. in die Einstellungen). */
@Composable
private fun LinkRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Inventory2, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private const val MAX_REASONS = 3
private const val MAX_SHEET = 6
