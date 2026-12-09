package eu.threedns.meshup.ui.communities

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.networks.NetCommunities
import eu.threedns.meshup.networks.NetCommunity
import eu.threedns.meshup.networks.Networks
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsGroupTitle
import eu.threedns.meshup.ui.components.SettingsNote
import eu.threedns.meshup.ui.components.SettingsRow
import eu.threedns.meshup.ui.components.SettingsSegment
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.ui.nav.Community
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.NewCommunityGroup
import eu.threedns.meshup.ui.networks.rememberNetworkName
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/*
 * Communitys anlegen und Gruppen hinzufügen (networks.NetCommunities): „Neue Community“ (Netz, Name, Beschreibung),
 * „Gruppen hinzufügen“ (neue Gruppe erstellen bzw. eine vorhandene, in der ich Admin bin) und „Neue Gruppe“ in der Community
 * (Name und Kontakte aus dem Netz). Gruppenstil der Einstellungen (SettingsKit).
 */

/**
 * „Neue Community“: zuerst MeshUp (ohne Server, data.MeshCommunities – mit Bild), darunter Netze, die es können (community.v1);
 * Name mit der Grenze des Netzes bzw. von MeshUp, Beschreibung – dann zur Seite der neuen Community.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewCommunityScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val vm: CommunitiesViewModel = androidx.lifecycle.viewmodel.compose.viewModel { CommunitiesViewModel(container) }
    val targets by vm.targets.collectAsStateWithLifecycle()
    // null bzw. MESH = MeshUp, sonst ein Netz (targetKey).
    var chosen by rememberSaveable { mutableStateOf<String?>(MESH) }
    val target = targets.firstOrNull { targetKey(it) == chosen }
    val mesh = target == null
    var name by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var picture by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    val picker = eu.threedns.meshup.ui.settings.rememberImagePicker { _, bitmap -> picture = bitmap }
    var busy by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val max = if (mesh) eu.threedns.meshup.data.MeshCommunities.MAX_NAME else NetCommunity.maxName(target?.network)
    val ok = !busy && if (mesh) eu.threedns.meshup.data.MeshCommunities.cleanName(name) != null else NetCommunity.cleanName(name, target?.network) != null

    fun create() {
        if (!ok) return
        busy = true
        scope.launch {
            val t = target
            if (t == null) {
                val bytes = picture?.let { b -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { container.media.encodeAvatar(b) } }
                val id = container.meshCommunities.create(name, description, bytes)
                if (id != null) nav.replace(Community(id)) else snackbar.showSnackbar(Strings.get(R.string.community_create_failed, ""))
            } else {
                container.networks.communities.create(t, name, description)
                    .onSuccess { id -> nav.replace(Community(id)) }
                    .onFailure { snackbar.showSnackbar(Strings.get(R.string.community_create_failed, it.message.orEmpty())) }
            }
            busy = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = { Text(stringResource(R.string.community_new)) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize().imePadding(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item(key = "avatar") {
                Box(Modifier.fillMaxWidth().padding(top = 24.dp), contentAlignment = Alignment.Center) {
                    // MeshUp: Bild gleich mit (wie bei Gruppen zuschneiden); bei Netzen danach auf der Seite der Community.
                    val preview = picture
                    Box(Modifier.clickable(enabled = mesh) { picker.pick(eu.threedns.meshup.ui.components.CropShape.AVATAR) }) {
                        if (preview != null) {
                            androidx.compose.foundation.Image(
                                preview.asImageBitmap(),
                                null,
                                Modifier.size(96.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(27.dp)),
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            )
                        } else {
                            CommunityAvatar(null, 96.dp, null, null)
                        }
                    }
                }
            }
            if (targets.isNotEmpty()) {
                item(key = "network") {
                    SettingsGroup(title = stringResource(R.string.community_new_network)) {
                        FlowRow(settingsItemSurface().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = mesh,
                                onClick = { chosen = MESH },
                                label = { Text(stringResource(R.string.community_new_meshup)) },
                                leadingIcon = if (mesh) ({ Icon(Icons.Filled.Check, null, Modifier.size(18.dp)) }) else null,
                            )
                            targets.forEach { t ->
                                FilterChip(
                                    selected = t == target,
                                    onClick = { chosen = targetKey(t) },
                                    label = { Text(listOfNotNull(t.label, t.account).joinToString(" · ")) },
                                    leadingIcon = if (t == target) ({ Icon(Icons.Filled.Check, null, Modifier.size(18.dp)) }) else null,
                                )
                            }
                        }
                    }
                }
            }
            item(key = "fields") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) {
                    CommunityNameField(name, max, stringResource(R.string.community_name)) { name = it }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it.take(NetCommunity.MAX_TOPIC) },
                        label = { Text(stringResource(R.string.community_description)) },
                        placeholder = { Text(stringResource(R.string.community_description_hint)) },
                        minLines = 3,
                        maxLines = 8,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(if (mesh) R.string.community_new_hint_mesh else R.string.community_new_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                    )
                    Spacer(Modifier.height(20.dp))
                    Button(
                        onClick = { create() },
                        enabled = ok,
                        colors = ButtonDefaults.buttonColors(containerColor = MeshTheme.chat.fab, contentColor = MeshTheme.chat.onFab),
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                    ) {
                        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MeshTheme.chat.onFab) else Text(stringResource(R.string.community_create))
                    }
                }
            }
        }
    }
}

private fun targetKey(t: NetCommunities.Target) = "${t.bridgeKey}/${t.network}/${t.login}"

/** Auswahl „MeshUp“ unter „Neue Community“. */
private const val MESH = "mesh"

/**
 * „Gruppen hinzufügen“ in der Community [id]: „Neue Gruppe erstellen“ und darunter die eigenen Netz-Gruppen desselben Logins,
 * in denen ich Admin bin und die zu keiner Community gehören (NetCommunity.linkable) – Antippen fragt nach und verknüpft
 * (community_link).
 */
@Composable
fun CommunityAddGroupsScreen(id: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val spaces by remember { container.db.net().observeSpaces() }.collectAsStateWithLifecycle(emptyList())
    val meshList by remember { container.meshCommunities.observeCommunities() }.collectAsStateWithLifecycle(emptyList())
    val rows by remember { container.repository.sharedChatList }.collectAsStateWithLifecycle(emptyList())
    val meshSpace = meshList.firstOrNull { it.id == id }
    val native = meshSpace != null
    val space = spaces.firstOrNull { it.id == id } ?: meshSpace
    // MeshUp: eigene signierte Gruppen, in denen ich Admin bin, ohne Community; Netz: wie bisher.
    var meshCandidates by remember { mutableStateOf<List<ConversationEntity>>(emptyList()) }
    var refresh by remember { mutableStateOf(0) }
    LaunchedEffect(id, native, rows.size, refresh) { if (native) meshCandidates = container.meshCommunities.linkable(id) }
    val candidates = if (native) meshCandidates else remember(space, rows) { space?.let { NetCommunity.linkable(it, rows.map { r -> r.conversation }) }.orEmpty() }
    // Was das Netz kann (caps.communityCmds): neue Gruppe bzw. vorhandene hinzufügen.
    var canCreate by remember { mutableStateOf(true) }
    var canLink by remember { mutableStateOf(true) }
    LaunchedEffect(space?.id, native) {
        val s = space ?: return@LaunchedEffect
        if (!native) {
            canCreate = container.networks.communities.can(s, NetCommunity.CREATE_GROUP)
            canLink = container.networks.communities.can(s, NetCommunity.LINK)
        }
    }
    val networkName = if (native) stringResource(R.string.community_new_meshup) else rememberNetworkName(space?.network)
    var confirm by remember { mutableStateOf<ConversationEntity?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val untitled = stringResource(R.string.home_group)
    val communityName = space?.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.community_title)

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = {
                    Column {
                        Text(stringResource(R.string.community_add_groups))
                        Text(communityName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            if (canCreate) {
                item(key = "new") {
                    SettingsGroup(padTop = false, modifier = Modifier.padding(top = 8.dp)) {
                        SettingsRow(
                            stringResource(R.string.community_create_group),
                            subtitle = stringResource(R.string.community_create_group_sub),
                            icon = Icons.Outlined.GroupAdd,
                            // MeshUp: Kontakte wählen wie bei „Neue Gruppe“, die Gruppe gehört dann gleich zur Community.
                            onClick = { nav.open(if (native) eu.threedns.meshup.ui.nav.SelectMembers(community = id) else NewCommunityGroup(id)) },
                        )
                    }
                }
            }
            if (canLink) item(key = "existing-title") { SettingsGroupTitle(stringResource(R.string.community_add_existing)) }
            if (!canLink) {
                // Das Netz kann keine vorhandenen Gruppen hinzufügen (caps.communityCmds) – dann nichts darunter.
            } else if (candidates.isEmpty()) {
                item(key = "none") { SettingsGroup(padTop = false) { SettingsNote(stringResource(R.string.community_add_existing_none), indent = false) } }
            }
            if (canLink) itemsIndexed(candidates, key = { _, c -> c.id }) { index, c ->
                val title = c.title?.takeIf { it.isNotBlank() } ?: untitled
                SettingsSegment(index, candidates.size) {
                    Row(
                        settingsItemSurface()
                            .clickable(enabled = busy == null) { confirm = c }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(c.avatarPath, 44.dp, group = true, name = title, colorKey = c.id)
                        Spacer(Modifier.width(14.dp))
                        Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (busy == c.id) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Icon(Icons.Filled.Add, null, tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            item(key = "hint") {
                Text(
                    stringResource(R.string.community_add_existing_hint, networkName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 8.dp),
                )
            }
        }
    }

    confirm?.let { group ->
        val title = group.title?.takeIf { it.isNotBlank() } ?: untitled
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(stringResource(R.string.community_link_title, title, communityName)) },
            text = { Text(stringResource(R.string.community_link_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    val s = space ?: return@TextButton
                    busy = group.id
                    scope.launch {
                        if (native) {
                            if (container.meshCommunities.link(s.id, group.id)) snackbar.showSnackbar(Strings.get(R.string.community_link_done, title))
                            else snackbar.showSnackbar(Strings.get(R.string.community_link_failed, title, ""))
                            refresh++
                        } else {
                            container.networks.communities.link(s, group)
                                .onSuccess { snackbar.showSnackbar(Strings.get(R.string.community_link_done, title)) }
                                .onFailure { snackbar.showSnackbar(Strings.get(R.string.community_link_failed, title, it.message.orEmpty())) }
                        }
                        busy = null
                    }
                }) { Text(stringResource(R.string.community_link_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.community_cancel)) } },
        )
    }
}

/**
 * „Neue Gruppe“ in der Community [id]: Name (Grenze des Netzes) und Mitglieder aus der Kontaktliste des Netzes (NetCommand
 * „contacts“) – create_group mit parent; danach zurück zur Seite der Community, wo die Gruppe gleich steht.
 */
@Composable
fun NewCommunityGroupScreen(id: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val networks = container.networks
    val spaces by remember { container.db.net().observeSpaces() }.collectAsStateWithLifecycle(emptyList())
    val space = spaces.firstOrNull { it.id == id }
    val networkName = rememberNetworkName(space?.network)
    var contacts by remember { mutableStateOf<List<Networks.NetContact>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var name by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(space?.bridgeKey, space?.network) {
        val b = space?.bridgeKey ?: return@LaunchedEffect
        loading = true
        error = null
        networks.contacts(b, space.network.orEmpty())
            .onSuccess { contacts = it }
            .onFailure { error = it.message }
        loading = false
    }
    val extFlow = remember(space?.bridgeKey) { space?.bridgeKey?.let { container.db.net().observeExtContacts(it) } ?: flowOf(emptyList()) }
    val ext by extFlow.collectAsStateWithLifecycle(emptyList())
    val avatars = remember(ext) { ext.associateBy { it.id } }
    val shown = remember(contacts, query) {
        val q = query.trim().lowercase()
        val digits = q.filter { it.isDigit() }
        if (q.isEmpty()) contacts else contacts.filter { c -> c.name.lowercase().contains(q) || digits.length >= 3 && c.identifiers.any { it.filter { d -> d.isDigit() }.contains(digits) } }
    }
    val max = NetCommunity.maxName(space?.network)
    // WhatsApp legt keine Gruppe ohne Teilnehmer an.
    val ok = space != null && NetCommunity.cleanName(name, space.network) != null && selected.isNotEmpty() && !busy

    fun create() {
        val s = space ?: return
        if (!ok) return
        busy = true
        scope.launch {
            val ghosts = contacts.filter { it.id in selected }.map { it.ghostId }
            networks.communities.createGroup(s, name, ghosts)
                .onSuccess {
                    // Zurück zur Seite der Community – dort steht die neue Gruppe gleich.
                    while (nav.backStack.size > 1 && nav.backStack.lastOrNull() != Community(id)) nav.back()
                }
                .onFailure { snackbar.showSnackbar(Strings.get(R.string.community_new_group_failed, it.message.orEmpty())) }
            busy = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = {
                    Column {
                        Text(stringResource(R.string.community_new_group))
                        Text(
                            stringResource(R.string.community_new_group_in, space?.title.orEmpty()),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { create() },
                containerColor = if (ok || busy) MeshTheme.chat.fab else MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = if (ok || busy) MeshTheme.chat.onFab else MaterialTheme.colorScheme.onSurfaceVariant,
            ) {
                if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = MeshTheme.chat.onFab) else Icon(Icons.Filled.Check, stringResource(R.string.community_new_group_create))
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize().imePadding(), contentPadding = PaddingValues(bottom = 96.dp)) {
            item(key = "name") {
                CommunityNameField(name, max, stringResource(R.string.community_group_name), Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { name = it }
            }
            item(key = "members-title") {
                SettingsGroupTitle(
                    stringResource(R.string.community_new_group_members, networkName) + if (selected.isNotEmpty()) " · ${selected.size}" else "",
                )
            }
            item(key = "search") {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it.take(64) },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    placeholder = { Text(stringResource(R.string.net_member_add_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            when {
                loading -> item(key = "loading") {
                    Row(Modifier.padding(horizontal = 32.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.net_new_chat_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                error != null -> item(key = "error") {
                    Text(error.orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp))
                }
            }
            if (shown.isNotEmpty()) item(key = "gap") { Spacer(Modifier.height(8.dp)) }
            itemsIndexed(shown, key = { _, c -> c.id }) { index, c ->
                val checked = c.id in selected
                SettingsSegment(index, shown.size) {
                    Row(
                        settingsItemSurface()
                            .clickable(enabled = !busy) { selected = if (checked) selected - c.id else selected + c.id }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box {
                            Avatar(avatars[c.id]?.avatarPath, AvatarList, name = c.name, colorKey = c.id)
                            if (checked) {
                                Icon(
                                    Icons.Filled.CheckCircle,
                                    null,
                                    tint = MeshTheme.chat.online,
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .size(20.dp)
                                        .background(MaterialTheme.colorScheme.surface, CircleShape),
                                )
                            }
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(c.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            c.identifiers.firstOrNull { it.startsWith("tel:") }?.removePrefix("tel:")?.let {
                                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}
