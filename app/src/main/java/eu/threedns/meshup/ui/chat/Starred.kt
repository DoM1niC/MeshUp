package eu.threedns.meshup.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Poll
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.StarredRow
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.components.rememberLocalImage
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.launch

/**
 * „Markierte Nachrichten“ wie bei WhatsApp: alles mit Stern – aus allen Chats oder nur aus
 * [conversationId] –, neueste zuerst. Antippen springt zur Nachricht im Chat, langes Drücken wählt
 * aus (dann lässt sich der Stern entfernen). Nur auf diesem Gerät; im Chat erfährt niemand davon.
 */
@Composable
fun StarredMessagesScreen(conversationId: String?) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val repo = container.repository
    val loaded by remember(conversationId) { repo.starred(conversationId) }.collectAsStateWithLifecycle(null)
    val profile by container.settings.profile.collectAsStateWithLifecycle()
    val chatTitle by produceState<String?>(null, conversationId) {
        val conv = conversationId?.let { repo.getConversation(it) } ?: return@produceState
        value = when (conv.type) {
            ConversationType.GROUP -> conv.title
            ConversationType.BROADCAST -> eu.threedns.meshup.data.Broadcasts.title(conv.title, repo.members(conv.id).size)
            else -> conv.peerKey?.let { repo.displayName(it) }
        }
    }
    var selection by remember { mutableStateOf(setOf<String>()) }
    var menu by remember { mutableStateOf(false) }
    var confirmAll by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val rows = loaded
    BackHandler(enabled = selection.isNotEmpty()) { selection = emptySet() }

    Scaffold(
        topBar = {
            if (selection.isNotEmpty()) {
                TopAppBar(
                    title = { Text("${selection.size}") },
                    navigationIcon = {
                        IconButton(onClick = { selection = emptySet() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_cancel)) }
                    },
                    actions = {
                        IconButton(onClick = {
                            val ids = selection
                            selection = emptySet()
                            scope.launch { repo.setStarred(ids, starred = false) }
                        }) { StarIcon(off = true, contentDescription = stringResource(R.string.star_unmark)) }
                    },
                )
            } else {
                TopAppBar(
                    title = {
                        Column {
                            Text(stringResource(R.string.star_title), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            chatTitle?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    },
                    navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_back)) } },
                    actions = {
                        if (!rows.isNullOrEmpty()) {
                            Box {
                                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.chat_menu)) }
                                MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.star_unstar_all)) }, onClick = { menu = false; confirmAll = true })
                                }
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                )
            }
        },
    ) { padding ->
        when {
            rows == null -> Box(Modifier.padding(padding).fillMaxSize()) { eu.threedns.meshup.ui.components.LoadingPlaceholder() }
            rows.isEmpty() -> EmptyStarred(Modifier.padding(padding))
            else -> LazyColumn(
                Modifier.padding(padding).fillMaxSize(),
                contentPadding = PaddingValues(vertical = 6.dp),
            ) {
                items(rows, key = { it.message.id }) { row ->
                    val id = row.message.id
                    StarredItem(
                        row = row,
                        withChat = conversationId == null,
                        myAvatar = if (row.message.outgoing && row.message.senderKey == container.myKey) profile.avatarPath else null,
                        myName = profile.name,
                        selected = id in selection,
                        onClick = {
                            if (selection.isNotEmpty()) {
                                selection = if (id in selection) selection - id else selection + id
                            } else {
                                nav.openChat(row.message.conversationId, jumpTo = id)
                            }
                        },
                        onLongClick = { selection = selection + id },
                    )
                }
            }
        }
    }

    if (confirmAll) {
        AlertDialog(
            onDismissRequest = { confirmAll = false },
            title = { Text(stringResource(R.string.star_unstar_all_title)) },
            text = { Text(stringResource(R.string.star_unstar_all_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmAll = false
                    val ids = rows.orEmpty().map { it.message.id }
                    scope.launch { repo.setStarred(ids, starred = false) }
                }) { Text(stringResource(R.string.star_unmark)) }
            },
            dismissButton = { TextButton(onClick = { confirmAll = false }) { Text(stringResource(R.string.chat_cancel)) } },
        )
    }
}

@Composable
private fun EmptyStarred(modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxSize()
            .padding(horizontal = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .size(112.dp)
                .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Star, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.star_empty_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.star_empty_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** Eine markierte Nachricht: Wer ▸ wo und wann, darunter die Nachricht als kleine Blase. */
@Composable
private fun StarredItem(
    row: StarredRow,
    withChat: Boolean,
    myAvatar: String?,
    myName: String,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val m = row.message
    val colors = MeshTheme.chat
    val you = stringResource(R.string.chat_you)
    val sender = if (m.outgoing) you else row.senderName?.ifBlank { null } ?: ("~" + m.senderKey.take(8))
    val group = row.chatType == ConversationType.GROUP
    val chat = when {
        group -> row.chatTitle ?: stringResource(R.string.chat_group)
        row.chatType == ConversationType.BROADCAST -> eu.threedns.meshup.data.Broadcasts.title(row.chatTitle, row.chatMembers)
        else -> row.peerAlias?.ifBlank { null } ?: row.peerName?.ifBlank { null } ?: ("~" + m.conversationId.take(8))
    }
    val title = when {
        !withChat -> sender
        group -> stringResource(R.string.star_route, sender, chat)
        m.outgoing -> stringResource(R.string.star_route, you, chat)
        else -> stringResource(R.string.star_route, sender, you)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (selected) colors.selection else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Avatar(
            if (m.outgoing) myAvatar else row.senderAvatar,
            36.dp,
            name = if (m.outgoing) myName else sender,
            colorKey = m.senderKey,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(Format.listTime(m.timestamp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(6.dp))
            Column(
                Modifier
                    .widthIn(max = 320.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (m.outgoing) colors.bubbleOut else colors.bubbleIn)
                    // Eingehende Blasen sind im hellen Design so weiß wie die Liste – ein feiner Rand hebt sie ab.
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                    .padding(4.dp),
            ) {
                StarredContent(row)
                Row(
                    Modifier
                        .align(Alignment.End)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val meta = if (m.outgoing) colors.metaOut else colors.metaIn
                    Icon(Icons.Filled.Star, stringResource(R.string.star_starred), Modifier.size(12.dp), tint = meta)
                    Spacer(Modifier.width(3.dp))
                    Text(Format.time(m.timestamp), fontSize = 11.sp, color = meta)
                }
            }
        }
    }
}

/** Inhalt der kleinen Blase: Text, Vorschaubild oder ein Symbol mit kurzer Beschreibung. */
@Composable
private fun StarredContent(row: StarredRow) {
    val m = row.message
    val colors = MeshTheme.chat
    val video = row.fileMime?.startsWith("video/") == true
    val visual = (m.kind == MessageKind.IMAGE || (m.kind == MessageKind.FILE && video)) && m.mediaPath != null
    if (visual) {
        val image = rememberLocalImage(m.mediaPath, 480)
        val ratio = if (m.mediaWidth > 0 && m.mediaHeight > 0) (m.mediaWidth.toFloat() / m.mediaHeight).coerceIn(0.75f, 1.9f) else 1.4f
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(ratio)
                .heightIn(max = 220.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.Black.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center,
        ) {
            if (image != null) Image(image, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
            if (video) {
                Box(Modifier.size(44.dp).background(Color.Black.copy(alpha = 0.5f), CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(28.dp))
                }
            }
        }
        if (!m.text.isNullOrBlank()) StarredText(m.text)
        return
    }
    val (icon, label) = when (m.kind) {
        MessageKind.VOICE -> Icons.Filled.Mic to stringResource(R.string.chat_voice_message_duration, Format.duration(m.mediaDuration))
        MessageKind.LOCATION -> Icons.Filled.LocationOn to stringResource(if (m.liveUntil > 0) R.string.chat_live_location else R.string.chat_location)
        MessageKind.POLL -> Icons.Filled.Poll to (m.text ?: "")
        MessageKind.LOCATION_REQUEST -> Icons.Filled.LocationOn to
            stringResource(if (m.outgoing) R.string.locreq_preview_out else R.string.locreq_preview_in).removePrefix("📍 ").replaceFirstChar { it.titlecase() }
        MessageKind.FILE -> Icons.Filled.Description to (row.fileName ?: stringResource(R.string.chat_file))
        MessageKind.CONTACT -> Icons.Filled.Person to eu.threedns.meshup.cards.Cards.label(m.kind, m.text, rememberTexts()).orEmpty()
        MessageKind.EVENT -> Icons.Filled.Event to eu.threedns.meshup.cards.Cards.label(m.kind, m.text, rememberTexts()).orEmpty()
        else -> null to (m.text ?: "")
    }
    if (icon == null) {
        StarredText(label, format = m.kind == MessageKind.TEXT)
        return
    }
    Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(20.dp), tint = colors.metaIn)
        Spacer(Modifier.width(6.dp))
        Text(label, color = colors.onBubble, fontSize = 15.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
    if (m.kind == MessageKind.FILE && !m.text.isNullOrBlank()) StarredText(m.text)
}

/** Text bzw. Bildunterschrift wie in der Blase formatiert ([format] = false: Beschriftungen wie Umfragefragen). */
@Composable
private fun StarredText(text: String, format: Boolean = true) {
    FormattedText(
        if (format) formattedText(text) else androidx.compose.ui.text.AnnotatedString(text),
        color = MeshTheme.chat.onBubble,
        style = androidx.compose.ui.text.TextStyle(fontSize = 15.sp, lineHeight = 20.sp),
        maxLines = 8,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 4.dp),
    )
}

/**
 * Stern als Aktion; [off] = „Markierung entfernen“: derselbe Stern, durchgestrichen. Der Strich
 * stanzt eine schmale Lücke aus dem Stern, damit er sich auf jedem Hintergrund abhebt.
 */
@Composable
fun StarIcon(off: Boolean, contentDescription: String?, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Icon(
        Icons.Filled.Star,
        contentDescription,
        tint = tint,
        modifier = modifier
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                if (off) {
                    val start = Offset(size.width * 0.16f, size.height * 0.12f)
                    val end = Offset(size.width * 0.86f, size.height * 0.9f)
                    drawLine(Color.Black, start, end, strokeWidth = size.width * 0.22f, cap = StrokeCap.Round, blendMode = BlendMode.Clear)
                    drawLine(tint, start, end, strokeWidth = size.width * 0.09f, cap = StrokeCap.Round)
                }
            },
    )
}
