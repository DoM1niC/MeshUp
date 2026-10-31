package eu.threedns.meshup.ui.contacts

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.R
import eu.threedns.meshup.call.CallActivity
import eu.threedns.meshup.contact.ContactCard
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.networks.Networks
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.chat.ChatPickerTopBar
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.components.FastScroller
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsGroupTitle
import eu.threedns.meshup.ui.components.SettingsSegment
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.ui.discovery.addressBookItems
import eu.threedns.meshup.ui.discovery.rememberAddressBookUi
import eu.threedns.meshup.ui.nav.AddContact
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.SelectMembers
import eu.threedns.meshup.ui.networks.NetNewChatPage
import eu.threedns.meshup.ui.networks.NetNewChatUi
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/** Ein Reiter der Kontaktauswahl: MeshUp oder ein Netz einer Bridge (neuer Chat bzw. Anruf). */
private sealed interface ContactTab {
    val label: String

    /** Eindeutig auch bei zwei Bridges mit demselben Netz (zweimal „WhatsApp“). */
    val key: String

    data class Mesh(override val label: String) : ContactTab {
        override val key get() = "mesh"
    }

    data class Net(val ui: NetNewChatUi, override val label: String) : ContactTab {
        override val key get() = "net-" + ui.target?.bridgeKey + "-" + ui.target?.network
    }

    data class NetCall(val network: String, val targets: List<Networks.CallTarget>, override val label: String) : ContactTab {
        override val key get() = "call-$network"
    }
}

/** Platz unter den Listen für die schwebende Leiste (Höhe samt Abstand zum Rand). */
internal val NetBarSpace = 96.dp

/**
 * Kontaktauswahl — für einen neuen Chat oder einen Anruf. Mit Netzen über eine Bridge schwebt unten eine Leiste (Material 3
 * Expressive) mit einem Chip je Netz und der Suche daneben: Antippen oder Wischen wechselt, damit Hunderte Kontakte etwa bei
 * Matrix nicht unter den eigenen stehen. Beim Scrollen nach unten schrumpft sie auf den Such-Knopf, nach oben kommt sie
 * zurück. Die Suche filtert das gewählte Netz. Ohne Netze: wie bisher, mit der Lupe oben.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NewChatScreen(forCall: Boolean) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val saved by remember { container.repository.savedContacts() }.collectAsStateWithLifecycle(emptyList())
    // Anrufen: nie die Bridge selbst (sie ist kein Gesprächspartner) – ihre Kontakte stehen im Reiter ihres Netzes.
    val contacts = remember(saved, forCall) { if (forCall) saved.filter { !container.networks.isBridge(it.key) } else saved }
    // Anrufen: Netz-Einzelchats, die sich über ihre Bridge anrufen lassen (Stufe 3, nur Sprache), je Netz.
    val netCallTargets by container.networks.callTargets.collectAsStateWithLifecycle()
    val netCalls = if (forCall) netCallTargets else emptyList()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    // Netze über eine Bridge (nur mit gekoppelter Bridge und verbundenem Login): je Netz Kontakte und – wo es Nummern
    // gibt – „per Telefonnummer“.
    val netTargets = if (forCall) emptyList() else eu.threedns.meshup.ui.networks.rememberNetTargets()
    val netChats = netTargets.map { t ->
        androidx.compose.runtime.key(t.bridgeKey, t.network) {
            eu.threedns.meshup.ui.networks.rememberNetNewChat(
                t,
                onChat = { id -> nav.replace(Chat(id)) },
                onError = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
            )
        }
    }
    val tabs = buildList {
        add(ContactTab.Mesh(stringResource(R.string.contacts_tab_meshup)))
        // Nur Netze, in denen sich ein Chat beginnen lässt (Kontaktliste, Nummer, Kennung oder Suche im Netz, Bridge-Link 1.21).
        netChats.forEach { ui -> ui.target?.takeIf { it.newChat && ui.offers }?.let { add(ContactTab.Net(ui, it.name)) } }
        netCalls.groupBy { it.network.orEmpty() }.forEach { (network, targets) ->
            add(ContactTab.NetCall(network, targets, container.networks.displayName(network)))
        }
    }
    val pager = rememberPagerState { tabs.size }
    val current = tabs.getOrNull(pager.currentPage) ?: tabs.first()
    val withBar = tabs.size > 1
    // Schwebende Leiste: nach unten scrollen lässt sie auf den Such-Knopf schrumpfen, nach oben wächst sie wieder.
    var barExpanded by rememberSaveable { mutableStateOf(true) }
    val barScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < -BAR_SCROLL_SLOP) barExpanded = false else if (available.y > BAR_SCROLL_SLOP) barExpanded = true
                return Offset.Zero
            }
        }
    }
    val count = when (current) {
        is ContactTab.Mesh -> contacts.size
        is ContactTab.Net -> current.ui.contacts.size
        is ContactTab.NetCall -> current.targets.size
    }

    Scaffold(
        topBar = {
            Column {
                ChatPickerTopBar(
                    title = stringResource(if (forCall) R.string.contacts_start_call else R.string.contacts_select_contact),
                    selected = 0,
                    searching = searching,
                    query = query,
                    onQuery = { query = it },
                    onSearch = { searching = it },
                    onBack = { nav.back() },
                    subtitle = if (withBar) "${current.label} · " + pluralStringResource(R.plurals.contacts_count, count, count) else pluralStringResource(R.plurals.contacts_count, count, count),
                    // Mit Leiste liegt die Suche unten neben den Netzen.
                    searchAction = !withBar,
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(
            Modifier
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .fillMaxSize(),
        ) {
            val bottom = if (withBar) NetBarSpace else 24.dp
            HorizontalPager(
                pager,
                Modifier
                    .fillMaxSize()
                    .nestedScroll(barScroll),
                key = { tabs.getOrNull(it)?.key ?: it.toString() },
            ) { page ->
                when (val tab = tabs.getOrNull(page)) {
                    is ContactTab.Mesh -> MeshContactsPage(contacts, forCall, query, snackbar, bottom)
                    is ContactTab.Net -> NetNewChatPage(tab.ui, query, bottom = bottom)
                    is ContactTab.NetCall -> NetCallPage(tab, query, snackbar, bottom)
                    null -> Unit
                }
            }
            if (withBar) {
                HorizontalFloatingToolbar(
                    expanded = barExpanded || searching,
                    floatingActionButton = {
                        FloatingToolbarDefaults.VibrantFloatingActionButton(onClick = {
                            if (searching) {
                                searching = false
                                query = ""
                            } else {
                                searching = true
                            }
                        }) {
                            Icon(
                                if (searching) Icons.Filled.Close else Icons.Filled.Search,
                                stringResource(if (searching) R.string.chat_search_close else R.string.chat_search),
                            )
                        }
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                ) {
                    NetChips(tabs.map { it.label }, pager.currentPage) { i -> scope.launch { pager.animateScrollToPage(i) } }
                }
            }
        }
    }
}

/** Nach so vielen Pixeln Scrollen in eine Richtung schrumpft bzw. wächst die Leiste. */
private const val BAR_SCROLL_SLOP = 6f

/** Was neben der Chip-Reihe Platz braucht: Ränder, Such-Knopf, Abstand, Innenrand der Leiste. */
private val CHIPS_OUTSIDE = 128.dp

/** Weiches Ausblenden am Rand der Chip-Reihe. */
private val FADE = 24.dp

/**
 * Die Netze als Chips in der schwebenden Leiste: der gewählte gefüllt (Form und Farbe gleiten wie bei den Knöpfen von
 * Material 3 Expressive), die anderen schlicht. Bei vielen Netzen scrollt die Reihe – so breit, wie der Bildschirm neben
 * dem Such-Knopf zulässt, an den Rändern weich ausgeblendet, solange es dort weitergeht; der gewählte bleibt im Blick.
 * Namen statt Logos: Die App zeigt keine Marken der Netze (Plan „MeshUp-Bridges“ §7.5).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NetChips(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    // Platz neben dem Such-Knopf: Bildschirm minus Ränder (2 × 16), Knopf (56), Abstand und Innenrand der Leiste.
    val screen = with(density) { LocalWindowInfo.current.containerSize.width.toDp() }
    val maxWidth = (screen - CHIPS_OUTSIDE).coerceIn(120.dp, 480.dp)
    val starts = remember(labels) { IntArray(labels.size) }
    LaunchedEffect(selected) {
        // Gewählten Chip ins Bild holen (etwa nach dem Wischen zum letzten Netz).
        val x = starts.getOrNull(selected) ?: return@LaunchedEffect
        scroll.animateScrollTo((x - with(density) { 24.dp.roundToPx() }).coerceAtLeast(0))
    }
    Row(
        Modifier
            .widthIn(max = maxWidth)
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val fade = FADE.toPx()
                if (scroll.canScrollBackward) {
                    drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), endX = fade), size = Size(fade, size.height), blendMode = BlendMode.DstIn)
                }
                if (scroll.canScrollForward) {
                    drawRect(
                        Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - fade, endX = size.width),
                        topLeft = Offset(size.width - fade, 0f),
                        size = Size(fade, size.height),
                        blendMode = BlendMode.DstIn,
                    )
                }
            }
            .horizontalScroll(scroll)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        labels.forEachIndexed { i, label ->
            ToggleButton(
                checked = i == selected,
                onCheckedChange = { onSelect(i) },
                colors = ToggleButtonDefaults.colors(
                    containerColor = Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    checkedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                    checkedContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ),
                contentPadding = PaddingValues(horizontal = 14.dp),
                modifier = Modifier
                    .onPlaced { starts[i] = it.positionInParent().x.toInt() }
                    .semantics { role = Role.Tab },
            ) { Text(label, maxLines = 1) }
        }
    }
}

/**
 * Reiter „MeshUp“: oben die Aktionen (neue Gruppe, Kontakt hinzufügen, QR-Code, einladen) und Vorschläge aus dem
 * Adressbuch, darunter die eigenen Kontakte – ab [ContactLetters.FROM] nach Anfangsbuchstaben. Beim Suchen nur Treffer.
 */
@Composable
private fun MeshContactsPage(contacts: List<ContactEntity>, forCall: Boolean, query: String, snackbar: SnackbarHostState, bottom: Dp) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val peers by container.engine.peers.collectAsStateWithLifecycle()
    val online = peers.map { it.account }.toSet()
    val searching = query.isNotBlank()
    val addressBook = rememberAddressBookUi(active = !forCall) { scope.launch { snackbar.showSnackbar(it) } }
    val sections = remember(contacts, query) {
        val q = query.trim()
        val shown = if (q.isEmpty()) contacts else contacts.filter { it.displayName().contains(q, ignoreCase = true) }
        ContactLetters.sections(shown, from = if (q.isEmpty()) ContactLetters.FROM else Int.MAX_VALUE) { it.displayName() }
    }
    val all = stringResource(R.string.contacts_contacts)
    val list = rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = bottom)) {
        if (!forCall && !searching) {
            // Aktionen oben als Gruppe wie in den Einstellungen.
            item(key = "actions") {
                SettingsGroup(padTop = false, modifier = Modifier.padding(top = 8.dp)) {
                    ActionRow(Icons.Filled.Group, stringResource(R.string.contacts_new_group)) { nav.replace(SelectMembers()) }
                    ActionRow(Icons.Filled.PersonAdd, stringResource(R.string.contacts_add_contact), stringResource(R.string.contacts_add_contact_subtitle)) {
                        nav.replace(AddContact(scan = true))
                    }
                    ActionRow(Icons.Filled.QrCode2, stringResource(R.string.contacts_my_qr_code)) { nav.replace(AddContact(scan = false)) }
                    ActionRow(Icons.Filled.Share, stringResource(R.string.contacts_invite_friends), stringResource(R.string.contacts_share_invite_link)) {
                        shareInvitation(context, container)
                    }
                }
            }
            // Vorschläge aus dem Adressbuch (freiwillig, über das Verzeichnis der Mesh-Nodes).
            addressBookItems(addressBook)
        }
        if (sections.isEmpty()) {
            item(key = "empty") {
                if (!searching) SettingsGroupTitle(all)
                Text(
                    stringResource(if (searching) R.string.chat_search_no_results else R.string.contacts_no_contacts),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 32.dp, vertical = if (searching) 24.dp else 0.dp),
                )
            }
        }
        for ((letter, list) in sections) {
            item(key = "title-" + (letter ?: "all")) { SettingsGroupTitle(letter ?: all) }
            itemsIndexed(list, key = { _, it -> it.key }) { index, c ->
                SettingsSegment(index, list.size) {
                    MeshContactRow(c, online = c.key in online, forCall = forCall) {
                        if (forCall) {
                            val error = container.calls.startCall(c.key)
                            if (error != null) {
                                scope.launch { snackbar.showSnackbar(error) }
                            } else {
                                nav.back()
                                context.startActivity(CallActivity.intent(context, null))
                            }
                        } else {
                            scope.launch {
                                container.repository.startChat(c.key)
                                nav.replace(Chat(c.key))
                            }
                        }
                    }
                }
            }
        }
    }
    FastScroller(list, { ContactLetters.labelAt(sections, list.layoutInfo.totalItemsCount, it) }, Modifier.align(Alignment.TopEnd), bottom = bottom)
    }
}

@Composable
private fun MeshContactRow(c: ContactEntity, online: Boolean, forCall: Boolean, onClick: () -> Unit) {
    Row(
        settingsItemSurface()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Avatar(c.avatarPath, AvatarList, name = c.displayName(), colorKey = c.key)
            if (online) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(14.dp)
                        .background(MaterialTheme.colorScheme.surface, CircleShape)
                        .padding(2.dp)
                        .background(MeshTheme.chat.online, CircleShape),
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.displayName(), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (c.verified) {
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.Outlined.Verified, stringResource(R.string.contacts_verified), Modifier.size(16.dp), tint = MeshTheme.chat.online)
                }
            }
            Text(
                c.about.ifBlank { stringResource(if (online) R.string.contacts_nearby else R.string.contacts_default_about) },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (forCall) Icon(Icons.Outlined.Call, null, tint = MaterialTheme.colorScheme.primary)
    }
}

/** Reiter eines Netzes beim Anrufen: Einzelchats, die sich über die Bridge anrufen lassen – ab [ContactLetters.FROM] nach Buchstaben. */
@Composable
private fun NetCallPage(tab: ContactTab.NetCall, query: String, snackbar: SnackbarHostState, bottom: Dp) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sections = remember(tab.targets, query) {
        val q = query.trim()
        val shown = if (q.isEmpty()) tab.targets else tab.targets.filter { it.name.contains(q, ignoreCase = true) }
        ContactLetters.sections(shown, from = if (q.isEmpty()) ContactLetters.FROM else Int.MAX_VALUE) { it.name }
    }
    val all = stringResource(R.string.contacts_contacts)
    val list = rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = bottom)) {
        if (sections.isEmpty()) {
            item(key = "empty") {
                Text(
                    stringResource(R.string.chat_search_no_results),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 32.dp, vertical = 24.dp),
                )
            }
        }
        for ((letter, list) in sections) {
            item(key = "title-" + (letter ?: "all")) { SettingsGroupTitle(letter ?: all) }
            itemsIndexed(list, key = { _, it -> it.conversationId }) { index, t ->
                SettingsSegment(index, list.size) {
                    Row(
                        settingsItemSurface()
                            .clickable {
                                scope.launch {
                                    val error = container.calls.startNetCall(t.conversationId)
                                    if (error != null) {
                                        snackbar.showSnackbar(error)
                                    } else {
                                        nav.back()
                                        context.startActivity(CallActivity.intent(context, null))
                                    }
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(t.avatarPath, AvatarList, name = t.name, colorKey = t.peerKey)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(t.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                stringResource(R.string.net_call_action, tab.label),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(Icons.Outlined.Call, null, tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
    FastScroller(list, { ContactLetters.labelAt(sections, list.layoutInfo.totalItemsCount, it) }, Modifier.align(Alignment.TopEnd), bottom = bottom)
    }
}

@Composable
fun ActionRow(icon: ImageVector, title: String, subtitle: String? = null, onClick: () -> Unit) {
    val colors = MeshTheme.chat
    Row(
        settingsItemSurface()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(AvatarList)
                .background(colors.fab, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = colors.onFab) }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

fun myCard(container: AppContainer): ContactCard {
    val s = container.settings.settings.value
    return ContactCard(container.myKey, container.settings.profile.value.name, eu.threedns.meshup.mesh.NodeHints.advertised(s.meshNodesEnabled, s.meshNodes))
}

fun shareInvitation(context: Context, container: AppContainer) {
    val intent = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, myCard(container).toInvitation())
    context.startActivity(Intent.createChooser(intent, Strings.get(R.string.contacts_share_invitation)))
}
