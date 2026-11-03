package eu.threedns.meshup.ui.home

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.Poll
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.MarkChatRead
import androidx.compose.material.icons.outlined.MarkChatUnread
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.components.MeshToolbarMenu
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Wischen auf einem Chat (M3 Expressive): nach rechts gelesen bzw. ungelesen ([onToggleRead]), nach links archivieren bzw. im
 * Archiv zurückholen ([onArchive]). Das Symbol wächst federnd, sobald die Schwelle erreicht ist, dazu ein kurzes Vibrieren;
 * danach gleitet die Zeile zurück (bzw. verschwindet ins Archiv). [enabled] = false während der Auswahl.
 */
@Composable
internal fun SwipeChatRow(
    unread: Boolean,
    archived: Boolean,
    enabled: Boolean,
    /** false = nur archivieren (etwa Broadcast-Listen, die nie Ungelesenes haben). */
    canToggleRead: Boolean,
    onToggleRead: () -> Unit,
    onArchive: () -> Unit,
    content: @Composable () -> Unit,
) {
    // Schon ab gut einem Drittel der Breite (wie bei WhatsApp), nicht erst ab der Hälfte. Bewusst remember statt
    // rememberSwipeToDismissBoxState (rememberSaveable): Die Liste hebt gespeicherten Zustand je Chat auf. Verschwindet die Zeile
    // beim Archivieren noch weggewischt und kommt per „Rückgängig“ zurück, meldete SwipeToDismissBox das Wischen erneut – der Chat
    // landete wieder im Archiv.
    val state = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled, positionalThreshold = { distance -> distance * 0.35f }) }
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(state) {
        snapshotFlow { state.targetValue }.drop(1).collect { if (it != SwipeToDismissBoxValue.Settled) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick) }
    }
    // Gleich bleibende Lambda: SwipeToDismissBox meldet das Wischen aus LaunchedEffect(settledValue, onDismiss). Eine neue
    // Lambda (onToggleRead hängt an „ungelesen“, das sich durchs Wischen ändert) startete den Effekt neu, solange die Zeile
    // noch weggewischt dastand – gelesen/ungelesen sprang dann im Takt hin und her, und das Zurückgleiten begann jedes Mal neu.
    val toggleRead by rememberUpdatedState(onToggleRead)
    val archive by rememberUpdatedState(onArchive)
    val onDismiss = remember(state, scope) {
        { value: SwipeToDismissBoxValue ->
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> toggleRead()
                SwipeToDismissBoxValue.EndToStart -> archive()
                SwipeToDismissBoxValue.Settled -> Unit
            }
            scope.launch { state.reset() }
            Unit
        }
    }
    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = enabled && canToggleRead,
        enableDismissFromEndToStart = enabled,
        gesturesEnabled = enabled,
        onDismiss = onDismiss,
        backgroundContent = { SwipeBackground(state.dismissDirection, state.targetValue != SwipeToDismissBoxValue.Settled, unread, archived) },
    ) { content() }
}

@Composable
private fun RowScope.SwipeBackground(direction: SwipeToDismissBoxValue, armed: Boolean, unread: Boolean, archived: Boolean) {
    val colors = MeshTheme.chat
    val readSide = direction == SwipeToDismissBoxValue.StartToEnd
    val container = when {
        direction == SwipeToDismissBoxValue.Settled -> Color.Transparent
        readSide -> MaterialTheme.colorScheme.secondaryContainer
        else -> colors.unreadBadge
    }
    val content = if (readSide) MaterialTheme.colorScheme.onSecondaryContainer else colors.onUnreadBadge
    val icon = when {
        readSide && unread -> Icons.Outlined.MarkChatRead
        readSide -> Icons.Outlined.MarkChatUnread
        archived -> Icons.Outlined.Unarchive
        else -> Icons.Outlined.Archive
    }
    val label = stringResource(
        when {
            readSide && unread -> R.string.home_read
            readSide -> R.string.home_unread
            archived -> R.string.home_unarchive
            else -> R.string.home_archive
        },
    )
    val scale by animateFloatAsState(if (armed) 1.25f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "swipeIcon")
    Box(
        Modifier
            .fillMaxSize()
            .background(container)
            .padding(horizontal = 24.dp),
        contentAlignment = if (readSide) Alignment.CenterStart else Alignment.CenterEnd,
    ) {
        if (direction != SwipeToDismissBoxValue.Settled) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = content, modifier = Modifier.scale(scale))
                Spacer(Modifier.width(8.dp))
                Text(label, color = content, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** „Archiviert“ oben in der Chatliste (wie bei WhatsApp): mit der Zahl der Chats darin, ungelesene in der Akzentfarbe. */
@Composable
internal fun ArchivedEntry(total: Int, unread: Int, onClick: () -> Unit) {
    val colors = MeshTheme.chat
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(AvatarList)
                .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(18.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.Archive, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Spacer(Modifier.width(14.dp))
        Text(
            stringResource(R.string.home_archived),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            if (unread > 0) "$unread" else "$total",
            color = if (unread > 0) colors.unreadBadge else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (unread > 0) FontWeight.Bold else FontWeight.Normal,
        )
    }
}

/** Drei kleine Punkte, die nacheinander hüpfen – vor „schreibt …“ in der Chatliste (wie die Tipp-Blase im Chat). */
@Composable
internal fun TypingDots(color: Color) {
    val transition = rememberInfiniteTransition(label = "typingDots")
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 6.dp)) {
        repeat(3) { i ->
            val lift by transition.animateFloat(
                initialValue = 0f,
                targetValue = 0f,
                animationSpec = infiniteRepeatable(
                    keyframes {
                        durationMillis = 1200
                        0f at 0 + i * 150
                        1f at 200 + i * 150
                        0f at 400 + i * 150
                    },
                    RepeatMode.Restart,
                ),
                label = "dot$i",
            )
            Box(
                Modifier
                    .graphicsLayer {
                        translationY = -lift * 3.dp.toPx()
                        alpha = 0.5f + 0.5f * lift
                    }
                    .size(5.dp)
                    .background(color, CircleShape),
            )
        }
    }
}

/** Netz-Chat: kleines Netz-Symbol unten links am Profilbild statt der Plakette „über …“ (kein Logo, Name nur für TalkBack). */
@Composable
internal fun NetAvatarBadge(network: String, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.net_badge_via, network)
    Box(
        modifier
            .size(20.dp)
            .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape)
            .padding(2.dp)
            .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Outlined.Hub, null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(11.dp))
    }
}

/**
 * Aktionen der Auswahl in der Chatliste als schwebende Leiste unten (M3 Expressive, wie im Chat): Anheften, Stumm, Archivieren
 * bzw. Zurückholen, Gelesen, Löschen und ⋮ mit dem Rest ([menu]). Was es hier nicht gibt, bleibt null.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ChatSelectionToolbar(
    allPinned: Boolean,
    allMuted: Boolean,
    archived: Boolean,
    onPin: (() -> Unit)?,
    onMute: () -> Unit,
    onArchive: () -> Unit,
    onRead: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    menu: (@Composable (close: () -> Unit) -> Unit)? = null,
) {
    var more by remember { mutableStateOf(false) }
    HorizontalFloatingToolbar(expanded = true, modifier = modifier) {
        if (onPin != null) {
            IconButton(onClick = onPin) { Icon(Icons.Filled.PushPin, stringResource(if (allPinned) R.string.home_unpin else R.string.home_pin)) }
        }
        IconButton(onClick = onMute) { Icon(Icons.AutoMirrored.Filled.VolumeOff, stringResource(if (allMuted) R.string.home_unmute else R.string.home_mute)) }
        IconButton(onClick = onArchive) {
            Icon(if (archived) Icons.Outlined.Unarchive else Icons.Outlined.Archive, stringResource(if (archived) R.string.home_unarchive else R.string.home_archive))
        }
        IconButton(onClick = onRead) { Icon(Icons.Filled.DoneAll, stringResource(R.string.home_mark_read)) }
        IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, stringResource(R.string.home_delete)) }
        if (menu != null) {
            Box {
                IconButton(onClick = { more = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.home_menu)) }
                MeshToolbarMenu(expanded = more, onDismissRequest = { more = false }) { menu { more = false } }
            }
        }
    }
}

/** Eintrag im ⋮-Menü der Auswahl-Leiste. */
@Composable
internal fun SelectionMenuItem(text: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(text) }, onClick = onClick)
}

/**
 * Vorschau eines Chats (langes Drücken aufs Profilbild): die letzten Nachrichten als kleine Blasen in einer Karte, ohne den
 * Chat zu öffnen – es wird nichts als gelesen markiert. Unten „Chat öffnen“.
 */
@Composable
internal fun ChatPeekDialog(row: ChatListRow, onOpen: () -> Unit, onDismiss: () -> Unit) {
    val container = LocalContainer.current
    val colors = MeshTheme.chat
    val id = row.conversation.id
    val messages by remember(id) { container.repository.mainMessages(id, PEEK_MESSAGES) }.collectAsStateWithLifecycle(emptyList())
    val group = row.conversation.type == ConversationType.GROUP || (row.conversation.type == ConversationType.NETWORK && row.conversation.peerKey == null)
    val title = row.title()
    val description = stringResource(R.string.home_peek_description, title)
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.semantics { contentDescription = description },
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar(if (group) row.conversation.avatarPath else row.peerAvatar, 40.dp, group = group, name = title, colorKey = id)
                    Spacer(Modifier.width(12.dp))
                    Text(title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.size(12.dp))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(colors.wallpaper)
                        .verticalScroll(rememberScrollState(Int.MAX_VALUE))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (messages.isEmpty()) {
                        Text(stringResource(R.string.home_peek_empty), color = colors.metaIn, modifier = Modifier.padding(8.dp))
                    }
                    messages.asReversed().filter { it.message.kind != MessageKind.SYSTEM }.forEach { PeekBubble(it, group) }
                }
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.home_peek_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.size(12.dp))
                Button(onClick = onOpen, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.home_peek_open)) }
            }
        }
    }
}

/** Eine Nachricht in der Vorschau: Text bzw. Symbol und Art, eigene rechts, in Gruppen der Name über fremden. */
@Composable
private fun PeekBubble(r: MessageRow, group: Boolean) {
    val m = r.message
    val colors = MeshTheme.chat
    val icon: ImageVector? = when {
        m.deleted -> null
        m.kind == MessageKind.IMAGE -> Icons.Filled.Photo
        m.kind == MessageKind.VOICE -> Icons.Filled.Mic
        m.kind == MessageKind.FILE -> Icons.Outlined.AttachFile
        m.kind == MessageKind.LOCATION -> Icons.Filled.LocationOn
        m.kind == MessageKind.POLL -> Icons.Filled.Poll
        m.kind == MessageKind.CALL -> Icons.Outlined.Call
        m.kind == MessageKind.CONTACT -> Icons.Filled.Person
        m.kind == MessageKind.EVENT -> Icons.Filled.Event
        else -> null
    }
    val text = when {
        m.deleted -> stringResource(if (m.outgoing) R.string.home_you_deleted_message else R.string.home_message_deleted)
        m.kind == MessageKind.IMAGE -> m.text ?: stringResource(R.string.home_photo)
        m.kind == MessageKind.VOICE -> stringResource(R.string.home_voice_message)
        m.kind == MessageKind.LOCATION -> stringResource(R.string.home_location)
        else -> m.text.orEmpty()
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (m.outgoing) Alignment.End else Alignment.Start) {
        if (group && !m.outgoing && r.senderName != null) {
            Text(
                r.senderName,
                color = eu.threedns.meshup.ui.chat.senderColor(m.senderKey, colors.senderNames),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(start = 10.dp, bottom = 1.dp),
            )
        }
        Row(
            Modifier
                .widthIn(max = 240.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(if (m.outgoing) colors.bubbleOut else colors.bubbleIn)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(icon, null, tint = colors.metaIn, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(
                eu.threedns.meshup.ui.chat.previewText(text, !m.deleted && eu.threedns.meshup.ui.chat.formatsText(m.kind)),
                color = colors.onBubble,
                fontSize = 14.sp,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** So viele Nachrichten zeigt die Vorschau. */
private const val PEEK_MESSAGES = 12
