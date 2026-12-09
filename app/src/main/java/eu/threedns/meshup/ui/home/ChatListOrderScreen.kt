package eu.threedns.meshup.ui.home

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.MarkChatUnread
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.devices.ChatFilterOrder
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import kotlinx.coroutines.launch

/** Höhe einer Zeile und Abstand dazwischen (wie in einer SettingsGroup) – daraus rechnet das Ziehen die Plätze. */
private val RowHeight = 64.dp
private val RowGap = 2.dp

/** Symbol eines eingebauten Filters auf dieser Seite. */
private fun builtinIcon(filter: ChatFilter): ImageVector = when (filter) {
    ChatFilter.UNREAD -> Icons.Outlined.MarkChatUnread
    ChatFilter.FAVORITES -> Icons.Outlined.FavoriteBorder
    else -> Icons.Outlined.Groups
}

/**
 * „Listen ordnen“ wie bei WhatsApp (langes Drücken auf einen Chip außer „Alle“, ⋮-Menü der Chatliste): alle Chips nach
 * „Alle“ untereinander – „Ungelesen“, „Favoriten“, „Gruppen“, die Netze mit Chats (WhatsApp, Signal … – neutrales Netz-Symbol,
 * keine fremden Logos) und die eigenen Listen in ihrer gemeinsamen Reihenfolge (devices.ChatFilterOrder), rechts je ein
 * Ziehgriff. Gezogen folgt die Zeile dem Finger, die anderen weichen aus; beim Loslassen gilt die neue Reihenfolge sofort –
 * hier, auf den anderen eigenen Handys und am Computer (data.ChatLists.reorderFilters, nur die verschobenen bekommen eine neue
 * Zahl). Eingebaute und Netze tragen ein Auge zum Aus- und Einblenden; ausgeblendete stehen blass hier, aber nicht über der
 * Chatliste – beim Netz nur der Chip, seine Chats bleiben unter „Alle“. Mit TalkBack gehen „Nach oben“ und „Nach unten“ als
 * Aktionen der Zeile.
 */
@Composable
fun ChatListOrderScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val lists by remember { container.chatLists.lists }.collectAsStateWithLifecycle(null)
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val members by remember { container.chatLists.members }.collectAsStateWithLifecycle(emptyList())
    val counts = remember(members) { members.groupingBy { it.listId }.eachCount() }
    // Netze mit Chats (nur sie haben einen Chip), ihre Namen und je Netz die Zahl der Chats in der Chatliste (ohne gesperrte und
    // archivierte).
    val networks by remember { container.chatLists.networks }.collectAsStateWithLifecycle(null)
    val networkNames by container.networks.networkNames.collectAsStateWithLifecycle()
    val rows by remember { container.repository.sharedChatList }.collectAsStateWithLifecycle(emptyList())
    val netCounts = remember(rows) {
        rows.filter { it.conversation.type == eu.threedns.meshup.data.db.ConversationType.NETWORK && !it.conversation.locked && !it.conversation.archived }
            .groupingBy { it.conversation.network.orEmpty() }.eachCount()
    }
    val hidden = settings.chatFiltersHidden
    // Reihenfolge hier – während des Ziehens bzw. bis Datenbank und Einstellungen nachziehen, gilt sie statt der gespeicherten.
    var order by remember { mutableStateOf<List<String>>(emptyList()) }
    var dragId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val slot = with(LocalDensity.current) { (RowHeight + RowGap).toPx() }
    val fresh = remember(lists, settings.chatFilterPositions, networks) {
        val l = lists
        val n = networks
        if (l == null || n == null) null else ChatFilterOrder.order(l.map { it.id to it.position }, settings.chatFilterPositions, n)
    }
    LaunchedEffect(fresh) {
        if (fresh != null && dragId == null) order = fresh
    }
    val byId = remember(lists) { lists.orEmpty().associateBy { it.id } }
    val shownOrder = order.filter { key -> key in byId || ChatFilterOrder.isBuiltin(key) || ChatFilterOrder.networkOf(key)?.let { it in networks.orEmpty() } == true }

    fun commit(next: List<String>) {
        order = next
        scope.launch { container.chatLists.reorderFilters(next) }
    }

    val currentOrder by rememberUpdatedState(shownOrder)

    fun drop() {
        val id = dragId ?: return
        val now = currentOrder
        val from = now.indexOf(id)
        if (from >= 0) {
            val to = (from + Math.round(dragOffset / slot)).coerceIn(0, now.lastIndex)
            if (to != from) commit(now.toMutableList().apply { add(to, removeAt(from)) })
        }
        dragId = null
        dragOffset = 0f
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = { Text(stringResource(R.string.chatlists_order)) },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState(), enabled = dragId == null),
        ) {
            if (shownOrder.isEmpty()) return@Column
            val start = shownOrder.indexOf(dragId)
            val target = if (start >= 0) (start + Math.round(dragOffset / slot)).coerceIn(0, shownOrder.lastIndex) else -1
            SettingsGroup(footer = stringResource(R.string.chatlists_order_hint)) {
                shownOrder.forEachIndexed { index, id ->
                    val builtin = ChatFilter.ofKey(id)
                    val network = ChatFilterOrder.networkOf(id)
                    val list = byId[id]
                    if (builtin == null && network == null && list == null) return@forEachIndexed
                    key(id) {
                        val dragged = index == start
                        val shift = when {
                            start < 0 || dragged -> 0f
                            index in start + 1..target -> -slot
                            index in target until start -> slot
                            else -> 0f
                        }
                        val shown = if (start >= 0 && !dragged) animateFloatAsState(shift, label = "shift").value else 0f
                        val lift by animateDpAsState(if (dragged) 6.dp else 0.dp, label = "lift")
                        val up = stringResource(R.string.chatlists_order_up)
                        val down = stringResource(R.string.chatlists_order_down)
                        val name = when {
                            builtin != null -> stringResource(builtin.label)
                            network != null -> networkNames[network] ?: network.replaceFirstChar { it.titlecase() }
                            else -> list!!.name
                        }
                        val fixed = builtin != null || network != null
                        val off = fixed && id in hidden
                        Row(
                            // Verschieben VOR der Fläche (settingsItemSurface schneidet mit clip auf die Zeile zu): sonst blieb
                            // die Fläche stehen und der verschobene Inhalt wurde an der alten Stelle abgeschnitten – beim Ziehen
                            // standen nur leere Felder da.
                            Modifier
                                .zIndex(if (dragged) 1f else 0f)
                                .graphicsLayer {
                                    translationY = if (dragged) dragOffset else shown
                                    shadowElevation = lift.toPx()
                                    shape = RoundedCornerShape(4.dp)
                                }
                                .then(settingsItemSurface())
                                .height(RowHeight)
                                .semantics {
                                    customActions = buildList {
                                        if (index > 0) add(CustomAccessibilityAction(up) { commit(shownOrder.toMutableList().apply { add(index - 1, removeAt(index)) }); true })
                                        if (index < shownOrder.lastIndex) add(CustomAccessibilityAction(down) { commit(shownOrder.toMutableList().apply { add(index + 1, removeAt(index)) }); true })
                                    }
                                }
                                .padding(start = 20.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // Ausgeblendete blass – sie stehen nicht über der Chatliste.
                            Row(Modifier.weight(1f).alpha(if (off) 0.55f else 1f), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                                    when {
                                        builtin != null -> Icon(builtinIcon(builtin), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        // Neutrales Netz-Symbol wie am Chip – keine fremden Logos.
                                        network != null -> Icon(Icons.Outlined.Hub, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        list!!.emoji.isNullOrBlank() -> ChatListDot(chatListColor(list.color), size = 12)
                                        else -> Text(list.emoji, style = MaterialTheme.typography.titleMedium)
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        when {
                                            // Beim Netz klar sagen: nur der Chip ist weg, die Chats nicht.
                                            off && network != null -> stringResource(R.string.chatlists_order_net_hidden)
                                            off -> stringResource(R.string.chatlists_order_hidden)
                                            builtin != null -> stringResource(R.string.chatlists_order_preset)
                                            network != null -> (netCounts[network] ?: 0).let { n ->
                                                if (n > 0) pluralStringResource(R.plurals.chatlists_order_net_count, n, n) else stringResource(R.string.chatlists_order_network)
                                            }
                                            else -> (counts[id] ?: 0).let { n -> pluralStringResource(R.plurals.chatlists_order_count, n, n) }
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        // Eine Zeile: Die Zeilen sind gleich hoch (das Ziehen rechnet damit).
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            // Auge: eingebaute und Netze aus- bzw. einblenden (eigene Listen löscht man über ihr Menü).
                            if (fixed) {
                                IconToggleButton(
                                    checked = !off,
                                    onCheckedChange = { show -> scope.launch { container.chatLists.setFilterHidden(id, !show) } },
                                ) {
                                    Icon(
                                        if (off) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                        stringResource(R.string.chatlists_order_show, name),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Box(
                                Modifier
                                    .size(48.dp)
                                    .pointerInput(id) {
                                        detectDragGestures(
                                            onDragStart = { dragId = id; dragOffset = 0f },
                                            onDragEnd = { drop() },
                                            onDragCancel = { drop() },
                                        ) { change, amount ->
                                            if (dragId != id) return@detectDragGestures
                                            change.consume()
                                            val now = currentOrder
                                            val from = now.indexOf(id)
                                            dragOffset = (dragOffset + amount.y).coerceIn(-from * slot, (now.lastIndex - from) * slot)
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Filled.DragHandle,
                                    stringResource(R.string.chatlists_order_handle, name),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
