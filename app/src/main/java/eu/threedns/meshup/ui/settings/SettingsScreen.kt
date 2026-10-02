package eu.threedns.meshup.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.KeyboardReturn
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PhotoSizeSelectLarge
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.data.ThemeMode
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.mesh.MeshService
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.contacts.formatShortId
import eu.threedns.meshup.ui.nav.AddContact
import eu.threedns.meshup.ui.nav.EditProfile
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val profile by container.settings.profile.collectAsStateWithLifecycle()
    val relay by container.db.envelopes().observeRelayStats().collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()
    var themeDialog by remember { mutableStateOf(false) }
    var relayDialog by remember { mutableStateOf(false) }
    var qualityDialog by remember { mutableStateOf(false) }
    val s = container.settings

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                title = { Text("Einstellungen") },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { nav.open(EditProfile) }
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(profile.avatarPath, 64.dp)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(profile.name, style = MaterialTheme.typography.titleLarge)
                    Text(
                        profile.about.ifBlank { "Hey, ich nutze MeshUp!" },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = { nav.open(AddContact(scan = false)) }) {
                    Icon(Icons.Outlined.QrCode2, "Mein QR-Code", tint = MaterialTheme.colorScheme.primary)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Header("Verbindungen")
            SwitchRow(Icons.Outlined.Wifi, "WLAN & Hotspot", "Geräte im selben Netz finden (mDNS) und feste Adressen", settings.lanEnabled) {
                scope.launch { s.setLanEnabled(it) }
            }
            SwitchRow(Icons.Outlined.Bluetooth, "Bluetooth LE", "Geräte in Funkreichweite, auch ganz ohne Netz", settings.bluetoothEnabled) {
                scope.launch { s.setBluetoothEnabled(it) }
            }
            SwitchRow(
                Icons.Outlined.Sync,
                "Im Hintergrund erreichbar",
                "Nachrichten und Anrufe auch bei geschlossener App empfangen",
                settings.runInBackground,
            ) { enabled ->
                scope.launch {
                    s.setRunInBackground(enabled)
                    if (enabled) MeshService.start(context)
                }
            }
            val power = context.getSystemService(PowerManager::class.java)
            if (power != null && !power.isIgnoringBatteryOptimizations(context.packageName)) {
                ClickRow(Icons.Outlined.BatteryAlert, "Akku-Optimierung ausnehmen", "Verhindert, dass Android die Verbindungen im Hintergrund kappt") {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                }
            }

            Header("Mesh-Weiterleitung")
            SwitchRow(
                Icons.Outlined.Inventory2,
                "Nachrichten für andere weiterleiten",
                "Verschlüsselte Umschläge anderer zwischenspeichern und weitertragen — so erreichen Nachrichten auch Leute außer Reichweite",
                settings.relayEnabled,
            ) { scope.launch { s.setRelayEnabled(it) } }
            ClickRow(
                Icons.Outlined.Inventory2,
                "Speicher für Weiterleitung: ${settings.relayLimitMb} MB",
                relay?.let { "Belegt: ${it.count} Umschläge, ${Format.bytes(it.bytes)}" } ?: "",
            ) { relayDialog = true }

            Header("Datenschutz")
            SwitchRow(Icons.Outlined.DoneAll, "Lesebestätigungen", "Blaue Häkchen senden", settings.readReceipts) {
                scope.launch { s.setReadReceipts(it) }
            }
            ClickRow(Icons.Outlined.Key, "Deine Kurz-ID", formatShortId(container.myShortId)) {}

            Header("Chats")
            ClickRow(
                Icons.Outlined.DarkMode,
                "Design",
                when (settings.theme) {
                    ThemeMode.LIGHT -> "Hell"
                    ThemeMode.DARK -> "Dunkel"
                    else -> "Systemstandard"
                },
            ) { themeDialog = true }
            ClickRow(
                Icons.Outlined.PhotoSizeSelectLarge,
                "Medienqualität beim Senden",
                "Vorauswahl: " + (MediaQuality.entries.getOrNull(settings.mediaQuality)?.label ?: "Mittel") +
                    " — Videos behalten ihre Bildrate, die Bitrate wird passend berechnet",
            ) { qualityDialog = true }
            SwitchRow(Icons.Outlined.KeyboardReturn, "Enter-Taste zum Senden", "Mit der Eingabetaste wird die Nachricht gesendet", settings.enterToSend) {
                scope.launch { s.setEnterToSend(it) }
            }

            Header("Benachrichtigungen")
            SwitchRow(Icons.Outlined.Notifications, "Benachrichtigungen", "Bei neuen Nachrichten", settings.notifications) {
                scope.launch { s.setNotifications(it) }
            }
            ClickRow(Icons.Outlined.Notifications, "Töne und Kanäle", "In den Systemeinstellungen anpassen") {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            }

            Header("Über")
            ClickRow(
                Icons.Outlined.Info,
                "MeshUp 0.1.0",
                "Serverloser P2P-Messenger. Verbindungen: Noise_XX, Nachrichten: Noise_X " +
                    "(X25519, ChaCha20-Poly1305, SHA-256). Transporte: WLAN (mDNS/TCP), Bluetooth LE (L2CAP).",
            ) {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    if (themeDialog) {
        AlertDialog(
            onDismissRequest = { themeDialog = false },
            title = { Text("Design wählen") },
            text = {
                Column {
                    listOf(ThemeMode.SYSTEM to "Systemstandard", ThemeMode.LIGHT to "Hell", ThemeMode.DARK to "Dunkel").forEach { (mode, label) ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    scope.launch { s.setTheme(mode) }
                                    themeDialog = false
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = settings.theme == mode, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(label)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { themeDialog = false }) { Text("Schließen") } },
        )
    }
    if (qualityDialog) {
        AlertDialog(
            onDismissRequest = { qualityDialog = false },
            title = { Text("Medienqualität") },
            text = {
                Column {
                    listOf(
                        MediaQuality.LOW to "Fotos bis 1280 px, Videos 480p",
                        MediaQuality.MEDIUM to "Fotos bis 1600 px, Videos 720p",
                        MediaQuality.HIGH to "Fotos bis 2560 px, Videos 1080p",
                        MediaQuality.ORIGINAL to "Unverändert als P2P-Datei",
                    ).forEach { (q, hint) ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    scope.launch { s.setMediaQuality(q.ordinal) }
                                    qualityDialog = false
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = settings.mediaQuality == q.ordinal, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(q.label)
                                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { qualityDialog = false }) { Text("Schließen") } },
        )
    }
    if (relayDialog) {
        AlertDialog(
            onDismissRequest = { relayDialog = false },
            title = { Text("Speicher für Weiterleitung") },
            text = {
                Column {
                    listOf(16, 64, 256, 1024).forEach { mb ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    scope.launch { s.setRelayLimitMb(mb) }
                                    relayDialog = false
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = settings.relayLimitMb == mb, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(if (mb >= 1024) "${mb / 1024} GB" else "$mb MB")
                        }
                    }
                    TextButton(onClick = {
                        container.engine.clearRelayStore()
                        relayDialog = false
                    }) { Text("Zwischenspeicher jetzt leeren", color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = { relayDialog = false }) { Text("Schließen") } },
        )
    }
}

@Composable
private fun Header(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 72.dp, top = 20.dp, bottom = 4.dp),
    )
}

@Composable
private fun SwitchRow(icon: ImageVector, title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(32.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ClickRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(32.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
