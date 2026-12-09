package eu.threedns.meshup.ui.chatlock

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.lock.ChatLockCode
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsRow
import eu.threedns.meshup.ui.components.SettingsSwitch
import eu.threedns.meshup.ui.home.ChatRow
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/**
 * „Gesperrte Chats“ (wie bei WhatsApp): die gesperrten Chats in der Reihenfolge der Chatliste, darunter ihre Einstellungen –
 * ausblenden und Geheimcode (nur auf diesem Gerät, lock.ChatLockPrefs). Erreichbar nur hinter der Sperre ([ChatLockGate]).
 * Langes Drücken wählt aus: entsperren, stummschalten, löschen. „Jetzt sperren“ schließt die Sitzung gleich wieder.
 */
@Composable
fun LockedChatsScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    // null = die Chatliste lädt noch: Ladeindikator statt „Keine gesperrten Chats“.
    val loadedChats by container.repository.sharedChatList.collectAsStateWithLifecycle(null)
    val chats = loadedChats.orEmpty()
    val locked = remember(chats) { chats.filter { it.conversation.locked } }
    val lockState by container.chatLocks.state.collectAsStateWithLifecycle()
    val networkNames by container.networks.networkNames.collectAsStateWithLifecycle()
    val voiceHeard by remember { container.repository.lastVoiceHeard() }.collectAsStateWithLifecycle(emptySet())
    val actions = rememberChatLockActions()
    val today = eu.threedns.meshup.ui.components.rememberToday()
    var selection by remember { mutableStateOf(setOf<String>()) }
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var codeDialog by rememberSaveable { mutableStateOf(false) }
    // „Jetzt sperren“: erst, wenn die Liste weg ist – sonst stünde während des Zurückgleitens die Sperre samt Abfrage davor.
    var lockOnExit by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { if (lockOnExit) container.appLock.lockChats() } }
    // Ausgewählte, die es nicht mehr gibt bzw. die nicht mehr gesperrt sind, fallen weg.
    val shown = selection.filterTo(HashSet()) { id -> locked.any { it.conversation.id == id } }

    BackHandler(enabled = shown.isNotEmpty()) { selection = emptySet() }

    Scaffold(
        topBar = {
            if (shown.isNotEmpty()) {
                val allMuted = locked.filter { it.conversation.id in shown }.all { it.conversation.muted }
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = { selection = emptySet() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.home_cancel)) }
                    },
                    title = { Text("${shown.size}") },
                    actions = {
                        IconButton(onClick = {
                            val ids = shown
                            actions.removeLock(ids) {
                                selection = emptySet()
                                scope.launch { snackbar.showSnackbar(Strings.plural(R.plurals.chatlock_unlocked_done, ids.size, ids.size)) }
                            }
                        }) { Icon(Icons.Outlined.LockOpen, pluralStringResource(R.plurals.chatlock_unlock_chats, shown.size)) }
                        IconButton(onClick = {
                            val ids = shown
                            scope.launch { ids.forEach { container.repository.setMuted(it, !allMuted) } }
                            selection = emptySet()
                        }) { Icon(Icons.AutoMirrored.Filled.VolumeOff, stringResource(if (allMuted) R.string.home_unmute else R.string.home_mute)) }
                        IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, stringResource(R.string.home_delete)) }
                    },
                )
            } else {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                    title = { Text(stringResource(R.string.chatlock_locked_chats)) },
                    actions = {
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.home_menu)) }
                            MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.chatlock_lock_now)) },
                                    leadingIcon = { Icon(Icons.Outlined.Lock, null) },
                                    onClick = {
                                        menu = false
                                        lockOnExit = true
                                        nav.back()
                                    },
                                )
                            }
                        }
                    },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            if (locked.isEmpty() && loadedChats == null) {
                item(key = "loading") { eu.threedns.meshup.ui.components.LoadingPlaceholder() }
            } else if (locked.isEmpty()) {
                item(key = "empty") {
                    Column(Modifier.fillMaxWidth().padding(24.dp)) {
                        Text(stringResource(R.string.chatlock_empty_title), style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(stringResource(R.string.chatlock_empty_text), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            items(locked, key = { it.conversation.id }) { row ->
                val id = row.conversation.id
                ChatRow(
                    row = row,
                    storyRing = null,
                    onStory = {},
                    online = false,
                    typing = null,
                    network = row.conversation.network?.takeIf { row.conversation.type == ConversationType.NETWORK }
                        ?.let { n -> networkNames[n] ?: n.replaceFirstChar { it.titlecase() } },
                    voiceHeard = row.conversation.lastMessageId in voiceHeard,
                    selected = id in shown,
                    today = today,
                    onClick = {
                        if (shown.isNotEmpty()) selection = if (id in shown) shown - id else shown + id else nav.open(Chat(id))
                    },
                    onLongClick = { selection = if (id in shown) shown - id else shown + id },
                )
            }
            item(key = "settings") {
                SettingsGroup(stringResource(R.string.chatlock_settings), footer = stringResource(R.string.chatlock_settings_footer)) {
                    SettingsSwitch(
                        stringResource(R.string.chatlock_hide),
                        stringResource(R.string.chatlock_hide_summary),
                        lockState.hidden,
                        icon = Icons.Outlined.VisibilityOff,
                    ) { on ->
                        when {
                            !on -> container.chatLocks.setHidden(false)
                            lockState.hasCode -> container.chatLocks.setHidden(true)
                            else -> codeDialog = true
                        }
                    }
                    SettingsRow(
                        stringResource(if (lockState.hasCode) R.string.chatlock_code_change else R.string.chatlock_code_set),
                        stringResource(R.string.chatlock_code_summary),
                        icon = Icons.Outlined.Password,
                        onClick = { codeDialog = true },
                    )
                    if (lockState.hasCode) {
                        SettingsRow(
                            stringResource(R.string.chatlock_code_remove),
                            stringResource(R.string.chatlock_code_remove_summary),
                            onClick = {
                                container.chatLocks.removeCode()
                                scope.launch { snackbar.showSnackbar(Strings.get(R.string.chatlock_code_removed)) }
                            },
                        )
                    }
                }
            }
        }
    }

    if (codeDialog) {
        SecretCodeDialog(onDismiss = { codeDialog = false }) { code ->
            codeDialog = false
            scope.launch {
                container.chatLocks.setCode(code)
                snackbar.showSnackbar(Strings.get(R.string.chatlock_code_saved))
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(pluralStringResource(R.plurals.home_delete_chats_title, shown.size, shown.size)) },
            text = { Text(stringResource(R.string.home_delete_chats_text)) },
            confirmButton = {
                TextButton(onClick = {
                    val ids = shown
                    confirmDelete = false
                    selection = emptySet()
                    scope.launch { ids.forEach { container.repository.deleteChat(it) } }
                }) { Text(stringResource(R.string.home_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.home_cancel)) } },
        )
    }
}

/**
 * Geheimcode festlegen: zweimal eingeben, mindestens [ChatLockCode.MIN_LENGTH] Zeichen. Danach sind die gesperrten Chats
 * ausgeblendet – erreichbar über den Code in der Suche der Chatliste.
 */
@Composable
private fun SecretCodeDialog(onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var code by rememberSaveable { mutableStateOf("") }
    var repeat by rememberSaveable { mutableStateOf("") }
    var tried by remember { mutableStateOf(false) }
    val tooShort = !ChatLockCode.valid(code)
    val mismatch = ChatLockCode.normalize(code) != ChatLockCode.normalize(repeat)
    val error = when {
        !tried -> null
        tooShort -> stringResource(R.string.chatlock_code_too_short, ChatLockCode.MIN_LENGTH)
        mismatch -> stringResource(R.string.chatlock_code_mismatch)
        else -> null
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chatlock_code_set)) },
        text = {
            Column {
                Text(stringResource(R.string.chatlock_code_hint, ChatLockCode.MIN_LENGTH), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.take(ChatLockCode.MAX_LENGTH * 2) },
                    label = { Text(stringResource(R.string.chatlock_code)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = repeat,
                    onValueChange = { repeat = it.take(ChatLockCode.MAX_LENGTH * 2) },
                    label = { Text(stringResource(R.string.chatlock_code_repeat)) },
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                tried = true
                if (!tooShort && !mismatch) onSave(code)
            }) { Text(stringResource(R.string.chatlock_code_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.home_cancel)) } },
    )
}
