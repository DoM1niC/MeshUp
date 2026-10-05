package eu.threedns.meshup.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.material3.toShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.backup.AccountBackup
import eu.threedns.meshup.backup.BackupFrequency
import eu.threedns.meshup.backup.BackupManager
import eu.threedns.meshup.backup.BackupNames
import eu.threedns.meshup.backup.BackupPassword
import eu.threedns.meshup.backup.BackupSettings
import eu.threedns.meshup.backup.BackupState
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * „Chat-Backup“: Backup-Passwort, Backup von Hand (Datei per Storage Access Framework anlegen),
 * automatisches Backup in einen gewählten Ordner und Wiederherstellen (mit Warnung). Mit
 * [restoreOnly] beim Einrichten nur das Wiederherstellen.
 */
@Composable
fun BackupScreen(restoreOnly: Boolean) {
    val nav = LocalNavigator.current
    val snackbar = remember { SnackbarHostState() }
    val restore = rememberRestoreFlow(confirmReplace = !restoreOnly)
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = { Text(stringResource(if (restoreOnly) R.string.backup_restore_title else R.string.backup_title)) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (restoreOnly) {
                Hero(Icons.Outlined.Restore, stringResource(R.string.backup_restore_headline), stringResource(R.string.backup_restore_only_info))
                FilledAction(stringResource(R.string.backup_restore_choose), Icons.Outlined.Restore, enabled = !restore.busy) { restore.start() }
            } else {
                Hero(Icons.Outlined.CloudUpload, stringResource(R.string.backup_headline), stringResource(R.string.backup_intro))
                BackupContent(snackbar, restore)
            }
            InfoText(Icons.Outlined.Lock, stringResource(R.string.backup_security_info), Modifier.padding(top = 8.dp, bottom = 24.dp))
        }
    }
}

private enum class PasswordDialog { SET, CHANGE, CHECK }

@Composable
private fun BackupContent(snackbar: SnackbarHostState, restore: RestoreFlow) {
    val container = LocalContainer.current
    val backups = container.backups
    val settings by backups.settings.collectAsStateWithLifecycle()
    val state by backups.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val running = state is BackupState.Running

    var passwordDialog by remember { mutableStateOf<PasswordDialog?>(null) }
    var frequencyDialog by remember { mutableStateOf(false) }
    var keepDialog by remember { mutableStateOf(false) }
    var estimate by remember { mutableStateOf<AccountBackup.SizeEstimate?>(null) }
    LaunchedEffect(Unit) { estimate = withContext(Dispatchers.IO) { runCatching { backups.estimate() }.getOrNull() } }
    // Die Berechtigung für den Ordner kann man in Android entziehen: beim Zurückkommen neu prüfen.
    var folderOk by remember { mutableStateOf(true) }
    LifecycleResumeEffect(settings.folderUri) {
        folderOk = settings.folderUri == null || backups.folderAccessible()
        onPauseOrDispose { }
    }

    val createFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) backups.startManual(uri)
    }
    val chooseFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching { backups.setFolder(uri) }
                    .onSuccess { folderOk = true }
                    .onFailure { snackbar.showSnackbar(Strings.get(R.string.backup_error_folder)) }
            }
        }
    }

    StatusCard(settings, state, onCancel = backups::cancel)

    // Backup-Passwort
    SectionTitle(stringResource(R.string.backup_password_section))
    if (!settings.hasPassword) {
        BodyText(stringResource(R.string.backup_password_none))
        FilledAction(stringResource(R.string.backup_password_set), Icons.Outlined.Key) { passwordDialog = PasswordDialog.SET }
    } else {
        ClickRow(Icons.Outlined.Password, stringResource(R.string.backup_password_change), stringResource(R.string.backup_password_change_summary)) {
            passwordDialog = PasswordDialog.CHANGE
        }
        ClickRow(Icons.Outlined.VerifiedUser, stringResource(R.string.backup_password_check), stringResource(R.string.backup_password_check_summary)) {
            passwordDialog = PasswordDialog.CHECK
        }
    }
    Divider()

    // Backup erstellen
    SectionTitle(stringResource(R.string.backup_create_section))
    val size = estimate?.let { e ->
        if (settings.includeVideos || e.videos == 0L) {
            stringResource(R.string.backup_size_with_videos, Format.bytes(e.total))
        } else {
            stringResource(R.string.backup_size_without_videos, Format.bytes(e.withoutVideos), Format.bytes(e.videos))
        }
    } ?: stringResource(R.string.backup_size_calculating)
    SwitchRow(Icons.Outlined.Movie, stringResource(R.string.backup_include_videos), size, settings.includeVideos, enabled = !running) {
        scope.launch { backups.setIncludeVideos(it) }
    }
    FilledAction(stringResource(R.string.backup_create_button), Icons.Outlined.Save, enabled = settings.hasPassword && !running) {
        createFile.launch(BackupNames.manual(System.currentTimeMillis()))
    }
    InfoText(null, stringResource(R.string.backup_create_hint))
    Divider()

    // Automatisches Backup
    SectionTitle(stringResource(R.string.backup_auto_section))
    ClickRow(Icons.Outlined.Schedule, stringResource(R.string.backup_auto_frequency), frequencyLabel(settings.frequency)) { frequencyDialog = true }
    ClickRow(
        Icons.Outlined.Folder,
        stringResource(R.string.backup_auto_folder),
        when {
            settings.folderUri == null -> stringResource(R.string.backup_auto_folder_none)
            !folderOk -> stringResource(R.string.backup_error_folder)
            else -> settings.folderName ?: settings.folderUri.orEmpty()
        },
        subtitleColor = if (settings.folderUri != null && !folderOk) MaterialTheme.colorScheme.error else null,
    ) { chooseFolder.launch(null) }
    ClickRow(Icons.Outlined.History, stringResource(R.string.backup_auto_keep), pluralStringResource(R.plurals.backup_auto_keep_value, settings.keep, settings.keep)) {
        keepDialog = true
    }
    ClickRow(
        Icons.Outlined.Sync,
        stringResource(R.string.backup_auto_now),
        stringResource(R.string.backup_auto_now_summary),
        enabled = settings.hasPassword && settings.folderUri != null && folderOk && !running,
    ) { backups.startAutomaticNow() }
    if (settings.frequency != BackupFrequency.OFF) {
        val missing = when {
            !settings.hasPassword -> R.string.backup_auto_needs_password
            settings.folderUri == null || !folderOk -> R.string.backup_auto_needs_folder
            else -> null
        }
        missing?.let { InfoText(Icons.Outlined.WarningAmber, stringResource(it), color = MaterialTheme.colorScheme.error) }
    }
    InfoText(Icons.Outlined.Key, stringResource(R.string.backup_auto_key_info))
    InfoText(Icons.Outlined.BatteryChargingFull, stringResource(R.string.backup_auto_conditions))
    Divider()

    // Wiederherstellen
    SectionTitle(stringResource(R.string.backup_restore_section))
    BodyText(stringResource(R.string.backup_restore_info))
    OutlinedButton(
        onClick = { restore.start() },
        enabled = !restore.busy && !running,
        shapes = ButtonDefaults.shapes(),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).height(48.dp),
    ) {
        Icon(Icons.Outlined.Restore, null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.backup_restore_choose))
    }

    // Dialoge
    when (passwordDialog) {
        PasswordDialog.SET, PasswordDialog.CHANGE -> SetPasswordDialog(
            change = passwordDialog == PasswordDialog.CHANGE,
            onDismiss = { passwordDialog = null },
            onSet = { secret ->
                backups.setPassword(secret)
                snackbar.showSnackbar(Strings.get(R.string.backup_password_saved))
            },
        )
        PasswordDialog.CHECK -> CheckPasswordDialog(onDismiss = { passwordDialog = null }, onCheck = backups::checkPassword)
        null -> Unit
    }
    if (frequencyDialog) {
        ChoiceDialog(
            title = stringResource(R.string.backup_auto_frequency),
            options = BackupFrequency.entries.map { it to frequencyLabel(it) },
            selected = settings.frequency,
            onSelect = { frequency ->
                scope.launch { backups.setFrequency(frequency) }
                // Ohne Ordner läuft nichts: gleich danach fragen.
                if (frequency != BackupFrequency.OFF && settings.folderUri == null) chooseFolder.launch(null)
            },
            onDismiss = { frequencyDialog = false },
        )
    }
    if (keepDialog) {
        ChoiceDialog(
            title = stringResource(R.string.backup_auto_keep),
            options = BackupSettings.KEEP_OPTIONS.map { it to pluralStringResource(R.plurals.backup_auto_keep_value, it, it) },
            selected = settings.keep,
            onSelect = { scope.launch { backups.setKeep(it) } },
            onDismiss = { keepDialog = false },
        )
    }
    ResultDialog(state, backups)
}

/** Ergebnis eines von Hand angestoßenen Backups. */
@Composable
private fun ResultDialog(state: BackupState, backups: BackupManager) {
    when (state) {
        is BackupState.Done -> AlertDialog(
            onDismissRequest = backups::acknowledge,
            icon = { Icon(Icons.Outlined.CloudDone, null) },
            title = { Text(stringResource(R.string.backup_done_title)) },
            text = { Text(stringResource(R.string.backup_done_text, state.name, Format.bytes(state.bytes))) },
            confirmButton = { TextButton(onClick = backups::acknowledge) { Text(stringResource(R.string.settings_ok)) } },
        )
        is BackupState.Failed -> AlertDialog(
            onDismissRequest = backups::acknowledge,
            icon = { Icon(Icons.Outlined.ErrorOutline, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(stringResource(R.string.backup_failed_title)) },
            text = { Text(state.message) },
            confirmButton = { TextButton(onClick = backups::acknowledge) { Text(stringResource(R.string.settings_ok)) } },
        )
        else -> Unit
    }
}

/** Letztes Backup bzw. Fortschritt des laufenden, mit Abbrechen. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StatusCard(settings: BackupSettings, state: BackupState, onCancel: () -> Unit) {
    val running = state as? BackupState.Running
    val failed = running == null && settings.lastError != null && settings.lastFailure > settings.lastSuccess
    val icon = when {
        running != null -> Icons.Outlined.CloudUpload
        failed -> Icons.Outlined.ErrorOutline
        settings.lastSuccess > 0 -> Icons.Outlined.CloudDone
        else -> Icons.Outlined.CloudOff
    }
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Column(Modifier.animateContentSize().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CookieBadge(icon, spinning = running != null, error = failed)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.backup_last), style = MaterialTheme.typography.titleMedium)
                    Text(lastBackupText(settings), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (failed) {
                        Text(
                            stringResource(R.string.backup_last_failed, settings.lastError.orEmpty()),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
            if (running != null) {
                val progress by animateFloatAsState(running.progress, WavyProgressIndicatorDefaults.ProgressAnimationSpec, label = "backup")
                Spacer(Modifier.height(14.dp))
                LinearWavyProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.backup_running, (running.progress * 100).toInt()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onCancel) { Text(stringResource(R.string.backup_cancel)) }
                }
            }
        }
    }
}

/** „3. Oktober 2026, 14:30 · 1,2 GB“ bzw. „Noch kein Backup“. */
@Composable
internal fun lastBackupText(settings: BackupSettings): String {
    if (settings.lastSuccess <= 0) return stringResource(R.string.backup_last_never)
    val date = SimpleDateFormat(stringResource(R.string.backup_date_pattern), Locale.getDefault()).format(Date(settings.lastSuccess))
    return stringResource(if (settings.lastAutomatic) R.string.backup_last_value_auto else R.string.backup_last_value, date, Format.bytes(settings.lastBytes))
}

@Composable
private fun frequencyLabel(frequency: BackupFrequency): String = stringResource(
    when (frequency) {
        BackupFrequency.OFF -> R.string.backup_frequency_off
        BackupFrequency.DAILY -> R.string.backup_frequency_daily
        BackupFrequency.WEEKLY -> R.string.backup_frequency_weekly
    },
)

/**
 * Backup-Passwort festlegen oder ändern: zweimal eingeben, Mindestanforderungen und Stärke
 * ([BackupPassword]), Warnung. Danach leitet [onSet] den Backup-Schlüssel ab (1–3 s, Argon2id).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SetPasswordDialog(change: Boolean, onDismiss: () -> Unit, onSet: suspend (CharArray) -> Unit) {
    val scope = rememberCoroutineScope()
    // Nur im Speicher (nie rememberSaveable), nach dem Festlegen geleert.
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var deriving by remember { mutableStateOf(false) }
    val problems = BackupPassword.problems(password)
    val mismatch = repeatMismatch(password, repeat)
    val valid = password.isNotEmpty() && problems.isEmpty() && repeat == password

    fun submit() {
        if (!valid || deriving) return
        val secret = password.toCharArray()
        deriving = true
        scope.launch {
            try {
                onSet(secret)
                password = ""
                repeat = ""
                onDismiss()
            } finally {
                secret.fill(' ')
                deriving = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!deriving) onDismiss() },
        icon = { Icon(Icons.Outlined.Password, null) },
        title = { Text(stringResource(if (change) R.string.backup_password_dialog_change_title else R.string.backup_password_dialog_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BackupPasswordField(
                    value = password,
                    onChange = { password = it },
                    label = stringResource(R.string.backup_password_label),
                    enabled = !deriving,
                    newPassword = true,
                    imeAction = ImeAction.Next,
                )
                if (password.isNotEmpty()) {
                    StrengthMeter(BackupPassword.strength(password))
                    problems.forEach { Requirement(passwordProblemText(it)) }
                }
                BackupPasswordField(
                    value = repeat,
                    onChange = { repeat = it },
                    label = stringResource(R.string.backup_password_repeat),
                    enabled = !deriving,
                    newPassword = true,
                    isError = mismatch,
                    onDone = ::submit,
                )
                if (mismatch) Requirement(stringResource(R.string.backup_password_mismatch))
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.errorContainer) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
                        Icon(Icons.Outlined.WarningAmber, null, tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(stringResource(R.string.backup_password_warning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                            if (change) {
                                Text(
                                    stringResource(R.string.backup_password_change_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }
                }
                Text(stringResource(R.string.backup_password_tip), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (deriving) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LoadingIndicator(Modifier.size(32.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.backup_password_deriving), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = ::submit, enabled = valid && !deriving) { Text(stringResource(R.string.backup_password_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !deriving) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

/** „Passwort prüfen“: weiß man es noch? (Argon2id, 1–3 s.) */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CheckPasswordDialog(onDismiss: () -> Unit, onCheck: suspend (CharArray) -> Boolean) {
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Boolean?>(null) }

    fun check() {
        if (password.isEmpty() || checking) return
        val secret = password.toCharArray()
        checking = true
        result = null
        scope.launch {
            try {
                result = onCheck(secret)
            } finally {
                secret.fill(' ')
                checking = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!checking) onDismiss() },
        icon = { Icon(Icons.Outlined.VerifiedUser, null) },
        title = { Text(stringResource(R.string.backup_password_check)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BackupPasswordField(
                    value = password,
                    onChange = {
                        password = it
                        result = null
                    },
                    label = stringResource(R.string.backup_password_label),
                    enabled = !checking,
                    newPassword = false,
                    onDone = ::check,
                )
                when {
                    checking -> LoadingIndicator(Modifier.size(32.dp))
                    result == true -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.backup_password_check_ok), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
                    }
                    result == false -> Requirement(stringResource(R.string.backup_password_check_wrong))
                }
            }
        },
        confirmButton = {
            if (result == true) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_close)) }
            } else {
                TextButton(onClick = ::check, enabled = password.isNotEmpty() && !checking) { Text(stringResource(R.string.backup_password_check_button)) }
            }
        },
        dismissButton = {
            if (result != true) TextButton(onClick = onDismiss, enabled = !checking) { Text(stringResource(R.string.settings_cancel)) }
        },
    )
}

/** Was dem Passwort fehlt, als Text (auch für „Konto übertragen“). */
@Composable
internal fun passwordProblemText(problem: BackupPassword.Problem): String = when (problem) {
    BackupPassword.Problem.TOO_SHORT -> pluralStringResource(R.plurals.backup_password_too_short, BackupPassword.MIN_LENGTH, BackupPassword.MIN_LENGTH)
    BackupPassword.Problem.ONLY_DIGITS -> stringResource(R.string.backup_password_only_digits)
    BackupPassword.Problem.TOO_SIMPLE -> stringResource(R.string.backup_password_too_simple)
}

/**
 * Passt die Wiederholung nicht? Erst melden, wenn sie nicht mehr der Anfang des Passworts ist oder
 * mindestens so lang – nicht schon beim Tippen des ersten Zeichens.
 */
internal fun repeatMismatch(password: String, repeat: String): Boolean =
    repeat.isNotEmpty() && repeat != password && (repeat.length >= password.length || !password.startsWith(repeat))

/** Drei Balken: 0 = erfüllt die Anforderungen nicht, 1 ausreichend, 2 gut, 3 stark. */
@Composable
private fun StrengthMeter(strength: Int) {
    val scheme = MaterialTheme.colorScheme
    val color = when (strength) {
        0 -> scheme.error
        1 -> scheme.tertiary
        else -> scheme.primary
    }
    val label = stringResource(
        when (strength) {
            0 -> R.string.backup_strength_weak
            1 -> R.string.backup_strength_fair
            2 -> R.string.backup_strength_good
            else -> R.string.backup_strength_strong
        },
    )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(3) { i ->
                Box(
                    Modifier
                        .weight(1f)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(if (i < strength) color else scheme.outlineVariant),
                )
            }
        }
        Text(stringResource(R.string.backup_strength, label), style = MaterialTheme.typography.bodySmall, color = color)
    }
}

@Composable
private fun Requirement(text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(Icons.Outlined.ErrorOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun <T> ChoiceDialog(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { (value, label) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                onSelect(value)
                                onDismiss()
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = value == selected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(label)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_close)) } },
    )
}

@Composable
private fun Hero(icon: ImageVector, headline: String, text: String) {
    Box(
        Modifier
            .padding(top = 24.dp)
            .size(96.dp)
            .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(48.dp)) }
    Text(headline, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 16.dp))
    Text(
        text,
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp),
    )
}

/** Symbol in einer Keks-Form (M3 Expressive); dreht sich langsam, solange ein Backup läuft. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CookieBadge(icon: ImageVector, spinning: Boolean, error: Boolean) {
    val container = if (error) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primary
    val content = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimary
    val rotation = if (spinning) {
        val transition = rememberInfiniteTransition(label = "badge")
        transition.animateFloat(0f, 360f, infiniteRepeatable(tween(8_000, easing = LinearEasing)), label = "rotation").value
    } else {
        0f
    }
    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(44.dp)
                .graphicsLayer { rotationZ = rotation }
                .clip(MaterialShapes.Cookie9Sided.toShape())
                .background(container),
        )
        Icon(icon, null, tint = content, modifier = Modifier.size(22.dp))
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FilledAction(text: String, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shapes = ButtonDefaults.shapes(),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).height(48.dp),
    ) {
        Icon(icon, null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun BodyText(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
    )
}

/** Kleiner Hinweis mit Symbol (z. B. Schloss, Warnung). */
@Composable
private fun InfoText(icon: ImageVector?, text: String, modifier: Modifier = Modifier, color: Color? = null) {
    val tint = color ?: MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp), verticalAlignment = Alignment.Top) {
        if (icon != null) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.bodySmall, color = tint)
    }
}

@Composable
private fun Divider() {
    HorizontalDivider(Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun ClickRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean = true,
    subtitleColor: Color? = null,
    onClick: () -> Unit,
) {
    val alpha = if (enabled) 1f else 0.38f
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .graphicsLayer { this.alpha = alpha },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(28.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = subtitleColor ?: MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SwitchRow(icon: ImageVector, title: String, subtitle: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onChange(!checked) }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(28.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}
