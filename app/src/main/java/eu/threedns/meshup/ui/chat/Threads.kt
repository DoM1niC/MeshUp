package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material3.Badge
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.FilePreview
import eu.threedns.meshup.data.Stickers
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.ThreadSummaryRow
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.MeshSegmentedTabs
import eu.threedns.meshup.ui.nav.ChatThread
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme

/**
 * Kurzer Text einer Nachricht für die Thread-Zusammenfassung und die Liste der Threads – wie in der Chatliste: „📷 Foto“,
 * „🎤 Sprachnachricht“, Dateiname, „😀 Sticker“ … ([kind], [text] usw. der Nachricht; [deleted] = „Nachricht gelöscht“).
 */
@Composable
internal fun threadLine(
    kind: Int?,
    text: String?,
    deleted: Boolean,
    outgoing: Boolean,
    sticker: String?,
    viewOnce: Boolean,
    videoNote: Boolean,
    radio: Boolean,
    fileName: String?,
    fileMime: String?,
): String = when {
    deleted -> stringResource(if (outgoing) R.string.home_you_deleted_message else R.string.home_message_deleted)
    viewOnce -> when (kind) {
        MessageKind.VOICE -> "🎤 " + stringResource(R.string.vo_preview_voice)
        MessageKind.FILE -> "🎬 " + stringResource(R.string.vo_preview_video)
        else -> "📷 " + stringResource(R.string.vo_preview_photo)
    }
    sticker != null -> Stickers.label(Stickers.decode(sticker), stringResource(R.string.sticker_label))
    kind == MessageKind.IMAGE -> "📷 " + (text ?: stringResource(R.string.chat_photo))
    kind == MessageKind.VOICE && radio -> "📻 " + stringResource(R.string.radio_badge)
    kind == MessageKind.VOICE -> "🎤 " + stringResource(R.string.chat_voice_message)
    kind == MessageKind.FILE -> FilePreview.of(text, fileName, fileMime, rememberTexts(), videoNote = videoNote).line
    kind == MessageKind.LOCATION -> "📍 " + stringResource(R.string.chat_location)
    kind == MessageKind.POLL -> stringResource(R.string.poll_preview, text ?: "")
    kind == MessageKind.LOCATION_REQUEST -> stringResource(if (outgoing) R.string.locreq_preview_out else R.string.locreq_preview_in)
    kind == MessageKind.CONTACT || kind == MessageKind.EVENT -> eu.threedns.meshup.cards.Cards.preview(kind, text, rememberTexts()).orEmpty()
    else -> text.orEmpty()
}

/** Vorschau der letzten Antwort eines Threads ([threadLine]). */
@Composable
internal fun lastReplyLine(t: ThreadSummaryRow): String =
    threadLine(t.lastKind, t.lastText, t.lastDeleted, t.lastOutgoing, t.lastSticker, t.lastViewOnce, t.lastVideoNote, t.lastRadio, t.lastFileName, t.lastFileMime)

/**
 * Zusammenfassung eines Threads unter seiner Wurzel wie bei Element: Symbol und „3 Antworten“, darunter Bild, Name und Vorschau
 * der letzten Antwort mit ihrer Zeit; ein Punkt in der Akzentfarbe, solange Antworten ungelesen sind. Antippen öffnet den Thread.
 */
@Composable
internal fun ThreadSummaryChip(
    thread: ThreadSummaryRow,
    sender: String,
    avatarPath: String?,
    outgoing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MeshTheme.chat
    val preview = lastReplyLine(thread)
    val format = !thread.lastDeleted && formatsText(thread.lastKind) && thread.lastSticker == null
    Column(
        modifier
            .widthIn(min = 200.dp, max = 320.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (outgoing) colors.bubbleOut else colors.bubbleIn)
            .clickable(onClick = onClick, onClickLabel = stringResource(R.string.thread_open))
            .padding(start = 10.dp, end = 10.dp, top = 7.dp, bottom = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Forum, null, Modifier.size(16.dp), tint = colors.unreadBadge)
            Spacer(Modifier.width(6.dp))
            Text(
                pluralStringResource(R.plurals.thread_replies, thread.count, thread.count),
                color = colors.unreadBadge,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            if (thread.unread > 0) {
                Spacer(Modifier.width(6.dp))
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(colors.unreadBadge),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    pluralStringResource(R.plurals.thread_unread_count, thread.unread, thread.unread),
                    color = colors.unreadBadge,
                    fontSize = 12.sp,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.weight(1f))
            Text(Format.listTime(thread.lastAt), color = if (outgoing) colors.metaOut else colors.metaIn, fontSize = 11.5.sp, maxLines = 1)
        }
        Spacer(Modifier.height(5.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(avatarPath, 20.dp, name = sender, colorKey = thread.lastSenderKey)
            Spacer(Modifier.width(6.dp))
            Text(
                sender,
                color = colors.onBubble,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 110.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                previewText(preview, format),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Thread-Ansicht: Trenner „N Antworten“ unter der Wurzel. */
@Composable
internal fun ThreadHeaderDivider(count: Int) {
    val colors = MeshTheme.chat
    Row(
        Modifier
            .fillMaxWidth()
            .semantics { heading() }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HorizontalDivider(Modifier.weight(1f), color = colors.onDateChip.copy(alpha = 0.25f))
        Text(
            pluralStringResource(R.plurals.thread_replies, count, count),
            color = colors.onDateChip,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .padding(horizontal = 8.dp)
                .clip(RoundedCornerShape(50))
                .background(colors.dateChip)
                .padding(horizontal = 12.dp, vertical = 4.dp),
        )
        HorizontalDivider(Modifier.weight(1f), color = colors.onDateChip.copy(alpha = 0.25f))
    }
}

/**
 * „Threads“ eines Chats wie bei Element: alle bzw. nur meine (darin geschrieben oder Wurzel von mir), neueste Aktivität zuerst –
 * je Thread die Wurzel mit Absender, die Zahl der Antworten und die letzte Antwort; ungelesene als Zahl. Antippen öffnet den Thread.
 */
@Composable
fun ThreadsScreen(conversationId: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val repo = container.repository
    val threads by remember(conversationId) { repo.threadSummaries(conversationId) }.collectAsStateWithLifecycle(null)
    val conversation by remember(conversationId) { repo.conversation(conversationId) }.collectAsStateWithLifecycle(null)
    val profile by container.settings.profile.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val conv = conversation
    val chatTitle by produceState<String?>(null, conv?.id, conv?.title, conv?.peerKey) {
        value = when {
            conv == null -> null
            conv.type == ConversationType.GROUP || conv.peerKey == null -> conv.title
            else -> repo.displayName(conv.peerKey)
        }
    }
    // Bilder der Absender (Wurzel und letzte Antwort) – MeshUp-Kontakte bzw. Kontakte im Netz.
    val keys = remember(threads) { threads.orEmpty().flatMap { listOfNotNull(it.lastSenderKey, it.rootSenderKey) }.distinct().sorted() }
    val avatars by produceState(emptyMap<String, String?>(), keys) {
        value = keys.associateWith { k -> runCatching { repo.avatarPathOf(k) }.getOrNull() }
    }
    val you = stringResource(R.string.chat_you)
    val shown = remember(threads, filter) { threads.orEmpty().filter { filter == 0 || it.mine } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.threads_title), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        chatTitle?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                },
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_back)) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            MeshSegmentedTabs(
                options = listOf(stringResource(R.string.threads_all), stringResource(R.string.threads_mine)),
                selected = filter,
                onSelect = { filter = it },
            )
            when {
                threads == null -> Unit
                shown.isEmpty() -> Text(
                    stringResource(if (filter == 0) R.string.threads_empty else R.string.threads_empty_mine),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 32.dp, vertical = 48.dp),
                )
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 4.dp)) {
                    items(shown, key = { it.root }) { t ->
                        ThreadListItem(
                            thread = t,
                            rootSender = when {
                                t.rootKind == null -> null
                                t.rootOutgoing == true -> you
                                else -> t.rootSenderName ?: chatTitle.takeIf { conv?.peerKey != null } ?: t.rootSenderKey?.let { "~" + it.take(8) }
                            },
                            rootAvatar = if (t.rootOutgoing == true) profile.avatarPath else t.rootSenderKey?.let { avatars[it] },
                            lastSender = if (t.lastOutgoing) you else t.lastSenderName ?: chatTitle.takeIf { conv?.peerKey != null } ?: "~" + t.lastSenderKey.take(8),
                            onClick = { nav.open(ChatThread(conversationId, t.root)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ThreadListItem(thread: ThreadSummaryRow, rootSender: String?, rootAvatar: String?, lastSender: String, onClick: () -> Unit) {
    val colors = MeshTheme.chat
    val variant = MaterialTheme.colorScheme.onSurfaceVariant
    val rootText = when {
        thread.rootKind == null -> stringResource(R.string.thread_root_unavailable)
        else -> threadLine(
            thread.rootKind, thread.rootText, thread.rootDeleted == true, thread.rootOutgoing == true, thread.rootSticker, thread.rootViewOnce == true,
            thread.rootVideoNote == true, false, thread.rootFileName, thread.rootFileMime,
        )
    }
    val rootFormat = thread.rootKind != null && thread.rootDeleted != true && formatsText(thread.rootKind) && thread.rootSticker == null
    val last = lastReplyLine(thread)
    val lastFormat = !thread.lastDeleted && formatsText(thread.lastKind) && thread.lastSticker == null
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Avatar(rootAvatar, 44.dp, name = rootSender ?: "?", colorKey = thread.rootSenderKey ?: thread.root)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    rootSender ?: stringResource(R.string.thread_title),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    Format.listTime(thread.lastAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (thread.unread > 0) colors.unreadBadge else variant,
                )
            }
            Text(previewText(rootText, rootFormat), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Forum, null, Modifier.size(15.dp), tint = colors.unreadBadge)
                Spacer(Modifier.width(5.dp))
                Text(
                    pluralStringResource(R.plurals.thread_replies, thread.count, thread.count),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.unreadBadge,
                    maxLines = 1,
                )
                Text(" · ", style = MaterialTheme.typography.bodySmall, color = variant)
                Text(
                    "$lastSender: ",
                    style = MaterialTheme.typography.bodySmall,
                    color = variant,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
                Text(
                    previewText(last, lastFormat),
                    style = MaterialTheme.typography.bodySmall,
                    color = variant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (thread.unread > 0) {
                    Spacer(Modifier.width(6.dp))
                    Badge(containerColor = colors.unreadBadge, contentColor = colors.onUnreadBadge) { Text("${thread.unread}") }
                }
            }
        }
    }
}
