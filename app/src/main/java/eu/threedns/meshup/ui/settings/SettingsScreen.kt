package eu.threedns.meshup.ui.settings

import android.app.LocaleManager
import android.app.NotificationManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.push.PushManager
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import eu.threedns.meshup.mesh.transport.RelayTransport
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Hub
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
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PhonelinkSetup
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.SettingsInputAntenna
import androidx.compose.material.icons.outlined.Sos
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.BuildConfig
import eu.threedns.meshup.R
import eu.threedns.meshup.call.VideoQuality
import eu.threedns.meshup.data.ThemeMode
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.mesh.MeshService
import eu.threedns.meshup.mesh.SleepPolicy
import eu.threedns.meshup.mesh.TransportState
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
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch
import androidx.core.net.toUri
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.CloudUpload
import eu.threedns.meshup.ui.nav.LinkedDevices
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.InstallMobile
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Widgets
import eu.threedns.meshup.ui.update.UpdateCard
import eu.threedns.meshup.ui.update.updateStatusText
import eu.threedns.meshup.update.UpdateRules

/** Unterseiten der Einstellungen. */
object SettingsPages {
    const val ACCOUNT = "konto"
    const val CHATS = "chats"
    const val APPEARANCE = "darstellung"
    const val NOTIFICATIONS = "benachrichtigungen"
    const val CONNECTIONS = "verbindungen"
    const val STORAGE = "speicher"
    const val ADVANCED = "erweitert"
    const val HELP = "hilfe"
}

/** Einstellungen wie bei WhatsApp: Profil oben, darunter Kategorien mit Symbol und Kurzbeschreibung. */
@Composable
fun SettingsScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val profile by container.settings.profile.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = { Text(stringResource(R.string.settings_title)) },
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
                    Icon(Icons.Outlined.QrCode2, stringResource(R.string.settings_my_qr_code), tint = MaterialTheme.colorScheme.primary)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(4.dp))
            CategoryRow(Icons.Outlined.Key, stringResource(R.string.settings_account), stringResource(R.string.settings_account_summary)) { nav.open(SettingsPage(SettingsPages.ACCOUNT)) }
            CategoryRow(Icons.Outlined.Lock, stringResource(R.string.settings_privacy), stringResource(R.string.settings_privacy_summary)) { nav.open(Privacy) }
            CategoryRow(Icons.Outlined.Computer, stringResource(R.string.settings_linked_devices), stringResource(R.string.settings_linked_devices_summary)) { nav.open(LinkedDevices()) }
            CategoryRow(Icons.AutoMirrored.Outlined.Chat, stringResource(R.string.settings_chats), stringResource(R.string.settings_chats_summary)) { nav.open(SettingsPage(SettingsPages.CHATS)) }
            CategoryRow(Icons.Outlined.Palette, stringResource(R.string.settings_appearance), stringResource(R.string.settings_appearance_summary)) { nav.open(SettingsPage(SettingsPages.APPEARANCE)) }
            CategoryRow(Icons.Outlined.Notifications, stringResource(R.string.settings_notifications), stringResource(R.string.settings_notifications_summary)) { nav.open(SettingsPage(SettingsPages.NOTIFICATIONS)) }
            CategoryRow(Icons.Outlined.Wifi, stringResource(R.string.settings_connections), stringResource(R.string.settings_connections_summary)) { nav.open(SettingsPage(SettingsPages.CONNECTIONS)) }
            CategoryRow(
                Icons.Outlined.Sos,
                stringResource(R.string.sos_settings),
                stringResource(if (settings.sosEnabled) R.string.sos_settings_summary else R.string.sos_settings_summary_off),
            ) { nav.open(eu.threedns.meshup.ui.nav.EmergencySettings) }
            CategoryRow(Icons.Outlined.DataUsage, stringResource(R.string.settings_storage), stringResource(R.string.settings_storage_summary)) { nav.open(SettingsPage(SettingsPages.STORAGE)) }
            LanguageRow()
            CategoryRow(Icons.Outlined.Tune, stringResource(R.string.settings_advanced), stringResource(R.string.settings_advanced_summary)) { nav.open(SettingsPage(SettingsPages.ADVANCED)) }
            CategoryRow(Icons.AutoMirrored.Outlined.HelpOutline, stringResource(R.string.settings_help), stringResource(R.string.settings_help_summary)) { nav.open(SettingsPage(SettingsPages.HELP)) }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** Eine Unterseite der Einstellungen. */
@Composable
fun SettingsPageScreen(page: String) {
    val nav = LocalNavigator.current
    val snackbar = remember { SnackbarHostState() }
    val title = stringResource(
        when (page) {
            SettingsPages.ACCOUNT -> R.string.settings_account
            SettingsPages.CHATS -> R.string.settings_chats
            SettingsPages.APPEARANCE -> R.string.settings_appearance
            SettingsPages.NOTIFICATIONS -> R.string.settings_notifications
            SettingsPages.CONNECTIONS -> R.string.settings_connections
            SettingsPages.STORAGE -> R.string.settings_storage
            SettingsPages.ADVANCED -> R.string.settings_advanced
            else -> R.string.settings_help
        },
    )
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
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
                SettingsPages.ADVANCED -> AdvancedPage()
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
            snackbar.showSnackbar(Strings.get(R.string.settings_copied, label))
        }
    }
    val shortIdLabel = stringResource(R.string.settings_short_id)
    val keyLabel = stringResource(R.string.settings_key)
    ClickRow(Icons.Outlined.Key, stringResource(R.string.settings_your_short_id), formatShortId(container.myShortId)) { copy(shortIdLabel, formatShortId(container.myShortId)) }
    ClickRow(Icons.Outlined.QrCode2, stringResource(R.string.settings_my_qr_code), stringResource(R.string.settings_my_qr_code_summary)) { nav.open(AddContact(scan = false)) }
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val linked = settings.discoveryPhone?.let { eu.threedns.meshup.ui.discovery.formatPhone(context, it) } ?: settings.discoveryEmail
    ClickRow(
        Icons.Outlined.PhoneAndroid,
        stringResource(R.string.discovery_settings_title),
        when {
            linked == null -> stringResource(R.string.discovery_settings_summary_none)
            settings.discoverable -> stringResource(R.string.discovery_settings_summary_on, linked)
            else -> stringResource(R.string.discovery_settings_summary_off, linked)
        },
    ) { nav.open(eu.threedns.meshup.ui.nav.DiscoverySettings) }
    // Den Kontoschlüssel hat nur das Hauptgerät – ein Zweitgerät kann das Konto nicht übertragen (Mehrgeräte).
    if (container.local.isPrimary) {
        ClickRow(Icons.Outlined.PhonelinkSetup, stringResource(R.string.settings_transfer_account), stringResource(R.string.settings_transfer_account_summary)) {
            nav.open(eu.threedns.meshup.ui.nav.AccountTransfer())
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { copy(keyLabel, container.myKey) }
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(32.dp))
        Column {
            Text(stringResource(R.string.settings_public_key), style = MaterialTheme.typography.bodyLarge)
            Text(container.myKey.chunked(16).joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                stringResource(R.string.settings_public_key_info),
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
    val nav = LocalNavigator.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val backup by container.backups.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var qualityDialog by remember { mutableStateOf(false) }
    Header(stringResource(R.string.settings_chats_input))
    SwitchRow(Icons.Outlined.Sync, stringResource(R.string.settings_enter_to_send), stringResource(R.string.settings_enter_to_send_summary), settings.enterToSend) {
        scope.launch { container.settings.setEnterToSend(it) }
    }
    SwitchRow(Icons.Outlined.EmojiEmotions, stringResource(R.string.settings_emoticons), stringResource(R.string.settings_emoticons_summary), settings.emoticons) {
        scope.launch { container.settings.setEmoticons(it) }
    }
    SwitchRow(Icons.Outlined.Edit, stringResource(R.string.settings_swipe_to_edit), stringResource(R.string.settings_swipe_to_edit_summary), settings.swipeToEdit) {
        scope.launch { container.settings.setSwipeToEdit(it) }
    }
    Header(stringResource(R.string.radio_settings_header))
    SwitchRow(Icons.Outlined.SettingsInputAntenna, stringResource(R.string.radio_settings_enable), stringResource(R.string.radio_settings_enable_summary), settings.radioEnabled) {
        scope.launch { container.settings.setRadioEnabled(it) }
    }
    Header(stringResource(R.string.settings_chats_media))
    ClickRow(
        Icons.Outlined.DataUsage,
        stringResource(R.string.settings_media_quality),
        stringResource(
            R.string.settings_media_quality_summary,
            mediaQualityLabel(MediaQuality.entries.getOrNull(settings.mediaQuality) ?: MediaQuality.MEDIUM),
        ),
    ) { qualityDialog = true }
    Header(stringResource(R.string.backup_settings_header))
    ClickRow(Icons.Outlined.CloudUpload, stringResource(R.string.backup_settings_row), lastBackupText(backup)) {
        nav.open(eu.threedns.meshup.ui.nav.Backup())
    }
    Header(stringResource(R.string.settings_widgets))
    SwitchRow(
        Icons.Outlined.Widgets,
        stringResource(R.string.settings_widget_previews),
        stringResource(R.string.settings_widget_previews_summary),
        settings.widgetPreviews,
    ) { scope.launch { container.settings.setWidgetPreviews(it) } }
    if (qualityDialog) {
        ChoiceDialog(
            stringResource(R.string.settings_media_quality_dialog),
            listOf(
                MediaQuality.LOW.ordinal to stringResource(R.string.settings_media_quality_low_option, mediaQualityLabel(MediaQuality.LOW)),
                MediaQuality.MEDIUM.ordinal to stringResource(R.string.settings_media_quality_medium_option, mediaQualityLabel(MediaQuality.MEDIUM)),
                MediaQuality.HIGH.ordinal to stringResource(R.string.settings_media_quality_high_option, mediaQualityLabel(MediaQuality.HIGH)),
                MediaQuality.ORIGINAL.ordinal to stringResource(R.string.settings_media_quality_original_option, mediaQualityLabel(MediaQuality.ORIGINAL)),
            ),
            settings.mediaQuality,
            onSelect = { scope.launch { container.settings.setMediaQuality(it) } },
            onDismiss = { qualityDialog = false },
        )
    }
}

/** Name einer Medienqualität in den Einstellungen. */
@Composable
private fun mediaQualityLabel(quality: MediaQuality): String = stringResource(
    when (quality) {
        MediaQuality.LOW -> R.string.settings_media_quality_low
        MediaQuality.MEDIUM -> R.string.settings_media_quality_medium
        MediaQuality.HIGH -> R.string.settings_media_quality_high
        MediaQuality.ORIGINAL -> R.string.settings_media_quality_original
    },
)

@Composable
private fun AppearancePage() {
    val container = LocalContainer.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    Header(stringResource(R.string.settings_theme))
    listOf(
        ThemeMode.SYSTEM to R.string.settings_theme_system,
        ThemeMode.LIGHT to R.string.settings_theme_light,
        ThemeMode.DARK to R.string.settings_theme_dark,
    ).forEach { (mode, label) ->
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { scope.launch { container.settings.setTheme(mode) } }
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = settings.theme == mode, onClick = { scope.launch { container.settings.setTheme(mode) } })
            Spacer(Modifier.width(12.dp))
            Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
        }
    }
    ThemeColorSection(settings, scope)
    WallpaperSection(settings, scope)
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
    SwitchRow(Icons.Outlined.Notifications, stringResource(R.string.settings_notifications), stringResource(R.string.settings_notifications_enabled_summary), settings.notifications) {
        scope.launch { s.setNotifications(it) }
    }
    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Header(stringResource(R.string.settings_notifications_direct))
    ChannelRows(context, Notifier.CHANNEL_DIRECT, refresh)
    PlainSwitch(stringResource(R.string.settings_reaction_notifications), stringResource(R.string.settings_reaction_notifications_summary), settings.reactionNotificationsDirect) {
        scope.launch { s.setReactionNotificationsDirect(it) }
    }
    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Header(stringResource(R.string.settings_notifications_groups))
    ChannelRows(context, Notifier.CHANNEL_GROUPS, refresh)
    PlainSwitch(stringResource(R.string.settings_reaction_notifications), stringResource(R.string.settings_reaction_notifications_summary), settings.reactionNotificationsGroup) {
        scope.launch { s.setReactionNotificationsGroup(it) }
    }
    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Header(stringResource(R.string.settings_notifications_calls))
    ChannelRows(context, Notifier.CHANNEL_CALLS, refresh, ringtone = true)
    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
    PlainRow(stringResource(R.string.settings_notification_channels), stringResource(R.string.settings_notification_channels_summary)) {
        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    }
}

/** Ton, Vibration, Licht und Priorität eines Kanals — Android verwaltet sie, ein Tipp öffnet den Kanal. */
@Composable
private fun ChannelRows(context: Context, channelId: String, refresh: Int, ringtone: Boolean = false) {
    val channel = remember(refresh) { context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(channelId) }
    val soundTitle = remember(refresh) {
        channel?.sound?.let { uri ->
            runCatching { RingtoneManager.getRingtone(context, uri)?.getTitle(context) }.getOrNull()
        }
    }
    val sound = when {
        soundTitle != null -> stringResource(R.string.settings_tone_default_named, soundTitle)
        channel?.sound == null -> stringResource(R.string.settings_tone_none)
        else -> stringResource(R.string.settings_default)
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
    PlainRow(stringResource(if (ringtone) R.string.settings_ringtone else R.string.settings_notification_tone), sound, onClick = open)
    PlainRow(
        stringResource(R.string.settings_vibration),
        stringResource(if (channel?.shouldVibrate() != false) R.string.settings_default else R.string.settings_off),
        onClick = open,
    )
    if (!ringtone) {
        PlainRow(
            stringResource(R.string.settings_light),
            stringResource(if (channel?.shouldShowLights() == true) R.string.settings_on else R.string.settings_off),
            onClick = open,
        )
        PlainRow(
            stringResource(R.string.settings_high_priority),
            stringResource(
                if ((channel?.importance ?: NotificationManager.IMPORTANCE_HIGH) >= NotificationManager.IMPORTANCE_HIGH) {
                    R.string.settings_high_priority_on
                } else {
                    R.string.settings_off
                },
            ),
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
    SwitchRow(Icons.Outlined.Wifi, stringResource(R.string.settings_wifi), stringResource(R.string.settings_wifi_summary), settings.lanEnabled) {
        scope.launch { s.setLanEnabled(it) }
    }
    SwitchRow(Icons.Outlined.Bluetooth, stringResource(R.string.settings_bluetooth), stringResource(R.string.settings_bluetooth_summary), settings.bluetoothEnabled) {
        scope.launch { s.setBluetoothEnabled(it) }
    }
    var addNode by remember { mutableStateOf(false) }
    SwitchRow(Icons.Outlined.Hub, stringResource(R.string.settings_mesh_nodes), stringResource(R.string.settings_mesh_nodes_summary), settings.meshNodesEnabled) {
        scope.launch { s.setMeshNodesEnabled(it) }
    }
    if (settings.meshNodesEnabled) {
        settings.meshNodes.sorted().forEach { node ->
            MeshNodeRow(node) { scope.launch { s.removeMeshNode(node) } }
        }
        ClickRow(Icons.Outlined.Add, stringResource(R.string.settings_mesh_nodes_add), stringResource(R.string.settings_mesh_nodes_add_summary)) { addNode = true }
    }
    if (addNode) {
        AddMeshNodeDialog(
            onAdd = { node ->
                scope.launch { s.addMeshNode(node) }
                addNode = false
            },
            onDismiss = { addNode = false },
        )
    }
    val pushState by container.push.state.collectAsStateWithLifecycle()
    val pushActive = settings.advertisedPushEndpoint != null
    // Zwei unabhängige Schalter: „Dauerhaft verbunden“ ist der Dauer-Dienst, Push weckt auch ohne ihn (MeshController).
    SwitchRow(
        Icons.Outlined.Sync,
        stringResource(R.string.settings_background),
        stringResource(if (pushActive) R.string.settings_background_push else R.string.settings_background_summary),
        settings.runInBackground,
    ) { enabled ->
        scope.launch {
            s.setRunInBackground(enabled)
            if (enabled) MeshService.start(context)
        }
    }
    // Google nur erwähnen, wo FCM überhaupt geht (eingerichtet, Play-Dienste bzw. microG).
    val pushSummary = if (container.push.fcmAvailable()) R.string.push_summary_fcm else R.string.settings_push_summary
    SwitchRow(Icons.Outlined.NotificationsActive, stringResource(R.string.settings_push), stringResource(pushSummary), settings.pushEnabled) {
        scope.launch { s.setPushEnabled(it) }
    }
    if (settings.pushEnabled) {
        PushStatusRows(pushState, settings.runInBackground)
        // Ohne Internet bzw. Mesh-Node weckt kein Push: mit „Dauerhaft verbunden“ läuft dann der Dienst weiter, ohne erreicht
        // uns im Hintergrund gerade niemand (MeshController/SleepPolicy) – das soll man wissen.
        val online by container.internet.online.collectAsStateWithLifecycle()
        val relay by container.relay.state.collectAsStateWithLifecycle()
        val notice = SleepPolicy.pushNotice(
            runInBackground = settings.runInBackground,
            pushMode = pushActive,
            online = online,
            nodeNeeded = settings.meshNodesEnabled && settings.meshNodes.isNotEmpty(),
            nodeConnected = relay is TransportState.Active,
        )
        when (notice) {
            SleepPolicy.PushNotice.SERVICE_RUNS -> IndentedText(stringResource(R.string.push_offline), MaterialTheme.colorScheme.onSurfaceVariant)
            SleepPolicy.PushNotice.UNREACHABLE -> IndentedText(stringResource(R.string.push_offline_no_background), MaterialTheme.colorScheme.error)
            SleepPolicy.PushNotice.NONE -> Unit
        }
        eu.threedns.meshup.ui.push.FcmSwitchRow()
    }
    // Beides aus: Im Hintergrund kommt nichts an – das soll niemand erst merken, wenn Nachrichten fehlen.
    if (!settings.runInBackground && !settings.pushEnabled) {
        IndentedText(stringResource(R.string.settings_background_none), MaterialTheme.colorScheme.error)
    }
    // Warum MeshUp gerade im Hintergrund wach ist, dazu die letzten Wach-Phasen („Aktive Apps“ erklären).
    AwakeSection()
    ServiceNotificationRow()
    val exempt by container.battery.exempt.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        container.battery.refresh()
        onPauseOrDispose { }
    }
    if (!exempt) {
        ClickRow(Icons.Outlined.BatteryAlert, stringResource(R.string.settings_battery), stringResource(R.string.settings_battery_summary)) {
            eu.threedns.meshup.mesh.BatteryOptimization.request(context)
        }
    }
    CallVideoQualityRow()
}

/**
 * Anrufe → Videoqualität im 1:1-Anruf (VideoProfile.forCall): wie scharf das eigene Bild höchstens wird – im WLAN und
 * über das Internet je eigene Stufen. Bei Stau senkt der Sender ohnehin; über Bluetooth gibt es nur Ton.
 */
@Composable
private fun CallVideoQualityRow() {
    val container = LocalContainer.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf(false) }
    val quality = VideoQuality.index(settings.callVideoQuality)
    Header(stringResource(R.string.settings_calls_header))
    ClickRow(
        Icons.Outlined.Videocam,
        stringResource(R.string.settings_video_quality),
        stringResource(R.string.settings_video_quality_summary, videoQualityLabel(quality)),
    ) { dialog = true }
    if (dialog) {
        ChoiceDialog(
            stringResource(R.string.settings_video_quality),
            listOf(
                VideoQuality.LOW to stringResource(R.string.settings_video_quality_low_option, videoQualityLabel(VideoQuality.LOW)),
                VideoQuality.MEDIUM to stringResource(R.string.settings_video_quality_medium_option, videoQualityLabel(VideoQuality.MEDIUM)),
                VideoQuality.HIGH to stringResource(R.string.settings_video_quality_high_option, videoQualityLabel(VideoQuality.HIGH)),
            ),
            quality,
            onSelect = { scope.launch { container.settings.setCallVideoQuality(it) } },
            onDismiss = { dialog = false },
        )
    }
}

@Composable
private fun videoQualityLabel(quality: Int): String = stringResource(
    when (quality) {
        VideoQuality.LOW -> R.string.settings_video_quality_low
        VideoQuality.HIGH -> R.string.settings_video_quality_high
        else -> R.string.settings_video_quality_medium
    },
)

/**
 * Ab Android 13: Die Dienst-Benachrichtigung braucht es nicht – Android zeigt den laufenden Dienst unter „Aktive Apps“
 * in den Schnelleinstellungen. Ein Tipp öffnet ihren Kanal (aus- bzw. wieder einschalten); ausblenden kann sie nur der
 * Nutzer selbst (Notifier.createChannels). Den Hinweis zur Akku-Optimierung betrifft das nicht (eigener Kanal).
 */
@Composable
private fun ServiceNotificationRow() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    var hidden by remember { mutableStateOf(Notifier.serviceNotificationHidden(context)) }
    LifecycleResumeEffect(Unit) {
        hidden = Notifier.serviceNotificationHidden(context)
        onPauseOrDispose { }
    }
    ClickRow(
        Icons.Outlined.NotificationsOff,
        stringResource(R.string.settings_service_notification),
        stringResource(if (hidden) R.string.settings_service_notification_hidden else R.string.settings_service_notification_shown),
    ) {
        runCatching { context.startActivity(Notifier.serviceChannelSettings(context)) }
    }
}

/**
 * Stand der Push-Einrichtung unter dem Schalter: aktiv über ntfy bzw. FCM, Auswahl, fehlende App, Server für ntfy.
 * [background]: „Dauerhaft verbunden“ – nur dann springt der Dienst ein, solange Push fehlschlägt.
 */
@Composable
private fun PushStatusRows(state: PushManager.State, background: Boolean) {
    val status = state.status
    val fcm = state.via == eu.threedns.meshup.push.PushRoute.Via.FCM
    val container = LocalContainer.current
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var choose by remember { mutableStateOf(false) }
    val server = PushManager.DEFAULT_SERVER
    val serverHost = server.removePrefix("https://")
    when (status) {
        PushManager.Status.ACTIVE -> if (fcm) {
            IndentedText(stringResource(R.string.push_active_fcm), MeshTheme.chat.online)
        } else {
            val label = container.push.currentDistributor()?.let { container.push.distributorLabel(it) } ?: "UnifiedPush"
            IndentedText(stringResource(R.string.settings_push_active, label), MeshTheme.chat.online)
        }
        PushManager.Status.REGISTERING, PushManager.Status.OFF -> IndentedText(stringResource(R.string.settings_push_registering), MaterialTheme.colorScheme.onSurfaceVariant)
        PushManager.Status.FAILED -> if (fcm) {
            val summary = if (background) R.string.push_failed_fcm_summary else R.string.settings_push_failed_summary
            ClickRow(Icons.Outlined.ErrorOutline, stringResource(R.string.push_failed_fcm), stringResource(summary)) {
                container.push.retry()
            }
        } else {
            ClickRow(Icons.Outlined.ErrorOutline, stringResource(R.string.settings_push_failed), stringResource(R.string.settings_push_failed_summary)) {
                container.push.retry()
            }
        }
        PushManager.Status.CHOOSE_DISTRIBUTOR -> ClickRow(Icons.Outlined.Apps, stringResource(R.string.settings_push_choose), stringResource(R.string.settings_push_choose_summary)) {
            choose = true
        }
        PushManager.Status.NO_DISTRIBUTOR -> {
            IndentedText(stringResource(R.string.settings_push_no_app, serverHost), MaterialTheme.colorScheme.onSurfaceVariant)
            // FCM wäre da, ist aber nicht eingeschaltet: auf den Schalter darunter hinweisen.
            if (container.push.fcmAvailable()) IndentedText(stringResource(R.string.push_no_app_fcm_hint), MaterialTheme.colorScheme.onSurfaceVariant)
            ClickRow(Icons.Outlined.Download, stringResource(R.string.settings_push_install), stringResource(R.string.settings_push_install_summary)) {
                val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${PushManager.NTFY_PACKAGE}"))
                runCatching { context.startActivity(market) }.onFailure {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://f-droid.org/packages/${PushManager.NTFY_PACKAGE}/"))) }
                }
            }
        }
    }
    // Der Server lässt sich nur in der Push-App einstellen (ntfy: Einstellungen > Standardserver); mit FCM unnötig.
    if (!fcm && (status != PushManager.Status.ACTIVE || container.push.currentDistributor() == PushManager.NTFY_PACKAGE)) {
        val copied = stringResource(R.string.settings_push_server)
        ClickRow(Icons.Outlined.Dns, stringResource(R.string.settings_push_server), server) {
            scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(copied, server))) }
        }
    }
    if (choose) {
        val options = remember { container.push.distributors() }
        AlertDialog(
            onDismissRequest = { choose = false },
            title = { Text(stringResource(R.string.settings_push_choose)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    options.forEach { pkg ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    container.push.choose(pkg)
                                    choose = false
                                }
                                .padding(vertical = 12.dp),
                        ) { Text(container.push.distributorLabel(pkg)) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choose = false }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}

@Composable
private fun IndentedText(text: String, color: androidx.compose.ui.graphics.Color) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = color,
        modifier = Modifier.padding(start = 72.dp, end = 20.dp, bottom = 8.dp),
    )
}

/** Eingetragener Mesh-Node, eingerückt unter dem Schalter. */
@Composable
private fun MeshNodeRow(address: String, onRemove: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 72.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(address, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
        IconButton(onClick = onRemove) {
            Icon(Icons.Outlined.Close, stringResource(R.string.settings_mesh_nodes_remove), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun AddMeshNodeDialog(onAdd: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val normalized = RelayTransport.normalizeNode(text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_mesh_nodes_add)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.trim() },
                singleLine = true,
                label = { Text(stringResource(R.string.settings_mesh_nodes_address)) },
                placeholder = { Text(RelayTransport.DEFAULT_NODE) },
                isError = text.isNotEmpty() && normalized == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { normalized?.let(onAdd) }),
            )
        },
        confirmButton = {
            TextButton(enabled = normalized != null, onClick = { normalized?.let(onAdd) }) {
                Text(stringResource(R.string.settings_mesh_nodes_add_button))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

@Composable
private fun StoragePage() {
    val container = LocalContainer.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val relay by container.db.envelopes().observeRelayStats().collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()
    var relayDialog by remember { mutableStateOf(false) }
    Header(stringResource(R.string.settings_mesh_relay))
    SwitchRow(
        Icons.Outlined.Inventory2,
        stringResource(R.string.settings_relay),
        stringResource(R.string.settings_relay_summary),
        settings.relayEnabled,
    ) { scope.launch { container.settings.setRelayEnabled(it) } }
    ClickRow(
        Icons.Outlined.Inventory2,
        stringResource(
            R.string.settings_relay_storage_value,
            if (settings.relayLimitMb >= 1024) "${settings.relayLimitMb / 1024} GB" else "${settings.relayLimitMb} MB",
        ),
        // Ein Satz, wofür der Platz da ist, darunter der Stand.
        listOfNotNull(
            stringResource(R.string.settings_relay_storage_hint),
            relay?.let { pluralStringResource(R.plurals.settings_relay_usage, it.count, it.count, Format.bytes(it.bytes)) },
        ).joinToString("\n"),
    ) { relayDialog = true }
    if (relayDialog) {
        AlertDialog(
            onDismissRequest = { relayDialog = false },
            title = { Text(stringResource(R.string.settings_relay_storage)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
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
                    }) { Text(stringResource(R.string.settings_relay_clear), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = { relayDialog = false }) { Text(stringResource(R.string.settings_close)) } },
        )
    }
}

@Composable
private fun HelpPage() {
    val context = LocalContext.current
    // „0.1.62 (3f2a1b9)“: Versionsnummer und Commit des Builds.
    val version = BuildConfig.VERSION_NAME + BuildConfig.GIT_COMMIT.takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty()
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    PlainRow(
        "MeshUp $version",
        stringResource(R.string.settings_help_about),
        // Lange drücken: Entwickler-Bereich zeigen (in Debug-Builds ist er immer da).
        onLongClick = { scope.launch { container.settings.setDeveloperOptions(true) } },
    ) {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
    }
    UpdateSection()
    PlainRow(stringResource(R.string.settings_help_source), "git.3dns.eu/dom1nic/meshup") {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, "https://git.3dns.eu/dom1nic/meshup".toUri())) }
    }
    PlainRow(stringResource(R.string.settings_help_maps), stringResource(R.string.settings_help_maps_attribution)) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, "https://www.openstreetmap.org/copyright".toUri())) }
    }
    DeveloperSection()
}

/** „App-Updates“ unter Hilfe: anstehendes Update, „Nach Updates suchen“ und die automatische Prüfung. */
@Composable
private fun UpdateSection() {
    val updater = LocalContainer.current.updater
    val state by updater.state.collectAsStateWithLifecycle()
    val prefs by updater.prefs.collectAsStateWithLifecycle()
    val needsPermission by updater.needsPermission.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Header(stringResource(R.string.update_section))
    if (updater.enabled) {
        UpdateCard(state, needsPermission, Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
        ClickRow(Icons.Outlined.SystemUpdate, stringResource(R.string.update_check), updateStatusText(state, prefs.lastCheck)) { updater.check() }
        SwitchRow(
            Icons.Outlined.Autorenew,
            stringResource(R.string.update_auto),
            stringResource(R.string.update_auto_summary, UpdateRules.hostOf(updater.updateUrl)),
            prefs.autoCheck,
        ) { scope.launch { updater.setAutoCheck(it) } }
        SwitchRow(
            Icons.Outlined.InstallMobile,
            stringResource(R.string.update_auto_install),
            stringResource(R.string.update_auto_install_summary),
            prefs.autoInstall,
        ) { scope.launch { updater.setAutoInstall(it) } }
    } else {
        Text(
            stringResource(R.string.update_debug_build),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
    }
    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

/**
 * Erweitert: Dinge, die die meisten nie brauchen – bisher „Verbundene Netze“ (andere Messenger über eine eigene Bridge,
 * Plan „MeshUp-Bridges“). Bewusst unauffällig: nur eine Zeile, Einzelheiten erst auf der eigenen Seite.
 */
@Composable
private fun AdvancedPage() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val bridges by container.db.net().observeBridges().collectAsStateWithLifecycle(emptyList())
    val paired = bridges.count { it.pairedAt > 0 }
    ClickRow(
        Icons.Outlined.Hub,
        stringResource(R.string.net_title),
        if (paired == 0) stringResource(R.string.net_settings_summary_none) else pluralStringResource(R.plurals.net_settings_summary, paired, paired),
    ) { nav.open(eu.threedns.meshup.ui.nav.Networks()) }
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

/**
 * App-Sprache wie bei WhatsApp: zeigt die Sprache, in der die App gerade läuft. Gewählt wird sie
 * ab Android 13 in den System-Einstellungen der App, davor gilt die Sprache des Geräts.
 */
@Composable
private fun LanguageRow() {
    val context = LocalContext.current
    val name = stringResource(R.string.settings_language_name)
    val followsDevice = remember {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.getSystemService(LocaleManager::class.java).applicationLocales.isEmpty
    }
    CategoryRow(
        Icons.Outlined.Language,
        stringResource(R.string.settings_language),
        if (followsDevice) stringResource(R.string.settings_language_device, name) else name,
    ) {
        val perApp = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        val intent = if (perApp) {
            Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null))
        } else {
            Intent(Settings.ACTION_LOCALE_SETTINGS)
        }
        runCatching { context.startActivity(intent) }
            .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_LOCALE_SETTINGS)) } }
    }
}

@Composable
internal fun Header(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
internal fun SwitchRow(icon: ImageVector, title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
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
internal fun ClickRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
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
private fun PlainRow(title: String, subtitle: String, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .combinedClickable(onLongClick = onLongClick, onClick = onClick)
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
            Column(Modifier.verticalScroll(rememberScrollState())) {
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
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_close)) } },
    )
}
