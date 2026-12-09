package eu.threedns.meshup.ui.networks

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.AlternateEmail
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.RemoveModerator
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.networks.NetMembers
import eu.threedns.meshup.networks.Networks
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.components.MemberSheet
import eu.threedns.meshup.ui.components.MemberSheetAction
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsSegment
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.ui.contacts.ActionRow
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/*
 * Mitglieder einer Netz-Gruppe verwalten (Bridge-Link 1.14, networks.NetMembers) – Bausteine für die Netz-Info
 * (NetInfoScreen) und die Seite „Mitglieder hinzufügen“. Aussehen wie bei MeshUp-Gruppen (ui.group.GroupInfoScreen):
 * Menü am Mitglied mit Entfernen (Symbol) und Bannen (rot), Abschnitt der Gebannten mit Knopf, Rückfragen als Dialog.
 */

/** Eine Rückfrage vor dem Entfernen bzw. Bannen von [name] ([key] = x:-ID). */
data class NetMemberConfirm(val action: String, val key: String, val name: String)

/**
 * Teilnehmerzeile einer Netz-Gruppe mit Aktionen als Bottom Sheet ([MemberSheet], wie bei MeshUp-Gruppen): Antippen öffnet
 * es, wenn es Aktionen gibt ([actions]), sonst die Info; langes Drücken öffnet es immer – schon beim Halten, mit kurzem
 * Vibrieren. [busy] = eine Aktion läuft (Kreis statt „Admin“).
 */
@Composable
fun NetMemberRow(
    name: String,
    picture: String?,
    colorKey: String,
    admin: Boolean,
    mine: Boolean,
    busy: Boolean,
    actions: List<String>,
    modifier: Modifier = Modifier,
    /** Moderator laut Bridge (Matrix, Stufe 50 bis unter 100): Kennzeichen „Moderator“ statt „Admin“. */
    moderator: Boolean = false,
    onInfo: () -> Unit,
    onMessage: () -> Unit,
    onAction: (String) -> Unit,
) {
    val roleLabel = when {
        moderator -> stringResource(R.string.community_member_moderator)
        admin -> stringResource(R.string.net_info_admin)
        else -> null
    }
    var menu by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    Box {
        Row(
            modifier
                .fillMaxWidth()
                .combinedClickable(
                    enabled = !mine,
                    onClick = { if (actions.isNotEmpty() && !busy) menu = true else onInfo() },
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        menu = true
                    },
                )
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(picture, 40.dp, name = name, colorKey = colorKey)
            Spacer(Modifier.width(14.dp))
            Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            when {
                busy -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                roleLabel != null -> Text(roleLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }
        if (menu) {
            MemberSheet(
                name = name,
                subtitle = roleLabel,
                picture = picture,
                colorKey = colorKey,
                actions = buildList {
                    add(MemberSheetAction(stringResource(R.string.net_member_message, name), Icons.AutoMirrored.Outlined.Chat) { onMessage() })
                    add(MemberSheetAction(stringResource(R.string.group_view_info), Icons.Outlined.Info) { onInfo() })
                    // community.v1: Admins ernennen bzw. absetzen wie bei WhatsApp.
                    if (NetMembers.PROMOTE in actions) {
                        add(MemberSheetAction(stringResource(R.string.net_member_promote), Icons.Filled.AdminPanelSettings, enabled = !busy) { onAction(NetMembers.PROMOTE) })
                    }
                    if (NetMembers.DEMOTE in actions) {
                        add(MemberSheetAction(stringResource(R.string.net_member_demote), Icons.Filled.RemoveModerator, enabled = !busy) { onAction(NetMembers.DEMOTE) })
                    }
                    // Bridge-Link 1.30: Moderatoren (Matrix, Stufe 50) – entfernen, bannen, Nachrichten löschen, ohne Rechte zu vergeben.
                    if (NetMembers.SET_MODERATOR in actions) {
                        add(MemberSheetAction(stringResource(R.string.net_member_moderator), Icons.Filled.Shield, enabled = !busy) { onAction(NetMembers.SET_MODERATOR) })
                    }
                    if (NetMembers.UNSET_MODERATOR in actions) {
                        add(MemberSheetAction(stringResource(R.string.net_member_unmoderator), Icons.Filled.RemoveModerator, enabled = !busy) { onAction(NetMembers.UNSET_MODERATOR) })
                    }
                    if (NetMembers.KICK in actions) {
                        add(MemberSheetAction(stringResource(R.string.net_member_kick), Icons.Filled.PersonRemove, enabled = !busy) { onAction(NetMembers.KICK) })
                    }
                    if (NetMembers.BAN in actions) {
                        add(MemberSheetAction(stringResource(R.string.net_member_ban), Icons.Filled.Block, danger = true, enabled = !busy) { onAction(NetMembers.BAN) })
                    }
                },
                onDismiss = { menu = false },
            )
        }
    }
}

/** „Mitglieder hinzufügen“ über den Teilnehmern – rundes Symbol in der Farbe des Knopfs wie bei MeshUp-Gruppen. */
@Composable
fun NetAddMembersRow(onClick: () -> Unit) {
    NetIconRow(Icons.Filled.PersonAdd, stringResource(R.string.group_add_members), onClick)
}

@Composable
private fun NetIconRow(icon: ImageVector, title: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).background(MeshTheme.chat.fab, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = MeshTheme.chat.onFab)
        }
        Spacer(Modifier.width(14.dp))
        Text(title, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Abschnitt „Gebannt (n)“ bzw. „Eingeladen (n)“ mit Hinweis – darunter je Person eine [NetSideRow]. */
@Composable
fun NetSectionHeader(title: String, hint: String?) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Ein Gebannter (Sperrsymbol, „Entbannen“) bzw. Eingeladener (Briefsymbol, „Zurückziehen“): Name und – wenn ich darf – der
 * Knopf [actionLabel] (bzw. der Kreis, solange es läuft).
 */
@Composable
fun NetSideRow(
    name: String,
    detail: String?,
    banned: Boolean,
    actionLabel: String?,
    busy: Boolean,
    onInfo: () -> Unit,
    onAction: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onInfo)
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            if (banned) {
                Icon(Icons.Filled.Block, null, tint = MaterialTheme.colorScheme.error)
            } else {
                Icon(Icons.Outlined.MailOutline, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!detail.isNullOrBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        when {
            busy -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            actionLabel != null -> TextButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}

/**
 * Rückfrage wie bei WhatsApp: „Anna aus „Familie“ entfernen?“ bzw. „Anna bannen?“ mit Erklärung; in Netzen mit Bann
 * ([reason], etwa Matrix) mit einem freiwilligen Grund. [onConfirm] bekommt ihn (leer = keiner).
 */
@Composable
fun NetMemberConfirmDialog(confirm: NetMemberConfirm, groupName: String, reason: Boolean, onDismiss: () -> Unit, onConfirm: (String?) -> Unit) {
    var text by remember(confirm) { mutableStateOf("") }
    val ban = confirm.action == NetMembers.BAN
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (ban) stringResource(R.string.net_member_ban_title, confirm.name) else stringResource(R.string.net_member_kick_title, confirm.name, groupName))
        },
        text = if (ban || reason) {
            {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (ban) Text(stringResource(R.string.net_member_ban_text))
                    if (reason) {
                        if (ban) Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = text,
                            onValueChange = { text = it.filterNot { c -> c == '\n' }.take(NetMembers.MAX_REASON) },
                            label = { Text(stringResource(R.string.net_member_reason)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { onConfirm(NetMembers.cleanReason(text)) }),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        } else {
            null
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(NetMembers.cleanReason(text)) }) {
                if (ban) {
                    Text(stringResource(R.string.group_ban), color = MaterialTheme.colorScheme.error)
                } else {
                    Text(stringResource(R.string.group_remove))
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.group_cancel)) } },
    )
}

/**
 * „Mitglieder hinzufügen“ in einer Netz-Gruppe ([chatId] = App-ID): Kontakte des Netzes (NetCommand „contacts“) zum
 * Auswählen wie bei MeshUp-Gruppen, dazu – je nach Netz – per Telefonnummer bzw. Kennung. Jeder Gewählte geht einzeln
 * als `member invite` an die Bridge (WhatsApp fügt hinzu, Matrix lädt ein); was nicht klappt, bleibt ausgewählt.
 */
@Composable
fun NetAddMembersScreen(chatId: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val networks = container.networks
    val scope = rememberCoroutineScope()
    val repo = container.repository
    val conversation by remember(chatId) { repo.conversation(chatId) }.collectAsStateWithLifecycle(null)
    val conv = conversation?.takeIf { it.type == ConversationType.NETWORK }
    val members by remember(chatId) { repo.groupMembers(chatId) }.collectAsStateWithLifecycle(emptyList())
    val bans by remember(chatId) { repo.groupBans(chatId) }.collectAsStateWithLifecycle(emptyList())
    val bridges by remember { container.db.net().observeBridges() }.collectAsStateWithLifecycle(emptyList())
    val bridge = bridges.firstOrNull { it.key == conv?.bridgeKey }
    val network = conv?.network
    val networkName = rememberNetworkName(network)
    var contacts by remember { mutableStateOf<List<Networks.NetContact>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var query by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var identifierDialog by remember { mutableStateOf<Boolean?>(null) } // true = Telefonnummer, false = Kennung
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(conv?.bridgeKey, network) {
        val b = conv?.bridgeKey ?: return@LaunchedEffect
        loading = true
        error = null
        networks.contacts(b, network.orEmpty())
            .onSuccess { contacts = it }
            .onFailure { error = it.message }
        loading = false
    }
    val extFlow = remember(conv?.bridgeKey) { conv?.bridgeKey?.let { container.db.net().observeExtContacts(it) } ?: flowOf(emptyList()) }
    val ext by extFlow.collectAsStateWithLifecycle(emptyList())
    val avatars = remember(ext) { ext.associateBy { it.id } }
    // Wer schon drin bzw. gebannt ist, steht nicht zur Wahl; bei mehreren Bridges nur Kontakte dieses Netzes.
    val taken = remember(members, bans) { (members.map { it.memberKey } + bans.map { it.memberKey }).toSet() }
    val candidates = remember(conv, contacts, taken) { conv?.let { networks.memberCandidates(it, contacts, taken) }.orEmpty() }
    val shown = remember(candidates, query) {
        val q = query.trim().lowercase()
        val digits = q.filter { it.isDigit() }
        if (q.isEmpty()) {
            candidates
        } else {
            candidates.filter { c -> c.name.lowercase().contains(q) || digits.length >= 3 && c.identifiers.any { it.filter { d -> d.isDigit() }.contains(digits) } }
        }
    }
    val phone = bridge != null && network != null && networks.phoneLookup(bridge, network, ext)
    val byId = bridge != null && network != null && networks.idLookup(bridge, network)
    val idHint = if (bridge != null && network != null) networks.idHint(bridge, network) else null

    fun nameOf(key: String): String = contacts.firstOrNull { it.id == key }?.name ?: avatars[key]?.name?.takeIf { it.isNotBlank() } ?: eu.threedns.meshup.util.Strings.get(R.string.net_member_add_someone)

    fun addSelected() {
        val c = conv ?: return
        if (busy || selected.isEmpty()) return
        busy = true
        scope.launch {
            val failed = mutableListOf<String>()
            var firstError: String? = null
            for (key in selected) {
                networks.memberAction(c, key, NetMembers.INVITE, awaitState = false).onFailure {
                    failed += key
                    if (firstError == null) firstError = networks.memberFailedText(NetMembers.INVITE, nameOf(key), it.message)
                }
            }
            busy = false
            if (failed.isEmpty()) {
                nav.back()
            } else {
                selected = failed
                firstError?.let { snackbar.showSnackbar(it) }
            }
        }
    }

    fun addIdentifier(value: String) {
        val c = conv ?: return
        if (busy) return
        busy = true
        scope.launch {
            networks.inviteByIdentifier(c, value)
                .onSuccess { nav.back() }
                .onFailure { snackbar.showSnackbar(networks.memberFailedText(NetMembers.INVITE, value, it.message)) }
            busy = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.group_back)) } },
                title = {
                    Column {
                        Text(stringResource(R.string.group_add_members))
                        Text(
                            stringResource(R.string.net_new_chat_section, networkName) + if (selected.isNotEmpty()) " · " + stringResource(R.string.net_member_add_selected, selected.size) else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            if (selected.isNotEmpty() || busy) {
                FloatingActionButton(onClick = { addSelected() }, containerColor = MeshTheme.chat.fab, contentColor = MeshTheme.chat.onFab) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = MeshTheme.chat.onFab)
                    } else {
                        Icon(Icons.Filled.Check, stringResource(R.string.net_member_add_confirm))
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            item(key = "search") {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it.take(64) },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    placeholder = { Text(stringResource(R.string.net_member_add_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            // Per Nummer bzw. Kennung hinzufügen: als Gruppe wie in den Einstellungen.
            if (phone || byId) {
                item(key = "by-identifier") {
                    SettingsGroup(padTop = false, modifier = Modifier.padding(top = 4.dp)) {
                        if (phone) {
                            ActionRow(Icons.Filled.Dialpad, stringResource(R.string.net_member_add_phone), stringResource(R.string.net_new_chat_phone_subtitle, networkName)) {
                                if (!busy) identifierDialog = true
                            }
                        }
                        if (byId) {
                            ActionRow(Icons.Filled.AlternateEmail, stringResource(R.string.net_member_add_id, networkName), idHint ?: stringResource(R.string.net_new_chat_phone_subtitle, networkName)) {
                                if (!busy) identifierDialog = false
                            }
                        }
                    }
                }
            }
            when {
                loading -> item(key = "loading") {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.net_new_chat_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                error != null -> item(key = "error") {
                    Text(error.orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                }
                candidates.isEmpty() -> item(key = "none") {
                    Text(stringResource(R.string.net_member_add_none, networkName), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
                }
            }
            if (shown.isNotEmpty()) item(key = "contacts-gap") { Spacer(Modifier.height(16.dp)) }
            itemsIndexed(shown, key = { _, it -> it.id }) { index, c ->
                val checked = c.id in selected
                SettingsSegment(index, shown.size) {
                Row(
                    settingsItemSurface()
                        .clickable(enabled = !busy) { selected = if (checked) selected - c.id else selected + c.id }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box {
                        Avatar(avatars[c.id]?.avatarPath, AvatarList, name = c.name, colorKey = c.id)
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
                        Text(c.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val number = c.identifiers.firstOrNull { it.startsWith("tel:") }?.removePrefix("tel:")
                        Text(
                            number ?: stringResource(R.string.net_badge_via, networkName),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
                }
            }
        }
    }

    identifierDialog?.let { byPhone ->
        var value by remember(byPhone) { mutableStateOf("") }
        val ok = if (byPhone) value.count { it.isDigit() } >= 6 else value.trim().length >= 3
        val submit = {
            if (ok) {
                identifierDialog = null
                addIdentifier(if (byPhone) value.replace(" ", "") else value.trim())
            }
        }
        AlertDialog(
            onDismissRequest = { identifierDialog = null },
            title = { Text(if (byPhone) stringResource(R.string.net_member_add_phone) else stringResource(R.string.net_member_add_id, networkName)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        when {
                            byPhone -> stringResource(R.string.net_new_chat_phone_text)
                            idHint != null -> stringResource(R.string.net_new_chat_id_text_hint, networkName, idHint)
                            else -> stringResource(R.string.net_new_chat_id_text, networkName)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.size(8.dp))
                    OutlinedTextField(
                        value = value,
                        onValueChange = { v ->
                            value = if (byPhone) v.filter { it.isDigit() || it == '+' || it == ' ' }.take(24) else v.filterNot { it == '\n' }.take(255)
                        },
                        singleLine = true,
                        placeholder = { Text(if (byPhone) "+49 170 1234567" else idHint.orEmpty()) },
                        keyboardOptions = if (byPhone) {
                            KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Go)
                        } else {
                            KeyboardOptions(keyboardType = KeyboardType.Email, capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Go)
                        },
                        keyboardActions = KeyboardActions(onGo = { submit() }),
                    )
                }
            },
            confirmButton = { TextButton(enabled = ok, onClick = submit) { Text(stringResource(R.string.net_member_add_confirm)) } },
            dismissButton = { TextButton(onClick = { identifierDialog = null }) { Text(stringResource(R.string.group_cancel)) } },
        )
    }
}
