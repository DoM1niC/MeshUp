package eu.threedns.meshup.ui.settings

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhonelinkSetup
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.data.AccountBackup
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

    var importUri by remember { mutableStateOf<Uri?>(null) }
    var importPassword by remember { mutableStateOf("") }
    var importing by remember { mutableStateOf<Long?>(null) }
    var importError by remember { mutableStateOf<String?>(null) }
    var restored by remember { mutableStateOf<AccountBackup.Manifest?>(null) }

    val createFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val secret = password.toCharArray()
        progress = 0f
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)!!.use { out ->
                        AccountBackup.export(container, out, secret, includeMedia) { p -> progress = p }
                    }
                }
            }.onSuccess {
                exported = it
                password = ""
                repeat = ""
            }.onFailure {
                snackbar.showSnackbar("Export fehlgeschlagen: ${it.message}")
            }
            secret.fill(' ')
            progress = null
        }
    }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importUri = uri
            importPassword = ""
            importError = null
        }
    }

    fun restore(uri: Uri) {
        val secret = importPassword.toCharArray()
        importing = 0L
        importError = null
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)!!.use { input ->
                        AccountBackup.stageImport(container, input, secret) { n -> importing = n }
                    }
                }
            }.onSuccess {
                importUri = null
                restored = it
            }.onFailure {
                importError = it.message ?: "Wiederherstellen fehlgeschlagen"
            }
            secret.fill(' ')
            importing = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                title = { Text(if (restoreOnly) "Konto wiederherstellen" else "Konto übertragen") },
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
                "Auf ein neues Gerät umziehen",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(top = 16.dp),
            )
            Text(
                "Dein Konto ist dein Schlüssel – es liegt nur auf diesem Gerät. Für den Umzug packt MeshUp Schlüssel, " +
                    "Kontakte, Gruppen, Chats und auf Wunsch Medien in eine Datei, verschlüsselt mit deinem Passwort.",
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp),
            )

            if (!restoreOnly) {
                SectionTitle("Exportieren")
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Fotos, Videos und Dateien mitnehmen", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            size?.let { "Etwa ${Format.bytes(it)}" } ?: "Größe wird berechnet …",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = includeMedia, onCheckedChange = { includeMedia = it }, enabled = progress == null)
                }
                PasswordField("Passwort", password, show, { show = !show }, enabled = progress == null) { password = it }
                PasswordField("Passwort wiederholen", repeat, show, { show = !show }, enabled = progress == null) { repeat = it }
                val tooShort = password.isNotEmpty() && password.length < AccountBackup.MIN_PASSWORD
                val mismatch = repeat.isNotEmpty() && repeat != password
                Text(
                    when {
                        tooShort -> "Mindestens ${AccountBackup.MIN_PASSWORD} Zeichen"
                        mismatch -> "Die Passwörter stimmen nicht überein"
                        else -> "Ohne das Passwort lässt sich die Datei nicht öffnen – auch nicht von uns. Gut merken!"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (tooShort || mismatch) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
                )
                val p = progress
                if (p != null) {
                    LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp))
                    Text("Wird verschlüsselt … ${(p * 100).toInt()} %", style = MaterialTheme.typography.bodyMedium)
                } else {
                    Button(
                        onClick = {
                            val date = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
                            createFile.launch("MeshUp-Konto-$date.${AccountBackup.EXTENSION}")
                        },
                        enabled = password.length >= AccountBackup.MIN_PASSWORD && password == repeat,
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(containerColor = MeshTheme.chat.sendButton, contentColor = MeshTheme.chat.onSendButton),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).height(48.dp),
                    ) { Text("Konto exportieren", fontWeight = FontWeight.SemiBold) }
                }
                HorizontalDivider(Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
            }

            SectionTitle("Wiederherstellen")
            Text(
                if (restoreOnly) {
                    "Wähle die exportierte Datei von deinem alten Gerät und gib das Passwort ein."
                } else {
                    "Ersetzt das Konto auf diesem Gerät durch das aus der Datei – mit allen Chats."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
            )
            OutlinedButton(
                onClick = { openFile.launch(arrayOf("*/*")) },
                enabled = importing == null,
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).height(48.dp),
            ) { Text("Datei wählen …") }
            Row(Modifier.padding(horizontal = 24.dp, vertical = 16.dp), verticalAlignment = Alignment.Top) {
                Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    "Verschlüsselt mit Argon2id und ChaCha20-Poly1305. Die Datei verlässt dein Gerät nur, wenn du sie selbst " +
                        "kopierst – per Kabel, Cloud oder Nearby Share.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    importUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { if (importing == null) importUri = null },
            title = { Text("Passwort der Kontodatei") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = importPassword,
                        onValueChange = { importPassword = it },
                        label = { Text("Passwort") },
                        singleLine = true,
                        enabled = importing == null,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                    importing?.let { Text("Wird entschlüsselt … ${Format.bytes(it)}", style = MaterialTheme.typography.bodySmall) }
                    importError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    if (!restoreOnly) {
                        Row(verticalAlignment = Alignment.Top) {
                            Icon(Icons.Outlined.WarningAmber, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Das Konto auf diesem Gerät wird dabei ersetzt.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { restore(uri) }, enabled = importing == null && importPassword.isNotEmpty()) { Text("Wiederherstellen") }
            },
            dismissButton = { TextButton(onClick = { importUri = null }, enabled = importing == null) { Text("Abbrechen") } },
        )
    }
    exported?.let { bytes ->
        AlertDialog(
            onDismissRequest = { exported = null },
            title = { Text("Konto exportiert") },
            text = {
                Text(
                    "Die Datei (${Format.bytes(bytes)}) ist gespeichert. Auf dem neuen Gerät: MeshUp installieren, beim Start " +
                        "„Konto wiederherstellen“ wählen, Datei öffnen und das Passwort eingeben.\n\n" +
                        "Nutze MeshUp danach nicht mehr auf diesem Gerät – sonst kommen Nachrichten nur auf einem der beiden an.",
                )
            },
            confirmButton = { TextButton(onClick = { exported = null }) { Text("OK") } },
        )
    }
    restored?.let { manifest ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Konto bereit") },
            text = {
                Text(
                    "Das Konto von „${manifest.name.ifBlank { "dir" }}“ vom " +
                        "${SimpleDateFormat("d. MMMM yyyy, HH:mm", Locale.GERMANY).format(Date(manifest.createdAt))} " +
                        "wird übernommen. MeshUp startet dafür neu.",
                )
            },
            confirmButton = { TextButton(onClick = { restartApp(context) }) { Text("Neu starten") } },
        )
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
private fun PasswordField(label: String, value: String, show: Boolean, onToggle: () -> Unit, enabled: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = {
            IconButton(onClick = onToggle) {
                Icon(if (show) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, if (show) "Verbergen" else "Anzeigen")
            }
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
    )
}

/** Startet die App neu, damit das vorbereitete Konto beim Start übernommen wird. */
private fun restartApp(context: Context) = eu.threedns.meshup.RestartActivity.restart(context)
