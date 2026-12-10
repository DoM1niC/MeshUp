package eu.threedns.meshup.ui.settings

import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.SendToMobile
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.PermMedia
import androidx.compose.material.icons.outlined.PhonelinkSetup
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.R
import eu.threedns.meshup.backup.AccountBackup
import eu.threedns.meshup.backup.BackupPassword
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsRow
import eu.threedns.meshup.ui.components.SettingsItem
import eu.threedns.meshup.ui.components.SettingsNote
import eu.threedns.meshup.ui.components.SettingsSwitch
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * „Konto übertragen“: als verschlüsselte Datei exportieren und auf dem neuen Gerät wiederherstellen.
 * [restoreOnly] beim Einrichten – dann gibt es nur das Wiederherstellen.
 */
@Composable
fun AccountTransferScreen(restoreOnly: Boolean) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var includeMedia by remember { mutableStateOf(true) }
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var exported by remember { mutableStateOf<Long?>(null) }
    var size by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(includeMedia) {
        size = withContext(Dispatchers.IO) { AccountBackup.estimateSize(context, includeMedia) }
    }

    // Wiederherstellen wie auf der Backup-Seite (gleiches Dateiformat).
    val restore = rememberRestoreFlow(confirmReplace = !restoreOnly)

    val createFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val resolver = context.applicationContext.contentResolver
        // Die Seite kann neu aufgebaut worden sein, während die Dateiauswahl offen war (Speicher knapp, hell/dunkel): Das
        // Passwort steht nur im Speicher und ist dann weg – ohne diese Prüfung entstünde eine Kontodatei mit leerem Passwort.
        if (password.isEmpty() || BackupPassword.problems(password).isNotEmpty() || password != repeat) {
            scope.launch {
                withContext(Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(resolver, uri) } }
                snackbar.showSnackbar(Strings.get(R.string.settings_transfer_export_failed, Strings.get(R.string.settings_transfer_password)))
            }
            return@rememberLauncherForActivityResult
        }
        val secret = password.toCharArray()
        progress = 0f
        scope.launch {
            var done = false
            var failure: Exception? = null
            try {
                val bytes = withContext(Dispatchers.IO) {
                    // „wt“: Ab Android 10 kürzt der Vorgabemodus „w“ eine vorhandene, größere Datei nicht mehr.
                    resolver.openOutputStream(uri, "wt")!!.use { out ->
                        AccountBackup.export(container, out, secret, includeMedia) { p -> progress = p }
                    }
                }
                done = true
                exported = bytes
                password = ""
                repeat = ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e
            } finally {
                secret.fill(' ')
                progress = null
                // Fehler oder Abbruch (Seite verlassen): Die Datei ist unvollständig – weg damit, statt sie als Kontodatei liegen zu lassen.
                if (!done) withContext(NonCancellable + Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(resolver, uri) } }
            }
            // Erst nach dem Aufräumen: showSnackbar kehrt erst zurück, wenn die Meldung wieder weg ist.
            failure?.let { snackbar.showSnackbar(Strings.get(R.string.settings_transfer_export_failed, it.message.toString())) }
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = { Text(stringResource(if (restoreOnly) R.string.settings_transfer_restore_title else R.string.settings_transfer_account)) },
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
            Box(
                Modifier
                    .padding(top = 24.dp)
                    .size(96.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Outlined.PhonelinkSetup, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(48.dp)) }
            Text(
                stringResource(R.string.settings_transfer_headline),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(top = 16.dp),
            )
            Text(
                stringResource(R.string.settings_transfer_intro),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp),
            )

            if (!restoreOnly) {
                // Konto umziehen: direkt aufs neue Handy (WLAN, Hotspot, Bluetooth), ohne Datei und Passwort.
                SettingsGroup(stringResource(R.string.settings_transfer_direct)) {
                    SettingsRow(
                        title = stringResource(R.string.settings_transfer_direct_row),
                        subtitle = stringResource(R.string.settings_transfer_direct_summary),
                        icon = Icons.AutoMirrored.Outlined.SendToMobile,
                        enabled = progress == null,
                        onClick = { nav.open(eu.threedns.meshup.ui.nav.MoveOut()) },
                    )
                }
                SettingsGroup(stringResource(R.string.settings_transfer_export)) {
                    SettingsSwitch(
                        stringResource(R.string.settings_transfer_include_media),
                        size?.let { stringResource(R.string.settings_transfer_size_estimate, Format.bytes(it)) } ?: stringResource(R.string.settings_transfer_size_calculating),
                        includeMedia,
                        icon = Icons.Outlined.PermMedia,
                        enabled = progress == null,
                    ) { includeMedia = it }
                    PasswordField(stringResource(R.string.settings_transfer_password), password, show, { show = !show }, enabled = progress == null) { password = it }
                    PasswordField(stringResource(R.string.settings_transfer_password_repeat), repeat, show, { show = !show }, enabled = progress == null) { repeat = it }
                }
                // Dieselben Mindestanforderungen wie beim Backup: die Datei enthält ebenso den privaten Schlüssel.
                val problems = BackupPassword.problems(password)
                val problem = if (password.isEmpty()) null else problems.firstOrNull()
                val mismatch = repeatMismatch(password, repeat)
                Text(
                    when {
                        problem != null -> passwordProblemText(problem)
                        mismatch -> stringResource(R.string.settings_transfer_password_mismatch)
                        else -> stringResource(R.string.settings_transfer_password_hint)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (problem != null || mismatch) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 8.dp),
                )
                val p = progress
                if (p != null) {
                    val animated by animateFloatAsState(p, WavyProgressIndicatorDefaults.ProgressAnimationSpec, label = "export")
                    LinearWavyProgressIndicator(progress = { animated }, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp))
                    Text(stringResource(R.string.settings_transfer_encrypting, (p * 100).toInt()), style = MaterialTheme.typography.bodyMedium)
                } else {
                    Button(
                        onClick = {
                            val date = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
                            createFile.launch("MeshUp-Konto-$date.${AccountBackup.EXTENSION}")
                        },
                        enabled = password.isNotEmpty() && problems.isEmpty() && password == repeat,
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(containerColor = MeshTheme.chat.sendButton, contentColor = MeshTheme.chat.onSendButton),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).height(48.dp),
                    ) { Text(stringResource(R.string.settings_transfer_export_button), fontWeight = FontWeight.SemiBold) }
                }
            }

            SettingsGroup(stringResource(R.string.settings_transfer_restore)) {
                SettingsNote(
                    stringResource(if (restoreOnly) R.string.settings_transfer_restore_only_info else R.string.settings_transfer_restore_info),
                    indent = false,
                )
            }
            OutlinedButton(
                onClick = { restore.start() },
                enabled = !restore.busy,
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).height(48.dp),
            ) { Text(stringResource(R.string.settings_transfer_choose_file)) }
            Row(Modifier.padding(horizontal = 32.dp, vertical = 16.dp), verticalAlignment = Alignment.Top) {
                Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.settings_transfer_security_info),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    exported?.let { bytes ->
        AlertDialog(
            onDismissRequest = { exported = null },
            title = { Text(stringResource(R.string.settings_transfer_exported_title)) },
            text = { Text(stringResource(R.string.settings_transfer_exported_text, Format.bytes(bytes))) },
            confirmButton = { TextButton(onClick = { exported = null }) { Text(stringResource(R.string.settings_ok)) } },
        )
    }
}

/** Passwortfeld auf der Fläche einer Gruppe: ohne eigenen Rahmen und Hintergrund, beim Bearbeiten unten eine Linie. */
@Composable
private fun PasswordField(label: String, value: String, show: Boolean, onToggle: () -> Unit, enabled: Boolean, onChange: (String) -> Unit) {
    SettingsItem(padded = false) {
        TextField(
            value = value,
            onValueChange = onChange,
            label = { Text(label) },
            singleLine = true,
            enabled = enabled,
            leadingIcon = { Icon(Icons.Outlined.Password, null) },
            visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                IconButton(onClick = onToggle) {
                    Icon(if (show) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, stringResource(if (show) R.string.settings_transfer_hide_password else R.string.settings_transfer_show_password))
                }
            },
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                disabledContainerColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
            ),
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        )
    }
}
