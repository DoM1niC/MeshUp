package eu.threedns.meshup.ui.group

import eu.threedns.meshup.ui.components.MemberSheetAction
import eu.threedns.meshup.ui.components.MemberSheet
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.RemoveModerator
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.RemoveModerator
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.rememberLazyListState
import eu.threedns.meshup.ui.contacts.ProfileTwoPane
import eu.threedns.meshup.ui.components.rememberWindowShape
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.ClipData
import android.content.Intent
import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.GroupMemberEntity
import eu.threedns.meshup.ui.components.QrCodeWithAvatar
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.contacts.ProfileHeader
import eu.threedns.meshup.ui.contacts.Section
import eu.threedns.meshup.ui.nav.ContactInfo
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.SelectMembers
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.launch
import eu.threedns.meshup.ui.settings.EditableProfileHeader
import eu.threedns.meshup.ui.settings.rememberImagePicker
import eu.threedns.meshup.ui.components.CropShape
import eu.threedns.meshup.data.ImageEdit
import eu.threedns.meshup.ui.contacts.PillAction
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.ImageViewer
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.PersonAddAlt
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.ui.components.MemberSearchEmpty
import eu.threedns.meshup.ui.components.MemberSearchField
import eu.threedns.meshup.util.MemberSearch
import eu.threedns.meshup.ui.components.limitTo
import eu.threedns.meshup.ui.components.prefilled
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsGroupTitle
import eu.threedns.meshup.ui.components.SettingsSwitch
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.ui.draw.clip
import eu.threedns.meshup.ui.components.SettingsRow
import eu.threedns.meshup.ui.components.SettingsSegment
import eu.threedns.meshup.ui.components.settingsItemSurface
import androidx.compose.foundation.lazy.itemsIndexed
import eu.threedns.meshup.util.Strings
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Hello

/**
 * Mitglieder auswählen; danach (bei neuer Gruppe) Namen vergeben. [community] = die neue Gruppe gehört gleich zu dieser
 * MeshUp-Community (data.MeshCommunities.createGroup, nur deren Admins).
 */
@Composable
fun SelectMembersScreen(addToGroup: String?, preselected: List<String> = emptyList(), community: String? = null) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val contacts by remember { container.repository.savedContacts() }.collectAsStateWithLifecycle(emptyList())
    val existing by remember(addToGroup) { addToGroup?.let { container.repository.groupMembers(it) } ?: kotlinx.coroutines.flow.flowOf(emptyList()) }
        .collectAsStateWithLifecycle(emptyList())
    val existingKeys = existing.map { it.memberKey }.toSet()
    var selected by rememberSaveable { mutableStateOf(preselected) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val colors = MeshTheme.chat
    val context = LocalContext.current
    // Ankündigungsgruppe einer MeshUp-Community: Einladungen, die sie annehmen, statt direkt hinzufügen (data.CommunityInvites) –
    // offen Eingeladene stehen nicht zur Wahl.
    var inviteTo by remember(addToGroup) { mutableStateOf<String?>(null) }
    LaunchedEffect(addToGroup) {
        inviteTo = addToGroup?.let { g -> container.meshCommunities.communityOfAnnouncement(g)?.takeIf { container.meshCommunities.isAdmin(it) } }
    }
    val sent by remember(inviteTo) { inviteTo?.let { container.communityInvites.observeSent(it) } ?: kotlinx.coroutines.flow.flowOf(emptyList()) }
        .collectAsStateWithLifecycle(emptyList())
    val invitedKeys = remember(sent) {
        val now = System.currentTimeMillis()
        sent.filter { eu.threedns.meshup.groups.CommunityInviteRules.open(it, now) }.mapTo(HashSet()) { it.peerKey }
    }
    val candidates = contacts.filter { it.key !in existingKeys && !it.blocked && it.key !in invitedKeys }
    // Haken bzw. Enter im Namensfeld: Gruppe anlegen – nur einmal, auch wenn Enter gehalten oder doppelt gedrückt wird.
    var creating by remember { mutableStateOf(false) }
    fun create() {
        if (creating || name.isBlank()) return
        creating = true
        scope.launch {
            val id = if (community != null) container.meshCommunities.createGroup(community, name, selected) else container.repository.createGroup(name, selected)
            if (id != null) nav.openChat(id) else creating = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { if (naming) naming = false else nav.back() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.group_back))
                    }
                },
                title = {
                    Column {
                        Text(
                            stringResource(
                                when {
                                    inviteTo != null -> R.string.community_invite_section
                                    addToGroup != null -> R.string.group_add_members
                                    naming -> R.string.group_new_group
                                    else -> R.string.group_select_members
                                },
                            ),
                        )
                        if (!naming) {
                            Text(
                                stringResource(R.string.group_selected_of, selected.size, candidates.size),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            val enabled = if (naming) name.isNotBlank() else selected.isNotEmpty()
            if (enabled) {
                FloatingActionButton(
                    onClick = {
                        when {
                            addToGroup != null -> scope.launch {
                                val community = inviteTo
                                if (community != null) {
                                    val n = container.communityInvites.send(community, selected)
                                    val text = if (n > 0) context.resources.getQuantityString(R.plurals.community_invites_sent, n, n) else Strings.get(R.string.community_invites_none_sent)
                                    android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_SHORT).show()
                                } else {
                                    container.repository.addMembers(addToGroup, selected)
                                }
                                nav.back()
                            }
                            !naming -> naming = true
                            else -> create()
                        }
                    },
                    containerColor = colors.fab,
                    contentColor = colors.onFab,
                ) {
                    Icon(
                        if (naming || addToGroup != null) Icons.Filled.Check else Icons.AutoMirrored.Filled.ArrowForward,
                        stringResource(R.string.group_next),
                    )
                }
            }
        },
    ) { padding ->
        if (naming) {
            Column(Modifier.padding(padding).padding(24.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(64) },
                    label = { Text(stringResource(R.string.group_name)) },
                    singleLine = true,
                    // Enter (Hardware-Tastatur) bzw. der Haken der Bildschirmtastatur legt die Gruppe an wie der Haken unten.
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { create() }),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(24.dp))
                Text(pluralStringResource(R.plurals.group_members_label, selected.size, selected.size), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(selected) { key ->
                        val c = contacts.firstOrNull { it.key == key }
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(64.dp)) {
                            Avatar(c?.avatarPath, 52.dp, name = c?.displayName(), colorKey = key)
                            Text(c?.displayName() ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    stringResource(R.string.group_encryption_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Scaffold
        }
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            if (selected.isNotEmpty()) {
                item {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(selected) { key ->
                            val c = contacts.firstOrNull { it.key == key }
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .width(64.dp)
                                    .clickable { selected = selected - key },
                            ) {
                                Box {
                                    Avatar(c?.avatarPath, 52.dp, name = c?.displayName(), colorKey = key)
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
                                Text(c?.displayName() ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
            if (candidates.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.group_no_more_contacts),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            item(key = "candidates-gap") { Spacer(Modifier.height(8.dp)) }
            itemsIndexed(candidates, key = { _, it -> it.key }) { index, c ->
                SettingsSegment(index, candidates.size) {
                    ContactSelectRow(c, c.key in selected) {
                        selected = if (c.key in selected) selected - c.key else selected + c.key
                    }
                }
            }
        }
    }
}

@Composable
internal fun ContactSelectRow(c: ContactEntity, checked: Boolean, onClick: () -> Unit) {
    Row(
        settingsItemSurface()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Avatar(c.avatarPath, AvatarList, name = c.displayName(), colorKey = c.key)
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
            Text(c.displayName(), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (c.about.isNotBlank()) {
                Text(c.about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

@Composable
fun GroupInfoScreen(groupId: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val repo = container.repository
    val conversation by remember(groupId) { repo.conversation(groupId) }.collectAsStateWithLifecycle(null)
    val members by remember(groupId) { repo.groupMembers(groupId) }.collectAsStateWithLifecycle(emptyList())
    val bans by remember(groupId) { repo.groupBans(groupId) }.collectAsStateWithLifecycle(emptyList())
    val starred by remember(groupId) { repo.starredCount(groupId) }.collectAsStateWithLifecycle(0)
    val contacts by remember { repo.allContacts() }.collectAsStateWithLifecycle(emptyList())
    val profile by container.settings.profile.collectAsStateWithLifecycle()
    val byKey = contacts.associateBy { it.key }
    val selfKey = conversation?.selfKey ?: container.myKey
    val anonymousSelf = conversation?.selfKey != null
    val active = conversation?.active == true
    val iAmAdmin = active && members.any { it.memberKey == selfKey && it.admin }
    // Format 4 (docs/gruppen-moderatoren.md): Moderatoren entfernen, sperren, entsperren und nehmen normale Mitglieder auf – nichts
    // bearbeiten, keine Rechte vergeben. Nur in Gruppen mit signierter ID.
    val iAmModerator = active && !iAmAdmin && GroupStateCodec.isSignedId(groupId) && members.any { it.memberKey == selfKey && it.moderator }
    val canModerate = iAmAdmin || iAmModerator
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var rename by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    // „Chat exportieren“ (Dialoge und Ergebnis, ui.chat.ChatExportUi); anonym beigetreten: nur das Pseudonym im Export.
    val chatExport = eu.threedns.meshup.ui.chat.rememberChatExport(groupId, anonymous = anonymousSelf)
    var inviteDialog by remember { mutableStateOf<GroupInvite?>(null) }
    var confirmBan by remember { mutableStateOf<GroupMemberEntity?>(null) }
    var pinPolicyDialog by remember { mutableStateOf(false) }
    // MeshUp-Communitys (Format 2): Beschreibung, „nur Admins senden“, Community der Gruppe.
    var editDescription by remember { mutableStateOf(false) }
    val communityId = conversation?.parentId
    val community by remember(communityId) {
        communityId?.let { repo.conversation(it) } ?: kotlinx.coroutines.flow.flowOf(null)
    }.collectAsStateWithLifecycle(null)
    val meshCommunity = community?.takeIf { it.type == eu.threedns.meshup.data.db.ConversationType.COMMUNITY }
    var isAnnouncement by remember { mutableStateOf(false) }
    LaunchedEffect(groupId, communityId) { isAnnouncement = container.meshCommunities.isAnnouncement(groupId) }
    // Gruppenbild/-banner: wählen, zuschneiden und sofort an alle Mitglieder verteilen (nur Admins).
    val picker = rememberImagePicker { shape, bitmap ->
        scope.launch {
            if (shape == CropShape.AVATAR) {
                repo.updateGroupImages(groupId, ImageEdit.Set(bitmap), ImageEdit.Keep)
            } else {
                repo.updateGroupImages(groupId, ImageEdit.Keep, ImageEdit.Set(bitmap))
            }
        }
    }

    val youLabel = stringResource(R.string.group_you)
    val anonymousLabel = stringResource(R.string.group_anonymous)

    fun memberName(m: GroupMemberEntity): String = when {
        m.memberKey == selfKey -> youLabel
        m.anonymous -> m.name.ifBlank { anonymousLabel }
        else -> byKey[m.memberKey]?.displayName() ?: m.name.ifBlank { "~" + m.memberKey.take(8) }
    }

    // Ab 15 Mitgliedern: Suche in Name, Kontaktname und Kennung (Schlüssel) – die Reihenfolge bleibt (Admins zuerst).
    var memberQuery by rememberSaveable { mutableStateOf("") }
    val searching = MemberSearch.shows(members.size)
    val shownMembers = if (!searching || memberQuery.isBlank()) {
        members
    } else {
        MemberSearch.filter(members, memberQuery) { m ->
            val c = byKey[m.memberKey]?.takeIf { !m.anonymous }
            listOf(memberName(m), m.name, c?.name, c?.alias, if (m.anonymous) "~" + m.memberKey.take(8) else m.memberKey)
        }
    }

    // Querformat wie bei WhatsApp zweigeteilt: links das Bild mit Zurück und Bearbeiten, rechts Name und Einträge.
    val twoPane = rememberWindowShape().twoPane
    // Eine Liste für beide Formate: Der Scrollstand übersteht das Drehen.
    val listState = rememberLazyListState()
    val title = conversation?.title ?: stringResource(R.string.group_group)
    val headerImage: @Composable (Dp?) -> Unit = { size ->
        if (iAmAdmin) {
            EditableProfileHeader(
                avatarPath = conversation?.avatarPath,
                bannerPath = conversation?.bannerPath,
                avatarEdit = ImageEdit.Keep,
                bannerEdit = ImageEdit.Keep,
                onPick = picker.pick,
                onRemove = { shape ->
                    scope.launch {
                        if (shape == CropShape.AVATAR) {
                            repo.updateGroupImages(groupId, ImageEdit.Remove, ImageEdit.Keep)
                        } else {
                            repo.updateGroupImages(groupId, ImageEdit.Keep, ImageEdit.Remove)
                        }
                    }
                },
                group = true,
            )
        } else {
            // Ankündigungsgruppe ohne eigenes Bild: das ihrer Community (wie in Chatliste und Kopf).
            val shownAvatar = conversation?.avatarPath ?: meshCommunity?.avatarPath?.takeIf { isAnnouncement }
            ProfileHeader(
                bannerPath = conversation?.bannerPath,
                avatarPath = shownAvatar,
                group = true,
                onAvatarClick = { shownAvatar?.let { nav.open(ImageViewer(it, title)) } },
                onBannerClick = { conversation?.bannerPath?.let { nav.open(ImageViewer(it, title)) } },
                avatarSize = size,
            )
        }
    }
    val back: @Composable () -> Unit = {
        IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.group_back)) }
    }
    val editName: @Composable () -> Unit = {
        if (iAmAdmin) {
            IconButton(onClick = { rename = true }) { Icon(Icons.Filled.Edit, stringResource(R.string.group_edit_name)) }
        }
    }

    Scaffold(
        topBar = {
            if (!twoPane) {
                TopAppBar(
                    navigationIcon = back,
                    title = { Text(stringResource(R.string.group_info)) },
                    actions = { editName() },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val list: @Composable (Modifier) -> Unit = { listModifier ->
            LazyColumn(listModifier, state = listState) {
                item {
                    if (twoPane) Spacer(Modifier.height(16.dp)) else headerImage(null)
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(if (isAnnouncement) stringResource(R.string.community_announcements) else title, fontSize = 26.sp)
                        Text(
                            stringResource(R.string.group_subtitle, pluralStringResource(R.plurals.group_member_count, members.size, members.size)),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        // Teil einer MeshUp-Community: öffnet deren Seite.
                        meshCommunity?.let { c ->
                            Spacer(Modifier.height(6.dp))
                            Text(
                                stringResource(R.string.group_in_community, c.title.orEmpty()),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable { nav.open(eu.threedns.meshup.ui.nav.Community(c.id)) }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                        conversation?.description?.let { d ->
                            Spacer(Modifier.height(8.dp))
                            Text(d, style = MaterialTheme.typography.bodyLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp))
                        }
                        Spacer(Modifier.height(14.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            PillAction(Icons.Outlined.Search, stringResource(R.string.group_search)) { nav.open(Chat(groupId, search = true)) }
                            if (canModerate) {
                                PillAction(Icons.Outlined.PersonAddAlt, stringResource(R.string.group_add)) { nav.open(SelectMembers(addToGroup = groupId)) }
                            }
                        }
                        if (anonymousSelf) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                stringResource(R.string.group_anonymous_as, members.firstOrNull { it.memberKey == selfKey }?.name ?: anonymousLabel),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier
                                    .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape)
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
                item {
                    SettingsGroup(padTop = false) {
                    eu.threedns.meshup.ui.contacts.InfoRow(
                        Icons.Outlined.StarOutline,
                        stringResource(R.string.star_title),
                        if (starred > 0) "$starred" else stringResource(R.string.star_none),
                    ) { nav.open(eu.threedns.meshup.ui.nav.Starred(groupId)) }
                    // Wer anpinnen darf: ändern können es nur Admins, sehen alle.
                    val adminsOnly = conversation?.pinAdminsOnly == true
                    eu.threedns.meshup.ui.contacts.InfoRow(
                        Icons.Outlined.PushPin,
                        stringResource(R.string.pin_policy_title),
                        stringResource(if (adminsOnly) R.string.pin_policy_admins else R.string.pin_policy_all),
                        onClick = if (iAmAdmin) ({ pinPolicyDialog = true }) else null,
                    )
                    // Gruppenanrufe aus (Format 3): Nicht-Admins sehen es hier statt nur am fehlenden Knopf; Admins schalten es unten.
                    if (!iAmAdmin && conversation?.callsOff == true) {
                        eu.threedns.meshup.ui.contacts.InfoRow(
                            Icons.Outlined.Call,
                            stringResource(R.string.group_calls_title),
                            stringResource(R.string.group_calls_off_by_admins),
                        )
                    }
                    // Hintergrund nur dieses Chats und „Chat sperren“ (wie bei WhatsApp).
                    eu.threedns.meshup.ui.chatlock.ChatWallpaperInfoRow(groupId, title)
                    eu.threedns.meshup.ui.chatlock.ChatLockInfoSwitch(groupId)
                    // KI-Assistent (nur auf Zuruf) – nur, wenn er unter „Erweitert“ eingerichtet ist.
                    eu.threedns.meshup.ui.settings.AssistantChatRow(conversation)
                    }
                }
                // Format 2: Beschreibung und „Nur Admins können senden“ (Admins; in Ankündigungsgruppen immer an), Format 3: Gruppenanrufe.
                if (iAmAdmin) {
                    item(key = "group-settings") {
                        SettingsGroup(title = stringResource(R.string.group_settings_section)) {
                            SettingsRow(
                                stringResource(R.string.group_description),
                                subtitle = conversation?.description ?: stringResource(R.string.group_description_add),
                                icon = Icons.Filled.Edit,
                                onClick = { editDescription = true },
                            )
                            SettingsSwitch(
                                title = stringResource(R.string.community_setting_announce),
                                subtitle = stringResource(if (isAnnouncement) R.string.group_announce_always else R.string.group_announce_sub),
                                checked = conversation?.announce == true,
                                enabled = !isAnnouncement,
                                icon = Icons.Outlined.Campaign,
                            ) { on -> scope.launch { repo.setAnnounce(groupId, on) } }
                            // Format 3: Gruppenanrufe (in Ankündigungsgruppen zunächst aus) – aus gilt auch für Admins.
                            SettingsSwitch(
                                title = stringResource(R.string.group_calls_title),
                                subtitle = stringResource(R.string.group_calls_sub),
                                checked = conversation?.callsOff == false,
                                icon = Icons.Outlined.Call,
                            ) { on -> scope.launch { repo.setGroupCalls(groupId, on) } }
                        }
                    }
                }
                item {
                    SettingsGroupTitle(pluralStringResource(R.plurals.group_member_count, members.size, members.size))
                    if (canModerate) {
                        SettingsGroup(padTop = false, modifier = Modifier.padding(bottom = 12.dp)) {
                            IconRow(Icons.Filled.PersonAdd, stringResource(R.string.group_add_members)) { nav.open(SelectMembers(addToGroup = groupId)) }
                            IconRow(Icons.Filled.Link, stringResource(R.string.group_invite_via_link), stringResource(R.string.group_invite_via_link_subtitle)) {
                                scope.launch { inviteDialog = repo.invite(groupId) }
                            }
                        }
                    }
                }
                if (searching) {
                    item(key = "member-search") { MemberSearchField(memberQuery, { memberQuery = it }) }
                    if (shownMembers.isEmpty()) item(key = "member-search-none") { MemberSearchEmpty() }
                }
                itemsIndexed(shownMembers, key = { _, it -> it.memberKey }) { index, m ->
                    val me = m.memberKey == selfKey
                    val contact = byKey[m.memberKey]
                    var menu by remember { mutableStateOf(false) }
                    SettingsSegment(index, shownMembers.size) {
                        Row(
                            settingsItemSurface()
                                .clickable {
                                    if (me) return@clickable
                                    // Moderatoren verwalten nur normale Mitglieder; an Admins und Moderatoren nur die Info.
                                    val manages = iAmAdmin || (iAmModerator && !m.admin && !m.moderator)
                                    if (manages) menu = true else if (!m.anonymous) nav.open(ContactInfo(m.memberKey))
                                }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Avatar(
                                when {
                                    me && !anonymousSelf -> profile.avatarPath
                                    me || m.anonymous -> null
                                    else -> contact?.avatarPath
                                },
                                44.dp,
                                name = memberName(m),
                                colorKey = m.memberKey,
                            )
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(memberName(m), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val about = when {
                                    m.anonymous -> stringResource(R.string.group_anonymous_member, m.memberKey.take(8))
                                    me -> profile.about
                                    else -> contact?.about
                                }
                                if (!about.isNullOrBlank()) {
                                    Text(about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                }
                            }
                            if (m.admin) Chip(stringResource(R.string.group_admin))
                            if (m.moderator && !m.admin) Chip(stringResource(R.string.group_moderator))
                            if (m.anonymous) {
                                Spacer(Modifier.width(4.dp))
                                Chip(anonymousLabel)
                            }
                        }
                        if (menu) {
                            // Wie bei Netz-Gruppen als Bottom Sheet (MemberSheet) statt kleinem Popup an der Zeile.
                            MemberSheet(
                                name = memberName(m),
                                subtitle = when {
                                    m.anonymous -> stringResource(R.string.group_anonymous_member, m.memberKey.take(8))
                                    m.admin -> stringResource(R.string.group_admin)
                                    m.moderator -> stringResource(R.string.group_moderator)
                                    else -> null
                                },
                                picture = if (m.anonymous) null else contact?.avatarPath,
                                colorKey = m.memberKey,
                                actions = buildList {
                                    if (!m.anonymous) {
                                        add(MemberSheetAction(stringResource(R.string.group_view_info), Icons.Outlined.Info) { nav.open(ContactInfo(m.memberKey)) })
                                    }
                                    if (iAmAdmin) add(
                                        MemberSheetAction(
                                            stringResource(if (m.admin) R.string.group_dismiss_admin else R.string.group_make_admin),
                                            if (m.admin) Icons.Filled.RemoveModerator else Icons.Filled.AdminPanelSettings,
                                        ) {
                                            scope.launch {
                                                repo.setAdmin(groupId, m.memberKey, !m.admin)
                                                // Signierte Gruppe: Ältere Versionen signieren nicht – ihre Änderungen als Admin nähmen
                                                // die anderen nicht an. Ob das Gegenüber es kann, sagt sein Hello (sonst unbekannt).
                                                val signs = (contact?.features ?: 0) and Hello.FEATURE_GROUP_SIGNATURES != 0
                                                if (!m.admin && !m.anonymous && !signs && GroupStateCodec.isSignedId(groupId)) {
                                                    snackbar.showSnackbar(Strings.get(R.string.group_admin_needs_update, memberName(m)))
                                                }
                                            }
                                        },
                                    )
                                    // Format 4: Admins ernennen Moderatoren (nur in Gruppen mit signierter ID, nicht an Admins).
                                    if (iAmAdmin && !m.admin && GroupStateCodec.isSignedId(groupId)) {
                                        add(
                                            MemberSheetAction(
                                                stringResource(if (m.moderator) R.string.group_dismiss_moderator else R.string.group_make_moderator),
                                                if (m.moderator) Icons.Outlined.RemoveModerator else Icons.Outlined.Shield,
                                            ) { scope.launch { repo.setModerator(groupId, m.memberKey, !m.moderator) } },
                                        )
                                    }
                                    if (iAmAdmin || (!m.admin && !m.moderator)) add(
                                        MemberSheetAction(stringResource(R.string.group_remove), Icons.Filled.PersonRemove) {
                                            scope.launch {
                                                repo.removeMember(groupId, m.memberKey)
                                                snackbar.showSnackbar(Strings.get(R.string.group_member_removed, memberName(m)))
                                            }
                                        },
                                    )
                                    if (iAmAdmin || (!m.admin && !m.moderator)) {
                                        add(MemberSheetAction(stringResource(R.string.group_remove_and_ban), Icons.Filled.Block, danger = true) { confirmBan = m })
                                    }
                                },
                                onDismiss = { menu = false },
                            )
                        }
                    }
                }
                if (bans.isNotEmpty() && (canModerate || !anonymousSelf)) {
                    item {
                        SettingsGroupTitle(stringResource(R.string.group_banned_count, bans.size))
                        Text(
                            stringResource(R.string.group_banned_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 32.dp, end = 32.dp, bottom = 8.dp),
                        )
                    }
                    itemsIndexed(bans, key = { _, it -> "ban-" + it.memberKey }) { index, ban ->
                        SettingsSegment(index, bans.size) {
                        Row(
                            settingsItemSurface()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Filled.Block, null, tint = MaterialTheme.colorScheme.error)
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f)) {
                                Text(byKey[ban.memberKey]?.displayName() ?: ban.name.ifBlank { "~" + ban.memberKey.take(8) })
                                Text("~" + ban.memberKey.take(8), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (canModerate) {
                                TextButton(onClick = { scope.launch { repo.unbanMember(groupId, ban.memberKey) } }) { Text(stringResource(R.string.group_unban)) }
                            }
                        }
                        }
                    }
                }
                item {
                    SettingsGroup {
                        SettingsRow(
                            stringResource(R.string.export_chat),
                            icon = Icons.Outlined.IosShare,
                            onClick = { chatExport.open() },
                        )
                    }
                }
                if (active) {
                    item {
                        SettingsGroup {
                            SettingsRow(
                                stringResource(R.string.group_leave),
                                icon = Icons.AutoMirrored.Filled.ExitToApp,
                                iconTint = MaterialTheme.colorScheme.error,
                                titleColor = MaterialTheme.colorScheme.error,
                                onClick = { confirmLeave = true },
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(32.dp)) }
            }
        }
        if (twoPane) {
            ProfileTwoPane(
                bar = {
                    Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        back()
                        Spacer(Modifier.weight(1f))
                        editName()
                    }
                },
                image = { headerImage(it) },
                details = { list(Modifier.fillMaxSize()) },
            )
        } else {
            list(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize())
        }
    }
    // Suche in den Mitgliedern: das Suchfeld nach oben (Eintrag 3 der Liste), damit es über der Tastatur bleibt.
    LaunchedEffect(memberQuery) {
        if (memberQuery.isNotEmpty() && searching) listState.scrollToItem(MEMBER_SEARCH_INDEX)
    }

    inviteDialog?.let { invite ->
        val clipLabel = stringResource(R.string.group_link_clip_label)
        val copied = stringResource(R.string.group_link_copied)
        val shareTitle = stringResource(R.string.group_share_link)
        val resetDone = stringResource(R.string.group_link_reset)
        AlertDialog(
            onDismissRequest = { inviteDialog = null },
            title = { Text(stringResource(R.string.group_link)) },
            text = {
                // Scrollbar: Im Querformat ist der Dialog niedriger als QR-Code und Knöpfe.
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    QrCodeWithAvatar(invite.toUri(), null, 220.dp)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.group_link_text),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row {
                        TextButton(onClick = {
                            scope.launch {
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(clipLabel, invite.toInvitation())))
                                snackbar.showSnackbar(copied)
                            }
                        }) { Text(stringResource(R.string.group_copy)) }
                        TextButton(onClick = {
                            context.startActivity(
                                Intent.createChooser(
                                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, invite.toInvitation()),
                                    shareTitle,
                                ),
                            )
                        }) { Text(stringResource(R.string.group_share)) }
                        // Neuer Link nur für Admins – Moderatoren teilen den vorhandenen (mit sich als Ansprechpartner).
                        if (iAmAdmin) {
                            TextButton(onClick = {
                                scope.launch {
                                    repo.resetInvite(groupId)
                                    inviteDialog = repo.invite(groupId)
                                    snackbar.showSnackbar(resetDone)
                                }
                            }) { Text(stringResource(R.string.group_reset), color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { inviteDialog = null }) { Text(stringResource(R.string.group_done)) } },
        )
    }
    confirmBan?.let { m ->
        AlertDialog(
            onDismissRequest = { confirmBan = null },
            title = { Text(stringResource(R.string.group_ban_title, memberName(m))) },
            text = { Text(stringResource(R.string.group_ban_text)) },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { repo.banMember(groupId, m.memberKey) }
                    confirmBan = null
                }) { Text(stringResource(R.string.group_ban), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmBan = null }) { Text(stringResource(R.string.group_cancel)) } },
        )
    }
    if (rename) {
        // Cursor am Ende des bisherigen Namens, nicht davor.
        var value by remember { mutableStateOf(prefilled(conversation?.title ?: "")) }
        fun save() {
            if (!rename) return
            scope.launch { repo.renameGroup(groupId, value.text) }
            rename = false
        }
        AlertDialog(
            onDismissRequest = { rename = false },
            title = { Text(stringResource(R.string.group_name)) },
            text = {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it.limitTo(64) },
                    singleLine = true,
                    // Enter bzw. der Haken der Bildschirmtastatur speichert wie „Speichern“.
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                )
            },
            confirmButton = {
                TextButton(onClick = { save() }) { Text(stringResource(R.string.group_save)) }
            },
            dismissButton = { TextButton(onClick = { rename = false }) { Text(stringResource(R.string.group_cancel)) } },
        )
    }
    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text(stringResource(R.string.group_leave_title, conversation?.title.toString())) },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        // Ankündigungsgruppe einer MeshUp-Community: wie „Community verlassen“ (als letzter Admin mit Nachfolger).
                        val c = container.meshCommunities.communityOfAnnouncement(groupId)
                        if (c != null) container.meshCommunities.leave(c, alsoGroups = false) else repo.leaveGroup(groupId)
                    }
                    confirmLeave = false
                }) { Text(stringResource(R.string.group_leave_confirm), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text(stringResource(R.string.group_cancel)) } },
        )
    }
    if (editDescription) {
        var value by remember { mutableStateOf(prefilled(conversation?.description ?: "")) }
        AlertDialog(
            onDismissRequest = { editDescription = false },
            title = { Text(stringResource(R.string.group_description)) },
            text = {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it.limitTo(GroupStateCodec.MAX_DESCRIPTION) },
                    placeholder = { Text(stringResource(R.string.group_description_hint)) },
                    minLines = 3,
                    maxLines = 8,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    editDescription = false
                    scope.launch { repo.setGroupDescription(groupId, value.text) }
                }) { Text(stringResource(R.string.group_save)) }
            },
            dismissButton = { TextButton(onClick = { editDescription = false }) { Text(stringResource(R.string.group_cancel)) } },
        )
    }
    if (pinPolicyDialog) {
        eu.threedns.meshup.ui.chat.PinPolicyDialog(
            adminsOnly = conversation?.pinAdminsOnly == true,
            onSelect = { adminsOnly ->
                pinPolicyDialog = false
                scope.launch { repo.setPinAdminsOnly(groupId, adminsOnly) }
            },
            onDismiss = { pinPolicyDialog = false },
        )
    }
}

/** Stelle des Suchfelds in der Liste der Gruppeninfo (nach Kopf, Markierten bzw. Anpinnen und „Mitglieder“). */
private const val MEMBER_SEARCH_INDEX = 3

@Composable
private fun Chip(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier
            .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
private fun IconRow(icon: ImageVector, title: String, subtitle: String? = null, onClick: () -> Unit) {
    Row(
        settingsItemSurface()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(44.dp)
                .background(MeshTheme.chat.fab, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = MeshTheme.chat.onFab) }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
