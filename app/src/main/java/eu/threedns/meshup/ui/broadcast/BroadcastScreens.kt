package eu.threedns.meshup.ui.broadcast

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PersonAddAlt
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.components.SettingsGroupTitle
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsSegment
import eu.threedns.meshup.ui.components.settingsItemSurface
import androidx.compose.foundation.lazy.itemsIndexed
import eu.threedns.meshup.data.Broadcasts
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.GroupMemberEntity
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.components.limitTo
import eu.threedns.meshup.ui.components.prefilled
import eu.threedns.meshup.ui.contacts.InfoRow
import eu.threedns.meshup.ui.contacts.PillAction
import eu.threedns.meshup.ui.contacts.SectionLabel
import eu.threedns.meshup.ui.group.ContactSelectRow
import eu.threedns.meshup.ui.nav.BroadcastInfo
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.ContactInfo
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.NewBroadcast
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * „Neuer Broadcast“ wie bei WhatsApp: Kontakte auswählen (Suche, Zähler „3 von 256 ausgewählt“),
 * darüber der Hinweis, wie die Nachrichten ankommen. Mit [editId] die Empfänger einer bestehenden
 * Liste bearbeiten – die bisherigen sind vorausgewählt.
 */
@Composable
fun NewBroadcastScreen(editId: String?) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val repo = container.repository
    val all by remember { repo.allContacts() }.collectAsStateWithLifecycle(null)
    val current by remember(editId) { editId?.let { repo.groupMembers(it) } ?: flowOf(emptyList()) }.collectAsStateWithLifecycle(null)
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var preselected by rememberSaveable { mutableStateOf(editId == null) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val colors = MeshTheme.chat
    val focus = remember { FocusRequester() }

    // Beim Bearbeiten: die bisherigen Empfänger vorauswählen, sobald sie geladen sind.
    LaunchedEffect(current) {
        val list = current ?: return@LaunchedEffect
        if (!preselected) {
            selected = list.map { it.memberKey }
            preselected = true
        }
    }
    val currentKeys = current.orEmpty().mapTo(HashSet()) { it.memberKey }
    // Gespeicherte, nicht blockierte Kontakte; beim Bearbeiten auch bisherige Empfänger, die keine Kontakte mehr sind.
    val candidates = all.orEmpty()
        .filter { (it.saved && !it.blocked) || it.key in currentKeys }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName() })
    val byKey = candidates.associateBy { it.key }
    val q = query.trim()
    val visible = candidates.filter { q.isEmpty() || it.displayName().contains(q, ignoreCase = true) || it.about.contains(q, ignoreCase = true) }
    val limitText = stringResource(R.string.bc_limit, Broadcasts.MAX_RECIPIENTS)

    fun toggle(key: String) {
        selected = when {
            key in selected -> selected - key
            selected.size >= Broadcasts.MAX_RECIPIENTS -> {
                scope.launch { snackbar.showSnackbar(limitText) }
                selected
            }
            else -> selected + key
        }
    }

    fun closeSearch() {
        searching = false
        query = ""
    }

    BackHandler(enabled = searching) { closeSearch() }
    LaunchedEffect(searching) { if (searching) runCatching { focus.requestFocus() } }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { if (searching) closeSearch() else nav.back() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(if (searching) R.string.bc_search_close else R.string.bc_back))
                    }
                },
                title = {
                    if (searching) {
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 18.sp),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            decorationBox = { inner ->
                                if (query.isEmpty()) Text(stringResource(R.string.bc_search_hint), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 18.sp)
                                inner()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focus),
                        )
                    } else {
                        Column {
                            Text(stringResource(if (editId == null) R.string.bc_new else R.string.bc_edit_recipients))
                            Text(
                                stringResource(R.string.bc_selected_of, selected.size, Broadcasts.MAX_RECIPIENTS),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    if (searching && query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, stringResource(R.string.home_clear)) }
                    } else if (!searching) {
                        IconButton(onClick = { searching = true }) { Icon(Icons.Outlined.Search, stringResource(R.string.bc_search)) }
                    }
                },
            )
        },
        floatingActionButton = {
            if (selected.isNotEmpty() && preselected) {
                FloatingActionButton(
                    onClick = {
                        if (busy) return@FloatingActionButton
                        busy = true
                        scope.launch {
                            if (editId == null) {
                                val id = repo.createBroadcast(selected)
                                if (id != null) nav.replace(Chat(id)) else busy = false
                            } else {
                                repo.setBroadcastRecipients(editId, selected)
                                nav.back()
                            }
                        }
                    },
                    containerColor = colors.fab,
                    contentColor = colors.onFab,
                ) { Icon(Icons.Filled.Check, stringResource(if (editId == null) R.string.bc_create else R.string.bc_save)) }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            if (selected.isNotEmpty()) {
                item(key = "selected") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(selected, key = { it }) { key ->
                            val c = byKey[key]
                            val name = c?.displayName() ?: current?.firstOrNull { it.memberKey == key }?.name?.ifBlank { null } ?: ChatRepository.fallbackName(key)
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .width(64.dp)
                                    .clickable { toggle(key) },
                            ) {
                                Box {
                                    Avatar(c?.avatarPath, 52.dp, name = name, colorKey = key)
                                    Icon(
                                        Icons.Filled.Close,
                                        null,
                                        tint = MaterialTheme.colorScheme.surface,
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .size(18.dp)
                                            .background(MaterialTheme.colorScheme.onSurfaceVariant, CircleShape)
                                            .padding(2.dp),
                                    )
                                }
                                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
            if (!searching) item(key = "hint") { DeliveryHint(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
            when {
                all == null -> Unit
                candidates.isEmpty() -> item(key = "empty") {
                    Text(stringResource(R.string.bc_no_contacts), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
                }
                visible.isEmpty() -> item(key = "nomatch") {
                    Text(stringResource(R.string.bc_no_match), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
                }
                else -> {
                    item(key = "label") { SettingsGroupTitle(stringResource(R.string.bc_contacts)) }
                    itemsIndexed(visible, key = { _, it -> it.key }) { index, c ->
                        SettingsSegment(index, visible.size) { ContactSelectRow(c, c.key in selected) { toggle(c.key) } }
                    }
                }
            }
        }
    }
}

/** Wie die Nachrichten ankommen – die ehrliche Fassung von WhatsApps Adressbuch-Hinweis. */
@Composable
private fun DeliveryHint(modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.medium)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(Icons.Outlined.Info, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(10.dp))
        Text(stringResource(R.string.bc_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Broadcast-Info: Name (umbenennbar), Empfänger hinzufügen und entfernen, Liste löschen. */
@Composable
fun BroadcastInfoScreen(broadcastId: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val repo = container.repository
    val conversation by remember(broadcastId) { repo.conversation(broadcastId) }.collectAsStateWithLifecycle(null)
    val members by remember(broadcastId) { repo.groupMembers(broadcastId) }.collectAsStateWithLifecycle(emptyList())
    val contacts by remember { repo.allContacts() }.collectAsStateWithLifecycle(emptyList())
    val starred by remember(broadcastId) { repo.starredCount(broadcastId) }.collectAsStateWithLifecycle(0)
    val byKey = contacts.associateBy { it.key }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var rename by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val title = Broadcasts.title(conversation?.title, members.size)

    fun nameOf(m: GroupMemberEntity): String = byKey[m.memberKey]?.displayName() ?: m.name.ifBlank { ChatRepository.fallbackName(m.memberKey) }
    val sorted = members.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { nameOf(it) })

    // Liste gelöscht (hier oder am Computer): zurück.
    LaunchedEffect(conversation) {
        if (conversation == null && repo.getConversation(broadcastId) == null) leave(nav.backStack, broadcastId)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.bc_back)) } },
                title = { Text(stringResource(R.string.bc_info)) },
                actions = { IconButton(onClick = { rename = true }) { Icon(Icons.Filled.Edit, stringResource(R.string.bc_rename)) } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            item(key = "head") {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp, bottom = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Avatar(null, 112.dp, icon = Icons.Filled.Campaign)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        title,
                        fontSize = 26.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .padding(horizontal = 24.dp)
                            .clickable { rename = true },
                    )
                    // Heißt die Liste automatisch „3 Empfänger“, steht die Zahl schon im Namen.
                    val list = stringResource(R.string.bc_list)
                    Text(
                        if (conversation?.title.isNullOrBlank()) list else "$list · ${pluralStringResource(R.plurals.bc_recipients, members.size, members.size)}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        PillAction(Icons.Outlined.Search, stringResource(R.string.bc_search)) { nav.open(Chat(broadcastId, search = true)) }
                        PillAction(Icons.Outlined.PersonAddAlt, stringResource(R.string.bc_edit_recipients)) { nav.open(NewBroadcast(editId = broadcastId)) }
                    }
                }
            }
            item(key = "starred") {
                SettingsGroup(padTop = false) {
                    InfoRow(
                        Icons.Outlined.StarOutline,
                        stringResource(R.string.star_title),
                        if (starred > 0) "$starred" else stringResource(R.string.star_none),
                    ) { nav.open(eu.threedns.meshup.ui.nav.Starred(broadcastId)) }
                    eu.threedns.meshup.ui.chatlock.ChatWallpaperInfoRow(broadcastId, title)
                    eu.threedns.meshup.ui.chatlock.ChatLockInfoSwitch(broadcastId)
                }
            }
            item(key = "section") {
                SettingsGroup(pluralStringResource(R.plurals.bc_recipients, members.size, members.size), modifier = Modifier.padding(bottom = 12.dp)) {
                    InfoRow(Icons.Outlined.PersonAddAlt, stringResource(R.string.bc_edit_recipients), circle = true) {
                        nav.open(NewBroadcast(editId = broadcastId))
                    }
                }
            }
            itemsIndexed(sorted, key = { _, it -> it.memberKey }) { index, m ->
                SettingsSegment(index, sorted.size) {
                RecipientRow(
                    contact = byKey[m.memberKey],
                    name = nameOf(m),
                    key = m.memberKey,
                    onMessage = { nav.openChat(m.memberKey) },
                    onInfo = { nav.open(ContactInfo(m.memberKey)) },
                    onRemove = {
                        scope.launch {
                            repo.removeBroadcastRecipient(broadcastId, m.memberKey)
                            snackbar.showSnackbar(Strings.get(R.string.bc_removed, nameOf(m)))
                        }
                    },
                )
                }
            }
            item(key = "hint") { DeliveryHint(Modifier.padding(16.dp)) }
            item(key = "delete") {
                SettingsGroup(padTop = false) {
                    InfoRow(Icons.Filled.Delete, stringResource(R.string.bc_delete), tint = MaterialTheme.colorScheme.error) { confirmDelete = true }
                }
                Spacer(Modifier.height(32.dp))
            }
        }
    }

    if (rename) {
        // Cursor am Ende des bisherigen Namens, nicht davor.
        var value by remember { mutableStateOf(prefilled(conversation?.title.orEmpty())) }
        fun save() {
            // Nur einmal, auch wenn Enter gehalten oder doppelt gedrückt wird.
            if (!rename) return
            rename = false
            scope.launch { repo.renameBroadcast(broadcastId, value.text) }
        }
        AlertDialog(
            onDismissRequest = { rename = false },
            title = { Text(stringResource(R.string.bc_rename)) },
            text = {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it.limitTo(ChatRepository.MAX_NAME) },
                    label = { Text(stringResource(R.string.bc_name)) },
                    supportingText = { Text(stringResource(R.string.bc_name_auto, Broadcasts.title(null, members.size))) },
                    singleLine = true,
                    // Enter (Hardware-Tastatur) bzw. der Haken der Bildschirmtastatur speichert wie „Speichern“ – wie beim Gruppennamen.
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                )
            },
            confirmButton = {
                TextButton(onClick = { save() }) { Text(stringResource(R.string.bc_save)) }
            },
            dismissButton = { TextButton(onClick = { rename = false }) { Text(stringResource(R.string.bc_cancel)) } },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.bc_delete_title, title)) },
            text = { Text(stringResource(R.string.bc_delete_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch {
                        repo.deleteChat(broadcastId)
                        leave(nav.backStack, broadcastId)
                    }
                }) { Text(stringResource(R.string.bc_delete_confirm), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.bc_cancel)) } },
        )
    }
}

/** Nach dem Löschen: alles, was zu dieser Liste gehört, aus dem Verlauf nehmen (zurück zur Chatliste). */
private fun leave(backStack: MutableList<androidx.navigation3.runtime.NavKey>, broadcastId: String) {
    backStack.removeAll {
        (it is Chat && it.conversationId == broadcastId) || (it is BroadcastInfo && it.broadcastId == broadcastId) ||
            (it is NewBroadcast && it.editId == broadcastId)
    }
}

@Composable
private fun RecipientRow(
    contact: ContactEntity?,
    name: String,
    key: String,
    onMessage: () -> Unit,
    onInfo: () -> Unit,
    onRemove: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(
            settingsItemSurface()
                .clickable { menu = true }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(contact?.avatarPath, 44.dp, name = name, colorKey = key)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val about = contact?.about
                if (!about.isNullOrBlank()) {
                    Text(about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
        }
        MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.bc_message, name)) },
                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Chat, null) },
                onClick = { menu = false; onMessage() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.bc_view_contact, name)) },
                leadingIcon = { Icon(Icons.Outlined.Info, null) },
                onClick = { menu = false; onInfo() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.bc_remove, name), color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(Icons.Filled.PersonRemove, null, tint = MaterialTheme.colorScheme.error) },
                onClick = { menu = false; onRemove() },
            )
        }
    }
}
