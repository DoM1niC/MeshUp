package eu.threedns.meshup.ui.settings

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.SwitchAccount
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.R
import eu.threedns.meshup.backup.BackupState
import eu.threedns.meshup.devices.Relink
import eu.threedns.meshup.lock.LockPrompt
import eu.threedns.meshup.ui.contacts.formatShortId
import eu.threedns.meshup.ui.nav.LinkedDevices
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator

/**
 * Einstellungen → Konto: „Mit anderem Konto verknüpfen“ (devices.Relink). Ein Handy, auf dem MeshUp schon mit eigenem
 * Konto läuft, kommt so ohne „Daten löschen“ oder Neuinstallation zum QR-Code für ein anderes Konto. Erst die Rückfrage
 * je nach Lage (einziges Gerät, Zweitgerät, Hauptgerät mit weiteren Handys …), dann Fingerabdruck bzw. PIN, dann wird
 * das Konto hier gelöscht (PairingManager.resetAndRestart) und die App startet gleich mit dem QR-Code.
 */
@Composable
internal fun RelinkRow() {
    var open by rememberSaveable { mutableStateOf(false) }
    ClickRow(Icons.Outlined.SwitchAccount, stringResource(R.string.relink_row), stringResource(R.string.relink_row_summary)) { open = true }
    if (open) RelinkDialog(onDismiss = { open = false })
}

/** Stand jetzt (ohne Compose) – vor dem Löschen noch einmal geprüft, falls sich inzwischen etwas geändert hat. */
private fun currentDecision(c: AppContainer): Relink.Decision = Relink.decide(
    primary = c.local.isPrimary,
    self = c.local.deviceId,
    devices = c.deviceLists.ownDevices(),
    replaced = c.handover.replaced.value,
    busy = busy(c),
    backupRunning = c.backups.state.value is BackupState.Running,
)

private fun busy(c: AppContainer): Boolean {
    val pending = c.handover.pending.value
    return Relink.busy(
        transfer = c.handover.transfer.value != null,
        offer = c.handover.offer.value != null,
        pendingOutgoing = pending.outgoing != null,
        pendingIncoming = pending.incoming != null,
        restartPending = c.handover.restartPending.value,
        adding = c.pairing.adding.value != null,
        linking = c.pairing.linking.value != null,
    )
}

@Composable
private fun RelinkDialog(onDismiss: () -> Unit) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val activity = LocalActivity.current
    val context = LocalContext.current
    val local = container.local
    // Mit dem bekannten Stand beginnen, nicht mit einer leeren Liste (sonst hieße es kurz „einziges Gerät“).
    val devices by remember { container.deviceLists.observe(local.accountId) }.collectAsStateWithLifecycle(container.deviceLists.ownDevices())
    val replaced by container.handover.replaced.collectAsStateWithLifecycle()
    val pending by container.handover.pending.collectAsStateWithLifecycle()
    val transfer by container.handover.transfer.collectAsStateWithLifecycle()
    val offer by container.handover.offer.collectAsStateWithLifecycle()
    val restartPending by container.handover.restartPending.collectAsStateWithLifecycle()
    val adding by container.pairing.adding.collectAsStateWithLifecycle()
    val linking by container.pairing.linking.collectAsStateWithLifecycle()
    val backupState by container.backups.state.collectAsStateWithLifecycle()
    val profile by container.settings.profile.collectAsStateWithLifecycle()
    val busy = Relink.busy(transfer != null, offer != null, pending.outgoing != null, pending.incoming != null, restartPending, adding != null, linking != null)
    val decision = Relink.decide(local.isPrimary, local.deviceId, devices, replaced, busy, backupState is BackupState.Running)
    var resetting by remember { mutableStateOf(false) }
    val lockTitle = stringResource(R.string.relink_lock_title)
    val name = profile.name.ifBlank { formatShortId(container.myShortId) }

    /**
     * Mit Displaysperre erst Fingerabdruck, Gesicht oder PIN – auch ohne App-Sperre, wie beim Übertragen des Hauptgeräts:
     * Das Konto verschwindet von diesem Handy. Danach noch einmal prüfen, ob es so noch gilt.
     */
    fun guard(proceed: () -> Unit) {
        val checked = {
            val now = currentDecision(container)
            if (now.allowed && now.kind == decision.kind) proceed()
        }
        if (activity != null && LockPrompt.deviceSecure(context)) {
            LockPrompt.show(activity, container.appLock, lockTitle) { ok, _ -> if (ok) checked() }
        } else {
            checked()
        }
    }

    if (resetting) {
        ResettingDialog()
        return
    }
    when (decision.kind) {
        Relink.Kind.BUSY -> BlockedDialog(
            title = stringResource(R.string.relink_busy_title),
            text = stringResource(R.string.relink_busy_text),
            action = stringResource(R.string.relink_open_devices),
            onAction = {
                onDismiss()
                nav.open(LinkedDevices())
            },
            onDismiss = onDismiss,
        )
        Relink.Kind.HAS_DEVICES -> BlockedDialog(
            title = stringResource(R.string.relink_devices_title),
            text = stringResource(R.string.relink_devices_text, name),
            action = stringResource(R.string.relink_open_devices),
            onAction = {
                onDismiss()
                nav.open(LinkedDevices())
            },
            onDismiss = onDismiss,
        )
        Relink.Kind.BACKUP_RUNNING -> BlockedDialog(
            title = stringResource(R.string.relink_busy_title),
            text = stringResource(R.string.relink_backup_running),
            action = null,
            onAction = {},
            onDismiss = onDismiss,
        )
        // Zweitgerät: dasselbe Abmelden wie unter Verknüpfte Geräte, danach gleich der QR-Code.
        Relink.Kind.SECONDARY -> LeaveDialog(
            title = stringResource(R.string.relink_title),
            text = stringResource(R.string.relink_secondary_text, name),
            confirm = stringResource(R.string.relink_secondary_confirm),
            link = true,
            guard = ::guard,
            onDismiss = onDismiss,
        )
        Relink.Kind.ALONE, Relink.Kind.REPLACED -> WipeDialog(
            decision = decision,
            name = name,
            onBackup = {
                onDismiss()
                nav.open(eu.threedns.meshup.ui.nav.Backup())
            },
            onConfirm = {
                guard {
                    resetting = true
                    container.pairing.resetAndRestart(link = true)
                }
            },
            onDismiss = onDismiss,
        )
    }
}

/** Einziges Gerät (bzw. ersetztes Hauptgerät): Was verloren geht, Backup-Stand mit Link, beim einzigen Gerät ein Haken. */
@Composable
private fun WipeDialog(decision: Relink.Decision, name: String, onBackup: () -> Unit, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val container = LocalContainer.current
    val backup by container.backups.settings.collectAsStateWithLifecycle()
    val logins by remember { container.db.net().observeLogins() }.collectAsStateWithLifecycle(emptyList())
    val last = decision.lastDevice
    var understood by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.WarningAmber, null, tint = MaterialTheme.colorScheme.error) },
        title = { Text(stringResource(R.string.relink_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(if (last) stringResource(R.string.relink_alone_text, name) else stringResource(R.string.relink_replaced_text))
                if (last) {
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.relink_alone_warning), color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Medium)
                    if (decision.desktops > 0) {
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.relink_desktops))
                    }
                    if (logins.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.relink_networks))
                    }
                    Spacer(Modifier.height(16.dp))
                    // Backup-Stand und gleich dorthin – das Backup enthält den Kontoschlüssel und lässt sich später wiederherstellen.
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(16.dp))
                            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
                    ) {
                        Text(stringResource(R.string.relink_backup_last, lastBackupText(backup)), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = onBackup, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.relink_backup_action)) }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .toggleable(value = understood, role = Role.Checkbox, onValueChange = { understood = it }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = understood, onCheckedChange = null)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.relink_understood), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = understood || !last,
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.relink_confirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

/** Geht gerade nicht – mit Erklärung und (meist) dem Weg zu Verknüpfte Geräte. */
@Composable
private fun BlockedDialog(title: String, text: String, action: String?, onAction: () -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    icon = { Icon(Icons.Outlined.Devices, null) },
    title = { Text(title) },
    text = { Text(text, modifier = Modifier.verticalScroll(rememberScrollState())) },
    confirmButton = {
        if (action != null) {
            TextButton(onClick = onAction) { Text(action) }
        } else {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.devices_ok)) }
        }
    },
    dismissButton = if (action != null) {
        { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } }
    } else {
        null
    },
)

/** Bis der Prozess neu startet (Push abmelden dauert höchstens ein paar Sekunden). */
@Composable
private fun ResettingDialog() = AlertDialog(
    onDismissRequest = {},
    properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
    text = {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.relink_resetting), textAlign = TextAlign.Center)
        }
    },
    confirmButton = {},
)
