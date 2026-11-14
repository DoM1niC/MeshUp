package eu.threedns.meshup.ui.settings

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.R
import eu.threedns.meshup.RestartActivity
import eu.threedns.meshup.backup.AccountBackup
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.nav.LocalContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.text.SimpleDateFormat
import java.util.Date

/**
 * Wiederherstellen aus einer Datei – gemeinsam für die Backup-Seite, die Einrichtung und „Konto
 * übertragen“ (Backups und Kontodateien haben dasselbe Format): Datei wählen, Passwort eingeben,
 * entschlüsseln und für dieses Gerät vorbereiten ([AccountBackup.stageImport]), dann neu starten –
 * beim Start tauscht [AccountBackup.applyPending] die Daten aus. [busy] solange entschlüsselt wird.
 */
@Stable
class RestoreFlow internal constructor(private val onStart: () -> Unit, val busy: Boolean) {
    /** Öffnet die Dateiauswahl (vorher ggf. die Warnung, dass das Konto ersetzt wird). */
    fun start() = onStart()
}

private sealed interface RestorePhase {
    /** Argon2id leitet den Schlüssel ab; danach zeigt der Kopf, ob das Passwort stimmt. */
    data object Checking : RestorePhase

    data class Decrypting(val bytes: Long, val total: Long) : RestorePhase
}

/**
 * Zustand und Dialoge des Wiederherstellens. [confirmReplace]: vor der Dateiauswahl warnen, dass
 * Schlüssel, Kontakte und Chats auf diesem Gerät ersetzt werden (nicht beim Einrichten).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun rememberRestoreFlow(confirmReplace: Boolean): RestoreFlow {
    val container = LocalContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val failedText = stringResource(R.string.backup_restore_failed)
    var warn by remember { mutableStateOf(false) }
    var file by remember { mutableStateOf<Uri?>(null) }
    // Nur im Speicher (nie rememberSaveable): das Passwort soll nicht im gesicherten Zustand landen.
    var password by remember { mutableStateOf("") }
    var phase by remember { mutableStateOf<RestorePhase?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var ready by remember { mutableStateOf<AccountBackup.Manifest?>(null) }

    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            file = uri
            password = ""
            error = null
        }
    }

    fun restore(uri: Uri) {
        val secret = password.toCharArray()
        phase = RestorePhase.Checking
        error = null
        scope.launch {
            var total = 0L
            var shown = 0L
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val input = context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
                    input.use { stream ->
                        AccountBackup.stageImport(
                            container,
                            stream,
                            secret,
                            onManifest = { m ->
                                total = m.bytes
                                phase = RestorePhase.Decrypting(0, total)
                            },
                        ) { n ->
                            if (n - shown >= PROGRESS_STEP) {
                                shown = n
                                phase = RestorePhase.Decrypting(n, total)
                            }
                        }
                    }
                }
            }
            secret.fill(' ')
            phase = null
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

    if (warn) {
        AlertDialog(
            onDismissRequest = { warn = false },
            icon = { Icon(Icons.Outlined.WarningAmber, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(stringResource(R.string.backup_restore_warning_title)) },
            text = { Text(stringResource(R.string.backup_restore_warning_text)) },
            confirmButton = {
                TextButton(onClick = {
                    warn = false
                    open.launch(arrayOf("*/*"))
                }) { Text(stringResource(R.string.backup_restore_continue)) }
            },
            dismissButton = { TextButton(onClick = { warn = false }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }

    file?.let { uri ->
        val busy = phase != null
        AlertDialog(
            onDismissRequest = { if (!busy) file = null },
            icon = { Icon(Icons.Outlined.Restore, null) },
            title = { Text(stringResource(R.string.backup_restore_password_title)) },
            text = {
                Column(Modifier.animateContentSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.backup_restore_password_text), style = MaterialTheme.typography.bodyMedium)
                    BackupPasswordField(
                        value = password,
                        onChange = {
                            password = it
                            error = null
                        },
                        label = stringResource(R.string.backup_password_label),
                        enabled = !busy,
                        newPassword = false,
                        onDone = { if (password.isNotEmpty() && !busy) restore(uri) },
                    )
                    when (val p = phase) {
                        RestorePhase.Checking -> Row(verticalAlignment = Alignment.CenterVertically) {
                            LoadingIndicator(Modifier.size(32.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.backup_restore_checking), style = MaterialTheme.typography.bodySmall)
                        }
                        is RestorePhase.Decrypting -> {
                            val fraction = if (p.total > 0) (p.bytes.toFloat() / p.total).coerceIn(0f, 1f) else 0f
                            val animated by animateFloatAsState(fraction, WavyProgressIndicatorDefaults.ProgressAnimationSpec, label = "restore")
                            if (p.total > 0) {
                                LinearWavyProgressIndicator(progress = { animated }, modifier = Modifier.fillMaxWidth())
                            } else {
                                LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                            }
                            Text(
                                if (p.total > 0) {
                                    stringResource(R.string.backup_restore_decrypting_total, Format.bytes(p.bytes), Format.bytes(p.total))
                                } else {
                                    stringResource(R.string.backup_restore_decrypting, Format.bytes(p.bytes))
                                },
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        null -> Unit
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                TextButton(onClick = { restore(uri) }, enabled = !busy && password.isNotEmpty()) { Text(stringResource(R.string.backup_restore_confirm)) }
            },
            dismissButton = { TextButton(onClick = { file = null }, enabled = !busy) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }

    ready?.let { manifest ->
        AlertDialog(
            onDismissRequest = {},
            icon = { Icon(Icons.Outlined.Restore, null) },
            title = { Text(stringResource(R.string.backup_restore_ready_title)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val date = SimpleDateFormat(stringResource(R.string.backup_date_pattern), androidx.compose.ui.platform.LocalConfiguration.current.locales[0]).format(Date(manifest.createdAt))
                    Text(
                        if (manifest.name.isBlank()) {
                            stringResource(R.string.backup_restore_ready_text_own, date)
                        } else {
                            stringResource(R.string.backup_restore_ready_text, manifest.name, date)
                        },
                    )
                    val note = when {
                        !manifest.media -> R.string.backup_restore_without_media
                        !manifest.videos -> R.string.backup_restore_without_videos
                        else -> null
                    }
                    note?.let {
                        Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { RestartActivity.restart(context) }) { Text(stringResource(R.string.backup_restore_restart)) } },
        )
    }

    return RestoreFlow(
        onStart = { if (confirmReplace) warn = true else open.launch(arrayOf("*/*")) },
        busy = phase != null,
    )
}

/**
 * Passwortfeld mit Anzeigen/Verbergen. [newPassword]: für Passwortmanager als neues Passwort
 * kennzeichnen (sonst als vorhandenes). Keine Autokorrektur – die Tastatur soll nichts lernen.
 */
@Composable
internal fun BackupPasswordField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    enabled: Boolean,
    newPassword: Boolean,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    imeAction: ImeAction = ImeAction.Done,
    onDone: () -> Unit = {},
) {
    var show by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        isError = isError,
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = imeAction),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        trailingIcon = {
            IconButton(onClick = { show = !show }) {
                Icon(
                    if (show) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    stringResource(if (show) R.string.backup_password_hide else R.string.backup_password_show),
                )
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentType = if (newPassword) ContentType.NewPassword else ContentType.Password },
    )
}

/** Fortschritt nicht bei jedem Puffer melden, sondern etwa alle 256 KiB. */
private const val PROGRESS_STEP = 256 * 1024L
