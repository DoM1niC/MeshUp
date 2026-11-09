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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.graphicsLayer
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
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsNote
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import kotlinx.coroutines.launch

/** Höhe einer Zeile und Abstand dazwischen (wie in einer SettingsGroup) – daraus rechnet das Ziehen die Plätze. */
private val RowHeight = 64.dp
private val RowGap = 2.dp

/**
 * „Listen ordnen“ (langes Drücken auf einen Listen-Chip): die eigenen Listen untereinander, rechts je ein Ziehgriff. Gezogen
 * folgt die Liste dem Finger, die anderen weichen aus; beim Loslassen gilt die neue Reihenfolge sofort – hier, auf den anderen
 * eigenen Handys und am Computer (data.ChatLists.reorder, nur die verschobenen Listen bekommen eine neue Zahl). Mit TalkBack
 * gehen „Nach oben“ und „Nach unten“ als Aktionen der Zeile.
 */
@Composable
fun ChatListOrderScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val lists by remember { container.chatLists.lists }.collectAsStateWithLifecycle(null)
    val members by remember { container.chatLists.members }.collectAsStateWithLifecycle(emptyList())
    val counts = remember(members) { members.groupingBy { it.listId }.eachCount() }
    // Reihenfolge hier – während des Ziehens bzw. bis die Datenbank nachzieht, gilt sie statt der aus der Datenbank.
    var order by remember { mutableStateOf<List<String>>(emptyList()) }
    var dragId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val slot = with(LocalDensity.current) { (RowHeight + RowGap).toPx() }
    LaunchedEffect(lists) {
        val fresh = lists?.map { it.id } ?: return@LaunchedEffect
        if (dragId == null) order = fresh
    }
    val byId = remember(lists) { lists.orEmpty().associateBy { it.id } }
    val shownOrder = order.filter { it in byId }

    fun commit(next: List<String>) {
        order = next
        scope.launch { container.chatLists.reorder(next) }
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
            if (lists != null && shownOrder.isEmpty()) {
                SettingsGroup { SettingsNote(stringResource(R.string.chatlists_order_none)) }
                return@Column
            }
            val start = shownOrder.indexOf(dragId)
            val target = if (start >= 0) (start + Math.round(dragOffset / slot)).coerceIn(0, shownOrder.lastIndex) else -1
            SettingsGroup(footer = stringResource(R.string.chatlists_order_hint)) {
                shownOrder.forEachIndexed { index, id ->
                    val l = byId[id] ?: return@forEachIndexed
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
                        Row(
                            settingsItemSurface()
                                .zIndex(if (dragged) 1f else 0f)
                                .graphicsLayer {
                                    translationY = if (dragged) dragOffset else shown
                                    shadowElevation = lift.toPx()
                                }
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
                            Box(Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                                if (l.emoji.isNullOrBlank()) {
                                    ChatListDot(chatListColor(l.color), size = 12)
                                } else {
                                    Text(l.emoji, style = MaterialTheme.typography.titleMedium)
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(l.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val n = counts[id] ?: 0
                                Text(
                                    pluralStringResource(R.plurals.chatlists_order_count, n, n),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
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
                                    stringResource(R.string.chatlists_order_handle, l.name),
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
