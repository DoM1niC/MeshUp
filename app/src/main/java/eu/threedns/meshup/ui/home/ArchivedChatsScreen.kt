package eu.threedns.meshup.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/**
 * „Archiviert“ wie bei WhatsApp: archivierte Chats (ohne gesperrte), oben der Hinweis, dass sie archiviert bleiben. Nach links
 * wischen holt einen Chat zurück, nach rechts gelesen/ungelesen; langes Drücken wählt aus (Leiste unten wie in der Chatliste,
 * im Menü „Zu Liste hinzufügen“).
 */
@Composable
fun ArchivedChatsScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val repo = container.repository
    // null = die Chatliste lädt noch: Ladeindikator statt „Keine archivierten Chats“.
    val loadedChats by repo.sharedChatList.collectAsStateWithLifecycle(null)
    val chats = loadedChats.orEmpty()
    val archived = remember(chats) { chats.filter { it.conversation.archived && !it.conversation.locked } }
    val networkNames by container.networks.networkNames.collectAsStateWithLifecycle()
    val voiceHeard by remember { repo.lastVoiceHeard() }.collectAsStateWithLifecycle(emptySet())
    val today = eu.threedns.meshup.ui.components.rememberToday()
    var selection by remember { mutableStateOf(setOf<String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    var addToList by remember { mutableStateOf<Set<String>?>(null) }
    var peek by remember { mutableStateOf<eu.threedns.meshup.data.db.ChatListRow?>(null) }
    // Ausgewählte, die es nicht mehr gibt bzw. nicht mehr archiviert sind, fallen weg.
    val shown = selection.filterTo(HashSet()) { id -> archived.any { it.conversation.id == id } }
    fun unarchive(ids: Set<String>) {
        scope.launch {
            ids.forEach { repo.setArchived(it, false) }
            val result = snackbar.showSnackbar(
                Strings.plural(R.plurals.home_unarchived_done, ids.size, ids.size),
                actionLabel = Strings.get(R.string.home_undo),
                withDismissAction = false,
                duration = androidx.compose.material3.SnackbarDuration.Short,
            )
            if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) ids.forEach { repo.setArchived(it, true) }
        }
    }

    BackHandler(enabled = shown.isNotEmpty()) { selection = emptySet() }

    Scaffold(
        topBar = {
            if (shown.isNotEmpty()) {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = { selection = emptySet() }) { Icon(Icons.Filled.Close, stringResource(R.string.home_cancel)) } },
                    title = { Text("${shown.size}") },
                )
            } else {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                    title = { Text(stringResource(R.string.home_archived)) },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                if (loadedChats == null) item(key = "loading") { eu.threedns.meshup.ui.components.LoadingPlaceholder() }
                if (loadedChats != null) item(key = "hint") {
                    Text(
                        stringResource(if (archived.isEmpty()) R.string.home_archived_empty else R.string.home_archived_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
                items(archived, key = { it.conversation.id }) { row ->
                    val id = row.conversation.id
                    val unread = row.conversation.unreadCount > 0
                    SwipeChatRow(
                        unread = unread,
                        archived = true,
                        enabled = shown.isEmpty(),
                        canToggleRead = unread || row.conversation.type != ConversationType.BROADCAST,
                        onToggleRead = { scope.launch { repo.setMarkedUnread(id, !unread) } },
                        onArchive = { unarchive(setOf(id)) },
                    ) {
                        ChatRow(
                            row = row,
                            storyRing = null,
                            onStory = {},
                            online = false,
                            typing = null,
                            network = row.conversation.network?.takeIf { row.conversation.type == ConversationType.NETWORK }
                                ?.let { n -> networkNames[n] ?: n.replaceFirstChar { it.titlecase() } },
                            voiceHeard = row.conversation.lastMessageId in voiceHeard,
                            selected = id in shown,
                            selecting = shown.isNotEmpty(),
                            today = today,
                            onClick = { if (shown.isNotEmpty()) selection = if (id in shown) shown - id else shown + id else nav.open(Chat(id)) },
                            onLongClick = { selection = if (id in shown) shown - id else shown + id },
                            onPeek = { peek = row },
                        )
                    }
                }
            }
            AnimatedVisibility(
                visible = shown.isNotEmpty(),
                enter = slideInVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 16.dp),
            ) {
                val picked = archived.filter { it.conversation.id in shown }
                val allMuted = picked.isNotEmpty() && picked.all { it.conversation.muted }
                ChatSelectionToolbar(
                    allPinned = false,
                    allMuted = allMuted,
                    archived = true,
                    onPin = null,
                    onMute = {
                        val ids = shown
                        scope.launch { ids.forEach { repo.setMuted(it, !allMuted) } }
                        selection = emptySet()
                    },
                    onArchive = {
                        val ids = shown
                        selection = emptySet()
                        unarchive(ids)
                    },
                    onRead = {
                        val ids = shown
                        scope.launch { ids.forEach { repo.setMarkedUnread(it, false) } }
                        selection = emptySet()
                    },
                    onDelete = { confirmDelete = true },
                    // Wie in der Chatliste: „Zu Liste hinzufügen“ – auch archivierte Chats stehen in eigenen Listen.
                    menu = { close ->
                        SelectionMenuItem(stringResource(R.string.chatlists_add_to_list)) {
                            close()
                            addToList = shown
                        }
                    },
                )
            }
        }
    }

    addToList?.let { ids -> AddToChatListSheet(ids, onDismiss = { addToList = null; selection = emptySet() }) }

    peek?.let { row ->
        ChatPeekDialog(row, onOpen = { peek = null; nav.open(Chat(row.conversation.id)) }, onDismiss = { peek = null })
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(pluralStringResource(R.plurals.home_delete_chats_title, shown.size, shown.size)) },
            text = { Text(stringResource(R.string.home_delete_chats_text)) },
            confirmButton = {
                TextButton(onClick = {
                    val ids = shown
                    confirmDelete = false
                    selection = emptySet()
                    scope.launch { ids.forEach { repo.deleteChat(it) } }
                }) { Text(stringResource(R.string.home_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.home_cancel)) } },
        )
    }
}
