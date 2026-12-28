package eu.threedns.meshup.mesh

import android.os.SystemClock
import android.util.Log
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.EnvelopeEntity
import eu.threedns.meshup.data.db.ExpiredEnvelope
import eu.threedns.meshup.data.db.TombstoneEntity
import eu.threedns.meshup.data.shortIdOf
import eu.threedns.meshup.mesh.link.DuplexStream
import eu.threedns.meshup.mesh.link.Frame
import eu.threedns.meshup.mesh.link.FrameType
import eu.threedns.meshup.mesh.link.SecureLink
import eu.threedns.meshup.mesh.protocol.CallSignal
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Envelope
import eu.threedns.meshup.mesh.protocol.EnvelopeCrypto
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.LinkProfile
import eu.threedns.meshup.mesh.protocol.RadioSignal
import eu.threedns.meshup.mesh.protocol.TypingSignal
import eu.threedns.meshup.mesh.protocol.AboutSignal
import eu.threedns.meshup.mesh.protocol.PresenceSignal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Uhr der Lebenszeichen: läuft im Tiefschlaf weiter und springt nicht, wenn jemand die Uhrzeit stellt. */
private fun clock(): Long = SystemClock.elapsedRealtime()

/** Bisher im Tiefschlaf verbrachte Zeit – steigt sie zwischen zwei Prüfungen, hat das Handy geschlafen. */
private fun deepSleepMs(): Long = SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()

/** Was die Engine von der App-Logik braucht (Datenbank, Benachrichtigungen …). */
interface MeshCallbacks {
    fun currentHello(): Hello
    /** Profil für ein direkt verbundenes Gerät — je nach Datenschutz mit oder ohne Bild und Info. */
    suspend fun linkProfile(peerKey: String): LinkProfile
    fun relayEnabled(): Boolean
    fun relayLimitBytes(): Long

    /** [device] = Geräteschlüssel der Gegenseite. false = Verbindung ablehnen (z. B. blockiert). */
    suspend fun onPeerConnected(device: String, hello: Hello): Boolean
    suspend fun onPeerDisconnected(key: String)
    suspend fun onPeerProfile(device: String, profile: LinkProfile)
    /** Eigener Online-Status für ein direkt verbundenes Gerät — je nach Datenschutz; null = nichts senden. */
    suspend fun presenceFor(peerKey: String): PresenceSignal?

    /** Eigene Info für ein direkt verbundenes Gerät (FrameType.ABOUT) — je nach Datenschutz, nie an Blockierte. */
    suspend fun aboutFor(peerKey: String): AboutSignal = AboutSignal(hidden = true)

    /** Info der Gegenseite nach dem Handshake (FrameType.ABOUT). */
    suspend fun onPeerAbout(device: String, about: AboutSignal) = Unit
    /** Online-Status der Gegenseite; [lastActive] in eigener Uhrzeit, 0 = verborgen. */
    suspend fun onPeerPresence(key: String, active: Boolean, lastActive: Long)
    /** Profilbild oder Banner der Gegenseite fehlt oder ist veraltet. */
    suspend fun needsProfileMedia(device: String, avatarHash: String?, bannerHash: String?): Boolean

    /**
     * [senderDevice] = Geräteschlüssel des Absenders (auf dessen Hauptgerät zugleich sein Konto),
     * [recipient] = welche eigene Identität angeschrieben wurde (dieses Gerät oder ein Pseudonym),
     * [arrival] = wie der Umschlag hier ankam (Zustellweg für den Absender) und wann er abläuft (Mehrgeräte: so lange
     * lebt auch, was das Hauptgerät weiterreicht).
     */
    suspend fun onEnvelopeOpened(senderDevice: String, payload: ByteArray, recipient: String, arrival: EnvelopeArrival)

    /**
     * Eigener Umschlag ist über [via] hinaus: [direct] = an das Gerät, an das er adressiert ist, sonst an ein anderes
     * zum Weiterreichen; [hops] = sein Startwert (siehe Outbox).
     */
    suspend fun onEnvelopeSent(envelopeId: String, via: TransportKind, direct: Boolean, hops: Int)
    suspend fun onEnvelopeDelivered(envelopeId: String)
    suspend fun onEnvelopesExpired(envelopes: List<ExpiredEnvelope>)

    /**
     * Schlüssel anonymer Gruppenmitglieder (Pseudonyme), deren Gerät wir nicht kennen – nur Umschläge an sie bietet das Inventar
     * über Verbindungen an, die nicht in der Nähe sind ([InventoryRules]).
     */
    suspend fun hiddenRecipients(): Set<String> = emptySet()
}

/**
 * Ein direkt verbundenes Gerät. [key] ist sein Geräteschlüssel; [account] das Konto dahinter (Mehrgeräte: auf
 * Hauptgeräten D0 = A derselbe Schlüssel) – danach richten sich Kontakt, Chat und Anzeige.
 */
data class ConnectedPeer(
    val key: String,
    val shortId: String,
    val name: String,
    val about: String,
    val transport: TransportKind,
    val address: String,
    val since: Long,
    val relay: Boolean,
    val account: String = key,
    /** Nennt sich Zweitgerät eines Kontos (Hello.account) – zugeordnet erst mit dessen geprüfter Liste. */
    val secondary: Boolean = false,
)

/**
 * Wie ein Umschlag ankam: über [via] von einem Gerät, das der Absender selbst ist ([fromSender]) oder ihn
 * weitergereicht hat; [hops] = Weiterreichungen im Kopf (samt zufälligem Startwert des Absenders). [mailbox] = aus dem
 * Postfach eines Mesh-Nodes abgeholt ([MeshEngine.receiveFromMailbox]); dann trägt [ack] das Quittungsgeheimnis, das der
 * Zustellweg dem Absender mitbringt (er ist ja nicht verbunden).
 */
@Suppress("ArrayInDataClass")
data class EnvelopeArrival(
    val envelopeId: String,
    val via: TransportKind,
    val fromSender: Boolean,
    val hops: Int,
    val expiresAt: Long = 0,
    val mailbox: Boolean = false,
    val ack: ByteArray? = null,
    /** Sammel-Ablage: der Blob, der mit dem Umschlag aus dem Postfach kam (Payload.Shared, mesh.SharedContent). */
    val blob: ByteArray? = null,
)

/** Was mit einem Umschlag aus dem Postfach geschieht ([MeshEngine.receiveFromMailbox]): bestätigen (der Node löscht) oder liegen lassen. */
enum class MailboxIntake {
    /** Geöffnet und verarbeitet – bestätigen. */
    ACCEPTED,

    /** Schon da (zugestellt, Grabstein) – bestätigen. */
    KNOWN,

    /** Kaputt, abgelaufen oder nicht an uns – bestätigen, damit der Node ihn löscht. */
    INVALID,

    /** Gerade nicht annehmbar (Verarbeitung gescheitert, Einrichtung läuft) – liegen lassen, kommt beim nächsten Abholen erneut. */
    HELD,
}

/** Tippt gerade; [recording] = nimmt stattdessen eine Sprachnachricht auf. */
data class TypingState(val groupId: String?, val until: Long, val recording: Boolean = false)

/** Online-Status eines direkt verbundenen Geräts: App geöffnet, zuletzt online (0 = verborgen). */
data class PeerPresence(val active: Boolean, val lastActive: Long)

/** Große Dateien — Blöcke nur über direkte Verbindungen. */
interface FileFrameHandler {
    fun onFilePeerUp(peerKey: String)
    fun onFilePeerDown(peerKey: String)
    fun onFileFrame(peerKey: String, type: Int, body: ByteArray)
}

/** Echtzeit-Verkehr (Anrufe) — nur über direkte Verbindungen. */
interface RealtimeHandler {
    fun onCallSignal(peerKey: String, signal: CallSignal)
    fun onCallAudio(peerKey: String, data: ByteArray)
    /** Ein Fragment eines Videobildes (siehe call.VideoPackets); kommt im Netzwerk-Thread. */
    fun onCallVideo(peerKey: String, data: ByteArray)
    fun onPeerLinkChanged(peerKey: String, connected: Boolean)
}

/**
 * Funkgerät (Push-to-Talk) — nur über direkte Verbindungen, mit Vorrang wie Anrufe. Ältere Versionen
 * kennen die Frame-Typen nicht und ignorieren sie.
 */
interface RadioHandler {
    fun onRadioSignal(peerKey: String, signal: RadioSignal)

    /** Ein Tonpaket (siehe radio.RadioPackets); kommt im Netzwerk-Thread. */
    fun onRadioAudio(peerKey: String, data: ByteArray)
    fun onRadioLinkChanged(peerKey: String, connected: Boolean)
}

/** Mehrgeräte: Gerätelisten über direkte Verbindungen (FrameType.DEVICES_REQUEST und DEVICES). */
interface DeviceListHandler {
    /** Neue Verbindung zu Gerät [peerKey]; sein Hello nennt die Version der Geräteliste seines Kontos. */
    fun onDevicesLinkUp(peerKey: String, hello: Hello)

    /** Ein Gerätelisten-Frame von [peerKey]; kommt im Netzwerk-Thread. */
    fun onDevicesFrame(peerKey: String, type: Int, body: ByteArray)

    /**
     * Mehrgeräte Phase 8/5b: Eine zweite Verbindung zu [peerKey] wird gleich als überflüssig getrennt, nennt aber im Hello eine
     * andere Version der Liste ihres Kontos als die bestehende – also zwei Geräte mit demselben Schlüssel (ein Hauptgerät, das
     * ein anderes ersetzt hat). Vorher die Listen vergleichen: [send] geht genau an diese Verbindung, nicht an die bestehende.
     */
    fun onDuplicateLink(peerKey: String, hello: Hello, send: (type: Int, body: ByteArray) -> Boolean) = Unit

    /** Gerätelisten-Frame über eine solche zweite Verbindung (siehe [onDuplicateLink]). */
    fun onDuplicateFrame(peerKey: String, type: Int, body: ByteArray, send: (type: Int, body: ByteArray) -> Boolean) = Unit
}

/** Mehrgeräte: Kopplung eines neuen Geräts über eine direkte Verbindung (FrameType.PAIR und PAIR_DATA). */
interface PairingHandler {
    /** Ein Kopplungs-Frame von [peerKey]; kommt im Netzwerk-Thread und darf nicht blockieren. */
    fun onPairFrame(peerKey: String, type: Int, body: ByteArray)
}

/**
 * Mehrgeräte Phase 7: Pseudonyme zwischen den eigenen Geräten (FrameType.PSEUDONYM) – nur über Verbindungen in der Nähe
 * ([TransportKind.nearby]); [kind] nennt, worüber der Frame kam.
 */
interface PseudonymHandler {
    /** Kommt im Netzwerk-Thread und darf nicht blockieren. */
    fun onPseudonymFrame(peerKey: String, kind: TransportKind, body: ByteArray)
}

/** Netze über eine Bridge: Frame NET_SIGNAL (Tippen in einem Netz-Chat) bzw. NET_PRESENCE (Online-Status) von [peerKey]. */
interface NetSignalHandler {
    /** Kommt im Netzwerk-Thread und darf nicht blockieren. */
    fun onNetSignal(peerKey: String, body: ByteArray)

    /** Online-Status eines Kontakts (Bridge-Link 1.4); kommt im Netzwerk-Thread und darf nicht blockieren. */
    fun onNetPresence(peerKey: String, body: ByteArray) {}
}

/** Mehrgeräte Phase 5b: Lückenfüller zwischen den eigenen Geräten (FrameType.GAP, siehe devices.GapPeer). */
interface GapFrameHandler {
    /** Ein Frame des Lückenfüllers von [peerKey]; kommt im Netzwerk-Thread und darf nicht blockieren. */
    fun onGapFrame(peerKey: String, body: ByteArray)
}

/**
 * Wirft [MeshCallbacks.onEnvelopeOpened], wenn ein Umschlag jetzt nicht angenommen wird (Mehrgeräte Phase 5b: ein Gerät,
 * das gerade mit einem Konto verknüpft wird). Er bleibt dann ohne Quittung unterwegs und kommt später erneut.
 */
class EnvelopeHeldBack : Exception("Umschlag zurückgehalten")

/**
 * Wirft [MeshCallbacks.onEnvelopeOpened] für eine Einzelnachricht eines blockierten Kontakts: still verwerfen und nicht
 * quittieren – wie bei WhatsApp bleibt es bei ihm bei einem Haken. Gemerkt wird der Umschlag trotzdem (ohne Quittungsgeheimnis),
 * damit er nicht noch einmal geholt wird.
 */
class EnvelopeRefused : Exception("Umschlag abgewiesen")

/** Notrufe, die von Gerät zu Gerät weitergereicht werden (FrameType.SOS). */
interface SosHandler {
    /** Ein Notruf-Frame von [peerKey]; kommt im Netzwerk-Thread. */
    fun onSosFrame(peerKey: String, transport: TransportKind, body: ByteArray)

    /** Neue Verbindung: Laufende Notrufe auch dorthin. */
    fun onSosPeerUp(peerKey: String, transport: TransportKind)
}

/**
 * Verbindungen und Umschläge. Die Engine kennt nur Geräte: [device] ist der Schlüssel dieses Geräts
 * (Noise, Empfänger-Tag, Kurz-ID), Gegenseiten heißen nach ihrem Geräteschlüssel. Welches Konto dahinter
 * steht, lösen IncomingHandler und devices.DeviceLists auf – auf Hauptgeräten ist beides derselbe
 * Schlüssel (D0 = A, siehe data.LocalIdentity).
 */
class MeshEngine(
    private val device: KeyPair,
    private val db: AppDatabase,
    private val callbacks: MeshCallbacks,
    private val transportEnabled: (TransportKind) -> Boolean,
    /**
     * Mehrgeräte: Konto hinter einem Geräteschlüssel (devices.DeviceLists.accountOf). Tippen und Online-Status gelten je
     * Konto, verbundene Geräte nennen ihr Konto ([ConnectedPeer.account]).
     */
    private val accountOf: (String) -> String = { it },
) : LinkHost {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Blockierendes Lesen: Jede Verbindung belegt dauerhaft einen Thread. Eine eigene Sicht mit mehr Threads, damit bei vielen
     * Tunneln (der Mesh-Node erlaubt 64) Schreiben und Lebenszeichen auf Dispatchers.IO nie verhungern.
     */
    private val readers = Dispatchers.IO.limitedParallelism(READER_THREADS)

    /**
     * Auch der Handshake liest blockierend – auf einer eigenen Sicht, damit Verbindungen, die nur öffnen und schweigen, nie
     * alle Threads von Dispatchers.IO belegen (dort laufen Schreiben, Lebenszeichen und die übrige App). Eingehende sind
     * zusätzlich begrenzt ([inboundHandshakes]), so bleibt immer Platz für die, die wir selbst aufbauen.
     */
    private val handshakes = Dispatchers.IO.limitedParallelism(HANDSHAKE_THREADS)
    private val inboundHandshakes = HandshakeGate(MAX_INBOUND_HANDSHAKES, MAX_INBOUND_HANDSHAKES_PER_HOST)
    private val envelopes = db.envelopes()
    private val tombstones = db.tombstones()

    /** Schlüssel dieses Geräts. */
    val myKey: String = device.publicKey.toHex()
    override val myShortId: String = shortIdOf(device.publicKey)
    private val myTag: String = EnvelopeCrypto.tagFor(device.publicKey).toHex()

    /** Alle eigenen Identitäten nach Empfänger-Tag: Hauptidentität und Pseudonyme. */
    private val ownTags = ConcurrentHashMap<String, KeyPair>().apply { put(myTag, device) }

    fun addIdentity(keys: KeyPair) {
        ownTags[EnvelopeCrypto.tagFor(keys.publicKey).toHex()] = keys
    }

    fun removeIdentity(publicKey: ByteArray) {
        val tag = EnvelopeCrypto.tagFor(publicKey).toHex()
        if (tag != myTag) ownTags.remove(tag)
    }

    private val sessions = ConcurrentHashMap<Long, Session>()

    /** Tags der Pseudonyme anderer ([MeshCallbacks.hiddenRecipients]) samt Zeitpunkt – höchstens alle [HIDDEN_TAGS_MS] neu gelesen. */
    @Volatile
    private var hiddenTagsCache: Pair<Long, Set<String>> = 0L to emptySet()

    private suspend fun hiddenTags(): Set<String> {
        val (at, tags) = hiddenTagsCache
        val now = clock()
        if (at != 0L && now - at < HIDDEN_TAGS_MS) return tags
        val fresh = runCatching { callbacks.hiddenRecipients() }.getOrDefault(emptySet())
            .mapNotNullTo(HashSet()) { key -> runCatching { EnvelopeCrypto.tagFor(key.hexToBytes()).toHex() }.getOrNull() }
        hiddenTagsCache = now to fresh
        return fresh
    }

    /** Ist das Gegenüber ein eigenes Gerät (gleiches Konto)? Dann bekommt es im Inventar alles Eigene ([InventoryRules]). */
    private fun ownDevice(s: Session): Boolean = s.key != myKey && accountOf(s.key) == accountOf(myKey)

    /** Fremde Bytes des Tarnabrufs über Verbindungen, die nicht in der Nähe sind ([CoverRules.Budget]). */
    private val coverBudget = CoverRules.Budget()

    /** Eben per Sammel-Ablage abgelegt (mesh.FanStore.recentlyFanned): vorerst nicht über einen Tunnel. Setzt der AppContainer. */
    @Volatile
    var deferRemote: (String) -> Boolean = { false }

    /** Läuft das Standardnetz gerade über eine getaktete Verbindung (Mobilfunk)? Setzt der AppContainer. */
    @Volatile
    var metered: () -> Boolean = { false }

    /** Nur zur Tarnung angeforderte, verworfene Umschläge — nicht erneut holen. */
    private val coverSeen: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val sessionLock = Any()
    private val nextId = AtomicLong(1)
    private val intake = Mutex()

    /**
     * Bis wann wir einer Gegenstelle zuletzt Quittungen geschickt haben – dauerhaft in [doneSyncFile] (siehe [DoneSyncMarks]),
     * geladen beim ersten Verbindungsaufbau. Ohne Datei nur für diesen Prozess.
     */
    private val doneSyncedUntil = ConcurrentHashMap<String, Long>()

    /** Merkdatei für [doneSyncedUntil]; setzt der AppContainer vor dem Start. */
    @Volatile
    var doneSyncFile: File? = null
    private val doneSyncLoaded = AtomicBoolean(false)
    private var doneSyncSave: Job? = null

    /** Bytes im Speicher für andere (own = 0), mitgezählt statt je Umschlag summiert; -1 = noch nicht gelesen. */
    private val relayBytes = AtomicLong(-1)

    private val _peers = MutableStateFlow<List<ConnectedPeer>>(emptyList())
    val peers: StateFlow<List<ConnectedPeer>> = _peers.asStateFlow()

    private val _linkLost = MutableSharedFlow<String>(extraBufferCapacity = 64)

    /** Letzte Verbindung zu einem Gerät abgerissen (oder hängt) – der Mesh-Node versucht es dann sofort. */
    override val linkLost: SharedFlow<String> = _linkLost.asSharedFlow()

    private val _callPeers = MutableStateFlow<Set<String>>(emptySet())

    /** Geräte im laufenden Anruf: die Verbindungen dorthin werden sekündlich geprüft (siehe [watchCall]). */
    override val callPeers: StateFlow<Set<String>> = _callPeers.asStateFlow()

    /**
     * Anruf beginnt (auch eingehend, solange es klingelt), Teilnehmer kommen oder gehen bzw. er endet (leer).
     * Im Gruppenanruf alle, mit denen Ton fließt oder zu denen gerade eine Einladung unterwegs ist.
     */
    fun setCallPeers(keys: Set<String>) {
        // Nur MeshUp-Schlüssel: x:-IDs (Netze über eine Bridge) kann man nicht anrufen, TcpTransport wandelt sie in Bytes um.
        @Suppress("NAME_SHADOWING") val keys = keys.filterTo(HashSet()) { eu.threedns.meshup.networks.NetIds.isKey(it) }
        val old = _callPeers.value
        if (old == keys) return
        _callPeers.value = keys
        sessions.values.filter { it.key in old || it.key in keys }.forEach {
            it.link.setRealtime(it.key in keys)
            // Takt der Lebenszeichen wechselt (Anruf: jede Sekunde).
            it.poke()
        }
    }

    private fun inCall(s: Session) = s.key in _callPeers.value

    private val _typing = MutableStateFlow<Map<String, TypingState>>(emptyMap())

    /** Wer gerade tippt – je Konto (Mehrgeräte: egal, auf welchem seiner Geräte). */
    val typing: StateFlow<Map<String, TypingState>> = _typing.asStateFlow()

    /** Was direkt verbundene Geräte über ihren Online-Status mitteilen – je Konto. */
    private val _presence = MutableStateFlow<Map<String, PeerPresence>>(emptyMap())
    val presence: StateFlow<Map<String, PeerPresence>> = _presence.asStateFlow()

    private val transports = mutableListOf<Transport>()

    @Volatile
    var realtime: RealtimeHandler? = null

    @Volatile
    var files: FileFrameHandler? = null

    @Volatile
    var radio: RadioHandler? = null

    @Volatile
    var sos: SosHandler? = null

    @Volatile
    var devices: DeviceListHandler? = null

    @Volatile
    var pairing: PairingHandler? = null

    @Volatile
    var pseudonyms: PseudonymHandler? = null

    @Volatile
    var gaps: GapFrameHandler? = null

    /** Netze über eine Bridge: „tippt …“ in Netz-Chats (FrameType.NET_SIGNAL), siehe networks.Networks. */
    @Volatile
    var netSignals: NetSignalHandler? = null
    private var housekeeping: Job? = null

    @Volatile
    var running = false
        private set

    /**
     * Mehrgeräte Phase 8: Dieses Gerät darf sich nicht mehr verbinden – es wurde als Hauptgerät ersetzt (ein anderes Gerät
     * benutzt denselben Schlüssel) oder gibt die Rolle gerade ab und startet gleich neu. [start] tut dann nichts.
     */
    @Volatile
    var blocked = false

    /**
     * Konto umziehen (devices.MoveManager): Dieses Gerät gibt sein Konto gerade an ein neues Handy ab und spricht nur noch
     * Kopplungs-Frames ([HOLD_FRAMES]) – keine Nachrichten annehmen, quittieren oder senden, kein Abgleich beim Verbinden.
     * Was in der Zeit kommt, bleibt beim Mesh-Node und bei den Absendern liegen und erreicht danach das neue Handy (oder,
     * falls der Umzug scheitert, wieder dieses).
     */
    @Volatile
    var holding = false

    fun registerTransport(transport: Transport) {
        transports += transport
    }

    fun transport(kind: TransportKind): Transport? = transports.firstOrNull { it.kind == kind }

    @Synchronized
    fun start() {
        if (running || blocked) return
        running = true
        Log.i(TAG, "Start, Kurz-ID $myShortId")
        applyTransportSettings()
        housekeeping = scope.launch {
            while (isActive) {
                runCatching { cleanup() }.onFailure { Log.w(TAG, "Aufräumen", it) }
                delay(10 * 60_000L)
            }
        }
    }

    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        Log.i(TAG, "Stopp")
        transports.forEach { runCatching { it.stop() } }
        housekeeping?.cancel()
        sessions.values.toList().forEach { it.close() }
        if (doneSyncSave?.isActive == true) {
            doneSyncSave?.cancel()
            scope.launch { saveDoneSync() }
        }
    }

    /** Transporte gemäß Einstellungen starten bzw. stoppen. */
    @Synchronized
    fun applyTransportSettings() {
        for (t in transports) {
            runCatching {
                if (running && transportEnabled(t.kind)) t.start() else t.stop()
            }.onFailure { Log.e(TAG, "Transport ${t.kind}", it) }
        }
    }

    /** Transporte neu starten, z. B. nach Änderung von Einstellungen oder Berechtigungen. */
    fun restartTransport(kind: TransportKind) {
        val t = transport(kind) ?: return
        t.stop()
        if (running && transportEnabled(kind)) t.start()
    }

    fun shutdown() {
        stop()
        scope.cancel()
    }

    // ---------------------------------------------------------------- LinkHost

    override fun hasLink(shortId: String, kind: TransportKind): Boolean =
        sessions.values.any { it.usable && it.shortId == shortId && it.kind.medium >= kind.medium }

    override fun hasLinkToKey(key: String): Boolean = sessions.values.any { it.usable && it.key == key }

    fun isOnline(key: String): Boolean = hasLinkToKey(key)

    /** Hello eines gerade verbundenen Geräts (Fähigkeiten, Konto-Hinweis) – null ohne brauchbare Verbindung. */
    fun helloOf(key: String): Hello? = sessions.values.firstOrNull { it.usable && it.key == key }?.hello

    override fun onStream(stream: DuplexStream, kind: TransportKind, initiator: Boolean) {
        scope.launch { establish(stream, kind, initiator, null) }
    }

    /** Abzuweisende Geräteschlüssel (Konten blockierter Kontakte und ihre Geräte); setzt der AppContainer. */
    @Volatile
    var refusing: (String) -> Boolean = { false }

    override fun refuses(key: String): Boolean = refusing(key)

    /**
     * Eben abgewiesene (blockierte) Geräte: Kurz-ID → Schlüssel und WLAN-Adresse → Schlüssel und Zeit. Sonst wählte jede Seite
     * alle paar Sekunden neu an, und beim Blockierten blinkte „In der Nähe“. Gilt nur, solange der Schlüssel abgewiesen wird.
     */
    private val refusedShort = ConcurrentHashMap<String, String>()
    private val refusedHosts = ConcurrentHashMap<String, Pair<String, Long>>()

    /** WLAN-Adressen, von denen zuletzt ein Gerät angenommen wurde – teilen sich zwei eine (zwei Profile), dort nicht abweisen. */
    private val acceptedHosts = ConcurrentHashMap<String, Long>()

    private fun noteRefused(key: String, remoteKey: ByteArray, stream: DuplexStream, kind: TransportKind) {
        refusedShort[shortIdOf(remoteKey)] = key
        if (kind == TransportKind.LAN) stream.remoteHost?.let { refusedHosts[it] = key to clock() }
    }

    override fun refusesShortId(shortId: String): Boolean = refusedShort[shortId]?.let(::refuses) == true

    override fun refusesAddress(address: String): Boolean {
        val (key, at) = refusedHosts[address] ?: return false
        val now = clock()
        if (now - at > REFUSED_HOST_MS || !refuses(key)) {
            refusedHosts.remove(address)
            return false
        }
        return acceptedHosts[address]?.let { now - it < REFUSED_HOST_MS } != true
    }

    override suspend fun connectStream(stream: DuplexStream, kind: TransportKind): String? {
        val result = CompletableDeferred<String?>()
        scope.launch { establish(stream, kind, initiator = true, result) }
        return result.await()
    }

    private suspend fun establish(
        stream: DuplexStream,
        kind: TransportKind,
        initiator: Boolean,
        result: CompletableDeferred<String?>?,
    ) {
        if (!running) {
            runCatching { stream.close() }
            result?.complete(null)
            return
        }
        // Eingehend: nur begrenzt viele Handshakes zugleich, im WLAN auch je Adresse – der Rest wird gleich geschlossen (die
        // Gegenseite versucht es wieder). Über einen Mesh-Node kommen alle Tunnel von dessen Adresse: dort nur die Gesamtzahl.
        val gateHost = if (kind == TransportKind.LAN) stream.remoteHost else null
        if (!initiator && !inboundHandshakes.enter(gateHost)) {
            Log.d(TAG, "Zu viele eingehende Handshakes – ${stream.description} abgewiesen")
            runCatching { stream.close() }
            result?.complete(null)
            return
        }
        // Blockierendes I/O lässt sich nur durch Schließen abbrechen.
        val watchdog = scope.launch {
            delay(HANDSHAKE_TIMEOUT_MS)
            runCatching { stream.close() }
        }
        val link = try {
            // Als Antwortender wissen wir noch nicht, wer verbindet: ohne Info (sie folgt per ABOUT, nur an wen sie sehen darf).
            val hello = callbacks.currentHello().let { if (initiator) it else it.copy(about = "", aboutHidden = true) }
            runInterruptible(handshakes) {
                SecureLink.handshake(stream, device, hello, initiator) { remote ->
                    refuses(remote.toHex()).also { if (it) noteRefused(remote.toHex(), remote, stream, kind) }
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Handshake mit ${stream.description} fehlgeschlagen: ${e.message}")
            runCatching { stream.close() }
            result?.complete(null)
            return
        } finally {
            watchdog.cancel()
            if (!initiator) inboundHandshakes.leave(gateHost)
        }

        val key = link.remoteKey.toHex()
        if (!running) {
            link.close()
            result?.complete(null)
            return
        }
        if (key == myKey) {
            link.close()
            result?.complete(null)
            return
        }
        if (refuses(key) || !callbacks.onPeerConnected(key, link.remoteHello)) {
            noteRefused(key, link.remoteKey, stream, kind)
            link.close()
            result?.complete(null)
            return
        }
        if (kind == TransportKind.LAN) stream.remoteHost?.let { acceptedHosts[it] = clock() }
        val session = Session(nextId.getAndIncrement(), link, kind)
        probeRivals(session)
        val rival = register(session)
        if (rival != null) {
            result?.complete(key)
            // Nennt die überflüssige Verbindung eine andere Liste ihres Kontos als die bestehende, sind es zwei Geräte mit
            // demselben Schlüssel (Phase 8: ersetzt). Erst die Listen vergleichen, sonst erführe das ersetzte nie davon – mit
            // nur einem Gerät nennen beide Verbindungen dieselbe Version, dann bleibt es beim sofortigen Trennen.
            val other = rival.hello.devices != session.hello.devices && session.hello.supports(Hello.FEATURE_DEVICE_LISTS)
            if (other && devices != null) compareListsThenClose(session, rival) else session.close()
            return
        }
        scope.launch {
            // Erst melden, wenn die Gegenseite etwas geschickt hat (Apps beginnen sofort mit Online-Status und Inventar): Trennt
            // sie gleich wieder, ohne ein Wort (sie hat uns blockiert), zählt der Versuch als gescheitert – der Transport wartet
            // dann immer länger, statt alle paar Sekunden neu zu wählen. Schweigt sie nur (etwa eine Bridge ohne Wartendes),
            // gilt sie nach der Frist als verbunden.
            val heard = withTimeoutOrNull(FIRST_FRAME_WAIT_MS) { session.firstFrame.await() }
            if (heard == null && !session.closed) {
                session.shown = true
                publishPeers()
            }
            result?.complete(if (heard == false) null else key)
        }
        // Nur die Kurz-ID – Kontaktnamen gehören nicht ins Log.
        Log.i(TAG, "Verbunden mit ${session.shortId} über ${kind.label}: ${link.description}")
        run(session)
    }

    /**
     * Duplikate auflösen; beide Seiten treffen dieselbe Entscheidung. null = [new] gilt; sonst die bestehende Verbindung, der
     * [new] weicht – [new] schließt dann der Aufrufer.
     */
    private fun register(new: Session): Session? {
        val toClose = mutableListOf<Session>()
        synchronized(sessionLock) {
            for (old in sessions.values.filter { it.key == new.key }) {
                if (prefer(new, old)) {
                    toClose += old
                } else {
                    return old
                }
            }
            toClose.forEach { sessions.remove(it.id) }
            sessions[new.id] = new
            // Unter derselben Sperre wie unregister — sonst kann „getrennt" nach „verbunden" ankommen.
            realtime?.onPeerLinkChanged(new.key, true)
            radio?.onRadioLinkChanged(new.key, true)
            files?.onFilePeerUp(new.key)
        }
        toClose.forEach { it.close() }
        runCatching { sos?.onSosPeerUp(new.key, new.kind) }.onFailure { Log.w(TAG, "Notrufe an neue Verbindung", it) }
        publishPeers()
        return null
    }

    /**
     * Überflüssige Verbindung [s] (die bestehende [rival] bleibt), die eine andere Version der Liste ihres Kontos nennt: kurz
     * ([LIST_CHECK_MS]) nur für den Vergleich der Gerätelisten offen halten – keine Umschläge, nicht unter den verbundenen
     * Geräten, Antworten nur auf PING und Gerätelisten –, dann trennen.
     */
    private suspend fun compareListsThenClose(s: Session, rival: Session) {
        val handler = devices ?: return s.close()
        Log.i(TAG, "Zweite Verbindung zu ${s.shortId} nennt Liste ${s.hello.devices}, die bestehende ${rival.hello.devices} – erst die Listen vergleichen")
        val send: (Int, ByteArray) -> Boolean = { type, body ->
            if (s.closed) {
                false
            } else {
                s.send(type, body)
                true
            }
        }
        val writer = scope.launch {
            try {
                for (o in s.outgoing) {
                    s.dequeued(o)
                    val body = o.body ?: runCatching { o.supplier?.invoke() }.getOrNull() ?: continue
                    runInterruptible { s.link.send(o.type, body) }
                    o.onSent?.let { runCatching { it() } }
                }
            } catch (e: Exception) {
                s.close()
            }
        }
        val timer = scope.launch {
            delay(LIST_CHECK_MS)
            s.close()
        }
        try {
            runCatching { handler.onDuplicateLink(s.key, s.hello, send) }
            withContext(readers) {
                while (!s.closed) {
                    val frame = s.link.receive()
                    when (frame.type) {
                        // Dieser Schreiber liest nur [Session.outgoing] (begrenzt durch MAX_QUEUED), nicht die Signale.
                        FrameType.PING -> s.send(FrameType.PONG)
                        FrameType.DEVICES_REQUEST, FrameType.DEVICES -> handler.onDuplicateFrame(s.key, frame.type, frame.body, send)
                        else -> Unit
                    }
                }
            }
        } catch (e: Exception) {
            if (!s.closed) Log.d(TAG, "Listenvergleich mit ${s.shortId} beendet: ${e.message}")
        } finally {
            timer.cancel()
            writer.cancel()
            s.close()
        }
    }

    private fun prefer(a: Session, b: Session): Boolean {
        if (!b.usable) return true
        if (!a.usable) return false
        if (a.kind.medium != b.kind.medium) return a.kind.medium > b.kind.medium
        val aInitiator = if (a.link.initiator) myKey else a.key
        val bInitiator = if (b.link.initiator) myKey else b.key
        if (aInitiator != bInitiator) return aInitiator < bInitiator
        return true // gleiche Richtung: die neuere gewinnt, die alte ist vermutlich tot
    }

    /**
     * Bevor eine bestehende Verbindung die neue verdrängt: Lebt sie überhaupt noch? Wechselt die
     * Gegenseite das Netz (WLAN aus, nur noch Mobilfunk), bleibt die alte ohne FIN scheinbar offen –
     * der Tunnel über den Mesh-Node würde abgewiesen und Nachrichten gingen bis zum Keepalive ins Leere.
     */
    private suspend fun probeRivals(new: Session) {
        val rivals = synchronized(sessionLock) { sessions.values.filter { it.key == new.key && it.usable && !prefer(new, it) } }
        for (old in rivals) {
            if (isAlive(old)) {
                Log.d(TAG, "${old.kind.label}-Verbindung zu ${old.shortId} lebt — ${new.kind.label} überflüssig")
                continue
            }
            old.markStale()
            Log.i(TAG, "${old.kind.label}-Verbindung zu ${old.shortId} antwortet nicht mehr — ${new.kind.label} übernimmt")
        }
    }

    /** So lange kam nichts über [s] – Bluetooth zählt nicht (dort meldet der Funk selbst, wenn es abreißt). */
    private fun quietFor(s: Session): Long =
        if (s.kind == TransportKind.BLUETOOTH) 0 else clock() - s.lastReceived

    /**
     * Beim Öffnen der App: Verbindungen, über die länger nichts kam, mit einem PING prüfen. Eine tote (Standby, Netzwechsel)
     * fällt so nach [LinkTiming.REPLY_MS] weg und der Mesh-Node baut gleich eine neue auf – bevor man die erste Nachricht schreibt.
     */
    fun checkLinks() {
        val now = clock()
        for (s in sessions.values) {
            if (s.closed || inCall(s) || quietFor(s) <= QUIET_MS || s.quietProbeAt > s.lastReceived) continue
            if (s.sendSignal(FrameType.PING, ByteArray(0))) {
                s.quietProbeAt = now
                s.lastPing = now
                s.poke()
            }
        }
    }

    /** PING mit Vorrang, dann kurz auf irgendeinen Frame der Gegenseite warten. */
    private suspend fun isAlive(s: Session): Boolean {
        val since = clock()
        if (!s.sendSignal(FrameType.PING, ByteArray(0))) return false
        // Im Anruf kommt sonst alle 20 ms Ton – da reicht eine kurze Frist.
        val timeout = if (inCall(s)) CALL_PROBE_TIMEOUT_MS else PROBE_TIMEOUT_MS
        val answered = withTimeoutOrNull(timeout) {
            while (s.lastReceived < since && !s.closed) delay(PROBE_POLL_MS)
        } != null
        return answered && !s.closed
    }

    private fun unregister(session: Session) {
        session.close()
        var lastLink = false
        val removed = synchronized(sessionLock) {
            val removed = sessions.remove(session.id) != null
            if (removed && sessions.values.none { it.key == session.key }) {
                lastLink = true
                // Hing sie schon (siehe watchCall), wissen Mesh-Node und Anruf bereits Bescheid.
                if (!session.lossAnnounced) {
                    _linkLost.tryEmit(session.key)
                    realtime?.onPeerLinkChanged(session.key, false)
                }
                radio?.onRadioLinkChanged(session.key, false)
                files?.onFilePeerDown(session.key)
            }
            removed
        }
        if (removed) {
            Log.i(TAG, "Getrennt von ${session.shortId}")
            publishPeers()
            val account = accountOf(session.key)
            _typing.update { it - account }
            // Ohne Verbindung kein Online-Status mehr – erst, wenn auch kein anderes Gerät des Kontos mehr verbunden ist.
            // War die App offen, gilt „zuletzt online“ = jetzt.
            val accountGone = lastLink && sessions.values.none { accountOf(it.key) == account }
            val presence = if (accountGone) _presence.value[account] else null
            if (accountGone) _presence.update { it - account }
            scope.launch {
                runCatching { callbacks.onPeerDisconnected(session.key) }
                if (presence?.active == true && presence.lastActive > 0) {
                    runCatching { callbacks.onPeerPresence(session.key, false, System.currentTimeMillis()) }
                }
            }
        }
    }

    /** Nur brauchbare Verbindungen – eine hängende zählt nicht als „verbunden“. */
    private fun publishPeers() = synchronized(sessionLock) {
        // Unter der Sperre: Sonst überschriebe ein älterer Stand einen neueren, und ein Gerät bliebe als (nicht) verbunden stehen.
        _peers.value = sessions.values.filter { it.usable && it.shown }.sortedBy { it.since }.map {
            ConnectedPeer(
                key = it.key,
                shortId = it.shortId,
                name = it.hello.name,
                about = it.about,
                transport = it.kind,
                address = it.link.description,
                since = it.since,
                relay = it.hello.relay,
                account = accountOf(it.key),
                secondary = it.hello.account != null,
            )
        }
    }

    /** Die Zuordnung Gerät → Konto hat sich geändert (neue Geräteliste): verbundene Geräte neu nennen. */
    fun refreshAccounts() = publishPeers()

    // ---------------------------------------------------------------- Sitzung

    /**
     * Ein ausgehender Frame. Große Inhalte (Umschläge, Dateiblöcke, Profil) werden
     * über [supplier] erst beim Senden geladen — so hält die Warteschlange nur
     * kleine Einträge, egal wie viel eine Gegenseite anfordert.
     */
    private class Outgoing(
        val type: Int,
        val body: ByteArray?,
        val supplier: (suspend () -> ByteArray?)?,
        val onSent: (suspend () -> Unit)?,
        val counted: Boolean,
    )

    private inner class Session(val id: Long, val link: SecureLink, val kind: TransportKind) {
        val key: String = link.remoteKey.toHex()
        val shortId: String = shortIdOf(link.remoteKey)
        val tag: String = EnvelopeCrypto.tagFor(link.remoteKey).toHex()
        val hello: Hello = link.remoteHello

        /** Info der Gegenseite für „In der Nähe“: aus dem Hello, als Antwortender kommt sie per FrameType.ABOUT nach. */
        @Volatile
        var about: String = hello.about
        val since: Long = System.currentTimeMillis()

        /**
         * Erster Frame der Gegenseite (true) bzw. vorher getrennt (false). Erst danach zählt die Verbindung als „verbunden“
         * (publishPeers) – eine, die die Gegenseite gleich nach dem Handshake schließt (blockiert), blinkt so nicht auf.
         */
        val firstFrame = CompletableDeferred<Boolean>()

        /** In „verbunden“ zu sehen (publishPeers): nach dem ersten Frame bzw. der Frist ohne Trennung. */
        @Volatile var shown = false
        val outgoing = Channel<Outgoing>(Channel.UNLIMITED)
        private val queued = AtomicInteger()

        /**
         * Anruf- und Funk-Signale, PING und PONG: höchste Priorität, gehen nie verloren. Begrenzt – liest die Gegenseite
         * nicht mehr, ist die Verbindung tot (sonst wüchse die Schlange mit jedem PING ohne Ende).
         */
        val signals = Channel<Outgoing>(SIGNAL_QUEUE)

        /** Ein PONG wartet schon in [signals] – weitere PINGs bis dahin beantwortet dasselbe. */
        val pongDue = AtomicBoolean(false)

        /** Weckt die Prüfung der Lebenszeichen ([run]), wenn eine Frist früher fällig wird (Umschlag gesendet, Nachfrage). */
        private val wake = Channel<Unit>(Channel.CONFLATED)

        fun poke() {
            wake.trySend(Unit)
        }

        /** Bis zu [ms] auf [poke] warten. */
        suspend fun awaitPoke(ms: Long) {
            withTimeoutOrNull(ms.coerceAtLeast(1)) { wake.receiveCatching() }
        }

        /** Vorrangige Frames (Anruf- und Funkton): bei Rückstau fliegen die ältesten raus. */
        val realtime = Channel<Outgoing>(REALTIME_QUEUE, BufferOverflow.DROP_OLDEST)

        /** Videobilder: nach Ton und Signalen; bei Rückstau verwirft der Absender ganze Bilder. */
        val video = Channel<Outgoing>(Channel.UNLIMITED)

        /** Video-Bytes, die noch nicht auf der Leitung sind — Maß für den Rückstau. */
        val videoBacklog = AtomicInteger()

        @Volatile var lastProfileServed = 0L

        /**
         * Umschlag-IDs, von denen wir wissen, dass die Gegenseite sie hat – höchstens [KNOWN_MAX], die ältesten fallen
         * heraus (dann geht schlimmstenfalls ein Eintrag doppelt, die Gegenseite verwirft ihn).
         */
        val known: MutableSet<String> = Collections.synchronizedSet(
            Collections.newSetFromMap(
                object : LinkedHashMap<String, Boolean>(256, 0.75f, true) {
                    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > KNOWN_MAX
                },
            ),
        )

        /** Größen angebotener Umschläge (FrameType.INVENTORY_SIZES) – für den Tarnabruf mit Grenzen ([CoverRules]). */
        val offeredSizes: MutableMap<String, Int> = Collections.synchronizedMap(
            object : LinkedHashMap<String, Int>(64, 0.75f, false) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) = size > SIZES_MAX
            },
        )

        /** Zeiten der Lebenszeichen auf [clock] (läuft im Tiefschlaf weiter, springt nicht mit der Uhrzeit). */
        @Volatile var lastReceived = clock()

        /** Wann zuletzt etwas auf die Leitung ging (auch PING und PONG). */
        @Volatile var lastSent = clock()

        /** Wann zuletzt ein Stück eines großen Frames hinausging ([SecureLink.onChunkSent]); 0 = nie. */
        @Volatile var lastChunkSent = 0L

        /** Wann zuletzt ein PING rausging (Lebenszeichen, Nachfrage). */
        @Volatile var lastPing = 0L

        /** Wann zuletzt ein Umschlag auf die Leitung ging – kommt danach nichts mehr, wird nachgefragt. */
        @Volatile var lastEnvelopeSent = 0L

        /**
         * Wann nach Stille nachgefragt wurde (PING vor einem Umschlag bzw. beim Öffnen der App, [checkLinks]) – kommt binnen
         * [LinkTiming.REPLY_MS] nichts, ist die Verbindung tot (Netzwechsel, Standby, abgelaufene NAT-Zuordnung). 0 = keine Frage offen.
         */
        @Volatile var quietProbeAt = 0L

        @Volatile var closed = false

        /** Antwortet nicht mehr; wird von der nächsten Verbindung zu diesem Gerät ersetzt. */
        @Volatile var stale = false

        @Volatile var staleSince = 0L

        /** Als hängend gemeldet (Mesh-Node, Anruf) – beim Trennen nicht noch einmal. */
        @Volatile var lossAnnounced = false

        /** Seit wann sie als Anrufverbindung überwacht wird; 0 = gar nicht. */
        @Volatile var callWatchSince = 0L

        val usable: Boolean get() = !closed && !stale

        fun markStale() {
            staleSince = clock()
            stale = true
        }

        fun send(type: Int, body: ByteArray = ByteArray(0), onSent: (suspend () -> Unit)? = null) =
            enqueue(Outgoing(type, body, null, onSent, counted = true))

        fun sendLazy(type: Int, supplier: suspend () -> ByteArray?, onSent: (suspend () -> Unit)? = null) =
            enqueue(Outgoing(type, null, supplier, onSent, counted = true))

        private fun enqueue(o: Outgoing) {
            if (closed) return
            if (holding && o.type !in HOLD_FRAMES) return
            // Wer uns mit Anfragen zuschüttet, ohne abzunehmen, fliegt raus.
            if (queued.incrementAndGet() > MAX_QUEUED) {
                Log.w(TAG, "Warteschlange zu ${shortId} übergelaufen — Verbindung getrennt")
                close()
                return
            }
            outgoing.trySend(o)
        }

        fun dequeued(o: Outgoing) {
            if (o.counted) queued.decrementAndGet()
        }

        fun sendSignal(type: Int, body: ByteArray): Boolean {
            if (closed || holding && type !in HOLD_FRAMES) return false
            val result = signals.trySend(Outgoing(type, body, null, null, counted = false))
            if (result.isSuccess) return true
            if (!result.isClosed) {
                Log.w(TAG, "Signale an $shortId stauen sich — Verbindung getrennt")
                close()
            }
            return false
        }

        /** Antwort auf ein PING – solange schon eine in der Schlange steht, keine weitere. */
        fun sendPong() {
            if (pongDue.compareAndSet(false, true) && !sendSignal(FrameType.PONG, ByteArray(0))) pongDue.set(false)
        }

        fun sendRealtime(type: Int, body: ByteArray): Boolean =
            !closed && !holding && realtime.trySend(Outgoing(type, body, null, null, counted = false)).isSuccess

        /**
         * Alle Fragmente eines Videobildes oder keins: Ein halbes Bild nützt dem Empfänger nichts.
         * Ein einzelnes großes Bild (Schlüsselbild) darf über die Grenze, wenn sonst nichts wartet.
         */
        fun sendVideo(type: Int, fragments: List<ByteArray>): Boolean {
            if (closed || holding || fragments.isEmpty()) return false
            val size = fragments.sumOf { it.size }
            val backlog = videoBacklog.get()
            if (backlog > 0 && backlog + size > VIDEO_BACKLOG_BYTES) return false
            videoBacklog.addAndGet(size)
            for (f in fragments) {
                if (video.trySend(Outgoing(type, f, null, null, counted = false)).isFailure) return false
            }
            return true
        }

        fun close() {
            if (closed) return
            closed = true
            firstFrame.complete(false)
            outgoing.close()
            signals.close()
            realtime.close()
            video.close()
            wake.close()
            link.close()
        }
    }

    private suspend fun run(s: Session) {
        if (inCall(s)) s.link.setRealtime(true)
        // Ein großer Frame über eine langsame Leitung braucht länger als die Antwortfrist: Jedes angekommene (geprüfte) Stück
        // ist ein Lebenszeichen der Gegenseite, jedes hinausgegangene schiebt das Trennen auf (das PING wartet dahinter).
        s.link.onChunkReceived = { s.lastReceived = clock() }
        s.link.onChunkSent = { s.lastChunkSent = clock() }
        val writer = scope.launch {
            // Video und der übrige Verkehr wechseln sich ab, damit keiner den anderen aushungert.
            var videoTurn = true
            try {
                while (isActive) {
                    // Anruf-Signale vor Anrufton vor allem anderen; Video wartet nie davor.
                    val o = s.signals.tryReceive().getOrNull()
                        ?: s.realtime.tryReceive().getOrNull()
                        ?: (if (videoTurn) s.video.tryReceive().getOrNull() ?: s.outgoing.tryReceive().getOrNull()
                        else s.outgoing.tryReceive().getOrNull() ?: s.video.tryReceive().getOrNull())
                        ?: select {
                            s.signals.onReceive { it }
                            s.realtime.onReceive { it }
                            s.video.onReceive { it }
                            s.outgoing.onReceive { it }
                        }
                    // Ton und Signale zählen nicht mit, sonst käme bei laufendem Anruf nur noch Video dran.
                    when (o.type) {
                        FrameType.CALL_VIDEO -> videoTurn = false
                        FrameType.CALL_SIGNAL, FrameType.CALL_AUDIO, FrameType.RADIO_SIGNAL, FrameType.RADIO_AUDIO -> Unit
                        else -> videoTurn = true
                    }
                    s.dequeued(o)
                    // Ab hier beantwortet ein neues PING wieder ein eigenes PONG.
                    if (o.type == FrameType.PONG) s.pongDue.set(false)
                    val body = o.body ?: runCatching { o.supplier?.invoke() }.getOrNull() ?: continue
                    // Erster Umschlag nach Stille: vorher ein PING. Lebt die Verbindung nicht mehr, fällt das nach
                    // LinkTiming.REPLY_MS auf statt erst nach SEND_PROBE_MS + PROBE_TIMEOUT_MS (13 s).
                    if (o.type == FrameType.ENVELOPE && quietFor(s) > QUIET_MS && s.quietProbeAt <= s.lastReceived) {
                        runInterruptible { s.link.send(FrameType.PING, ByteArray(0)) }
                        s.quietProbeAt = clock()
                        s.lastPing = s.quietProbeAt
                        s.poke()
                    }
                    runInterruptible { s.link.send(o.type, body) }
                    val now = clock()
                    s.lastSent = now
                    if (o.type == FrameType.CALL_VIDEO) s.videoBacklog.addAndGet(-body.size)
                    if (o.type == FrameType.ENVELOPE) {
                        // Erster unbeantworteter Umschlag: Frist für die Nachfrage ([SEND_PROBE_MS]) setzen.
                        val answered = s.lastEnvelopeSent <= s.lastReceived
                        s.lastEnvelopeSent = now
                        if (answered) s.poke()
                    }
                    o.onSent?.let { runCatching { it() }.onFailure { e -> Log.w(TAG, "onSent", e) } }
                }
            } catch (e: Exception) {
                Log.d(TAG, "Schreiben an ${s.shortId} beendet: ${e.message}")
                s.close()
            }
        }
        // Lebenszeichen mit Fristen statt festem Takt (LinkTiming): wartet bis zur nächsten fälligen Prüfung oder bis ein
        // Umschlag bzw. eine Nachfrage eine frühere Frist setzt. Im Anruf wie bisher jede Sekunde.
        val keepalive = scope.launch {
            val profile = LinkTiming.profile(s.kind)
            // Wach hält die Verbindung, wer sie aufgebaut hat; die andere Seite antwortet nur (Rückfall siehe LinkTiming).
            val pinger = s.link.initiator
            var sleptBefore = deepSleepMs()
            while (isActive && !s.closed) {
                val now = clock()
                // Tiefschlaf (Doze): Die Stille seitdem sagt wenig – LinkTiming fragt vor dem Trennen erst per PING nach.
                val slept = deepSleepMs() - sleptBefore
                sleptBefore += slept
                if (slept >= SLEEP_GAP_MS) Log.d(TAG, "Nach ${slept / 1000} s Tiefschlaf: ${s.shortId} erst nachfragen statt trennen")
                if (s.stale && s.lastReceived > s.staleSince) recover(s)
                val call = inCall(s)
                val dead = if (call) minOf(LinkTiming.CALL_DEAD_MS, profile.deadAfterMs) else profile.deadAfterMs
                val state = LinkTiming.State(s.lastReceived, s.lastSent, s.lastPing, s.quietProbeAt)
                // Die Nachfrage wartet noch hinter einem großen Frame, der gerade hinausgeht: nicht trennen, solange er vorankommt.
                var writing = false
                when (LinkTiming.check(now, state, profile, pinger, dead)) {
                    LinkTiming.Action.CLOSE -> if (LinkTiming.writing(now, s.lastChunkSent)) {
                        writing = true
                    } else {
                        Log.i(TAG, "${s.shortId} antwortet nach Stille nicht (${s.kind.label}) — Verbindung getrennt")
                        s.close()
                        break
                    }
                    LinkTiming.Action.PROBE -> if (s.sendSignal(FrameType.PING, ByteArray(0))) {
                        Log.d(TAG, "Seit ${(now - s.lastReceived) / 1000} s nichts von ${s.shortId} — nachfragen")
                        s.quietProbeAt = now
                        s.lastPing = now
                    }
                    // Im Anruf pingt watchCall ohnehin jede Sekunde.
                    LinkTiming.Action.PING -> if (!call && s.sendSignal(FrameType.PING, ByteArray(0))) s.lastPing = now
                    LinkTiming.Action.NONE -> Unit
                }
                if (call) {
                    watchCall(s, now)
                    s.lastPing = now
                    s.awaitPoke(CALL_TICK_MS)
                    continue
                }
                s.callWatchSince = 0
                if (writing) {
                    // Die Frist der Nachfrage ist schon um (nextCheck läge in der Vergangenheit): in festen Schritten wieder prüfen.
                    s.awaitPoke(WRITING_TICK_MS)
                    continue
                }
                // Umschläge gesendet, seitdem aber nichts gehört: nachfragen, statt bis zum Keepalive
                // ins Leere zu schreiben. Danach übernimmt der Mesh-Node oder ein Push weckt.
                val sent = s.lastEnvelopeSent
                if (sent > s.lastReceived && now - sent > SEND_PROBE_MS) {
                    // Auch hier: Geht gerade der nächste große Frame hinaus, wartet das PING dahinter – dann weiter nachfragen.
                    if (!isAlive(s) && !LinkTiming.writing(clock(), s.lastChunkSent)) {
                        Log.i(TAG, "${s.shortId} antwortet nicht mehr (${s.kind.label}) — Verbindung getrennt")
                        s.close()
                        break
                    }
                    continue
                }
                var next = LinkTiming.nextCheck(LinkTiming.State(s.lastReceived, s.lastSent, s.lastPing, s.quietProbeAt), profile, pinger, dead)
                if (sent > s.lastReceived) next = minOf(next, sent + SEND_PROBE_MS + 1)
                s.awaitPoke(next - clock())
            }
        }
        scope.launch { runCatching { onLinkUp(s) }.onFailure { Log.w(TAG, "Abgleich", it) } }
        try {
            withContext(readers) {
                while (!s.closed) {
                    val frame = s.link.receive()
                    s.lastReceived = clock()
                    if (s.firstFrame.complete(true)) {
                        s.shown = true
                        publishPeers()
                    }
                    // Eine hängende Verbindung meldet sich wieder: gleich weiter auf ihr, nicht erst bei der nächsten Prüfung.
                    if (s.stale && s.lastReceived > s.staleSince) recover(s)
                    handleFrame(s, frame)
                }
            }
        } catch (e: Exception) {
            if (!s.closed) Log.d(TAG, "Lesen von ${s.shortId} beendet: ${e.message}")
        } finally {
            writer.cancel()
            keepalive.cancel()
            unregister(s)
        }
    }

    /**
     * Anrufverbindung: jede Sekunde ein PING mit Vorrang. Kommt drei Sekunden lang gar nichts (Netzwechsel,
     * Funkloch), gilt sie als hängend: der Anruf zeigt „Verbindung wird wiederhergestellt“, und der
     * Mesh-Node baut sofort einen neuen Weg auf. Erholt sie sich vorher, geht es auf ihr weiter ([recover]).
     */
    private fun watchCall(s: Session, now: Long) {
        if (s.callWatchSince == 0L) s.callWatchSince = now
        s.sendSignal(FrameType.PING, ByteArray(0))
        if (s.stale || now - maxOf(s.lastReceived, s.callWatchSince) <= CALL_STALL_MS) return
        synchronized(sessionLock) {
            if (s.closed || s.stale) return
            s.markStale()
            if (sessions[s.id] === s && sessions.values.none { it.key == s.key && it.usable }) {
                s.lossAnnounced = true
                _linkLost.tryEmit(s.key)
                realtime?.onPeerLinkChanged(s.key, false)
            }
        }
        Log.i(TAG, "${s.kind.label}-Verbindung zu ${s.shortId} hängt seit ${(now - s.lastReceived) / 1000} s — suche neuen Weg")
        publishPeers()
    }

    /** Eine hängende Verbindung meldet sich wieder, und keine andere hat übernommen: weiter auf ihr. */
    private fun recover(s: Session) {
        synchronized(sessionLock) {
            if (!s.stale || s.closed || sessions[s.id] !== s) return
            if (sessions.values.any { it !== s && it.key == s.key && it.usable }) return
            s.stale = false
            if (s.lossAnnounced) {
                s.lossAnnounced = false
                realtime?.onPeerLinkChanged(s.key, true)
            }
        }
        Log.i(TAG, "${s.kind.label}-Verbindung zu ${s.shortId} antwortet wieder")
        publishPeers()
    }

    private suspend fun onLinkUp(s: Session) {
        // Konto zieht gerade um: kein Abgleich (Nachrichten bleiben, wo sie sind).
        if (holding) return
        // 0. Eigener Online-Status — klein, deshalb vor dem Abgleich. Als Antwortender auch die Info, die im Hello fehlte.
        callbacks.presenceFor(s.key)?.let { s.send(FrameType.PRESENCE, Codec.cbor.encodeToByteArray(PresenceSignal.serializer(), it)) }
        if (!s.link.initiator) s.send(FrameType.ABOUT, Codec.cbor.encodeToByteArray(AboutSignal.serializer(), callbacks.aboutFor(s.key)))
        val now = System.currentTimeMillis()
        // 1. Was direkt an die Gegenseite adressiert ist — begrenzt, der Rest kommt über das Inventar. Über den Mesh-Node nicht, was
        //    eben per Sammel-Ablage ins Postfach ging (der Empfänger holt es gerade dort, mesh.FanStore) – sonst trüge der Tunnel
        //    den ganzen Inhalt doch noch einmal.
        val direct = envelopes.idsForTag(s.tag, now).let { ids -> if (s.kind.nearby) ids else ids.filterNot(deferRemote) }
            .take(DIRECT_PUSH_LIMIT).toSet()
        direct.forEach { sendEnvelope(s, it) }
        // 2. Inventar: Weiterleitende holen sich alles, die anderen nur, was an eines
        //    ihrer Pseudonyme geht (das können wir ihnen nicht ansehen). Fremde Umschläge (zum Weiterreichen) nur an
        //    Geräte in der Nähe – über den Mesh-Node zöge das sonst den ganzen Speicher für andere durchs Mobilnetz. Dort
        //    auch von den eigenen nur die an Pseudonyme (bzw. an ein eigenes Gerät alles): Sonst bekäme jeder Tunnel einer
        //    Gruppennachricht die Köpfe aller anderen Empfänger – N² Einträge (InventoryRules).
        val hidden = if (s.kind.nearby) emptySet() else hiddenTags()
        val mine = ownDevice(s)
        val entries = envelopes.headers(now).filter {
            it.id !in direct && it.receivedFrom != s.key && (
                // Direkt an die Gegenseite, aber über der Grenze von 1. – ohne das bliebe der Rest bis zur nächsten Verbindung liegen.
                (it.tag == s.tag && (s.kind.nearby || !deferRemote(it.id))) || InventoryRules.offer(it.own, it.tag, s.kind.nearby, mine, hidden)
                )
        }
        entries.chunked(INVENTORY_CHUNK).forEach { chunk ->
            // Nicht in der Nähe: erst die Größen – wer Pseudonyme hat, holt im Mobilfunk zur Tarnung nur Kleines (CoverRules).
            if (!s.kind.nearby) sizesFrame(chunk.map { it.id })?.let { s.send(FrameType.INVENTORY_SIZES, it) }
            s.send(FrameType.INVENTORY, packInventory(chunk.map { it.id to it.tag }))
        }
        // 3. Zustellquittungen, damit die Gegenseite Zugestelltes verwerfen kann – nur, was seit dem letzten Abgleich
        //    dazukam (auch über einen Neustart hinweg, siehe doneSyncFile).
        loadDoneSync()
        val since = doneSyncedUntil[s.key] ?: 0L
        val chunks = tombstones.since(since, now, DONE_SYNC_LIMIT).chunked(INVENTORY_CHUNK)
        if (chunks.isEmpty()) markDoneSynced(s.key, now)
        chunks.forEachIndexed { i, chunk ->
            // Erst als erledigt merken, wenn der letzte Frame wirklich raus ist — sonst gehen
            // Quittungen verloren, wenn die Verbindung kurz danach ersetzt wird.
            s.send(FrameType.DONE, packDone(chunk.map { it.id to it.ackSecret!! })) {
                if (i == chunks.lastIndex) markDoneSynced(s.key, now)
            }
        }
        // 4. Profil- und Bannerbild nachladen, wenn sie sich geändert haben.
        if (callbacks.needsProfileMedia(s.key, s.hello.avatarHash?.toHex(), s.hello.bannerHash?.toHex())) {
            s.send(FrameType.PROFILE_REQUEST)
        }
        // 5. Geräteliste der Gegenseite anfragen, wenn ihr Hello eine neuere nennt.
        devices?.onDevicesLinkUp(s.key, s.hello)
    }

    private suspend fun handleFrame(s: Session, frame: Frame) {
        if (holding && frame.type !in HOLD_FRAMES) return
        when (frame.type) {
            // Mit Vorrang: hinter einer langen Warteschlange hielte uns die Gegenseite sonst für tot.
            // Mehrere PINGs hintereinander: ein PONG reicht (sonst wüchse die Schlange, wenn die Gegenseite nicht liest).
            FrameType.PING -> s.sendPong()
            FrameType.PONG -> Unit
            FrameType.ENVELOPE -> handleEnvelope(s, frame.body)
            FrameType.INVENTORY -> handleInventory(s, frame.body)
            FrameType.INVENTORY_SIZES -> unpackSizes(frame.body).forEach { (id, size) -> s.offeredSizes[id] = size }
            FrameType.WANT -> unpackIds(frame.body).distinct().take(MAX_WANT).forEach { id ->
                if (id !in s.known) sendEnvelope(s, id)
            }
            FrameType.DONE -> handleDone(s, frame.body)
            FrameType.PROFILE_REQUEST -> {
                val now = System.currentTimeMillis()
                if (now - s.lastProfileServed >= PROFILE_INTERVAL_MS) {
                    s.lastProfileServed = now
                    s.sendLazy(FrameType.PROFILE, {
                        Codec.cbor.encodeToByteArray(LinkProfile.serializer(), callbacks.linkProfile(s.key))
                    })
                }
            }
            FrameType.PROFILE -> runCatching {
                Codec.cbor.decodeFromByteArray(LinkProfile.serializer(), frame.body)
            }.getOrNull()?.let { callbacks.onPeerProfile(s.key, it) }
            FrameType.ABOUT -> runCatching {
                Codec.cbor.decodeFromByteArray(AboutSignal.serializer(), frame.body)
            }.getOrNull()?.let { signal ->
                if (!signal.hidden && signal.about != s.about) {
                    s.about = signal.about.take(MAX_ABOUT_CHARS)
                    publishPeers()
                }
                callbacks.onPeerAbout(s.key, signal)
            }
            FrameType.TYPING -> runCatching {
                Codec.cbor.decodeFromByteArray(TypingSignal.serializer(), frame.body)
            }.getOrNull()?.let { signal ->
                val account = accountOf(s.key)
                _typing.update {
                    if (signal.typing) it + (account to TypingState(signal.groupId, System.currentTimeMillis() + TYPING_TTL_MS, signal.recording))
                    else it - account
                }
                if (signal.typing) scheduleTypingExpiry()
            }
            FrameType.PRESENCE -> runCatching {
                Codec.cbor.decodeFromByteArray(PresenceSignal.serializer(), frame.body)
            }.getOrNull()?.let { signal ->
                val now = System.currentTimeMillis()
                val lastActive = signal.lastActiveAgoMs?.let { now - it.coerceIn(0, now) } ?: 0L
                _presence.update { it + (accountOf(s.key) to PeerPresence(signal.active, lastActive)) }
                callbacks.onPeerPresence(s.key, signal.active, lastActive)
            }
            FrameType.CALL_SIGNAL -> runCatching {
                Codec.cbor.decodeFromByteArray(CallSignal.serializer(), frame.body)
            }.getOrNull()?.let { realtime?.onCallSignal(s.key, it) }
            FrameType.CALL_AUDIO -> realtime?.onCallAudio(s.key, frame.body)
            FrameType.CALL_VIDEO -> realtime?.onCallVideo(s.key, frame.body)
            FrameType.RADIO_SIGNAL -> runCatching {
                Codec.cbor.decodeFromByteArray(RadioSignal.serializer(), frame.body)
            }.getOrNull()?.let { radio?.onRadioSignal(s.key, it) }
            FrameType.RADIO_AUDIO -> radio?.onRadioAudio(s.key, frame.body)
            FrameType.SOS -> sos?.onSosFrame(s.key, s.kind, frame.body)
            FrameType.DEVICES_REQUEST, FrameType.DEVICES -> devices?.onDevicesFrame(s.key, frame.type, frame.body)
            FrameType.PAIR, FrameType.PAIR_DATA -> pairing?.onPairFrame(s.key, frame.type, frame.body)
            FrameType.PSEUDONYM -> pseudonyms?.onPseudonymFrame(s.key, s.kind, frame.body)
            FrameType.GAP -> gaps?.onGapFrame(s.key, frame.body)
            FrameType.NET_SIGNAL -> netSignals?.onNetSignal(s.key, frame.body)
            FrameType.NET_PRESENCE -> netSignals?.onNetPresence(s.key, frame.body)
            FrameType.FILE_QUERY, FrameType.FILE_HAVE, FrameType.FILE_REQUEST, FrameType.FILE_CHUNK ->
                files?.onFileFrame(s.key, frame.type, frame.body)
            else -> Log.d(TAG, "Unbekannter Frame-Typ ${frame.type}")
        }
    }

    private fun sendEnvelope(s: Session, id: String) {
        s.known += id
        var loaded: EnvelopeEntity? = null
        s.sendLazy(FrameType.ENVELOPE, { envelopes.get(id)?.also { loaded = it }?.data }) {
            val entity = loaded ?: return@sendLazy
            if (entity.own) {
                if (!entity.transmitted) envelopes.markTransmitted(id)
                // Zustellweg: direkt an das Gerät des Empfängers (sein Tag) oder an ein anderes zum Weiterreichen.
                callbacks.onEnvelopeSent(id, s.kind, s.tag == entity.tag, entity.hops)
            }
        }
    }

    private suspend fun handleInventory(s: Session, body: ByteArray) {
        val entries = unpackInventory(body)
        entries.forEach { s.known += it.first }
        val ids = entries.map { it.first }
        val have = HashSet<String>()
        ids.chunked(SQL_CHUNK).forEach { chunk ->
            have += envelopes.existingIds(chunk)
            have += tombstones.existingIds(chunk)
        }
        val fresh = entries.filter { (id, _) -> id !in have && id !in coverSeen }
        val want = when {
            // Weiterleitende holen alles; in der Nähe mit Pseudonymen ebenso (Tarnung wie bisher).
            relayAllowed(s) || (s.kind.nearby && ownTags.size > 1) -> fresh.map { it.first }
            // Ohne Pseudonyme bzw. von einem eigenen Gerät (es kennt sie ohnehin): nur, was an uns geht.
            s.kind.nearby || ownTags.size <= 1 || ownDevice(s) -> fresh.filter { ownTags.containsKey(it.second) }.map { it.first }
            // Über den Mesh-Node mit Pseudonymen: Tarnabruf mit Grenzen – einheitlich für eigene und fremde Pseudonym-Tags.
            else -> {
                val isMetered = runCatching { metered() }.getOrDefault(true)
                val offers = fresh.map { (id, tag) -> CoverRules.Offer(id, tag, s.offeredSizes[id]) }
                CoverRules.select(offers, setOf(myTag), cover = true, metered = isMetered, budgetLeft = coverBudget.left(isMetered, System.currentTimeMillis()))
            }
        }
        if (want.isNotEmpty()) s.send(FrameType.WANT, packIds(want.take(MAX_WANT)))
    }

    private suspend fun handleEnvelope(s: Session, bytes: ByteArray) {
        val envelope = runCatching { Envelope.decode(bytes) }.getOrElse {
            Log.d(TAG, "Ungültiger Umschlag von ${s.shortId}: ${it.message}")
            return
        }
        val id = envelope.id.toHex()
        s.known += id
        val now = System.currentTimeMillis()
        if (envelope.expiresAt <= now || envelope.createdAt > now + MAX_CLOCK_SKEW_MS ||
            envelope.expiresAt > now + MAX_TTL_MS
        ) return
        if (!EnvelopeCrypto.hasValidId(envelope)) {
            Log.w(TAG, "Umschlag mit gefälschter ID von ${s.shortId}")
            return
        }
        val tag = envelope.tag.toHex()
        val owner = ownTags[tag]

        intake.withLock {
            if (envelopes.existingIds(listOf(id)).isNotEmpty()) return
            val tombstone = tombstoneOf(id, envelope)
            if (tombstone != null) {
                // Schon zugestellt: Quittung noch einmal schicken, damit die Gegenseite aufräumt
                // (nicht für Pseudonyme — das verriete, wem sie gehören).
                if (tombstone.ackSecret != null && (owner == null || owner === device)) {
                    s.send(FrameType.DONE, packDone(listOf(id to tombstone.ackSecret)))
                }
                return
            }

            if (owner != null) {
                val opened = runCatching { EnvelopeCrypto.open(owner, envelope) }.getOrElse {
                    Log.d(TAG, "Umschlag $id ließ sich nicht öffnen: ${it.message}")
                    return
                }
                // Erst verarbeiten, dann quittieren: scheitert die Verarbeitung (z. B. Speicher voll),
                // bleibt der Umschlag unterwegs und kommt später erneut.
                val senderDevice = opened.senderKey.toHex()
                val arrival = EnvelopeArrival(id, s.kind, fromSender = s.key == senderDevice, hops = envelope.hops, expiresAt = envelope.expiresAt)
                val processed = runCatching {
                    callbacks.onEnvelopeOpened(senderDevice, opened.payload, owner.publicKey.toHex(), arrival)
                }
                if (processed.isFailure) {
                    val error = processed.exceptionOrNull()
                    if (error is EnvelopeRefused) {
                        tombstones.insert(TombstoneEntity(id, null, now, envelope.expiresAt))
                        return
                    }
                    if (error is EnvelopeHeldBack) {
                        Log.d(TAG, "Umschlag $id zurückgehalten — kommt später erneut")
                    } else {
                        Log.e(TAG, "Verarbeitung von $id fehlgeschlagen — keine Quittung", error)
                    }
                    return
                }
                tombstones.insert(TombstoneEntity(id, opened.ackSecret, now, envelope.expiresAt))
                val done = packDone(listOf(id to opened.ackSecret))
                if (owner === device) {
                    sessions.values.forEach { it.send(FrameType.DONE, done) }
                } else {
                    // Pseudonym: nicht sofort an den Überbringer zurück, sondern verzögert an alle.
                    scope.launch {
                        delay(PSEUDONYM_DONE_DELAY_MS + Crypto.random.nextInt(PSEUDONYM_DONE_JITTER_MS))
                        sessions.values.forEach { it.send(FrameType.DONE, done) }
                    }
                }
                return
            }

            if (!relayAllowed(s)) {
                // Nur zur Tarnung angefordert (siehe handleInventory): verwerfen, nicht erneut holen.
                if (coverSeen.size > COVER_SEEN_MAX) coverSeen.clear()
                coverSeen += id
                // Über den Mesh-Node zählt es gegen das Tagesbudget des Tarnabrufs (CoverRules).
                if (!s.kind.nearby) coverBudget.spend(runCatching { metered() }.getOrDefault(true), bytes.size, now)
                return
            }
            if (envelope.hops >= MAX_HOPS) return
            val forwarded = envelope.withHops(envelope.hops + 1)
            val entity = EnvelopeEntity(
                id = id,
                tag = tag,
                ackHash = envelope.ackHash.toHex(),
                createdAt = envelope.createdAt,
                expiresAt = envelope.expiresAt,
                hops = forwarded.hops,
                size = forwarded.size,
                data = forwarded.encode(),
                own = false,
                receivedFrom = s.key,
                storedAt = now,
            )
            envelopes.insert(entity)
            enforceRelayLimit(added = entity.size.toLong())
            distribute(entity, exclude = s)
        }
    }

    /**
     * Grabstein zu [envelope]; null = noch nicht angekommen. Ein Grabstein mit einer Quittung, die nicht zu diesem Umschlag passt,
     * zählt nicht und fällt weg: Eine Sammel-Ablage nennt den Umschlag, den sie ersetzt, nur ([Payload.Shared.replaces]) – sonst
     * könnte ein Kontakt mit einer fremden Umschlag-ID die Nachricht eines anderen verschwinden lassen.
     */
    private suspend fun tombstoneOf(id: String, envelope: Envelope): TombstoneEntity? {
        val tombstone = tombstones.get(id) ?: return null
        if (tombstone.ackSecret == null || EnvelopeCrypto.verifyAck(envelope.ackHash, tombstone.ackSecret)) return tombstone
        Log.w(TAG, "Grabstein zu $id passt nicht zum Umschlag – verworfen")
        tombstones.delete(id)
        return null
    }

    /** Quittungen von [s] – oder ohne Verbindung ([s] = null, aus einer Zustellweg-Meldung, siehe [confirmAcks]). */
    private suspend fun handleDone(s: Session?, body: ByteArray) {
        val entries = unpackDone(body)
        val confirmed = mutableListOf<Pair<String, ByteArray>>()
        val now = System.currentTimeMillis()
        intake.withLock {
            for ((id, secret) in entries) {
                s?.known?.add(id)
                val entity = envelopes.get(id) ?: continue
                if (!EnvelopeCrypto.verifyAck(entity.ackHash.hexToBytes(), secret)) {
                    Log.w(TAG, "Falsche Quittung für $id von ${s?.shortId ?: "einer Zustellweg-Meldung"}")
                    continue
                }
                envelopes.delete(id)
                if (!entity.own) relayBytes.updateAndGet { if (it < 0) it else maxOf(0L, it - entity.size) }
                tombstones.insert(TombstoneEntity(id, secret, now, entity.expiresAt))
                if (entity.own) callbacks.onEnvelopeDelivered(id)
                confirmed += id to secret
            }
        }
        if (confirmed.isNotEmpty()) {
            val packed = packDone(confirmed)
            sessions.values.filter { it !== s }.forEach { it.send(FrameType.DONE, packed) }
        }
    }

    /**
     * Quittungen, die nicht über eine Verbindung kamen: Der Empfänger holte unsere Umschläge aus dem Postfach eines Mesh-Nodes und
     * meldet ihre Quittungsgeheimnisse im Zustellweg (mesh.Mailbox). Geprüft wie DONE und an verbundene Geräte weitergegeben; im
     * Hintergrund, weil die Meldung selbst gerade verarbeitet wird.
     */
    fun confirmAcks(entries: List<Pair<String, ByteArray>>) {
        val valid = entries.filter { (id, secret) -> id.length == 32 && secret.size == 32 }
        if (valid.isEmpty()) return
        scope.launch { runCatching { handleDone(null, packDone(valid)) }.onFailure { Log.w(TAG, "Quittungen aus dem Zustellweg", it) } }
    }

    /**
     * Ein Umschlag aus dem Postfach eines Mesh-Nodes (mesh.Mailbox): wie ein direkt empfangener, nur ohne Verbindung – prüfen,
     * öffnen, verarbeiten, quittieren (DONE an alle verbundenen Geräte; dem Absender bringt der Zustellweg die Quittung mit).
     * Liegen bleibt er nur, wenn die Verarbeitung gerade nicht geht ([MailboxIntake.HELD]).
     */
    suspend fun receiveFromMailbox(bytes: ByteArray, blob: ByteArray? = null): MailboxIntake {
        // Konto zieht um: nichts annehmen und nichts quittieren – es bleibt im Postfach und geht ans neue Handy.
        if (holding) return MailboxIntake.HELD
        val envelope = runCatching { Envelope.decode(bytes) }.getOrNull() ?: return MailboxIntake.INVALID
        val id = envelope.id.toHex()
        val now = System.currentTimeMillis()
        if (envelope.expiresAt <= now || envelope.createdAt > now + MAX_CLOCK_SKEW_MS || envelope.expiresAt > now + MAX_TTL_MS) {
            return MailboxIntake.INVALID
        }
        if (!EnvelopeCrypto.hasValidId(envelope)) return MailboxIntake.INVALID
        val owner = ownTags[envelope.tag.toHex()] ?: return MailboxIntake.INVALID
        intake.withLock {
            if (tombstoneOf(id, envelope) != null || envelopes.existingIds(listOf(id)).isNotEmpty()) return MailboxIntake.KNOWN
            val opened = runCatching { EnvelopeCrypto.open(owner, envelope) }.getOrElse {
                Log.d(TAG, "Umschlag $id aus dem Postfach ließ sich nicht öffnen: ${it.message}")
                return MailboxIntake.INVALID
            }
            val senderDevice = opened.senderKey.toHex()
            val arrival = EnvelopeArrival(
                id, TransportKind.RELAY, fromSender = false, hops = envelope.hops, expiresAt = envelope.expiresAt,
                mailbox = true, ack = opened.ackSecret, blob = blob,
            )
            val processed = runCatching { callbacks.onEnvelopeOpened(senderDevice, opened.payload, owner.publicKey.toHex(), arrival) }
            if (processed.isFailure) {
                val error = processed.exceptionOrNull()
                if (error is EnvelopeRefused) {
                    tombstones.insert(TombstoneEntity(id, null, now, envelope.expiresAt))
                    return MailboxIntake.ACCEPTED
                }
                if (error !is EnvelopeHeldBack) Log.e(TAG, "Verarbeitung von $id aus dem Postfach fehlgeschlagen – bleibt liegen", error)
                return MailboxIntake.HELD
            }
            tombstones.insert(TombstoneEntity(id, opened.ackSecret, now, envelope.expiresAt))
            val done = packDone(listOf(id to opened.ackSecret))
            if (owner === device) {
                sessions.values.forEach { it.send(FrameType.DONE, done) }
            } else {
                // Pseudonym: nicht sofort, sondern verzögert an alle (wie bei direkt empfangenen).
                scope.launch {
                    delay(PSEUDONYM_DONE_DELAY_MS + Crypto.random.nextInt(PSEUDONYM_DONE_JITTER_MS))
                    sessions.values.forEach { it.send(FrameType.DONE, done) }
                }
            }
        }
        return MailboxIntake.ACCEPTED
    }

    /** Neuen Umschlag an passende Verbindungen verteilen – fremde zum Weiterreichen nur an Geräte in der Nähe. */
    private suspend fun distribute(entity: EnvelopeEntity, exclude: Session?) {
        for (s in sessions.values) {
            if (s === exclude || entity.id in s.known) continue
            if (s.tag == entity.tag) {
                sendEnvelope(s, entity.id)
            } else if (InventoryRules.offer(entity.own, entity.tag, s.kind.nearby, ownDevice(s), if (s.kind.nearby) emptySet() else hiddenTags())) {
                if (!s.kind.nearby) s.send(FrameType.INVENTORY_SIZES, packSizes(listOf(entity.id to entity.size)))
                s.send(FrameType.INVENTORY, packInventory(listOf(entity.id to entity.tag)))
            }
        }
    }

    /**
     * Weiterreichen für andere („Nachrichten für andere“) nur über Verbindungen in der Nähe: über den Mesh-Node erreicht der
     * Empfänger den Absender selbst, und das Mobilnetz trüge sonst bis zum ganzen Speicher für andere.
     */
    private fun relayAllowed(s: Session): Boolean = s.kind.nearby && callbacks.relayEnabled()

    /** Eigene, frisch erzeugte Umschläge losschicken. */
    fun announce(envelopeIds: List<String>) {
        if (envelopeIds.isEmpty()) return
        scope.launch {
            for (id in envelopeIds) {
                val entity = envelopes.get(id) ?: continue
                distribute(entity, exclude = null)
            }
        }
    }

    /** Netze über eine Bridge: NET_SIGNAL an die Bridge [peerKey] – nur über eine bestehende Verbindung; false = keine. */
    fun sendNetSignal(peerKey: String, body: ByteArray): Boolean = sendNetFrame(peerKey, FrameType.NET_SIGNAL, body)

    /** Netze über eine Bridge: NET_WATCH („schaut hin“) an die Bridge [peerKey] – nur über eine bestehende Verbindung. */
    fun sendNetWatch(peerKey: String, body: ByteArray): Boolean = sendNetFrame(peerKey, FrameType.NET_WATCH, body)

    private fun sendNetFrame(peerKey: String, type: Int, body: ByteArray): Boolean {
        val targets = sessions.values.filter { it.key == peerKey }
        targets.forEach { it.send(type, body) }
        return targets.isNotEmpty()
    }

    fun sendTyping(peerKeys: Collection<String>, groupId: String?, typing: Boolean, recording: Boolean = false) {
        val body = Codec.cbor.encodeToByteArray(TypingSignal.serializer(), TypingSignal(groupId, typing, recording && typing))
        sessions.values.filter { it.key in peerKeys }.forEach { it.send(FrameType.TYPING, body) }
    }

    /** Eigenen Online-Status an alle direkt verbundenen Geräte — für jedes je nach Datenschutz. */
    fun broadcastPresence() {
        scope.launch {
            sessions.values.groupBy { it.key }.forEach { (key, list) ->
                val signal = runCatching { callbacks.presenceFor(key) }.getOrNull() ?: return@forEach
                val body = Codec.cbor.encodeToByteArray(PresenceSignal.serializer(), signal)
                list.forEach { it.send(FrameType.PRESENCE, body) }
            }
        }
    }

    /** Profiländerung an alle direkt verbundenen Geräte schicken. */
    fun broadcastProfile() {
        scope.launch {
            sessions.values.forEach { session ->
                val body = Codec.cbor.encodeToByteArray(LinkProfile.serializer(), callbacks.linkProfile(session.key))
                session.send(FrameType.PROFILE, body)
            }
        }
    }

    /** Beste Verbindung zu einem Gerät (WLAN vor Bluetooth); eine hängende nur, wenn es keine andere gibt. */
    private fun bestSession(key: String): Session? =
        sessions.values.filter { it.key == key && !it.closed }.maxWithOrNull(compareBy({ it.usable }, { it.kind.medium }))

    fun sendCallSignal(peerKey: String, signal: CallSignal): Boolean {
        val s = bestSession(peerKey) ?: return false
        return s.sendSignal(FrameType.CALL_SIGNAL, Codec.cbor.encodeToByteArray(CallSignal.serializer(), signal))
    }

    fun sendCallAudio(peerKey: String, data: ByteArray): Boolean =
        bestSession(peerKey)?.sendRealtime(FrameType.CALL_AUDIO, data) ?: false

    /**
     * Ein Videobild (alle Fragmente) an die beste Verbindung. false = verworfen, weil die
     * Leitung nicht nachkommt — Ton und Signale warten nie hinter Video.
     */
    fun sendCallVideo(peerKey: String, fragments: List<ByteArray>): Boolean =
        bestSession(peerKey)?.sendVideo(FrameType.CALL_VIDEO, fragments) ?: false

    fun transportTo(peerKey: String): TransportKind? = bestSession(peerKey)?.kind

    /** Funk: Kanal belegen/freigeben – mit Vorrang, geht nicht verloren. */
    fun sendRadioSignal(peerKey: String, signal: RadioSignal): Boolean {
        val s = bestSession(peerKey) ?: return false
        return s.sendSignal(FrameType.RADIO_SIGNAL, Codec.cbor.encodeToByteArray(RadioSignal.serializer(), signal))
    }

    /** Funk: ein Tonpaket mit Vorrang wie Anrufton (bei Rückstau fliegen die ältesten raus). */
    fun sendRadioAudio(peerKey: String, data: ByteArray): Boolean =
        bestSession(peerKey)?.sendRealtime(FrameType.RADIO_AUDIO, data) ?: false

    /**
     * Notruf an alle direkt verbundenen Geräte in der Nähe (WLAN, Bluetooth – nicht über Mesh-Nodes),
     * außer [except] (von dort kam er). Je Gerät nur über die beste Verbindung. Liefert die Anzahl.
     */
    fun sendSos(body: ByteArray, except: String? = null): Int {
        var n = 0
        sessions.values.filter { it.usable && it.key != except && it.kind.nearby }
            .groupBy { it.key }
            .forEach { (_, list) ->
                val best = list.maxBy { it.kind.medium }
                if (best.sendSignal(FrameType.SOS, body)) n++
            }
        return n
    }

    /** Notruf an ein bestimmtes Gerät (neue Verbindung), nur wenn es in der Nähe ist. */
    fun sendSosTo(peerKey: String, body: ByteArray): Boolean {
        val s = sessions.values.filter { it.usable && it.key == peerKey && it.kind.nearby }.maxByOrNull { it.kind.medium } ?: return false
        return s.sendSignal(FrameType.SOS, body)
    }

    /** Gerätelisten-Frame an die beste Verbindung zu [peerKey]. */
    fun sendDevicesFrame(peerKey: String, type: Int, body: ByteArray): Boolean {
        val s = bestSession(peerKey) ?: return false
        s.send(type, body)
        return true
    }

    /** Kopplungs-Frame an die beste Verbindung zu [peerKey]. */
    fun sendPairFrame(peerKey: String, type: Int, body: ByteArray): Boolean {
        val s = bestSession(peerKey)?.takeIf { it.usable } ?: return false
        s.send(type, body)
        return true
    }

    /**
     * Mehrgeräte Phase 7: Pseudonym-Frame an [peerKey] – nur über eine Verbindung in der Nähe (WLAN, Bluetooth), nie über
     * einen Mesh-Node. false = keine solche Verbindung.
     */
    fun sendPseudonymFrame(peerKey: String, body: ByteArray): Boolean {
        val s = sessions.values.filter { it.usable && it.key == peerKey && it.kind.nearby }.maxByOrNull { it.kind.medium } ?: return false
        s.send(FrameType.PSEUDONYM, body)
        return true
    }

    /** Mehrgeräte Phase 7: Gibt es zu [peerKey] eine Verbindung in der Nähe (nicht über einen Mesh-Node)? */
    fun hasNearbyLink(peerKey: String): Boolean = sessions.values.any { it.usable && it.key == peerKey && it.kind.nearby }

    /**
     * Frame des Lückenfüllers an die beste brauchbare Verbindung zu [peerKey]; der Inhalt entsteht erst beim Senden
     * ([supplier], null = nichts senden) – so hält die Warteschlange auch bei vielen Nachrichten nur kleine Einträge.
     * [onSent] = ist auf der Leitung.
     */
    fun sendGapFrame(peerKey: String, supplier: suspend () -> ByteArray?, onSent: (suspend () -> Unit)? = null): Boolean {
        val s = bestSession(peerKey)?.takeIf { it.usable } ?: return false
        s.sendLazy(FrameType.GAP, supplier, onSent)
        return true
    }

    fun sendFileFrame(peerKey: String, type: Int, body: ByteArray): Boolean {
        val s = bestSession(peerKey) ?: return false
        s.send(type, body)
        return true
    }

    /** Wie [sendFileFrame], lädt den Inhalt (z. B. einen Block) aber erst beim Senden. */
    fun sendFileFrameLazy(peerKey: String, type: Int, supplier: suspend () -> ByteArray?): Boolean {
        val s = bestSession(peerKey) ?: return false
        s.sendLazy(type, supplier)
        return true
    }

    fun connectedKeys(): List<String> = sessions.values.map { it.key }.distinct()

    fun disconnect(key: String) {
        sessions.values.filter { it.key == key }.forEach { it.close() }
    }

    /** Alle Verbindungen eines Wegs trennen – etwa die Tunnel über Mesh-Nodes nach einem Proxy-Wechsel; sie bauen sich neu auf. */
    fun disconnectKind(kind: TransportKind) {
        sessions.values.filter { it.kind == kind }.forEach { it.close() }
    }

    /**
     * Konto [account] gerade blockiert: Verbindungen zu seinen Geräten trennen – auch zu einem, dessen Liste wir nicht kennen,
     * das sich im Hello aber zu ihm zählt. Vorher noch Profil und Online-Status, wie er sie jetzt sehen darf (ohne Bild und
     * Info, offline ohne „zuletzt online“) – seine App löscht damit, was sie bisher zeigte.
     */
    fun shutOut(account: String) {
        scope.launch {
            val of = { s: Session -> s.key == account || accountOf(s.key) == account || s.hello.account?.toHex() == account }
            for (s in sessions.values.filter { of(it) && !it.closed }) {
                val sent = CompletableDeferred<Unit>()
                runCatching { callbacks.linkProfile(s.key) }.getOrNull()?.let {
                    s.send(FrameType.PROFILE, Codec.cbor.encodeToByteArray(LinkProfile.serializer(), it))
                }
                val presence = runCatching { callbacks.presenceFor(s.key) }.getOrNull()
                if (presence != null) {
                    s.send(FrameType.PRESENCE, Codec.cbor.encodeToByteArray(PresenceSignal.serializer(), presence)) { sent.complete(Unit) }
                } else {
                    sent.complete(Unit)
                }
                withTimeoutOrNull(SHUT_OUT_FLUSH_MS) { sent.await() }
                s.close()
            }
        }
    }

    private var typingExpiryJob: Job? = null

    private fun scheduleTypingExpiry() {
        if (typingExpiryJob?.isActive == true) return
        typingExpiryJob = scope.launch {
            while (_typing.value.isNotEmpty()) {
                delay(1000)
                val now = System.currentTimeMillis()
                _typing.update { map -> map.filterValues { it.until > now } }
            }
        }
    }

    /**
     * Speicher für andere begrenzen. Die Summe wird mitgezählt ([relayBytes], [added] = eben gespeichert) statt je Umschlag
     * über alle Zeilen summiert; erst über der Grenze zählt die Datenbank nach und räumt bis [RELAY_LOW_WATER] auf – so
     * folgt nicht auf jeden weiteren Umschlag gleich die nächste Runde. [recount]: Summe neu aus der Datenbank.
     */
    private suspend fun enforceRelayLimit(added: Long = 0, recount: Boolean = false) {
        val limit = callbacks.relayLimitBytes()
        val known = relayBytes.get()
        val estimate = if (recount || known < 0) envelopes.relayStats().bytes.also { relayBytes.set(it) } else relayBytes.addAndGet(added)
        if (estimate <= limit) return
        val target = (limit * RELAY_LOW_WATER).toLong()
        var stats = envelopes.relayStats()
        while (stats.bytes > target && stats.count > 0) {
            envelopes.oldestRelayIds(20).forEach { envelopes.delete(it) }
            stats = envelopes.relayStats()
        }
        relayBytes.set(stats.bytes)
    }

    private suspend fun cleanup() {
        val now = System.currentTimeMillis()
        val expired = envelopes.expiredOwn(now)
        if (expired.isNotEmpty()) callbacks.onEnvelopesExpired(expired)
        envelopes.deleteExpired(now)
        tombstones.deleteExpired(now)
        // Abgelaufene (und anderswo gelöschte) Umschläge: einmal je Lauf neu zählen.
        enforceRelayLimit(recount = true)
    }

    fun clearRelayStore() {
        scope.launch {
            envelopes.clearRelay()
            relayBytes.set(0)
        }
    }

    // ---------------------------------------------------------------- Quittungs-Stand je Gegenstelle

    private suspend fun loadDoneSync() {
        if (!doneSyncLoaded.compareAndSet(false, true)) return
        val file = doneSyncFile ?: return
        val text = withContext(Dispatchers.IO) { runCatching { file.takeIf { it.exists() }?.readText() }.getOrNull() } ?: return
        DoneSyncMarks.decode(myKey, text).forEach { (key, until) -> doneSyncedUntil.merge(key, until, ::maxOf) }
    }

    private fun markDoneSynced(key: String, until: Long) {
        doneSyncedUntil.merge(key, until, ::maxOf)
        if (doneSyncFile == null || doneSyncSave?.isActive == true) return
        // Gebündelt schreiben: Viele Verbindungen kurz hintereinander kosten so nur einen Schreibvorgang.
        doneSyncSave = scope.launch {
            delay(DONE_SYNC_SAVE_DELAY_MS)
            saveDoneSync()
        }
    }

    private fun saveDoneSync() {
        val file = doneSyncFile ?: return
        runCatching {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(DoneSyncMarks.encode(myKey, HashMap(doneSyncedUntil)))
            if (!tmp.renameTo(file)) error("nicht umbenannt")
        }.onFailure { Log.w(TAG, "Quittungs-Stand nicht gespeichert: ${it.message}") }
    }

    // ---------------------------------------------------------------- Kodierung

    private fun packInventory(entries: List<Pair<String, String>>): ByteArray {
        val out = ByteArrayOutputStream(entries.size * 32)
        entries.forEach { (id, tag) ->
            out.write(id.hexToBytes())
            out.write(tag.hexToBytes())
        }
        return out.toByteArray()
    }

    private fun unpackInventory(body: ByteArray): List<Pair<String, String>> {
        val n = body.size / 32
        return List(n) { i ->
            body.copyOfRange(i * 32, i * 32 + 16).toHex() to body.copyOfRange(i * 32 + 16, i * 32 + 32).toHex()
        }
    }

    /** Größen zu [ids] aus dem Speicher (die Spalte steht vor den Daten, das Lesen bleibt billig); null = keine. */
    private suspend fun sizesFrame(ids: List<String>): ByteArray? {
        val sizes = ids.chunked(SQL_CHUNK).flatMap { envelopes.sizes(it) }
        return if (sizes.isEmpty()) null else packSizes(sizes.map { it.id to it.size })
    }

    private fun packSizes(entries: List<Pair<String, Int>>): ByteArray {
        val buf = ByteBuffer.allocate(entries.size * 20)
        entries.forEach { (id, size) ->
            buf.put(id.hexToBytes())
            buf.putInt(size)
        }
        return buf.array()
    }

    private fun unpackSizes(body: ByteArray): List<Pair<String, Int>> {
        val buf = ByteBuffer.wrap(body)
        return List(body.size / 20) {
            val id = ByteArray(16).also { buf.get(it) }.toHex()
            id to buf.getInt().coerceIn(0, Envelope.MAX_SIZE)
        }
    }

    private fun packIds(ids: List<String>): ByteArray {
        val buf = ByteBuffer.allocate(ids.size * 16)
        ids.forEach { buf.put(it.hexToBytes()) }
        return buf.array()
    }

    private fun unpackIds(body: ByteArray): List<String> =
        List(body.size / 16) { i -> body.copyOfRange(i * 16, i * 16 + 16).toHex() }

    private fun packDone(entries: List<Pair<String, ByteArray>>): ByteArray {
        val buf = ByteBuffer.allocate(entries.size * 48)
        entries.forEach { (id, secret) ->
            buf.put(id.hexToBytes())
            buf.put(secret)
        }
        return buf.array()
    }

    private fun unpackDone(body: ByteArray): List<Pair<String, ByteArray>> =
        List(body.size / 48) { i ->
            body.copyOfRange(i * 48, i * 48 + 16).toHex() to body.copyOfRange(i * 48 + 16, i * 48 + 48)
        }

    companion object {
        private const val TAG = "Mesh"
        private const val HANDSHAKE_TIMEOUT_MS = 20_000L

        /** Was ein Gerät beim Konto-Umzug ([holding]) noch spricht: Lebenszeichen und Kopplung. */
        private val HOLD_FRAMES = setOf(FrameType.PING, FrameType.PONG, FrameType.PAIR, FrameType.PAIR_DATA)

        /** Länger nimmt „In der Nähe“ keine Info an (wie ChatRepository.MAX_ABOUT). */
        private const val MAX_ABOUT_CHARS = 140

        /** So lange wartet [connectStream] auf den ersten Frame der Gegenseite, bevor es die Verbindung als gelungen meldet. */
        private const val FIRST_FRAME_WAIT_MS = 4_000L

        /** So lange bleibt die WLAN-Adresse eines abgewiesenen Geräts gesperrt ([refusesAddress]). */
        private const val REFUSED_HOST_MS = 10 * 60_000L

        /** So lange darf das letzte Profil an einen eben Blockierten unterwegs sein, bevor die Verbindung endet ([shutOut]). */
        private const val SHUT_OUT_FLUSH_MS = 3_000L

        /** So lange bleibt eine überflüssige Verbindung offen, die eine andere Geräteliste nennt (Listenvergleich). */
        private const val LIST_CHECK_MS = 8_000L

        /** Threads für das blockierende Lesen (siehe [readers]) – mehr als Tunnel am Mesh-Node erlaubt sind. */
        private const val READER_THREADS = 256

        /** Threads für blockierende Handshakes ([handshakes]) – doppelt so viele, wie eingehend zugleich laufen dürfen. */
        private const val HANDSHAKE_THREADS = 64

        /** Eingehende Handshakes zugleich: insgesamt und je WLAN-Adresse (zwei Profile auf einem Gerät teilen sich eine). */
        private const val MAX_INBOUND_HANDSHAKES = 32
        private const val MAX_INBOUND_HANDSHAKES_PER_HOST = 6

        /** Solange ein großer Frame hinausgeht und die Nachfrage dahinter wartet: so oft wieder prüfen. */
        private const val WRITING_TICK_MS = 1_000L

        /** So viel Tiefschlaf seit der letzten Prüfung gilt als „das Handy hat geschlafen“ (nur fürs Log). */
        private const val SLEEP_GAP_MS = 5_000L

        /** Höchstens so viele Anruf-, Funk- und Lebenszeichen-Signale in der Schlange einer Verbindung. */
        private const val SIGNAL_QUEUE = 256

        /** So viele Umschlag-IDs merkt sich eine Verbindung als „hat die Gegenseite“. */
        private const val KNOWN_MAX = 20_000

        /** Über der Grenze des Speichers für andere bis auf diesen Anteil aufräumen. */
        private const val RELAY_LOW_WATER = 0.9

        /** Quittungs-Stand so lange nach der letzten Änderung schreiben. */
        private const val DONE_SYNC_SAVE_DELAY_MS = 5_000L

        /** So lange nach einem gesendeten Umschlag ohne Lebenszeichen wird nachgefragt. */
        private const val SEND_PROBE_MS = 8_000L
        private const val PROBE_TIMEOUT_MS = 5_000L

        /** So lange still: vor dem nächsten Umschlag bzw. beim Öffnen der App erst nachfragen ([Session.quietProbeAt]). */
        private const val QUIET_MS = 15_000L

        private const val PROBE_POLL_MS = 100L

        /** Anrufverbindung: so oft prüfen, und so lange Stille heißt „hängt“. */
        private const val CALL_TICK_MS = 1_000L
        private const val CALL_STALL_MS = 3_000L
        private const val CALL_PROBE_TIMEOUT_MS = 1_000L
        private const val TYPING_TTL_MS = 6_000L
        private const val REALTIME_QUEUE = 25

        /** Höchstens so viele Video-Bytes in der Warteschlange einer Verbindung (≈ 0,3 s bei 800 kbit/s). */
        private const val VIDEO_BACKLOG_BYTES = 32 * 1024
        private const val MAX_QUEUED = 4096
        private const val DIRECT_PUSH_LIMIT = 500
        private const val PROFILE_INTERVAL_MS = 30_000L
        private const val PSEUDONYM_DONE_DELAY_MS = 20_000L
        private const val PSEUDONYM_DONE_JITTER_MS = 70_000
        private const val COVER_SEEN_MAX = 20_000

        /** So viele Größen angebotener Umschläge merkt sich eine Verbindung ([Session.offeredSizes]). */
        private const val SIZES_MAX = 5_000

        /** So lange gelten die Tags der Pseudonyme anderer ([hiddenTags]) – neue anonyme Mitglieder kommen danach dazu. */
        private const val HIDDEN_TAGS_MS = 30_000L
        private const val INVENTORY_CHUNK = 1000
        private const val DONE_SYNC_LIMIT = 5000
        private const val SQL_CHUNK = 500
        private const val MAX_WANT = 1000
        private const val MAX_HOPS = 12
        private const val MAX_CLOCK_SKEW_MS = 24 * 3600_000L
        private const val MAX_TTL_MS = 31 * 24 * 3600_000L

        /** Gültigkeit eigener Umschläge. */
        const val ENVELOPE_TTL_MS = 14 * 24 * 3600_000L
    }
}
