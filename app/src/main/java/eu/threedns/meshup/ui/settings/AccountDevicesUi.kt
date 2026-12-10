package eu.threedns.meshup.ui.settings

import eu.threedns.meshup.ui.components.navigationBottom
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.TabletAndroid
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.devices.ListedDevice
import eu.threedns.meshup.devices.OwnDeviceNote
import eu.threedns.meshup.devices.PairCode
import eu.threedns.meshup.devices.PairContent
import eu.threedns.meshup.devices.PairProtocol
import eu.threedns.meshup.devices.PairingManager
import eu.threedns.meshup.devices.PairingPrimary
import eu.threedns.meshup.lock.LockPrompt
import eu.threedns.meshup.mesh.ConnectedPeer
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.limitTo
import eu.threedns.meshup.ui.components.prefilled
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/** Warum eine Kopplung nicht klappte – für Meldungen auf beiden Geräten. */
@Composable
fun pairReasonText(reason: Int): String = stringResource(
    when (reason) {
        PairProtocol.Reason.DECLINED -> R.string.pair_reason_declined
        PairProtocol.Reason.NOT_PRIMARY -> R.string.pair_reason_not_primary
        PairProtocol.Reason.LIMIT -> R.string.pair_reason_limit
        PairProtocol.Reason.REVOKED -> R.string.pair_reason_revoked
        PairProtocol.Reason.FOREIGN -> R.string.pair_reason_foreign
        PairProtocol.Reason.TIMEOUT -> R.string.pair_reason_timeout
        PairProtocol.Reason.DISCONNECTED -> R.string.pair_reason_disconnected
        PairProtocol.Reason.NEWER_VERSION -> R.string.pair_reason_newer
        PairProtocol.Reason.NO_SPACE -> R.string.pair_reason_space
        PairProtocol.Reason.CANCELLED -> R.string.pair_reason_cancelled
        PairProtocol.Reason.RELAY_ONLY -> R.string.pair_reason_relay_only
        PairProtocol.Reason.PAUSED -> R.string.pair_reason_paused
        PairingManager.UNREACHABLE -> R.string.pair_reason_unreachable
        else -> R.string.pair_reason_failed
    },
)

/** Grund, warum ein Konto-Umzug nicht ging oder abbrach (eigene Gründe des Umzugs, sonst wie beim Koppeln). */
@Composable
fun moveReasonText(reason: Int): String = when (reason) {
    eu.threedns.meshup.devices.MoveProtocol.WRONG_NUMBER -> stringResource(R.string.move_reason_wrong_number)
    eu.threedns.meshup.devices.MoveProtocol.BUSY -> stringResource(R.string.move_reason_busy)
    eu.threedns.meshup.devices.MoveProtocol.OTHER_ACCOUNT -> stringResource(R.string.move_reason_other_account)
    PairProtocol.Reason.NOT_PRIMARY -> stringResource(R.string.move_reason_not_primary)
    eu.threedns.meshup.devices.MoveManager.BUSY_HERE -> stringResource(R.string.move_reason_busy_here)
    eu.threedns.meshup.devices.MoveManager.BACKUP_RUNNING -> stringResource(R.string.move_reason_backup)
    eu.threedns.meshup.devices.MoveManager.UNREACHABLE -> stringResource(R.string.move_reason_unreachable)
    else -> pairReasonText(reason)
}

/**
 * Gescannter oder geöffneter Kopplungscode eines neuen Handys: am Hauptgerät koppeln, an einem Zweitgerät nur der
 * Hinweis „Am Hauptgerät hinzufügen“.
 */
fun startPhonePairing(container: AppContainer, code: PairCode, onNotPrimary: () -> Unit) {
    if (!container.local.isPrimary) onNotPrimary() else container.pairing.startAdd(code)
}

/**
 * Eigene Handys und Tablets unter Verknüpfte Geräte (Mehrgeräte): Name, Art, hinzugefügt am, zuletzt aktiv; antippen
 * zum Umbenennen (nur hier) und Entfernen (am Hauptgerät) bzw. Abmelden (dieses Zweitgerät). Erscheint, sobald das
 * Konto mehr als ein Gerät hat (bzw. auf einem Zweitgerät) – mit [always] auch mit nur diesem Handy (Seite „Mehrere Handys“).
 */
@Composable
fun AccountDevicesSection(snackbar: SnackbarHostState, always: Boolean = false) {
    val container = LocalContainer.current
    val local = container.local
    val devices by remember { container.deviceLists.observe(local.accountId) }.collectAsStateWithLifecycle(emptyList())
    val notes by container.ownDeviceNotes.notes.collectAsStateWithLifecycle(emptyMap())
    val peers by container.engine.peers.collectAsStateWithLifecycle()
    if (!always && devices.size <= 1 && local.isPrimary) return
    val scope = rememberCoroutineScope()
    var details by remember { mutableStateOf<String?>(null) }
    var rename by remember { mutableStateOf<String?>(null) }
    var remove by remember { mutableStateOf<String?>(null) }
    var leave by remember { mutableStateOf(false) }
    var makePrimary by remember { mutableStateOf<String?>(null) }
    val handoverPending by container.handover.pending.collectAsStateWithLifecycle()
    val connected = peers.map { it.key }.toSet()
    // Hauptgerät zuerst, dieses Gerät danach, sonst nach Aufnahme.
    val sorted = devices.sortedWith(compareByDescending<ListedDevice> { it.primary }.thenByDescending { it.key == local.deviceId }.thenBy { it.addedAt })

    val ownName = remember { container.pairing.deviceName() }

    @Composable
    fun nameOf(d: ListedDevice): String = notes[d.key]?.displayName?.takeIf { it.isNotBlank() }
        ?: ownName.takeIf { d.key == local.deviceId }
        ?: stringResource(R.string.devices_unnamed, d.key.take(8).uppercase())

    if (sorted.isNotEmpty()) SettingsGroup(stringResource(R.string.devices_section), footer = stringResource(R.string.devices_secondary_hint).takeIf { !local.isPrimary }) {
        sorted.forEach { d ->
            OwnDeviceRow(d, nameOf(d), notes[d.key], self = d.key == local.deviceId, online = d.key in connected) { details = d.key }
        }
    }
    // Phase 8: offene Übertragung, „Hauptgerät übernehmen“, Backup des Hauptgeräts.
    HandoverSection(devices)
    // Zweitgerät (Phase 5a): Fotos und Sprachnachrichten in voller Größe vom Hauptgerät nachladen.
    if (!local.isPrimary) FetchMediaRow(snackbar, sorted.firstOrNull { it.primary }?.key, peers)
    // Abgebrochenes Hinzufügen (Phase 5a): fortsetzen, auch nach einem Neustart – mit dem gespeicherten Code.
    val stored by container.pairing.stored.collectAsStateWithLifecycle()
    val adding by container.pairing.adding.collectAsStateWithLifecycle()
    stored?.takeIf { s -> adding == null && local.isPrimary && devices.none { it.key == s.device } }?.let { s ->
        StoredPairingCard(s.name, s.size, onResume = { container.pairing.resumeStored() }, onDiscard = { container.pairing.discardStored() })
    }

    details?.let { key -> sorted.firstOrNull { it.key == key } }?.let { d ->
        val self = d.key == local.deviceId
        OwnDeviceSheet(
            device = d,
            name = nameOf(d),
            note = notes[d.key],
            self = self,
            online = d.key in connected,
            // Entfernen kann nur das Hauptgerät, und nicht sich selbst; ein Zweitgerät meldet sich selbst ab.
            canRemove = local.isPrimary && !d.primary,
            canLeave = self && !local.isPrimary,
            // Phase 8: Ein Handy oder Tablet kann Hauptgerät werden (nicht, solange eine Übertragung offen ist).
            canMakePrimary = local.isPrimary && !d.primary && !d.desktop && handoverPending.outgoing == null,
            onMakePrimary = {
                details = null
                makePrimary = d.key
            },
            // Phase 5b: mit einem verbundenen eigenen Gerät gleich abgleichen, was fehlt (sonst bei jeder Verbindung, höchstens alle paar Stunden).
            canCatchUp = !self && !d.desktop && d.key in connected,
            onCatchUp = {
                details = null
                val label = d.key
                if (container.gaps.syncNow(d.key)) scope.launch { snackbar.showSnackbar(Strings.get(R.string.devices_gap_started, notes[label]?.displayName?.ifBlank { null } ?: label.take(8).uppercase())) }
            },
            onRename = { rename = d.key },
            onRemove = { remove = d.key },
            onLeave = { leave = true },
            onDismiss = { details = null },
        )
    }
    makePrimary?.let { key ->
        val d = sorted.firstOrNull { it.key == key }
        MakePrimaryDialog(key, d?.let { nameOf(it) } ?: key.take(8)) { makePrimary = null }
    }
    rename?.let { key ->
        val d = sorted.firstOrNull { it.key == key }
        // Cursor am Ende des bisherigen Namens, nicht davor.
        var name by remember(key) { mutableStateOf(prefilled(notes[key]?.displayName.orEmpty())) }
        fun save() {
            if (rename == null) return
            rename = null
            if (d != null) scope.launch { container.ownDeviceNotes.rename(key, name.text) }
        }
        AlertDialog(
            onDismissRequest = { rename = null },
            title = { Text(stringResource(R.string.settings_linked_rename_title)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.limitTo(PairCode.MAX_NAME) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.settings_linked_device_name)) },
                    supportingText = notes[key]?.name?.takeIf { it.isNotBlank() }?.let { { Text(stringResource(R.string.settings_linked_rename_hint, it)) } },
                    // Enter bzw. der Haken der Bildschirmtastatur speichert wie „Speichern“.
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                )
            },
            confirmButton = {
                TextButton(onClick = { save() }) { Text(stringResource(R.string.settings_save)) }
            },
            dismissButton = { TextButton(onClick = { rename = null }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
    remove?.let { key ->
        val d = sorted.firstOrNull { it.key == key }
        val label = d?.let { nameOf(it) } ?: key.take(8)
        AlertDialog(
            onDismissRequest = { remove = null },
            title = { Text(stringResource(R.string.devices_remove_title, label)) },
            text = { Text(stringResource(R.string.devices_remove_text)) },
            confirmButton = {
                TextButton(onClick = {
                    remove = null
                    details = null
                    scope.launch {
                        if (container.deviceLists.removeDevice(key) != null) {
                            container.ownDeviceNotes.forget(key)
                            snackbar.showSnackbar(Strings.get(R.string.devices_removed_done, label))
                        }
                    }
                }) { Text(stringResource(R.string.devices_remove), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { remove = null }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
    if (leave) {
        LeaveDialog(
            title = stringResource(R.string.devices_leave_title),
            text = stringResource(R.string.devices_leave_text),
            confirm = stringResource(R.string.devices_leave),
            onDismiss = { leave = false },
        )
    }
}

/**
 * Zweitgerät abmelden (Mehrgeräte): Bitte ans Hauptgerät, dann alle Kontodaten löschen und neu starten – auch wenn das
 * Hauptgerät nicht antwortet (dann der Hinweis, es dort von Hand zu entfernen). Unter Verknüpfte Geräte („Abmelden“) und für
 * „Mit anderem Konto verknüpfen“ ([link]: danach gleich der QR-Code). [guard] fragt vorher nach Fingerabdruck oder PIN.
 */
@Composable
internal fun LeaveDialog(
    title: String,
    text: String,
    confirm: String,
    link: Boolean = false,
    guard: (proceed: () -> Unit) -> Unit = { it() },
    onDismiss: () -> Unit,
) {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    var leaving by remember { mutableStateOf(false) }
    var unconfirmed by remember { mutableStateOf(false) }
    if (unconfirmed) {
        // Gelöscht wird trotzdem – am Hauptgerät lässt sich das Gerät auch von Hand entfernen.
        AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            text = { Text(stringResource(R.string.devices_leave_unconfirmed)) },
            confirmButton = { TextButton(onClick = { container.pairing.resetAndRestart(link) }) { Text(stringResource(R.string.devices_ok)) } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = { if (!leaving) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = !leaving, dismissOnClickOutside = !leaving),
        title = { Text(title) },
        text = {
            if (leaving) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.devices_leaving))
                }
            } else {
                Text(text)
            }
        },
        confirmButton = {
            TextButton(enabled = !leaving, onClick = {
                guard {
                    leaving = true
                    scope.launch {
                        val confirmed = container.pairing.leave()
                        if (confirmed) container.pairing.resetAndRestart(link) else unconfirmed = true
                    }
                }
            }) { Text(confirm, color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { if (!leaving) TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

@Composable
private fun OwnDeviceRow(d: ListedDevice, name: String, note: OwnDeviceNote?, self: Boolean, online: Boolean, onClick: () -> Unit) {
    Row(
        settingsItemSurface()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KindIcon(d.kind, online || self, 48)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            // Art, Rolle und „hinzugefügt am“, darunter „zuletzt aktiv“ (bei diesem Gerät nicht nötig).
            Text(
                listOfNotNull(
                    stringResource(R.string.devices_this).takeIf { self },
                    roleText(d),
                    kindText(d.kind),
                    stringResource(R.string.devices_added_at, Format.date(d.addedAt, withYear = true)),
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!self) {
                Text(
                    activityText(note, online),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (online) MeshTheme.chat.online else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Rolle eines Geräts: Hauptgerät oder Zweitgerät (Computer heißen nur nach ihrer Art). */
@Composable
private fun roleText(d: ListedDevice): String? = when {
    d.primary -> stringResource(R.string.devices_primary)
    d.desktop -> null
    else -> stringResource(R.string.handover_role_secondary)
}

@Composable
private fun activityText(note: OwnDeviceNote?, online: Boolean): String = when {
    online -> stringResource(R.string.devices_connected)
    note != null && note.lastSeen > 0 -> stringResource(R.string.devices_last_active, Format.fullDateTime(note.lastSeen))
    else -> stringResource(R.string.devices_never_active)
}

@Composable
private fun kindText(kind: Int): String = stringResource(
    when (kind) {
        DeviceKind.TABLET -> R.string.devices_kind_tablet
        DeviceKind.DESKTOP -> R.string.devices_kind_desktop
        else -> R.string.devices_kind_phone
    },
)

@Composable
private fun KindIcon(kind: Int, active: Boolean, size: Int) {
    val icon: ImageVector = when (kind) {
        DeviceKind.TABLET -> Icons.Outlined.TabletAndroid
        DeviceKind.DESKTOP -> Icons.Outlined.Devices
        else -> Icons.Outlined.PhoneAndroid
    }
    Box(
        Modifier
            .size(size.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size((size / 2).dp))
    }
}

@Composable
private fun OwnDeviceSheet(
    device: ListedDevice,
    name: String,
    note: OwnDeviceNote?,
    self: Boolean,
    online: Boolean,
    canRemove: Boolean,
    canLeave: Boolean,
    canMakePrimary: Boolean,
    onMakePrimary: () -> Unit,
    canCatchUp: Boolean,
    onCatchUp: () -> Unit,
    onRename: () -> Unit,
    onRemove: () -> Unit,
    onLeave: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBottom)
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            KindIcon(device.kind, online || self, 72)
            Spacer(Modifier.height(12.dp))
            Text(name, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Text(
                listOfNotNull(
                    stringResource(R.string.devices_this).takeIf { self },
                    roleText(device),
                    kindText(device.kind),
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!self) {
                Text(
                    activityText(note, online),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (online) MeshTheme.chat.online else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(16.dp))
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                note?.name?.takeIf { it.isNotBlank() && it != name }?.let { DetailLine(stringResource(R.string.settings_linked_reported_name), it) }
                DetailLine(stringResource(R.string.settings_linked_paired_at), Format.fullDateTime(device.addedAt))
                DetailLine(stringResource(R.string.settings_linked_device_id), device.key.take(16).uppercase().chunked(4).joinToString(" "))
            }
            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onRename, shape = RoundedCornerShape(50), modifier = Modifier.weight(1f).height(48.dp)) {
                    Icon(Icons.Outlined.Edit, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.settings_linked_rename))
                }
                if (canRemove || canLeave) {
                    Button(
                        onClick = if (canLeave) onLeave else onRemove,
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ),
                        modifier = Modifier.weight(1f).height(48.dp),
                    ) {
                        Icon(if (canLeave) Icons.AutoMirrored.Outlined.Logout else Icons.Outlined.Delete, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(if (canLeave) R.string.devices_leave else R.string.devices_remove))
                    }
                }
            }
            if (canCatchUp) {
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = onCatchUp, shape = RoundedCornerShape(50), modifier = Modifier.fillMaxWidth().height(48.dp)) {
                    Icon(Icons.Outlined.Sync, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.devices_gap_sync))
                }
            }
            if (canMakePrimary) {
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = onMakePrimary, shape = RoundedCornerShape(50), modifier = Modifier.fillMaxWidth().height(48.dp)) {
                    Icon(Icons.Outlined.Key, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.handover_make_primary))
                }
            }
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

/**
 * Zweitgerät (Phase 5a): Fotos und Sprachnachrichten in voller Größe vom Hauptgerät nachladen – etwa nach einer
 * Kopplung mit „Texte und Vorschaubildern“ oder über den Mesh-Node. Geht nur, solange das Hauptgerät im selben WLAN oder
 * per Bluetooth verbunden ist; ohne Fehlendes erscheint die Zeile nicht.
 */
@Composable
private fun FetchMediaRow(snackbar: SnackbarHostState, primaryKey: String?, peers: List<ConnectedPeer>) {
    val pairing = LocalContainer.current.pairing
    val state by pairing.fetching.collectAsStateWithLifecycle()
    val running = state?.running == true
    var missing by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(running) { missing = pairing.missingFullMedia() }
    // Ergebnis einmal melden, wenn eine Runde endet.
    val reasonText = state?.reason?.takeIf { it != 0 }?.let { pairReasonText(it) }
    var wasRunning by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        val s = state
        if (s != null && !s.running && wasRunning) {
            snackbar.showSnackbar(
                when {
                    reasonText != null -> Strings.get(R.string.devices_fetch_failed, reasonText)
                    s.applied == 0 -> Strings.get(R.string.devices_fetch_none)
                    else -> Strings.plural(R.plurals.devices_fetch_done, s.applied, s.applied)
                },
            )
        }
        wasRunning = s?.running == true
    }
    val count = missing ?: return
    if (count == 0 && !running) return
    val direct = primaryKey != null && peers.any { it.key == primaryKey && it.transport.nearby }
    val s = state
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = direct && !running) { pairing.fetchFullMedia() }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape), contentAlignment = Alignment.Center) {
            Icon(
                Icons.Outlined.PhotoLibrary,
                null,
                tint = if (direct || running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.devices_fetch_title), style = MaterialTheme.typography.bodyLarge)
            if (running && s != null && s.total > 0) {
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(progress = { (s.received.toFloat() / s.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(4.dp))
            }
            Text(
                when {
                    running && s != null && s.total > 0 -> stringResource(R.string.devices_fetch_running, Format.bytes(s.received), Format.bytes(s.total))
                    running -> stringResource(R.string.devices_fetch_starting)
                    direct -> pluralStringResource(R.plurals.devices_fetch_missing, count, count)
                    else -> stringResource(R.string.devices_fetch_offline)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (running) TextButton(onClick = { pairing.cancelFetch() }) { Text(stringResource(R.string.settings_cancel)) }
    }
}

/** Hinzufügen unterbrochen (Phase 5a): Die Kopplungsdaten liegen bereit – fortsetzen oder verwerfen. */
@Composable
private fun StoredPairingCard(name: String, size: Long, onResume: () -> Unit, onDiscard: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(16.dp))
            .padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.PhoneAndroid, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.pair_stored_title, name), style = MaterialTheme.typography.titleSmall)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.pair_stored_text, Format.bytes(size)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 8.dp),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDiscard) { Text(stringResource(R.string.pair_stored_discard)) }
            TextButton(onClick = onResume) { Text(stringResource(R.string.pair_resume)) }
        }
    }
}

/**
 * „Gerät … hinzufügen?“ mit der Auswahl, was mitkommt (Phase 5a): Texte und Vorschaubilder oder auch Fotos und
 * Sprachnachrichten in voller Größe, je mit ungefährer Größe. Nur über den Mesh-Node verbunden geht nur die erste; einen
 * abgebrochenen Versuch zeigt die passende Auswahl mit dem, was noch fehlt.
 */
@Composable
private fun AddConfirmDialog(step: PairingPrimary.State.Confirm, onAdd: (PairContent) -> Unit, onCancel: () -> Unit) {
    val request = step.request
    val resume = request.resume
    var choice by remember(step) { mutableStateOf(resume?.content?.takeIf { it == PairContent.PREVIEWS || !request.relay } ?: PairContent.PREVIEWS) }
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        icon = { Icon(Icons.Outlined.PhoneAndroid, null) },
        title = { Text(stringResource(R.string.pair_confirm_title, step.name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.pair_confirm_text))
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.pair_content_title), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                for (content in PairContent.entries) {
                    val detail = resume?.takeIf { it.content == content }?.let { stringResource(R.string.pair_content_resume, Format.bytes(it.remaining), Format.bytes(it.size)) }
                        ?: request.sizes.of(content).takeIf { it > 0 }?.let { stringResource(R.string.pair_content_size, Format.bytes(it)) }
                    ContentOption(
                        title = stringResource(if (content == PairContent.FULL) R.string.pair_content_full else R.string.pair_content_previews),
                        detail = detail,
                        selected = choice == content,
                        enabled = content == PairContent.PREVIEWS || !request.relay,
                        onSelect = { choice = content },
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.pair_content_videos),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (request.relay) {
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(Icons.Outlined.Info, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.pair_content_relay), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onAdd(choice) }) {
                Text(stringResource(if (resume?.content == choice) R.string.pair_confirm_resume else R.string.pair_confirm_ok))
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

@Composable
private fun ContentOption(title: String, detail: String?, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        Column(
            Modifier
                .weight(1f)
                .alpha(if (enabled) 1f else 0.5f),
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/**
 * Ablauf „Gerät hinzufügen“ am Hauptgerät als Dialoge: verbinden, „Gerät … hinzufügen?“ mit Auswahl (mit App-Sperre erst
 * Fingerabdruck oder PIN), vorbereiten, auf die Bestätigung am neuen Gerät warten, übertragen (mit dem, was noch fehlt),
 * Ergebnis. Reißt die Verbindung ab, wird neu verbunden; danach „Fortsetzen“ oder „Später“.
 */
@Composable
fun AddPhoneFlow() {
    val container = LocalContainer.current
    val pairing = container.pairing
    val state by pairing.adding.collectAsStateWithLifecycle()
    val stored by pairing.stored.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val lockTitle = stringResource(R.string.pair_lock_title)
    val s = state ?: return
    val step = s.step

    @Composable
    fun busy(text: String, fraction: Float? = null, detail: String? = null) = AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        icon = { Icon(Icons.Outlined.PhoneAndroid, null) },
        text = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (fraction != null) LinearProgressIndicator(progress = { fraction.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                else CircularProgressIndicator()
                Spacer(Modifier.height(16.dp))
                Text(text, textAlign = TextAlign.Center)
                if (detail != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(detail, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { pairing.cancel() }) { Text(stringResource(R.string.settings_cancel)) } },
    )

    /** Mit App-Sperre erst ausweisen (Fingerabdruck, Gesicht, PIN) – ein fremder Finger soll kein Gerät hinzufügen. */
    fun add(content: PairContent) {
        val lock = container.appLock
        if (settings.appLock && activity != null && lock.deviceSecure()) {
            LockPrompt.show(activity, lock, lockTitle) { ok, _ -> if (ok) pairing.answerAdd(content) }
        } else {
            pairing.answerAdd(content)
        }
    }

    @Composable
    fun result(text: String, retry: Boolean) = AlertDialog(
        onDismissRequest = { pairing.dismiss() },
        icon = { Icon(Icons.Outlined.PhoneAndroid, null) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = { pairing.dismiss() }) { Text(stringResource(R.string.devices_ok)) } },
        dismissButton = if (retry) {
            {
                TextButton(onClick = {
                    pairing.dismiss()
                    pairing.startAdd(s.code)
                }) { Text(stringResource(R.string.link_retry)) }
            }
        } else null,
    )

    when {
        s.reason != 0 -> result(stringResource(R.string.pair_failed, pairReasonText(s.reason)), retry = s.reason == PairingManager.UNREACHABLE)
        s.reconnecting -> busy(
            if (s.total > 0) stringResource(R.string.pair_reconnecting, Format.bytes(s.sent), Format.bytes(s.total)) else stringResource(R.string.pair_reconnecting_early),
            fraction = if (s.total > 0) s.sent.toFloat() / s.total else null,
        )
        step == null || step is PairingPrimary.State.Authenticating -> busy(stringResource(R.string.pair_connecting, s.code.name))
        step is PairingPrimary.State.Confirm -> AddConfirmDialog(step, onAdd = ::add, onCancel = { pairing.answerAdd(null) })
        step is PairingPrimary.State.Preparing -> busy(stringResource(R.string.pair_preparing))
        step is PairingPrimary.State.WaitingAccept -> busy(stringResource(R.string.pair_waiting_accept, Format.bytes(step.size)))
        step is PairingPrimary.State.Sending -> busy(
            if (step.waitingDirect) {
                stringResource(R.string.pair_waiting_direct)
            } else {
                stringResource(R.string.pair_sending, Format.bytes(step.sent), Format.bytes(step.total))
            },
            step.sent.toFloat() / step.total.coerceAtLeast(1),
            detail = stringResource(R.string.pair_left, Format.bytes(step.total - step.sent)).takeIf { !step.waitingDirect },
        )
        step is PairingPrimary.State.Finishing -> busy(stringResource(R.string.pair_finishing))
        // Risiko R5: nach dem Koppeln ein Backup des Hauptgeräts – automatisch, wenn eingerichtet, sonst der Hinweis darauf.
        step is PairingPrimary.State.Done -> {
            val backups by container.backups.settings.collectAsStateWithLifecycle()
            val nav = eu.threedns.meshup.ui.nav.LocalNavigator.current
            AlertDialog(
                onDismissRequest = { pairing.dismiss() },
                icon = { Icon(Icons.Outlined.PhoneAndroid, null) },
                text = {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(if (step.confirmed) R.string.pair_done else R.string.pair_done_unconfirmed, step.name))
                        Text(
                            stringResource(if (backups.autoReady) R.string.handover_backup_started else R.string.handover_backup_advice_text),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                confirmButton = { TextButton(onClick = { pairing.dismiss() }) { Text(stringResource(R.string.devices_ok)) } },
                dismissButton = if (!backups.autoReady) {
                    {
                        TextButton(onClick = {
                            pairing.dismiss()
                            nav.open(eu.threedns.meshup.ui.nav.Backup())
                        }) { Text(stringResource(R.string.handover_backup_advice_action)) }
                    }
                } else null,
            )
        }
        // Unterbrochen, die Daten liegen bereit: fortsetzen (derselbe Code) oder später – auch nach einem Neustart.
        step is PairingPrimary.State.Failed && PairProtocol.Reason.resumable(step.reason) && stored?.device == s.code.deviceKey -> AlertDialog(
            onDismissRequest = { pairing.dismiss() },
            icon = { Icon(Icons.Outlined.PhoneAndroid, null) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.pair_interrupted, pairReasonText(step.reason)))
                    if (s.total > 0) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.pair_interrupted_progress, Format.bytes(s.sent), Format.bytes(s.total)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pairing.dismiss()
                    pairing.startAdd(s.code)
                }) { Text(stringResource(R.string.pair_resume)) }
            },
            dismissButton = { TextButton(onClick = { pairing.dismiss() }) { Text(stringResource(R.string.pair_later)) } },
        )
        step is PairingPrimary.State.Failed -> result(stringResource(R.string.pair_failed, pairReasonText(step.reason)), retry = false)
    }
}

/** Dieses Zweitgerät wurde am Hauptgerät entfernt: Kontodaten löschen und neu einrichten. */
@Composable
fun DeviceRemovedDialog() {
    val container = LocalContainer.current
    val removed by container.deviceLists.removed.collectAsStateWithLifecycle()
    if (!removed) return
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        icon = { Icon(Icons.Outlined.Devices, null) },
        title = { Text(stringResource(R.string.devices_removed_title)) },
        text = { Text(stringResource(R.string.devices_removed_text)) },
        confirmButton = { TextButton(onClick = { container.pairing.resetAndRestart() }) { Text(stringResource(R.string.devices_removed_ok)) } },
    )
}
