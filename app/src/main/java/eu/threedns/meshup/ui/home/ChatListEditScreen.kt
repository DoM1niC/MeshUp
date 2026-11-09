package eu.threedns.meshup.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.devices.ChatListSync
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsGroupTitle
import eu.threedns.meshup.ui.components.SettingsItem
import eu.threedns.meshup.ui.components.SettingsSegment
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.launch

/** Eigene Vorschläge für den Namen einer Liste (keine WhatsApp-Business-Begriffe) mit ihrer Farbe. */
private val SUGGESTIONS = listOf(
    R.string.chatlists_sugg_family to "pink",
    R.string.chatlists_sugg_friends to "blue",
    R.string.chatlists_sugg_work to "indigo",
    R.string.chatlists_sugg_important to "red",
    R.string.chatlists_sugg_later to "amber",
    R.string.chatlists_sugg_club to "green",
    R.string.chatlists_sugg_neighbors to "teal",
    R.string.chatlists_sugg_school to "orange",
)

/**
 * „Neue Liste erstellen“ bzw. „Liste bearbeiten“ ([listId]) im Gruppenstil der Android-Einstellungen: oben der Listenname mit
 * Emoji-Knopf und Farbpunkt (feste Farben, ChatListSync.COLORS), darunter „Vorschläge“ (nur beim Erstellen; Antippen übernimmt
 * Name und Farbe) und „Enthalten“ – „Personen oder Gruppen hinzufügen“ (alle Chats: Einzelchats, Gruppen, Broadcast-Listen,
 * Netz-Chats) und die gewählten Chats zum Entfernen. Unten „Liste erstellen“ bzw. „Speichern“, aus, solange der Name leer ist.
 * Gesperrte Chats erscheinen hier nicht, bleiben aber in der Liste (ChatListSync.keepHidden).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatListEditScreen(listId: String?, preselect: List<String>) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val rows by container.repository.sharedChatList.collectAsStateWithLifecycle(emptyList())
    val networkNames by container.networks.networkNames.collectAsStateWithLifecycle()
    val lists by remember { container.chatLists.lists }.collectAsStateWithLifecycle(null)
    var name by rememberSaveable { mutableStateOf("") }
    var emoji by rememberSaveable { mutableStateOf<String?>(null) }
    var color by rememberSaveable { mutableStateOf(ChatListSync.DEFAULT_COLOR) }
    var colorChosen by rememberSaveable { mutableStateOf(listId != null) }
    var chats by rememberSaveable { mutableStateOf(preselect) }
    var loaded by rememberSaveable { mutableStateOf(listId == null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var swatches by rememberSaveable { mutableStateOf(false) }
    var emojiSheet by remember { mutableStateOf(false) }
    var emojiMenu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(listId) {
        if (listId == null || loaded) return@LaunchedEffect
        val l = container.chatLists.get(listId)
        if (l == null) {
            nav.back()
            return@LaunchedEffect
        }
        name = l.name
        emoji = l.emoji
        color = l.color
        chats = container.chatLists.chats(listId).toList()
        loaded = true
    }
    // Neue Liste: die nächste Farbe der Reihe, solange keine gewählt ist.
    LaunchedEffect(lists) {
        val all = lists ?: return@LaunchedEffect
        if (!colorChosen) color = ChatListSync.COLORS[all.size % ChatListSync.COLORS.size]
        // Anderswo (anderes Handy, Computer) gelöscht: Seite zu.
        if (listId != null && loaded && all.none { it.id == listId }) nav.back()
    }

    // Was hier zu sehen ist: die Chatliste ohne gesperrte (die bleiben trotzdem in der Liste).
    val visible = remember(rows) { rows.filter { !it.conversation.locked } }
    val byId = remember(visible) { visible.associateBy { it.conversation.id } }
    val included = chats.mapNotNull { byId[it] }

    BackHandler(enabled = picking) { picking = false }
    if (picking) {
        ChatPicker(visible, networkNames, chats, onBack = { picking = false }) {
            chats = it
            picking = false
        }
        return
    }

    fun save() {
        if (busy || ChatListSync.cleanName(name).isEmpty()) return
        busy = true
        focus.clearFocus()
        scope.launch {
            val shown = byId.keys
            if (listId == null) {
                container.chatLists.create(name, emoji, color, chats.filter { it in shown })?.let { ChatListRequests.select.value = it }
            } else {
                container.chatLists.update(listId, name, emoji, color, chats.filter { it in shown }, shown = shown)
            }
            nav.back()
        }
    }

    val existing = lists.orEmpty().mapTo(HashSet()) { it.name.lowercase() }
    val suggestions = if (listId == null) SUGGESTIONS.map { (res, c) -> stringResource(res) to c }.filter { it.first.lowercase() !in existing } else emptyList()

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = { Text(stringResource(if (listId == null) R.string.chatlists_create_title else R.string.chatlists_edit_title)) },
                actions = {
                    if (listId != null) IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Outlined.Delete, stringResource(R.string.chatlists_delete)) }
                },
            )
        },
        bottomBar = {
            Box(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Button(
                    onClick = { save() },
                    enabled = ChatListSync.cleanName(name).isNotEmpty() && !busy && loaded,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) { Text(stringResource(if (listId == null) R.string.chatlists_create else R.string.chatlists_save), fontSize = 16.sp) }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier
                .padding(padding)
                .fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "name") {
                SettingsGroup(padTop = false, modifier = Modifier.padding(top = 8.dp)) {
                    SettingsItem(padded = false) {
                        Row(Modifier.padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box {
                                val emojiLabel = stringResource(R.string.chatlists_emoji)
                                IconButton(
                                    onClick = { if (emoji.isNullOrEmpty()) emojiSheet = true else emojiMenu = true },
                                    modifier = Modifier.semantics { contentDescription = emojiLabel },
                                ) {
                                    val e = emoji
                                    if (e.isNullOrEmpty()) {
                                        Icon(Icons.Outlined.AddReaction, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    } else {
                                        Text(e, fontSize = 24.sp)
                                    }
                                }
                                MeshDropdownMenu(expanded = emojiMenu, onDismissRequest = { emojiMenu = false }) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.chatlists_emoji)) }, onClick = { emojiMenu = false; emojiSheet = true })
                                    DropdownMenuItem(text = { Text(stringResource(R.string.chatlists_emoji_remove)) }, onClick = { emojiMenu = false; emoji = null })
                                }
                            }
                            OutlinedTextField(
                                value = name,
                                onValueChange = { v -> name = v.replace('\n', ' ').take(ChatListSync.MAX_NAME) },
                                label = { Text(stringResource(R.string.chatlists_name)) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                                modifier = Modifier.weight(1f),
                            )
                            val colorLabel = stringResource(R.string.chatlists_color) + ": " + stringResource(chatListColorName(color))
                            IconButton(onClick = { swatches = !swatches }, modifier = Modifier.semantics { contentDescription = colorLabel }) {
                                ChatListDot(chatListColor(color), size = 24)
                            }
                        }
                        AnimatedVisibility(swatches) {
                            FlowRow(
                                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                for (c in ChatListSync.COLORS) {
                                    ColorSwatch(c, selected = c == color) {
                                        color = c
                                        colorChosen = true
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (suggestions.isNotEmpty()) {
                item(key = "sugg-title") { SettingsGroupTitle(stringResource(R.string.chatlists_suggestions)) }
                itemsIndexed(suggestions, key = { _, s -> "sugg-" + s.first }) { i, (text, c) ->
                    SettingsSegment(i, suggestions.size) {
                        DotRow(text, chatListColor(c)) {
                            name = text
                            color = c
                            colorChosen = true
                        }
                    }
                }
            }
            item(key = "incl-title") { SettingsGroupTitle(stringResource(R.string.chatlists_included)) }
            val count = 1 + included.size
            item(key = "add") {
                SettingsSegment(0, count) {
                    Row(
                        settingsItemSurface()
                            .clickable { picking = true }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .size(44.dp)
                                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Filled.Add, null, tint = MaterialTheme.colorScheme.onPrimaryContainer) }
                        Spacer(Modifier.width(14.dp))
                        Text(stringResource(R.string.chatlists_add_chats), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            itemsIndexed(included, key = { _, r -> "chat-" + r.conversation.id }) { i, row ->
                SettingsSegment(i + 1, count) {
                    ChatPickRow(row, chatKindLine(row, networkNames), checked = null, trailing = {
                        IconButton(onClick = { chats = chats - row.conversation.id }) {
                            Icon(Icons.Filled.Close, stringResource(R.string.chatlists_remove_chat, row.title()), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    })
                }
            }
            item(key = "hint") {
                Text(
                    stringResource(R.string.chatlists_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 8.dp),
                )
            }
        }
    }

    if (emojiSheet) {
        eu.threedns.meshup.ui.chat.EmojiPickerSheet(
            onPick = {
                emoji = ChatListSync.cleanEmoji(it)
                emojiSheet = false
            },
            onDismiss = { emojiSheet = false },
        )
    }
    if (confirmDelete && listId != null) {
        val list = lists?.firstOrNull { it.id == listId }
        if (list != null) DeleteChatListDialog(list, onDismiss = { confirmDelete = false }, onDeleted = { nav.back() })
    }
}

/** Ein Farbpunkt der Farbwahl; der gewählte mit Haken und Ring. */
@Composable
private fun ColorSwatch(name: String, selected: Boolean, onClick: () -> Unit) {
    val color = chatListColor(name)
    val label = stringResource(chatListColorName(name))
    Box(
        Modifier
            .size(40.dp)
            .clip(CircleShape)
            .then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
            .padding(4.dp)
            .background(color, CircleShape)
            .semantics {
                contentDescription = label
                role = Role.RadioButton
                this.selected = selected
            }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Icon(Icons.Filled.Check, null, Modifier.size(18.dp), tint = androidx.compose.ui.graphics.Color.White)
    }
}

/** Zeile eines Vorschlags: Farbpunkt und Name. */
@Composable
private fun DotRow(title: String, color: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    Row(
        settingsItemSurface()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { ChatListDot(color, size = 14) }
        Spacer(Modifier.width(16.dp))
        Text(title, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Chat als Zeile (Bild wie in der Chatliste, Name, Art); [checked] = Auswahl mit Haken am Bild (null = keine Auswahl). */
@Composable
private fun ChatPickRow(row: ChatListRow, kind: String?, checked: Boolean?, onClick: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null) {
    val c = row.conversation
    val network = c.type == ConversationType.NETWORK
    val group = c.type == ConversationType.GROUP || (network && c.peerKey == null)
    Row(
        settingsItemSurface()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = 16.dp, end = if (trailing != null) 4.dp else 16.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            if (c.type == ConversationType.BROADCAST) {
                Avatar(null, 44.dp, icon = Icons.Filled.Campaign)
            } else {
                Avatar(if (group) row.groupAvatar() else row.peerAvatar, 44.dp, group = group, name = row.title(), colorKey = c.id)
            }
            if (checked == true) {
                Icon(
                    Icons.Filled.CheckCircle,
                    null,
                    tint = MeshTheme.chat.online,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(20.dp)
                        .background(MaterialTheme.colorScheme.surface, CircleShape),
                )
            } else if (network) {
                c.network?.let { NetAvatarBadge(it, Modifier.align(Alignment.BottomStart)) }
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(row.title(), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!kind.isNullOrEmpty()) Text(kind, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        trailing?.invoke()
    }
}

/**
 * „Personen oder Gruppen hinzufügen“: alle Chats (ohne gesperrte) zum Ankreuzen, mit Suche nach dem Namen; „Fertig“ übernimmt
 * die Auswahl in die Seite der Liste (gespeichert wird erst dort).
 */
@Composable
private fun ChatPicker(rows: List<ChatListRow>, networkNames: Map<String, String>, initial: List<String>, onBack: () -> Unit, onDone: (List<String>) -> Unit) {
    var selected by rememberSaveable { mutableStateOf(initial) }
    var query by rememberSaveable { mutableStateOf("") }
    val q = query.trim()
    val shown = rows.filter { q.isEmpty() || it.title().contains(q, ignoreCase = true) }
    fun toggle(id: String) {
        selected = if (id in selected) selected - id else selected + id
    }
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = {
                    Column {
                        Text(stringResource(R.string.chatlists_add_chats), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            pluralStringResource(R.plurals.chatlists_pick_selected, selected.size, selected.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { onDone(selected) }, containerColor = MeshTheme.chat.fab, contentColor = MeshTheme.chat.onFab) {
                Icon(Icons.Filled.Check, stringResource(R.string.chatlists_pick_done))
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier
                .padding(padding)
                .fillMaxSize(),
            contentPadding = PaddingValues(bottom = 96.dp),
        ) {
            item(key = "search") {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .fillMaxWidth(),
                ) {
                    Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        androidx.compose.foundation.text.BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = androidx.compose.ui.text.TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp),
                            cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                            decorationBox = { inner ->
                                Box(Modifier.padding(start = 12.dp, top = 12.dp, bottom = 12.dp)) {
                                    if (query.isEmpty()) Text(stringResource(R.string.chatlists_pick_search), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    inner()
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, stringResource(R.string.home_clear), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
            }
            if (shown.isEmpty()) {
                item(key = "none") {
                    Text(stringResource(R.string.chatlists_pick_none), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
                }
            }
            itemsIndexed(shown, key = { _, r -> r.conversation.id }) { i, row ->
                val id = row.conversation.id
                SettingsSegment(i, shown.size) {
                    ChatPickRow(row, chatKindLine(row, networkNames), checked = id in selected, onClick = { toggle(id) })
                }
            }
        }
    }
}
