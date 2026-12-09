package eu.threedns.meshup.ui.communities

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.CommunityInviteEntity
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.networks.CommunityFilter
import eu.threedns.meshup.networks.NetCommunity
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.rememberToday
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.ui.home.SearchHitRow
import eu.threedns.meshup.ui.home.SearchPill
import eu.threedns.meshup.ui.home.title
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.Community
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/**
 * Reiter „Communitys“ (Vorbild WhatsApp Web, im Gruppenstil der Einstellungen): je Community eine Gruppe – Kopf mit Bild (als
 * abgerundetes Quadrat) und Name, „Ankündigungen“ mit der letzten Nachricht, bis zu drei beigetretene Gruppen und „Alle
 * ansehen“ (die Seite der Community). Antippen einer Zeile öffnet den Chat. Ohne Communitys eine kurze Erklärung.
 *
 * Netz-Communitys und MeshUp-eigene (data.MeshCommunities) stehen hier mit denselben Bausteinen – die Übersicht hängt nur an
 * [NetCommunity.Block], nicht am Netz.
 */
@Composable
fun CommunitiesTab(vm: CommunitiesViewModel, canCreate: Boolean, onNew: () -> Unit, onMessage: (String) -> Unit = {}) {
    val nav = LocalNavigator.current
    val container = LocalContainer.current
    val blocks by vm.overview.collectAsStateWithLifecycle()
    val paired by vm.anyPaired.collectAsStateWithLifecycle()
    // Einladungen zu Communitys (data.CommunityInvites) oben – MeshUp und Matrix-Spaces über die Bridge.
    val invites by vm.invites.collectAsStateWithLifecycle()
    val contacts by remember { container.repository.savedContacts() }.collectAsStateWithLifecycle(emptyList())
    val contactByKey = remember(contacts) { contacts.associateBy { it.key } }
    val busy = remember { mutableStateOf(setOf<String>()) }
    val scope = rememberCoroutineScope()
    val today = rememberToday()
    fun answer(invite: CommunityInviteEntity, accept: Boolean) {
        if (invite.id in busy.value) return
        busy.value = busy.value + invite.id
        scope.launch {
            val error = if (accept) container.communityInvites.accept(invite.id) else container.communityInvites.decline(invite.id)
            busy.value = busy.value - invite.id
            when {
                error != null -> onMessage(error)
                accept -> onMessage(Strings.get(R.string.community_join_requested, invite.name))
                else -> onMessage(Strings.get(R.string.community_invites_declined_done))
            }
        }
    }
    // Suche und Filter-Chips (networks.CommunityFilter): Suchtext und Chip bleiben beim Wechsel der Reiter erhalten, der Chip
    // auch über Neustarts (wie der Filter der Chatliste) – einmal im Hintergrund gelesen. Gemerkt bleibt er auch, solange es
    // seine Communitys noch nicht gibt (die Übersicht lädt beim Start kurz); dann gilt nur „Alle“ (CommunityFilter.active).
    var query by rememberSaveable { mutableStateOf("") }
    var filterKey by rememberSaveable { mutableStateOf(CommunityFilter.ALL) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val filterPrefs = remember { context.applicationContext.getSharedPreferences(FILTER_PREFS, android.content.Context.MODE_PRIVATE) }
    var filterLoaded by rememberSaveable { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (filterLoaded) return@LaunchedEffect
        val saved = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { filterPrefs.getString(FILTER_KEY, null) }
        if (!filterLoaded) filterKey = saved ?: CommunityFilter.ALL
        filterLoaded = true
    }
    fun chooseFilter(key: String) {
        filterKey = key
        filterLoaded = true
        filterPrefs.edit().putString(FILTER_KEY, key).apply()
    }
    val networkNames by vm.networkNames.collectAsStateWithLifecycle()
    val netLabel = { n: String -> networkNames[n] ?: n.replaceFirstChar { it.titlecase() } }
    val sources = remember(blocks, networkNames) { CommunityFilter.sources(blocks, netLabel) }
    val active = CommunityFilter.active(filterKey, sources)
    // MeshUp-Communitys: auch Gruppen, in denen ich nicht bin (Community-Stand), werden gefunden.
    val unjoined by vm.unjoined.collectAsStateWithLifecycle()
    val shown = remember(blocks, active, query, unjoined) { CommunityFilter.apply(blocks, active, query, { it.title() }, unjoined) }
    val filtering = query.isNotBlank() || active != CommunityFilter.ALL
    val reset = {
        query = ""
        chooseFilter(CommunityFilter.ALL)
    }
    // Zurück leert nur die Suche – der gewählte Chip bleibt wie in der Chatliste.
    BackHandler(enabled = query.isNotEmpty()) { query = "" }
    // „Nachrichten in Communitys“: Treffer aus den Chats der Communitys des gewählten Chips (ab zwei Zeichen, gedrosselt).
    LaunchedEffect(query) { vm.messageQuery.value = query }
    val messageHits by vm.messageHits.collectAsStateWithLifecycle()
    val hitChats = remember(blocks, active) { CommunityFilter.chatIds(blocks.filter { CommunityFilter.passes(it, active) }) }
    val shownHits = if (query.trim().length < CommunityFilter.MIN_MESSAGE_QUERY) emptyList() else messageHits.filter { it.conversationId in hitChats }
    val loaded by vm.loaded.collectAsStateWithLifecycle()
    if (blocks.isEmpty() && invites.isEmpty()) {
        // Noch am Laden: Ladeindikator statt „Noch keine Communitys“, das sonst kurz aufblitzt.
        if (loaded) EmptyCommunities(paired, canCreate, onNew) else eu.threedns.meshup.ui.components.LoadingPlaceholder()
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        if (blocks.isNotEmpty()) {
            item(key = "search") { SearchPill(query, onFocus = {}, hint = stringResource(R.string.community_search_hint)) { query = it } }
        }
        // Chips ab zwei Communitys: „Alle“, „Ungelesen“ und – aus mehr als einer Quelle – „MeshUp“ und je Netz einer.
        if (blocks.size > 1) {
            val unreadBySource = CommunityFilter.unreadBySource(blocks)
            item(key = "filters") {
                val description = stringResource(R.string.community_filters)
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .padding(bottom = 4.dp)
                        .semantics { contentDescription = description },
                ) {
                    item(key = CommunityFilter.ALL) {
                        CommunityChip(stringResource(R.string.home_filter_all), active == CommunityFilter.ALL) { chooseFilter(CommunityFilter.ALL) }
                    }
                    item(key = CommunityFilter.UNREAD) {
                        val count = CommunityFilter.unreadCount(blocks)
                        val name = stringResource(R.string.home_filter_unread)
                        CommunityChip(if (count > 0) "$name $count" else name, active == CommunityFilter.UNREAD) {
                            chooseFilter(if (active == CommunityFilter.UNREAD) CommunityFilter.ALL else CommunityFilter.UNREAD)
                        }
                    }
                    items(sources, key = { it }) { key ->
                        val network = CommunityFilter.networkOf(key)
                        val name = if (network != null) netLabel(network) else stringResource(R.string.community_filter_mesh)
                        // Wie die Netz-Chips der Chatliste: mit der Zahl der Communitys mit Ungelesenem.
                        val count = unreadBySource[key] ?: 0
                        CommunityChip(
                            label = if (count > 0) "$name $count" else name,
                            selected = active == key,
                            icon = if (network != null) Icons.Outlined.Hub else Icons.Outlined.Groups,
                        ) { chooseFilter(if (active == key) CommunityFilter.ALL else key) }
                    }
                }
            }
        }
        if (invites.isNotEmpty() && query.isBlank()) {
            item(key = "invites") {
                CommunityInviteGroup(
                    invites = invites,
                    busy = busy.value,
                    nameOf = { i -> contactByKey[i.peerKey]?.displayName()?.takeIf { it.isNotBlank() } ?: i.peerName },
                    onAccept = { answer(it, accept = true) },
                    onDecline = { answer(it, accept = false) },
                )
            }
        }
        items(shown, key = { it.space.id }) { block ->
            val more = unjoined[block.space.id].orEmpty()
            val hits = remember(block, query, more) { CommunityFilter.hits(block, query, { it.title() }, more) }
            CommunityBlock(block, today, query, hits, onOpen = { nav.open(Community(block.space.id)) }, onChat = { nav.open(Chat(it)) })
        }
        if (blocks.isEmpty()) {
            item(key = "empty") { EmptyCommunities(paired, canCreate, onNew) }
        } else if (shown.isEmpty()) {
            item(key = "none") {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        stringResource(R.string.community_search_none),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    if (filtering) {
                        Spacer(Modifier.height(8.dp))
                        TextButton(onClick = reset) { Text(stringResource(R.string.community_filter_reset)) }
                    }
                }
            }
        }
        if (shownHits.isNotEmpty()) {
            item(key = "hits-title") {
                Text(
                    stringResource(R.string.community_search_messages),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
                )
            }
            items(shownHits, key = { "hit-" + it.id }) { hit -> SearchHitRow(hit, query, today) { nav.open(Chat(hit.conversationId, jumpTo = hit.id)) } }
        }
    }
}

/** Chip über der Übersicht wie „Alle“ in der Chatliste (M3 Expressive: gewählt mit Haken, sonst [icon]). */
@Composable
private fun CommunityChip(label: String, selected: Boolean, icon: ImageVector? = null, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        leadingIcon = when {
            selected -> {
                { Icon(Icons.Filled.Check, null, Modifier.size(16.dp)) }
            }
            icon != null -> {
                { Icon(icon, null, Modifier.size(16.dp)) }
            }
            else -> null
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

/**
 * Eine Community als Gruppe: Kopf, Ankündigungen, bis zu drei Gruppen, „Alle ansehen“. Beim Suchen ([query]) ist der Treffer im
 * Namen hervorgehoben; passen Gruppen ([hits]), stehen sie statt der neuesten da – nicht beigetretene mit „Nicht beigetreten“
 * (Antippen öffnet die Seite der Community).
 */
@Composable
private fun CommunityBlock(block: NetCommunity.Block, today: Long, query: String, hits: CommunityFilter.Hits?, onOpen: () -> Unit, onChat: (String) -> Unit) {
    val space = block.space
    val name = space.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.community_title)
    val count = block.groups.size + if (block.announcements != null) 1 else 0
    SettingsGroup {
        // Kopf: Bild, Name und „Community · 3 Gruppen“ – öffnet die Seite der Community.
        Row(
            settingsItemSurface()
                .clickable(onClick = onOpen)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CommunityAvatar(space.avatarPath, 48.dp, name, space.id)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(highlighted(name, query), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                // Aufgelöste MeshUp-Community (Grabstein): statt der Zahl der Hinweis.
                val dissolved = NetCommunity.isMesh(space) && !space.active
                Text(
                    if (dissolved) stringResource(R.string.community_dissolved) else stringResource(R.string.community_subtitle, pluralStringResource(R.plurals.community_groups_count, count, count)),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (dissolved) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        block.announcements?.let { a ->
            CommunityChatRow(
                title = stringResource(R.string.community_announcements),
                row = a,
                today = today,
                leading = { AnnouncementIcon() },
                onClick = { onChat(a.conversation.id) },
            )
        }
        (hits?.groups ?: block.preview).forEach { r ->
            val title = r.title()
            CommunityChatRow(title = title, row = r, today = today, leading = { CommunityGroupAvatar(r, title, r.conversation.id) }, onClick = { onChat(r.conversation.id) }, highlight = query)
        }
        hits?.unjoined?.forEach { g ->
            CommunityChatRow(
                title = g.name,
                row = null,
                today = today,
                leading = { CommunityGroupAvatar(null, g.name, g.id, path = g.avatar) },
                subtitle = stringResource(if (g.pending) R.string.community_join_pending else R.string.community_not_joined),
                onClick = onOpen,
                highlight = query,
            )
        }
        Row(
            settingsItemSurface()
                .clickable(onClick = onOpen)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(22.dp))
            Text(stringResource(R.string.community_view_all), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/**
 * Noch keine Communitys: kurze Erklärung; mit gekoppelter Bridge der Hinweis, dass ihre hier erscheinen, und – wenn ein Netz
 * es kann – „Neue Community“.
 */
@Composable
private fun EmptyCommunities(paired: Boolean, canCreate: Boolean, onNew: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(48.dp))
        Icon(Icons.Outlined.Groups, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.community_empty_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.community_empty_text), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (paired) {
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.community_empty_networks), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (canCreate) {
            Spacer(Modifier.height(20.dp))
            Button(onClick = onNew, colors = ButtonDefaults.buttonColors(containerColor = MeshTheme.chat.fab, contentColor = MeshTheme.chat.onFab)) {
                Text(stringResource(R.string.community_new))
            }
        }
    }
}

/** Gemerkter Chip des Reiters (SharedPreferences, wie „chat_list“ der Chatliste). */
private const val FILTER_PREFS = "communities"
private const val FILTER_KEY = "filter"
