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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.AddIcCall
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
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
}

private enum class Tab(@StringRes val label: Int, val icon: ImageVector, val selectedIcon: ImageVector) {
    CHATS(R.string.home_tab_chats, Icons.AutoMirrored.Outlined.Chat, Icons.AutoMirrored.Filled.Chat),
    UPDATES(R.string.story_tab, Icons.Outlined.DonutLarge, Icons.Filled.DonutLarge),
    CALLS(R.string.home_tab_calls, Icons.Outlined.Call, Icons.Filled.Call),
    NEARBY(R.string.home_tab_nearby, Icons.Outlined.Hub, Icons.Filled.Hub),
}

@Composable
fun HomeScreen() {
    val container = LocalContainer.current
    val sosEnabled by remember { container.settings.settings.map { it.sosEnabled }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(container.settings.settings.value.sosEnabled)
    val nav = LocalNavigator.current
    val vm: HomeViewModel = viewModel { HomeViewModel(container) }
    val chats by vm.chats.collectAsStateWithLifecycle()
    val peers by vm.peers.collectAsStateWithLifecycle()
    val unread by vm.unreadChats.collectAsStateWithLifecycle()
    val storiesVm: StoriesViewModel = viewModel { StoriesViewModel(container) }
    val storySections by storiesVm.sections.collectAsStateWithLifecycle()
    val liveLocations by vm.liveLocations.collectAsStateWithLifecycle()
    // Das eigene Profilbild steht im Status, im Menü und in Chats: gleich in den Speicher, dann ist es dort sofort da.
    val ownAvatar by remember { container.settings.profile.map { it.avatarPath }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(container.settings.profile.value.avatarPath)
    LaunchedEffect(ownAvatar) { ownAvatar?.let { eu.threedns.meshup.ui.components.AvatarImages.load(it, OWN_AVATAR_PX) } }
    var storySheet by remember { mutableStateOf(false) }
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
    var selection by remember { mutableStateOf(setOf<String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    // Anrufliste: gewählte Zeilen (ID ihres ersten Anrufs, CallsTab) und „Anrufliste löschen?“.
    val calls by vm.calls.collectAsStateWithLifecycle()
    var callSelection by remember { mutableStateOf(setOf<String>()) }
    var confirmClearCalls by remember { mutableStateOf(false) }
    val lockActions = eu.threedns.meshup.ui.chatlock.rememberChatLockActions()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val colors = MeshTheme.chat

    BackHandler(enabled = selection.isNotEmpty()) { selection = emptySet() }
    BackHandler(enabled = callSelection.isNotEmpty()) { callSelection = emptySet() }
    BackHandler(enabled = selection.isEmpty() && callSelection.isEmpty() && tab != Tab.CHATS) { tab = Tab.CHATS }

    Scaffold(
        topBar = {
            if (selection.isNotEmpty()) {
                val selected = chats.filter { it.conversation.id in selection }
                val allPinned = selected.all { it.conversation.pinned }
                val allMuted = selected.all { it.conversation.muted }
                // Wie bei WhatsApp: „Entfernen“ erst, wenn alle gewählten schon Favoriten sind.
                val allFavorite = selected.isNotEmpty() && selected.all { it.conversation.favorite }
                var more by remember { mutableStateOf(false) }
                TopAppBar(
                    title = { Text("${selection.size}") },
                    navigationIcon = {
                        IconButton(onClick = { selection = emptySet() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.home_cancel))
                        }
                    },
                    actions = {
                        IconButton(onClick = { vm.setPinned(selection, !allPinned); selection = emptySet() }) {
                            Icon(Icons.Filled.PushPin, stringResource(if (allPinned) R.string.home_unpin else R.string.home_pin))
                        }
                        IconButton(onClick = { vm.setMuted(selection, !allMuted); selection = emptySet() }) {
                            Icon(Icons.AutoMirrored.Filled.VolumeOff, stringResource(if (allMuted) R.string.home_unmute else R.string.home_mute))
                        }
                        IconButton(onClick = { vm.markRead(selection); selection = emptySet() }) {
                            Icon(Icons.Filled.DoneAll, stringResource(R.string.home_mark_read))
                        }
                        IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, stringResource(R.string.home_delete)) }
                        Box {
                            IconButton(onClick = { more = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.home_menu)) }
                            MeshDropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(if (allFavorite) R.string.home_remove_from_favorites else R.string.home_add_to_favorites)) },
                                    onClick = {
                                        more = false
                                        vm.setFavorite(selection, !allFavorite)
                                        selection = emptySet()
                                    },
                                )
                                // Wie bei WhatsApp: „Chat sperren“ – erst nach Fingerabdruck bzw. PIN (data.ChatLocks).
                                DropdownMenuItem(
                                    text = { Text(pluralStringResource(R.plurals.chatlock_lock_chats, selection.size)) },
                                    onClick = {
                                        more = false
                                        val ids = selection
                                        lockActions.lock(ids) {
                                            selection = emptySet()
                                            scope.launch { snackbar.showSnackbar(eu.threedns.meshup.util.Strings.plural(R.plurals.chatlock_locked_done, ids.size, ids.size)) }
                                        }
                                    },
                                )
                                // Wie bei WhatsApp (und im Menü der Chatliste am Computer): nur, wenn keiner der gewählten
                                // Chats schon Ungelesenes hat; Broadcast-Listen nie (dort kommt nichts herein).
                                if (selected.isNotEmpty() && selected.none { it.conversation.unreadCount > 0 || it.conversation.type == eu.threedns.meshup.data.db.ConversationType.BROADCAST }) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.home_mark_unread)) },
                                        onClick = {
                                            more = false
                                            vm.markUnread(selection)
                                            selection = emptySet()
                                        },
                                    )
                                }
                            }
                        }
                    },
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
                                if (tab == Tab.UPDATES) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.story_privacy)) }, onClick = { menu = false; nav.open(StoryPrivacySettings) })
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
                        Tab.UPDATES, Tab.CALLS -> null
                    }
                    // Neue Status: nur ein Punkt, wie bei WhatsApp – stummgeschaltete zählen nicht.
                    val dot = t == Tab.UPDATES && storySections.hasNew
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
            if (selection.isEmpty() && tab == Tab.UPDATES) {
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
            } else if (selection.isEmpty() && callSelection.isEmpty()) {
                FloatingActionButton(
                    onClick = {
                        when (tab) {
                            Tab.CHATS, Tab.UPDATES -> nav.open(NewChat())
                            Tab.NEARBY -> nav.open(AddContact(scan = true))
                            Tab.CALLS -> nav.open(NewChat(forCall = true))
                        }
                    },
                    containerColor = colors.fab,
                    contentColor = colors.onFab,
                ) {
                    Icon(
                        when (tab) {
                            Tab.CHATS, Tab.UPDATES -> Icons.Outlined.AddComment
                            Tab.NEARBY -> Icons.Outlined.PersonAddAlt
                            Tab.CALLS -> Icons.Filled.AddIcCall
                        },
                        contentDescription = stringResource(
                            when (tab) {
                                Tab.CHATS, Tab.UPDATES -> R.string.home_new_chat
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
                        )
                        Tab.UPDATES -> UpdatesTab(vm = storiesVm, onAdd = { storySheet = true })
                        Tab.NEARBY -> NearbyTab(vm = vm, onMessage = { scope.launch { snackbar.showSnackbar(it) } }, onRelayInfo = { relaySheet = true })
                        Tab.CALLS -> CallsTab(
                            vm = vm,
                            onMessage = { scope.launch { snackbar.showSnackbar(it) } },
                            selection = callSelection,
                            onToggleSelect = { id -> callSelection = if (id in callSelection) callSelection - id else callSelection + id },
                        )
                    }
                }
            }
        }
    }

    val storyPicker = rememberStoryPicker(onError = { scope.launch { snackbar.showSnackbar(it) } })
    if (storySheet) StoryAddSheet(storyPicker, onDismiss = { storySheet = false })
    if (relaySheet) eu.threedns.meshup.ui.delivery.RelayInfoSheet(onDismiss = { relaySheet = false })
    // Bei jedem Öffnen: Update verfügbar? (bis „Später“ für 6 Stunden)
    eu.threedns.meshup.ui.update.UpdatePrompt()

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
