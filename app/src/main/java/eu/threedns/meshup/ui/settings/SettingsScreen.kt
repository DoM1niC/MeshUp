package eu.threedns.meshup.ui.settings

import android.app.NotificationManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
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
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.DataUsage
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PhonelinkSetup
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.data.ThemeMode
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.mesh.MeshService
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.contacts.formatShortId
import eu.threedns.meshup.ui.nav.AddContact
import eu.threedns.meshup.ui.nav.EditProfile
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.Privacy
import eu.threedns.meshup.ui.nav.SettingsPage
import kotlinx.coroutines.launch
import androidx.core.net.toUri
import androidx.compose.material.icons.outlined.Computer
import eu.threedns.meshup.ui.nav.LinkedDevices

/** Unterseiten der Einstellungen. */
object SettingsPages {
    const val ACCOUNT = "konto"
    const val CHATS = "chats"
    const val APPEARANCE = "darstellung"
    const val NOTIFICATIONS = "benachrichtigungen"
    const val CONNECTIONS = "verbindungen"
    const val STORAGE = "speicher"
    const val HELP = "hilfe"
}

/** Einstellungen wie bei WhatsApp: Profil oben, darunter Kategorien mit Symbol und Kurzbeschreibung. */
@Composable
fun SettingsScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val profile by container.settings.profile.collectAsStateWithLifecycle()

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
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(profile.avatarPath, 64.dp, name = profile.name, colorKey = container.myKey)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(profile.name, fontSize = 21.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        profile.about.ifBlank { "@" + formatShortId(container.myShortId).replace(" ", "").lowercase() },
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
            Spacer(Modifier.height(4.dp))
            CategoryRow(Icons.Outlined.Key, "Konto", "Kurz-ID, Schlüssel, Konto übertragen") { nav.open(SettingsPage(SettingsPages.ACCOUNT)) }
            CategoryRow(Icons.Outlined.Lock, "Datenschutz", "Blockierte Kontakte, selbstlöschende Nachrichten") { nav.open(Privacy) }
            CategoryRow(Icons.Outlined.Computer, "Verknüpfte Geräte", "MeshUp am Computer nutzen") { nav.open(LinkedDevices()) }
            CategoryRow(Icons.AutoMirrored.Outlined.Chat, "Chats", "Eingabe, Medienqualität beim Senden") { nav.open(SettingsPage(SettingsPages.CHATS)) }
            CategoryRow(Icons.Outlined.Palette, "Darstellung", "App-Design: Hell, Dunkel oder wie das System") { nav.open(SettingsPage(SettingsPages.APPEARANCE)) }
            CategoryRow(Icons.Outlined.Notifications, "Benachrichtigungen", "Nachrichten-, Gruppen- und Anruftöne") { nav.open(SettingsPage(SettingsPages.NOTIFICATIONS)) }
            CategoryRow(Icons.Outlined.Wifi, "Verbindungen", "WLAN, Bluetooth, im Hintergrund erreichbar") { nav.open(SettingsPage(SettingsPages.CONNECTIONS)) }
            CategoryRow(Icons.Outlined.DataUsage, "Speicher und Daten", "Mesh-Weiterleitung, Speicher für andere") { nav.open(SettingsPage(SettingsPages.STORAGE)) }
            CategoryRow(Icons.AutoMirrored.Outlined.HelpOutline, "Hilfe", "Über MeshUp, Version, Quelltext") { nav.open(SettingsPage(SettingsPages.HELP)) }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** Eine Unterseite der Einstellungen. */
@Composable
fun SettingsPageScreen(page: String) {
    val nav = LocalNavigator.current
    val snackbar = remember { SnackbarHostState() }
    val title = when (page) {
        SettingsPages.ACCOUNT -> "Konto"
        SettingsPages.CHATS -> "Chats"
        SettingsPages.APPEARANCE -> "Darstellung"
        SettingsPages.NOTIFICATIONS -> "Benachrichtigungen"
        SettingsPages.CONNECTIONS -> "Verbindungen"
        SettingsPages.STORAGE -> "Speicher und Daten"
        else -> "Hilfe"
    }
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                title = { Text(title) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            when (page) {
                SettingsPages.ACCOUNT -> AccountPage(snackbar)
                SettingsPages.CHATS -> ChatsPage()
                SettingsPages.APPEARANCE -> AppearancePage()
                SettingsPages.NOTIFICATIONS -> NotificationsPage()
                SettingsPages.CONNECTIONS -> ConnectionsPage()
                SettingsPages.STORAGE -> StoragePage()
                else -> HelpPage()
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun AccountPage(snackbar: SnackbarHostState) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    fun copy(label: String, value: String) {
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, value)))
            snackbar.showSnackbar("$label kopiert")
        }
    }
    ClickRow(Icons.Outlined.Key, "Deine Kurz-ID", formatShortId(container.myShortId)) { copy("Kurz-ID", formatShortId(container.myShortId)) }
    ClickRow(Icons.Outlined.QrCode2, "Mein QR-Code", "Zum Hinzufügen per Kamera oder NFC") { nav.open(AddContact(scan = false)) }
    ClickRow(Icons.Outlined.PhonelinkSetup, "Konto übertragen", "Auf ein neues Gerät umziehen: als verschlüsselte Datei exportieren oder wiederherstellen") {
        nav.open(eu.threedns.meshup.ui.nav.AccountTransfer())
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { copy("Schlüssel", container.myKey) }
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(32.dp))
        Column {
            Text("Öffentlicher Schlüssel", style = MaterialTheme.typography.bodyLarge)
            Text(container.myKey.chunked(16).joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                "Deine Identität ist dieses Schlüsselpaar — es gibt kein Konto und keine Telefonnummer. Der private Schlüssel verlässt das Gerät nie.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

@Composable
private fun ChatsPage() {
    val container = LocalContainer.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var qualityDialog by remember { mutableStateOf(false) }
    Header("Eingabe")
    SwitchRow(Icons.Outlined.Sync, "Enter-Taste zum Senden", "Mit der Eingabetaste wird die Nachricht gesendet", settings.enterToSend) {
        scope.launch { container.settings.setEnterToSend(it) }
    }
    Header("Medien")
    ClickRow(
        Icons.Outlined.DataUsage,
        "Medienqualität beim Senden",
        "Vorauswahl: " + (MediaQuality.entries.getOrNull(settings.mediaQuality)?.label ?: "Mittel") +
            " — Videos behalten ihre Bildrate, die Bitrate wird passend berechnet",
    ) { qualityDialog = true }
    if (qualityDialog) {
        ChoiceDialog(
            "Medienqualität",
            listOf(
                MediaQuality.LOW.ordinal to (MediaQuality.LOW.label + " — Fotos bis 1280 px, Videos 480p"),
                MediaQuality.MEDIUM.ordinal to (MediaQuality.MEDIUM.label + " — Fotos bis 1600 px, Videos 720p"),
                MediaQuality.HIGH.ordinal to (MediaQuality.HIGH.label + " — Fotos bis 2560 px, Videos 1080p"),
                MediaQuality.ORIGINAL.ordinal to (MediaQuality.ORIGINAL.label + " — unverändert als P2P-Datei, mit allen Metadaten"),
            ),
            settings.mediaQuality,
            onSelect = { scope.launch { container.settings.setMediaQuality(it) } },
            onDismiss = { qualityDialog = false },
        )
    }
}

@Composable
private fun AppearancePage() {
    val container = LocalContainer.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    Header("App-Design")
    listOf(ThemeMode.SYSTEM to "Wie das System", ThemeMode.LIGHT to "Hell", ThemeMode.DARK to "Dunkel").forEach { (mode, label) ->
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { scope.launch { container.settings.setTheme(mode) } }
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = settings.theme == mode, onClick = { scope.launch { container.settings.setTheme(mode) } })
            Spacer(Modifier.width(12.dp))
            Text(label, style = MaterialTheme.typography.bodyLarge)
        }
    }
    Text(
        "Akzentfarbe: 3DNS-Blau.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
    )
}

@Composable
private fun NotificationsPage() {
    val container = LocalContainer.current
    val context = LocalContext.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    // Kanäle kann man in Android ändern; beim Zurückkommen neu einlesen.
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose { }
    }
    val s = container.settings
    SwitchRow(Icons.Outlined.Notifications, "Benachrichtigungen", "Bei neuen Nachrichten, Reaktionen und Anrufen", settings.notifications) {
        scope.launch { s.setNotifications(it) }
    }
    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Header("Einzelchats")
    ChannelRows(context, Notifier.CHANNEL_DIRECT, refresh)
    PlainSwitch("Benachrichtigungen bei Reaktionen", "Benachrichtigungen bei Reaktionen auf von dir gesendete Nachrichten anzeigen", settings.reactionNotificationsDirect) {
        scope.launch { s.setReactionNotificationsDirect(it) }
    }
    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Header("Gruppenchats")
    ChannelRows(context, Notifier.CHANNEL_GROUPS, refresh)
    PlainSwitch("Benachrichtigungen bei Reaktionen", "Benachrichtigungen bei Reaktionen auf von dir gesendete Nachrichten anzeigen", settings.reactionNotificationsGroup) {
        scope.launch { s.setReactionNotificationsGroup(it) }
    }
    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Header("Anrufe")
    ChannelRows(context, Notifier.CHANNEL_CALLS, refresh, ringtone = true)
    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
    PlainRow("Alle Kanäle in Android", "Weitere Einstellungen der App-Benachrichtigungen") {
        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    }
}

/** Ton, Vibration, Licht und Priorität eines Kanals — Android verwaltet sie, ein Tipp öffnet den Kanal. */
@Composable
private fun ChannelRows(context: Context, channelId: String, refresh: Int, ringtone: Boolean = false) {
    val channel = remember(refresh) { context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(channelId) }
    val sound = remember(refresh) {
        channel?.sound?.let { uri ->
            runCatching { RingtoneManager.getRingtone(context, uri)?.getTitle(context) }.getOrNull()
        }?.let { "Standard ($it)" } ?: if (channel?.sound == null) "Kein Ton" else "Standard"
    }
    val open = {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, channelId),
            )
        }
        Unit
    }
    PlainRow(if (ringtone) "Klingelton" else "Benachrichtigungston", sound, onClick = open)
    PlainRow("Vibration", if (channel?.shouldVibrate() != false) "Standard" else "Aus", onClick = open)
    if (!ringtone) {
        PlainRow("Licht", if (channel?.shouldShowLights() == true) "An" else "Aus", onClick = open)
        PlainRow(
            "Benachr. mit hoher Priorität benutzen",
            if ((channel?.importance ?: NotificationManager.IMPORTANCE_HIGH) >= NotificationManager.IMPORTANCE_HIGH) {
                "An — Vorschau oben auf dem Bildschirm anzeigen"
            } else {
                "Aus"
            },
            onClick = open,
        )
    }
}

@Composable
private fun ConnectionsPage() {
    val container = LocalContainer.current
    val context = LocalContext.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val s = container.settings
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
            runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }
}

@Composable
private fun StoragePage() {
    val container = LocalContainer.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val relay by container.db.envelopes().observeRelayStats().collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()
    var relayDialog by remember { mutableStateOf(false) }
    Header("Mesh-Weiterleitung")
    SwitchRow(
        Icons.Outlined.Inventory2,
        "Nachrichten für andere weiterleiten",
        "Verschlüsselte Umschläge anderer zwischenspeichern und weitertragen — so erreichen Nachrichten auch Leute außer Reichweite",
        settings.relayEnabled,
    ) { scope.launch { container.settings.setRelayEnabled(it) } }
    ClickRow(
        Icons.Outlined.Inventory2,
        "Speicher für Weiterleitung: ${if (settings.relayLimitMb >= 1024) "${settings.relayLimitMb / 1024} GB" else "${settings.relayLimitMb} MB"}",
        relay?.let { "Belegt: ${it.count} Umschläge, ${Format.bytes(it.bytes)}" } ?: "",
    ) { relayDialog = true }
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
                                    scope.launch { container.settings.setRelayLimitMb(mb) }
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
private fun HelpPage() {
    val context = LocalContext.current
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
    }
    PlainRow(
        "MeshUp $version",
        "Serverloser P2P-Messenger. Verbindungen: Noise_XX, Nachrichten: Noise_X (X25519, ChaCha20-Poly1305, SHA-256). " +
            "Transporte: WLAN (mDNS/TCP), Bluetooth LE (L2CAP).",
    ) {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
    }
    PlainRow("Quelltext und Nightly-Builds", "git.3dns.eu/dom1nic/meshup") {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, "https://git.3dns.eu/dom1nic/meshup".toUri())) }
    }
    PlainRow("Karten", "Kartendaten © OpenStreetMap-Mitwirkende (ODbL)") {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, "https://www.openstreetmap.org/copyright".toUri())) }
    }
}

@Composable
private fun CategoryRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(28.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontSize = 17.sp)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Header(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp),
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
        Spacer(Modifier.width(28.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
        Spacer(Modifier.width(28.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Zeile ohne Symbol wie auf WhatsApps Benachrichtigungsseite. */
@Composable
private fun PlainRow(title: String, subtitle: String, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PlainSwitch(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ChoiceDialog(title: String, options: List<Pair<Int, String>>, selected: Int, onSelect: (Int) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                options.forEach { (value, label) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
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
        confirmButton = { TextButton(onClick = onDismiss) { Text("Schließen") } },
    )
}
