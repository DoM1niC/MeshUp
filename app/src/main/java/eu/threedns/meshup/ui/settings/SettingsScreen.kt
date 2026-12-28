package eu.threedns.meshup.ui.settings

import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.material.icons.outlined.WarningAmber
import android.app.LocaleManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.PhoneMissed
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material.icons.outlined.DynamicFeed
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.DataUsage
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.GifBox
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.HealthAndSafety
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Diversity3
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.SignalCellularAlt
import androidx.compose.material.icons.outlined.InstallMobile
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material.icons.outlined.PhonelinkSetup
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.SettingsInputAntenna
import androidx.compose.material.icons.outlined.Sos
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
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
import eu.threedns.meshup.mesh.transport.RelayTransport
import eu.threedns.meshup.notifications.AndroidAuto
import eu.threedns.meshup.notifications.ChannelGroups
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.push.PushManager
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.SettingsCategory
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsGroupTitle
import eu.threedns.meshup.ui.components.SettingsItem
import eu.threedns.meshup.ui.components.SettingsNote
import eu.threedns.meshup.ui.components.SettingsRow
import eu.threedns.meshup.ui.components.SettingsSwitch
import eu.threedns.meshup.ui.contacts.formatShortId
import eu.threedns.meshup.ui.nav.AddContact
import eu.threedns.meshup.ui.nav.EditProfile
import eu.threedns.meshup.ui.nav.LinkedDevices
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.Privacy
import eu.threedns.meshup.ui.nav.SettingsPage
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.ui.update.UpdateCard
import eu.threedns.meshup.ui.update.updateStatusText
import eu.threedns.meshup.update.UpdateRules
import eu.threedns.meshup.util.Strings
import eu.threedns.meshup.files.AutoDownload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Unterseiten der Einstellungen. */
object SettingsPages {
    const val ACCOUNT = "konto"
    const val CHATS = "chats"
    const val APPEARANCE = "darstellung"
    const val NOTIFICATIONS = "benachrichtigungen"
    const val CONNECTIONS = "verbindungen"

    /** Unterseite von [CONNECTIONS]. */
    const val PROXY = "proxy"
    const val STORAGE = "speicher"
    const val ADVANCED = "erweitert"

    /** Unterseiten von [ADVANCED]. */
    const val AWAY = "abwesenheit"
    const val MUSIC = "musik"
    const val ASSISTANT = "assistent"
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
            // Profil als Karte oben, darunter die Kategorien in Gruppen.
            Row(
                Modifier
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable { nav.open(EditProfile) }
                    .padding(horizontal = 16.dp, vertical = 16.dp),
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
            // Konto und Geräte
            SettingsGroup {
                CategoryRow(Icons.Outlined.Key, stringResource(R.string.settings_account), stringResource(R.string.settings_account_summary), Hue.YELLOW) { nav.open(SettingsPage(SettingsPages.ACCOUNT)) }
                CategoryRow(Icons.Outlined.Lock, stringResource(R.string.settings_privacy), stringResource(R.string.settings_privacy_summary), Hue.GREEN) { nav.open(Privacy) }
                // Wie bei WhatsApp: Computer und weitere Handys (Mehrgeräte) an einer Stelle.
                CategoryRow(Icons.Outlined.Devices, stringResource(R.string.settings_linked_devices), stringResource(R.string.settings_linked_devices_summary), Hue.BLUE) { nav.open(LinkedDevices()) }
            }
            // Chatten
            SettingsGroup {
                CategoryRow(Icons.AutoMirrored.Outlined.Chat, stringResource(R.string.settings_chats), stringResource(R.string.settings_chats_summary), Hue.TEAL) { nav.open(SettingsPage(SettingsPages.CHATS)) }
                CategoryRow(Icons.Outlined.Palette, stringResource(R.string.settings_appearance), stringResource(R.string.settings_appearance_summary), Hue.PURPLE) { nav.open(SettingsPage(SettingsPages.APPEARANCE)) }
                CategoryRow(Icons.Outlined.Notifications, stringResource(R.string.settings_notifications), stringResource(R.string.settings_notifications_summary), Hue.ORANGE) { nav.open(SettingsPage(SettingsPages.NOTIFICATIONS)) }
            }
            // Verbindung, Notfall, Speicher
            SettingsGroup {
                CategoryRow(Icons.Outlined.Wifi, stringResource(R.string.settings_connections), stringResource(R.string.settings_connections_summary), Hue.BLUE) { nav.open(SettingsPage(SettingsPages.CONNECTIONS)) }
                CategoryRow(
                    Icons.Outlined.Sos,
                    stringResource(R.string.sos_settings),
                    stringResource(if (settings.sosEnabled) R.string.sos_settings_summary else R.string.sos_settings_summary_off),
                    Hue.RED,
                ) { nav.open(eu.threedns.meshup.ui.nav.EmergencySettings) }
                CategoryRow(Icons.Outlined.DataUsage, stringResource(R.string.settings_storage), stringResource(R.string.settings_storage_summary), Hue.TEAL) { nav.open(SettingsPage(SettingsPages.STORAGE)) }
            }
            // Sprache, Erweitert, Hilfe
            SettingsGroup {
                LanguageRow()
                CategoryRow(Icons.Outlined.Tune, stringResource(R.string.settings_advanced), stringResource(R.string.settings_advanced_summary), Hue.PURPLE) { nav.open(SettingsPage(SettingsPages.ADVANCED)) }
                CategoryRow(Icons.AutoMirrored.Outlined.HelpOutline, stringResource(R.string.settings_help), stringResource(R.string.settings_help_summary), Hue.PINK) { nav.open(SettingsPage(SettingsPages.HELP)) }
            }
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
            SettingsPages.PROXY -> R.string.proxy_title
            SettingsPages.STORAGE -> R.string.settings_storage
            SettingsPages.ADVANCED -> R.string.settings_advanced
            SettingsPages.AWAY -> R.string.away_title
            SettingsPages.MUSIC -> R.string.dnsmusic_title
            SettingsPages.ASSISTANT -> R.string.assistant_title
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
                SettingsPages.PROXY -> ProxyPage()
                SettingsPages.STORAGE -> StoragePage()
                SettingsPages.ADVANCED -> AdvancedPage()
                SettingsPages.AWAY -> AwayPage()
                SettingsPages.MUSIC -> MusicPage()
                SettingsPages.ASSISTANT -> AssistantPage()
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
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val linked = settings.discoveryPhone?.let { eu.threedns.meshup.ui.discovery.formatPhone(context, it) } ?: settings.discoveryEmail
    SettingsGroup {
    ClickRow(Icons.Outlined.Key, stringResource(R.string.settings_your_short_id), formatShortId(container.myShortId)) { copy(shortIdLabel, formatShortId(container.myShortId)) }
    ClickRow(Icons.Outlined.QrCode2, stringResource(R.string.settings_my_qr_code), stringResource(R.string.settings_my_qr_code_summary)) { nav.open(AddContact(scan = false)) }
    }
    SettingsGroup {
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
    }
    SettingsGroup(stringResource(R.string.settings_public_key), footer = stringResource(R.string.settings_public_key_info)) {
        SettingsItem(Modifier.clickable { copy(keyLabel, container.myKey) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(16.dp))
                Text(container.myKey.chunked(16).joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    // Mehrgeräte: dieses Handy einem anderen Konto anschließen – ersetzt das Konto hier (devices.Relink, RelinkUi).
    SettingsGroup { RelinkRow() }
}

@Composable
private fun ChatsPage() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val backup by container.backups.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var qualityDialog by remember { mutableStateOf(false) }
    var mobileDialog by remember { mutableStateOf(false) }
    SettingsGroup(stringResource(R.string.settings_chats_input)) {
        SwitchRow(Icons.Outlined.Sync, stringResource(R.string.settings_enter_to_send), stringResource(R.string.settings_enter_to_send_summary), settings.enterToSend) {
            scope.launch { container.settings.setEnterToSend(it) }
        }
        SwitchRow(Icons.Outlined.EmojiEmotions, stringResource(R.string.settings_emoticons), stringResource(R.string.settings_emoticons_summary), settings.emoticons) {
            scope.launch { container.settings.setEmoticons(it) }
        }
        SwitchRow(Icons.Outlined.Edit, stringResource(R.string.settings_swipe_to_edit), stringResource(R.string.settings_swipe_to_edit_summary), settings.swipeToEdit) {
            scope.launch { container.settings.setSwipeToEdit(it) }
        }
    }
    SettingsGroup(stringResource(R.string.settings_chats_media)) {
        ClickRow(
            Icons.Outlined.DataUsage,
            stringResource(R.string.settings_media_quality),
            stringResource(
                R.string.settings_media_quality_summary,
                mediaQualityLabel(MediaQuality.entries.getOrNull(settings.mediaQuality) ?: MediaQuality.MEDIUM),
            ),
        ) { qualityDialog = true }
        ClickRow(
            Icons.Outlined.SignalCellularAlt,
            stringResource(R.string.settings_mobile_auto_download),
            autoDownloadSummary(settings.mobileAutoDownload),
        ) { mobileDialog = true }
        SwitchRow(Icons.Outlined.GifBox, stringResource(R.string.settings_gif_autoplay), stringResource(R.string.settings_gif_autoplay_summary), settings.gifAutoplay) {
            scope.launch { container.settings.setGifAutoplay(it) }
        }
    }
    SettingsGroup(stringResource(R.string.radio_settings_header)) {
        SwitchRow(Icons.Outlined.SettingsInputAntenna, stringResource(R.string.radio_settings_enable), stringResource(R.string.radio_settings_enable_summary), settings.radioEnabled) {
            scope.launch { container.settings.setRadioEnabled(it) }
        }
    }
    SettingsGroup(stringResource(R.string.backup_settings_header)) {
        ClickRow(Icons.Outlined.CloudUpload, stringResource(R.string.backup_settings_row), lastBackupText(backup)) {
            nav.open(eu.threedns.meshup.ui.nav.Backup())
        }
    }
    SettingsGroup(stringResource(R.string.settings_widgets)) {
        SwitchRow(
            Icons.Outlined.Widgets,
            stringResource(R.string.settings_widget_previews),
            stringResource(R.string.settings_widget_previews_summary),
            settings.widgetPreviews,
        ) { scope.launch { container.settings.setWidgetPreviews(it) } }
    }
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
    if (mobileDialog) {
        AutoDownloadDialog(settings.mobileAutoDownload, onChange = { scope.launch { container.settings.setMobileAutoDownload(it) } }) { mobileDialog = false }
    }
}

/** Arten für „Über Mobilfunk automatisch laden“ mit ihrem Namen. */
@Composable
private fun autoDownloadKinds(): List<Pair<AutoDownload.Kind, String>> = listOf(
    AutoDownload.Kind.PHOTO to stringResource(R.string.settings_auto_photos),
    AutoDownload.Kind.AUDIO to stringResource(R.string.settings_auto_audio),
    AutoDownload.Kind.VIDEO to stringResource(R.string.settings_auto_videos),
    AutoDownload.Kind.DOCUMENT to stringResource(R.string.settings_auto_documents),
)

@Composable
private fun autoDownloadSummary(selected: Set<String>): String {
    val names = autoDownloadKinds().filter { it.first.key in selected }.map { it.second }
    return if (names.isEmpty()) stringResource(R.string.settings_auto_none) else names.joinToString()
}

/** Häkchen je Art; im WLAN lädt MeshUp ohnehin alles (bis zur Größengrenze). */
@Composable
private fun AutoDownloadDialog(selected: Set<String>, onChange: (Set<String>) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_mobile_auto_download)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                autoDownloadKinds().forEach { (kind, label) ->
                    val on = kind.key in selected
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onChange(if (on) selected - kind.key else selected + kind.key) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = on, onCheckedChange = null)
                        Spacer(Modifier.width(12.dp))
                        Text(label)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.settings_auto_wifi_note), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_close)) } },
    )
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
    SettingsGroup(stringResource(R.string.settings_theme)) {
        listOf(
            ThemeMode.SYSTEM to R.string.settings_theme_system,
            ThemeMode.LIGHT to R.string.settings_theme_light,
            ThemeMode.DARK to R.string.settings_theme_dark,
        ).forEach { (mode, label) ->
            SettingsItem(Modifier.clickable { scope.launch { container.settings.setTheme(mode) } }, padded = false) {
                Row(Modifier.padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = settings.theme == mode, onClick = { scope.launch { container.settings.setTheme(mode) } })
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
    ThemeColorSection(settings, scope)
    WallpaperSection(settings, scope)
}

/**
 * Benachrichtigungen, gegliedert wie die Kanalgruppen in Android (ChannelGroups): oben der Hauptschalter, dann je Bereich
 * die Kanäle mit Kurzstand (Ton, Vibration, Pop-up bzw. „Aus“) – ein Tipp öffnet den Kanal in Android. Bei Einzel- und
 * Gruppenchats dazu die Reaktionen. Kanäle, die es (noch) nicht gibt – etwa Netz-Chats ohne Bridge –, fehlen.
 */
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
    val channels = remember(refresh) {
        context.getSystemService(NotificationManager::class.java)?.notificationChannels.orEmpty().associateBy { it.id }
    }
    // Namen der Töne im Hintergrund (RingtoneManager fragt den Medienspeicher ab – auf dem Hauptthread hing die Seite kurz).
    val tones by produceState(ToneTitles.cached(channels.values), channels) {
        value = ToneTitles.load(context, channels.values)
    }
    // Android lässt nichts durch (Berechtigung abgelehnt bzw. für die App ausgeschaltet) oder zeigt Anrufe nicht im Vollbild
    // (ab Android 14 entziehbar): sagen und gleich dorthin führen – sonst bleibt es einfach still.
    val blocked = remember(refresh) { !androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled() }
    val noFullScreen = remember(refresh) {
        Build.VERSION.SDK_INT >= 34 && context.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == false
    }
    fun openAppNotifications() {
        runCatching { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }
    }
    // Lässt sich die Berechtigung nicht mehr erfragen (zweimal abgelehnt), antwortet Android sofort mit „nein“: dann die Einstellungen.
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) refresh++ else openAppNotifications()
    }
    if (blocked || noFullScreen) {
        SettingsGroup {
            if (blocked) {
                SettingsRow(
                    stringResource(R.string.settings_notifications_blocked),
                    stringResource(R.string.settings_notifications_blocked_summary),
                    Icons.Outlined.WarningAmber,
                    iconTint = MaterialTheme.colorScheme.error,
                    onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) askPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS) else openAppNotifications()
                    },
                )
            }
            if (noFullScreen) {
                SettingsRow(
                    stringResource(R.string.settings_fullscreen_blocked),
                    stringResource(R.string.settings_fullscreen_blocked_summary),
                    Icons.Outlined.WarningAmber,
                    iconTint = MaterialTheme.colorScheme.error,
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, android.net.Uri.fromParts("package", context.packageName, null)))
                        }.onFailure { openAppNotifications() }
                    },
                )
            }
        }
    }
    SettingsGroup {
        SwitchRow(Icons.Outlined.Notifications, stringResource(R.string.settings_notifications), stringResource(R.string.settings_notifications_enabled_summary), settings.notifications) {
            scope.launch { s.setNotifications(it) }
        }
    }
    SettingsGroup(stringResource(R.string.settings_notifications_direct)) {
        ChannelRow(context, channels[Notifier.CHANNEL_DIRECT], tones, Icons.Outlined.Person)
        PlainSwitch(stringResource(R.string.settings_reaction_notifications), stringResource(R.string.settings_reaction_notifications_summary), settings.reactionNotificationsDirect) {
            scope.launch { s.setReactionNotificationsDirect(it) }
        }
    }
    SettingsGroup(stringResource(R.string.settings_notifications_groups)) {
        ChannelRow(context, channels[Notifier.CHANNEL_GROUPS], tones, Icons.Outlined.Groups)
        PlainSwitch(stringResource(R.string.settings_reaction_notifications), stringResource(R.string.settings_reaction_notifications_summary), settings.reactionNotificationsGroup) {
            scope.launch { s.setReactionNotificationsGroup(it) }
        }
    }
    val icons = mapOf(
        Notifier.CHANNEL_NETWORKS to Icons.Outlined.Hub,
        Notifier.CHANNEL_REACTIONS to Icons.Outlined.AddReaction,
        Notifier.CHANNEL_INVITES to Icons.Outlined.GroupAdd,
        Notifier.CHANNEL_FEED to Icons.Outlined.DynamicFeed,
        Notifier.CHANNEL_CALLS to Icons.Outlined.Call,
        Notifier.CHANNEL_MISSED to Icons.AutoMirrored.Outlined.PhoneMissed,
        Notifier.CHANNEL_ONGOING_CALL to Icons.Outlined.PhoneInTalk,
        Notifier.CHANNEL_SOS to Icons.Outlined.Sos,
        Notifier.CHANNEL_SOS_STATUS to Icons.Outlined.HealthAndSafety,
        Notifier.CHANNEL_LIVE_LOCATION to Icons.Outlined.LocationOn,
        Notifier.CHANNEL_RADIO to Icons.Outlined.SettingsInputAntenna,
    )
    for ((group, ids) in ChannelGroups.channels) {
        // Einzel- und Gruppenchats stehen schon oben.
        val list = ids.filter { it != Notifier.CHANNEL_DIRECT && it != Notifier.CHANNEL_GROUPS }.mapNotNull { channels[it] }
        if (list.isEmpty()) continue
        val title = if (group == ChannelGroups.Group.MESSAGES) R.string.notif_group_more_messages else group.title
        SettingsGroup(stringResource(title)) {
            for (c in list) ChannelRow(context, c, tones, icons[c.id] ?: Icons.Outlined.NotificationsNone, ringtone = c.id == Notifier.CHANNEL_CALLS)
        }
    }
    AndroidAutoGroup(refresh, settings.hideNotificationContent)
    SettingsGroup {
        SettingsRow(
            stringResource(R.string.settings_notification_channels),
            stringResource(R.string.settings_notification_channels_summary),
            Icons.AutoMirrored.Outlined.OpenInNew,
            onClick = {
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                }
            },
        )
    }
}

/** Zuletzt gesehener Stand von Android Auto – als Startwert, bis die Abfrage im Hintergrund fertig ist (die Seite springt nicht). */
private object AndroidAutoCache {
    @Volatile var status: AndroidAuto.Status? = null
}

/**
 * Android Auto: nur, wenn es auf dem Gerät ist – mit dem, was noch fehlt. Ohne Google-Play-Dienste gibt es kein Android Auto
 * (MeshUp läuft ohne sie weiter wie gewohnt); stammt MeshUp nicht aus Google Play, muss man dort „Unbekannte Quellen“ erlauben.
 * [hidden] = App-Sperre ohne Inhalt in Benachrichtigungen: Dann hat das Auto nichts vorzulesen. Neu geprüft bei [refresh].
 */
@Composable
private fun AndroidAutoGroup(refresh: Int, hidden: Boolean) {
    val context = LocalContext.current
    val status by produceState(AndroidAutoCache.status, refresh) {
        value = withContext(Dispatchers.IO) { AndroidAuto.status(context) }.also { AndroidAutoCache.status = it }
    }
    val s = status ?: return
    if (s == AndroidAuto.Status.ABSENT) return
    val text = when (s) {
        AndroidAuto.Status.NO_PLAY_SERVICES -> stringResource(R.string.settings_android_auto_no_play)
        AndroidAuto.Status.UNKNOWN_SOURCES -> stringResource(R.string.settings_android_auto_unknown_sources)
        else -> stringResource(R.string.settings_android_auto_ready)
    }
    val note = if (hidden && s != AndroidAuto.Status.NO_PLAY_SERVICES) "\n" + stringResource(R.string.settings_android_auto_hidden) else ""
    SettingsGroup {
        SettingsRow(
            stringResource(R.string.settings_android_auto),
            text + note,
            Icons.Outlined.DirectionsCar,
            onClick = if (s == AndroidAuto.Status.NO_PLAY_SERVICES) null else {
                { runCatching { context.startActivity(AndroidAuto.settingsIntent(context)) } }
            },
        )
    }
}

/**
 * Namen der Töne (Uri → Titel), im Hintergrund ermittelt und für die Laufzeit der App gemerkt: Beim zweiten Öffnen
 * stehen sie sofort da.
 */
private object ToneTitles {
    private val cache = java.util.concurrent.ConcurrentHashMap<Uri, String>()

    fun cached(channels: Collection<NotificationChannel>): Map<Uri, String> =
        channels.mapNotNull { c -> c.sound?.let { u -> cache[u]?.let { u to it } } }.toMap()

    suspend fun load(context: Context, channels: Collection<NotificationChannel>): Map<Uri, String> = withContext(Dispatchers.IO) {
        for (u in channels.mapNotNull { it.sound }.toSet()) {
            if (cache.containsKey(u)) continue
            runCatching { RingtoneManager.getRingtone(context, u)?.getTitle(context) }.getOrNull()?.let { cache[u] = it }
        }
        cached(channels)
    }
}

/** Ein Kanal: Name wie in Android, darunter Ton, Vibration und Pop-up bzw. „Aus“; ein Tipp öffnet ihn in Android. */
@Composable
private fun ChannelRow(context: Context, channel: NotificationChannel?, tones: Map<Uri, String>, icon: ImageVector, ringtone: Boolean = false) {
    if (channel == null) return
    val off = channel.importance == NotificationManager.IMPORTANCE_NONE
    val soundTitle = channel.sound?.let { tones[it] }
    val summary = if (off) {
        stringResource(R.string.settings_off)
    } else {
        listOfNotNull(
            when {
                channel.sound == null -> stringResource(R.string.settings_tone_none)
                soundTitle != null -> stringResource(if (ringtone) R.string.notif_summary_ringtone else R.string.notif_summary_tone, soundTitle)
                // Name noch nicht ermittelt (gleich da) bzw. unbekannt.
                else -> stringResource(R.string.notif_summary_sound_on)
            },
            if (channel.shouldVibrate()) stringResource(R.string.settings_vibration) else null,
            when {
                channel.importance >= NotificationManager.IMPORTANCE_HIGH -> stringResource(R.string.notif_summary_popup)
                channel.importance <= NotificationManager.IMPORTANCE_MIN -> stringResource(R.string.notif_summary_minimized)
                else -> null
            },
        ).joinToString(" · ")
    }
    SettingsRow(
        channel.name.toString(),
        summary,
        icon,
        subtitleColor = if (off) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        onClick = {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .putExtra(Settings.EXTRA_CHANNEL_ID, channel.id),
                )
            }
        },
    )
}

@Composable
private fun ConnectionsPage() {
    val container = LocalContainer.current
    val context = LocalContext.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val s = container.settings
    var addNode by remember { mutableStateOf(false) }
    SettingsGroup(stringResource(R.string.settings_connection_paths)) {
        SwitchRow(Icons.Outlined.Wifi, stringResource(R.string.settings_wifi), stringResource(R.string.settings_wifi_summary), settings.lanEnabled) {
            scope.launch { s.setLanEnabled(it) }
        }
        SwitchRow(Icons.Outlined.Bluetooth, stringResource(R.string.settings_bluetooth), stringResource(R.string.settings_bluetooth_summary), settings.bluetoothEnabled) {
            scope.launch { s.setBluetoothEnabled(it) }
        }
    }
    SettingsGroup(stringResource(R.string.settings_mesh_nodes)) {
        SwitchRow(Icons.Outlined.Hub, stringResource(R.string.settings_mesh_nodes), stringResource(R.string.settings_mesh_nodes_summary), settings.meshNodesEnabled) {
            scope.launch { s.setMeshNodesEnabled(it) }
        }
        if (settings.meshNodesEnabled) {
            settings.meshNodes.sorted().forEach { node ->
                MeshNodeRow(node) { scope.launch { s.removeMeshNode(node) } }
            }
            ClickRow(Icons.Outlined.Add, stringResource(R.string.settings_mesh_nodes_add), stringResource(R.string.settings_mesh_nodes_add_summary)) { addNode = true }
            SwitchRow(Icons.Outlined.Diversity3, stringResource(R.string.settings_contact_nodes), stringResource(R.string.settings_contact_nodes_summary), settings.contactNodes) {
                scope.launch { s.setContactNodes(it) }
            }
            // Postfach (mesh.Mailbox): was der Node dabei sieht, sagt der Text darunter.
            SwitchRow(Icons.Outlined.Inbox, stringResource(R.string.settings_mailbox), stringResource(R.string.settings_mailbox_summary), settings.mailboxEnabled) {
                scope.launch { s.setMailboxEnabled(it) }
            }
        }
    }
    // Proxy (net.NetProxy): für alles ins Internet – Nodes, Netze, Vorschauen, Karten, Updates.
    SettingsGroup {
        val nav = LocalNavigator.current
        ProxyRow { nav.open(SettingsPage(SettingsPages.PROXY)) }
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
    val exempt by container.battery.exempt.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        container.battery.refresh()
        onPauseOrDispose { }
    }
    SettingsGroup(stringResource(R.string.settings_background_header)) {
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
    val pushSummary = if (eu.threedns.meshup.ui.push.rememberFcmAvailable()) R.string.push_summary_fcm else R.string.settings_push_summary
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
    if (!exempt) {
        ClickRow(Icons.Outlined.BatteryAlert, stringResource(R.string.settings_battery), stringResource(R.string.settings_battery_summary)) {
            eu.threedns.meshup.mesh.BatteryOptimization.request(context)
        }
    }
    ServiceNotificationRow()
    }
    // Warum MeshUp gerade im Hintergrund wach ist, dazu die letzten Wach-Phasen („Aktive Apps“ erklären).
    SettingsGroup {
        AwakeSection()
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
    SettingsGroup(stringResource(R.string.settings_calls_header)) {
        ClickRow(
            Icons.Outlined.Videocam,
            stringResource(R.string.settings_video_quality),
            stringResource(R.string.settings_video_quality_summary, videoQualityLabel(quality)),
        ) { dialog = true }
    }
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
    // Verteiler und sein Name kommen aus PackageManager und den Einstellungen von UnifiedPush: im Hintergrund, neu je Stand.
    val distributor = eu.threedns.meshup.ui.push.rememberCurrentDistributor(state)
    when (status) {
        PushManager.Status.ACTIVE -> if (fcm) {
            IndentedText(stringResource(R.string.push_active_fcm), MeshTheme.chat.online)
        } else {
            val label = distributor?.label ?: "UnifiedPush"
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
            if (eu.threedns.meshup.ui.push.rememberFcmAvailable()) IndentedText(stringResource(R.string.push_no_app_fcm_hint), MaterialTheme.colorScheme.onSurfaceVariant)
            ClickRow(Icons.Outlined.Download, stringResource(R.string.settings_push_install), stringResource(R.string.settings_push_install_summary)) {
                val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${PushManager.NTFY_PACKAGE}"))
                runCatching { context.startActivity(market) }.onFailure {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://f-droid.org/packages/${PushManager.NTFY_PACKAGE}/"))) }
                }
            }
        }
    }
    // Der Server lässt sich nur in der Push-App einstellen (ntfy: Einstellungen > Standardserver); mit FCM unnötig.
    if (!fcm && (status != PushManager.Status.ACTIVE || distributor?.pkg == PushManager.NTFY_PACKAGE)) {
        val copied = stringResource(R.string.settings_push_server)
        ClickRow(Icons.Outlined.Dns, stringResource(R.string.settings_push_server), server) {
            scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(copied, server))) }
        }
    }
    if (choose) {
        // Verteiler samt Namen im Hintergrund gelesen; bis dahin bleibt die Liste leer.
        val options = eu.threedns.meshup.ui.push.rememberDistributors().orEmpty()
        AlertDialog(
            onDismissRequest = { choose = false },
            title = { Text(stringResource(R.string.settings_push_choose)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    options.forEach { option ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    container.push.choose(option.pkg)
                                    choose = false
                                }
                                .padding(vertical = 12.dp),
                        ) { Text(option.label) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choose = false }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}

@Composable
private fun IndentedText(text: String, color: androidx.compose.ui.graphics.Color) {
    SettingsNote(text, color)
}

/** Eingetragener Mesh-Node unter dem Schalter, eingerückt wie dessen Text. */
@Composable
private fun MeshNodeRow(address: String, onRemove: () -> Unit) {
    SettingsItem(padded = false) {
        Row(Modifier.padding(start = 56.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(address, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
            IconButton(onClick = onRemove) {
                Icon(Icons.Outlined.Close, stringResource(R.string.settings_mesh_nodes_remove), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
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
    val relay by remember { container.db.envelopes().observeRelayStats() }.collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()
    var relayDialog by remember { mutableStateOf(false) }
    val nav = LocalNavigator.current
    // „Speicher verwalten“ wie bei WhatsApp: Medien je Chat, Größer als 5 MB, Zwischenspeicher (ui.storage).
    SettingsGroup {
        ClickRow(Icons.Outlined.Storage, stringResource(R.string.storage_manage), stringResource(R.string.storage_manage_summary)) {
            nav.open(eu.threedns.meshup.ui.nav.ManageStorage)
        }
    }
    SettingsGroup(stringResource(R.string.settings_mesh_relay)) {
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
    }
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
    SettingsGroup {
        PlainRow("MeshUp $version", stringResource(R.string.settings_help_about)) {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
        }
        PlainRow(stringResource(R.string.settings_help_source), "git.3dns.eu/dom1nic/meshup") {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, "https://git.3dns.eu/dom1nic/meshup".toUri())) }
        }
        PlainRow(stringResource(R.string.settings_help_maps), stringResource(R.string.settings_help_maps_attribution)) {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, "https://www.openstreetmap.org/copyright".toUri())) }
        }
    }
    UpdateSection()
}

/** „App-Updates“ unter Hilfe: anstehendes Update, „Nach Updates suchen“ und die automatische Prüfung. */
@Composable
private fun UpdateSection() {
    val updater = LocalContainer.current.updater
    val state by updater.state.collectAsStateWithLifecycle()
    val prefs by updater.prefs.collectAsStateWithLifecycle()
    val needsPermission by updater.needsPermission.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    if (updater.enabled) {
        UpdateCard(state, needsPermission, Modifier.padding(horizontal = 12.dp).padding(top = 12.dp))
    }
    SettingsGroup(stringResource(R.string.update_section)) {
    if (updater.enabled) {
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
        SettingsNote(stringResource(R.string.update_debug_build), indent = false)
    }
    }
}

/**
 * Erweitert: Dinge, die die meisten nie brauchen – „Verbundene Netze“ (andere Messenger über eine eigene Bridge,
 * Plan „MeshUp-Bridges“), die Abwesenheit und zwei Dienste auf eigenen Servern: 3DNS Music und der KI-Assistent. Bewusst
 * unauffällig: je eine Zeile, Einzelheiten erst auf der eigenen Seite.
 */
@Composable
private fun AdvancedPage() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val bridges by remember { container.db.net().observeBridges() }.collectAsStateWithLifecycle(emptyList())
    val paired = bridges.count { it.pairedAt > 0 }
    SettingsGroup {
        ClickRow(
            Icons.Outlined.Hub,
            stringResource(R.string.net_title),
            if (paired == 0) stringResource(R.string.net_settings_summary_none) else pluralStringResource(R.plurals.net_settings_summary, paired, paired),
        ) { nav.open(eu.threedns.meshup.ui.nav.Networks()) }
        AwayRow { nav.open(SettingsPage(SettingsPages.AWAY)) }
    }
    SettingsGroup(stringResource(R.string.settings_own_servers)) {
        WeatherSwitch()
        MusicRow { nav.open(SettingsPage(SettingsPages.MUSIC)) }
        AssistantRow { nav.open(SettingsPage(SettingsPages.ASSISTANT)) }
    }
}

/** Farbe der Scheibe hinter dem Symbol einer Kategorie – aus den Farben der Initialen-Avatare (hell wie dunkel passend). */
private enum class Hue(val index: Int) { ORANGE(0), BLUE(1), GREEN(2), PURPLE(3), TEAL(4), PINK(5), RED(6), YELLOW(7) }

@Composable
private fun CategoryRow(icon: ImageVector, title: String, subtitle: String, hue: Hue, onClick: () -> Unit) {
    val palette = MeshTheme.chat.initials
    SettingsCategory(icon, title, subtitle, palette[hue.index % palette.size], onClick)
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
        Hue.GREEN,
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

/** Titel über einer Gruppe (SettingsKit). */
@Composable
internal fun Header(text: String) = SettingsGroupTitle(text)

@Composable
internal fun SwitchRow(icon: ImageVector, title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) =
    SettingsSwitch(title, subtitle, checked, icon = icon, onChange = onChange)

@Composable
internal fun ClickRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) =
    SettingsRow(title, subtitle, icon, onClick = onClick)

/** Zeile ohne Symbol. */
@Composable
private fun PlainRow(title: String, subtitle: String, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) =
    SettingsRow(title, subtitle, onLongClick = onLongClick, onClick = onClick)

@Composable
private fun PlainSwitch(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) =
    SettingsSwitch(title, subtitle, checked, onChange = onChange)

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
