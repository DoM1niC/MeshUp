package eu.threedns.meshup.ui.networks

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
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
import androidx.compose.ui.layout.LayoutBoundsHolder
import androidx.compose.ui.layout.layoutBounds
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsGroupTitle
import eu.threedns.meshup.ui.components.SettingsRow
import eu.threedns.meshup.ui.components.SettingsSwitch
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.GroupMemberEntity
import eu.threedns.meshup.networks.NetAvatars
import eu.threedns.meshup.networks.NetMembers
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.MemberSearchEmpty
import eu.threedns.meshup.ui.components.MemberSearchField
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.ImageViewer
import eu.threedns.meshup.ui.nav.StoryViewer
import eu.threedns.meshup.ui.stories.StoryOrPhotoMenu
import eu.threedns.meshup.ui.stories.StoryRingAvatar
import eu.threedns.meshup.ui.stories.rememberStoryRing
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.NetAddMembers
import eu.threedns.meshup.ui.nav.NetInfo
import eu.threedns.meshup.util.MemberSearch
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Info zu einem Netz-Chat bzw. einem Kontakt in einem anderen Netz ([id] = `x:`-ID, Plan „MeshUp-Bridges“ §7.5): Name,
 * Plakette, Kennungen (Telefonnummer), Teilnehmer und die ehrliche Kennzeichnung – keine Sicherheitsnummer, kein
 * „verifiziert“; Anrufe nur als Sprachanruf über die Bridge, wo sie und der Chat es können (Stufe 3). Das Profilbild öffnet sich beim Antippen groß wie bei MeshUp-Kontakten (es ist
 * schon das große Bild des Netzes); der Online-Status steht live darunter (Bridge-Link 1.4).
 *
 * Netz-Gruppen (Bridge-Link 1.14): Teilnehmer lazy (große Matrix-Räume kommen mit bis zu 1000 Einträgen, die Zahl aller
 * steht oben, darunter „… und 234 weitere Mitglieder“), ab [MemberSearch.MIN_MEMBERS] mit Suchfeld; als Admin wie bei
 * WhatsApp ein Menü am Mitglied (Nachricht, Info, entfernen, in Matrix bannen), „Mitglieder hinzufügen“ und die Gebannten
 * mit „Entbannen“ ([NetMembers], Bausteine in NetMembersUi.kt).
 */
@Composable
fun NetInfoScreen(id: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val repo = container.repository
    val net = container.db.net()
    val networks = container.networks
    val conversation by remember(id) { repo.conversation(id) }.collectAsStateWithLifecycle(null)
    val conv = conversation?.takeIf { it.type == ConversationType.NETWORK }
    // Ankündigungsgruppe ohne eigenes Bild: das ihrer Community (wie in Chatliste und Kopf).
    val communityAvatar by remember(id) { container.db.conversations().observeCommunityAvatar(id) }.collectAsStateWithLifecycle(null)
    // „Chat exportieren“ (Dialoge und Ergebnis, ui.chat.ChatExportUi) – nur für den Chat selbst, nicht aus der Info eines Kontakts.
    val chatExport = eu.threedns.meshup.ui.chat.rememberChatExport(conv?.id ?: id)
    // Kontakt: der Ghost selbst bzw. das Gegenüber eines Einzelchats.
    val contactId = if (conv != null) conv.peerKey else id
    val contactFlow = remember(contactId) { contactId?.let { net.observeExtContact(it) } ?: flowOf(null) }
    val contact by contactFlow.collectAsStateWithLifecycle(null)
    val members by remember(id) { repo.groupMembers(id) }.collectAsStateWithLifecycle(emptyList())
    val bans by remember(id) { repo.groupBans(id) }.collectAsStateWithLifecycle(emptyList())
    val network = conv?.network ?: contact?.network
    val networkName = rememberNetworkName(network)
    val group = conv != null && conv.peerKey == null
    // Status des Kontakts (aus dem Netz, über die Bridge): Ring um das Bild wie in der Chatliste.
    val storyKey = contactId?.takeIf { !group }
    val storyRing = rememberStoryRing(storyKey)
    var avatarMenu by remember { mutableStateOf(false) }
    val title = conv?.title?.takeIf { it.isNotBlank() } ?: contact?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.net_unknown_contact)
    val identifiers = remember(contact) { contact?.let { networks.identifiersOf(it) }.orEmpty() }
    val bridges by remember { net.observeBridges() }.collectAsStateWithLifecycle(emptyList())
    val callBridges by networks.callBridges.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    val bridge = bridges.firstOrNull { it.key == (conv?.bridgeKey ?: contact?.bridgeKey) }
    val bridgeName = bridge?.name
    // Einzelchat mit diesem Kontakt (von der Info eines Gruppenmitglieds aus).
    val dmFlow = remember(id, conv) { if (conv == null) repo.chatList() else flowOf(emptyList()) }
    val chats by dmFlow.collectAsStateWithLifecycle(emptyList())
    val dm = chats.firstOrNull { it.conversation.type == ConversationType.NETWORK && it.conversation.peerKey == id }?.conversation
    // Online-Status (Bridge-Link 1.4): Auch die Info zählt als „schaut hin“ – wie in der App des Netzes.
    val watchedChat = conv?.id ?: dm?.id
    LifecycleResumeEffect(watchedChat) {
        val source = "app:info:$id"
        networks.watch(source, watchedChat)
        onPauseOrDispose { networks.watch(source, null) }
    }
    val presence by networks.presence.collectAsStateWithLifecycle()
    val presenceNets by networks.presenceNets.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    // Beim Öffnen: Profilbild holen, Info laut Netz auffrischen (Info höchstens alle paar Stunden, Bild alle paar Minuten).
    LaunchedEffect(contact?.id, contact?.avatar) {
        contact?.let {
            networks.ensureAvatar(it)
            networks.refreshGhostInfo(it)
        }
    }
    // Teilnehmer einer Netz-Gruppe (und Gebannte): Bild (und Name) der Kontakte im Netz aus ext_contacts. Geholt wird ein
    // fehlendes Bild erst, wenn seine Zeile zu sehen ist – große Gruppen hätten sonst Hunderte Abrufe auf einmal.
    // Eingeladene (Matrix: noch nicht beigetreten) – laut letztem NetChat seit dem Start, nur im Speicher.
    val invitedAll by networks.invited.collectAsStateWithLifecycle()
    val invited = invitedAll[id].orEmpty()
    val invitedKeys = remember(invited) { invited.map { it.key } }
    val memberIds = remember(members, bans, invitedKeys, group) {
        if (group) NetAvatars.netIds(members.map { it.memberKey } + bans.map { it.memberKey } + invitedKeys) else emptyList()
    }
    val peopleFlow = remember(memberIds) { NetAvatars.observe(memberIds, net::observeExtContactsIn) }
    val people by peopleFlow.collectAsStateWithLifecycle(emptyList())
    val personByKey = remember(people) { people.associateBy { it.id } }
    val profile by container.settings.profile.collectAsStateWithLifecycle()
    val memberPictures = remember(members, personByKey, profile.avatarPath) {
        NetAvatars.memberPictures(members.map { it.memberKey }, container.identities::isMine, profile.avatarPath, personByKey)
    }
    // Teilnehmerzeilen, die gerade zu sehen sind (im sichtbaren Teil der Liste, [viewport]) – nur für sie wird geholt.
    // Networks.ensureAvatar holt nur fehlende Bilder, jedes nur einmal gleichzeitig und nach einem Fehlschlag erst nach einer
    // Pause wieder.
    val viewport = remember { LayoutBoundsHolder() }
    val shownMembers = remember { MutableStateFlow<Set<String>>(emptySet()) }
    LaunchedEffect(peopleFlow) {
        combine(shownMembers, peopleFlow) { shown, list -> list.filter { it.id in shown } }.collect { list ->
            list.forEach { networks.ensureAvatar(it) }
        }
    }
    // Favorit ist eine MeshUp-Einstellung des Chats (der Einzelchat mit dem Kontakt bzw. dieser Chat).
    val chatForFavorite = conv ?: dm
    val phones = remember(identifiers) { identifiers.filter { it.startsWith("tel:") }.map { formatPhone(it.removePrefix("tel:")) } }

    // Mitgliederverwaltung (Bridge-Link 1.14): was ich hier darf, was gerade läuft, Rückfrage, Hinweise.
    val options = remember(conv, members, bridge) { networks.memberOptions(conv, members, bridge) }
    val ops by networks.memberOps.collectAsStateWithLifecycle()
    val running = ops[id].orEmpty()
    var opening by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<NetMemberConfirm?>(null) }
    val snackbar = remember { SnackbarHostState() }
    var memberQuery by rememberSaveable { mutableStateOf("") }
    // Kontakt im Netz blockieren bzw. freigeben (Bridge-Link 1.21) – im Einzelchat bzw. aus der Info eines Kontakts mit Einzelchat.
    val netBlock = rememberNetBlock((conv ?: dm)?.takeIf { !group }, title) { msg -> scope.launch { snackbar.showSnackbar(msg) } }

    fun memberName(m: GroupMemberEntity): String =
        m.name.ifBlank { personByKey[m.memberKey]?.name?.takeIf { it.isNotBlank() } ?: Strings.get(R.string.net_unknown_contact) }

    // [textAction] = welche Aktion der Hinweis nennt (eine Einladung zurückziehen geht als „kick“).
    fun runAction(action: String, key: String, name: String, reason: String? = null, textAction: String = action) {
        val c = conv ?: return
        scope.launch {
            networks.memberAction(c, key, action, reason).onFailure { snackbar.showSnackbar(networks.memberFailedText(textAction, name, it.message)) }
        }
    }

    fun openChatWith(key: String, name: String) {
        if (opening != null) return
        opening = key
        scope.launch {
            val chat = networks.directChatWith(key)
            opening = null
            if (chat != null) nav.openChat(chat) else snackbar.showSnackbar(Strings.get(R.string.net_member_chat_failed, name))
        }
    }

    // Teilnehmer: Admins zuerst, dann nach Namen; die Suche lässt die Reihenfolge stehen (Name, Name im Netz, Kennungen).
    val sorted = remember(members, personByKey) {
        members.sortedWith(compareByDescending<GroupMemberEntity> { it.admin }.thenBy { memberName(it).lowercase() })
    }
    val searchTexts = remember(sorted, personByKey) {
        sorted.associate { m ->
            val person = personByKey[m.memberKey]
            m.memberKey to (listOf(m.name, person?.name) + person?.let { networks.identifiersOf(it) }.orEmpty().map { it.removePrefix("tel:").removePrefix("mailto:") })
        }
    }
    val searching = group && MemberSearch.shows(members.size)
    val shownList = remember(sorted, searchTexts, memberQuery, searching) {
        if (!searching) sorted else MemberSearch.filter(sorted, memberQuery) { searchTexts[it.memberKey].orEmpty() }
    }
    // Communitys (community.v1): die Community der Gruppe und – für Admins – „nur Admins senden“ bzw. „… die Info ändern“.
    val parentFlow = remember(conv?.parentId) { conv?.parentId?.let { repo.conversation(it) } ?: flowOf(null) }
    val parent by parentFlow.collectAsStateWithLifecycle(null)
    val community = parent?.takeIf { eu.threedns.meshup.networks.NetCommunity.isSpace(it) }
    // Nur, wo das Netz group_settings kann (caps.communityCmds, ohne Liste immer).
    val groupSettings = group && conv.active && conv.netSelfAdmin && networks.canCommunity(bridge, conv.network, eu.threedns.meshup.networks.NetCommunity.SETTINGS)
    var settingBusy by remember { mutableStateOf(false) }
    fun setGroupSetting(announce: Boolean? = null, locked: Boolean? = null) {
        val c = conv ?: return
        if (settingBusy) return
        settingBusy = true
        scope.launch {
            networks.communities.setSettings(c, announce, locked)
                .onFailure { snackbar.showSnackbar(Strings.get(R.string.community_setting_failed, it.message.orEmpty())) }
            settingBusy = false
        }
    }
    // Beim Suchen das Suchfeld nach oben (vor ihm: Kopf, Einstellungen, „Teilnehmer“, ggf. Community, Gruppeneinstellungen und „Mitglieder hinzufügen“).
    val listState = rememberLazyListState()
    val searchIndex = 3 + (if (options.invite && conv != null) 1 else 0) + (if (community != null) 1 else 0) + (if (groupSettings) 1 else 0)
    LaunchedEffect(memberQuery) {
        if (memberQuery.isNotEmpty() && searching) listState.scrollToItem(searchIndex)
    }
    // Große Gruppen: Die Bridge schickt höchstens 1000 Einträge, die Zahl aller kommt dazu (0 = keine Angabe).
    val memberCount = maxOf(conv?.netMemberCount ?: 0, members.size)
    val hidden = memberCount - members.size

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = { Text(stringResource(if (group) R.string.net_info_group else R.string.net_info_contact)) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            Modifier
                .padding(padding)
                .consumeWindowInsets(padding)
                // Mit Tastatur (Suche in den Mitgliedern) wird die Liste kürzer – das Suchfeld bleibt zu sehen.
                .imePadding()
                .fillMaxSize()
                // Sichtbarer Teil der Liste: Darin gelten Teilnehmerzeilen als gezeigt (onVisibilityChanged).
                .layoutBounds(viewport),
            state = listState,
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "head") {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(Modifier.height(16.dp))
                    val avatarPath = if (group) conv.avatarPath ?: communityAvatar else contact?.avatarPath
                    if (storyRing != null && storyKey != null) {
                        // Status-Ring wie in der Chatliste: Antippen öffnet den Status – mit Profilbild fragt ein Menü, was.
                        Box {
                            StoryRingAvatar(
                                avatarPath,
                                title,
                                id,
                                storyRing,
                                124.dp,
                                onClick = { if (avatarPath != null) avatarMenu = true else nav.open(StoryViewer(storyKey)) },
                            )
                            StoryOrPhotoMenu(
                                expanded = avatarMenu,
                                onDismiss = { avatarMenu = false },
                                onStory = { nav.open(StoryViewer(storyKey)) },
                                onPhoto = { avatarPath?.let { nav.open(ImageViewer(it, title)) } },
                            )
                        }
                    } else {
                        Avatar(
                            avatarPath,
                            112.dp,
                            group = group,
                            name = title,
                            colorKey = id,
                            modifier = Modifier.clip(CircleShape).clickable(enabled = avatarPath != null) { avatarPath?.let { nav.open(ImageViewer(it, title)) } },
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(title, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp))
                    Spacer(Modifier.height(6.dp))
                    NetBadge(networkName)
                    // Kennungen im Netz: Telefonnummer (formatiert) bzw. Benutzername.
                    val shown = phones + identifiers.filter { !it.startsWith("tel:") }.map { it.removePrefix("mailto:") }
                    if (shown.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(shown.joinToString(" · "), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // Nur, was das Netz liefert: Unternehmen und „zuletzt online“.
                    contact?.business?.takeIf { it.isNotBlank() }?.let {
                        Text(stringResource(R.string.net_info_business, it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // Online-Status wie im Chat-Kopf (live, mit den Regeln der Gegenseitigkeit); ausgeschaltet nur „zuletzt online“
                    // aus der letzten Abfrage der Info.
                    val presenceLine = if (!group && contactId != null && networks.presenceAllowed(settings)) {
                        eu.threedns.meshup.ui.chat.netPresenceLine(presence[contactId], contact, settings, networks.livePresence(bridge?.key, network, presenceNets))
                    } else {
                        contact?.lastSeen?.takeIf { it > 0 }?.let { Format.lastSeen(it) }.orEmpty()
                    }
                    if (presenceLine.isNotEmpty()) {
                        Text(presenceLine, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (group) {
                        Text(
                            pluralStringResource(R.plurals.net_info_members, memberCount, memberCount),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    conv?.netKind?.takeIf { it == "channel" }?.let {
                        Text(stringResource(R.string.net_channel_read_only), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // Beschreibung der Gruppe laut Netz (NetChat.topic).
                    conv?.netTopic?.takeIf { group }?.let { topic ->
                        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                            Text(stringResource(R.string.net_info_description), style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.height(4.dp))
                            Text(topic, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    // Info-Text im Netz („About“) samt Datum – bei Steam nur, solange der Kontakt online ist (das Spiel).
                    val aboutText = contactId?.let { eu.threedns.meshup.networks.NetPresenceRules.about(network, contact?.about, presence[it], settings) }
                    aboutText?.takeIf { !group }?.let { about ->
                        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                            Text(stringResource(R.string.net_info_about), style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.height(4.dp))
                            Text(about, style = MaterialTheme.typography.bodyLarge)
                            (contact?.aboutAt ?: 0L).takeIf { it > 0 }?.let {
                                Text(Format.date(it, withYear = true), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    NetSecurityCard(networkName, network, Modifier.padding(horizontal = 16.dp))
                    bridgeName?.let {
                        Text(
                            stringResource(R.string.net_info_bridge, it),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 8.dp),
                        )
                    }
                }
            }
            item(key = "settings") {
                // Sprachanruf über die Bridge (Stufe 3) – im Einzelchat bzw. aus der Info eines Kontakts mit Einzelchat.
                val callChat = (conv ?: dm)?.takeIf { callBridges.isNotEmpty() && networks.canCall(it) }
                if (callChat != null || conv != null || dm != null || chatForFavorite != null) {
                    SettingsGroup {
                        if (callChat != null) {
                            SettingsRow(
                                stringResource(R.string.net_call_action, networkName),
                                icon = Icons.Outlined.Call,
                                onClick = {
                                    val error = container.calls.startNetCall(callChat)
                                    if (error != null) {
                                        scope.launch { snackbar.showSnackbar(error) }
                                    } else {
                                        context.startActivity(eu.threedns.meshup.call.CallActivity.intent(context, null))
                                    }
                                },
                            )
                        }
                        if (conv != null) {
                            SettingsSwitch(stringResource(R.string.net_info_mute), null, conv.muted, icon = Icons.Outlined.NotificationsOff) {
                                scope.launch { repo.setMuted(conv.id, it) }
                            }
                            // Im Netz archiviert (MeshUp zeigt den Chat trotzdem in der Liste).
                            SettingsSwitch(stringResource(R.string.net_info_archived, networkName), null, conv.netArchived, icon = Icons.Outlined.Archive) {
                                scope.launch { networks.setChatArchived(conv, it) }
                            }
                            SettingsRow(stringResource(R.string.export_chat), icon = Icons.Outlined.IosShare, onClick = { chatExport.open() })
                            // Hintergrund und Sperre gelten nur in MeshUp (nicht im Netz).
                            eu.threedns.meshup.ui.chatlock.ChatWallpaperInfoRow(conv.id, conv.title.orEmpty(), settingsStyle = true)
                            eu.threedns.meshup.ui.chatlock.ChatLockInfoSwitch(conv.id, settingsStyle = true)
                        } else if (dm != null) {
                            SettingsRow(stringResource(R.string.net_info_open_chat), icon = Icons.AutoMirrored.Outlined.Chat, onClick = { nav.open(Chat(dm.id)) })
                        }
                        chatForFavorite?.let { fav ->
                            SettingsRow(
                                stringResource(if (fav.favorite) R.string.contacts_remove_from_favorites else R.string.contacts_add_to_favorites),
                                icon = if (fav.favorite) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder,
                                onClick = { scope.launch { repo.setFavorite(fav.id, !fav.favorite) } },
                            )
                        }
                    }
                }
            }
            // Gehört die Gruppe zu einer Community: Zeile zu ihrer Seite.
            community?.let { cm ->
                item(key = "community") {
                    SettingsGroup {
                        SettingsRow(
                            cm.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.community_title),
                            subtitle = stringResource(R.string.community_of_group),
                            icon = Icons.Outlined.Groups,
                            onClick = { nav.open(eu.threedns.meshup.ui.nav.Community(cm.id)) },
                        )
                    }
                }
            }
            if (groupSettings) {
                item(key = "group-settings") {
                    SettingsGroup(title = stringResource(R.string.community_settings_section)) {
                        // Die Ankündigungsgruppe einer Community ist immer „nur Admins“ (die Bridge lehnt es dort ab).
                        if (!eu.threedns.meshup.networks.NetCommunity.isAnnouncement(conv)) {
                            SettingsSwitch(
                                stringResource(R.string.community_setting_announce),
                                stringResource(R.string.community_setting_announce_sub),
                                conv.netAnnounce,
                                enabled = !settingBusy,
                            ) { setGroupSetting(announce = it) }
                        }
                        SettingsSwitch(
                            stringResource(R.string.community_setting_locked),
                            stringResource(R.string.community_setting_locked_sub),
                            conv.netLocked,
                            enabled = !settingBusy,
                        ) { setGroupSetting(locked = it) }
                    }
                }
            }
            if (netBlock.options.action) {
                item(key = "block") {
                    SettingsGroup {
                        SettingsRow(
                            netBlockLabel(netBlock, withName = true),
                            icon = Icons.Outlined.Block,
                            iconTint = MaterialTheme.colorScheme.error,
                            titleColor = MaterialTheme.colorScheme.error,
                            enabled = !netBlock.busy,
                            onClick = { netBlock.toggle() },
                        )
                    }
                }
            }
            if (group && (members.isNotEmpty() || options.invite)) {
                item(key = "participants") { SettingsGroupTitle(stringResource(R.string.net_info_participants)) }
                if (options.invite) {
                    item(key = "add") { NetAddMembersRow { nav.open(NetAddMembers(conv.id)) } }
                }
                if (searching) {
                    // Bleibt beim Scrollen durch große Gruppen oben stehen.
                    stickyHeader(key = "search") {
                        Surface(color = MaterialTheme.colorScheme.surface) { MemberSearchField(memberQuery, { memberQuery = it }) }
                    }
                    if (shownList.isEmpty()) item(key = "search-none") { MemberSearchEmpty() }
                }
                items(shownList, key = { "m-" + it.memberKey }) { m ->
                    val mine = container.identities.isMine(m.memberKey)
                    val name = if (mine) stringResource(R.string.chat_you) else memberName(m)
                    NetMemberRow(
                        name = name,
                        // Bild des Kontakts im Netz (bzw. das eigene) – bisher standen hier immer nur Initialen.
                        picture = memberPictures[m.memberKey],
                        colorKey = m.memberKey,
                        admin = m.admin,
                        moderator = m.moderator,
                        mine = mine,
                        busy = m.memberKey in running || opening == m.memberKey,
                        actions = NetMembers.actionsFor(options, mine, banned = false, admin = m.admin, moderator = m.moderator),
                        // Erst nach kurzem Hinsehen: Wer schnell durch eine große Gruppe wischt, holt nicht alle Bilder.
                        modifier = Modifier.onVisibilityChanged(minDurationMs = MEMBER_SEEN_MS, viewportBounds = viewport) { visible ->
                            shownMembers.update { if (visible) it + m.memberKey else it - m.memberKey }
                        },
                        onInfo = { nav.open(NetInfo(m.memberKey)) },
                        onMessage = { openChatWith(m.memberKey, name) },
                        // Rollen (Admin, Moderator) ohne Rückfrage (wie bei WhatsApp), Entfernen und Bannen mit.
                        onAction = { action ->
                            if (action in NetMembers.ROLE_ACTIONS) runAction(action, m.memberKey, name) else confirm = NetMemberConfirm(action, m.memberKey, name)
                        },
                    )
                }
                // Nur ein Teil der Liste ist da (große Matrix-Räume): wie viele fehlen – nicht während einer Suche.
                if (hidden > 0 && memberQuery.isBlank()) {
                    item(key = "more") {
                        Text(
                            pluralStringResource(R.plurals.net_member_more, hidden, hidden),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                        )
                    }
                }
            }
            // Eingeladene (Matrix): zählen nicht als Mitglieder; als Admin lässt sich die Einladung zurückziehen.
            if (group && invited.isNotEmpty()) {
                item(key = "invited") { NetSectionHeader(stringResource(R.string.net_member_invited_section, invited.size), null) }
                items(invited, key = { "i-" + it.key }) { inv ->
                    val name = inv.name.ifBlank { personByKey[inv.key]?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.net_unknown_contact) }
                    NetSideRow(
                        name = name,
                        detail = null,
                        banned = false,
                        actionLabel = stringResource(R.string.net_member_revoke).takeIf { options.revoke },
                        busy = inv.key in running,
                        onInfo = { nav.open(NetInfo(inv.key)) },
                        onAction = { runAction(NetMembers.KICK, inv.key, name, textAction = NetMembers.REVOKE) },
                    )
                }
            }
            if (group && bans.isNotEmpty()) {
                item(key = "banned") { NetSectionHeader(stringResource(R.string.net_member_banned_section, bans.size), stringResource(R.string.net_member_banned_hint)) }
                items(bans, key = { "b-" + it.memberKey }) { ban ->
                    val person = personByKey[ban.memberKey]
                    val name = ban.name.ifBlank { person?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.net_unknown_contact) }
                    val detail = person?.let { networks.identifiersOf(it) }?.firstOrNull()?.removePrefix("tel:")
                    NetSideRow(
                        name = name,
                        detail = detail,
                        banned = true,
                        actionLabel = stringResource(R.string.net_member_unban).takeIf { options.unban },
                        busy = ban.memberKey in running,
                        onInfo = { nav.open(NetInfo(ban.memberKey)) },
                        onAction = { runAction(NetMembers.UNBAN, ban.memberKey, name) },
                    )
                }
            }
        }
    }

    confirm?.let { c ->
        NetMemberConfirmDialog(
            confirm = c,
            groupName = title,
            reason = options.reason,
            onDismiss = { confirm = null },
            onConfirm = { reason ->
                confirm = null
                runAction(c.action, c.key, c.name, reason)
            },
        )
    }
}

/** So lange muss eine Teilnehmerzeile zu sehen sein, bevor ihr fehlendes Profilbild geholt wird (ms). */
private const val MEMBER_SEEN_MS = 250L

/** Telefonnummer lesbar („+49 170 1234567“) – nach den Regeln des Landes des Geräts. */
private fun formatPhone(number: String): String =
    runCatching { android.telephony.PhoneNumberUtils.formatNumber(number, java.util.Locale.getDefault().country) }.getOrNull() ?: number
