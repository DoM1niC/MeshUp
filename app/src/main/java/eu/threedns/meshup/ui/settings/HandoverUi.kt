package eu.threedns.meshup.ui.settings

import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PhonelinkSetup
import androidx.compose.material.icons.outlined.SyncLock
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.RestartActivity
import eu.threedns.meshup.backup.AccountBackup
import eu.threedns.meshup.devices.Handover
import eu.threedns.meshup.devices.HandoverManager
import eu.threedns.meshup.devices.HandoverPrimary
import eu.threedns.meshup.devices.HandoverTarget
import eu.threedns.meshup.devices.ListedDevice
import eu.threedns.meshup.devices.PairProtocol
import eu.threedns.meshup.lock.LockPrompt
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.text.SimpleDateFormat
import java.util.Date

/** Warum die Übertragung nicht klappte – „nicht direkt verbunden“ mit eigenem Text, sonst wie beim Koppeln. */
@Composable
private fun handoverReasonText(reason: Int): String =
    if (reason == PairProtocol.Reason.RELAY_ONLY) stringResource(R.string.handover_reason_direct) else pairReasonText(reason)

/**
 * „… zum Hauptgerät machen?“ (Mehrgeräte Phase 8) – danach Fingerabdruck, Gesicht oder PIN, sofern das Gerät eine
 * Displaysperre hat (auch ohne App-Sperre: Der Kontoschlüssel verlässt dieses Gerät), dann die Übertragung.
 */
@Composable
fun MakePrimaryDialog(key: String, name: String, onDismiss: () -> Unit) {
    val container = LocalContainer.current
    val activity = LocalActivity.current
    val context = LocalContext.current
    val lockTitle = stringResource(R.string.handover_lock_title)
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Key, null) },
        title = { Text(stringResource(R.string.handover_confirm_title, name)) },
        text = { Text(stringResource(R.string.handover_confirm_text, name)) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                if (activity != null && LockPrompt.deviceSecure(context)) {
                    LockPrompt.show(activity, container.appLock, lockTitle) { ok, _ -> if (ok) container.handover.startTransfer(key) }
                } else {
                    container.handover.startTransfer(key)
                }
            }) { Text(stringResource(R.string.handover_confirm_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

@Composable
private fun BusyDialog(text: String, onCancel: (() -> Unit)?) = AlertDialog(
    onDismissRequest = {},
    properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
    icon = { Icon(Icons.Outlined.SyncLock, null) },
    text = {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Spacer(Modifier.height(16.dp))
            Text(text, textAlign = TextAlign.Center)
        }
    },
    confirmButton = {},
    dismissButton = onCancel?.let { { TextButton(onClick = it) { Text(stringResource(R.string.settings_cancel)) } } },
)

@Composable
private fun ResultDialog(text: String, onOk: () -> Unit, extra: (@Composable () -> Unit)? = null) = AlertDialog(
    onDismissRequest = onOk,
    icon = { Icon(Icons.Outlined.SyncLock, null) },
    text = { Text(text) },
    confirmButton = { TextButton(onClick = onOk) { Text(stringResource(R.string.devices_ok)) } },
    dismissButton = extra,
)

/** Ablauf „Hauptgerät übertragen“ am bisherigen Hauptgerät, als Dialoge (unter Verknüpfte Geräte). */
@Composable
fun TransferFlow() {
    val handover = LocalContainer.current.handover
    val state by handover.transfer.collectAsStateWithLifecycle()
    val s = state ?: return
    val step = s.step
    when {
        s.reason != 0 -> ResultDialog(stringResource(R.string.handover_failed, handoverReasonText(s.reason)), onOk = handover::dismissTransfer)
        step == null -> BusyDialog(stringResource(R.string.handover_connecting, s.name), onCancel = handover::cancelTransfer)
        step is HandoverPrimary.State.Offering -> BusyDialog(stringResource(R.string.handover_offering, s.name), onCancel = handover::cancelTransfer)
        step is HandoverPrimary.State.Transferring -> BusyDialog(stringResource(R.string.handover_transferring), onCancel = handover::cancelTransfer)
        step is HandoverPrimary.State.Done -> ResultDialog(stringResource(R.string.handover_done, s.name), onOk = handover::dismissTransfer)
        step is HandoverPrimary.State.Failed -> ResultDialog(stringResource(R.string.handover_failed, handoverReasonText(step.reason)), onOk = handover::dismissTransfer)
        step is HandoverPrimary.State.Unresolved -> ResultDialog(
            stringResource(R.string.handover_unresolved, s.name),
            onOk = handover::dismissTransfer,
            extra = {
                TextButton(onClick = {
                    handover.abortPending()
                    handover.dismissTransfer()
                }) { Text(stringResource(R.string.handover_abort), color = MaterialTheme.colorScheme.error) }
            },
        )
    }
}

/**
 * Was die Übertragung bzw. Übernahme auf jedem Bildschirm zeigt (MainActivity): die Rückfrage am Zweitgerät samt Fortschritt,
 * den Neustart nach dem Rollenwechsel, den Hinweis danach und „nicht mehr Hauptgerät“.
 */
@Composable
fun HandoverDialogs() {
    val container = LocalContainer.current
    val handover = container.handover
    val context = LocalContext.current
    val offer by handover.offer.collectAsStateWithLifecycle()
    val restart by handover.restartPending.collectAsStateWithLifecycle()
    val notice by handover.notice.collectAsStateWithLifecycle()
    val replaced by handover.replaced.collectAsStateWithLifecycle()
    val lost by handover.lost.collectAsStateWithLifecycle()
    var replacedLater by remember { mutableStateOf(false) }

    if (restart) {
        AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            icon = { Icon(Icons.Outlined.PhonelinkSetup, null) },
            text = {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(16.dp))
                    Text(stringResource(R.string.handover_restarting), textAlign = TextAlign.Center)
                }
            },
            confirmButton = {},
        )
        LaunchedEffect(Unit) {
            delay(RESTART_DELAY_MS)
            RestartActivity.restart(context)
        }
        return
    }

    offer?.let { o ->
        when (val step = o.step) {
            HandoverTarget.State.Confirm -> AlertDialog(
                onDismissRequest = {},
                properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
                icon = { Icon(Icons.Outlined.Key, null) },
                title = { Text(stringResource(R.string.handover_offer_title)) },
                text = { Text(stringResource(R.string.handover_offer_text, o.name)) },
                confirmButton = { TextButton(onClick = { handover.answerOffer(true) }) { Text(stringResource(R.string.handover_offer_ok)) } },
                dismissButton = { TextButton(onClick = { handover.answerOffer(false) }) { Text(stringResource(R.string.handover_offer_decline)) } },
            )
            HandoverTarget.State.Receiving -> BusyDialog(stringResource(R.string.handover_receiving), onCancel = null)
            HandoverTarget.State.Staged -> BusyDialog(stringResource(R.string.handover_staged, o.name), onCancel = null)
            HandoverTarget.State.Done -> BusyDialog(stringResource(R.string.handover_offer_done), onCancel = null)
            HandoverTarget.State.Unresolved -> ResultDialog(stringResource(R.string.handover_offer_unresolved, o.name), onOk = handover::dismissOffer)
            is HandoverTarget.State.Failed -> ResultDialog(stringResource(R.string.handover_offer_failed, handoverReasonText(step.reason)), onOk = handover::dismissOffer)
        }
    }

    notice?.let { n ->
        val backups by container.backups.settings.collectAsStateWithLifecycle()
        val nav = LocalNavigator.current
        val advise = container.local.isPrimary && !backups.autoReady
        AlertDialog(
            onDismissRequest = handover::dismissNotice,
            icon = { Icon(Icons.Outlined.PhonelinkSetup, null) },
            title = { Text(stringResource(if (n == HandoverManager.Notice.MOVED) R.string.move_notice_title else R.string.handover_notice_title)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(
                            when (n) {
                                HandoverManager.Notice.BECAME_PRIMARY -> R.string.handover_notice_primary
                                HandoverManager.Notice.BECAME_SECONDARY -> R.string.handover_notice_secondary
                                HandoverManager.Notice.TOOK_OVER -> R.string.handover_notice_took_over
                                HandoverManager.Notice.REISSUED -> R.string.handover_notice_reissued
                                HandoverManager.Notice.MOVED -> R.string.move_notice_text
                            },
                        ),
                    )
                    if (advise) Text(stringResource(R.string.handover_backup_advice_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = { TextButton(onClick = handover::dismissNotice) { Text(stringResource(R.string.devices_ok)) } },
            dismissButton = if (advise) {
                {
                    TextButton(onClick = {
                        handover.dismissNotice()
                        nav.open(eu.threedns.meshup.ui.nav.Backup())
                    }) { Text(stringResource(R.string.handover_backup_advice_action)) }
                }
            } else null,
        )
    }

    if (replaced && !replacedLater) {
        AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            icon = { Icon(Icons.Outlined.WarningAmber, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(stringResource(R.string.handover_replaced_title)) },
            text = { Text(stringResource(R.string.handover_replaced_text)) },
            confirmButton = { TextButton(onClick = handover::resetReplaced) { Text(stringResource(R.string.handover_replaced_reset), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { replacedLater = true }) { Text(stringResource(R.string.handover_replaced_later)) } },
        )
    }

    if (lost) {
        val pending by handover.pending.collectAsStateWithLifecycle()
        ResultDialog(stringResource(R.string.handover_lost, pending.outgoing?.targetName.orEmpty().ifBlank { "?" }), onOk = handover::dismissLost)
    }
}

/**
 * Unter Verknüpfte Geräte (Phase 8): offene Übertragung bzw. Übernahme, „Hauptgerät übernehmen“ am Zweitgerät und der Hinweis
 * auf ein Backup des Hauptgeräts (Risiko R5).
 */
@Composable
fun HandoverSection(devices: List<ListedDevice>) {
    val container = LocalContainer.current
    val handover = container.handover
    val local = container.local
    val pending by handover.pending.collectAsStateWithLifecycle()
    val replaced by handover.replaced.collectAsStateWithLifecycle()
    val backups by container.backups.settings.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    var force by remember { mutableStateOf(false) }

    if (replaced) {
        HandoverCard(Icons.Outlined.WarningAmber, stringResource(R.string.handover_replaced_title), stringResource(R.string.handover_replaced_banner), error = true) {
            TextButton(onClick = handover::resetReplaced) { Text(stringResource(R.string.handover_replaced_reset), color = MaterialTheme.colorScheme.error) }
        }
    }
    pending.outgoing?.let { o ->
        val name = o.targetName.ifBlank { o.target.take(8).uppercase() }
        if (o.phase == Handover.OldPhase.ABORTED) {
            HandoverCard(Icons.Outlined.SyncLock, stringResource(R.string.handover_pending_out_title, name), stringResource(R.string.handover_pending_aborted, name)) {}
        } else if (o.phase == Handover.OldPhase.PENDING) {
            HandoverCard(Icons.Outlined.SyncLock, stringResource(R.string.handover_pending_out_title, name), stringResource(R.string.handover_pending_out_text, name)) {
                TextButton(onClick = handover::abortPending) { Text(stringResource(R.string.handover_abort)) }
            }
        }
    }
    pending.incoming?.let { i ->
        val name = i.fromName.ifBlank { i.from.take(8).uppercase() }
        HandoverCard(Icons.Outlined.SyncLock, stringResource(R.string.handover_pending_in_title, name), stringResource(R.string.handover_pending_in_text, name)) {
            TextButton(onClick = { force = true }) { Text(stringResource(R.string.handover_force)) }
        }
        if (force) {
            AlertDialog(
                onDismissRequest = { force = false },
                icon = { Icon(Icons.Outlined.WarningAmber, null) },
                title = { Text(stringResource(R.string.handover_force_title)) },
                text = { Text(stringResource(R.string.handover_force_text, name)) },
                confirmButton = {
                    TextButton(onClick = {
                        force = false
                        handover.forceTakeover()
                    }) { Text(stringResource(R.string.handover_force)) }
                },
                dismissButton = { TextButton(onClick = { force = false }) { Text(stringResource(R.string.settings_cancel)) } },
            )
        }
    }
    // Risiko R5: Ohne Backup des Hauptgeräts kann nach seinem Verlust niemand übernehmen.
    if (local.isPrimary && !replaced && devices.any { !it.primary && !it.desktop } && !backups.autoReady) {
        HandoverCard(Icons.Outlined.Backup, stringResource(R.string.handover_backup_advice_title), stringResource(R.string.handover_backup_advice_text)) {
            TextButton(onClick = { nav.open(eu.threedns.meshup.ui.nav.Backup()) }) { Text(stringResource(R.string.handover_backup_advice_action)) }
        }
    }
    if (!local.isPrimary && pending.incoming == null) TakeoverRow()
}

@Composable
private fun HandoverCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    text: String,
    error: Boolean = false,
    actions: @Composable () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .background(
                if (error) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                RoundedCornerShape(16.dp),
            )
            .padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Text(title, style = MaterialTheme.typography.titleSmall, color = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 8.dp),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { actions() }
    }
}

/**
 * Zweitgerät: „Hauptgerät übernehmen“ – Erklärung (kaputt oder verloren; gestohlen: lieber ein neues Konto), Backup des
 * Hauptgeräts wählen, Passwort, prüfen, neu starten. Gelesen wird nur der Kontoschlüssel.
 */
@Composable
private fun TakeoverRow() {
    val container = LocalContainer.current
    val handover = container.handover
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val failedText = stringResource(R.string.backup_restore_failed)
    var explain by remember { mutableStateOf(false) }
    var file by remember { mutableStateOf<Uri?>(null) }
    // Nur im Speicher: das Passwort soll nicht im gesicherten Zustand landen.
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var ready by remember { mutableStateOf<AccountBackup.Manifest?>(null) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            file = uri
            password = ""
            error = null
        }
    }

    Row(
        Modifier
            .fillMaxWidth()
            .clickable { explain = true }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Key, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.handover_takeover), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.handover_takeover_summary), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (explain) {
        AlertDialog(
            onDismissRequest = { explain = false },
            icon = { Icon(Icons.Outlined.Key, null) },
            title = { Text(stringResource(R.string.handover_takeover_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.handover_takeover_text))
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(Icons.Outlined.WarningAmber, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.handover_takeover_stolen), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    explain = false
                    open.launch(arrayOf("*/*"))
                }) { Text(stringResource(R.string.handover_takeover_choose)) }
            },
            dismissButton = { TextButton(onClick = { explain = false }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }

    fun check(uri: Uri) {
        val secret = password.toCharArray()
        busy = true
        error = null
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val input = context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
                    input.use { handover.prepareTakeover(it, secret) }
                }
            }
            secret.fill(' ')
            busy = false
            result.onSuccess {
                file = null
                password = ""
                ready = it
            }.onFailure { e ->
                if (e is CancellationException) throw e
                error = e.message ?: failedText
            }
        }
    }

    file?.let { uri ->
        AlertDialog(
            onDismissRequest = { if (!busy) file = null },
            icon = { Icon(Icons.Outlined.Key, null) },
            title = { Text(stringResource(R.string.backup_restore_password_title)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.handover_takeover_password), style = MaterialTheme.typography.bodyMedium)
                    BackupPasswordField(
                        value = password,
                        onChange = {
                            password = it
                            error = null
                        },
                        label = stringResource(R.string.backup_password_label),
                        enabled = !busy,
                        newPassword = false,
                        onDone = { if (password.isNotEmpty() && !busy) check(uri) },
                    )
                    if (busy) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.backup_restore_checking), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = { TextButton(onClick = { check(uri) }, enabled = !busy && password.isNotEmpty()) { Text(stringResource(R.string.handover_takeover)) } },
            dismissButton = { TextButton(onClick = { file = null }, enabled = !busy) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }

    ready?.let { manifest ->
        val date = SimpleDateFormat(stringResource(R.string.backup_date_pattern), androidx.compose.ui.platform.LocalConfiguration.current.locales[0]).format(Date(manifest.createdAt))
        AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            icon = { Icon(Icons.Outlined.Key, null) },
            title = { Text(stringResource(R.string.handover_takeover_ready_title)) },
            text = { Text(stringResource(R.string.handover_takeover_ready_text, date)) },
            confirmButton = { TextButton(onClick = { handover.finishTakeover() }) { Text(stringResource(R.string.handover_takeover_restart)) } },
        )
    }
}

/** Nach dem Rollenwechsel so lange den Dialog zeigen, bevor die App neu startet. */
private const val RESTART_DELAY_MS = 1_500L
