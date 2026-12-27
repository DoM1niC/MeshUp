package eu.threedns.meshup.data

import eu.threedns.meshup.BuildConfig
import eu.threedns.meshup.mesh.BatteryPolicy
import eu.threedns.meshup.mesh.transport.RelayTransport
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

data class MyProfile(
    val name: String = "",
    val about: String = "",
    val avatarPath: String? = null,
    val avatarHash: String? = null,
    val bannerPath: String? = null,
    val bannerHash: String? = null,
    /** Steigt bei jeder Änderung; Kontakte bekommen das Profil, wenn ihre Version älter ist. */
    val version: Long = 0,
)

/** Wer etwas sehen darf (Profilbild, Info, Gruppen-Einladungen). */
object Visibility {
    const val EVERYONE = 0
    const val CONTACTS = 1
    const val NOBODY = 2
}

/** Wer sieht, wenn ich online bin (App geöffnet). */
object OnlineVisibility {
    const val EVERYONE = 0
    /** Dieselben wie bei „Zuletzt online“. */
    const val SAME_AS_LAST_SEEN = 1
}

object ThemeMode {
    const val SYSTEM = 0
    const val LIGHT = 1
    const val DARK = 2
}

/** Wer den eigenen Status sieht. */
object StoryPrivacy {
    const val CONTACTS = 0
    /** Meine Kontakte außer … */
    const val EXCEPT = 1
    /** Nur teilen mit … */
    const val ONLY = 2
}

data class AppSettings(
    val onboarded: Boolean = false,
    val readReceipts: Boolean = true,
    val relayEnabled: Boolean = true,
    val relayLimitMb: Int = 64,
    val lanEnabled: Boolean = true,
    val bluetoothEnabled: Boolean = true,
    /**
     * „Dauerhaft verbunden“ (früher „Im Hintergrund erreichbar“): Vordergrunddienst, der die Verbindung hält –
     * ohne Push dauerhaft, mit Push nur, solange kein Weckruf ankommt (mesh.SleepPolicy). Push hängt nicht daran.
     */
    val runInBackground: Boolean = true,
    val notifications: Boolean = true,
    val theme: Int = ThemeMode.SYSTEM,
    /** Akzentfarbe (ARGB), 0 = 3DNS-Blau. */
    val accentColor: Int = 0,
    /** Farben vom System (Material You, ab Android 12). */
    val dynamicColor: Boolean = false,
    /** Eigenes Chat-Hintergrundbild (zugeschnitten) oder null für das Muster. */
    val wallpaperPath: String? = null,
    /** Abdunkeln des Hintergrundbilds im dunklen Design, 0–80 %. */
    val wallpaperDim: Int = 30,
    /** Muster aus kleinen Symbolen auf dem Standard-Hintergrund. */
    val wallpaperPattern: Boolean = true,
    val enterToSend: Boolean = false,
    /** Emoticons beim Tippen zu Emojis („:)“ → 🙂, util/Emoticons). */
    val emoticons: Boolean = true,
    /** Eigene Nachricht nach links wischen = bearbeiten (nach rechts bleibt antworten). */
    val swipeToEdit: Boolean = true,
    /** Feste Gegenstellen als "host:port" — z. B. über VPN erreichbare Geräte. */
    val manualPeers: Set<String> = emptySet(),
    /** Über Mesh-Nodes im Internet verbinden, wenn nichts Direkteres geht. */
    val meshNodesEnabled: Boolean = true,
    /** Adressen der Mesh-Nodes ("host:port"). */
    val meshNodes: Set<String> = setOf(RelayTransport.DEFAULT_NODE),
    /**
     * Kontakte mit anderen Mesh-Nodes erreichen: Teilt man keinen Node, verbindet sich die App bei Bedarf als Gast mit einem
     * von ihren (mesh.GuestNodes). Der fremde Node sieht dabei die eigene IP-Adresse – deshalb abschaltbar.
     */
    val contactNodes: Boolean = true,
    /**
     * Postfach auf dem Mesh-Node (mesh.Mailbox): eigenes Postfach auf den eigenen Nodes einrichten und abholen, Umschläge an
     * nicht erreichbare Kontakte in deren Postfach ablegen. Aus: das eigene wird geschlossen, Kontakte erfahren es.
     */
    val mailboxEnabled: Boolean = true,
    /** Über Mobilfunk automatisch laden: Arten aus files.AutoDownload.Kind (im WLAN lädt die App alles bis zur Größengrenze). */
    val mobileAutoDownload: Set<String> = eu.threedns.meshup.files.AutoDownload.MOBILE_DEFAULT,
    /** Zuletzt an die Kontakte gemeldete eigene Nodes (kommagetrennt, null = noch nie) – ändern sie sich, gibt es einen Hinweis. */
    val nodesAnnounced: String? = null,
    /**
     * Im Hintergrund über Push (UnifiedPush, z. B. ntfy, oder FCM) wecken lassen – unabhängig von [runInBackground]:
     * Push weckt kurz, „Dauerhaft verbunden“ hält die Verbindung (mit Push nur, solange kein Weckruf ankommt).
     */
    val pushEnabled: Boolean = true,
    /** Eigene Push-Adresse vom Verteiler (bzw. über FCM); geht über das Profil an Kontakte. */
    val pushEndpoint: String? = null,
    /**
     * Einwilligung: ohne ntfy über Firebase Cloud Messaging (Google) wecken lassen. Google sieht nur, dass
     * geweckt wird. Aus, bis man zustimmt (Einrichtung, Karte in der Chatliste, Einstellungen).
     */
    val fcmEnabled: Boolean = false,
    /** Schon einmal nach FCM gefragt (Einrichtung oder Karte in der Chatliste). */
    val fcmAsked: Boolean = false,
    /** Wer meinen Status sieht: [StoryPrivacy]; dazu die Ausnahmen bzw. die Auswahl. */
    val storyPrivacy: Int = StoryPrivacy.CONTACTS,
    val storyExcept: Set<String> = emptySet(),
    val storyOnly: Set<String> = emptySet(),
    /**
     * Andere dürfen meine Status speichern und als Datei weiterleiten (Payload.Story.noSave). Gilt für Status ab dem Posten;
     * nur eine Bitte an die Apps der Empfänger, Bildschirmfotos bleiben möglich.
     */
    val storyAllowSave: Boolean = true,
    /** Kontakte, deren Status stummgeschaltet sind – rein lokal, der Kontakt erfährt nichts davon. */
    val storyMuted: Set<String> = emptySet(),
    /** Vorauswahl der Medienqualität beim Senden (Ordinal von MediaQuality). */
    val mediaQuality: Int = 1,
    /** Videoqualität im 1:1-Anruf (eu.threedns.meshup.call.VideoQuality: 0 niedrig, 1 mittel, 2 hoch). */
    val callVideoQuality: Int = 1,
    /** Netz-Chats: Medien gleich laden (wie in MeshUp-Chats bis 50 MB) oder erst auf Abruf – dann holt auch die Bridge nichts. */
    val netMediaAuto: Boolean = true,
    /** Eigene Status standardmäßig auch als Status im Netz einer Bridge (etwa WhatsApp), P6 – Standard aus. */
    val netStatusDefault: Boolean = false,
    /**
     * Online-Status mit Netzen über eine Bridge austauschen (Bridge-Link 1.4) – Standard an: Solange hier ein Netz-Chat offen
     * ist, ist man im Netz „online“ und sieht dort den Online-Status der anderen. Je Gerät (wie die Benachrichtigungen).
     */
    val netPresence: Boolean = true,
    // Datenschutz
    val profilePhotoVisibility: Int = Visibility.EVERYONE,
    val aboutVisibility: Int = Visibility.EVERYONE,
    /** Wer sieht, wann ich zuletzt online war. */
    val lastSeenVisibility: Int = Visibility.EVERYONE,
    /** Wer sieht, wenn ich gerade online bin — [OnlineVisibility]. */
    val onlineVisibility: Int = OnlineVisibility.EVERYONE,
    val typingIndicators: Boolean = true,
    /** Wer mich zu Gruppen hinzufügen darf: [Visibility.EVERYONE] oder [Visibility.CONTACTS]. */
    val groupsAddPolicy: Int = Visibility.EVERYONE,
    val silenceUnknownCallers: Boolean = false,
    /** Standard für neue Chats, die man selbst beginnt; 0 = aus. */
    val defaultDisappearingMs: Long = 0,
    /** Linkvorschauen beim Senden erzeugen (ruft die Seite vom eigenen Gerät ab). */
    val linkPreviews: Boolean = true,
    /** Kartenausschnitte für Standorte von OpenStreetMap laden. */
    val mapPreviews: Boolean = true,
    /** App-Sperre: beim Öffnen mit Fingerabdruck, Gesicht oder Displaysperre entsperren. */
    val appLock: Boolean = false,
    /** So lange darf die App im Hintergrund sein, bevor sie sperrt; 0 = sofort. */
    val appLockAfterMs: Long = 0,
    /** Bei aktiver App-Sperre Absender und Text in Benachrichtigungen zeigen. */
    val appLockNotificationContent: Boolean = true,
    // Benachrichtigungen bei Reaktionen auf eigene Nachrichten
    val reactionNotificationsDirect: Boolean = true,
    val reactionNotificationsGroup: Boolean = true,
    // Verzeichnis der Mesh-Nodes (Kontakte finden), siehe discovery/Discovery.kt
    /** Eigene Telefonnummer (E.164) – nur zum Finden; der Node bekommt nur die Prüfsumme. */
    val discoveryPhone: String? = null,
    /** Eigene E-Mail-Adresse (normalisiert), ebenso. */
    val discoveryEmail: String? = null,
    /** Prüfsummen dazu (64 Hex-Zeichen), wie sie beim Node eingetragen werden. */
    val discoveryPhoneId: String? = null,
    val discoveryEmailId: String? = null,
    /** Eingetragen sein; aus = bei den Nodes ausgetragen, Nummer und E-Mail bleiben hier gespeichert. */
    val discoverable: Boolean = true,
    /** Schon einmal gefragt, ob die Nummer verknüpft werden soll (Einrichtung oder Karte in der Chatliste). */
    val discoveryAsked: Boolean = false,
    /** Nodes, bei denen etwas eingetragen ist – dort wird beim Abschalten ausgetragen. */
    val discoveryNodes: Set<String> = emptySet(),
    /** Kontakte aus dem Adressbuch finden (nur auf Wunsch; liest dann das Adressbuch). */
    val contactSync: Boolean = false,
    /** Letzter Abgleich mit dem Adressbuch. */
    val contactSyncAt: Long = 0,
    /** Funkgerät (Push-to-Talk) verwenden: Knopf im Chat, Funksprüche live hören. Aus, bis man es einschaltet. */
    val radioEnabled: Boolean = false,
    /** Funkgerät im Hintergrund: Chats (IDs), deren Funksprüche auch bei geschlossenem Chat zu hören sind. */
    val radioBackgroundChats: Set<String> = emptySet(),
    // Notruf (SOS)
    /**
     * Notruf-Funktion verwenden: Knopf in der Chatliste, Verknüpfung am App-Symbol, Notrufe aus der Nähe
     * anzeigen und weiterreichen. Aus, bis man sie in den Einstellungen einschaltet.
     */
    val sosEnabled: Boolean = false,
    /** Notfallkontakte (Schlüssel): Sie bekommen einen Notruf Ende-zu-Ende, mit Standort. */
    val emergencyContacts: Set<String> = emptySet(),
    /** Vorauswahl beim Auslösen: auch alle Geräte in der Nähe alarmieren (auch Fremde). Aus, bis man zustimmt. */
    val sosNearbyDefault: Boolean = false,
    /** Notrufe von Fremden aus der Nähe anzeigen. */
    val sosReceiveNearby: Boolean = true,
    /** Notrufe anderer im Mesh weiterreichen (auch wenn man sie selbst nicht angezeigt bekommt). */
    val sosRelay: Boolean = true,
    /** Startbildschirm-Widgets zeigen den Anfang der letzten Nachricht (sonst nur „N neue Nachrichten“). */
    val widgetPreviews: Boolean = true,
    /** GIFs im Chat von selbst abspielen (sonst Standbild, ein Tipp spielt ab). */
    val gifAutoplay: Boolean = true,
    /** Verknüpfte Computer im Hintergrund verbunden halten (Vordergrunddienst mit dezenter Benachrichtigung). */
    val desktopKeepConnected: Boolean = true,
    /**
     * Zweitgerät: Push-Adresse des Hauptgeräts, wie sie beim Koppeln war. Sie steht in Profilen, die dieses Gerät an
     * Kontakte schickt (die übernehmen sie nur vom Hauptgerät), und weckt das Hauptgerät, bis es selbst eine neuere nennt.
     * Die eigene Adresse dieses Geräts geht je Gerät in der Absender-Hülle mit (Push je Gerät, Phase 3).
     */
    val primaryPushEndpoint: String? = null,
    /**
     * Filter-Chips über der Chatliste (devices.ChatFilterOrder): gespeicherte Reihenfolge der eingebauten und Netze („@unread“,
     * „@net:whatsapp“ → Zahl; fehlt = Standard bzw. Netz hinten) und ausgeblendete eingebaute und Netze – Konto-Einstellung,
     * auf allen eigenen Handys gleich (AccountSync).
     */
    val chatFilterPositions: Map<String, Long> = emptyMap(),
    val chatFiltersHidden: Set<String> = emptySet(),
    /** Eigene Abwesenheit (data.Away), Konto-Einstellung wie die Filter-Chips; setzen mit ChatRepository.setAway. */
    val away: OwnAway = OwnAway(),
) {
    /**
     * Push-Adresse, die Kontakte (und verknüpfte Computer) bekommen: wenn Push an ist – auch ohne „Im Hintergrund
     * erreichbar“, denn ein Weckruf startet den Dienst nur kurz.
     */
    val advertisedPushEndpoint: String? get() = pushEndpoint?.takeIf { pushEnabled }

    /** Prüfsummen, die beim Node eingetragen sein sollen (leer = nichts eintragen bzw. austragen). */
    val discoveryIds: List<String> get() = if (discoverable) listOfNotNull(discoveryPhoneId, discoveryEmailId) else emptyList()

    /** Funksprüche auch bei geschlossenem Chat hören – nur mit eingeschaltetem Funkgerät. */
    val radioListening: Boolean get() = radioEnabled && radioBackgroundChats.isNotEmpty()

    /** Notrufe von Fremden aus der Nähe anzeigen – nur mit eingeschalteter Notruf-Funktion. */
    val sosNearbyActive: Boolean get() = sosEnabled && sosReceiveNearby

    /** Notrufe anderer weiterreichen – ebenso. */
    val sosRelayActive: Boolean get() = sosEnabled && sosRelay

    /** Benachrichtigungen ohne Namen und Text (App-Sperre mit verborgenem Inhalt). */
    val hideNotificationContent: Boolean get() = appLock && !appLockNotificationContent

    /** Dürfen Widgets Nachrichten-Vorschauen zeigen? Nie bei aktiver App-Sperre ([appLock]). */
    val showWidgetPreviews: Boolean get() = widgetPreviews && !appLock
}

class SettingsRepository(context: Context, scope: CoroutineScope) {
    private val store = context.dataStore

    private val _accountChanged = MutableSharedFlow<String>(extraBufferCapacity = 64)

    /**
     * Mehrgeräte Phase 4: hier geänderte Konto-Einstellungen (Namen aus [AccountSync]) – data.OwnState gleicht sie mit den
     * anderen eigenen Geräten ab. Was von dort kommt ([applyAccountSync]), meldet sich hier nicht noch einmal.
     */
    val accountChanged: SharedFlow<String> = _accountChanged.asSharedFlow()

    private fun changed(vararg keys: String) = keys.forEach { _accountChanged.tryEmit(it) }

    private object Keys {
        val name = stringPreferencesKey("profile_name")
        val about = stringPreferencesKey("profile_about")
        val avatarPath = stringPreferencesKey("profile_avatar_path")
        val avatarHash = stringPreferencesKey("profile_avatar_hash")
        val bannerPath = stringPreferencesKey("profile_banner_path")
        val bannerHash = stringPreferencesKey("profile_banner_hash")
        val version = longPreferencesKey("profile_version")
        val onboarded = booleanPreferencesKey("onboarded")
        val readReceipts = booleanPreferencesKey("read_receipts")
        val relay = booleanPreferencesKey("relay_enabled")
        val relayLimit = intPreferencesKey("relay_limit_mb")
        val lan = booleanPreferencesKey("lan_enabled")
        val netMediaAuto = booleanPreferencesKey("net_media_auto")
        val netStatusDefault = booleanPreferencesKey("net_status_default")
        val netPresence = booleanPreferencesKey("net_presence")
        val bluetooth = booleanPreferencesKey("bluetooth_enabled")
        val background = booleanPreferencesKey("run_in_background")
        val notifications = booleanPreferencesKey("notifications")
        val theme = intPreferencesKey("theme")
        val accent = intPreferencesKey("theme_accent")
        val dynamicColor = booleanPreferencesKey("theme_dynamic")
        val wallpaper = stringPreferencesKey("chat_wallpaper")
        val wallpaperDim = intPreferencesKey("chat_wallpaper_dim")
        val wallpaperPattern = booleanPreferencesKey("chat_wallpaper_pattern")
        val enterToSend = booleanPreferencesKey("enter_to_send")
        val emoticons = booleanPreferencesKey("emoticons_to_emoji")
        val swipeToEdit = booleanPreferencesKey("swipe_to_edit")
        val manualPeers = stringSetPreferencesKey("manual_peers")
        val meshNodesEnabled = booleanPreferencesKey("mesh_nodes_enabled")
        val meshNodes = stringSetPreferencesKey("mesh_nodes")
        val contactNodes = booleanPreferencesKey("contact_nodes")
        val mailboxEnabled = booleanPreferencesKey("mailbox_enabled")
        val nodesAnnounced = stringPreferencesKey("nodes_announced")
        val mobileAutoDownload = stringSetPreferencesKey("mobile_auto_download")
        val pushEnabled = booleanPreferencesKey("push_enabled")
        val pushEndpoint = stringPreferencesKey("push_endpoint")
        val fcmEnabled = booleanPreferencesKey("fcm_enabled")
        val fcmAsked = booleanPreferencesKey("fcm_asked")
        val fcmTokenHeld = booleanPreferencesKey("fcm_token_held")
        val devicePushShared = stringPreferencesKey("device_push_shared")
        val pushIndependent = booleanPreferencesKey("push_independent_of_background")
        val batteryLastExempt = booleanPreferencesKey("battery_last_exempt")
        val batteryPending = booleanPreferencesKey("battery_prompt_pending")
        val batterySnoozed = longPreferencesKey("battery_prompt_snoozed_until")
        val storyPrivacy = intPreferencesKey("story_privacy")
        val storyExcept = stringSetPreferencesKey("story_except")
        val storyOnly = stringSetPreferencesKey("story_only")
        val storyAllowSave = booleanPreferencesKey("story_allow_save")
        val storyMuted = stringSetPreferencesKey("story_muted")
        val mediaQuality = intPreferencesKey("media_quality")
        val callVideoQuality = intPreferencesKey("call_video_quality")
        val photoVisibility = intPreferencesKey("privacy_photo")
        val aboutVisibility = intPreferencesKey("privacy_about")
        val lastSeenVisibility = intPreferencesKey("privacy_last_seen")
        val onlineVisibility = intPreferencesKey("privacy_online")
        val lastActive = longPreferencesKey("presence_last_active")
        val typing = booleanPreferencesKey("privacy_typing")
        val groupsAdd = intPreferencesKey("privacy_groups")
        val silenceUnknown = booleanPreferencesKey("privacy_silence_unknown")
        val defaultTimer = longPreferencesKey("privacy_default_timer")
        val linkPreviews = booleanPreferencesKey("privacy_link_previews")
        val mapPreviews = booleanPreferencesKey("privacy_map_previews")
        val appLock = booleanPreferencesKey("privacy_app_lock")
        val appLockAfter = longPreferencesKey("privacy_app_lock_after")
        val appLockContent = booleanPreferencesKey("privacy_app_lock_content")
        val reactionsDirect = booleanPreferencesKey("notify_reactions_direct")
        val reactionsGroup = booleanPreferencesKey("notify_reactions_group")
        val linkedDesktops = stringPreferencesKey("linked_desktops")
        val discoveryPhone = stringPreferencesKey("discovery_phone")
        val discoveryEmail = stringPreferencesKey("discovery_email")
        val discoveryPhoneId = stringPreferencesKey("discovery_phone_id")
        val discoveryEmailId = stringPreferencesKey("discovery_email_id")
        val discoverable = booleanPreferencesKey("discovery_enabled")
        val discoveryAsked = booleanPreferencesKey("discovery_asked")
        val discoveryNodes = stringSetPreferencesKey("discovery_nodes")
        val contactSync = booleanPreferencesKey("contact_sync")
        val contactSyncAt = longPreferencesKey("contact_sync_at")
        val radioEnabled = booleanPreferencesKey("radio_enabled")
        val radioBackground = stringSetPreferencesKey("radio_background_chats")
        val sosEnabled = booleanPreferencesKey("sos_enabled")
        val emergencyContacts = stringSetPreferencesKey("sos_contacts")
        val sosNearbyDefault = booleanPreferencesKey("sos_nearby_default")
        val sosReceiveNearby = booleanPreferencesKey("sos_receive_nearby")
        val sosRelay = booleanPreferencesKey("sos_relay")
        val widgetPreviews = booleanPreferencesKey("widget_previews")
        val gifAutoplay = booleanPreferencesKey("gif_autoplay")
        val desktopKeepConnected = booleanPreferencesKey("desktop_keep_connected")
        val primaryPush = stringPreferencesKey("primary_push_endpoint")
        val ownDevices = stringPreferencesKey("own_devices")
        val chatFilterPositions = stringSetPreferencesKey("chat_filter_positions")
        val chatFiltersHidden = stringSetPreferencesKey("chat_filters_hidden")
        val away = stringPreferencesKey("away")
    }

    private fun Preferences.toProfile() = MyProfile(
        name = this[Keys.name] ?: "",
        about = this[Keys.about] ?: "",
        avatarPath = this[Keys.avatarPath],
        avatarHash = this[Keys.avatarHash],
        bannerPath = this[Keys.bannerPath],
        bannerHash = this[Keys.bannerHash],
        version = this[Keys.version] ?: 0,
    )

    private fun Preferences.toSettings() = AppSettings(
        onboarded = this[Keys.onboarded] ?: false,
        readReceipts = this[Keys.readReceipts] ?: true,
        relayEnabled = this[Keys.relay] ?: true,
        relayLimitMb = this[Keys.relayLimit] ?: 64,
        lanEnabled = this[Keys.lan] ?: true,
        netMediaAuto = this[Keys.netMediaAuto] ?: true,
        netStatusDefault = this[Keys.netStatusDefault] ?: false,
        netPresence = this[Keys.netPresence] ?: true,
        bluetoothEnabled = this[Keys.bluetooth] ?: true,
        runInBackground = this[Keys.background] ?: true,
        notifications = this[Keys.notifications] ?: true,
        theme = this[Keys.theme] ?: ThemeMode.SYSTEM,
        accentColor = this[Keys.accent] ?: 0,
        dynamicColor = this[Keys.dynamicColor] ?: false,
        wallpaperPath = this[Keys.wallpaper],
        wallpaperDim = this[Keys.wallpaperDim] ?: 30,
        wallpaperPattern = this[Keys.wallpaperPattern] ?: true,
        enterToSend = this[Keys.enterToSend] ?: false,
        emoticons = this[Keys.emoticons] ?: true,
        swipeToEdit = this[Keys.swipeToEdit] ?: true,
        manualPeers = this[Keys.manualPeers] ?: emptySet(),
        meshNodesEnabled = this[Keys.meshNodesEnabled] ?: true,
        meshNodes = this[Keys.meshNodes] ?: setOf(RelayTransport.DEFAULT_NODE),
        contactNodes = this[Keys.contactNodes] ?: true,
        mailboxEnabled = this[Keys.mailboxEnabled] ?: true,
        nodesAnnounced = this[Keys.nodesAnnounced],
        mobileAutoDownload = this[Keys.mobileAutoDownload] ?: eu.threedns.meshup.files.AutoDownload.MOBILE_DEFAULT,
        pushEnabled = this[Keys.pushEnabled] ?: true,
        pushEndpoint = this[Keys.pushEndpoint],
        fcmEnabled = this[Keys.fcmEnabled] ?: false,
        fcmAsked = this[Keys.fcmAsked] ?: false,
        storyPrivacy = this[Keys.storyPrivacy] ?: StoryPrivacy.CONTACTS,
        storyExcept = this[Keys.storyExcept] ?: emptySet(),
        storyOnly = this[Keys.storyOnly] ?: emptySet(),
        storyAllowSave = this[Keys.storyAllowSave] ?: true,
        storyMuted = this[Keys.storyMuted] ?: emptySet(),
        mediaQuality = this[Keys.mediaQuality] ?: 1,
        callVideoQuality = this[Keys.callVideoQuality] ?: 1,
        profilePhotoVisibility = this[Keys.photoVisibility] ?: Visibility.EVERYONE,
        aboutVisibility = this[Keys.aboutVisibility] ?: Visibility.EVERYONE,
        lastSeenVisibility = this[Keys.lastSeenVisibility] ?: Visibility.EVERYONE,
        onlineVisibility = this[Keys.onlineVisibility] ?: OnlineVisibility.EVERYONE,
        typingIndicators = this[Keys.typing] ?: true,
        groupsAddPolicy = this[Keys.groupsAdd] ?: Visibility.EVERYONE,
        silenceUnknownCallers = this[Keys.silenceUnknown] ?: false,
        defaultDisappearingMs = this[Keys.defaultTimer] ?: 0,
        linkPreviews = this[Keys.linkPreviews] ?: true,
        mapPreviews = this[Keys.mapPreviews] ?: true,
        appLock = this[Keys.appLock] ?: false,
        appLockAfterMs = this[Keys.appLockAfter] ?: 0,
        appLockNotificationContent = this[Keys.appLockContent] ?: true,
        reactionNotificationsDirect = this[Keys.reactionsDirect] ?: true,
        reactionNotificationsGroup = this[Keys.reactionsGroup] ?: true,
        discoveryPhone = this[Keys.discoveryPhone],
        discoveryEmail = this[Keys.discoveryEmail],
        discoveryPhoneId = this[Keys.discoveryPhoneId],
        discoveryEmailId = this[Keys.discoveryEmailId],
        discoverable = this[Keys.discoverable] ?: true,
        discoveryAsked = this[Keys.discoveryAsked] ?: false,
        discoveryNodes = this[Keys.discoveryNodes] ?: emptySet(),
        contactSync = this[Keys.contactSync] ?: false,
        contactSyncAt = this[Keys.contactSyncAt] ?: 0,
        radioEnabled = this[Keys.radioEnabled] ?: false,
        radioBackgroundChats = this[Keys.radioBackground] ?: emptySet(),
        emergencyContacts = this[Keys.emergencyContacts] ?: emptySet(),
        sosEnabled = this[Keys.sosEnabled] ?: false,
        sosNearbyDefault = this[Keys.sosNearbyDefault] ?: false,
        sosReceiveNearby = this[Keys.sosReceiveNearby] ?: true,
        sosRelay = this[Keys.sosRelay] ?: true,
        widgetPreviews = this[Keys.widgetPreviews] ?: true,
        gifAutoplay = this[Keys.gifAutoplay] ?: true,
        desktopKeepConnected = this[Keys.desktopKeepConnected] ?: true,
        primaryPushEndpoint = this[Keys.primaryPush],
        chatFilterPositions = eu.threedns.meshup.devices.ChatFilterOrder.decodePositions(this[Keys.chatFilterPositions]),
        chatFiltersHidden = eu.threedns.meshup.devices.ChatFilterOrder.cleanHidden(this[Keys.chatFiltersHidden]),
        away = this[Keys.away]?.let { OwnAway.decode(it) } ?: OwnAway(),
    )

    // Einmal synchron laden, damit Start-Entscheidungen (Onboarding, Theme) nicht flackern.
    private val initial: Preferences = runBlocking { store.data.first() }

    val profile: StateFlow<MyProfile> =
        store.data.map { it.toProfile() }.stateIn(scope, SharingStarted.Eagerly, initial.toProfile())

    val settings: StateFlow<AppSettings> =
        store.data.map { it.toSettings() }.stateIn(scope, SharingStarted.Eagerly, initial.toSettings())

    /** Verknüpfte Desktops als JSON (siehe LinkedDesktopStore); sofort da, etwa für den Start nach dem Booten. */
    val linkedDesktopsJson: StateFlow<String?> =
        store.data.map { it[Keys.linkedDesktops] }.stateIn(scope, SharingStarted.Eagerly, initial[Keys.linkedDesktops])

    suspend fun updateLinkedDesktopsJson(transform: (String?) -> String) = edit { it[Keys.linkedDesktops] = transform(it[Keys.linkedDesktops]) }

    /** Eigene Geräte (Mehrgeräte): lokale Namen und „zuletzt aktiv“ als JSON, siehe devices.OwnDeviceNotes. */
    val ownDevicesJson: StateFlow<String?> =
        store.data.map { it[Keys.ownDevices] }.stateIn(scope, SharingStarted.Eagerly, initial[Keys.ownDevices])

    suspend fun updateOwnDevicesJson(transform: (String?) -> String) = edit { it[Keys.ownDevices] = transform(it[Keys.ownDevices]) }

    /**
     * Konto-Einstellungen für ein neues Gerät (Koppeln): Profil und, was laut Design „Wird abgeglichen“ zum Konto gehört –
     * Lesebestätigungen, Sichtbarkeiten, Standard-Timer, Linkvorschauen, Status-Freigaben. Was je Gerät bleibt (Transporte,
     * Push, Design, App-Sperre, Benachrichtigungen, Backup, Computer), kommt nicht mit; ebenso nichts fürs Verzeichnis –
     * eintragen darf nur das Hauptgerät.
     */
    fun accountSettings(): AccountSettings {
        val p = profile.value
        val s = settings.value
        return AccountSettings(
            name = p.name,
            about = p.about,
            avatarPath = p.avatarPath,
            avatarHash = p.avatarHash,
            bannerPath = p.bannerPath,
            bannerHash = p.bannerHash,
            profileVersion = p.version,
            readReceipts = s.readReceipts,
            typingIndicators = s.typingIndicators,
            profilePhotoVisibility = s.profilePhotoVisibility,
            aboutVisibility = s.aboutVisibility,
            lastSeenVisibility = s.lastSeenVisibility,
            onlineVisibility = s.onlineVisibility,
            groupsAddPolicy = s.groupsAddPolicy,
            silenceUnknownCallers = s.silenceUnknownCallers,
            defaultDisappearingMs = s.defaultDisappearingMs,
            linkPreviews = s.linkPreviews,
            mapPreviews = s.mapPreviews,
            storyPrivacy = s.storyPrivacy,
            storyExcept = s.storyExcept,
            storyOnly = s.storyOnly,
            storyAllowSave = s.storyAllowSave,
            storyMuted = s.storyMuted,
            pushEndpoint = s.advertisedPushEndpoint,
            chatFilterPositions = s.chatFilterPositions,
            chatFiltersHidden = s.chatFiltersHidden,
            away = if (s.away.at > 0) s.away.encode() else "",
        )
    }

    /**
     * Zweitgerät nach dem Koppeln: Konto-Einstellungen des Hauptgeräts übernehmen ([path] passt Bildpfade an diesen
     * App-Ordner an) und die Einrichtung als erledigt merken. Nach dem Verzeichnis wird nicht gefragt – eintragen darf
     * nur das Hauptgerät.
     */
    suspend fun applyAccountSettings(a: AccountSettings, path: (String?) -> String?) = edit {
        it[Keys.name] = a.name
        it[Keys.about] = a.about
        setOrRemove(it, Keys.avatarPath, path(a.avatarPath))
        setOrRemove(it, Keys.avatarHash, a.avatarHash)
        setOrRemove(it, Keys.bannerPath, path(a.bannerPath))
        setOrRemove(it, Keys.bannerHash, a.bannerHash)
        // Dieselbe Version wie beim Hauptgerät: Kontakte haben dieses Profil schon.
        it[Keys.version] = a.profileVersion
        it[Keys.readReceipts] = a.readReceipts
        it[Keys.typing] = a.typingIndicators
        it[Keys.photoVisibility] = a.profilePhotoVisibility
        it[Keys.aboutVisibility] = a.aboutVisibility
        it[Keys.lastSeenVisibility] = a.lastSeenVisibility
        it[Keys.onlineVisibility] = a.onlineVisibility
        it[Keys.groupsAdd] = a.groupsAddPolicy
        it[Keys.silenceUnknown] = a.silenceUnknownCallers
        it[Keys.defaultTimer] = a.defaultDisappearingMs
        it[Keys.linkPreviews] = a.linkPreviews
        it[Keys.mapPreviews] = a.mapPreviews
        it[Keys.storyPrivacy] = a.storyPrivacy
        it[Keys.storyExcept] = a.storyExcept
        it[Keys.storyOnly] = a.storyOnly
        it[Keys.storyAllowSave] = a.storyAllowSave
        it[Keys.storyMuted] = a.storyMuted
        it[Keys.chatFilterPositions] = eu.threedns.meshup.devices.ChatFilterOrder.encodePositions(a.chatFilterPositions)
        it[Keys.chatFiltersHidden] = eu.threedns.meshup.devices.ChatFilterOrder.cleanHidden(a.chatFiltersHidden)
        setOrRemove(it, Keys.away, a.away.ifEmpty { null })
        setOrRemove(it, Keys.primaryPush, a.pushEndpoint)
        it[Keys.discoveryAsked] = true
        it[Keys.onboarded] = true
    }

    private suspend fun edit(block: (MutablePreferences) -> Unit) {
        store.edit { block(it) }
    }

    suspend fun updateProfile(profile: MyProfile) = edit {
        it[Keys.name] = profile.name
        it[Keys.about] = profile.about
        setOrRemove(it, Keys.avatarPath, profile.avatarPath)
        setOrRemove(it, Keys.avatarHash, profile.avatarHash)
        setOrRemove(it, Keys.bannerPath, profile.bannerPath)
        setOrRemove(it, Keys.bannerHash, profile.bannerHash)
        it[Keys.version] = maxOf(System.currentTimeMillis(), profile.version + 1)
    }

    private fun setOrRemove(prefs: MutablePreferences, key: Preferences.Key<String>, value: String?) {
        if (value != null) prefs[key] = value else prefs.remove(key)
    }

    suspend fun setOnboarded() = edit { it[Keys.onboarded] = true }
    suspend fun setReadReceipts(v: Boolean) {
        edit { it[Keys.readReceipts] = v }
        changed(AccountSync.READ_RECEIPTS)
    }
    suspend fun setRelayEnabled(v: Boolean) = edit { it[Keys.relay] = v }
    suspend fun setRelayLimitMb(v: Int) = edit { it[Keys.relayLimit] = v }
    suspend fun setLanEnabled(v: Boolean) = edit { it[Keys.lan] = v }
    suspend fun setNetMediaAuto(v: Boolean) = edit { it[Keys.netMediaAuto] = v }
    suspend fun setNetStatusDefault(v: Boolean) = edit { it[Keys.netStatusDefault] = v }
    suspend fun setNetPresence(v: Boolean) = edit { it[Keys.netPresence] = v }
    suspend fun setBluetoothEnabled(v: Boolean) = edit { it[Keys.bluetooth] = v }
    suspend fun setMeshNodesEnabled(v: Boolean) = edit { it[Keys.meshNodesEnabled] = v }

    suspend fun addMeshNode(address: String) = edit {
        it[Keys.meshNodes] = (it[Keys.meshNodes] ?: setOf(RelayTransport.DEFAULT_NODE)) + address
    }

    suspend fun removeMeshNode(address: String) = edit {
        it[Keys.meshNodes] = (it[Keys.meshNodes] ?: setOf(RelayTransport.DEFAULT_NODE)) - address
    }

    suspend fun setContactNodes(v: Boolean) = edit { it[Keys.contactNodes] = v }

    suspend fun setMailboxEnabled(v: Boolean) = edit { it[Keys.mailboxEnabled] = v }

    suspend fun setMobileAutoDownload(kinds: Set<String>) = edit { it[Keys.mobileAutoDownload] = kinds }

    /** Eigene Nodes wurden den Kontakten gemeldet ([AppSettings.nodesAnnounced]). */
    suspend fun setNodesAnnounced(nodes: String) = edit { it[Keys.nodesAnnounced] = nodes }
    // Die Push-Adresse im Profil hängt nicht daran (nur an Push), das Profil bleibt also, wie es ist.
    suspend fun setRunInBackground(v: Boolean) = edit { it[Keys.background] = v }

    /**
     * Einmal nach dem Update: Früher stand die Push-Adresse mit „Dauerhaft verbunden“ (damals „Im Hintergrund erreichbar“) aus nicht im Profil. Wer Push
     * an und den Hintergrund aus hat, bekommt eine neue Profilversion – so erfahren Kontakte die Adresse mit der nächsten
     * Nachricht und können ihn wieder wecken.
     */
    suspend fun migratePushWithoutBackground() = edit {
        if (it[Keys.pushIndependent] == true) return@edit
        it[Keys.pushIndependent] = true
        if (it[Keys.background] == false && it[Keys.pushEnabled] != false && it[Keys.pushEndpoint] != null) bumpProfile(it)
    }

    suspend fun setStoryPrivacy(mode: Int, keys: Set<String>) {
        edit {
            it[Keys.storyPrivacy] = mode
            when (mode) {
                StoryPrivacy.EXCEPT -> it[Keys.storyExcept] = keys
                StoryPrivacy.ONLY -> it[Keys.storyOnly] = keys
            }
        }
        when (mode) {
            StoryPrivacy.EXCEPT -> changed(AccountSync.STORY_PRIVACY, AccountSync.STORY_EXCEPT)
            StoryPrivacy.ONLY -> changed(AccountSync.STORY_PRIVACY, AccountSync.STORY_ONLY)
            else -> changed(AccountSync.STORY_PRIVACY)
        }
    }

    /** Dürfen andere meine Status speichern und weiterleiten? Gilt für neue Status, auch auf den anderen eigenen Geräten. */
    suspend fun setStoryAllowSave(allow: Boolean) {
        edit { it[Keys.storyAllowSave] = allow }
        changed(AccountSync.STORY_ALLOW_SAVE)
    }

    /** Status von [key] stummschalten bzw. wieder normal zeigen – der Kontakt erfährt nichts davon, die eigenen Geräte schon. */
    suspend fun setStoryMuted(key: String, muted: Boolean) {
        edit {
            val keys = it[Keys.storyMuted] ?: emptySet()
            it[Keys.storyMuted] = if (muted) keys + key else keys - key
        }
        changed(AccountSync.storyMutedKey(key))
    }

    suspend fun setPushEnabled(v: Boolean) = edit {
        it[Keys.pushEnabled] = v
        if (it[Keys.pushEndpoint] != null) bumpProfile(it)
    }

    /** Neue eigene Push-Adresse: neue Profilversion, damit Kontakte sie bekommen. */
    suspend fun setPushEndpoint(url: String?) = edit {
        if (it[Keys.pushEndpoint] == url) return@edit
        setOrRemove(it, Keys.pushEndpoint, url)
        bumpProfile(it)
    }

    /** FCM erlauben bzw. widerrufen; beantwortet zugleich die Frage danach. */
    suspend fun setFcmEnabled(v: Boolean) = edit {
        it[Keys.fcmEnabled] = v
        it[Keys.fcmAsked] = true
    }

    suspend fun setFcmAsked() = edit { it[Keys.fcmAsked] = true }

    /** Gibt es ein FCM-Token, das beim Widerruf gelöscht werden muss? Nicht Teil von [settings]. */
    suspend fun fcmTokenHeld(): Boolean = store.data.first()[Keys.fcmTokenHeld] ?: false

    /**
     * Zweitgerät (Mehrgeräte): die eigene Push-Adresse, die zuletzt an alle Kontakte ging (in der Absender-Hülle, bis sie
     * bestätigt ist). Ändert sie sich, geht die neue wieder mit; "" = keine.
     */
    suspend fun devicePushShared(): String? = store.data.first()[Keys.devicePushShared]
    suspend fun setDevicePushShared(v: String?) = edit { it[Keys.devicePushShared] = v.orEmpty() }
    suspend fun setFcmTokenHeld(v: Boolean) = edit { it[Keys.fcmTokenHeld] = v }

    /** Nachfrage zur Akku-Optimierung (mesh.BatteryPolicy): gemerkter Stand, je Gerät, nicht Teil von [settings]. */
    suspend fun batteryMemory(): BatteryPolicy.Memory = store.data.first().let {
        BatteryPolicy.Memory(it[Keys.batteryLastExempt], it[Keys.batteryPending] ?: false, it[Keys.batterySnoozed] ?: 0)
    }

    suspend fun setBatteryMemory(m: BatteryPolicy.Memory) = edit {
        if (m.lastExempt != null) it[Keys.batteryLastExempt] = m.lastExempt else it.remove(Keys.batteryLastExempt)
        it[Keys.batteryPending] = m.pending
        it[Keys.batterySnoozed] = m.snoozedUntil
    }
    suspend fun setNotifications(v: Boolean) = edit { it[Keys.notifications] = v }
    suspend fun setTheme(v: Int) = edit { it[Keys.theme] = v }
    suspend fun setAccentColor(v: Int) = edit { it[Keys.accent] = v }
    suspend fun setDynamicColor(v: Boolean) = edit { it[Keys.dynamicColor] = v }
    suspend fun setWallpaper(path: String?) = edit { setOrRemove(it, Keys.wallpaper, path) }
    suspend fun setWallpaperDim(v: Int) = edit { it[Keys.wallpaperDim] = v.coerceIn(0, 80) }
    suspend fun setWallpaperPattern(v: Boolean) = edit { it[Keys.wallpaperPattern] = v }
    suspend fun setEnterToSend(v: Boolean) = edit { it[Keys.enterToSend] = v }
    suspend fun setEmoticons(v: Boolean) = edit { it[Keys.emoticons] = v }
    suspend fun setSwipeToEdit(v: Boolean) = edit { it[Keys.swipeToEdit] = v }
    suspend fun setMediaQuality(v: Int) = edit { it[Keys.mediaQuality] = v }
    suspend fun setCallVideoQuality(v: Int) = edit { it[Keys.callVideoQuality] = v }
    suspend fun setDesktopKeepConnected(v: Boolean) = edit { it[Keys.desktopKeepConnected] = v }

    // Sichtbarkeit ändert, was im Profil mitgeht: neue Version, damit Kontakte es neu bekommen.
    suspend fun setProfilePhotoVisibility(v: Int) {
        edit {
            it[Keys.photoVisibility] = v
            bumpProfile(it)
        }
        changed(AccountSync.PHOTO_VISIBILITY)
    }

    suspend fun setAboutVisibility(v: Int) {
        edit {
            it[Keys.aboutVisibility] = v
            bumpProfile(it)
        }
        changed(AccountSync.ABOUT_VISIBILITY)
    }

    /** Neue Profil-Version ohne Änderung – etwa damit ein eben Blockierter das eingeschränkte Profil annimmt. */
    suspend fun bumpProfileVersion() = edit { bumpProfile(it) }

    private fun bumpProfile(prefs: MutablePreferences) {
        prefs[Keys.version] = maxOf(System.currentTimeMillis(), (prefs[Keys.version] ?: 0) + 1)
    }

    /** Wartet, bis [profile] die zuletzt gespeicherte Version zeigt (nach einer Änderung). */
    suspend fun awaitProfile(): MyProfile {
        val version = store.data.first()[Keys.version] ?: 0
        return profile.first { it.version >= version }
    }

    /** Nach einem Umzug in ein anderes Benutzerprofil: Bildpfade des eigenen Profils und des Chat-Hintergrunds anpassen. */
    suspend fun rewriteProfilePaths(old: String, new: String) = edit { prefs ->
        for (key in listOf(Keys.avatarPath, Keys.bannerPath, Keys.wallpaper)) {
            prefs[key]?.takeIf { it.startsWith(old) }?.let { prefs[key] = new + it.removePrefix(old) }
        }
    }

    suspend fun setLastSeenVisibility(v: Int) {
        edit { it[Keys.lastSeenVisibility] = v }
        changed(AccountSync.LAST_SEEN_VISIBILITY)
    }

    suspend fun setOnlineVisibility(v: Int) {
        edit { it[Keys.onlineVisibility] = v }
        changed(AccountSync.ONLINE_VISIBILITY)
    }

    /** Wann die App zuletzt geöffnet war — für „zuletzt online“ bei anderen. Nicht Teil von [settings]. */
    suspend fun lastActive(): Long = store.data.first()[Keys.lastActive] ?: 0L
    suspend fun setLastActive(time: Long) = edit { it[Keys.lastActive] = time }

    suspend fun setTypingIndicators(v: Boolean) {
        edit { it[Keys.typing] = v }
        changed(AccountSync.TYPING)
    }

    suspend fun setGroupsAddPolicy(v: Int) {
        edit { it[Keys.groupsAdd] = v }
        changed(AccountSync.GROUPS_ADD)
    }

    suspend fun setSilenceUnknownCallers(v: Boolean) {
        edit { it[Keys.silenceUnknown] = v }
        changed(AccountSync.SILENCE_UNKNOWN)
    }

    suspend fun setDefaultDisappearingMs(v: Long) {
        edit { it[Keys.defaultTimer] = v }
        changed(AccountSync.DEFAULT_TIMER)
    }

    suspend fun setLinkPreviews(v: Boolean) {
        edit { it[Keys.linkPreviews] = v }
        changed(AccountSync.LINK_PREVIEWS)
    }

    suspend fun setMapPreviews(v: Boolean) {
        edit { it[Keys.mapPreviews] = v }
        changed(AccountSync.MAP_PREVIEWS)
    }

    /** Eigene Abwesenheit eintragen bzw. beenden (null); liefert den neuen Stand – verteilen: ChatRepository.setAway. */
    suspend fun setAway(away: Away?): OwnAway {
        var own = OwnAway()
        edit {
            val last = it[Keys.away]?.let { text -> OwnAway.decode(text) }?.at ?: 0
            // Immer nach der letzten Änderung, auch wenn die Uhr zurückspringt.
            own = OwnAway(away, maxOf(System.currentTimeMillis(), last + 1))
            it[Keys.away] = own.encode()
        }
        changed(AccountSync.AWAY)
        return own
    }

    /** Gespeicherte Reihenfolge der eingebauten Filter- und Netz-Chips, frisch aus der Datei (nicht erst über [settings]). */
    suspend fun chatFilterPositions(): Map<String, Long> =
        eu.threedns.meshup.devices.ChatFilterOrder.decodePositions(store.data.first()[Keys.chatFilterPositions])

    /**
     * Eingebaute Filter- bzw. Netz-Chips neu einsortiert ([moves]: „@unread“, „@net:whatsapp“ → Zahl,
     * devices.ChatFilterOrder.reorder) – auf allen eigenen Handys (je Chip ein Name mit eigener Uhr).
     */
    suspend fun setChatFilterPositions(moves: Map<String, Long>) {
        val valid = moves.filterKeys { eu.threedns.meshup.devices.ChatFilterOrder.isFixed(it) }
        if (valid.isEmpty()) return
        edit {
            val now = eu.threedns.meshup.devices.ChatFilterOrder.decodePositions(it[Keys.chatFilterPositions])
            it[Keys.chatFilterPositions] = eu.threedns.meshup.devices.ChatFilterOrder.encodePositions(now + valid)
        }
        changed(*valid.keys.map { AccountSync.filterPosKey(it) }.toTypedArray())
    }

    /**
     * Eingebauten Filter-Chip („@unread“ …) bzw. Netz-Chip („@net:whatsapp“) [filter] aus- bzw. wieder einblenden – auf allen
     * eigenen Handys. Beim Netz nur den Chip, die Chats bleiben unter „Alle“.
     */
    suspend fun setChatFilterHidden(filter: String, hidden: Boolean) {
        if (!eu.threedns.meshup.devices.ChatFilterOrder.isFixed(filter)) return
        edit {
            val now = it[Keys.chatFiltersHidden] ?: emptySet()
            it[Keys.chatFiltersHidden] = if (hidden) now + filter else now - filter
        }
        changed(AccountSync.filterHiddenKey(filter))
    }

    /**
     * Mehrgeräte Phase 4: Konto-Einstellungen von einem anderen eigenen Gerät übernehmen – je Name nur die neuere Änderung
     * ([clocks] = gespeicherte Uhren der Namen, siehe [AccountSync.apply]). Liefert die Namen, die jetzt gelten, mit ihrer
     * Uhr. Eine geänderte Sichtbarkeit von Profilbild oder Info gibt eine neue Profilversion, damit auch dieses Gerät
     * Kontakten das passende Profil schickt.
     */
    suspend fun applyAccountSync(entries: List<eu.threedns.meshup.mesh.protocol.OwnSettingInfo>, clocks: Map<String, Long>): Map<String, Long> {
        var won: Map<String, Long> = emptyMap()
        store.edit { prefs ->
            val current = prefs.toSettings()
            val applied = AccountSync.apply(current, entries) { clocks[it] }
            won = applied.won
            val a = applied.settings
            for (key in applied.won.keys) {
                when (key) {
                    AccountSync.READ_RECEIPTS -> prefs[Keys.readReceipts] = a.readReceipts
                    AccountSync.TYPING -> prefs[Keys.typing] = a.typingIndicators
                    AccountSync.PHOTO_VISIBILITY -> prefs[Keys.photoVisibility] = a.profilePhotoVisibility
                    AccountSync.ABOUT_VISIBILITY -> prefs[Keys.aboutVisibility] = a.aboutVisibility
                    AccountSync.LAST_SEEN_VISIBILITY -> prefs[Keys.lastSeenVisibility] = a.lastSeenVisibility
                    AccountSync.ONLINE_VISIBILITY -> prefs[Keys.onlineVisibility] = a.onlineVisibility
                    AccountSync.GROUPS_ADD -> prefs[Keys.groupsAdd] = a.groupsAddPolicy
                    AccountSync.SILENCE_UNKNOWN -> prefs[Keys.silenceUnknown] = a.silenceUnknownCallers
                    AccountSync.DEFAULT_TIMER -> prefs[Keys.defaultTimer] = a.defaultDisappearingMs
                    AccountSync.LINK_PREVIEWS -> prefs[Keys.linkPreviews] = a.linkPreviews
                    AccountSync.MAP_PREVIEWS -> prefs[Keys.mapPreviews] = a.mapPreviews
                    AccountSync.STORY_PRIVACY -> prefs[Keys.storyPrivacy] = a.storyPrivacy
                    AccountSync.STORY_EXCEPT -> prefs[Keys.storyExcept] = a.storyExcept
                    AccountSync.STORY_ONLY -> prefs[Keys.storyOnly] = a.storyOnly
                    AccountSync.STORY_ALLOW_SAVE -> prefs[Keys.storyAllowSave] = a.storyAllowSave
                    AccountSync.AWAY -> prefs[Keys.away] = a.away.encode()
                    else -> when {
                        key.startsWith(AccountSync.FILTER_POS_PREFIX) ->
                            prefs[Keys.chatFilterPositions] = eu.threedns.meshup.devices.ChatFilterOrder.encodePositions(a.chatFilterPositions)
                        key.startsWith(AccountSync.FILTER_HIDDEN_PREFIX) -> prefs[Keys.chatFiltersHidden] = a.chatFiltersHidden
                        else -> prefs[Keys.storyMuted] = a.storyMuted
                    }
                }
            }
            if ((AccountSync.PHOTO_VISIBILITY in won && a.profilePhotoVisibility != current.profilePhotoVisibility) ||
                (AccountSync.ABOUT_VISIBILITY in won && a.aboutVisibility != current.aboutVisibility)
            ) {
                bumpProfile(prefs)
            }
        }
        return won
    }
    suspend fun setAppLock(v: Boolean) = edit { it[Keys.appLock] = v }
    suspend fun setAppLockAfterMs(v: Long) = edit { it[Keys.appLockAfter] = v }
    suspend fun setAppLockNotificationContent(v: Boolean) = edit { it[Keys.appLockContent] = v }
    suspend fun setReactionNotificationsDirect(v: Boolean) = edit { it[Keys.reactionsDirect] = v }
    suspend fun setReactionNotificationsGroup(v: Boolean) = edit { it[Keys.reactionsGroup] = v }
    suspend fun setWidgetPreviews(v: Boolean) = edit { it[Keys.widgetPreviews] = v }
    suspend fun setGifAutoplay(v: Boolean) = edit { it[Keys.gifAutoplay] = v }


    /** Eigene Telefonnummer setzen bzw. entfernen (null), mit Prüfsumme. Der Schalter „auffindbar“ bleibt, wie er ist. */
    suspend fun setDiscoveryPhone(phone: String?, id: String?) = edit {
        setOrRemove(it, Keys.discoveryPhone, phone)
        setOrRemove(it, Keys.discoveryPhoneId, id.takeIf { phone != null })
        it[Keys.discoveryAsked] = true
    }

    /** Eigene E-Mail-Adresse setzen bzw. entfernen (null), mit Prüfsumme. */
    suspend fun setDiscoveryEmail(email: String?, id: String?) = edit {
        setOrRemove(it, Keys.discoveryEmail, email)
        setOrRemove(it, Keys.discoveryEmailId, id.takeIf { email != null })
        it[Keys.discoveryAsked] = true
    }

    /** Nummer und E-Mail auf einmal (Einrichtung): eine Änderung, also nur eine Eintragung beim Node. */
    suspend fun setDiscovery(phone: String?, phoneId: String?, email: String?, emailId: String?) = edit {
        setOrRemove(it, Keys.discoveryPhone, phone)
        setOrRemove(it, Keys.discoveryPhoneId, phoneId.takeIf { phone != null })
        setOrRemove(it, Keys.discoveryEmail, email)
        setOrRemove(it, Keys.discoveryEmailId, emailId.takeIf { email != null })
        it[Keys.discoveryAsked] = true
    }

    /**
     * Mehrgeräte Phase 8: Was mit dem Hauptgerät wechselt und nicht in der Kopplung steckt – das Verzeichnis (eintragen
     * darf nur das Hauptgerät; der Node vergisst Einträge ohne Erneuerung) und die Namen der eigenen Geräte.
     */
    fun handoverExtras(names: Map<String, String>): eu.threedns.meshup.devices.HandoverExtras {
        val s = settings.value
        return eu.threedns.meshup.devices.HandoverExtras(
            discoverable = s.discoverable,
            discoveryPhone = s.discoveryPhone,
            discoveryEmail = s.discoveryEmail,
            discoveryPhoneId = s.discoveryPhoneId,
            discoveryEmailId = s.discoveryEmailId,
            discoveryNodes = s.discoveryNodes,
            names = names,
        )
    }

    /**
     * Dieses Gerät ist Hauptgerät geworden (Phase 8): Verzeichnis vom bisherigen übernehmen ([extras]; null = wie es ist),
     * dessen Push-Adresse vergessen (Hauptgerät ist jetzt dieses) und eine neue Profilversion – so bekommen Kontakte die
     * Push-Adresse dieses Geräts als die des Kontos.
     */
    suspend fun becamePrimary(extras: eu.threedns.meshup.devices.HandoverExtras?) = edit {
        it.remove(Keys.primaryPush)
        if (extras != null) {
            it[Keys.discoverable] = extras.discoverable
            setOrRemove(it, Keys.discoveryPhone, extras.discoveryPhone)
            setOrRemove(it, Keys.discoveryPhoneId, extras.discoveryPhoneId.takeIf { extras.discoveryPhone != null })
            setOrRemove(it, Keys.discoveryEmail, extras.discoveryEmail)
            setOrRemove(it, Keys.discoveryEmailId, extras.discoveryEmailId.takeIf { extras.discoveryEmail != null })
            it[Keys.discoveryNodes] = (it[Keys.discoveryNodes] ?: emptySet()) + extras.discoveryNodes
            it[Keys.discoveryAsked] = true
        }
        bumpProfile(it)
    }

    /** Bisheriges Hauptgerät, jetzt Zweitgerät (Phase 8): Push-Adresse des neuen Hauptgeräts [push] (weckt es, wie beim Koppeln). */
    suspend fun becameSecondary(push: String?) = edit { setOrRemove(it, Keys.primaryPush, push) }

    suspend fun setDiscoverable(v: Boolean) = edit { it[Keys.discoverable] = v }
    suspend fun setDiscoveryAsked() = edit { it[Keys.discoveryAsked] = true }

    suspend fun addDiscoveryNode(node: String) = edit {
        it[Keys.discoveryNodes] = (it[Keys.discoveryNodes] ?: emptySet()) + node
    }

    suspend fun removeDiscoveryNode(node: String) = edit {
        it[Keys.discoveryNodes] = (it[Keys.discoveryNodes] ?: emptySet()) - node
    }

    suspend fun setContactSync(v: Boolean) = edit {
        it[Keys.contactSync] = v
        if (!v) it.remove(Keys.contactSyncAt)
    }

    suspend fun setContactSyncAt(time: Long) = edit { it[Keys.contactSyncAt] = time }

    suspend fun setRadioBackground(conversationId: String, on: Boolean) = edit {
        val old = it[Keys.radioBackground] ?: emptySet()
        it[Keys.radioBackground] = if (on) old + conversationId else old - conversationId
    }

    suspend fun setEmergencyContact(key: String, on: Boolean) = edit {
        val old = it[Keys.emergencyContacts] ?: emptySet()
        it[Keys.emergencyContacts] = if (on) old + key else old - key
    }

    suspend fun setSosEnabled(v: Boolean) = edit { it[Keys.sosEnabled] = v }
    suspend fun setRadioEnabled(v: Boolean) = edit { it[Keys.radioEnabled] = v }
    suspend fun setSosNearbyDefault(v: Boolean) = edit { it[Keys.sosNearbyDefault] = v }
    suspend fun setSosReceiveNearby(v: Boolean) = edit { it[Keys.sosReceiveNearby] = v }
    suspend fun setSosRelay(v: Boolean) = edit { it[Keys.sosRelay] = v }

    suspend fun addManualPeer(address: String) = edit {
        it[Keys.manualPeers] = (it[Keys.manualPeers] ?: emptySet()) + address
    }

    suspend fun removeManualPeer(address: String) = edit {
        it[Keys.manualPeers] = (it[Keys.manualPeers] ?: emptySet()) - address
    }
}
