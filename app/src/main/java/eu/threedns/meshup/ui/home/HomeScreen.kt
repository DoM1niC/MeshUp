package eu.threedns.meshup.ui.home

import eu.threedns.meshup.ui.nav.TextStory
import eu.threedns.meshup.ui.nav.StoryPrivacySettings
import eu.threedns.meshup.ui.stories.rememberStoryPicker
import eu.threedns.meshup.ui.stories.StoryAddSheet
import eu.threedns.meshup.ui.stories.UpdatesTab
import eu.threedns.meshup.ui.stories.StoriesViewModel
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.DonutLarge
import androidx.compose.material.icons.outlined.DonutLarge
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.AddIcCall
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Sos
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.PersonAddAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.FloatingActionButtonMenuItem
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.nav.AddContact
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.NewChat
import eu.threedns.meshup.ui.nav.SelectMembers
import eu.threedns.meshup.ui.nav.Settings
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.launch
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.nav.LinkedDevices
import eu.threedns.meshup.ui.nav.LocationView
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Anfragen von außen an die Startseite – aus der Dienst-Benachrichtigung: „In der Nähe“ mit dem Erklärblatt. */
internal object HomeRequests {
    val relayInfo = kotlinx.coroutines.flow.MutableStateFlow(false)

    /** Benachrichtigung einer Einladung zu einer Community: zum Reiter „Communitys“. */
    val communities = kotlinx.coroutines.flow.MutableStateFlow(false)
}

private enum class Tab(@StringRes val label: Int, val icon: ImageVector, val selectedIcon: ImageVector) {
    CHATS(R.string.home_tab_chats, Icons.AutoMirrored.Outlined.Chat, Icons.AutoMirrored.Filled.Chat),
    UPDATES(R.string.story_tab, Icons.Outlined.DonutLarge, Icons.Filled.DonutLarge),
    // Communitys (ui.communities): zuerst die der Netze über die Bridge, später auch eigene von MeshUp.
    COMMUNITIES(R.string.home_tab_communities, Icons.Outlined.Groups, Icons.Filled.Groups),
    CALLS(R.string.home_tab_calls, Icons.Outlined.Call, Icons.Filled.Call),
    NEARBY(R.string.home_tab_nearby, Icons.Outlined.Hub, Icons.Filled.Hub),
}

@Composable
fun HomeScreen() {
    val container = LocalContainer.current
    val sosEnabled by remember { container.settings.settings.map { it.sosEnabled }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(remember { container.settings.settings.value.sosEnabled })
    val nav = LocalNavigator.current
    val vm: HomeViewModel = viewModel { HomeViewModel(container) }
    val chats by vm.chats.collectAsStateWithLifecycle()
    val peers by vm.peers.collectAsStateWithLifecycle()
    val unread by vm.unreadChats.collectAsStateWithLifecycle()
    val storiesVm: StoriesViewModel = viewModel { StoriesViewModel(container) }
    val storySections by storiesVm.sections.collectAsStateWithLifecycle()
    val communitiesVm: eu.threedns.meshup.ui.communities.CommunitiesViewModel = viewModel { eu.threedns.meshup.ui.communities.CommunitiesViewModel(container) }
    val invitesShown by communitiesVm.invites.collectAsStateWithLifecycle()
    val openInvites = invitesShown.count { it.state == eu.threedns.meshup.data.db.CommunityInviteState.OPEN }
    val liveLocations by vm.liveLocations.collectAsStateWithLifecycle()
    // Das eigene Profilbild steht im Status, im Menü und in Chats: gleich in den Speicher, dann ist es dort sofort da.
    val ownAvatar by remember { container.settings.profile.map { it.avatarPath }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(remember { container.settings.profile.value.avatarPath })
    LaunchedEffect(ownAvatar) { ownAvatar?.let { eu.threedns.meshup.ui.components.AvatarImages.load(it, OWN_AVATAR_PX) } }
    var storySheet by remember { mutableStateOf(false) }
    // Feed (ui.feed): zweiter Bereich im Reiter „Aktuelles“ neben dem Status – 0 = Status, 1 = Feed.
    val feedVm: eu.threedns.meshup.ui.feed.FeedViewModel = viewModel { eu.threedns.meshup.ui.feed.FeedViewModel(container) }
    val feedNew by feedVm.newPosts.collectAsStateWithLifecycle()
    var updatesSection by rememberSaveable { mutableStateOf(0) }
    var tab by rememberSaveable { mutableStateOf(Tab.CHATS) }
    val tabStates = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    var relaySheet by rememberSaveable { mutableStateOf(false) }
    val relayRequest by HomeRequests.relayInfo.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(relayRequest) {
        if (relayRequest) {
            HomeRequests.relayInfo.value = false
            tab = Tab.NEARBY
            relaySheet = true
        }
    }
    val communitiesRequest by HomeRequests.communities.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(communitiesRequest) {
        if (communitiesRequest) {
            HomeRequests.communities.value = false
            tab = Tab.COMMUNITIES
        }
    }
    var selection by remember { mutableStateOf(setOf<String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    // „Zu Liste hinzufügen“ (eigene Listen, ChatListsUi): die gewählten Chats, solange das Blatt offen ist.
    var addToList by remember { mutableStateOf<Set<String>?>(null) }
    // Anrufliste: gewählte Zeilen (ID ihres ersten Anrufs, CallsTab) und „Anrufliste löschen?“.
    val calls by vm.calls.collectAsStateWithLifecycle()
    var callSelection by remember { mutableStateOf(setOf<String>()) }
    var confirmClearCalls by remember { mutableStateOf(false) }
    val lockActions = eu.threedns.meshup.ui.chatlock.rememberChatLockActions()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val colors = MeshTheme.chat

    // Das FAB-Menü der Chatliste.
    var fabMenu by rememberSaveable { mutableStateOf(false) }
    // Archivieren bzw. zurückholen mit „Rückgängig“ (Chatliste: Wischen und Auswahl-Leiste).
    fun archive(ids: Set<String>, archived: Boolean) {
        vm.setArchived(ids, archived)
        scope.launch {
            val result = snackbar.showSnackbar(
                eu.threedns.meshup.util.Strings.plural(if (archived) R.plurals.home_archived_done else R.plurals.home_unarchived_done, ids.size, ids.size),
                actionLabel = eu.threedns.meshup.util.Strings.get(R.string.home_undo),
                // Mit Aktion bliebe sie sonst stehen, bis man sie wegtippt – und deckte die Auswahl-Leiste zu.
                duration = androidx.compose.material3.SnackbarDuration.Short,
            )
            if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) vm.setArchived(ids, !archived)
        }
    }

    BackHandler(enabled = fabMenu) { fabMenu = false }
    BackHandler(enabled = selection.isNotEmpty()) { selection = emptySet() }
    BackHandler(enabled = callSelection.isNotEmpty()) { callSelection = emptySet() }
    BackHandler(enabled = selection.isEmpty() && callSelection.isEmpty() && tab != Tab.CHATS) { tab = Tab.CHATS }

    Scaffold(
        topBar = {
            if (selection.isNotEmpty()) {
                // Auswahl: oben nur Zahl und Schließen, die Aktionen schweben unten (ChatSelectionToolbar). Gleich hoch wie sonst –
                // die Liste springt beim Auswählen nicht.
                TopAppBar(
                    title = { Text("${selection.size}") },
                    navigationIcon = {
                        IconButton(onClick = { selection = emptySet() }) {
                            Icon(Icons.Filled.Close, stringResource(R.string.home_cancel))
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                )
            } else if (callSelection.isNotEmpty()) {
                TopAppBar(
                    title = { Text("${callSelection.size}") },
                    navigationIcon = {
                        IconButton(onClick = { callSelection = emptySet() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.home_cancel))
                        }
                    },
                    actions = {
                        // Wie bei WhatsApp ohne Rückfrage: nur die Anrufliste, die Hinweise in den Chats bleiben.
                        IconButton(onClick = {
                            val ids = callIdsOf(calls, callSelection)
                            vm.deleteCalls(ids)
                            callSelection = emptySet()
                            scope.launch { snackbar.showSnackbar(eu.threedns.meshup.util.Strings.plural(R.plurals.home_calls_deleted, ids.size, ids.size)) }
                        }) { Icon(Icons.Filled.Delete, stringResource(R.string.home_delete)) }
                    },
                )
            } else {
                var menu by remember { mutableStateOf(false) }
                // Titel in einer Zeile mit den Symbolen (wie bisher). Die Leiste bleibt beim Scrollen in der Farbe der Liste und der
                // Filter darunter – eingefärbt (surfaceContainer) stand sie grau über allem.
                TopAppBar(
                    title = {
                        Text(
                            if (tab == Tab.CHATS) "MeshUp" else stringResource(tab.label),
                            fontWeight = if (tab == Tab.CHATS) FontWeight.Bold else FontWeight.Normal,
                            fontSize = 26.sp,
                            color = if (tab == Tab.CHATS) colors.title else MaterialTheme.colorScheme.onSurface,
                        )
                    },
                    actions = {
                        // Notruf griffbereit, wenn eingeschaltet: öffnet den Auslöser (dort 3 Sekunden halten).
                        if (sosEnabled) {
                            IconButton(onClick = { nav.open(eu.threedns.meshup.ui.nav.Sos) }) {
                                Icon(Icons.Filled.Sos, stringResource(R.string.sos_open), tint = eu.threedns.meshup.ui.sos.SosRed)
                            }
                        }
                        IconButton(onClick = { nav.open(AddContact(scan = true)) }) {
                            Icon(Icons.Filled.QrCodeScanner, stringResource(R.string.home_scan_qr))
                        }
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.home_menu)) }
                            MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.home_new_group)) }, onClick = { menu = false; nav.open(SelectMembers()) })
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.bc_new)) },
                                    onClick = { menu = false; nav.open(eu.threedns.meshup.ui.nav.NewBroadcast()) },
                                )
                                DropdownMenuItem(text = { Text(stringResource(R.string.home_add_contact)) }, onClick = { menu = false; nav.open(AddContact(scan = true)) })
                                DropdownMenuItem(text = { Text(stringResource(R.string.home_my_qr_code)) }, onClick = { menu = false; nav.open(AddContact(scan = false)) })
                                DropdownMenuItem(text = { Text(stringResource(R.string.home_linked_devices)) }, onClick = { menu = false; nav.open(LinkedDevices()) })
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.star_title)) },
                                    onClick = { menu = false; nav.open(eu.threedns.meshup.ui.nav.Starred()) },
                                )
                                // Alle Filter-Chips über der Chatliste ordnen und eingebaute aus- bzw. einblenden (wie bei WhatsApp).
                                if (tab == Tab.CHATS) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.chatlists_order)) },
                                        onClick = { menu = false; nav.open(eu.threedns.meshup.ui.nav.ChatListOrder) },
                                    )
                                }
                                // Nur, solange jemand (auch ich) einen Live-Standort teilt: die Karte mit allen.
                                val now = System.currentTimeMillis()
                                val sharing = liveLocations.filter { it.message.liveUntil > now }
                                    .map { if (it.message.outgoing) "" else it.message.senderKey }
                                    .distinct().size
                                if (sharing > 0) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.home_live_locations)) },
                                        onClick = { menu = false; nav.open(LocationView()) },
                                        trailingIcon = { Text("$sharing", color = MaterialTheme.colorScheme.onSurfaceVariant) },
                                    )
                                }
                                if (tab == Tab.UPDATES && updatesSection == 0) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.story_privacy)) }, onClick = { menu = false; nav.open(StoryPrivacySettings) })
                                }
                                if (tab == Tab.UPDATES && updatesSection == 1) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.feed_people)) }, onClick = { menu = false; nav.open(eu.threedns.meshup.ui.nav.FeedPeople) })
                                    DropdownMenuItem(text = { Text(stringResource(R.string.feed_settings)) }, onClick = { menu = false; nav.open(eu.threedns.meshup.ui.nav.FeedSettings) })
                                }
                                if (tab == Tab.CALLS && calls.isNotEmpty()) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.home_clear_call_log)) }, onClick = { menu = false; confirmClearCalls = true })
                                }
                                DropdownMenuItem(text = { Text(stringResource(R.string.home_settings)) }, onClick = { menu = false; nav.open(Settings) })
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                )
            }
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
                Tab.entries.forEach { t ->
                    val badge = when (t) {
                        Tab.CHATS -> unread.takeIf { it > 0 }
                        Tab.NEARBY -> peers.size.takeIf { it > 0 }
                        // Offene Einladungen zu Communitys (data.CommunityInvites).
                        Tab.COMMUNITIES -> openInvites.takeIf { it > 0 }
                        Tab.UPDATES, Tab.CALLS -> null
                    }
                    // Neue Status: nur ein Punkt, wie bei WhatsApp – stummgeschaltete zählen nicht.
                    val dot = t == Tab.UPDATES && (storySections.hasNew || feedNew > 0)
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t; selection = emptySet(); callSelection = emptySet() },
                        icon = {
                            BadgedBox(badge = {
                                if (badge != null) Badge(containerColor = colors.unreadBadge, contentColor = colors.onUnreadBadge) { Text("$badge") }
                                if (dot) Badge(containerColor = colors.unreadBadge)
                            }) { Icon(if (tab == t) t.selectedIcon else t.icon, null) }
                        },
                        label = { Text(stringResource(t.label), fontWeight = if (tab == t) FontWeight.SemiBold else FontWeight.Normal) },
                        colors = NavigationBarItemDefaults.colors(
                            indicatorColor = MaterialTheme.colorScheme.secondaryContainer,
                            selectedIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ),
                    )
                }
            }
        },
        floatingActionButton = {
            if (selection.isEmpty() && tab == Tab.UPDATES && updatesSection == 1) {
                FloatingActionButton(onClick = { nav.open(eu.threedns.meshup.ui.nav.FeedCompose()) }, containerColor = colors.fab, contentColor = colors.onFab) {
                    Icon(Icons.Filled.Edit, stringResource(R.string.feed_new_post))
                }
            } else if (selection.isEmpty() && tab == Tab.UPDATES) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    SmallFloatingActionButton(
                        onClick = { nav.open(TextStory()) },
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ) { Icon(Icons.Filled.Edit, stringResource(R.string.story_new_text)) }
                    Spacer(Modifier.height(14.dp))
                    FloatingActionButton(onClick = { storySheet = true }, containerColor = colors.fab, contentColor = colors.onFab) {
                        Icon(Icons.Filled.CameraAlt, stringResource(R.string.story_new_media))
                    }
                }
            } else if (selection.isEmpty() && tab == Tab.CHATS) {
                // M3 Expressive: „+“ klappt zu einem Menü auf (Neuer Chat, Gruppe, Broadcast, Kontakt per QR).
                ChatsFabMenu(
                    expanded = fabMenu,
                    onExpanded = { fabMenu = it },
                    onNewChat = { fabMenu = false; nav.open(NewChat()) },
                    onNewGroup = { fabMenu = false; nav.open(SelectMembers()) },
                    onNewBroadcast = { fabMenu = false; nav.open(eu.threedns.meshup.ui.nav.NewBroadcast()) },
                    onAddContact = { fabMenu = false; nav.open(AddContact(scan = true)) },
                )
            } else if (selection.isEmpty() && tab == Tab.COMMUNITIES) {
                // „Neue Community“: MeshUp geht immer, dazu Netze, die es können (community.v1).
                FloatingActionButton(
                    onClick = { nav.open(eu.threedns.meshup.ui.nav.NewCommunity) },
                    containerColor = colors.fab,
                    contentColor = colors.onFab,
                ) { Icon(Icons.Outlined.GroupAdd, stringResource(R.string.community_new)) }
            } else if (selection.isEmpty() && callSelection.isEmpty()) {
                FloatingActionButton(
                    onClick = {
                        when (tab) {
                            Tab.CHATS, Tab.UPDATES, Tab.COMMUNITIES -> nav.open(NewChat())
                            Tab.NEARBY -> nav.open(AddContact(scan = true))
                            Tab.CALLS -> nav.open(NewChat(forCall = true))
                        }
                    },
                    containerColor = colors.fab,
                    contentColor = colors.onFab,
                ) {
                    Icon(
                        when (tab) {
                            Tab.CHATS, Tab.UPDATES, Tab.COMMUNITIES -> Icons.Outlined.AddComment
                            Tab.NEARBY -> Icons.Outlined.PersonAddAlt
                            Tab.CALLS -> Icons.Filled.AddIcCall
                        },
                        contentDescription = stringResource(
                            when (tab) {
                                Tab.CHATS, Tab.UPDATES, Tab.COMMUNITIES -> R.string.home_new_chat
                                Tab.NEARBY -> R.string.home_add_contact
                                Tab.CALLS -> R.string.home_new_call
                            },
                        ),
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        androidx.compose.foundation.layout.Column(
            Modifier
                .padding(padding)
                .fillMaxSize(),
        ) {
            // Laufende Notrufe anderer stehen über allem.
            eu.threedns.meshup.ui.sos.SosAlertsBanner()
            Box(Modifier.weight(1f).fillMaxSize()) {
                // Jeder Reiter behält seinen Zustand (Scrollstand, Suchtext …), auch wenn man zwischendurch woanders hin wechselt.
                tabStates.SaveableStateProvider(tab.name) {
                    when (tab) {
                        Tab.CHATS -> ChatsTab(
                            vm = vm,
                            selection = selection,
                            onToggleSelect = { id -> selection = if (id in selection) selection - id else selection + id },
                            onArchive = ::archive,
                            onChipHidden = { name, network, undo ->
                                scope.launch {
                                    val result = snackbar.showSnackbar(
                                        eu.threedns.meshup.util.Strings.get(if (network) R.string.chatlists_hidden_net_done else R.string.chatlists_hidden_done, name),
                                        actionLabel = eu.threedns.meshup.util.Strings.get(R.string.home_undo),
                                        duration = androidx.compose.material3.SnackbarDuration.Short,
                                    )
                                    if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) undo()
                                }
                            },
                        )
                        Tab.UPDATES -> Column(Modifier.fillMaxSize()) {
                            eu.threedns.meshup.ui.components.MeshSegmentedTabs(
                                listOf(
                                    stringResource(R.string.feed_section_status),
                                    if (feedNew > 0 && updatesSection != 1) stringResource(R.string.feed_section_feed_new, feedNew) else stringResource(R.string.feed_section_feed),
                                ),
                                updatesSection,
                                { updatesSection = it },
                            )
                            if (updatesSection == 0) UpdatesTab(vm = storiesVm, onAdd = { storySheet = true }) else eu.threedns.meshup.ui.feed.FeedTab(feedVm)
                        }
                        Tab.COMMUNITIES -> {
                            eu.threedns.meshup.ui.communities.CommunitiesTab(
                                vm = communitiesVm,
                                canCreate = true,
                                onNew = { nav.open(eu.threedns.meshup.ui.nav.NewCommunity) },
                                onMessage = { scope.launch { snackbar.showSnackbar(it) } },
                            )
                        }
                        Tab.NEARBY -> NearbyTab(vm = vm, onMessage = { scope.launch { snackbar.showSnackbar(it) } }, onRelayInfo = { relaySheet = true })
                        Tab.CALLS -> CallsTab(
                            vm = vm,
                            onMessage = { scope.launch { snackbar.showSnackbar(it) } },
                            selection = callSelection,
                            onToggleSelect = { id -> callSelection = if (id in callSelection) callSelection - id else callSelection + id },
                        )
                    }
                }
                // FAB-Menü offen: Schleier über der Liste, Antippen schließt es.
                androidx.compose.animation.AnimatedVisibility(visible = fabMenu, enter = fadeIn(), exit = fadeOut()) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.82f))
                            .clickable(interactionSource = null, indication = null) { fabMenu = false },
                    )
                }
                // Auswahl in der Chatliste: Aktionen als schwebende Leiste unten (M3 Expressive, wie im Chat).
                androidx.compose.animation.AnimatedVisibility(
                    visible = selection.isNotEmpty(),
                    enter = slideInVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) { it } + fadeIn(),
                    exit = slideOutVertically { it } + fadeOut(),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 16.dp),
                ) {
                    val selected = chats.filter { it.conversation.id in selection }
                    val allPinned = selected.isNotEmpty() && selected.all { it.conversation.pinned }
                    val allMuted = selected.isNotEmpty() && selected.all { it.conversation.muted }
                    // Wie bei WhatsApp: „Entfernen“ erst, wenn alle gewählten schon Favoriten sind.
                    val allFavorite = selected.isNotEmpty() && selected.all { it.conversation.favorite }
                    val allArchived = selected.isNotEmpty() && selected.all { it.conversation.archived }
                    ChatSelectionToolbar(
                        allPinned = allPinned,
                        allMuted = allMuted,
                        archived = allArchived,
                        onPin = { vm.setPinned(selection, !allPinned); selection = emptySet() },
                        onMute = { vm.setMuted(selection, !allMuted); selection = emptySet() },
                        onArchive = {
                            val ids = selection
                            selection = emptySet()
                            archive(ids, !allArchived)
                        },
                        onRead = { vm.markRead(selection); selection = emptySet() },
                        onDelete = { confirmDelete = true },
                        menu = { close ->
                            SelectionMenuItem(stringResource(if (allFavorite) R.string.home_remove_from_favorites else R.string.home_add_to_favorites)) {
                                close()
                                vm.setFavorite(selection, !allFavorite)
                                selection = emptySet()
                            }
                            SelectionMenuItem(stringResource(R.string.chatlists_add_to_list)) {
                                close()
                                addToList = selection
                            }
                            // Wie bei WhatsApp: „Chat sperren“ – erst nach Fingerabdruck bzw. PIN (data.ChatLocks).
                            SelectionMenuItem(pluralStringResource(R.plurals.chatlock_lock_chats, selection.size)) {
                                close()
                                val ids = selection
                                lockActions.lock(ids) {
                                    selection = emptySet()
                                    scope.launch { snackbar.showSnackbar(eu.threedns.meshup.util.Strings.plural(R.plurals.chatlock_locked_done, ids.size, ids.size)) }
                                }
                            }
                            // Wie bei WhatsApp (und im Menü der Chatliste am Computer): nur, wenn keiner der gewählten Chats schon
                            // Ungelesenes hat; Broadcast-Listen nie (dort kommt nichts herein).
                            if (selected.isNotEmpty() && selected.none { it.conversation.unreadCount > 0 || it.conversation.type == eu.threedns.meshup.data.db.ConversationType.BROADCAST }) {
                                SelectionMenuItem(stringResource(R.string.home_mark_unread)) {
                                    close()
                                    vm.markUnread(selection)
                                    selection = emptySet()
                                }
                            }
                        },
                    )
                }
            }
        }
    }

    val storyPicker = rememberStoryPicker(onError = { scope.launch { snackbar.showSnackbar(it) } })
    if (storySheet) StoryAddSheet(storyPicker, onDismiss = { storySheet = false })
    if (relaySheet) eu.threedns.meshup.ui.delivery.RelayInfoSheet(onDismiss = { relaySheet = false })
    // Bei jedem Öffnen: Update verfügbar? (bis „Später“ für 6 Stunden)
    eu.threedns.meshup.ui.update.UpdatePrompt()

    addToList?.let { ids -> AddToChatListSheet(ids, onDismiss = { addToList = null; selection = emptySet() }) }

    if (confirmClearCalls) {
        AlertDialog(
            onDismissRequest = { confirmClearCalls = false },
            title = { Text(stringResource(R.string.home_clear_call_log_title)) },
            text = { Text(stringResource(R.string.home_clear_call_log_text)) },
            confirmButton = {
                TextButton(onClick = {
                    vm.clearCallLog()
                    confirmClearCalls = false
                }) { Text(stringResource(R.string.home_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmClearCalls = false }) { Text(stringResource(R.string.home_cancel)) } },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(pluralStringResource(R.plurals.home_delete_chats_title, selection.size, selection.size)) },
            text = { Text(stringResource(R.string.home_delete_chats_text)) },
            confirmButton = {
                TextButton(onClick = {
                    vm.delete(selection)
                    selection = emptySet()
                    confirmDelete = false
                }) { Text(stringResource(R.string.home_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.home_cancel)) } },
        )
    }
}

/** Stufe, in der das eigene Profilbild vorab geladen wird (deckt die Größen im Status und in Listen ab, AvatarImages.bucket). */
private const val OWN_AVATAR_PX = 192

/** „+“ der Chatliste als M3-Expressive-Menü: klappt zu Neuer Chat, Neue Gruppe, Broadcast und Kontakt per QR auf. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ChatsFabMenu(
    expanded: Boolean,
    onExpanded: (Boolean) -> Unit,
    onNewChat: () -> Unit,
    onNewGroup: () -> Unit,
    onNewBroadcast: () -> Unit,
    onAddContact: () -> Unit,
) {
    val colors = MeshTheme.chat
    val open = MaterialTheme.colorScheme.primaryContainer
    val onOpen = MaterialTheme.colorScheme.onPrimaryContainer
    val menuLabel = stringResource(if (expanded) R.string.home_fab_close else R.string.home_fab_menu)
    androidx.compose.material3.FloatingActionButtonMenu(
        expanded = expanded,
        button = {
            androidx.compose.material3.ToggleFloatingActionButton(
                checked = expanded,
                onCheckedChange = onExpanded,
                containerColor = { p -> androidx.compose.ui.graphics.lerp(colors.fab, open, p) },
                modifier = Modifier.semantics { contentDescription = menuLabel },
            ) {
                val p = checkedProgress
                Icon(
                    if (p > 0.5f) Icons.Filled.Close else Icons.Outlined.AddComment,
                    null,
                    tint = androidx.compose.ui.graphics.lerp(colors.onFab, onOpen, p),
                    modifier = Modifier.graphicsLayer { rotationZ = p * 90f },
                )
            }
        },
    ) {
        FloatingActionButtonMenuItem(onClick = onNewChat, text = { Text(stringResource(R.string.home_new_chat)) }, icon = { Icon(Icons.Outlined.AddComment, null) })
        FloatingActionButtonMenuItem(onClick = onNewGroup, text = { Text(stringResource(R.string.home_new_group)) }, icon = { Icon(Icons.Outlined.GroupAdd, null) })
        FloatingActionButtonMenuItem(onClick = onNewBroadcast, text = { Text(stringResource(R.string.bc_new)) }, icon = { Icon(Icons.Filled.Campaign, null) })
        FloatingActionButtonMenuItem(onClick = onAddContact, text = { Text(stringResource(R.string.home_add_contact)) }, icon = { Icon(Icons.Filled.QrCodeScanner, null) })
    }
}
