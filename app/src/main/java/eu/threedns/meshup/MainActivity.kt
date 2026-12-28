package eu.threedns.meshup

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.nfc.NfcAdapter
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import eu.threedns.meshup.call.OngoingCallScaffold
import eu.threedns.meshup.contact.ContactCard
import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.notifications.MissedCallActions
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.ui.chat.ChatScreen
import eu.threedns.meshup.ui.chat.ForwardScreen
import eu.threedns.meshup.ui.chat.ImageViewerScreen
import eu.threedns.meshup.ui.chat.MediaGalleryScreen
import eu.threedns.meshup.ui.chat.VideoPlayerScreen
import eu.threedns.meshup.ui.contacts.AddContactScreen
import eu.threedns.meshup.ui.contacts.ConfirmContactDialog
import eu.threedns.meshup.ui.contacts.ContactInfoScreen
import eu.threedns.meshup.ui.contacts.JoinGroupDialog
import eu.threedns.meshup.ui.contacts.NewChatScreen
import eu.threedns.meshup.ui.group.GroupInfoScreen
import eu.threedns.meshup.ui.group.SelectMembersScreen
import eu.threedns.meshup.ui.home.HomeScreen
import eu.threedns.meshup.ui.nav.AddContact
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.ContactInfo
import eu.threedns.meshup.ui.nav.EditProfile
import eu.threedns.meshup.ui.nav.GroupInfo
import eu.threedns.meshup.ui.nav.Home
import eu.threedns.meshup.ui.nav.Forward
import eu.threedns.meshup.ui.nav.ImageViewer
import eu.threedns.meshup.ui.nav.MediaGallery
import eu.threedns.meshup.ui.nav.VideoPlayer
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.Navigator
import eu.threedns.meshup.ui.nav.NewChat
import eu.threedns.meshup.ui.nav.Onboarding
import eu.threedns.meshup.ui.nav.Privacy
import eu.threedns.meshup.ui.nav.SelectMembers
import eu.threedns.meshup.ui.nav.Settings
import eu.threedns.meshup.ui.onboarding.OnboardingScreen
import eu.threedns.meshup.ui.settings.EditProfileScreen
import eu.threedns.meshup.ui.settings.PrivacyScreen
import eu.threedns.meshup.ui.settings.SettingsScreen
import eu.threedns.meshup.ui.theme.MeshUpTheme
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import eu.threedns.meshup.ui.components.ImeInsetsGuard
import eu.threedns.meshup.ui.components.NoFullscreenKeyboard
import eu.threedns.meshup.lock.RecentsPreview
import eu.threedns.meshup.ui.lock.LockScreen
import eu.threedns.meshup.ui.lock.LockableContent
import eu.threedns.meshup.ui.location.LocationViewScreen
import eu.threedns.meshup.ui.location.SendLocationScreen
import eu.threedns.meshup.ui.nav.LocationView
import eu.threedns.meshup.ui.nav.SendLocation
import eu.threedns.meshup.ui.settings.SettingsPageScreen
import eu.threedns.meshup.ui.nav.SettingsPage
import eu.threedns.meshup.desktop.DesktopPairing
import eu.threedns.meshup.ui.nav.LinkedDevices
import eu.threedns.meshup.ui.settings.LinkedDevicesScreen
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import androidx.navigation3.runtime.NavKey
import eu.threedns.meshup.share.ConversationShortcuts
import eu.threedns.meshup.ui.nav.Share
import eu.threedns.meshup.ui.share.ShareScreen
import eu.threedns.meshup.ui.stories.rememberStoryPicker

/** Was von außen hereinkommt: Benachrichtigung, Einladungslink, NFC-Tag, Teilen, Widget. */
sealed interface AppEvent {
    /** Chat öffnen – mit [thread] gleich diesen Thread (data.Threads), dort bei [jumpTo]. */
    data class OpenChat(val conversationId: String, val thread: String? = null, val jumpTo: String? = null) : AppEvent

    /** „Anrufen“ in der Benachrichtigung eines verpassten Anrufs: Chat öffnen, dort zurückrufen bzw. dem Gruppenanruf beitreten. */
    data class CallBack(val conversationId: String, val video: Boolean, val group: Boolean) : AppEvent
    data class ContactLink(val card: ContactCard, val verified: Boolean) : AppEvent
    data class JoinLink(val invite: GroupInvite) : AppEvent

    /** Community-Link (meshup://community?…, MeshUp-Communitys). */
    data class CommunityLink(val invite: eu.threedns.meshup.contact.CommunityInvite) : AppEvent
    data class DesktopLink(val uri: String) : AppEvent

    /** Umzugscode des neuen Handys (meshup://move?…) – „Auf neues Handy umziehen“. */
    data class MoveLink(val uri: String) : AppEvent

    /** Kopplungslink einer Bridge (meshup://bridge?…) – „Verbundene Netze“. */
    data class BridgeLink(val uri: String) : AppEvent

    /** Benachrichtigung eines automatischen Backups angetippt. */
    data object OpenBackup : AppEvent

    /** Notruf auslösen (Verknüpfung am App-Symbol, Benachrichtigung des eigenen Notrufs). */
    data object OpenSos : AppEvent

    /** An MeshUp geteilt, während die App schon offen war: Zielauswahl obenauf. */
    data class Share(val key: NavKey) : AppEvent

    /** Schnellknöpfe im Widget. */
    data object NewChat : AppEvent
    data object NewStatus : AppEvent

    /** Benachrichtigung aus dem Feed: den Beitrag [postId] von [author] bzw. – ohne Beitrag – den Feed des Kontos. */
    data class OpenFeed(val author: String, val postId: String?, val item: String? = null, val itemAuthor: String? = null) : AppEvent

    /** Benachrichtigung „… hat dich in einem Status erwähnt“: diesen Status im Betrachter. */
    data class OpenStory(val authorKey: String, val storyId: String) : AppEvent

    /** Dienst-Benachrichtigung mit „Nachrichten für andere“ angetippt: „In der Nähe“ mit dem Erklärblatt. */
    data object RelayInfo : AppEvent

    /** Benachrichtigung einer Einladung zu einer Community angetippt: der Reiter „Communitys“ mit den Einladungen oben. */
    data object OpenCommunities : AppEvent
}

class MainActivity : ComponentActivity() {
    private val events = Channel<AppEvent>(Channel.BUFFERED)
    private val container: AppContainer get() = (application as MeshUpApp).container

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (!(application as MeshUpApp).ready) {
            // Eigene Identität vorhanden, aber nicht lesbar: Fehler mit „Erneut versuchen“ statt eines neuen Schlüssels.
            IdentityErrorActivity.open(this)
            finish()
            return
        }
        val container = container
        // Aus einer anderen App geteilt: Diese Activity läuft dann in deren Aufgabe und beginnt mit
        // der Zielauswahl; nach dem Senden oder Abbrechen geht es zurück (Navigator.onExit).
        val sharing = savedInstanceState == null && isShare(intent)
        val shareStart = if (sharing) shareKeyOf(intent, relaunched = false) else null
        if (sharing && shareStart == null && container.settings.settings.value.onboarded) {
            finish()
            return
        }
        if (savedInstanceState == null && !sharing) handle(intent)
        // „Mit anderem Konto verknüpfen“: Nach dem Zurücksetzen beginnt die Einrichtung gleich mit dem QR-Code (einmal).
        val linkNext = savedInstanceState == null && eu.threedns.meshup.devices.AccountReset.takeLinkRequest(this) &&
            !container.settings.settings.value.onboarded
        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle()
            val locked by container.appLock.locked.collectAsStateWithLifecycle()
            MeshUpTheme(settings.theme, accent = settings.accentColor, dynamic = settings.dynamicColor) {
                // Im Querformat keine bildschirmfüllende Tastatur-Eingabe: der Chat bleibt darüber sichtbar.
                CompositionLocalProvider(LocalContainer provides container) { NoFullscreenKeyboard {
                    // Kein stehengebliebener Tastatur-Abstand nach App-Wechsel, Sperre oder Benachrichtigung.
                    ImeInsetsGuard()
                    // Nach dem Wiederherstellen eines Kontos fehlen die Berechtigungen auf diesem Gerät.
                    val restored = remember { eu.threedns.meshup.backup.AccountBackup.needsPermissions(this@MainActivity) }
                    // Auch beim Teilen aus einer anderen App gilt die App-Sperre (eigene Activity in deren Aufgabe).
                    LockableContent(locked) {
                        AppRoot(
                            startOnboarding = !settings.onboarded || restored,
                            events = events,
                            onboardingStep = if (restored) 2 else 0,
                            start = shareStart ?: Home,
                            startLink = linkNext && !restored,
                            onExit = { finish() },
                        )
                    }
                    if (locked) LockScreen(container.appLock)
                } }
            }
        }
        lifecycleScope.launch {
            container.settings.settings.map { it.appLock }.distinctUntilChanged().collect { on ->
                val preview = RecentsPreview.of(this@MainActivity)
                preview.appLock = on
                preview.apply(this@MainActivity)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        // Vor Android 13 entsteht das Vorschaubild für „Zuletzt verwendet“ beim Verlassen – dann geschützt.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && RecentsPreview.of(this).hidden) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onResume() {
        super.onResume()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        // Auch nach dem System-Dialog zur Akku-Optimierung (die App bleibt dabei im Vordergrund): Stand neu lesen, ggf. nachfragen.
        container.battery.onAppVisible()
    }

    /** Lautstärketasten auch an die Oberfläche melden (etwa „lauter“ hebt im Status die Stummschaltung auf) – ohne sie zu verbrauchen. */
    // Lint (RestrictedApi): ComponentActivity.dispatchKeyEvent ist für Bibliotheken gedacht – hier nur überschrieben und weitergereicht.
    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        eu.threedns.meshup.ui.components.VolumeKeys.dispatch(event)
        return super.dispatchKeyEvent(event)
    }

    /**
     * Jeder Start einer Activity von hier aus (auch startActivity und Activity-Result-Launcher) läuft hier
     * durch: Galerie, Kamera oder Teilen sind ein Abstecher, nach dem die App-Sperre nicht gleich greift.
     * Bleibt mit Absicht die veraltete Methode: Die Activity Result API selbst startet über sie – ein anderer
     * Haken für alle Starts fehlt (startActivity allein verpasste die Launcher).
     */
    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        if (intent.component?.packageName != packageName) container.appLock.onExternalLaunch()
        super.startActivityForResult(intent, requestCode, options)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun isShare(intent: Intent?): Boolean =
        intent?.action == Intent.ACTION_SEND || intent?.action == Intent.ACTION_SEND_MULTIPLE

    /**
     * Teilen-Intent → Zielauswahl. Über „Als Status teilen“ (eigener Eintrag im Teilen-Menü) gleich
     * in den Status-Editor, über Direct Share (Shortcut eines Chats) gleich in diesen Chat. Null,
     * wenn MeshUp noch nicht eingerichtet ist oder nichts Brauchbares geteilt wurde.
     */
    private fun shareKeyOf(intent: Intent, relaunched: Boolean): NavKey? {
        val container = (application as MeshUpApp).container
        if (!container.settings.settings.value.onboarded) return null
        val session = container.shareInbox.receive(intent) { callerReads(it, relaunched) }
        if (session == null) {
            Toast.makeText(this, R.string.share_nothing, Toast.LENGTH_SHORT).show()
            return null
        }
        val status = intent.component?.className == STATUS_ALIAS
        val target = intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID)?.let { ConversationShortcuts.conversationOf(it) }
        return Share(session.id, status = status, target = target)
    }

    /**
     * Darf die teilende App [uri] selbst lesen? Für eigene Dateien, die uns eine fremde App nennt ([ShareInbox.receive]).
     * Erst ab Android 15 feststellbar; davor schützen nur die zufälligen Dateinamen.
     */
    private fun callerReads(uri: Uri, relaunched: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return true
        return runCatching {
            val caller = if (relaunched) currentCaller else initialCaller
            caller.checkContentUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    private fun handle(intent: Intent?) {
        intent ?: return
        when (intent.action) {
            // Nicht beim Wiederöffnen aus „Zuletzt verwendet“: Der Chat von damals ginge sonst erneut auf und gälte als gelesen.
            Notifier.ACTION_OPEN_CHAT -> if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
                intent.getStringExtra(Notifier.EXTRA_CONVERSATION)?.let {
                    events.trySend(AppEvent.OpenChat(it, intent.getStringExtra(Notifier.EXTRA_THREAD), intent.getStringExtra(Notifier.EXTRA_MESSAGE)))
                }
            }
            Notifier.ACTION_OPEN_FEED -> {
                val author = intent.getStringExtra(Notifier.EXTRA_FEED_AUTHOR) ?: return
                if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) events.trySend(
                    AppEvent.OpenFeed(author, intent.getStringExtra(Notifier.EXTRA_FEED_POST), intent.getStringExtra(Notifier.EXTRA_FEED_ITEM), intent.getStringExtra(Notifier.EXTRA_FEED_ITEM_AUTHOR)),
                )
            }
            Notifier.ACTION_OPEN_STORY -> {
                val author = intent.getStringExtra(Notifier.EXTRA_STORY_AUTHOR) ?: return
                val story = intent.getStringExtra(Notifier.EXTRA_STORY_ID) ?: return
                if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) events.trySend(AppEvent.OpenStory(author, story))
            }
            // Knöpfe „Anrufen“ und „Nachricht“ eines verpassten Anrufs: Anders als beim Antippen der Benachrichtigung selbst
            // nimmt Android sie (samt Zusammenfassung) dabei nicht weg. Zurückgerufen wird nur über den nicht exportierten
            // Alias der eigenen Benachrichtigung (fremde Apps: höchstens der Chat) und nicht aus „Zuletzt verwendet“.
            Notifier.ACTION_MISSED_CALL_BACK, Notifier.ACTION_MISSED_MESSAGE -> {
                val key = intent.getStringExtra(Notifier.EXTRA_CONVERSATION) ?: return
                val launch = MissedCallActions.launch(
                    callButton = intent.action == Notifier.ACTION_MISSED_CALL_BACK,
                    fromNotification = intent.component?.className == Notifier.MISSED_CALL_ALIAS,
                    fromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0,
                )
                if (launch != MissedCallActions.Launch.OPEN_CHAT_ONLY) container.notifier.cancelMissedCall(key)
                if (launch == MissedCallActions.Launch.CALL_BACK) {
                    events.trySend(AppEvent.CallBack(key, intent.getBooleanExtra(Notifier.EXTRA_VIDEO, false), intent.getBooleanExtra(Notifier.EXTRA_GROUP, false)))
                } else {
                    events.trySend(AppEvent.OpenChat(key))
                }
            }
            eu.threedns.meshup.backup.BackupNotifications.ACTION_OPEN_BACKUP ->
                if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) events.trySend(AppEvent.OpenBackup)
            Notifier.ACTION_OPEN_COMMUNITIES -> if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) events.trySend(AppEvent.OpenCommunities)
            ACTION_SOS -> events.trySend(AppEvent.OpenSos)
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> shareKeyOf(intent, relaunched = true)?.let { events.trySend(AppEvent.Share(it)) }
            ACTION_NEW_CHAT -> events.trySend(AppEvent.NewChat)
            ACTION_RELAY_INFO -> if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) events.trySend(AppEvent.RelayInfo)
            ACTION_NEW_STATUS -> events.trySend(AppEvent.NewStatus)
            // „Akku-Optimierung ausschalten“ in der Dienst-Benachrichtigung: gleich der System-Dialog.
            ACTION_BATTERY -> if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) eu.threedns.meshup.mesh.BatteryOptimization.request(this)
            // „Aktualisieren“ aus der Update-Benachrichtigung (nicht beim Wiederöffnen aus „Zuletzt verwendet“).
            eu.threedns.meshup.update.AppUpdater.ACTION_START_UPDATE ->
                if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) (application as MeshUpApp).container.updater.startUpdate()
            Intent.ACTION_VIEW, NfcAdapter.ACTION_NDEF_DISCOVERED -> {
                val data = intent.dataString ?: return
                // Netze über eine Bridge: Kopplungslink (unauffällig, nur wer ihn hat, sieht „Verbundene Netze“).
                if (eu.threedns.meshup.networks.BridgePairing.looksLike(data)) {
                    events.trySend(AppEvent.BridgeLink(data))
                    return
                }
                // Konto aufs neue Handy umziehen (dessen QR-Code, mit der Kamera-App gescannt).
                if (eu.threedns.meshup.devices.MoveCode.looksLike(data)) {
                    events.trySend(AppEvent.MoveLink(data))
                    return
                }
                // Computer oder ein neues Handy koppeln (beides unter Verknüpfte Geräte).
                val phone = eu.threedns.meshup.devices.PairCode.looksLike(data)
                if (DesktopPairing.parse(data) != null || phone) {
                    events.trySend(AppEvent.DesktopLink(data))
                    return
                }
                GroupInvite.parse(data)?.let {
                    events.trySend(AppEvent.JoinLink(it))
                    return
                }
                eu.threedns.meshup.contact.CommunityInvite.parse(data)?.let {
                    events.trySend(AppEvent.CommunityLink(it))
                    return
                }
                val card = ContactCard.parse(data) ?: return
                // Ein NFC-Tag wurde physisch berührt: das zählt als persönlicher Austausch. Nur mit dem Tag selbst – die Aktion
                // allein kann jede App setzen.
                val touched = intent.action == NfcAdapter.ACTION_NDEF_DISCOVERED &&
                    runCatching { androidx.core.content.IntentCompat.getParcelableExtra(intent, NfcAdapter.EXTRA_TAG, android.nfc.Tag::class.java) }.getOrNull() != null
                events.trySend(AppEvent.ContactLink(card, verified = touched))
            }
        }
    }

    companion object {
        /** Notruf auslösen (Verknüpfung am App-Symbol). */
        const val ACTION_SOS = "eu.threedns.meshup.SOS"

        /** Widget: „Neuer Chat“. */
        const val ACTION_NEW_CHAT = "eu.threedns.meshup.NEW_CHAT"

        /** Widget: neuer Status mit der Kamera. */
        const val ACTION_NEW_STATUS = "eu.threedns.meshup.NEW_STATUS"

        /** Dienst-Benachrichtigung: „Mesh-Weiterleitung“ erklärt (In der Nähe). */
        const val ACTION_RELAY_INFO = "eu.threedns.meshup.RELAY_INFO"

        /** Dienst-Benachrichtigung: „Akku-Optimierung ausschalten“. */
        const val ACTION_BATTERY = "eu.threedns.meshup.BATTERY"

        /** Eintrag „Als Status teilen“ im Teilen-Menü (activity-alias im Manifest). */
        const val STATUS_ALIAS = "eu.threedns.meshup.ShareAsStatus"
    }
}

/**
 * [start] ist der unterste Eintrag: die Startseite oder – beim Teilen aus einer anderen App – die
 * Zielauswahl. [onExit] schließt die Activity, wenn von dort zurückgegangen wird. [startLink]: Einrichtung gleich mit
 * „Mit bestehendem Konto verknüpfen“ (nach „Mit anderem Konto verknüpfen“) – zurück geht es zur Begrüßung.
 */
@Composable
private fun AppRoot(
    startOnboarding: Boolean,
    events: Channel<AppEvent>,
    onboardingStep: Int = 0,
    start: NavKey = Home,
    startLink: Boolean = false,
    onExit: () -> Unit = {},
) {
    // Nur der erste Aufruf zählt (wie bisher): Ändert sich danach etwa „eingerichtet“, bleibt der Stapel, wie er ist.
    val initial = when {
        startOnboarding && startLink -> arrayOf<NavKey>(Onboarding, eu.threedns.meshup.ui.nav.LinkAccount(start = true))
        startOnboarding -> arrayOf<NavKey>(Onboarding)
        else -> arrayOf<NavKey>(start)
    }
    val backStack = rememberNavBackStack(*initial)
    val navigator = remember(backStack) { Navigator(backStack, onExit) }
    var pendingCard by remember { mutableStateOf<AppEvent.ContactLink?>(null) }
    var pendingInvite by remember { mutableStateOf<GroupInvite?>(null) }
    var pendingCommunity by remember { mutableStateOf<eu.threedns.meshup.contact.CommunityInvite?>(null) }

    CompositionLocalProvider(LocalNavigator provides navigator) {
        // Widget-Knopf „Status“: gleich die Kamera, danach der Status-Editor.
        val context = LocalContext.current
        val storyPicker = rememberStoryPicker(onError = { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() })
        LaunchedEffect(events) {
            events.receiveAsFlow().collect { event ->
                if (backStack.lastOrNull() == Onboarding) return@collect
                when (event) {
                    is AppEvent.OpenChat -> event.thread?.let { navigator.openThread(event.conversationId, it, event.jumpTo) }
                        ?: navigator.openChat(event.conversationId)
                    is AppEvent.CallBack -> {
                        val request = eu.threedns.meshup.ui.chat.MissedCallBackRequests.post(event.conversationId, event.video, event.group)
                        navigator.openChat(event.conversationId, callBack = request.id)
                    }
                    is AppEvent.ContactLink -> pendingCard = event
                    is AppEvent.JoinLink -> pendingInvite = event.invite
                    is AppEvent.CommunityLink -> pendingCommunity = event.invite
                    is AppEvent.DesktopLink -> navigator.open(LinkedDevices(event.uri))
                    is AppEvent.MoveLink -> navigator.open(eu.threedns.meshup.ui.nav.MoveOut(event.uri))
                    is AppEvent.BridgeLink -> navigator.open(eu.threedns.meshup.ui.nav.Networks(event.uri))
                    AppEvent.OpenBackup -> if (backStack.lastOrNull() !is eu.threedns.meshup.ui.nav.Backup) navigator.open(eu.threedns.meshup.ui.nav.Backup())
                    is AppEvent.OpenFeed -> event.postId?.let { navigator.openFeedThread(event.author, it, event.item, event.itemAuthor) }
                        ?: navigator.open(eu.threedns.meshup.ui.nav.FeedProfile(event.author))
                    is AppEvent.OpenStory -> navigator.open(eu.threedns.meshup.ui.nav.StoryViewer(event.authorKey, storyId = event.storyId))
                    AppEvent.OpenSos -> if (backStack.lastOrNull() != eu.threedns.meshup.ui.nav.Sos) navigator.open(eu.threedns.meshup.ui.nav.Sos)
                    is AppEvent.Share -> navigator.open(event.key)
                    AppEvent.NewChat -> {
                        navigator.resetTo(Home)
                        navigator.open(NewChat())
                    }
                    AppEvent.NewStatus -> {
                        navigator.resetTo(Home)
                        storyPicker.takePhoto()
                    }
                    AppEvent.RelayInfo -> {
                        navigator.resetTo(Home)
                        eu.threedns.meshup.ui.home.HomeRequests.relayInfo.value = true
                    }
                    AppEvent.OpenCommunities -> {
                        navigator.resetTo(Home)
                        eu.threedns.meshup.ui.home.HomeRequests.communities.value = true
                    }
                }
            }
        }

        // Leiste „zurück zum Anruf“ über allen Bildschirmen – außer bei der Einrichtung und auf bildschirmfüllenden Ansichten.
        val top = backStack.lastOrNull()
        val fullScreen = top == Onboarding || top is ImageViewer || top is VideoPlayer || top is eu.threedns.meshup.ui.nav.MediaViewer ||
            top is eu.threedns.meshup.ui.nav.StoryViewer || top is eu.threedns.meshup.ui.nav.StoryEditor || top is eu.threedns.meshup.ui.nav.TextStory ||
                top is eu.threedns.meshup.ui.nav.StoryCollage || top is eu.threedns.meshup.ui.nav.StickerEditor
        OngoingCallScaffold(LocalContainer.current.calls, enabled = !fullScreen) {
            NavDisplay(
                backStack = backStack,
                onBack = { navigator.back() },
                entryDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                    rememberViewModelStoreNavEntryDecorator(),
                    eu.threedns.meshup.ui.nav.rememberTransitionInputGuard(),
                ),
                transitionSpec = {
                    slideInHorizontally(initialOffsetX = { it }) togetherWith slideOutHorizontally(targetOffsetX = { -it / 4 })
                },
                popTransitionSpec = {
                    slideInHorizontally(initialOffsetX = { -it / 4 }) togetherWith slideOutHorizontally(targetOffsetX = { it })
                },
                predictivePopTransitionSpec = {
                    slideInHorizontally(initialOffsetX = { -it / 4 }) togetherWith slideOutHorizontally(targetOffsetX = { it })
                },
                entryProvider = entryProvider {
                    entry<Onboarding> { OnboardingScreen(onboardingStep) }
                    entry<Home> { HomeScreen() }
                    // Gesperrte Chats (data.ChatLocks): alles, was einen Chat zeigt, erst nach dem Entsperren.
                    entry<Chat> { eu.threedns.meshup.ui.chatlock.ChatLockGate(it.conversationId) { ChatScreen(it.conversationId, it.search, it.jumpTo, it.share, it.callBack) } }
                    // Threads (data.Threads): der Unterchat ist derselbe Chat-Bildschirm mit der Wurzel; dazu die Liste der Threads.
                    entry<eu.threedns.meshup.ui.nav.ChatThread> {
                        eu.threedns.meshup.ui.chatlock.ChatLockGate(it.conversationId) { ChatScreen(it.conversationId, jumpTo = it.jumpTo, threadRoot = it.root) }
                    }
                    entry<eu.threedns.meshup.ui.nav.ChatThreads> { eu.threedns.meshup.ui.chatlock.ChatLockGate(it.conversationId) { eu.threedns.meshup.ui.chat.ThreadsScreen(it.conversationId) } }
                    entry<ContactInfo> { eu.threedns.meshup.ui.chatlock.ChatLockGate(it.key) { ContactInfoScreen(it.key) } }
                    entry<GroupInfo> { eu.threedns.meshup.ui.chatlock.ChatLockGate(it.groupId) { GroupInfoScreen(it.groupId) } }
                    entry<eu.threedns.meshup.ui.nav.ArchivedChats> { eu.threedns.meshup.ui.home.ArchivedChatsScreen() }
                    entry<eu.threedns.meshup.ui.nav.ChatListEdit> { eu.threedns.meshup.ui.home.ChatListEditScreen(it.listId, it.preselect) }
                    entry<eu.threedns.meshup.ui.nav.ChatListOrder> { eu.threedns.meshup.ui.home.ChatListOrderScreen() }
                    entry<eu.threedns.meshup.ui.nav.LockedChats> { eu.threedns.meshup.ui.chatlock.ChatLockGate(null) { eu.threedns.meshup.ui.chatlock.LockedChatsScreen() } }
                    entry<eu.threedns.meshup.ui.nav.ChatWallpaper> { eu.threedns.meshup.ui.chatlock.ChatLockGate(it.conversationId) { eu.threedns.meshup.ui.chat.ChatWallpaperScreen(it.conversationId, it.title) } }
                    entry<NewChat> { NewChatScreen(it.forCall) }
                    entry<SelectMembers> { SelectMembersScreen(it.addToGroup, it.preselected, it.community) }
                    entry<eu.threedns.meshup.ui.nav.NewBroadcast> { eu.threedns.meshup.ui.broadcast.NewBroadcastScreen(it.editId) }
                    entry<eu.threedns.meshup.ui.nav.BroadcastInfo> { eu.threedns.meshup.ui.chatlock.ChatLockGate(it.broadcastId) { eu.threedns.meshup.ui.broadcast.BroadcastInfoScreen(it.broadcastId) } }
                    entry<AddContact> { AddContactScreen(it.scan, it.verifyKey) }
                    entry<Settings> { SettingsScreen() }
                    entry<EditProfile> { EditProfileScreen() }
                    entry<ImageViewer> { eu.threedns.meshup.ui.chatlock.MessageLockGate(it.messageId) { ImageViewerScreen(it.path, it.title, it.messageId) } }
                    entry<VideoPlayer> { eu.threedns.meshup.ui.chatlock.MessageLockGate(it.messageId) { VideoPlayerScreen(it.fileId, it.title, it.messageId) } }
                    entry<eu.threedns.meshup.ui.nav.PdfViewer> { eu.threedns.meshup.ui.chatlock.MessageLockGate(it.messageId) { eu.threedns.meshup.ui.chat.PdfViewerScreen(it.path, it.title, it.fileId, it.messageId) } }
                    entry<Forward> { ForwardScreen(it.messageIds, it.from) }
                    entry<MediaGallery> { eu.threedns.meshup.ui.chatlock.ChatLockGate(it.conversationId) { MediaGalleryScreen(it.conversationId, it.title) } }
                    entry<eu.threedns.meshup.ui.nav.ManageStorage> { eu.threedns.meshup.ui.storage.ManageStorageScreen() }
                    entry<eu.threedns.meshup.ui.nav.StorageMedia> {
                        // Medien eines gesperrten Chats erst nach dem Entsperren.
                        val chat = (eu.threedns.meshup.storage.StorageFilter.decode(it.filter) as? eu.threedns.meshup.storage.StorageFilter.Chat)?.conversationId
                        if (chat == null) {
                            eu.threedns.meshup.ui.storage.StorageMediaScreen(it.filter, it.title)
                        } else {
                            eu.threedns.meshup.ui.chatlock.ChatLockGate(chat) { eu.threedns.meshup.ui.storage.StorageMediaScreen(it.filter, it.title) }
                        }
                    }
                    entry<eu.threedns.meshup.ui.nav.Starred> {
                        val chat = it.conversationId
                        if (chat == null) eu.threedns.meshup.ui.chat.StarredMessagesScreen(null) else eu.threedns.meshup.ui.chatlock.ChatLockGate(chat) { eu.threedns.meshup.ui.chat.StarredMessagesScreen(chat) }
                    }
                    entry<eu.threedns.meshup.ui.nav.MessageInfo> { eu.threedns.meshup.ui.chatlock.ChatLockGate(it.conversationId) { eu.threedns.meshup.ui.chat.MessageInfoScreen(it.conversationId, it.messageId) } }
                    entry<eu.threedns.meshup.ui.nav.MediaViewer> { eu.threedns.meshup.ui.chatlock.ChatLockGate(it.conversationId) { eu.threedns.meshup.ui.chat.MediaViewerScreen(it.conversationId, it.messageId) } }
                    entry<eu.threedns.meshup.ui.nav.StoryViewer> { eu.threedns.meshup.ui.stories.StoryViewerScreen(it.authorKey, it.queue, it.storyId, it.before) }
                    entry<eu.threedns.meshup.ui.nav.StoryShare> { eu.threedns.meshup.ui.stories.StoryShareScreen(it.storyId) }
                    entry<eu.threedns.meshup.ui.nav.StoryForward> { eu.threedns.meshup.ui.stories.StoryForwardScreen(it.storyId) }
                    entry<eu.threedns.meshup.ui.nav.FeedCompose> { eu.threedns.meshup.ui.feed.FeedComposeScreen(it) }
                    entry<eu.threedns.meshup.ui.nav.FeedThread> { eu.threedns.meshup.ui.feed.FeedThreadScreen(it.author, it.id) }
                    entry<eu.threedns.meshup.ui.nav.FeedProfile> { eu.threedns.meshup.ui.feed.FeedProfileScreen(it.key) }
                    entry<eu.threedns.meshup.ui.nav.FeedPeople> { eu.threedns.meshup.ui.feed.FeedPeopleScreen() }
                    entry<eu.threedns.meshup.ui.nav.FeedSettings> { eu.threedns.meshup.ui.feed.FeedSettingsScreen() }
                    entry<eu.threedns.meshup.ui.nav.FeedTag> { eu.threedns.meshup.ui.feed.FeedTagScreen(it.tag) }
                    entry<eu.threedns.meshup.ui.nav.FeedImageViewer> { eu.threedns.meshup.ui.feed.FeedImageViewerScreen(it.paths, it.start, it.title, it.files) }
                    entry<eu.threedns.meshup.ui.nav.StoryCollage> { eu.threedns.meshup.ui.stories.StoryCollageScreen(it.uris) }
                    entry<eu.threedns.meshup.ui.nav.StoryEditor> { eu.threedns.meshup.ui.stories.StoryEditorScreen(it.uri, it.video, it.queue, it.caption) }
                    entry<eu.threedns.meshup.ui.nav.TextStory> { eu.threedns.meshup.ui.stories.StoryEditorScreen(canvasText = it.text) }
                    entry<eu.threedns.meshup.ui.nav.StickerEditor> { eu.threedns.meshup.ui.chat.StickerEditorScreen(it.uri, it.conversationId, it.replyTo, it.thread) }
                    entry<eu.threedns.meshup.ui.nav.StoryPrivacySettings> { eu.threedns.meshup.ui.stories.StoryPrivacyScreen() }
                    entry<Privacy> { PrivacyScreen() }
                    entry<eu.threedns.meshup.ui.nav.DiscoverySettings> { eu.threedns.meshup.ui.discovery.DiscoveryScreen() }
                    entry<SettingsPage> { SettingsPageScreen(it.page) }
                    entry<LinkedDevices> { LinkedDevicesScreen(it.pairUri) }
                    entry<eu.threedns.meshup.ui.nav.Networks> { eu.threedns.meshup.ui.networks.NetworksScreen(it.pairUri) }
                    entry<eu.threedns.meshup.ui.nav.NetLogin> { eu.threedns.meshup.ui.networks.NetLoginScreen(it.bridgeKey, it.network, it.flow, it.override) }
                    entry<eu.threedns.meshup.ui.nav.NetInfo> { eu.threedns.meshup.ui.chatlock.ChatLockGate(it.id) { eu.threedns.meshup.ui.networks.NetInfoScreen(it.id) } }
                    entry<eu.threedns.meshup.ui.nav.NetAddMembers> { eu.threedns.meshup.ui.chatlock.ChatLockGate(it.chatId) { eu.threedns.meshup.ui.networks.NetAddMembersScreen(it.chatId) } }
                    // Communitys (ui.communities): Seite, neue Community, Gruppen hinzufügen bzw. neu erstellen.
                    entry<eu.threedns.meshup.ui.nav.Community> { eu.threedns.meshup.ui.communities.CommunityScreen(it.id) }
                    entry<eu.threedns.meshup.ui.nav.NewCommunity> { eu.threedns.meshup.ui.communities.NewCommunityScreen() }
                    entry<eu.threedns.meshup.ui.nav.CommunityAddGroups> { eu.threedns.meshup.ui.communities.CommunityAddGroupsScreen(it.id) }
                    entry<eu.threedns.meshup.ui.nav.CommunityMembers> { eu.threedns.meshup.ui.communities.CommunityMembersScreen(it.id) }
                    entry<eu.threedns.meshup.ui.nav.NewCommunityGroup> { eu.threedns.meshup.ui.communities.NewCommunityGroupScreen(it.id) }
                    entry<eu.threedns.meshup.ui.nav.LinkAccount> { eu.threedns.meshup.ui.onboarding.LinkAccountScreen(it.start) }
                    entry<eu.threedns.meshup.ui.nav.MoveOut> { eu.threedns.meshup.ui.settings.MoveOutScreen(it.uri) }
                    entry<eu.threedns.meshup.ui.nav.MoveIn> { eu.threedns.meshup.ui.onboarding.MoveInScreen() }
                    entry<eu.threedns.meshup.ui.nav.AccountTransfer> { eu.threedns.meshup.ui.settings.AccountTransferScreen(it.restoreOnly) }
                    entry<eu.threedns.meshup.ui.nav.Backup> { eu.threedns.meshup.ui.settings.BackupScreen(it.restoreOnly) }
                    entry<SendLocation> { eu.threedns.meshup.ui.chatlock.ChatLockGate(it.conversationId) { SendLocationScreen(it.conversationId, it.thread) } }
                    entry<eu.threedns.meshup.ui.nav.ShareContacts> { eu.threedns.meshup.ui.chatlock.ChatLockGate(it.conversationId) { eu.threedns.meshup.ui.cards.ShareContactsScreen(it.conversationId, it.thread) } }
                    entry<eu.threedns.meshup.ui.nav.ShareEvent> { eu.threedns.meshup.ui.chatlock.ChatLockGate(it.conversationId) { eu.threedns.meshup.ui.cards.ShareEventScreen(it.conversationId, it.thread) } }
                    entry<LocationView> { eu.threedns.meshup.ui.chatlock.MessageLockGate(it.messageId) { LocationViewScreen(it.messageId) } }
                    entry<eu.threedns.meshup.ui.nav.Sos> { eu.threedns.meshup.ui.sos.SosScreen() }
                    entry<eu.threedns.meshup.ui.nav.SosAlert> { eu.threedns.meshup.ui.sos.SosAlertScreen(it.id) }
                    entry<eu.threedns.meshup.ui.nav.EmergencySettings> { eu.threedns.meshup.ui.sos.EmergencySettingsScreen() }
                    // Direct Share in einen gesperrten Chat: erst entsperren.
                    entry<Share> {
                        val target = it.target
                        if (target == null) ShareScreen(it.session, it.status, null) else eu.threedns.meshup.ui.chatlock.ChatLockGate(target) { ShareScreen(it.session, it.status, target) }
                    }
                },
            )
        }
        // Mehrgeräte: Dieses Zweitgerät wurde am Hauptgerät entfernt.
        eu.threedns.meshup.ui.settings.DeviceRemovedDialog()
        // Mehrgeräte Phase 8: Hauptgerät werden, Neustart nach dem Rollenwechsel, „nicht mehr Hauptgerät“.
        eu.threedns.meshup.ui.settings.HandoverDialogs()
        // Dauer-Dienst an, aber wieder akku-optimiert: einmal nachfragen.
        if (backStack.lastOrNull() != Onboarding) eu.threedns.meshup.ui.settings.BatteryPromptDialog()
        pendingInvite?.let { invite ->
            JoinGroupDialog(
                invite = invite,
                onDismiss = { pendingInvite = null },
                onJoined = { id ->
                    pendingInvite = null
                    navigator.openChat(id)
                },
            )
        }
        pendingCommunity?.let { invite ->
            eu.threedns.meshup.ui.contacts.JoinCommunityDialog(
                invite = invite,
                onDismiss = { pendingCommunity = null },
                onJoined = { id ->
                    pendingCommunity = null
                    navigator.openChat(id)
                },
            )
        }
        val appContainer = eu.threedns.meshup.ui.nav.LocalContainer.current
        pendingCard?.let { event ->
            ConfirmContactDialog(
                card = event.card,
                verified = event.verified,
                onDismiss = { pendingCard = null },
                onOpened = { id ->
                    pendingCard = null
                    if (event.card.follow) {
                        // „Folge mir“-Link: gleich folgen und seinen Feed zeigen statt den Chat.
                        appContainer.appScope.launch { runCatching { appContainer.feeds.follow(event.card.key) } }
                        navigator.open(eu.threedns.meshup.ui.nav.FeedProfile(event.card.key))
                    } else {
                        navigator.openChat(id)
                    }
                },
            )
        }
    }
}
