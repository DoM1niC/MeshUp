package eu.threedns.meshup.ui.home

import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ChatListEntity
import eu.threedns.meshup.devices.ChatListSync
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.components.navigationBottom
import eu.threedns.meshup.ui.components.rememberSheetState
import eu.threedns.meshup.ui.nav.ChatListEdit
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import kotlinx.coroutines.launch

/*
 * „Eigene Listen“ der Chatliste (data.ChatLists) – Bausteine für die Chips über der Liste (ChatsTab), „Zu Liste hinzufügen“ in
 * der Auswahl (HomeScreen) und die Seite „Neue Liste erstellen“ (ChatListEditScreen). Am Computer dieselben Farben und Regeln
 * (desktop/src/renderer/chatlists.js).
 */

/** Farbton einer Liste (Name aus ChatListSync.COLORS) – hell wie dunkel derselbe, am Computer ebenso. */
fun chatListColor(name: String?): Color = when (ChatListSync.cleanColor(name)) {
    "teal" -> Color(0xFF0F9D93)
    "blue" -> Color(0xFF3478F6)
    "indigo" -> Color(0xFF5563DE)
    "purple" -> Color(0xFF8E57D4)
    "pink" -> Color(0xFFD9508E)
    "red" -> Color(0xFFD9483B)
    "orange" -> Color(0xFFE8772E)
    "amber" -> Color(0xFFD9A21B)
    "brown" -> Color(0xFF8D6E63)
    else -> Color(0xFF3A9D5D)
}

/** Name der Farbe für TalkBack. */
@StringRes
fun chatListColorName(name: String): Int = when (name) {
    "teal" -> R.string.chatlists_color_teal
    "blue" -> R.string.chatlists_color_blue
    "indigo" -> R.string.chatlists_color_indigo
    "purple" -> R.string.chatlists_color_purple
    "pink" -> R.string.chatlists_color_pink
    "red" -> R.string.chatlists_color_red
    "orange" -> R.string.chatlists_color_orange
    "amber" -> R.string.chatlists_color_amber
    "brown" -> R.string.chatlists_color_brown
    else -> R.string.chatlists_color_green
}

/** Text eines Listen-Chips: Emoji davor, falls gesetzt. */
fun ChatListEntity.label(): String = emoji?.takeIf { it.isNotBlank() }?.let { "$it $name" } ?: name

/** Bitte an die Chatliste von außen: diese Liste wählen (etwa gleich nach dem Erstellen). */
internal object ChatListRequests {
    val select = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
}

/** Farbpunkt einer Liste. */
@Composable
fun ChatListDot(color: Color, modifier: Modifier = Modifier, size: Int = 10) {
    Box(
        modifier
            .size(size.dp)
            .background(color, CircleShape),
    )
}

/**
 * Eingebauter Filter-Chip („Ungelesen“, „Favoriten“, „Gruppen“) bzw. Netz-Chip (WhatsApp, Signal … – mit [icon], einem neutralen
 * Netz-Symbol) wie ein FilterChip (M3 Expressive: gewählt mit Haken), aber mit langem Drücken: „Listen ordnen“ (alle Chips nach
 * „Alle“ gemeinsam, devices.ChatFilterOrder) und „Ausblenden“ – wieder einblenden lässt er sich auf der Seite „Listen ordnen“.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BuiltinFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    onOrder: () -> Unit,
    onHide: () -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Surface(
            shape = RoundedCornerShape(50),
            color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            // 48 dp Tippfläche wie die FilterChips daneben, der 32 dp hohe Chip mittig darin.
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .height(32.dp)
                .clip(RoundedCornerShape(50))
                .semantics {
                    role = Role.Tab
                    this.selected = selected
                }
                .combinedClickable(onClick = onClick, onLongClick = { menu = true }, onLongClickLabel = stringResource(R.string.chatlists_chip_menu)),
        ) {
            Row(Modifier.padding(start = if (selected || icon != null) 8.dp else 16.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                if (selected || icon != null) {
                    Icon(if (selected) Icons.Filled.Check else icon!!, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                }
                Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
        MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chatlists_order)) },
                leadingIcon = { Icon(Icons.Filled.DragHandle, null) },
                onClick = { menu = false; onOrder() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chatlists_hide)) },
                leadingIcon = { Icon(Icons.Outlined.VisibilityOff, null) },
                onClick = { menu = false; onHide() },
            )
        }
    }
}

/**
 * Chip einer eigenen Liste wie die übrigen Filter-Chips (M3 Expressive: gewählt mit Haken), dazu dezent in der Listenfarbe:
 * Punkt davor (ohne Emoji), gewählt eine Fläche in der Farbe. Langes Drücken öffnet „Liste bearbeiten“, „Listen ordnen“ (mit
 * [onOrder] – alle Chips nach „Alle“, auch mit nur einer Liste) und „Liste löschen“.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatListChip(list: ChatListEntity, selected: Boolean, onClick: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit, onOrder: (() -> Unit)? = null) {
    var menu by remember { mutableStateOf(false) }
    val color = chatListColor(list.color)
    val container = if (selected) {
        lerp(MaterialTheme.colorScheme.secondaryContainer, color, 0.28f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    Box {
        Surface(
            shape = RoundedCornerShape(50),
            color = container,
            contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            // Wie die FilterChips daneben: 48 dp Tippfläche, der 32 dp hohe Chip mittig darin – sonst stand er in der Zeile oben ab.
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .height(32.dp)
                .clip(RoundedCornerShape(50))
                .semantics {
                    role = Role.Tab
                    this.selected = selected
                }
                .combinedClickable(onClick = onClick, onLongClick = { menu = true }, onLongClickLabel = stringResource(R.string.chatlists_chip_menu)),
        ) {
            Row(Modifier.padding(start = if (selected || list.emoji.isNullOrBlank()) 10.dp else 12.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                if (selected) {
                    Icon(Icons.Filled.Check, null, Modifier.size(16.dp), tint = lerp(color, MaterialTheme.colorScheme.onSurface, 0.25f))
                    Spacer(Modifier.width(6.dp))
                } else if (list.emoji.isNullOrBlank()) {
                    ChatListDot(color, size = 8)
                    Spacer(Modifier.width(8.dp))
                }
                Text(list.label(), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chatlists_edit_title)) },
                leadingIcon = { Icon(Icons.Outlined.Edit, null) },
                onClick = { menu = false; onEdit() },
            )
            if (onOrder != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.chatlists_order)) },
                    leadingIcon = { Icon(Icons.Filled.DragHandle, null) },
                    onClick = { menu = false; onOrder() },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chatlists_delete), color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) },
                onClick = { menu = false; onDelete() },
            )
        }
    }
}

/** „+“ am Ende der Chips: „Neue Liste“. */
@Composable
internal fun NewChatListChip(onClick: () -> Unit) {
    val label = stringResource(R.string.chatlists_new)
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        // 48 dp Tippfläche wie die FilterChips, der Chip mittig darin (stand sonst nach oben ab).
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .height(32.dp)
            .width(44.dp)
            .clip(RoundedCornerShape(50))
            .semantics {
                contentDescription = label
                role = Role.Button
            }
            .clickable(onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(Icons.Filled.Add, null, Modifier.size(20.dp)) }
    }
}

/** „„Familie“ löschen?“ – die Chats bleiben, nur die Liste geht (auch auf den anderen eigenen Geräten). */
@Composable
internal fun DeleteChatListDialog(list: ChatListEntity, onDismiss: () -> Unit, onDeleted: () -> Unit = {}) {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chatlists_delete_title, list.name)) },
        text = { Text(stringResource(R.string.chatlists_delete_text)) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                scope.launch {
                    container.chatLists.delete(list.id)
                    onDeleted()
                }
            }) { Text(stringResource(R.string.chatlists_delete), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chatlists_cancel)) } },
    )
}

/**
 * „Zu Liste hinzufügen“ aus der Auswahl der Chatliste: alle Listen mit Häkchen (alle gewählten Chats darin; teils darin =
 * Strich), Antippen nimmt sie auf bzw. heraus – sofort, auf allen eigenen Geräten. Unten „Neue Liste“ mit den gewählten Chats.
 */
@Composable
internal fun AddToChatListSheet(chats: Set<String>, onDismiss: () -> Unit) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val lists by remember { container.chatLists.lists }.collectAsStateWithLifecycle(emptyList())
    val members by remember { container.chatLists.members }.collectAsStateWithLifecycle(emptyList())
    val inList = remember(members) { members.groupBy({ it.listId }, { it.conversationId }).mapValues { it.value.toSet() } }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSheetState()) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.navigationBottom)
                .padding(bottom = 12.dp),
        ) {
            Text(
                stringResource(R.string.chatlists_add_to_list),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            if (lists.isEmpty()) {
                Text(
                    stringResource(R.string.chatlists_no_lists),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
            }
            for (l in lists) {
                val there = inList[l.id].orEmpty()
                val count = chats.count { it in there }
                val state = when (count) {
                    0 -> ToggleableState.Off
                    chats.size -> ToggleableState.On
                    else -> ToggleableState.Indeterminate
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { scope.launch { container.chatLists.setChats(l.id, chats, on = state != ToggleableState.On) } }
                        .padding(start = 24.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (l.emoji.isNullOrBlank()) {
                        ChatListDot(chatListColor(l.color), size = 12)
                        Spacer(Modifier.width(16.dp))
                    }
                    Text(l.label(), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    androidx.compose.material3.TriStateCheckbox(state = state, onClick = null)
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        onDismiss()
                        nav.open(ChatListEdit(preselect = chats.toList()))
                    }
                    .padding(horizontal = 24.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Add, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(16.dp))
                Text(stringResource(R.string.chatlists_new), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

/** Unterzeile eines Chats in der Auswahl: Gruppe, Broadcast-Liste bzw. „über WhatsApp“. */
@Composable
internal fun chatKindLine(row: eu.threedns.meshup.data.db.ChatListRow, networkNames: Map<String, String>): String? {
    val c = row.conversation
    return when (c.type) {
        eu.threedns.meshup.data.db.ConversationType.GROUP -> stringResource(R.string.chatlists_kind_group)
        eu.threedns.meshup.data.db.ConversationType.BROADCAST -> stringResource(R.string.chatlists_kind_broadcast)
        eu.threedns.meshup.data.db.ConversationType.NETWORK -> {
            val n = c.network?.let { networkNames[it] ?: it.replaceFirstChar { ch -> ch.titlecase() } } ?: return null
            stringResource(if (c.peerKey == null) R.string.chatlists_kind_net_group else R.string.chatlists_kind_net, n)
        }
        else -> null
    }
}
