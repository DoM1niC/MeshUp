package eu.threedns.meshup.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.Poll
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.DonutLarge
import androidx.compose.material.icons.outlined.SettingsInputAntenna
import androidx.compose.material.icons.outlined.ShareLocation
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material.icons.filled.Check
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.mesh.TypingState
import eu.threedns.meshup.ui.chat.icon
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.StatusTicks
import eu.threedns.meshup.ui.nav.AddContact
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.StoryViewer
import eu.threedns.meshup.ui.stories.StoryRingAvatar
import eu.threedns.meshup.ui.theme.MeshTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import eu.threedns.meshup.data.db.SearchHit
import androidx.annotation.StringRes
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/** Filter über der Chatliste; [key] = Schlüssel des sortierbaren Chips (devices.ChatFilterOrder), „Alle“ steht immer vorn. */
internal enum class ChatFilter(@StringRes val label: Int, val key: String?) {
    ALL(R.string.home_filter_all, null),
    UNREAD(R.string.home_filter_unread, eu.threedns.meshup.devices.ChatFilterOrder.UNREAD),
    FAVORITES(R.string.home_filter_favorites, eu.threedns.meshup.devices.ChatFilterOrder.FAVORITES),
    GROUPS(R.string.home_filter_groups, eu.threedns.meshup.devices.ChatFilterOrder.GROUPS),
    ;

    companion object {
        fun ofKey(key: String): ChatFilter? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Gewählter Filter der Chatliste – übersteht einen Neustart der App (wie bei WhatsApp). Gelesen wird im Hintergrund
 * (das erste Lesen wartet auf die Datei), nicht beim Aufbau der Chatliste.
 */
private class ChatFilterPrefs(context: android.content.Context) {
    private val prefs by lazy { context.applicationContext.getSharedPreferences("chat_list", android.content.Context.MODE_PRIVATE) }

    val filter: ChatFilter get() = ChatFilter.entries.firstOrNull { it.name == prefs.getString(FILTER, null) } ?: ChatFilter.ALL
    val network: String? get() = prefs.getString(NETWORK, null)

    /** Gewählte eigene Liste (data.ChatLists) – gilt statt des Filters, solange es sie gibt. */
    val list: String? get() = prefs.getString(LIST, null)

    fun save(filter: ChatFilter, network: String?, list: String? = null) =
        prefs.edit().putString(FILTER, filter.name).putString(NETWORK, network).putString(LIST, list).apply()

    private companion object {
        const val FILTER = "filter"
        const val NETWORK = "network"
        const val LIST = "list"
    }
}

@Composable
fun ChatsTab(
    vm: HomeViewModel,
    selection: Set<String>,
    onToggleSelect: (String) -> Unit,
    /** Archivieren bzw. zurückholen – mit „Rückgängig“ in der Snackbar des Startbildschirms. */
    onArchive: (Set<String>, Boolean) -> Unit,
    /**
     * Filter-Chip ausgeblendet (Name, Netz-Chip?, Rückgängig) – Hinweis in der Snackbar des Startbildschirms; beim Netz-Chip mit
     * dem Zusatz, dass seine Chats unter „Alle“ bleiben.
     */
    onChipHidden: (String, Boolean, () -> Unit) -> Unit = { _, _, _ -> },
) {
    val nav = LocalNavigator.current
    val chats by vm.chats.collectAsStateWithLifecycle()
    val chatsLoaded by vm.chatsLoaded.collectAsStateWithLifecycle()
    val typing by vm.typing.collectAsStateWithLifecycle()
    val presence by vm.presence.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val storyRings by vm.storyRings.collectAsStateWithLifecycle()
    val voiceHeard by vm.voiceHeard.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    val context = androidx.compose.ui.platform.LocalContext.current
    val filterPrefs = remember { ChatFilterPrefs(context) }
    var filter by rememberSaveable { mutableStateOf(ChatFilter.ALL) }
    // Netze über eine Bridge: Filter je Netz (nur wenn eine Bridge gekoppelt ist und es Netz-Chats gibt).
    var netFilter by rememberSaveable { mutableStateOf<String?>(null) }
    // Eigene Listen (data.ChatLists): ein Chip je Liste nach „Gruppen“; die gewählte gilt statt des Filters.
    var listFilter by rememberSaveable { mutableStateOf<String?>(null) }
    // Gemerkter Filter: einmal im Hintergrund gelesen; bis dahin bleibt die Liste leer (sie lädt beim Start ohnehin noch).
    var filterLoaded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (filterLoaded) return@LaunchedEffect
        val (f, n, l) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Triple(filterPrefs.filter, filterPrefs.network, filterPrefs.list) }
        filter = f
        netFilter = n
        listFilter = l
        filterLoaded = true
    }
    val listsSource = eu.threedns.meshup.ui.nav.LocalContainer.current.chatLists
    val chatLists by remember(listsSource) { listsSource.lists }.collectAsStateWithLifecycle(null)
    // Gemerkte Liste gilt nur, solange es sie gibt – gelöscht (auch anderswo) fällt die Auswahl auf „Alle“ zurück.
    val activeList = listFilter?.takeIf { id -> chatLists?.any { it.id == id } == true }
    // Netze mit Chats: je ein Chip (WhatsApp, Signal …).
    val chatNetworks by vm.chatNetworks.collectAsStateWithLifecycle()
    val networkNames by vm.networkNames.collectAsStateWithLifecycle()
    // Alle Chips nach „Alle“ in einer Reihenfolge wie bei WhatsApp (devices.ChatFilterOrder): eingebaute, Netze und eigene
    // Listen, ausgeblendete eingebaute und Netze nicht. Ein ausgeblendeter gewählter Filter gilt als „Alle“ (gemerkt bleibt er).
    val hiddenFilters = settings.chatFiltersHidden
    val chipOrder = remember(chatLists, settings.chatFilterPositions, hiddenFilters, chatNetworks) {
        val order = eu.threedns.meshup.devices.ChatFilterOrder.order(chatLists.orEmpty().map { it.id to it.position }, settings.chatFilterPositions, chatNetworks)
        eu.threedns.meshup.devices.ChatFilterOrder.visible(order, hiddenFilters)
    }
    // Ausgeblendeter gewählter Netz-Chip: „Alle“ (nicht der Filter darunter); nur der Chip ist weg, die Chats stehen unter „Alle“.
    val netHidden = netFilter?.let { eu.threedns.meshup.devices.ChatFilterOrder.netKey(it) in hiddenFilters } == true
    val shownFilter = filter.takeIf { !netHidden && eu.threedns.meshup.devices.ChatFilterOrder.effective(it.key, hiddenFilters) != null } ?: ChatFilter.ALL
    val listsById = remember(chatLists) { chatLists.orEmpty().associateBy { it.id } }
    val chipScope = androidx.compose.runtime.rememberCoroutineScope()
    var deleteList by remember { mutableStateOf<eu.threedns.meshup.data.db.ChatListEntity?>(null) }
    // Heutiger Tag: Um Mitternacht wird aus der Uhrzeit „Gestern“.
    val today = eu.threedns.meshup.ui.components.rememberToday()
    val netTyping by vm.netTyping.collectAsStateWithLifecycle()
    val netPresence by vm.netPresence.collectAsStateWithLifecycle()
    // Gemerkter Netz-Filter gilt erst, wenn das Netz (wieder) Chats hat – die Liste ist beim Start kurz leer, deshalb nicht
    // vergessen, nur nicht anwenden. Ausgeblendet gilt er nicht (gemerkt bleibt er).
    val activeNet = netFilter?.takeIf { it in chatNetworks && !netHidden }.takeIf { activeList == null }
    fun choose(f: ChatFilter, network: String?) {
        filter = f
        netFilter = network
        listFilter = null
        filterLoaded = true
        filterPrefs.save(f, network)
    }
    /** Liste wählen (ein zweites Antippen nimmt sie zurück); darunter gilt dann „Alle“. */
    fun chooseList(id: String?) {
        filter = ChatFilter.ALL
        netFilter = null
        listFilter = id
        filterLoaded = true
        filterPrefs.save(ChatFilter.ALL, null, id)
    }
    // Eben erstellte Liste (ChatListEditScreen) gleich wählen.
    val requested by ChatListRequests.select.collectAsStateWithLifecycle()
    LaunchedEffect(requested) {
        val id = requested ?: return@LaunchedEffect
        ChatListRequests.select.value = null
        chooseList(id)
    }
    val hits by vm.messageHits.collectAsStateWithLifecycle()
    LaunchedEffect(query) { vm.messageQuery.value = query }
    // Gesperrte Chats (data.ChatLocks): nicht in der Liste, sondern als Eintrag oben – ausgeblendet nur über den Geheimcode.
    val container = eu.threedns.meshup.ui.nav.LocalContainer.current
    val lockState by container.chatLocks.state.collectAsStateWithLifecycle()
    val lockActions = eu.threedns.meshup.ui.chatlock.rememberChatLockActions()
    val lockedRows = remember(chats) { chats.filter { it.conversation.locked } }
    // Archivierte (wie bei WhatsApp): nicht in der Liste, sondern unter „Archiviert“ – die Suche findet sie trotzdem.
    val archivedRows = remember(chats) { chats.filter { it.conversation.archived && !it.conversation.locked } }
    // Zahlen an den Filter-Chips: ungelesene Chats insgesamt und je Netz (ohne gesperrte und archivierte).
    val unreadCounts = remember(chats) {
        val open = chats.filter { it.conversation.unreadCount > 0 && !it.conversation.locked && !it.conversation.archived }
        open.size to open.filter { it.conversation.type == ConversationType.NETWORK }.groupingBy { it.conversation.network.orEmpty() }.eachCount()
    }
    // Vorschau eines Chats (langes Drücken aufs Profilbild).
    var peek by remember { mutableStateOf<ChatListRow?>(null) }
    val codeHit = eu.threedns.meshup.ui.chatlock.rememberSecretCodeHit(query, lockState.hidden)
    // Zurück (auch die Wischgeste) beendet die Suche, statt die App zu verlassen: Text weg, Feld ohne Fokus, Tastatur zu.
    var searchFocused by remember { mutableStateOf(false) }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    BackHandler(enabled = selection.isEmpty() && (query.isNotEmpty() || searchFocused)) {
        query = ""
        focusManager.clearFocus()
    }
    // Ist die Tastatur offen, schließt Zurück erst nur sie (das macht Android selbst) – mit Suchtext bleiben die Treffer zum
    // Durchsehen stehen, ohne endet die Suche gleich mit.
    val imeVisible = WindowInsets.isImeVisible
    LaunchedEffect(imeVisible) { if (!imeVisible && searchFocused && query.isEmpty()) focusManager.clearFocus() }

    // Nur neu filtern, wenn sich Liste, Filter oder Suche ändern – nicht bei jeder Neuzusammensetzung (etwa „schreibt …“).
    val visible = remember(chats, shownFilter, activeNet, activeList, listFilter, chatLists == null, query, filterLoaded) {
        val q = query.trim()
        // Gemerkte Liste, aber die Listen sind noch nicht geladen: kurz nichts statt aller Chats.
        if (!filterLoaded || (listFilter != null && chatLists == null)) {
            emptyList()
        } else {
            chats.filter { row ->
                if (row.conversation.locked) return@filter false
                if (row.conversation.archived && q.isEmpty()) return@filter false
                val matchesFilter = if (activeList != null) activeList in row.lists() else activeNet?.let { n -> row.conversation.type == ConversationType.NETWORK && row.conversation.network == n } ?: when (shownFilter) {
                    ChatFilter.ALL -> true
                    ChatFilter.UNREAD -> row.conversation.unreadCount > 0
                    ChatFilter.FAVORITES -> row.conversation.favorite
                    ChatFilter.GROUPS -> row.conversation.type == ConversationType.GROUP ||
                        (row.conversation.type == ConversationType.NETWORK && row.conversation.peerKey == null)
                }
                // Namen gefaltet („sud“ findet „Süd“, util.TextFold); die Vorschau zählt auch ohne Markierungen („fett“ findet „*fett*“).
                matchesFilter && (q.isEmpty() || eu.threedns.meshup.util.TextFold.contains(row.title(), q) || row.lastText?.let { eu.threedns.meshup.util.TextFormat.matches(it, q) } == true)
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
        item(key = "search") { SearchPill(query, onFocus = { searchFocused = it }) { query = it } }
        item(key = "filters") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                // Alle Chips auf einer Linie, auch eigene mit anderer Höhe als die FilterChips.
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(bottom = 4.dp),
            ) {
                // „Alle“ immer vorn (M3 Expressive: gewählt mit Haken).
                item(key = "all") {
                    val on = shownFilter == ChatFilter.ALL && activeNet == null && activeList == null
                    FilterChip(
                        selected = on,
                        onClick = { choose(ChatFilter.ALL, null) },
                        label = { Text(stringResource(ChatFilter.ALL.label)) },
                        leadingIcon = if (on) {
                            { Icon(Icons.Filled.Check, null, Modifier.size(16.dp)) }
                        } else {
                            null
                        },
                        shape = RoundedCornerShape(50),
                        border = null,
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ),
                    )
                }
                // Danach „Ungelesen“, „Favoriten“, „Gruppen“, die Netze und die eigenen Listen in ihrer gemeinsamen Reihenfolge.
                // Langes Drücken: „Listen ordnen“ (bei eingebauten und Netzen dazu „Ausblenden“, bei Listen bearbeiten und löschen).
                items(chipOrder, key = { "chip-$it" }) { key ->
                    val builtin = ChatFilter.ofKey(key)
                    val network = eu.threedns.meshup.devices.ChatFilterOrder.networkOf(key)
                    if (builtin != null) {
                        // „Ungelesen“ mit der Zahl.
                        val count = if (builtin == ChatFilter.UNREAD) unreadCounts.first else 0
                        val name = stringResource(builtin.label)
                        BuiltinFilterChip(
                            label = if (count > 0) "$name $count" else name,
                            selected = shownFilter == builtin && activeNet == null && activeList == null,
                            onClick = { choose(builtin, null) },
                            onOrder = { nav.open(eu.threedns.meshup.ui.nav.ChatListOrder) },
                            onHide = {
                                chipScope.launch { listsSource.setFilterHidden(key, true) }
                                onChipHidden(name, false) { chipScope.launch { listsSource.setFilterHidden(key, false) } }
                            },
                        )
                    } else if (network != null) {
                        // Netz-Chip mit der Zahl seiner ungelesenen Chats; neutrales Symbol (keine fremden Logos).
                        val count = unreadCounts.second[network] ?: 0
                        val name = networkNames[network] ?: network.replaceFirstChar { it.titlecase() }
                        BuiltinFilterChip(
                            label = if (count > 0) "$name $count" else name,
                            selected = activeNet == network,
                            onClick = { choose(shownFilter, if (activeNet == network) null else network) },
                            onOrder = { nav.open(eu.threedns.meshup.ui.nav.ChatListOrder) },
                            onHide = {
                                chipScope.launch { listsSource.setFilterHidden(key, true) }
                                onChipHidden(name, true) { chipScope.launch { listsSource.setFilterHidden(key, false) } }
                            },
                            icon = Icons.Outlined.Hub,
                        )
                    } else {
                        listsById[key]?.let { l ->
                            ChatListChip(
                                l,
                                selected = activeList == l.id,
                                onClick = { chooseList(if (activeList == l.id) null else l.id) },
                                onEdit = { nav.open(eu.threedns.meshup.ui.nav.ChatListEdit(l.id)) },
                                onDelete = { deleteList = l },
                                onOrder = { nav.open(eu.threedns.meshup.ui.nav.ChatListOrder) },
                            )
                        }
                    }
                }
                // „+“: „Neue Liste erstellen“.
                item(key = "new-list") { NewChatListChip { nav.open(eu.threedns.meshup.ui.nav.ChatListEdit()) } }
            }
        }
        if (query.isBlank()) item(key = "update") { eu.threedns.meshup.ui.update.UpdateBanner() }
        // Einmal fragen, ob die Telefonnummer verknüpft werden soll (nur mit SIM-Karte).
        if (query.isBlank()) item(key = "discovery") { eu.threedns.meshup.ui.discovery.DiscoveryCard() }
        // Einmal fragen, ob ohne ntfy über Google (FCM) geweckt werden darf (nur mit Play-Diensten).
        if (query.isBlank()) item(key = "fcm") { eu.threedns.meshup.ui.push.FcmCard() }
        // „Gesperrte Chats“: oben, solange nicht ausgeblendet – sonst nur, wenn der Geheimcode in der Suche steht (öffnet ohne
        // weitere Nachfrage, der Code gilt als Ausweis).
        if (codeHit) {
            item(key = "locked-code") {
                eu.threedns.meshup.ui.chatlock.LockedChatsEntry(lockedRows.count { it.conversation.unreadCount > 0 }) {
                    container.appLock.unlockChats()
                    query = ""
                    focusManager.clearFocus()
                    nav.open(eu.threedns.meshup.ui.nav.LockedChats)
                }
            }
        } else if (query.isBlank() && lockedRows.isNotEmpty() && !lockState.hidden && activeNet == null && activeList == null && shownFilter == ChatFilter.ALL) {
            item(key = "locked") {
                eu.threedns.meshup.ui.chatlock.LockedChatsEntry(lockedRows.count { it.conversation.unreadCount > 0 }) {
                    lockActions.unlock { nav.open(eu.threedns.meshup.ui.nav.LockedChats) }
                }
            }
        }
        if (query.isBlank() && archivedRows.isNotEmpty() && activeNet == null && activeList == null && shownFilter == ChatFilter.ALL) {
            item(key = "archived") {
                ArchivedEntry(archivedRows.size, archivedRows.count { it.conversation.unreadCount > 0 }) {
                    nav.open(eu.threedns.meshup.ui.nav.ArchivedChats)
                }
            }
        }
        if (chats.size == lockedRows.size && !chatsLoaded) {
            // Noch am Laden: Ladeindikator statt „Noch keine Chats“, das sonst kurz aufblitzt.
            item(key = "loading") { eu.threedns.meshup.ui.components.LoadingPlaceholder() }
        } else if (chats.size == lockedRows.size) {
            item(key = "empty") { EmptyChats { nav.open(AddContact(scan = true)) } }
        } else if (activeList != null && query.isBlank() && visible.isEmpty()) {
            // Gewählte Liste ohne Chats: gleich zum Hinzufügen.
            item(key = "list-empty") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.chatlists_empty), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    androidx.compose.material3.FilledTonalButton(onClick = { nav.open(eu.threedns.meshup.ui.nav.ChatListEdit(activeList)) }) {
                        Text(stringResource(R.string.chatlists_add_chats))
                    }
                }
            }
        }
        items(visible, key = { it.conversation.id }) { row ->
            val typingRes = typingText(row, typing, netTyping)
            val id = row.conversation.id
            val unread = row.conversation.unreadCount > 0
            // Wischen: nach rechts gelesen/ungelesen (Broadcast-Listen nur gelesen), nach links archivieren bzw. zurückholen.
            SwipeChatRow(
                unread = unread,
                archived = row.conversation.archived,
                enabled = selection.isEmpty(),
                canToggleRead = unread || row.conversation.type != ConversationType.BROADCAST,
                onToggleRead = { if (unread) vm.markRead(setOf(id)) else vm.markUnread(setOf(id)) },
                onArchive = { onArchive(setOf(id), !row.conversation.archived) },
            ) {
                ChatRow(
                    row = row,
                    // Ring wie bei Instagram, solange der Kontakt Status hat; Tippen aufs Bild öffnet sie.
                    storyRing = row.conversation.peerKey?.let { storyRings[it] },
                    onStory = { row.conversation.peerKey?.let { nav.open(StoryViewer(it)) } },
                    // Grüner Punkt = App gerade geöffnet (sofern geteilt), nicht bloß „in Reichweite“; bei Netz-Einzelchats der
                    // Online-Status laut Bridge, mit denselben Regeln wie im Chat (NetPresenceRules).
                    online = eu.threedns.meshup.ui.components.PresenceText.isOnline(row.conversation.peerKey, presence, settings) ||
                        eu.threedns.meshup.networks.NetPresenceRules.isOnline(row.conversation.peerKey?.let { netPresence[it] }, settings),
                    typing = typingRes?.let { stringResource(it) },
                    recording = typingRes == R.string.home_recording || typingRes == R.string.home_someone_recording,
                    network = row.conversation.network?.takeIf { row.conversation.type == ConversationType.NETWORK }?.let { n -> networkNames[n] ?: n.replaceFirstChar { it.titlecase() } },
                    voiceHeard = row.conversation.lastMessageId in voiceHeard,
                    selected = id in selection,
                    selecting = selection.isNotEmpty(),
                    today = today,
                    onClick = { if (selection.isNotEmpty()) onToggleSelect(id) else nav.open(Chat(id)) },
                    onLongClick = { onToggleSelect(id) },
                    onPeek = { peek = row },
                )
            }
        }
        if (query.isNotBlank() && hits.isNotEmpty()) {
            item(key = "hits-title") {
                Text(
                    stringResource(R.string.home_search_messages),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                )
            }
            items(hits, key = { "hit-" + it.id }) { hit -> SearchHitRow(hit, query, today) { nav.open(Chat(hit.conversationId, jumpTo = hit.id)) } }
        }
        if (chats.size > lockedRows.size) {
            item(key = "footer") {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Lock, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(4.dp))
                    // Mit Netz-Chats ehrlich: Die laufen nur bis zur eigenen Bridge verschlüsselt (Plan „MeshUp-Bridges“ §7.5).
                    Text(
                        stringResource(if (chats.any { it.conversation.type == ConversationType.NETWORK && !it.conversation.locked }) R.string.net_home_footer else R.string.home_footer_encrypted),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
    peek?.let { row ->
        ChatPeekDialog(row, onOpen = { peek = null; nav.open(Chat(row.conversation.id)) }, onDismiss = { peek = null })
    }
    deleteList?.let { l -> DeleteChatListDialog(l, onDismiss = { deleteList = null }) }
}

/** Text-Ressource für „schreibt“ bzw. „nimmt Sprachnachricht auf“ in der Chatliste (ohne „…“ – davor hüpfen die Punkte) oder null. */
@StringRes
private fun typingText(row: ChatListRow, typing: Map<String, TypingState>, netTyping: Map<String, eu.threedns.meshup.networks.Networks.Typing>): Int? {
    val c = row.conversation
    if (c.type == ConversationType.NETWORK) {
        val t = netTyping[c.id] ?: return null
        val group = c.peerKey == null
        return when {
            t.recording -> if (group) R.string.home_someone_recording else R.string.home_recording
            else -> if (group) R.string.home_someone_typing else R.string.home_typing
        }
    }
    return if (c.type == ConversationType.DIRECT) {
        typing[c.peerKey]?.takeIf { it.groupId == null }?.let { if (it.recording) R.string.home_recording else R.string.home_typing }
    } else {
        val inGroup = typing.values.filter { it.groupId == c.id }
        when {
            inGroup.any { it.recording } -> R.string.home_someone_recording
            inGroup.isNotEmpty() -> R.string.home_someone_typing
            else -> null
        }
    }
}

fun ChatListRow.title(): String = when (conversation.type) {
    ConversationType.GROUP -> conversation.title ?: Strings.get(R.string.home_group)
    // Netz-Chat: Name laut Bridge (Einzelchat: Kontakt, Gruppe: Gruppenname).
    // Einzelchat ohne Namen der Bridge (etwa Discord): der Name des Kontakts im Netz (peerName aus ext_contacts).
    ConversationType.NETWORK -> conversation.title?.takeIf { it.isNotBlank() }
        ?: peerName?.takeIf { it.isNotBlank() && conversation.peerKey != null }
        ?: Strings.get(if (conversation.peerKey == null) R.string.home_group else R.string.net_unknown_contact)
    ConversationType.BROADCAST -> eu.threedns.meshup.data.Broadcasts.title(conversation.title, memberCount)
    else -> peerAlias?.takeIf { it.isNotBlank() } ?: peerName?.takeIf { it.isNotBlank() }
        ?: ChatRepository.fallbackName(conversation.peerKey ?: "")
}

/** Suchfeld als Pille oben in einer Liste (Chats, Communitys); [hint] = Platzhalter. */
@Composable
internal fun SearchPill(query: String, onFocus: (Boolean) -> Unit, hint: String = stringResource(R.string.home_search_hint), onChange: (String) -> Unit) {
    Row(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .height(44.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(50))
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(
                value = query,
                onValueChange = onChange,
                singleLine = true,
                textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                // Enter bzw. die Lupe der Bildschirmtastatur schließt die Tastatur.
                keyboardOptions = eu.threedns.meshup.ui.chat.SearchKeyboardOptions,
                keyboardActions = eu.threedns.meshup.ui.chat.rememberSearchKeyboardActions(),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { onFocus(it.isFocused) },
            )
        }
        if (query.isNotEmpty()) {
            Icon(
                Icons.Filled.Close,
                stringResource(R.string.home_clear),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.combinedClickable(onClick = { onChange("") }),
            )
        }
    }
}

@Composable
internal fun ChatRow(
    row: ChatListRow,
    storyRing: List<Boolean>?,
    onStory: () -> Unit,
    online: Boolean,
    typing: String?,
    /** Das Gegenüber nimmt auf (statt zu tippen): pulsierendes Mikro vor den Punkten. */
    recording: Boolean = false,
    /** Netz-Chat über eine Bridge: Name des Netzes für die Plakette „über …“; sonst null. */
    network: String? = null,
    /** Letzte Nachricht ist eine eigene Sprachnachricht, die alle abgespielt haben – das Mikrofon davor blau. */
    voiceHeard: Boolean = false,
    selected: Boolean,
    /** Heutiger Tag (rememberToday) – die Zeit rechts formatiert sich nur neu, wenn er oder sie sich ändert. */
    today: Long,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    /** Auswahl läuft: Antippen des Profilbilds wählt aus wie die Zeile. */
    selecting: Boolean = false,
    /** Langes Drücken aufs Profilbild: Vorschau des Chats (ChatPeekDialog); null = keine. */
    onPeek: (() -> Unit)? = null,
) {
    val c = row.conversation
    val colors = MeshTheme.chat
    val unread = c.unreadCount > 0
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (selected) colors.selection else MaterialTheme.colorScheme.surface)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val group = c.type == ConversationType.GROUP || (network != null && c.peerKey == null)
        val ringed = storyRing != null && !group && c.type != ConversationType.BROADCAST
        Box {
            // Profilbild: Antippen öffnet den Status (mit Ring) bzw. den Chat, langes Drücken die Vorschau. Nur das Bild ist rund
            // zugeschnitten – die Plaketten an seinen Ecken (Haken, Online-Punkt, Netz) bleiben ganz.
            Box(
                if (onPeek != null) {
                    Modifier
                        .clip(CircleShape)
                        .combinedClickable(onClick = { if (ringed && !selecting) onStory() else onClick() }, onLongClick = onPeek)
                } else {
                    Modifier
                },
            ) {
                if (c.type == ConversationType.BROADCAST) {
                    Avatar(null, AvatarList, icon = Icons.Filled.Campaign)
                } else if (ringed) {
                    StoryRingAvatar(row.peerAvatar, row.title(), c.id, storyRing.orEmpty(), AvatarList, onClick = onStory.takeIf { !selected && onPeek == null })
                } else {
                    Avatar(if (group) row.groupAvatar() else row.peerAvatar, AvatarList, group = group, name = row.title(), colorKey = c.id)
                }
            }
            if (selected) {
                Icon(
                    Icons.Filled.CheckCircle,
                    null,
                    tint = colors.online,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(20.dp)
                        .background(MaterialTheme.colorScheme.surface, CircleShape),
                )
            } else if (online) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(14.dp)
                        .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape)
                        .background(colors.online, CircleShape),
                )
            }
            // Netz-Chat: kleines Netz-Symbol statt der Plakette „über …“ neben dem Namen.
            if (network != null) NetAvatarBadge(network, Modifier.align(Alignment.BottomStart))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        row.title(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                val time = c.lastActivity.takeIf { row.lastKind != null } ?: 0
                Text(
                    remember(time, today) { Format.listTime(time, today) },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (unread) colors.unreadBadge else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    if (typing != null) {
                        if (recording) eu.threedns.meshup.ui.components.RecordingMic(Modifier.padding(end = 4.dp))
                        TypingDots(colors.unreadBadge)
                        Text(typing, color = colors.unreadBadge, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                    } else {
                        Preview(row, voiceHeard)
                    }
                }
                if (c.muted) Icon(Icons.AutoMirrored.Filled.VolumeOff, stringResource(R.string.home_muted), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                if (c.pinned) Icon(Icons.Filled.PushPin, stringResource(R.string.home_pinned), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                // Ungelesene Erwähnung (persönlich oder „@alle“): rundes „@“ vor der Zahl wie bei WhatsApp.
                if (row.unreadMention) {
                    val mentioned = stringResource(R.string.home_mentioned)
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier
                            .size(22.dp)
                            .background(colors.unreadBadge, CircleShape)
                            .semantics { contentDescription = mentioned },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("@", color = colors.onUnreadBadge, fontSize = 13.sp, fontWeight = FontWeight.Bold)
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
                        Text(
                            if (c.unreadCount > 99) "99+" else "${c.unreadCount}",
                            color = colors.onUnreadBadge,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}

/** Vorschau der letzten Nachricht wie in der Chatliste – auch für den Reiter „Communitys“ (ui.communities). */
@Composable
internal fun ChatListPreview(row: ChatListRow, voiceHeard: Boolean = false) = Preview(row, voiceHeard)

@Composable
private fun Preview(row: ChatListRow, voiceHeard: Boolean) {
    val variant = MaterialTheme.colorScheme.onSurfaceVariant
    val style = MaterialTheme.typography.bodyMedium
    if (row.lastKind == null) {
        Text(
            row.conversation.draft?.let { stringResource(R.string.home_draft, it) } ?: "",
            color = variant,
            style = style,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        return
    }
    if (row.lastOutgoing == true && row.lastKind != MessageKind.SYSTEM && row.lastKind != MessageKind.CALL && row.lastDeleted != true) {
        StatusTicks(row.lastStatus ?: 0, size = 17.dp)
        Spacer(Modifier.width(3.dp))
    }
    val isGroup = row.conversation.type == ConversationType.GROUP || (row.conversation.type == ConversationType.NETWORK && row.conversation.peerKey == null)
    if (isGroup && row.lastOutgoing == false && row.lastKind != MessageKind.SYSTEM && row.lastSenderName != null) {
        Text("${row.lastSenderName}: ", color = variant, style = style, maxLines = 1)
    }
    // „Einmal ansehen“: Eins-Symbol und nur die Art – nie Bildunterschrift oder Dateiname.
    if (row.lastViewOnce == true && row.lastDeleted != true) {
        val kind = when (row.lastKind) {
            MessageKind.VOICE -> eu.threedns.meshup.data.ViewOnce.Kind.VOICE
            MessageKind.FILE -> eu.threedns.meshup.data.ViewOnce.Kind.VIDEO
            else -> eu.threedns.meshup.data.ViewOnce.Kind.PHOTO
        }
        eu.threedns.meshup.ui.chat.ViewOnceIcon(opened = false, size = 16.dp, tint = variant)
        Spacer(Modifier.width(4.dp))
        Text(eu.threedns.meshup.ui.chat.viewOnceLabel(kind), color = variant, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
        return
    }
    // Dateien: Video, Musik („Titel – Interpret“, sobald die Datei da ist), als Karte erkannte .vcf/.ics (Name bzw.
    // Titel) oder Datei – mit passendem Symbol davor.
    val file = if (row.lastKind == MessageKind.FILE && row.lastDeleted != true) {
        eu.threedns.meshup.ui.chat.rememberFilePreview(
            row.lastText, row.lastFileId, row.lastFileName, row.lastFileMime, row.lastFileSize ?: 0, row.lastFileReady == true,
            videoNote = row.lastVideoNote == true,
        )
    } else {
        null
    }
    val icon = when {
        row.lastDeleted == true -> null
        row.lastSticker != null -> eu.threedns.meshup.ui.chat.StickerIcon
        row.lastKind == MessageKind.IMAGE -> Icons.Filled.Photo
        row.lastKind == MessageKind.VOICE && row.lastRadio == true -> Icons.Outlined.SettingsInputAntenna
        row.lastKind == MessageKind.VOICE -> Icons.Filled.Mic
        row.lastKind == MessageKind.CALL -> Icons.Outlined.Call
        file != null -> file.type.icon
        row.lastKind == MessageKind.LOCATION -> Icons.Filled.LocationOn
        row.lastKind == MessageKind.POLL -> Icons.Filled.Poll
        row.lastKind == MessageKind.LOCATION_REQUEST -> Icons.Outlined.ShareLocation
        row.lastKind == MessageKind.CONTACT -> Icons.Filled.Person
        row.lastKind == MessageKind.EVENT -> Icons.Filled.Event
        row.lastKind == MessageKind.STORY -> Icons.Outlined.DonutLarge
        row.lastKind == MessageKind.STICKER_PACK -> eu.threedns.meshup.ui.chat.StickerIcon
        else -> null
    }
    if (icon != null) {
        // Eigene Sprachnachricht: grau, bis alle sie abgespielt haben, dann blau wie an der Blase.
        val heard = voiceHeard && row.lastKind == MessageKind.VOICE && row.lastDeleted != true
        Icon(icon, null, Modifier.size(17.dp), tint = if (heard) eu.threedns.meshup.ui.chat.voiceHeardColor() else variant)
        Spacer(Modifier.width(3.dp))
    }
    val text = when {
        row.lastDeleted == true -> stringResource(if (row.lastOutgoing == true) R.string.home_you_deleted_message else R.string.home_message_deleted)
        // Sticker: „😀 Sticker“ (das Symbol steht davor).
        row.lastSticker != null -> eu.threedns.meshup.data.Stickers.label(eu.threedns.meshup.data.Stickers.decode(row.lastSticker), stringResource(R.string.sticker_label))
        row.lastKind == MessageKind.IMAGE -> row.lastText ?: stringResource(R.string.home_photo)
        row.lastKind == MessageKind.VOICE && row.lastRadio == true -> stringResource(R.string.radio_badge)
        row.lastKind == MessageKind.VOICE -> stringResource(R.string.home_voice_message)
        file != null -> file.text
        row.lastKind == MessageKind.LOCATION -> stringResource(R.string.home_location)
        // Bitte um den Live-Standort: ohne das 📍 (das Symbol steht davor) und ohne den Hinweis für ältere Versionen.
        row.lastKind == MessageKind.LOCATION_REQUEST ->
            stringResource(if (row.lastOutgoing == true) R.string.locreq_preview_out else R.string.locreq_preview_in)
                .removePrefix("📍 ").replaceFirstChar { it.titlecase() }
        // Kontakte und Termine: Name bzw. „Max und 2 weitere“, Titel.
        row.lastKind == MessageKind.CONTACT || row.lastKind == MessageKind.EVENT ->
            eu.threedns.meshup.cards.Cards.label(row.lastKind, row.lastText, eu.threedns.meshup.ui.chat.rememberTexts()).orEmpty()
        // Geteilter Feed-Beitrag: nicht der lange Link, sondern was es ist.
        row.lastText?.trim()?.let { eu.threedns.meshup.data.Feeds.parseShareUrl(it) } != null -> stringResource(R.string.feed_shared_label)
        else -> row.lastText ?: ""
    }
    // Text und Bildunterschriften wie bei WhatsApp formatiert (ohne Markierungen).
    val format = row.lastDeleted != true && eu.threedns.meshup.ui.chat.formatsText(row.lastKind)
    Text(eu.threedns.meshup.ui.chat.previewText(text, format), color = variant, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun EmptyChats(onAdd: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(32.dp))
        Text(stringResource(R.string.home_no_chats), style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.home_no_chats_text),
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = onAdd,
            colors = ButtonDefaults.buttonColors(containerColor = MeshTheme.chat.fab, contentColor = MeshTheme.chat.onFab),
        ) { Text(stringResource(R.string.home_add_contact)) }
    }
}

/** Treffer der Nachrichtensuche: Chat, Ausschnitt mit Hervorhebung, Datum (auch im Reiter Communitys). */
@Composable
internal fun SearchHitRow(hit: SearchHit, query: String, today: Long, onClick: () -> Unit) {
    val title = when {
        hit.type == ConversationType.GROUP -> hit.title ?: stringResource(R.string.home_group)
        hit.type == ConversationType.BROADCAST -> eu.threedns.meshup.data.Broadcasts.title(hit.title, hit.memberCount)
        hit.type == ConversationType.NETWORK -> hit.title ?: stringResource(R.string.net_unknown_contact)
        else -> hit.peerAlias?.takeIf { it.isNotBlank() } ?: hit.peerName?.takeIf { it.isNotBlank() } ?: ChatRepository.fallbackName(hit.conversationId)
    }
    // Text und Bildunterschriften formatiert wie in der Blase; gesucht wird im angezeigten Text (auch ohne Markierungen).
    val shown = eu.threedns.meshup.ui.chat.previewText(
        eu.threedns.meshup.cards.Cards.searchText(hit.kind, hit.text).orEmpty(),
        eu.threedns.meshup.ui.chat.formatsText(hit.kind),
    )
    val q = query.trim()
    val at = eu.threedns.meshup.util.TextFormat.find(shown.text, q)?.start ?: -1
    // Ausschnitt rund um den Treffer, damit er auch in langen Nachrichten sichtbar ist.
    val snippet = if (at > 40) AnnotatedString("…") + shown.subSequence(at - 30, shown.length) else shown
    // „Du: …“ — der Ausschnitt steht am Ende, die Länge des Präfixes hängt von der Sprache ab.
    val line = if (hit.outgoing) stringResource(R.string.home_search_you, snippet.text) else snippet.text
    val highlighted = buildAnnotatedString {
        val base = line.length - snippet.length
        append(line.substring(0, base))
        append(snippet)
        var found = eu.threedns.meshup.util.TextFormat.find(snippet.text, q)
        while (found != null) {
            addStyle(SpanStyle(color = MeshTheme.chat.unreadBadge, fontWeight = FontWeight.SemiBold), base + found.start, base + found.end)
            found = eu.threedns.meshup.util.TextFormat.find(snippet.text, q, found.end)
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(highlighted, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Text(remember(hit.timestamp, today) { Format.listTime(hit.timestamp, today) }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
