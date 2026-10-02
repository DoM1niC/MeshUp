package eu.threedns.meshup

import android.app.Application
import android.content.pm.ApplicationInfo
import android.util.Log
import eu.threedns.meshup.contact.ContactCard
import eu.threedns.meshup.audio.VoiceMediaSession
import eu.threedns.meshup.audio.VoicePlayer
import eu.threedns.meshup.audio.VoiceRecorder
import eu.threedns.meshup.call.CallManager
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.AppPresence
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.Identities
import eu.threedns.meshup.data.IdentityStore
import eu.threedns.meshup.data.IncomingHandler
import eu.threedns.meshup.data.MediaFiles
import eu.threedns.meshup.data.Outbox
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.files.MediaCompressor
import eu.threedns.meshup.files.MediaExport
import eu.threedns.meshup.data.shortIdOf
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.mesh.MeshService
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.transport.BleTransport
import eu.threedns.meshup.mesh.transport.RelayTransport
import eu.threedns.meshup.mesh.transport.TcpTransport
import eu.threedns.meshup.notifications.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import eu.threedns.meshup.desktop.DesktopBridge

/** Handgemachte Abhängigkeiten — überschaubar genug ohne DI-Framework. */
class AppContainer(val app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Versiegelt Schlüssel mit dem Android Keystore (auch für die Kontoübertragung). */
    val identityStore = IdentityStore(app)
    val identity: KeyPair = identityStore.loadOrCreate()
    val myKey: String = identity.publicKey.toHex()
    val myShortId: String = shortIdOf(identity.publicKey)

    val db: AppDatabase = AppDatabase.create(app)
    val settings = SettingsRepository(app, appScope)
    val media = MediaFiles(app)
    val notifier = Notifier(app, db, settings)

    /** Gerade geöffneter Chat — dort gibt es keine Benachrichtigung, sondern sofort „gelesen". */
    val activeConversation = MutableStateFlow<String?>(null)

    val identities = Identities(identity, db, identityStore)

    private lateinit var engineRef: MeshEngine
    val outbox = Outbox(db, identity, settings, media) { engineRef }
    val compressor = MediaCompressor(app)
    val mediaExport = MediaExport(app)
    private lateinit var transfersRef: FileTransfers
    val repository = ChatRepository(db, identities, settings, media, outbox, compressor, mediaExport) { transfersRef }

    /** App geöffnet? Daraus wird „online“ bei anderen. */
    val presence = AppPresence(settings, appScope)
    private val incoming = IncomingHandler(db, repository, settings, media, outbox, notifier, activeConversation, { transfersRef }, presence)

    val engine: MeshEngine = MeshEngine(identity, db, incoming) { kind ->
        val s = settings.settings.value
        when (kind) {
            TransportKind.BLUETOOTH -> s.bluetoothEnabled
            TransportKind.RELAY -> s.meshNodesEnabled
            else -> s.lanEnabled
        }
    }.also { engineRef = it }

    val transfers = FileTransfers(app, db, engine).also { transfersRef = it }

    val tcp = TcpTransport(app, engine) { settings.settings.value.manualPeers }
    val ble = BleTransport(app, engine)

    /** Mesh-Nodes: Kontakte über das Internet erreichen, wenn WLAN und Bluetooth nicht reichen. */
    val relay = RelayTransport(
        identity,
        engine,
        nodes = { settings.settings.value.meshNodes.toList() },
        watchKeys = db.contacts().observeRelayWatch()
            .map { keys -> keys.filterNot { identities.isMine(it) }.toSet() }
            .distinctUntilChanged(),
        wanted = db.envelopes().observeOwnRecipients().map { it.toSet() }.distinctUntilChanged(),
    )

    val voicePlayer = VoicePlayer(app)
    val voiceSession = VoiceMediaSession(app, voicePlayer, repository, settings)
    val voiceRecorder = VoiceRecorder(app, media)
    val calls = CallManager(app, engine, repository, settings, notifier, voicePlayer)
    val desktop = DesktopBridge(app, identity, settings, repository, db, engine, myShortId)
    val controller = MeshController(this)

    init {
        // Pseudonyme vor dem ersten Verbindungsaufbau kennen, sonst würden an sie
        // adressierte Umschläge als fremde weitergeleitet statt geöffnet.
        identities.onIdentity = { engine.addIdentity(it) }
        runBlocking { identities.load() }
        engine.registerTransport(tcp)
        engine.registerTransport(ble)
        engine.registerTransport(relay)
        desktop.start()
        appScope.launch {
            settings.settings
                .map { listOf(it.lanEnabled, it.bluetoothEnabled, it.relayEnabled, it.meshNodesEnabled) }
                .distinctUntilChanged()
                .drop(1)
                .collect { engine.applyTransportSettings() }
        }
        appScope.launch {
            settings.settings.map { it.meshNodes }.distinctUntilChanged().drop(1)
                .collect { engine.restartTransport(TransportKind.RELAY) }
        }
        voicePlayer.onStarted = { id -> appScope.launch { repository.markPlayed(id) } }
        // Datenschutz geändert: verbundene Geräte sehen das sofort, nicht erst beim nächsten Verbinden.
        appScope.launch {
            settings.settings
                .map { it.lastSeenVisibility to it.onlineVisibility }
                .distinctUntilChanged()
                .drop(1)
                .collect { engine.broadcastPresence() }
        }
        appScope.launch {
            settings.settings
                .map { it.profilePhotoVisibility to it.aboutVisibility }
                .distinctUntilChanged()
                .drop(1)
                .collect { runCatching { repository.onProfilePrivacyChanged() }.onFailure { Log.w("MeshUp", "Profil nach Datenschutz-Änderung", it) } }
        }
        // Selbstlöschende Nachrichten: solange der Prozess lebt (Vordergrunddienst), regelmäßig aufräumen.
        appScope.launch {
            while (true) {
                runCatching { repository.deleteExpired() }.onFailure { Log.w("MeshUp", "Aufräumen abgelaufener Nachrichten", it) }
                delay(30_000)
            }
        }
        // Entwicklerhilfe: eigene Kontaktkarte im Log (nur Debug-Builds), z. B. für Tests per Deep-Link.
        if (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            appScope.launch {
                settings.profile.map { it.name }.distinctUntilChanged().collect { name ->
                    Log.i("MeshUp", "Kontaktkarte: ${ContactCard(myKey, name).toUri()}")
                }
            }
        }
    }
}

/** Wann die Engine läuft: im Vordergrund immer, im Hintergrund nur wenn erlaubt. */
class MeshController(private val c: AppContainer) {
    fun onAppForeground() {
        if (c.presence.set(true)) c.engine.broadcastPresence()
        if (!c.settings.settings.value.onboarded) return
        if (!MeshService.start(c.app)) c.engine.start()
        // Laufende Live-Standorte nach einem Neustart des Prozesses wieder aufnehmen.
        c.appScope.launch {
            if (c.repository.ownLiveLocations().isNotEmpty()) eu.threedns.meshup.location.LiveLocationService.start(c.app)
        }
    }

    fun onAppBackground() {
        if (c.presence.set(false)) c.engine.broadcastPresence()
        if (c.settings.settings.value.runInBackground) return
        if (c.calls.state.value != null) return
        MeshService.stop(c.app)
        c.engine.stop()
    }

    fun onBoot() {
        val s = c.settings.settings.value
        if (s.onboarded && s.runInBackground) MeshService.start(c.app)
    }
}
