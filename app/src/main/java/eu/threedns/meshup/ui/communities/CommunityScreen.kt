package eu.threedns.meshup.ui.communities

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
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.networks.NetCommunity
import eu.threedns.meshup.networks.Networks
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsGroupTitle
import eu.threedns.meshup.ui.components.SettingsRow
import eu.threedns.meshup.ui.components.SettingsSegment
import eu.threedns.meshup.ui.components.rememberToday
import eu.threedns.meshup.ui.home.title
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.CommunityAddGroups
import eu.threedns.meshup.ui.nav.ImageViewer
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.networks.NetBadge
import eu.threedns.meshup.ui.networks.rememberNetworkName
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/**
 * Seite einer Community ([id] = App-ID ihres Space): Bild (abgerundetes Quadrat), Name, Beschreibung, „Community · N Gruppen“
 * und „Gruppen in dieser Community“ – beigetretene (Antippen öffnet den Chat) und, mit community.v1, die übrigen laut Bridge
 * (community_groups): „Beitreten“ nur, wo das Netz es kann (bei WhatsApp nie – dort „am Handy beitreten“). Für Admins der
 * Community: „Gruppen hinzufügen“, „Community bearbeiten“ (Name, Beschreibung), Bild ändern bzw. entfernen (Antippen des
 * Bilds, 640 px JPEG per group_info) und am Menü einer Gruppe „Aus der Community entfernen“ (mit Rückfrage).
 */
@Composable
fun CommunityScreen(id: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val networks = container.networks
    val communities = networks.communities
    val spaces by remember { container.db.net().observeSpaces() }.collectAsStateWithLifecycle(emptyList())
    val rows by remember { container.repository.sharedChatList }.collectAsStateWithLifecycle(emptyList())
    val space = spaces.firstOrNull { it.id == id }
    val block = remember(spaces, rows, id) { NetCommunity.block(spaces, rows, id) }
    val bridges by remember { container.db.net().observeBridges() }.collectAsStateWithLifecycle(emptyList())
    val supported = networks.supportsCommunities(bridges.firstOrNull { it.key == space?.bridgeKey }, space?.network)
    val admin = space?.netSelfAdmin == true
    val manage = admin && supported
    val networkName = rememberNetworkName(space?.network)
    val today = rememberToday()
    val snackbar = remember { SnackbarHostState() }
    // Gruppen laut Bridge (auch nicht beigetretene) – null = nicht gefragt bzw. ohne community.v1.
    var remote by remember { mutableStateOf<List<NetCommunity.RemoteGroup>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var remoteError by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    val busy = remember { mutableStateOf(setOf<String>()) }
    // „Beitreten“ nur, wo das Netz es kann (bei WhatsApp nie – dann „am Handy beitreten“).
    var canJoin by remember { mutableStateOf(false) }
    var avatarMenu by remember { mutableStateOf(false) }
    // Bild der Community (Admins): zuschneiden, auf 640 px als JPEG verkleinern, per group_info setzen.
    val picker = eu.threedns.meshup.ui.settings.rememberImagePicker { _, bitmap ->
        val s = space ?: return@rememberImagePicker
        scope.launch {
            val base64 = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { eu.threedns.meshup.networks.NetCommunities.avatarBase64(bitmap) }
            val result = if (base64 == null) Result.failure(IllegalStateException(Strings.get(R.string.community_error_too_large))) else communities.setInfo(s, null, null, base64)
            result.onFailure { snackbar.showSnackbar(Strings.get(R.string.community_picture_failed, it.message.orEmpty())) }
        }
    }
    var editing by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<ConversationEntity?>(null) }
    LaunchedEffect(space?.id, supported, reload) {
        val s = space ?: return@LaunchedEffect
        if (!supported) return@LaunchedEffect
        canJoin = communities.canJoin(s)
        loading = true
        communities.groups(s)
            .onSuccess {
                remote = it
                remoteError = null
            }
            .onFailure { e -> if ((e as? Networks.CommandFailed)?.unsupported != true) remoteError = e.message }
        loading = false
    }
    val untitled = stringResource(R.string.home_group)
    val entries = remember(block, remote, untitled) { block?.let { NetCommunity.entries(it, remote, untitled) { r -> r.title() } }.orEmpty() }
    val name = space?.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.community_title)
    val groupCount = maxOf(entries.size, (block?.groups?.size ?: 0) + if (block?.announcements != null) 1 else 0)

    fun join(g: NetCommunity.RemoteGroup) {
        val s = space ?: return
        if (g.id in busy.value) return
        busy.value = busy.value + g.id
        scope.launch {
            communities.join(s, g)
                .onSuccess { chat ->
                    reload++
                    nav.open(Chat(chat))
                }
                .onFailure { e ->
                    if ((e as? Networks.CommandFailed)?.unsupported == true) canJoin = false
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
                    if (manage) IconButton(onClick = { editing = true }) { Icon(Icons.Filled.Edit, stringResource(R.string.community_edit)) }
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
                    Box {
                        CommunityAvatar(
                            avatar,
                            112.dp,
                            name,
                            id,
                            Modifier.clip(RoundedCornerShape(32.dp)).clickable(enabled = avatar != null || manage) {
                                if (manage) avatarMenu = true else avatar?.let { nav.open(ImageViewer(it, name)) }
                            },
                        )
                        // Admins: Bild ändern bzw. entfernen (group_info avatar), ansehen.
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
                                        scope.launch { communities.setInfo(space, null, null, "").onFailure { snackbar.showSnackbar(Strings.get(R.string.community_picture_failed, it.message.orEmpty())) } }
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
                    space?.netTopic?.let {
                        Spacer(Modifier.height(12.dp))
                        Text(it, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                    }
                }
            }
            if (admin) {
                item(key = "manage") {
                    SettingsGroup(footer = if (!supported) stringResource(R.string.community_manage_unavailable) else null) {
                        SettingsRow(stringResource(R.string.community_add_groups), icon = Icons.Outlined.GroupAdd, enabled = supported, onClick = { nav.open(CommunityAddGroups(id)) })
                        SettingsRow(stringResource(R.string.community_edit), icon = Icons.Filled.Edit, enabled = supported, onClick = { editing = true })
                    }
                }
            }
            item(key = "groups-title") { SettingsGroupTitle(stringResource(R.string.community_groups_section)) }
            itemsIndexed(entries, key = { _, e -> e.key }) { index, e ->
                SettingsSegment(index, entries.size) {
                    val row = e.row
                    when {
                        row != null -> {
                            var menu by remember { mutableStateOf(false) }
                            val removable = manage && !e.announcement
                            CommunityChatRow(
                                title = if (e.announcement) stringResource(R.string.community_announcements) else e.title,
                                row = row,
                                today = today,
                                leading = { if (e.announcement) AnnouncementIcon() else CommunityGroupAvatar(row, e.title, row.conversation.id) },
                                onClick = { nav.open(Chat(row.conversation.id)) },
                                onLongClick = if (removable) ({ menu = true }) else null,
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
                            CommunityChatRow(
                                title = if (e.announcement) stringResource(R.string.community_announcements) else e.title,
                                row = null,
                                today = today,
                                leading = { if (e.announcement) AnnouncementIcon() else CommunityGroupAvatar(null, e.title, e.key) },
                                subtitle = when {
                                    g.joined -> stringResource(R.string.community_joined_elsewhere)
                                    canJoin -> stringResource(R.string.community_not_joined)
                                    else -> stringResource(R.string.community_not_joined_hint, networkName)
                                },
                                trailing = if (!g.joined && canJoin && supported) {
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
        }
    }

    if (editing && space != null) {
        CommunityEditDialog(
            space = space,
            onDismiss = { editing = false },
            onSave = { newName, description ->
                editing = false
                scope.launch {
                    communities.setInfo(space, newName.takeIf { it != space.title }, description.takeIf { it != space.netTopic.orEmpty() })
                        .onFailure { snackbar.showSnackbar(Strings.get(R.string.community_edit_failed, it.message.orEmpty())) }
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
                        communities.unlink(s, group)
                            .onSuccess { reload++ }
                            .onFailure { snackbar.showSnackbar(Strings.get(R.string.community_remove_failed, groupName, it.message.orEmpty())) }
                    }
                }) { Text(stringResource(R.string.community_remove), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.community_cancel)) } },
        )
    }
}

/** „Community bearbeiten“: Name (mit Grenze des Netzes) und Beschreibung. */
@Composable
private fun CommunityEditDialog(space: ConversationEntity, onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    val max = NetCommunity.maxName(space.network)
    var name by remember(space.id) { mutableStateOf(space.title.orEmpty()) }
    var description by remember(space.id) { mutableStateOf(space.netTopic.orEmpty()) }
    val ok = NetCommunity.cleanName(name, space.network) != null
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
        confirmButton = { TextButton(enabled = ok, onClick = { onSave(NetCommunity.cleanName(name, space.network)!!, NetCommunity.cleanDescription(description)) }) { Text(stringResource(R.string.community_save)) } },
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
