package eu.threedns.meshup.ui.communities

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.contact.CommunityInvite
import eu.threedns.meshup.data.ImageEdit
import eu.threedns.meshup.data.MeshCommunities
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.networks.CommunityFilter
import eu.threedns.meshup.networks.NetCommunity
import eu.threedns.meshup.networks.Networks
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.components.QrCodeWithAvatar
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsGroupTitle
import eu.threedns.meshup.ui.components.SettingsNote
import eu.threedns.meshup.ui.components.SettingsRow
import eu.threedns.meshup.ui.components.SettingsSegment
import eu.threedns.meshup.ui.components.rememberToday
import eu.threedns.meshup.ui.home.title
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.CommunityAddGroups
import eu.threedns.meshup.ui.nav.CommunityMembers
import eu.threedns.meshup.ui.nav.ImageViewer
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.NetAddMembers
import eu.threedns.meshup.ui.nav.SelectMembers
import eu.threedns.meshup.ui.networks.NetBadge
import eu.threedns.meshup.ui.networks.rememberNetworkName
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/**
 * Seite einer Community ([id] = App-ID ihres Space bzw. ID einer MeshUp-Community): Bild (abgerundetes Quadrat), Name,
 * Beschreibung, „Community · N Gruppen“ und „Gruppen in dieser Community“ – beigetretene (Antippen öffnet den Chat) und die übrigen
 * (Netz: laut Bridge, community_groups; MeshUp: laut Community-Stand). „Beitreten“ nur, wo es geht (MeshUp: als Mitglied der
 * Community per Beitrittsanfrage an einen Admin der Gruppe; Netz: wo das Netz community_join kann, sonst „am Handy beitreten“).
 * Für Admins: „Gruppen hinzufügen“, „Community bearbeiten“, Bild ändern bzw. entfernen und am Menü einer Gruppe „Aus der
 * Community entfernen“ (mit Rückfrage) – bei Netzen nur, was das Netz kann (caps.communityCmds). MeshUp dazu: „Zur Community
 * einladen“ (Link und QR-Code) und „Community verlassen“.
 */
@Composable
fun CommunityScreen(id: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val networks = container.networks
    val communities = networks.communities
    val mesh = container.meshCommunities
    val spaces by remember { container.db.net().observeSpaces() }.collectAsStateWithLifecycle(emptyList())
    val meshList by remember { mesh.observeCommunities() }.collectAsStateWithLifecycle(emptyList())
    val meshGroups by remember { mesh.observeGroups() }.collectAsStateWithLifecycle(emptyList())
    val rows by remember { container.repository.sharedChatList }.collectAsStateWithLifecycle(emptyList())
    val meshSpace = meshList.firstOrNull { it.id == id }
    val native = meshSpace != null
    val space = spaces.firstOrNull { it.id == id } ?: meshSpace
    val block = remember(spaces, rows, meshList, meshGroups, id) { NetCommunity.block(spaces, rows, id, meshList, meshGroups) }
    val bridges by remember { container.db.net().observeBridges() }.collectAsStateWithLifecycle(emptyList())
    val admins by remember(id) { container.repository.groupMembers(id) }.collectAsStateWithLifecycle(emptyList())
    val supported = native || networks.supportsCommunities(bridges.firstOrNull { it.key == space?.bridgeKey }, space?.network)
    // Aufgelöste MeshUp-Community (Grabstein, docs/communities-meshup.md „Löschen“): nur noch Hinweis und „Aus der Liste entfernen“.
    val dissolved = native && space?.active == false
    val admin = !dissolved && if (native) admins.any { it.memberKey == container.myKey && it.admin } else space?.netSelfAdmin == true
    // Was das Netz kann (caps.communityCmds); MeshUp kann alles.
    var netCan by remember { mutableStateOf(emptySet<String>()) }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(space?.id, bridges, reload) {
        val s = space ?: return@LaunchedEffect
        if (!native) netCan = NetCommunity.COMMANDS.filter { communities.can(s, it) }.toSet()
    }
    fun can(cmd: String) = native || cmd in netCan
    val manage = admin && supported
    val networkName = rememberNetworkName(space?.network)
    val today = rememberToday()
    val snackbar = remember { SnackbarHostState() }
    // Netz: Gruppen laut Bridge (auch nicht beigetretene) – null = nicht gefragt bzw. ohne community.v1.
    var remoteNet by remember { mutableStateOf<List<NetCommunity.RemoteGroup>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var remoteError by remember { mutableStateOf<String?>(null) }
    val busy = remember { mutableStateOf(setOf<String>()) }
    // „Beitreten“ – bei Netzen nur, wo das Netz es kann (bei WhatsApp nie – dann „am Handy beitreten“).
    var canJoinNet by remember { mutableStateOf(false) }
    var avatarMenu by remember { mutableStateOf(false) }
    // Bild der Community (Admins): MeshUp wie Gruppenbilder, Netz auf 640 px als JPEG per group_info.
    val picker = eu.threedns.meshup.ui.settings.rememberImagePicker { _, bitmap ->
        val s = space ?: return@rememberImagePicker
        scope.launch {
            if (native) {
                if (!mesh.update(s.id, null, null, ImageEdit.Set(bitmap))) snackbar.showSnackbar(Strings.get(R.string.community_picture_failed, ""))
                return@launch
            }
            val base64 = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { eu.threedns.meshup.networks.NetCommunities.avatarBase64(bitmap) }
            val result = if (base64 == null) Result.failure(IllegalStateException(Strings.get(R.string.community_error_too_large))) else communities.setInfo(s, null, null, base64)
            result.onFailure { snackbar.showSnackbar(Strings.get(R.string.community_picture_failed, it.message.orEmpty())) }
        }
    }
    var editing by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<ConversationEntity?>(null) }
    var invite by remember { mutableStateOf<CommunityInvite?>(null) }
    var leaving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val removal = rememberCommunityRemoval(space, native, admin) { scope.launch { snackbar.showSnackbar(it) } }
    // Bilder nicht beigetretener Gruppen von der Bridge (Bridge-Link 1.29): ID der Gruppe → Datei.
    var netPictures by remember { mutableStateOf(emptyMap<String, String>()) }
    LaunchedEffect(space?.id, supported, reload, netCan) {
        val s = space ?: return@LaunchedEffect
        if (native || !supported || NetCommunity.GROUPS !in netCan) return@LaunchedEffect
        canJoinNet = communities.canJoin(s)
        loading = true
        communities.groups(s)
            .onSuccess {
                remoteNet = it
                remoteError = null
            }
            .onFailure { e -> if ((e as? Networks.CommandFailed)?.unsupported != true) remoteError = e.message }
        loading = false
    }
    // MeshUp: alle Gruppen laut Community-Stand, beigetreten bzw. angefragt laut eigenen Chats.
    LaunchedEffect(remoteNet) {
        val s = space ?: return@LaunchedEffect
        for (g in remoteNet.orEmpty().filter { !it.joined && it.avatar != null && it.id !in netPictures }) {
            communities.groupPicture(s, g)?.let { netPictures = netPictures + (g.id to it) }
        }
    }
    val remote = if (native) {
        remember(meshGroups, rows, id) { NetCommunity.meshGroups(meshGroups.filter { it.communityId == id }, rows.associate { it.conversation.id to it.conversation }) }
    } else {
        remoteNet
    }
    val member = native && block?.announcements != null
    val canJoin = if (native) member else canJoinNet
    val untitled = stringResource(R.string.home_group)
    val entries = remember(block, remote, untitled) { block?.let { NetCommunity.entries(it, remote, untitled) { r -> r.title() } }.orEmpty() }
    // Suche über den Gruppen ab CommunityFilter.PAGE_SEARCH_MIN Einträgen (große Matrix-Spaces), gefaltet wie im Reiter.
    var groupQuery by rememberSaveable(id) { mutableStateOf("") }
    val announcementsLabel = stringResource(R.string.community_announcements)
    val searchable = entries.size >= CommunityFilter.PAGE_SEARCH_MIN
    val shownEntries = remember(entries, groupQuery, searchable, announcementsLabel) {
        if (!searchable) entries else CommunityFilter.filterEntries(entries, groupQuery) { e -> if (e.announcement) announcementsLabel else e.title }
    }
    // Mitglieder (Bridge-Link 1.26 bzw. MeshUp: die der Ankündigungsgruppe) und „Mitglieder einladen“.
    val announcementId = if (native) meshGroups.firstOrNull { it.communityId == id && it.announcement }?.groupId else null
    val memberState = rememberCommunityMembers(space, native, announcementId)
    val roles = rememberCommunityRoles(space, native, admin, announcementId) { scope.launch { snackbar.showSnackbar(it) } }
    val openMemberChat = rememberOpenMemberChat(native) { scope.launch { snackbar.showSnackbar(it) } }
    val inviteOffered = if (native) admin && announcementId != null else supported && NetCommunity.inviteOffered(space?.network, admin)
    val inviteContacts = inviteOffered && can(NetCommunity.INVITE)
    val inviteByLink = inviteOffered && can(NetCommunity.INVITE_LINK)
    var netLink by remember { mutableStateOf<NetCommunity.InviteLink?>(null) }
    var linkBusy by remember { mutableStateOf(false) }
    fun openNetLink(reset: Boolean) {
        val s = space ?: return
        if (linkBusy) return
        linkBusy = true
        scope.launch {
            communities.inviteLink(s, reset)
                .onSuccess {
                    netLink = it
                    if (reset) snackbar.showSnackbar(Strings.get(R.string.group_link_reset))
                }
                .onFailure { e ->
                    if ((e as? Networks.CommandFailed)?.unsupported == true) reload++
                    snackbar.showSnackbar(Strings.get(R.string.community_invite_link_failed, e.message.orEmpty()))
                }
            linkBusy = false
        }
    }
    val name = space?.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.community_title)
    val groupCount = maxOf(entries.size, (block?.groups?.size ?: 0) + if (block?.announcements != null) 1 else 0)
    val joinedGroups = block?.groups?.size ?: 0

    fun join(g: NetCommunity.RemoteGroup) {
        val s = space ?: return
        if (g.id in busy.value) return
        busy.value = busy.value + g.id
        scope.launch {
            if (native) {
                if (mesh.joinGroup(s.id, g.id)) {
                    snackbar.showSnackbar(Strings.get(R.string.community_join_requested, g.name.ifBlank { untitled }))
                } else {
                    snackbar.showSnackbar(Strings.get(R.string.community_join_failed, g.name.ifBlank { untitled }, Strings.get(R.string.community_join_no_admin)))
                }
                busy.value = busy.value - g.id
                return@launch
            }
            communities.join(s, g)
                .onSuccess { chat ->
                    reload++
                    nav.open(Chat(chat))
                }
                .onFailure { e ->
                    if ((e as? Networks.CommandFailed)?.unsupported == true) canJoinNet = false
                    snackbar.showSnackbar(Strings.get(R.string.community_join_failed, g.name.ifBlank { untitled }, e.message.orEmpty()))
                }
            busy.value = busy.value - g.id
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = { Text(stringResource(R.string.community_title)) },
                actions = {
                    if (manage && can(NetCommunity.INFO)) IconButton(onClick = { editing = true }) { Icon(Icons.Filled.Edit, stringResource(R.string.community_edit)) }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item(key = "head") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(Modifier.height(16.dp))
                    val avatar = space?.avatarPath
                    val pictureChange = manage && can(NetCommunity.INFO)
                    Box {
                        CommunityAvatar(
                            avatar,
                            112.dp,
                            name,
                            id,
                            Modifier.clip(RoundedCornerShape(32.dp)).clickable(enabled = avatar != null || pictureChange) {
                                if (pictureChange) avatarMenu = true else avatar?.let { nav.open(ImageViewer(it, name)) }
                            },
                        )
                        // Admins: Bild ändern bzw. entfernen, ansehen.
                        MeshDropdownMenu(expanded = avatarMenu, onDismissRequest = { avatarMenu = false }) {
                            if (avatar != null) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.community_picture_view)) }, onClick = { avatarMenu = false; nav.open(ImageViewer(avatar, name)) })
                            }
                            DropdownMenuItem(text = { Text(stringResource(R.string.community_picture_change)) }, onClick = { avatarMenu = false; picker.pick(eu.threedns.meshup.ui.components.CropShape.AVATAR) })
                            if (avatar != null) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.community_picture_remove)) },
                                    onClick = {
                                        avatarMenu = false
                                        scope.launch {
                                            if (native) {
                                                mesh.update(space.id, null, null, ImageEdit.Remove)
                                            } else {
                                                communities.setInfo(space, null, null, "").onFailure { snackbar.showSnackbar(Strings.get(R.string.community_picture_failed, it.message.orEmpty())) }
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(name, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                    Text(
                        stringResource(R.string.community_subtitle, pluralStringResource(R.plurals.community_groups_count, groupCount, groupCount)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (space?.network != null) {
                        Spacer(Modifier.height(6.dp))
                        NetBadge(networkName)
                    }
                    NetCommunity.topicOf(space)?.let {
                        Spacer(Modifier.height(12.dp))
                        Text(it, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                    }
                }
            }
            if (dissolved) {
                item(key = "dissolved") {
                    SettingsGroup {
                        SettingsNote(stringResource(R.string.community_dissolved_banner))
                        SettingsRow(
                            stringResource(R.string.community_dismiss),
                            icon = Icons.AutoMirrored.Filled.ExitToApp,
                            onClick = {
                                scope.launch {
                                    mesh.dismiss(id)
                                    nav.back()
                                }
                            },
                        )
                    }
                }
                return@LazyColumn
            }
            if (admin) {
                item(key = "manage") {
                    SettingsGroup(footer = if (!supported) stringResource(R.string.community_manage_unavailable) else null) {
                        if (native || can(NetCommunity.CREATE_GROUP) || can(NetCommunity.LINK)) {
                            SettingsRow(stringResource(R.string.community_add_groups), icon = Icons.Outlined.GroupAdd, enabled = supported, onClick = { nav.open(CommunityAddGroups(id)) })
                        }
                        if (native || can(NetCommunity.INFO)) {
                            SettingsRow(stringResource(R.string.community_edit), icon = Icons.Filled.Edit, enabled = supported, onClick = { editing = true })
                        }
                    }
                }
            }
            // Mitglieder einladen (Bridge-Link 1.26 bzw. MeshUp): Kontakte hinzufügen, Einladungslink – nur, was das Netz kann.
            if (inviteContacts || inviteByLink) {
                item(key = "invite") {
                    SettingsGroup(title = stringResource(R.string.community_invite_section)) {
                        if (inviteContacts) {
                            SettingsRow(
                                stringResource(if (native) R.string.community_invite_contacts_mesh else R.string.community_invite_contacts),
                                subtitle = if (native) stringResource(R.string.community_invite_contacts_sub) else stringResource(R.string.community_invite_contacts_net_sub, networkName),
                                icon = Icons.Outlined.PersonAdd,
                                onClick = {
                                    if (native) announcementId?.let { nav.open(SelectMembers(addToGroup = it)) } else nav.open(NetAddMembers(id))
                                },
                            )
                        }
                        if (inviteByLink) {
                            SettingsRow(
                                stringResource(R.string.community_invite_link),
                                subtitle = stringResource(if (native) R.string.community_invite_sub else R.string.community_invite_link_sub),
                                icon = Icons.Filled.Link,
                                enabled = !linkBusy,
                                onClick = {
                                    if (native) {
                                        scope.launch {
                                            invite = mesh.invite(id)
                                            if (invite == null) snackbar.showSnackbar(Strings.get(R.string.community_invite_failed))
                                        }
                                    } else {
                                        openNetLink(reset = false)
                                    }
                                },
                            )
                        }
                    }
                }
            }
            item(key = "groups-title") { SettingsGroupTitle(stringResource(R.string.community_groups_section)) }
            if (searchable) {
                item(key = "groups-search") {
                    eu.threedns.meshup.ui.home.SearchPill(groupQuery, onFocus = {}, hint = stringResource(R.string.community_search_groups_hint)) { groupQuery = it }
                }
                if (shownEntries.isEmpty()) {
                    item(key = "groups-none") {
                        Text(
                            stringResource(R.string.community_search_groups_none),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 32.dp, vertical = 16.dp),
                        )
                    }
                }
            }
            itemsIndexed(shownEntries, key = { _, e -> e.key }) { index, e ->
                SettingsSegment(index, shownEntries.size) {
                    val row = e.row
                    when {
                        row != null -> {
                            var menu by remember { mutableStateOf(false) }
                            val removable = manage && !e.announcement && can(NetCommunity.UNLINK)
                            CommunityChatRow(
                                title = if (e.announcement) stringResource(R.string.community_announcements) else e.title,
                                row = row,
                                today = today,
                                leading = { if (e.announcement) AnnouncementIcon() else CommunityGroupAvatar(row, e.title, row.conversation.id) },
                                onClick = { nav.open(Chat(row.conversation.id)) },
                                onLongClick = if (removable) ({ menu = true }) else null,
                                highlight = groupQuery,
                                trailing = if (removable) {
                                    {
                                        Box {
                                            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.home_menu)) }
                                            MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.community_remove_group)) },
                                                    onClick = {
                                                        menu = false
                                                        removing = row.conversation
                                                    },
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    null
                                },
                            )
                        }
                        else -> {
                            val g = e.remote!!
                            val joinable = !g.joined && !g.pending && canJoin && supported
                            CommunityChatRow(
                                title = if (e.announcement) stringResource(R.string.community_announcements) else e.title,
                                row = null,
                                today = today,
                                leading = {
                                    if (e.announcement) AnnouncementIcon() else CommunityGroupAvatar(null, e.title, e.key, path = if (native) g.avatar else netPictures[g.id])
                                },
                                subtitle = when {
                                    g.pending -> stringResource(R.string.community_join_pending)
                                    g.joined -> stringResource(R.string.community_joined_elsewhere)
                                    native && g.members > 0 -> pluralStringResource(R.plurals.community_group_members, g.members, g.members)
                                    canJoin -> stringResource(R.string.community_not_joined)
                                    else -> stringResource(R.string.community_not_joined_hint, networkName)
                                },
                                highlight = groupQuery,
                                trailing = if (joinable) {
                                    {
                                        if (g.id in busy.value) {
                                            CircularProgressIndicator(Modifier.padding(horizontal = 12.dp).size(20.dp), strokeWidth = 2.dp)
                                        } else {
                                            FilledTonalButton(onClick = { join(g) }) { Text(stringResource(R.string.community_join)) }
                                        }
                                    }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                }
            }
            if (loading) {
                item(key = "loading") {
                    Row(Modifier.padding(horizontal = 32.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.community_groups_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            remoteError?.let { err ->
                item(key = "error") {
                    Text(
                        stringResource(R.string.community_groups_failed, err),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 32.dp, vertical = 12.dp),
                    )
                }
            }
            // Mitglieder: Zahl, die ersten fünf (ich, Admins, Moderatoren), „Alle ansehen“.
            item(key = "members-title") {
                SettingsGroupTitle(
                    if (memberState.count > 0) pluralStringResource(R.plurals.community_members_count, memberState.count, memberState.count) else stringResource(R.string.community_members),
                )
            }
            val preview = memberState.list.take(eu.threedns.meshup.networks.CommunityMembers.PREVIEW)
            val more = eu.threedns.meshup.networks.CommunityMembers.hasMore(memberState.list, memberState.count)
            val rowsShown = preview.size + if (more) 1 else 0
            if (memberState.ready && preview.isEmpty()) {
                item(key = "members-none") {
                    Text(
                        stringResource(R.string.community_members_none),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
                    )
                }
            }
            itemsIndexed(preview, key = { _, m -> "m:" + m.key }) { index, m ->
                SettingsSegment(index, rowsShown) { CommunityMemberRow(m, memberState.pictures[m.key], native, openMemberChat, communityId = id, removal = removal, roles = roles) }
            }
            if (more) {
                item(key = "members-all") {
                    SettingsSegment(preview.size, rowsShown) {
                        SettingsRow(stringResource(R.string.community_members_all), icon = Icons.Outlined.Groups, onClick = { nav.open(CommunityMembers(id)) })
                    }
                }
            }
            if (memberState.partial) {
                item(key = "members-partial") {
                    Text(
                        stringResource(R.string.community_members_partial, networkName),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
                    )
                }
            }
            if (native) {
                item(key = "leave") {
                    SettingsGroup {
                        SettingsRow(
                            stringResource(R.string.community_leave),
                            icon = Icons.AutoMirrored.Filled.ExitToApp,
                            iconTint = MaterialTheme.colorScheme.error,
                            titleColor = MaterialTheme.colorScheme.error,
                            onClick = { leaving = true },
                        )
                        // Admins: „Community löschen“ (auflösen für alle, mit Rückfrage).
                        if (admin) {
                            SettingsRow(
                                stringResource(R.string.community_delete),
                                icon = Icons.Filled.Delete,
                                iconTint = MaterialTheme.colorScheme.error,
                                titleColor = MaterialTheme.colorScheme.error,
                                onClick = { deleting = true },
                            )
                        }
                    }
                }
            }
        }
    }

    if (editing && space != null) {
        CommunityEditDialog(
            space = space,
            native = native,
            onDismiss = { editing = false },
            onSave = { newName, description ->
                editing = false
                scope.launch {
                    val changedName = newName.takeIf { it != space.title }
                    val changedText = description.takeIf { it != NetCommunity.topicOf(space).orEmpty() }
                    if (native) {
                        if (!mesh.update(space.id, changedName, changedText)) snackbar.showSnackbar(Strings.get(R.string.community_edit_failed, ""))
                    } else {
                        communities.setInfo(space, changedName, changedText)
                            .onFailure { snackbar.showSnackbar(Strings.get(R.string.community_edit_failed, it.message.orEmpty())) }
                    }
                }
            },
        )
    }
    removing?.let { group ->
        val groupName = group.title?.takeIf { it.isNotBlank() } ?: untitled
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.community_remove_group_title, groupName, name)) },
            text = { Text(stringResource(R.string.community_remove_group_text)) },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    val s = space ?: return@TextButton
                    scope.launch {
                        if (native) {
                            if (!mesh.unlink(s.id, group.id)) snackbar.showSnackbar(Strings.get(R.string.community_remove_failed, groupName, ""))
                            return@launch
                        }
                        communities.unlink(s, group)
                            .onSuccess { reload++ }
                            .onFailure { snackbar.showSnackbar(Strings.get(R.string.community_remove_failed, groupName, it.message.orEmpty())) }
                    }
                }) { Text(stringResource(R.string.community_remove), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.community_cancel)) } },
        )
    }
    invite?.let { link ->
        CommunityInviteDialog(
            link = link,
            avatarPath = space?.avatarPath,
            onReset = {
                scope.launch {
                    mesh.resetInvite(id)
                    invite = mesh.invite(id)
                    snackbar.showSnackbar(Strings.get(R.string.group_link_reset))
                }
            },
            onCopied = { scope.launch { snackbar.showSnackbar(Strings.get(R.string.group_link_copied)) } },
            onDismiss = { invite = null },
        )
    }
    netLink?.let { link ->
        NetInviteLinkDialog(
            link = link,
            avatarPath = space?.avatarPath,
            onReset = if (link.resettable) ({ openNetLink(reset = true) }) else null,
            onCopied = { scope.launch { snackbar.showSnackbar(Strings.get(R.string.community_invite_link_copied)) } },
            onDismiss = { netLink = null },
        )
    }
    removal.dialog()
    if (deleting) {
        val linked = (remote ?: emptyList()).count { !it.defaultSub }
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.community_delete_title, name)) },
            text = {
                Column {
                    Text(stringResource(R.string.community_delete_text))
                    if (linked > 0) {
                        Spacer(Modifier.height(8.dp))
                        Text(pluralStringResource(R.plurals.community_delete_groups, linked, linked))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    deleting = false
                    // Im App-Bereich: „Zurück“ währenddessen bricht nicht zwischen „hier aufgelöst“ und der Nachricht an die
                    // Mitglieder ab – sonst bliebe die Community bei allen anderen bestehen, und noch einmal ginge es nicht.
                    container.appScope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
                        if (!mesh.dissolve(id)) snackbar.showSnackbar(Strings.get(R.string.community_delete_failed))
                    }
                }) { Text(stringResource(R.string.community_delete_confirm), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.community_cancel)) } },
        )
    }
    if (leaving) {
        var alsoGroups by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { leaving = false },
            title = { Text(stringResource(R.string.community_leave_title, name)) },
            text = {
                Column {
                    Text(stringResource(if (admin) R.string.community_leave_text_admin else R.string.community_leave_text))
                    if (joinedGroups > 0) {
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth().clickable { alsoGroups = !alsoGroups }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = alsoGroups, onCheckedChange = { alsoGroups = it })
                            Text(pluralStringResource(R.plurals.community_leave_groups, joinedGroups, joinedGroups))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    leaving = false
                    val groupsToo = alsoGroups
                    // Im App-Bereich: „Zurück“ währenddessen bricht das Verlassen nicht mittendrin ab (sonst wäre man nur aus
                    // einem Teil der Gruppen heraus). Danach nur schließen, wenn diese Seite noch oben liegt.
                    container.appScope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
                        mesh.leave(id, groupsToo)
                        if (nav.backStack.lastOrNull() == eu.threedns.meshup.ui.nav.Community(id)) nav.back()
                    }
                }) { Text(stringResource(R.string.community_leave_confirm), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { leaving = false }) { Text(stringResource(R.string.community_cancel)) } },
        )
    }
}

/** „Zur Community einladen“: QR-Code, Link kopieren bzw. teilen, Link zurücksetzen. */
@Composable
private fun CommunityInviteDialog(link: CommunityInvite, avatarPath: String?, onReset: () -> Unit, onCopied: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val clipLabel = stringResource(R.string.community_invite)
    val shareTitle = stringResource(R.string.group_share_link)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.community_invite)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                QrCodeWithAvatar(link.toUri(), avatarPath, 220.dp)
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.community_invite_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Row {
                    TextButton(onClick = {
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(clipLabel, link.toInvitation())))
                            onCopied()
                        }
                    }) { Text(stringResource(R.string.group_copy)) }
                    TextButton(onClick = {
                        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link.toInvitation()), shareTitle))
                    }) { Text(stringResource(R.string.group_share)) }
                    TextButton(onClick = onReset) { Text(stringResource(R.string.group_reset), color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.group_done)) } },
    )
}

/** „Community bearbeiten“: Name (mit Grenze des Netzes bzw. von MeshUp) und Beschreibung. */
@Composable
private fun CommunityEditDialog(space: ConversationEntity, native: Boolean, onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    val max = if (native) MeshCommunities.MAX_NAME else NetCommunity.maxName(space.network)
    var name by remember(space.id) { mutableStateOf(space.title.orEmpty()) }
    var description by remember(space.id) { mutableStateOf(NetCommunity.topicOf(space).orEmpty()) }
    fun clean(n: String) = if (native) MeshCommunities.cleanName(n) else NetCommunity.cleanName(n, space.network)
    val ok = clean(name) != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.community_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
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
            }
        },
        confirmButton = { TextButton(enabled = ok, onClick = { onSave(clean(name)!!, NetCommunity.cleanDescription(description)) }) { Text(stringResource(R.string.community_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.community_cancel)) } },
    )
}

/** Namensfeld mit Zähler „12/25“ – mehr als [max] Zeichen nimmt es nicht an (WhatsApp lehnt längere ab). */
@Composable
internal fun CommunityNameField(value: String, max: Int, label: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { v ->
            val clean = v.replace('\n', ' ')
            if (clean.codePointCount(0, clean.length) <= max) onChange(clean)
        },
        label = { Text(label) },
        singleLine = true,
        supportingText = { Text("${value.codePointCount(0, value.length)}/$max") },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier = modifier.fillMaxWidth(),
    )
}
