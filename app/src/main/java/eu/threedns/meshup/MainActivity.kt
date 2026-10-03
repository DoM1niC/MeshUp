package eu.threedns.meshup

import android.content.Intent
import android.nfc.NfcAdapter
import android.os.Build
import android.os.Bundle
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
import eu.threedns.meshup.contact.ContactCard
import eu.threedns.meshup.contact.GroupInvite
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

/** Was von außen hereinkommt: Benachrichtigung, Einladungslink, NFC-Tag. */
sealed interface AppEvent {
    data class OpenChat(val conversationId: String) : AppEvent
    data class ContactLink(val card: ContactCard, val verified: Boolean) : AppEvent
    data class JoinLink(val invite: GroupInvite) : AppEvent
    data class DesktopLink(val uri: String) : AppEvent

    /** Benachrichtigung eines automatischen Backups angetippt. */
    data object OpenBackup : AppEvent

    /** Notruf auslösen (Verknüpfung am App-Symbol, Benachrichtigung des eigenen Notrufs). */
    data object OpenSos : AppEvent

    /** Einen empfangenen Notruf ansehen. */
    data class OpenSosAlert(val id: String) : AppEvent
}

class MainActivity : ComponentActivity() {
    private val events = Channel<AppEvent>(Channel.BUFFERED)
    private val container: AppContainer get() = (application as MeshUpApp).container

    /** App-Sperre an: Inhalt nicht in „Zuletzt verwendet“ zeigen. */
    private var hideInRecents = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = container
        if (savedInstanceState == null) handle(intent)
        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle()
            val locked by container.appLock.locked.collectAsStateWithLifecycle()
            MeshUpTheme(settings.theme, accent = settings.accentColor, dynamic = settings.dynamicColor) {
                CompositionLocalProvider(LocalContainer provides container) {
                    // Nach dem Wiederherstellen eines Kontos fehlen die Berechtigungen auf diesem Gerät.
                    val restored = remember { eu.threedns.meshup.backup.AccountBackup.needsPermissions(this@MainActivity) }
                    LockableContent(locked) {
                        AppRoot(startOnboarding = !settings.onboarded || restored, events = events, onboardingStep = if (restored) 2 else 0)
                    }
                    if (locked) LockScreen(container.appLock)
                }
            }
        }
        lifecycleScope.launch {
            container.settings.settings.map { it.appLock }.distinctUntilChanged().collect { on ->
                hideInRecents = on
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(!on)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        // Vor Android 13 entsteht das Vorschaubild für „Zuletzt verwendet“ beim Verlassen – dann geschützt.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && hideInRecents) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onResume() {
        super.onResume()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    /**
     * Jeder Start einer Activity von hier aus (auch startActivity und Activity-Result-Launcher) läuft hier
     * durch: Galerie, Kamera oder Teilen sind ein Abstecher, nach dem die App-Sperre nicht gleich greift.
     */
    @Suppress("OVERRIDE_DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        if (intent.component?.packageName != packageName) container.appLock.onExternalLaunch()
        super.startActivityForResult(intent, requestCode, options)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    companion object {
        const val ACTION_SOS = "eu.threedns.meshup.SOS"
        const val ACTION_SOS_ALERT = "eu.threedns.meshup.SOS_ALERT"
        const val EXTRA_SOS_ID = "sos_id"
    }

    private fun handle(intent: Intent?) {
        intent ?: return
        when (intent.action) {
            Notifier.ACTION_OPEN_CHAT -> intent.getStringExtra(Notifier.EXTRA_CONVERSATION)?.let {
                events.trySend(AppEvent.OpenChat(it))
            }
            eu.threedns.meshup.backup.BackupNotifications.ACTION_OPEN_BACKUP ->
                if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) events.trySend(AppEvent.OpenBackup)
            ACTION_SOS -> events.trySend(AppEvent.OpenSos)
            ACTION_SOS_ALERT -> intent.getStringExtra(EXTRA_SOS_ID)?.let { events.trySend(AppEvent.OpenSosAlert(it)) }
            // „Aktualisieren“ aus der Update-Benachrichtigung (nicht beim Wiederöffnen aus „Zuletzt verwendet“).
            eu.threedns.meshup.update.AppUpdater.ACTION_START_UPDATE ->
                if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) (application as MeshUpApp).container.updater.startUpdate()
            Intent.ACTION_VIEW, NfcAdapter.ACTION_NDEF_DISCOVERED -> {
                val data = intent.dataString ?: return
                if (DesktopPairing.parse(data) != null) {
                    events.trySend(AppEvent.DesktopLink(data))
                    return
                }
                GroupInvite.parse(data)?.let {
                    events.trySend(AppEvent.JoinLink(it))
                    return
                }
                val card = ContactCard.parse(data) ?: return
                // Ein NFC-Tag wurde physisch berührt: das zählt als persönlicher Austausch.
                events.trySend(AppEvent.ContactLink(card, verified = intent.action == NfcAdapter.ACTION_NDEF_DISCOVERED))
            }
        }
    }
}

@Composable
private fun AppRoot(startOnboarding: Boolean, events: Channel<AppEvent>, onboardingStep: Int = 0) {
    val backStack = rememberNavBackStack(if (startOnboarding) Onboarding else Home)
    val navigator = remember(backStack) { Navigator(backStack) }
    var pendingCard by remember { mutableStateOf<AppEvent.ContactLink?>(null) }
    var pendingInvite by remember { mutableStateOf<GroupInvite?>(null) }

    LaunchedEffect(events) {
        events.receiveAsFlow().collect { event ->
            if (backStack.lastOrNull() == Onboarding) return@collect
            when (event) {
                is AppEvent.OpenChat -> navigator.openChat(event.conversationId)
                is AppEvent.ContactLink -> pendingCard = event
                is AppEvent.JoinLink -> pendingInvite = event.invite
                is AppEvent.DesktopLink -> navigator.open(LinkedDevices(event.uri))
                AppEvent.OpenBackup -> if (backStack.lastOrNull() !is eu.threedns.meshup.ui.nav.Backup) navigator.open(eu.threedns.meshup.ui.nav.Backup())
                AppEvent.OpenSos -> if (backStack.lastOrNull() != eu.threedns.meshup.ui.nav.Sos) navigator.open(eu.threedns.meshup.ui.nav.Sos)
                is AppEvent.OpenSosAlert -> navigator.open(eu.threedns.meshup.ui.nav.SosAlert(event.id))
            }
        }
    }

    CompositionLocalProvider(LocalNavigator provides navigator) {
        NavDisplay(
            backStack = backStack,
            onBack = { navigator.back() },
            entryDecorators = listOf(
                rememberSaveableStateHolderNavEntryDecorator(),
                rememberViewModelStoreNavEntryDecorator(),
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
                entry<Chat> { ChatScreen(it.conversationId, it.search, it.jumpTo) }
                entry<ContactInfo> { ContactInfoScreen(it.key) }
                entry<GroupInfo> { GroupInfoScreen(it.groupId) }
                entry<NewChat> { NewChatScreen(it.forCall) }
                entry<SelectMembers> { SelectMembersScreen(it.addToGroup, it.preselected) }
                entry<AddContact> { AddContactScreen(it.scan, it.verifyKey) }
                entry<Settings> { SettingsScreen() }
                entry<EditProfile> { EditProfileScreen() }
                entry<ImageViewer> { ImageViewerScreen(it.path, it.title, it.messageId) }
                entry<VideoPlayer> { VideoPlayerScreen(it.fileId, it.title, it.messageId) }
                entry<Forward> { ForwardScreen(it.messageIds, it.from) }
                entry<MediaGallery> { MediaGalleryScreen(it.conversationId, it.title) }
                entry<eu.threedns.meshup.ui.nav.Starred> { eu.threedns.meshup.ui.chat.StarredMessagesScreen(it.conversationId) }
                entry<eu.threedns.meshup.ui.nav.MediaViewer> { eu.threedns.meshup.ui.chat.MediaViewerScreen(it.conversationId, it.messageId) }
                entry<eu.threedns.meshup.ui.nav.StoryViewer> { eu.threedns.meshup.ui.stories.StoryViewerScreen(it.authorKey, it.queue) }
                entry<eu.threedns.meshup.ui.nav.StoryEditor> { eu.threedns.meshup.ui.stories.StoryEditorScreen(it.uri, it.video) }
                entry<eu.threedns.meshup.ui.nav.TextStory> { eu.threedns.meshup.ui.stories.TextStoryScreen() }
                entry<eu.threedns.meshup.ui.nav.StoryPrivacySettings> { eu.threedns.meshup.ui.stories.StoryPrivacyScreen() }
                entry<Privacy> { PrivacyScreen() }
                entry<eu.threedns.meshup.ui.nav.DiscoverySettings> { eu.threedns.meshup.ui.discovery.DiscoveryScreen() }
                entry<SettingsPage> { SettingsPageScreen(it.page) }
                entry<LinkedDevices> { LinkedDevicesScreen(it.pairUri) }
                entry<eu.threedns.meshup.ui.nav.AccountTransfer> { eu.threedns.meshup.ui.settings.AccountTransferScreen(it.restoreOnly) }
                entry<eu.threedns.meshup.ui.nav.Backup> { eu.threedns.meshup.ui.settings.BackupScreen(it.restoreOnly) }
                entry<SendLocation> { SendLocationScreen(it.conversationId) }
                entry<LocationView> { LocationViewScreen(it.messageId) }
                entry<eu.threedns.meshup.ui.nav.Sos> { eu.threedns.meshup.ui.sos.SosScreen() }
                entry<eu.threedns.meshup.ui.nav.SosAlert> { eu.threedns.meshup.ui.sos.SosAlertScreen(it.id) }
                entry<eu.threedns.meshup.ui.nav.EmergencySettings> { eu.threedns.meshup.ui.sos.EmergencySettingsScreen() }
            },
        )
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
        pendingCard?.let { event ->
            ConfirmContactDialog(
                card = event.card,
                verified = event.verified,
                onDismiss = { pendingCard = null },
                onOpened = { id ->
                    pendingCard = null
                    navigator.openChat(id)
                },
            )
        }
    }
}
