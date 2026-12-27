package eu.threedns.meshup.ui.networks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.DonutLarge
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PersonAddAlt
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.unit.Dp
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.ui.components.rememberWindowShape
import eu.threedns.meshup.ui.contacts.InfoRow
import eu.threedns.meshup.ui.contacts.InfoSwitch
import eu.threedns.meshup.ui.contacts.MediaStrip
import eu.threedns.meshup.ui.contacts.PillAction
import eu.threedns.meshup.ui.contacts.ProfileHeader
import eu.threedns.meshup.ui.contacts.ProfileTopBar
import eu.threedns.meshup.ui.contacts.ProfileTwoPane
import eu.threedns.meshup.ui.nav.MediaGallery
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.layout.LayoutBoundsHolder
import androidx.compose.ui.layout.layoutBounds
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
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
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.MemberSearchEmpty
import eu.threedns.meshup.ui.components.MemberSearchField
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.ImageViewer
import eu.threedns.meshup.ui.nav.StoryViewer
import eu.threedns.meshup.ui.stories.StoryOrPhotoMenu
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
    // Der Chat hinter dieser Info (dieser bzw. der Einzelchat mit dem Kontakt): Medien, markierte Nachrichten und die
    // MeshUp-Einstellungen des Chats (stumm, Favorit, Hintergrund, Sperre).
    val chat = conv ?: dm
    val chatId = chat?.id
    // Zahl und Vorschauleiste von „Medien, Links und Doks“: gezählt bzw. die neuesten – nicht alle Medien laden.
    val mediaTotal by remember(chatId) { chatId?.let { repo.mediaCount(it) } ?: flowOf(0) }.collectAsStateWithLifecycle(0)
    val thumbs by remember(chatId) { chatId?.let { repo.mediaStrip(it) } ?: flowOf(emptyList()) }.collectAsStateWithLifecycle(emptyList())
    val starred by remember(chatId) { chatId?.let { repo.starredCount(it) } ?: flowOf(0) }.collectAsStateWithLifecycle(0)
    var securityDialog by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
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
    // Info-Text des Kontakts („About“, bei Steam nur, solange er online ist: das Spiel) bzw. Beschreibung der Gruppe.
    val infoText = if (group) {
        conv.netTopic?.takeIf { it.isNotBlank() }
    } else {
        contactId?.let { eu.threedns.meshup.networks.NetPresenceRules.about(network, contact?.about, presence[it], settings) }?.takeIf { it.isNotBlank() }
    }
    // Einträge vor dem Suchfeld: Kopf, Info, Medien, Einstellungen, Community, Gruppeneinstellungen, Aktionen, „Teilnehmer“, „Mitglieder hinzufügen“.
    val searchIndex = listOf(true, infoText != null, true, true, community != null, groupSettings, true, true, options.invite).count { it }
    LaunchedEffect(memberQuery) {
        if (memberQuery.isNotEmpty() && searching) listState.scrollToItem(searchIndex)
    }
    // Große Gruppen: Die Bridge schickt höchstens 1000 Einträge, die Zahl aller kommt dazu (0 = keine Angabe).
    val memberCount = maxOf(conv?.netMemberCount ?: 0, members.size)
    val hidden = memberCount - members.size

    // Aufbau wie die Kontaktinfo eines MeshUp-Nutzers (ContactInfoScreen) bzw. die Gruppeninfo: großes Bild, Aktionen als
    // Pillen, Medienleiste, gruppierte Zeilen; im Querformat zweigeteilt. Dass es ein anderes Netz ist, sagen die Plakette
    // unter dem Namen und die Zeile zur Verschlüsselung.
    val twoPane = rememberWindowShape().twoPane
    val compact by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 520 } }
    val avatarPath = if (group) conv.avatarPath ?: communityAvatar else contact?.avatarPath
    val ring = storyRing.takeIf { storyKey != null }
    val header: @Composable (Dp?) -> Unit = { size ->
        ProfileHeader(
            bannerPath = null,
            avatarPath = avatarPath,
            group = group,
            name = title,
            colorKey = id,
            onAvatarClick = {
                when {
                    ring != null && avatarPath != null -> avatarMenu = true
                    ring != null && storyKey != null -> nav.open(StoryViewer(storyKey))
                    avatarPath != null -> nav.open(ImageViewer(avatarPath, title))
                }
            },
            avatarOverlay = {
                if (storyKey != null) {
                    StoryOrPhotoMenu(
                        expanded = avatarMenu,
                        onDismiss = { avatarMenu = false },
                        onStory = { nav.open(StoryViewer(storyKey)) },
                        onPhoto = { avatarPath?.let { nav.open(ImageViewer(it, title)) } },
                    )
                }
            },
            avatarSize = size,
            storyRing = ring,
        )
    }
    // Sprach- bzw. Videoanruf über die Bridge (Stufe 3/4) – im Einzelchat bzw. aus der Info eines Kontakts mit Einzelchat.
    val callChat = chat?.takeIf { callBridges.isNotEmpty() && networks.canCall(it) }
    fun call(video: Boolean) {
        val c = callChat ?: return
        val error = container.calls.startNetCall(c, video = video)
        if (error != null) scope.launch { snackbar.showSnackbar(error) } else context.startActivity(eu.threedns.meshup.call.CallActivity.intent(context, null))
    }

    Scaffold(
        topBar = {
            // Gruppen wie die MeshUp-Gruppeninfo mit Titelleiste; Kontakte wie die Kontaktinfo mit Leiste über dem Bild.
            if (group && !twoPane) {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                    title = { Text(stringResource(R.string.net_info_group)) },
                )
            }
        },
        containerColor = if (group) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val list: @Composable (Modifier) -> Unit = { listModifier ->
        LazyColumn(
            listModifier
                // Mit Tastatur (Suche in den Mitgliedern) wird die Liste kürzer – das Suchfeld bleibt zu sehen.
                .imePadding()
                .fillMaxSize()
                // Sichtbarer Teil der Liste: Darin gelten Teilnehmerzeilen als gezeigt (onVisibilityChanged).
                .layoutBounds(viewport),
            state = listState,
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            item(key = "head") {
                if (twoPane) Spacer(Modifier.height(16.dp)) else header(null)
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(title, fontSize = 26.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp))
                    Spacer(Modifier.height(4.dp))
                    // Der Hinweis auf das Netz: „über WhatsApp“.
                    NetBadge(networkName)
                    // Kennungen im Netz: Telefonnummer (formatiert) bzw. Benutzername – an der Stelle der MeshUp-Kennung.
                    val shown = phones + identifiers.filter { !it.startsWith("tel:") }.map { it.removePrefix("mailto:") }
                    if (shown.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            shown.joinToString(" · "),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 17.sp,
                            letterSpacing = 1.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 24.dp),
                        )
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
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    conv?.netKind?.takeIf { it == "channel" }?.let {
                        Text(stringResource(R.string.net_channel_read_only), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(16.dp))
                    // Wie bei MeshUp-Kontakten: Nachricht, Anrufen, Video, Suchen – Anrufe nur, wo Bridge und Chat sie können.
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!group) {
                            PillAction(Icons.AutoMirrored.Outlined.Chat, stringResource(R.string.contacts_message)) {
                                if (chat != null) nav.openChat(chat.id) else openChatWith(id, title)
                            }
                        }
                        if (callChat != null) {
                            PillAction(Icons.Outlined.Call, stringResource(R.string.contacts_call)) { call(video = false) }
                            if (networks.canVideoCall(callChat)) {
                                PillAction(Icons.Outlined.Videocam, stringResource(R.string.video_action)) { call(video = true) }
                            }
                        }
                        if (chat != null) {
                            PillAction(Icons.Outlined.Search, stringResource(R.string.contacts_search)) { nav.open(Chat(chat.id, search = true)) }
                        }
                        if (group && options.invite) {
                            PillAction(Icons.Outlined.PersonAddAlt, stringResource(R.string.group_add)) { nav.open(NetAddMembers(conv.id)) }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
            // Info-Text im Netz („About“) samt Datum bzw. Beschreibung der Gruppe laut Netz (NetChat.topic).
            if (infoText != null) {
                item(key = "about") {
                    SettingsGroup(padTop = false) {
                        val label = stringResource(if (group) R.string.net_info_description else R.string.net_info_about)
                        val date = (contact?.aboutAt ?: 0L).takeIf { !group && it > 0 }?.let { Format.date(it, withYear = true) }
                        InfoRow(Icons.Outlined.Info, infoText, if (date != null) "$label · $date" else label)
                    }
                }
            }
            if (chat != null) {
                item(key = "media") {
                    SettingsGroup(padTop = infoText != null) {
                        MediaStrip(thumbs, mediaTotal, onAll = { nav.open(MediaGallery(chat.id, title)) }) { m ->
                            if (m.kind == MessageKind.IMAGE) m.mediaPath?.let { nav.open(ImageViewer(it, title, m.id)) } else nav.open(MediaGallery(chat.id, title))
                        }
                        InfoRow(
                            Icons.Outlined.StarOutline,
                            stringResource(R.string.star_title),
                            if (starred > 0) "$starred" else stringResource(R.string.star_none),
                        ) { nav.open(eu.threedns.meshup.ui.nav.Starred(chat.id)) }
                    }
                }
            }
            item(key = "settings") {
                SettingsGroup(padTop = infoText != null || chat != null) {
                    if (chat != null) {
                        InfoSwitch(
                            Icons.Outlined.NotificationsOff,
                            stringResource(R.string.contacts_mute),
                            stringResource(R.string.contacts_mute_subtitle),
                            chat.muted,
                        ) { muted -> scope.launch { repo.setMuted(chat.id, muted) } }
                    }
                    // Status des Kontakts stummschalten – rein lokal, wie bei MeshUp-Kontakten.
                    if (storyKey != null && contact != null) {
                        InfoSwitch(
                            Icons.Outlined.DonutLarge,
                            stringResource(R.string.story_mute_status),
                            stringResource(R.string.story_mute_status_subtitle),
                            storyKey in settings.storyMuted,
                        ) { muted -> scope.launch { container.settings.setStoryMuted(storyKey, muted) } }
                    }
                    // Ehrliche Kennzeichnung an der Stelle von „Verschlüsselung“: keine Sicherheitsnummer, kein „verifiziert“.
                    InfoRow(
                        Icons.Outlined.Hub,
                        stringResource(R.string.net_security_title, networkName),
                        bridgeName?.let { stringResource(R.string.net_info_bridge, it) } ?: stringResource(R.string.net_badge_via, networkName),
                    ) { securityDialog = true }
                    if (conv != null) {
                        // Im Netz archiviert (MeshUp zeigt den Chat trotzdem in der Liste).
                        InfoSwitch(Icons.Outlined.Archive, stringResource(R.string.net_info_archived, networkName), null, conv.netArchived) {
                            scope.launch { networks.setChatArchived(conv, it) }
                        }
                    }
                    if (chat != null) {
                        InfoRow(
                            if (chat.favorite) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder,
                            stringResource(if (chat.favorite) R.string.contacts_remove_from_favorites else R.string.contacts_add_to_favorites),
                        ) { scope.launch { repo.setFavorite(chat.id, !chat.favorite) } }
                        // Hintergrund und Sperre gelten nur in MeshUp (nicht im Netz).
                        eu.threedns.meshup.ui.chatlock.ChatWallpaperInfoRow(chat.id, title)
                        eu.threedns.meshup.ui.chatlock.ChatLockInfoSwitch(chat.id)
                        // KI-Assistent in diesem Chat – nur, wenn er unter „Erweitert“ eingerichtet ist.
                        eu.threedns.meshup.ui.settings.AssistantChatRow(chat)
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
            if (chat != null) {
                item(key = "actions") {
                    if (conv != null) {
                        SettingsGroup {
                            InfoRow(Icons.Outlined.IosShare, stringResource(R.string.export_chat)) { chatExport.open() }
                        }
                    }
                    SettingsGroup {
                        val danger = MaterialTheme.colorScheme.error
                        InfoRow(Icons.Outlined.DeleteSweep, stringResource(R.string.contacts_clear_chat), tint = danger) { confirmClear = true }
                        if (netBlock.options.action) {
                            InfoRow(Icons.Outlined.Block, netBlockLabel(netBlock, withName = true), tint = danger) { if (!netBlock.busy) netBlock.toggle() }
                        }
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
        when {
            // Querformat zweigeteilt: links das Bild mit Zurück, rechts Name, Aktionen und Einträge.
            twoPane -> ProfileTwoPane(
                bar = { ProfileTopBar(title = title, avatarPath = avatarPath, colorKey = id, compact = false, group = group, onBack = { nav.back() }) },
                image = { header(it) },
                details = { list(Modifier) },
            )
            group -> list(Modifier.padding(padding).consumeWindowInsets(padding))
            // Kontakt: randlos wie die Kontaktinfo, die Leiste liegt über dem Bild und zeigt nach dem Scrollen Bild und Namen.
            else -> Box(Modifier.fillMaxSize()) {
                list(Modifier)
                ProfileTopBar(title = title, avatarPath = avatarPath, colorKey = id, compact = compact, onBack = { nav.back() })
            }
        }
    }

    if (securityDialog) {
        AlertDialog(
            onDismissRequest = { securityDialog = false },
            title = { Text(stringResource(R.string.net_security_title, networkName)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Bekannte Netze mit Betreiber (WhatsApp/Meta, Snapchat/Snap Inc.); sonst das Netz selbst.
                    val operator = eu.threedns.meshup.networks.Networks.operatorRes(network)?.let { stringResource(it) } ?: networkName
                    Text(stringResource(eu.threedns.meshup.networks.Networks.securityTextRes(network), networkName, operator), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.net_security_no_number), style = MaterialTheme.typography.bodyMedium)
                    bridgeName?.let { Text(stringResource(R.string.net_info_bridge, it), style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = { TextButton(onClick = { securityDialog = false }) { Text(stringResource(R.string.contacts_close)) } },
        )
    }
    if (confirmClear && chat != null) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.contacts_clear_chat_title)) },
            text = { Text(stringResource(R.string.contacts_clear_chat_text)) },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { repo.clearChat(chat.id) }
                    confirmClear = false
                }) { Text(stringResource(R.string.contacts_clear), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.contacts_cancel)) } },
        )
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
