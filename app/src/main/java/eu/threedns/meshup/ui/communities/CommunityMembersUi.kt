package eu.threedns.meshup.ui.communities

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.RemoveModerator
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.CommunityInviteState
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.groups.CommunityInviteRules
import eu.threedns.meshup.networks.CommunityMembers
import eu.threedns.meshup.networks.NetAvatars
import eu.threedns.meshup.networks.NetCommunity
import eu.threedns.meshup.networks.NetMembers
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.MemberSearchEmpty
import eu.threedns.meshup.ui.components.MemberSearchField
import eu.threedns.meshup.ui.components.MemberSheet
import eu.threedns.meshup.ui.components.MemberSheetAction
import eu.threedns.meshup.ui.components.QrCodeWithAvatar
import eu.threedns.meshup.ui.components.SettingsSegment
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.ui.nav.ContactInfo
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.NetInfo
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/*
 * Mitglieder einer Community (docs/communities.md „Mitglieder sehen und einladen“, docs/communities-meshup.md „Mitglieder“):
 * Zeilen der Community-Seite und die Seite „Alle Mitglieder“ mit Suche, dazu der Dialog „Einladungslink“ für Netz-Communitys.
 * Regeln (Rollen, Reihenfolge, Suche) in networks.CommunityMembers. MeshUp: die Mitglieder der Ankündigungsgruppe; Netz: die
 * Mitglieder des space laut Bridge (Bridge-Link 1.26), Eingeladene (Matrix) zuletzt.
 */

/** Was die Community-Seite und „Alle Mitglieder“ über die Mitglieder wissen. */
internal class CommunityMembersState(
    /** Ich zuerst, dann Admins, Moderatoren, Namen; Eingeladene zuletzt. */
    val list: List<CommunityMembers.Member>,
    /** Zahl in der Überschrift (memberCount laut Bridge bzw. Länge der Liste). */
    val count: Int,
    /** Netz ohne communitymembers.v1: die Bridge kennt nur einen Teil (meist die Admins). */
    val partial: Boolean,
    val native: Boolean,
    /** Bild je Schlüssel (MeshUp-Kontakt bzw. Kontakt im Netz, das eigene). */
    val pictures: Map<String, String?>,
    val ready: Boolean,
)

/**
 * Mitglieder der Community [space] ([native] = MeshUp-Community, deren Ankündigungsgruppe [announcement] ist). Holt fehlende
 * Bilder von Kontakten im Netz für die ersten [fetchPictures] Einträge (die Seite selbst nur die gezeigten).
 */
@Composable
internal fun rememberCommunityMembers(space: ConversationEntity?, native: Boolean, announcement: String?, fetchPictures: Int = CommunityMembers.PREVIEW): CommunityMembersState {
    val container = LocalContainer.current
    val networks = container.networks
    val source = if (native) announcement else space?.id
    val stored by remember(source) { source?.let { container.repository.groupMembers(it) } ?: flowOf(emptyList()) }.collectAsStateWithLifecycle(null)
    val invitedAll by networks.invited.collectAsStateWithLifecycle()
    val invited = if (native || space == null) emptyList() else invitedAll[space.id].orEmpty()
    // MeshUp: eigene Einladungen (data.CommunityInvites) – „Eingeladen“ bzw. „Abgelehnt“, bis sie beitreten oder ablaufen.
    val sentFlow = remember(space?.id, native) { if (native && space != null) container.communityInvites.observeSent(space.id) else flowOf(emptyList()) }
    val sent by sentFlow.collectAsStateWithLifecycle(emptyList())
    val contacts by remember { container.repository.savedContacts() }.collectAsStateWithLifecycle(emptyList())
    val profile by container.settings.profile.collectAsStateWithLifecycle()
    var partial by remember(space?.id) { mutableStateOf(false) }
    LaunchedEffect(space?.id, native) {
        partial = !native && space != null && !networks.communities.membersSupported(space)
    }
    val members = stored.orEmpty()
    val netIds = remember(members, invited, native) { if (native) emptyList() else NetAvatars.netIds(members.map { it.memberKey } + invited.map { it.key }) }
    val peopleFlow = remember(netIds) { NetAvatars.observe(netIds, container.db.net()::observeExtContactsIn) }
    val people by peopleFlow.collectAsStateWithLifecycle(emptyList())
    val personByKey = remember(people) { people.associateBy { it.id } }
    val contactByKey = remember(contacts) { contacts.associateBy { it.key } }
    val you = stringResource(R.string.group_you)
    val anonymous = stringResource(R.string.community_member_anonymous)
    val unnamed = stringResource(R.string.net_member_add_someone)
    val meshInvited = remember(sent, members, native) {
        if (!native) emptyList() else CommunityInviteRules.pending(sent, members.mapTo(HashSet()) { it.memberKey }, System.currentTimeMillis())
    }
    val list = remember(members, invited, meshInvited, contactByKey, personByKey, you) {
        val pending = if (native) {
            meshInvited.map { it.peerKey to (contactByKey[it.peerKey]?.displayName()?.takeIf { n -> n.isNotBlank() } ?: it.peerName.ifBlank { unnamed }) }
        } else {
            invited.map { it.key to it.name.ifBlank { personByKey[it.key]?.name.orEmpty() } }
        }
        val declined = meshInvited.filter { it.state == CommunityInviteState.DECLINED }.mapTo(HashSet()) { it.peerKey }
        CommunityMembers.list(members, pending, container.myKey, declined) { m ->
            when {
                m.memberKey == container.myKey || container.identities.isMine(m.memberKey) -> you
                m.anonymous -> m.name.ifBlank { anonymous }
                native -> contactByKey[m.memberKey]?.displayName()?.takeIf { it.isNotBlank() } ?: m.name.ifBlank { unnamed }
                else -> personByKey[m.memberKey]?.name?.takeIf { it.isNotBlank() } ?: m.name.ifBlank { unnamed }
            }
        }
    }
    val pictures = remember(list, personByKey, contactByKey, profile.avatarPath) {
        if (native) {
            list.associate { m -> m.key to if (m.mine) profile.avatarPath else if (m.anonymous) null else contactByKey[m.key]?.avatarPath }
        } else {
            NetAvatars.memberPictures(list.map { it.key }, container.identities::isMine, profile.avatarPath, personByKey)
        }
    }
    // Fehlende Bilder der ersten Kontakte im Netz holen (Networks.ensureAvatar holt jedes nur einmal).
    LaunchedEffect(list.take(fetchPictures).map { it.key }, personByKey.size) {
        if (!native) list.take(fetchPictures).mapNotNull { personByKey[it.key] }.forEach { networks.ensureAvatar(it) }
    }
    val count = CommunityMembers.count(if (native) 0 else space?.netMemberCount ?: 0, list.count { !it.invited })
    return CommunityMembersState(list, count, partial, native, pictures, ready = stored != null)
}

/**
 * Ein Mitglied der Community: Bild, Name („Du“), Kennzeichen „Admin“ bzw. „Moderator“, „Eingeladen“. Antippen öffnet wie in der
 * Gruppeninfo ein Blatt mit „Nachricht an …“ und „Info anzeigen“ (nicht bei mir und anonymen Mitgliedern).
 */
@Composable
internal fun CommunityMemberRow(
    member: CommunityMembers.Member,
    picture: String?,
    native: Boolean,
    onOpenChat: (CommunityMembers.Member) -> Unit,
    communityId: String? = null,
    removal: CommunityRemoval? = null,
    roles: CommunityRoles? = null,
) {
    val nav = LocalNavigator.current
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    var sheet by remember { mutableStateOf(false) }
    val role = when (member.role) {
        CommunityMembers.Role.ADMIN -> stringResource(R.string.community_member_admin)
        CommunityMembers.Role.MODERATOR -> stringResource(R.string.community_member_moderator)
        CommunityMembers.Role.MEMBER -> null
    }
    val tappable = !member.mine && !member.anonymous
    Row(
        settingsItemSurface()
            .clickable(enabled = tappable) { sheet = true }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(if (member.anonymous) null else picture, 40.dp, name = member.name, colorKey = member.key)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(member.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (member.invited) {
                Text(
                    stringResource(if (member.declined) R.string.community_member_declined else R.string.community_member_invited),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (member.declined) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        role?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary) }
    }
    if (sheet) {
        MemberSheet(
            name = member.name,
            subtitle = role,
            picture = picture,
            colorKey = member.key,
            actions = buildList {
                if (!member.invited || native) add(MemberSheetAction(stringResource(R.string.net_member_message, member.name), Icons.AutoMirrored.Outlined.Chat) { onOpenChat(member) })
                add(MemberSheetAction(stringResource(R.string.group_view_info), Icons.Outlined.Info) { nav.open(if (native) ContactInfo(member.key) else NetInfo(member.key)) })
                // MeshUp: eigene Einladung zurückziehen bzw. „Abgelehnt“ ausblenden (data.CommunityInvites).
                if (native && member.invited && communityId != null) {
                    if (member.declined) {
                        add(MemberSheetAction(stringResource(R.string.community_invite_hide), Icons.Outlined.PersonRemove) {
                            scope.launch { container.communityInvites.hide(communityId, member.key) }
                        })
                    } else {
                        add(MemberSheetAction(stringResource(R.string.community_invite_revoke), Icons.Outlined.PersonRemove) {
                            scope.launch { container.communityInvites.revoke(communityId, member.key) }
                        })
                    }
                }
                // Admins: „Zum Admin machen“ bzw. „Als Admin entfernen“ (MeshUp über die Ankündigungsgruppe, Netze mit „promote“).
                // Bridge-Link 1.30: bei Matrix-Spaces auch „Zum Moderator machen“ bzw. „Als Moderator entfernen“.
                roles?.actions?.invoke(member)?.forEach { action ->
                    val (label, icon) = when (action) {
                        NetMembers.PROMOTE -> R.string.net_member_promote to Icons.Filled.AdminPanelSettings
                        NetMembers.SET_MODERATOR -> R.string.net_member_moderator to Icons.Filled.Shield
                        NetMembers.UNSET_MODERATOR -> R.string.net_member_unmoderator to Icons.Filled.RemoveModerator
                        else -> R.string.net_member_demote to Icons.Filled.RemoveModerator
                    }
                    add(MemberSheetAction(stringResource(label), icon) { roles.run(member, action) })
                }
                // Admins: „Aus Community entfernen“ (MeshUp; Netze, die es können – Bridge-Link 1.29), mit Rückfrage.
                if (removal != null && removal.offered(member)) {
                    add(MemberSheetAction(stringResource(R.string.community_remove_member), Icons.Outlined.PersonRemove, danger = true) { removal.ask(member) })
                }
            },
            onDismiss = { sheet = false },
        )
    }
}

/** Chat mit einem Mitglied öffnen: MeshUp-Kontakt bzw. Kontakt im Netz (Einzelchat wird bei Bedarf angelegt). */
@Composable
internal fun rememberOpenMemberChat(native: Boolean, onFailed: (String) -> Unit): (CommunityMembers.Member) -> Unit {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    return remember(native) {
        { m ->
            scope.launch {
                if (native) {
                    nav.openChat(container.repository.startChat(m.key))
                } else {
                    val chat = container.networks.directChatWith(m.key)
                    if (chat != null) nav.openChat(chat) else onFailed(Strings.get(R.string.community_member_chat_failed, m.name))
                }
            }
        }
    }
}

/** Alle Mitglieder der Community [id] mit Suche (Route CommunityMembers). */
@Composable
fun CommunityMembersScreen(id: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val mesh = container.meshCommunities
    val spaces by remember { container.db.net().observeSpaces() }.collectAsStateWithLifecycle(emptyList())
    val meshList by remember { mesh.observeCommunities() }.collectAsStateWithLifecycle(emptyList())
    val meshGroups by remember { mesh.observeGroups() }.collectAsStateWithLifecycle(emptyList())
    val meshSpace = meshList.firstOrNull { it.id == id }
    val native = meshSpace != null
    val space = spaces.firstOrNull { it.id == id } ?: meshSpace
    val announcement = meshGroups.firstOrNull { it.communityId == id && it.announcement }?.groupId
    val state = rememberCommunityMembers(space, native, announcement, fetchPictures = 0)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val openChat = rememberOpenMemberChat(native) { scope.launch { snackbar.showSnackbar(it) } }
    val admins by remember(id) { container.repository.groupMembers(id) }.collectAsStateWithLifecycle(emptyList())
    val admin = if (native) admins.any { it.memberKey == container.myKey && it.admin } else space?.netSelfAdmin == true
    val removal = rememberCommunityRemoval(space, native, admin) { scope.launch { snackbar.showSnackbar(it) } }
    val roles = rememberCommunityRoles(space, native, admin, announcement) { scope.launch { snackbar.showSnackbar(it) } }
    var query by rememberSaveable { mutableStateOf("") }
    val shown = remember(state.list, query) { CommunityMembers.search(state.list, query) }
    val networks = container.networks
    val people by remember(state.list, native) {
        if (native) flowOf(emptyList()) else NetAvatars.observe(NetAvatars.netIds(state.list.map { it.key }), container.db.net()::observeExtContactsIn)
    }.collectAsStateWithLifecycle(emptyList())
    val personByKey = remember(people) { people.associateBy { it.id } }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = {
                    Column {
                        Text(stringResource(R.string.community_members))
                        Text(
                            listOfNotNull(space?.title?.takeIf { it.isNotBlank() }, pluralStringResource(R.plurals.community_members_count, state.count, state.count)).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item(key = "search") { MemberSearchField(query, { query = it }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
            if (state.partial) {
                item(key = "partial") {
                    Text(
                        stringResource(R.string.community_members_partial, eu.threedns.meshup.ui.networks.rememberNetworkName(space?.network)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 32.dp, vertical = 4.dp),
                    )
                }
            }
            when {
                !state.ready -> item(key = "loading") {
                    Row(Modifier.padding(horizontal = 32.dp, vertical = 12.dp)) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) }
                }
                state.list.isEmpty() -> item(key = "none") {
                    Text(stringResource(R.string.community_members_none), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 32.dp, vertical = 12.dp))
                }
                shown.isEmpty() -> item(key = "empty") { MemberSearchEmpty() }
            }
            if (shown.isNotEmpty()) item(key = "gap") { Spacer(Modifier.height(8.dp)) }
            itemsIndexed(shown, key = { _, m -> m.key }) { index, m ->
                // Bild erst holen, wenn die Zeile zu sehen ist (große Communitys hätten sonst Hunderte Abrufe).
                if (!native) LaunchedEffect(m.key) { personByKey[m.key]?.let { networks.ensureAvatar(it) } }
                SettingsSegment(index, shown.size) { CommunityMemberRow(m, state.pictures[m.key], native, openChat, communityId = id, removal = removal, roles = roles) }
            }
            // Nur ein Teil der Liste ist da (die Bridge schickt höchstens 1000): wie viele fehlen – nicht während einer Suche.
            val hidden = state.count - state.list.count { !it.invited }
            if (hidden > 0 && query.isBlank()) {
                item(key = "more") {
                    Text(
                        pluralStringResource(R.plurals.net_member_more, hidden, hidden),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 32.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }
    removal.dialog()
}

/**
 * „Einladungslink“ einer Netz-Community: QR-Code, Link kopieren bzw. teilen, „Zurücksetzen“ nur, wo das Netz es kann
 * (WhatsApp); bei Matrix der Hinweis, wenn nur Eingeladene über den Link hineinkommen.
 */
@Composable
internal fun NetInviteLinkDialog(link: NetCommunity.InviteLink, avatarPath: String?, onReset: (() -> Unit)?, onCopied: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val label = stringResource(R.string.community_invite_link)
    val shareTitle = stringResource(R.string.group_share_link)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(label) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                QrCodeWithAvatar(link.link, avatarPath, 220.dp)
                Spacer(Modifier.height(12.dp))
                Text(link.link, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(if (link.inviteOnly) R.string.community_invite_link_invite_only else R.string.community_invite_link_text),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row {
                    TextButton(onClick = {
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, link.link)))
                            onCopied()
                        }
                    }) { Text(stringResource(R.string.group_copy)) }
                    TextButton(onClick = {
                        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link.link), shareTitle))
                    }) { Text(stringResource(R.string.group_share)) }
                    if (onReset != null) TextButton(onClick = onReset) { Text(stringResource(R.string.group_reset), color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.group_done)) } },
    )
}
