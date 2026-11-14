package eu.threedns.meshup.call

import android.Manifest
import android.content.Intent
import android.util.Log
import androidx.annotation.StringRes
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.AudioRoute
import eu.threedns.meshup.audio.RouteOption
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.CallEntity
import eu.threedns.meshup.data.db.CallStatus
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.mesh.RealtimeHandler
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.protocol.CallSignal
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.NetCallRef
import eu.threedns.meshup.networks.NetCalls
import eu.threedns.meshup.networks.NetIds
import eu.threedns.meshup.networks.Networks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class CallPhase { CALLING, RINGING, INCOMING, CONNECTED, RECONNECTING, ENDED }

/**
 * Ein anderer Teilnehmer eines Gruppenanrufs; [camera] = sein Bild kommt (Gruppen-Videoanruf), [upgrade] = er versteht den
 * Wechsel zu Video (CallSignal.upgrade in seinem JOIN bzw. PRESENT).
 */
data class CallParticipant(
    val key: String,
    val name: String,
    val avatarPath: String?,
    val state: PeerState,
    val camera: Boolean = false,
    val upgrade: Boolean = false,
    /** Hält den Anruf gerade (CallSignal.HOLD): telefoniert woanders, hört und sendet nichts. */
    val held: Boolean = false,
)

/** Ein Mitglied der Gruppe eines laufenden Gruppenanrufs – zum (erneuten) Einladen. */
data class GroupCallMember(val key: String, val name: String, val avatarPath: String?)

data class CallState(
    val callId: String,
    /**
     * 1:1: das Gegenüber (sein Konto – Mehrgeräte: auch wenn eins seiner Zweitgeräte spricht). Gruppenanruf: wer
     * eingeladen hat (eingehend) bzw. ich (ausgehend, beigetreten; das eigene Konto).
     */
    val peerKey: String,
    /** Gegenüber bzw. Gruppenname. */
    val name: String,
    val avatarPath: String?,
    val outgoing: Boolean,
    val phase: CallPhase,
    val connectedAt: Long? = null,
    val muted: Boolean = false,
    val route: AudioRoute = AudioRoute.EARPIECE,
    val routes: List<RouteOption> = emptyList(),
    val transport: TransportKind? = null,
    val endReason: String? = null,
    /** Videoanruf (beide Seiten können Video). */
    val video: Boolean = false,
    /** Eigene Kamera eingeschaltet — der Wunsch; ohne Kamera-Berechtigung bleibt sie trotzdem aus. */
    val cameraOn: Boolean = false,
    val frontCamera: Boolean = true,
    /** Zoom der eigenen Kamera gegenüber der Hauptkamera dieser Seite (unter 1 Weitwinkel, darüber Tele) – siehe [CameraZoom]. */
    val zoom: Float = 1f,
    /** Zoom-Stufen zum Antippen, die die laufende Kamera hergibt; leer = nichts zu wählen (oder noch nicht bekannt). */
    val zoomSteps: List<Float> = emptyList(),
    /** Kamera der Gegenseite sendet (laut VIDEO_ON/VIDEO_OFF). */
    val remoteCameraOn: Boolean = false,
    /** Gegenseite hat nur pausiert (Anrufbildschirm verlassen o. Ä.), nicht ausgeschaltet. */
    val remotePaused: Boolean = false,
    /** Gruppenanruf (nur Ton): die Gruppe; null = Anruf mit einer Person. */
    val groupId: String? = null,
    /** Gruppenanruf: die anderen Teilnehmer (Konten), ohne mich. */
    val participants: List<CallParticipant> = emptyList(),
    /** Gruppenanruf, eingehend: Name dessen, der eingeladen hat. */
    val inviter: String? = null,
    /** Ton und Bild laufen auf einem gekoppelten Computer (dessen Name) statt auf dem Handy. */
    val device: String? = null,
    /** Ich teile meinen Bildschirm (statt der Kamera). */
    val screenSharing: Boolean = false,
    /** Chat, der zum Anruf gehört, wenn er sich nicht aus [peerKey] bzw. [groupId] ergibt (Netz-Anruf: der Netz-Chat). */
    val chatId: String? = null,
    /** Anruf über eine Bridge (WhatsApp …, Stufe 3); null = Anruf in MeshUp. */
    val net: NetCallInfo? = null,
    /** 1:1: Das Gegenüber versteht den Wechsel zu Video (CallSignal.upgrade in seinem OFFER bzw. ACCEPT, [CallUpgrade]). */
    val peerUpgrade: Boolean = false,
    /** 1:1: offene Anfrage, zu Video zu wechseln – von mir bzw. vom Gegenüber. */
    val videoRequest: VideoRequest? = null,
    /** Kurzer Hinweis, warum es nach einer Anfrage beim Ton bleibt („Video abgelehnt …“); verschwindet nach wenigen Sekunden. */
    val videoNotice: String? = null,
    /**
     * Android hält den Anruf, weil ich ein anderes Gespräch angenommen habe (Telefon, andere App): kein Ton und kein Bild in
     * beide Richtungen, bis er fortgesetzt wird ([CallManager.resume] bzw. durch Android).
     */
    val held: Boolean = false,
    /** 1:1: Das Gegenüber hält den Anruf (CallSignal.HOLD) – ich bin in der Warteschleife. */
    val remoteHeld: Boolean = false,
) {
    /** Kein Video über Bluetooth — dafür ist die Verbindung zu langsam. */
    val videoBlocked: Boolean get() = video && transport == TransportKind.BLUETOOTH
    val group: Boolean get() = groupId != null

    /** Chat dieses Anrufs – zum Öffnen aus der Anrufansicht bzw. am Computer. */
    val conversationId: String get() = chatId ?: groupId ?: peerKey
}

/**
 * Anruf über eine Bridge (Stufe 3 „Bridge in der Mitte“): Die Bridge [bridgeKey] ist die Gegenstelle – Signale und Ton gehen
 * an sie wie an ein Gerät, das Gegenüber ([CallState.peerKey]) ist ein Kontakt im Netz. Der Ton ist nur bis zur eigenen Bridge
 * verschlüsselt (Noise endet am Gateway), dahinter gilt die Verschlüsselung des Netzes – die Anzeige sagt das so.
 */
data class NetCallInfo(
    val bridgeKey: String,
    /** Chat-ID im Gateway (ConversationEntity.remoteChatId) – geht als NetCallRef.chatId in jedes Signal. */
    val remoteChatId: String,
    /** Netz, etwa „whatsapp“. */
    val network: String?,
    /** Name des Netzes für die Anzeige („WhatsApp“). */
    val label: String,
    /** Eigener Login im Netz (bei mehreren Nummern). */
    val login: String? = null,
    /** Der Chat bietet Video an (caps.call.video, NetCalls.videoCallable) – Voraussetzung für den Wechsel zu Video. */
    val video: Boolean = false,
) {
    /** Bezug auf den Netz-Chat für [CallSignal.net]. */
    fun ref(): NetCallRef = NetCallRef(chatId = remoteChatId, login = login, network = network)
}

/** Ein laufender Gruppenanruf in einer meiner Gruppen, an dem ich gerade nicht teilnehme – zum Beitreten. */
data class OngoingGroupCall(val callId: String, val groupId: String, val participants: Set<String>, val seenAt: Long, val video: Boolean = false)

/**
 * Ein gekoppelter Computer übernimmt Ton und Bild eines Anrufs: Er bekommt die Pakete der Teilnehmer
 * und schickt eigene ([CallManager.deviceAudio], [CallManager.deviceVideo]). Signalisierung und
 * Verbindungen bleiben auf dem Handy.
 */
interface CallMediaDevice {
    val name: String

    /** Tonpaket von Teilnehmer [from] (Konto; Netzwerk-Thread). */
    fun audio(from: String, packet: ByteArray)

    /** Videofragment von [from] (1:1 und Gruppen-Video, Netzwerk-Thread). */
    fun video(from: String, packet: ByteArray)

    /** Gegenseite braucht ein Schlüsselbild. */
    fun keyframe()

    /** Gegenseite meldet Stau: Bitrate senken. */
    fun slow()

    /** Ein Bild ging nicht mehr auf die Leitung: Bitrate senken, weiter mit einem Schlüsselbild. */
    fun videoDropped()
}

/**
 * Sprach- und Videoanrufe von Gerät zu Gerät sowie Gruppenanrufe (jeder schickt an jeden).
 * Signalisierung, Ton und Bild laufen über die bestehende Noise-verschlüsselte Verbindung (WLAN,
 * Bluetooth oder Mesh-Node) — über weitergeleitete Umschläge geht nichts in Echtzeit. Ton und Bild
 * kann ein gekoppelter Computer übernehmen ([CallMediaDevice]).
 *
 * **Mehrgeräte (Phase 6).** Signale, Ton und Bild gehen an Geräte, Teilnehmer sind Konten ([CallNet.accountOf]).
 * - Anrufen: Es klingelt auf jedem Gerät des Kontos, das Mehrgeräte-Anrufe versteht (Hello.FEATURE_DEVICE_CALLS) –
 *   dazu immer auf dem Konto selbst (D0 = A, auch bei älteren Versionen); schlafende Geräte werden je Gerät geweckt und
 *   klingeln, sobald sie verbunden sind. Das erste ACCEPT gewinnt, die übrigen bekommen END mit
 *   CallSignal.REASON_ELSEWHERE („Auf anderem Gerät angenommen“). Lehnt ein Gerät ab, endet der Anruf überall
 *   (REASON_DECLINED_ELSEWHERE); ist eins besetzt, ist es das ganze Konto (REASON_BUSY).
 * - Eigene Geräte melden einander ihren Anrufstand (CallSignal.DEVICE_STATE): Telefoniert eins, bekommen neue Anrufe auf
 *   allen „besetzt“; nimmt eins an oder lehnt ab, verstummen die anderen auch ohne den Anrufer.
 * - Gruppenanrufe: Je Konto tritt ein Gerät bei ([groupDevices]); wer einlädt, lädt alle passenden Geräte ein und lässt
 *   die übrigen verstummen, sobald eins antwortet. Zweitgeräte anderer Konten nur, wenn alle Mitglieder
 *   Mehrgeräte-Anrufe verstehen ([groupFanOut]) – ältere Versionen kennen Zweitgeräte nicht.
 * - Ältere Gegenüber erreicht ein Zweitgerät nicht: Für sie wäre es ein Unbekannter. Dann gibt es einen klaren Hinweis,
 *   dass Anrufe mit ihnen nur vom Hauptgerät gehen (siehe [startCall]).
 * - Wer einen Anruf geführt hat, meldet ihn danach den anderen eigenen Geräten (Anrufliste, Rückruf; [CallDirectory.shareCall]).
 *
 * **Netz-Anrufe (WhatsApp …, Stufe 3 „Bridge in der Mitte“).** Die gekoppelte Bridge B ist die Gegenstelle ([peerDevice] = B),
 * das Gegenüber ein Kontakt im Netz ([CallState.peerKey] = x:-ID, [CallState.net]). Signale und Ton laufen genau wie bei einem
 * 1:1-Anruf mit B; jedes Signal trägt den Netz-Chat ([CallSignal.net]). Ausgehend [startNetCall], eingehend ein OFFER von B mit
 * Netz-Chat ([onNetOffer]). Die Bridge führt den Verlauf (NetEvent call): Hier entsteht weder Eintrag noch Abgleich noch
 * Benachrichtigung über verpasste Anrufe.
 */
class CallManager(
    private val net: CallNet,
    private val dir: CallDirectory,
    private val platform: CallPlatform,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    /** Uhr (in Tests die virtuelle Zeit des Test-Dispatchers). */
    private val clock: () -> Long = System::currentTimeMillis,
) : RealtimeHandler, SystemCallEvents {
    private val _state = MutableStateFlow<CallState?>(null)
    val state: StateFlow<CallState?> = _state.asStateFlow()

    @Volatile private var audio: CallAudio? = null

    /** Eigenes Bild (Kamera oder Bildschirm); null bei Sprachanrufen und wenn ein Computer das Bild übernommen hat. */
    @Volatile var videoSender: VideoSender? = null
        private set

    /** Bild der anderen, je Teilnehmer (1:1: das Gegenüber; Gruppe: jedes Konto im Anruf). */
    private val receivers = ConcurrentHashMap<String, VideoReceiver>()
    private val _videoKeys = MutableStateFlow<Set<String>>(emptySet())

    /** Von wem es gerade einen Empfänger gibt – damit die Oberfläche neu zeichnet, wenn einer dazukommt. */
    val videoKeys: StateFlow<Set<String>> = _videoKeys.asStateFlow()

    /** Bild von [key] für die Anzeige. */
    fun receiver(key: String): VideoReceiver? = receivers[key]

    /** Über welchen Weg Teilnehmer [key] (Konto) gerade erreichbar ist (für das Video-Profil am Computer). */
    fun transportTo(key: String): TransportKind? = net.transportTo(deviceOf(key))

    /** Gruppen-Videoanruf: wessen Kamera gerade sendet (laut JOIN/PRESENT/VIDEO_ON/VIDEO_OFF). */
    private val cameras = HashMap<String, Boolean>()

    /** Einwilligung zum Bildschirm teilen, bis der Vordergrunddienst mit dem passenden Typ läuft. */
    private var screenGrant: Pair<Int, Intent>? = null

    /** Computer, auf dem Ton und Bild laufen; null = dieses Handy. */
    @Volatile var mediaDevice: CallMediaDevice? = null
        private set

    /** An diese Geräte geht mein Ton (1:1: das Gegenüber, sobald verbunden; Gruppe: wer drin ist). */
    @Volatile private var audioTargets: Set<String> = emptySet()

    /** Dieselben Teilnehmer als Konten – nach ihnen heißen Jitterpuffer, Empfänger und „spricht“. */
    @Volatile private var audioAccounts: Set<String> = emptySet()

    /**
     * Fortlaufende Nummern für Ton und Bild eines Anrufs – auch über einen Gerätewechsel (Handy ↔ Computer)
     * hinweg, sonst verwürfe die Gegenseite alles bis zur alten Nummer.
     */
    private val audioSeq = AtomicInteger()
    private val videoSeq = AtomicLong()

    private val _speaking = MutableStateFlow<Set<String>>(emptySet())

    /** Wer gerade spricht ([CallAudio.SELF] = ich) – nur, solange der Ton auf dem Handy läuft. */
    val speaking: StateFlow<Set<String>> = _speaking.asStateFlow()
    private var speakingJob: Job? = null

    private var timeoutJob: Job? = null
    private var reconnectJob: Job? = null
    private var reconnectTone: Job? = null
    private var routeJob: Job? = null
    private var ringbackOn = false
    private var startedAt = 0L

    /** Das eigene Konto – so heiße ich für die anderen (Teilnehmerlisten, Anrufliste). */
    private val me: String get() = net.myAccount

    /** 1:1: Gerät der Gegenseite, über das der Anruf läuft – eingehend das anrufende, ausgehend das, das angenommen hat. */
    @Volatile private var peerDevice: String? = null

    /** 1:1 ausgehend, bis jemand annimmt: Geräte des angerufenen Kontos, die das OFFER haben. */
    private val offered = LinkedHashSet<String>()

    /** 1:1 ausgehend: per Push geweckte Geräte – sie bekommen das OFFER, sobald sie verbunden sind. */
    private val waking = HashSet<String>()

    /** Zuletzt beendete Anrufe (ID → Status): Späte Signale dazu werden beantwortet statt übergangen. */
    private val ended = object : LinkedHashMap<String, Int>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) = size > 16
    }

    /** Zuletzt beendete Netz-Anrufe (ID → Bridge und Netz-Chat): Auch späte Antworten tragen den Bezug (Gateway-Routing). */
    private val endedNet = object : LinkedHashMap<String, NetCallInfo>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, NetCallInfo>?) = size > 16
    }

    /** Gruppenanrufe, in denen ich war: Wer mich danach noch für anwesend hält, bekommt ein LEAVE. */
    private val leftGroupCalls = object : LinkedHashMap<String, Boolean>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > 16
    }

    // Gruppenanruf (nur im Main-Thread).
    private var roster: GroupRoster? = null

    /** Alle anderen Mitglieder der Gruppe (Konten, ohne Pseudonyme) – sie erfahren von JOIN und LEAVE. */
    private var groupMembers: Set<String> = emptySet()

    /** Geräte, an die eine Einladung ging bzw. die geweckt wurden. */
    private val invitesSent = HashSet<String>()
    private val woken = HashSet<String>()

    /**
     * Gruppenanruf: über welche Geräte die anderen Konten teilnehmen (laut JOIN/PRESENT; meist eins je Konto, für einen
     * Augenblick zwei, wenn zwei Geräte eines Kontos zugleich beitreten). Lesen auch aus anderen Threads.
     */
    private val groupDevices = ConcurrentHashMap<String, Set<String>>()

    /** Gruppenanruf, ausgehend: an welche Geräte je Konto die Einladung ging – die übrigen verstummen, sobald eins antwortet. */
    private val invitedDevices = HashMap<String, LinkedHashSet<String>>()

    /** Gruppenanruf: wen ich selbst eingeladen habe (beim Start bzw. nachträglich) – nur an sie gehen meine Einladungen. */
    private val myInvites = LinkedHashSet<String>()

    /** Gruppenanruf: wen ich nachträglich eingeladen habe – ihre Einladung trägt [CallSignal.again]. */
    private val reinvites = HashSet<String>()

    /** Gruppenanruf: Zweitgeräte anderer Konten einbeziehen – nur, wenn alle Mitglieder Mehrgeräte-Anrufe verstehen. */
    private var groupFanOut = false

    private var groupJob: Job? = null
    private val names = HashMap<String, Pair<String, String?>>()

    /** Mehrgeräte: andere eigene Geräte, die gerade telefonieren (Gerät → Anruf und wann gemeldet). */
    private val ownBusy = HashMap<String, Pair<String, Long>>()

    /** Zuletzt an die eigenen Geräte gemeldeter eigener Anruf; null = frei. */
    private var announced: String? = null
    private var announceJob: Job? = null

    private val _ongoing = MutableStateFlow<Map<String, OngoingGroupCall>>(emptyMap())

    /** Laufende Gruppenanrufe in meinen Gruppen (Gruppe → Anruf), denen ich beitreten kann. */
    val ongoingGroupCalls: StateFlow<Map<String, OngoingGroupCall>> = _ongoing.asStateFlow()

    /** Anrufbildschirm sichtbar — nur dann laufen Kamera und Bild. */
    private var uiVisible = false

    /** Zuletzt an die Gegenseite gemeldet: sendet die eigene Kamera? null = noch nichts gemeldet. */
    private var cameraAnnounced: Boolean? = null

    /** Zuletzt im Vordergrunddienst angemeldet: mit Kamera? */
    private var serviceCamera = false

    /** Zuletzt im Vordergrunddienst angemeldet: mit Bildschirmaufnahme? */
    private var serviceScreen = false

    // Wechsel zu Video ([CallUpgrade]).

    /** Frist der eigenen Anfrage bzw. Sicherung der empfangenen. */
    private var videoRequestJob: Job? = null
    private var videoNoticeJob: Job? = null

    /** 1:1: Ich habe in diesem Anruf gefragt – ein spätes VIDEO_ACCEPT gilt dann noch; [videoExpired] = zuletzt abgelaufen. */
    private var videoAsked = false
    private var videoExpired = false

    /** 1:1: Ich habe die Anfrage des Gegenübers angenommen – kommt danach sein „zurückgezogen“, gilt das ACCEPT trotzdem. */
    private var videoAccepted = false

    /** Gruppenanruf: Konten, die den Wechsel zu Video verstehen (CallSignal.upgrade in INVITE, JOIN bzw. PRESENT). */
    private val upgraders = HashSet<String>()

    /** Gruppenanruf: Konten, die den Anruf gerade halten (CallSignal.HOLD). */
    private val heldPeers = HashSet<String>()

    // Anmeldung bei Android ([syncSystemCall]): welcher Anruf, ob eingehend angemeldet, ob er schon läuft.
    private var systemCall: String? = null
    private var systemIncoming = false
    private var systemActive = false

    init {
        net.attach(this)
        // Verbindungsüberwachung, Kamera, Senden, Vordergrunddienst und der Stand für die eigenen Geräte folgen jeder Zustandsänderung.
        scope.launch {
            _state.collect { s ->
                net.setCallPeers(callPeersOf(s))
                updateVideo()
                announceOwn(s)
                syncSystemCall(s)
            }
        }
        scope.launch {
            // Fremde Gruppenanrufe ohne Lebenszeichen vergessen – nur, solange es welche gibt: bis zum ersten Ablauf
            // schlafen statt im festen Takt nachzusehen (ein neues Lebenszeichen setzt die Frist neu).
            _ongoing.collectLatest { first ->
                var map = first
                while (map.isNotEmpty()) {
                    val expires = map.values.minOf { it.seenAt } + ONGOING_TTL_MS
                    delay((expires - clock()).coerceAtLeast(0) + ONGOING_SLACK_MS)
                    val now = clock()
                    map = _ongoing.updateAndGet { m -> m.filterValues { now - it.seenAt < ONGOING_TTL_MS } }
                }
            }
        }
    }

    private fun callPeersOf(s: CallState?): Set<String> = when {
        s == null || s.phase == CallPhase.ENDED -> emptySet()
        s.group -> roster?.watched().orEmpty().flatMapTo(LinkedHashSet()) { devicesFor(it) }
        else -> peerDevice?.let { setOf(it) } ?: (offered + waking)
    }

    private fun refreshCallPeers() = net.setCallPeers(callPeersOf(_state.value))

    private fun text(@StringRes id: Int, vararg args: Any): String = platform.text(id, *args)

    /**
     * Signal an [device]. In einem Netz-Anruf trägt jedes Signal an die Bridge den Bezug auf den Netz-Chat
     * ([CallSignal.net]) – auch RINGING, ACCEPT, END und RESUME: Das Gateway mit mehreren Bridges wählt danach die richtige,
     * auch nach seinem Neustart; die Bridge selbst überliest es dort.
     */
    private fun sendSignal(device: String, signal: CallSignal): Boolean {
        val info = if (signal.net == null && signal.groupId == null) netCallOf(device, signal.callId) else null
        return net.sendCallSignal(device, if (info != null) signal.copy(net = info.ref()) else signal)
    }

    /** Netz-Anruf [callId] über die Bridge [device] – der laufende oder ein eben beendeter; null = keiner. */
    private fun netCallOf(device: String, callId: String): NetCallInfo? {
        val s = _state.value
        val info = if (s != null && s.callId == callId) s.net else endedNet[callId]
        return info?.takeIf { it.bridgeKey == device }
    }

    // ---------------------------------------------------------------- Mehrgeräte

    private fun supportsDeviceCalls(device: String) = net.featuresOf(device) and Hello.FEATURE_DEVICE_CALLS != 0

    /** Versteht [account] Mehrgeräte-Anrufe? Laut gespeicherten Fähigkeiten oder dem Hello eines verbundenen Geräts. */
    private fun capable(account: String): Boolean {
        val features = net.devicesOf(account).fold(net.accountFeatures(account)) { acc, d -> acc or net.featuresOf(d) }
        return features and Hello.FEATURE_DEVICE_CALLS != 0
    }

    /** Gruppenanruf mit Zweitgeräten anderer Konten? Auf einem Zweitgerät immer (es ist selbst eins), sonst nur, wenn alle es verstehen. */
    private fun fanOutFor(members: Collection<String>) = net.myDevice != me || members.all { capable(it) }

    /** Verbundene Geräte von [account], auf denen ein Anruf klingeln darf: das Konto selbst und Zweitgeräte, die es verstehen. */
    private fun ringTargets(account: String): List<String> =
        net.devicesOf(account).filter { net.isOnline(it) && (it == account || supportsDeviceCalls(it)) }

    /** Schlafende Geräte von [account] zum Wecken – Zweitgeräte nur, wenn das Konto Mehrgeräte-Anrufe versteht. */
    private fun wakeTargets(account: String): List<String> {
        val capable = capable(account)
        return net.devicesOf(account).filter { !net.isOnline(it) && net.canWake(it) && (it == account || capable) }
    }

    /** Gruppenanruf: Geräte von [account], die für den Anruf in Frage kommen (nicht verbundene vielleicht, verbundene, wenn sie es verstehen). */
    private fun candidates(account: String): Set<String> {
        if (!groupFanOut) return setOf(account)
        return net.devicesOf(account).filterTo(LinkedHashSet()) { it == account || !net.isOnline(it) || supportsDeviceCalls(it) }
    }

    /** Gruppenanruf: über welche Geräte [account] erreichbar ist – die, mit denen es im Anruf ist, sonst alle, die in Frage kommen. */
    private fun devicesFor(account: String): Set<String> = groupDevices[account]?.takeIf { it.isNotEmpty() } ?: candidates(account)

    /** Gerät, über das Teilnehmer [account] gerade spricht (für Weg und Profil). */
    private fun deviceOf(account: String): String =
        groupDevices[account]?.firstOrNull() ?: (if (account == _state.value?.peerKey) peerDevice else null) ?: account

    private fun sendToAccount(account: String, signal: CallSignal) {
        devicesFor(account).forEach { sendSignal(it, signal) }
    }

    /** [device] spricht für [account] im Gruppenanruf (JOIN, PRESENT). */
    private fun joinedFrom(account: String, device: String) {
        groupDevices[account] = groupDevices[account].orEmpty() + device
        roster?.joined(account)
    }

    /** [device] hat den Gruppenanruf verlassen; true = für [account] ist niemand mehr drin. */
    private fun leftFrom(account: String, device: String): Boolean {
        val rest = groupDevices[account].orEmpty() - device
        if (rest.isEmpty()) groupDevices.remove(account) else groupDevices[account] = rest
        return rest.isEmpty()
    }

    /**
     * Wer einlädt: Ein Gerät von [account] hat geantwortet – die anderen eingeladenen Geräte des Kontos verstummen mit
     * [reason] (angenommen, abgelehnt, besetzt). Ältere Versionen bekommen keine solchen Einladungen.
     */
    private fun silenceOthers(account: String, device: String, reason: Int) {
        val s = _state.value ?: return
        val others = invitedDevices[account]?.filter { it != device }.orEmpty()
        if (others.isEmpty()) return
        invitedDevices[account] = linkedSetOf(device)
        others.forEach { sendSignal(it, CallSignal(s.callId, CallSignal.END, reason, groupId = s.groupId)) }
    }

    /** Andere eigene Geräte (ohne dieses) – mit nur einem Gerät keine. */
    private fun ownDevices(): List<String> = net.devicesOf(me).filter { it != net.myDevice }

    private fun isOwnDevice(device: String) = device != net.myDevice && net.accountOf(device) == me

    /** Telefoniert ein anderes eigenes Gerät (in einem anderen Anruf als [callId])? Dann ist das ganze Konto besetzt. */
    private fun accountBusy(callId: String?): Boolean {
        val now = clock()
        return ownBusy.values.any { (call, at) -> now - at < OWN_BUSY_TTL_MS && call != callId }
    }

    /** Ein anderes eigenes Gerät ist schon in diesem Anruf (angenommen bzw. beigetreten). */
    private fun ownDeviceIn(callId: String): Boolean {
        val now = clock()
        return ownBusy.values.any { (call, at) -> now - at < OWN_BUSY_TTL_MS && call == callId }
    }

    private fun deviceState(callId: String?) =
        CallSignal(callId.orEmpty(), CallSignal.DEVICE_STATE, if (callId != null) CallSignal.DEVICE_BUSY else CallSignal.DEVICE_IDLE)

    /**
     * Eigenen Anrufstand an die anderen eigenen Geräte: telefoniert (ab dem Wählen bzw. Annehmen) oder frei. Solange ein
     * Anruf läuft, alle [OWN_REFRESH_MS] erneut – so erfährt es auch ein Gerät, dessen Verbindung kurz hing.
     */
    private fun announceOwn(s: CallState?) {
        val active = s?.takeIf { it.phase != CallPhase.INCOMING && it.phase != CallPhase.ENDED }?.callId
        if (active == announced) return
        announced = active
        val others = ownDevices()
        announceJob?.cancel()
        announceJob = null
        if (others.isEmpty()) return
        val signal = deviceState(active)
        others.forEach { sendSignal(it, signal) }
        if (active != null) {
            announceJob = scope.launch {
                while (true) {
                    delay(OWN_REFRESH_MS)
                    ownDevices().forEach { sendSignal(it, signal) }
                }
            }
        }
    }

    /** Anrufstand eines anderen eigenen Geräts (CallSignal.DEVICE_STATE). */
    private fun onDeviceState(device: String, signal: CallSignal) {
        if (!isOwnDevice(device)) return
        val s = _state.value
        when (signal.reason) {
            CallSignal.DEVICE_BUSY -> {
                val fresh = ownBusy[device]?.first != signal.callId
                ownBusy[device] = signal.callId to clock()
                // Banner „Gruppenanruf läuft“ gilt nicht, solange ein eigenes Gerät drin ist.
                _ongoing.update { map -> map.filterValues { it.callId != signal.callId } }
                if (fresh && signal.callId.isNotEmpty() && (s == null || s.callId != signal.callId || s.phase == CallPhase.ENDED)) {
                    scope.launch { joinedLater(signal.callId, elsewhere = true) }
                }
                if (s == null || s.callId != signal.callId || s.phase == CallPhase.ENDED) return
                when {
                    // Ein anderes eigenes Gerät hat angenommen bzw. ist beigetreten: hier verstummen.
                    s.phase == CallPhase.INCOMING -> finishElsewhere(s)
                    // Zwei eigene Geräte zugleich im selben Gruppenanruf: das mit dem größeren Schlüssel geht (beide entscheiden gleich).
                    s.group && device < net.myDevice -> {
                        Log.i(TAG, "Gruppenanruf ${s.callId.take(8)} läuft schon auf einem anderen eigenen Gerät – verlasse ihn hier")
                        sendToGroup(CallSignal(s.callId, CallSignal.LEAVE, groupId = s.groupId), everyone = true)
                        finishElsewhere(s)
                    }
                }
            }
            CallSignal.DEVICE_DECLINED -> if (s != null && s.callId == signal.callId && s.phase == CallPhase.INCOMING) {
                finish(CallStatus.DECLINED, text(R.string.call_end_declined_elsewhere))
            }
            else -> ownBusy.remove(device)
        }
    }

    /** Verbindung zu einem anderen eigenen Gerät neu da bzw. weg. */
    private fun onOwnLinkChanged(device: String) {
        if (net.isOnline(device)) {
            announced?.let { sendSignal(device, deviceState(it)) }
        } else {
            ownBusy.remove(device)
        }
    }

    /**
     * Konto hinter [device]. Nennt sich ein Gerät Zweitgerät eines Kontos, dessen Liste noch unterwegs ist (eben erst
     * verbunden), kurz warten – sonst klingelte es als Unbekannter.
     */
    private suspend fun accountFor(device: String): String {
        if (net.accountOf(device) == device && net.claimsAccount(device)) {
            withTimeoutOrNull(ACCOUNT_WAIT_MS) { while (net.accountOf(device) == device) delay(ACCOUNT_POLL_MS) }
        }
        return net.accountOf(device)
    }

    // ---------------------------------------------------------------- Bedienung

    /**
     * Liefert eine Fehlermeldung oder null bei Erfolg. [peerKey] = Konto des Gegenübers; [device] = Ton und Bild auf diesem
     * Computer. Mehrgeräte: klingelt auf allen passenden Geräten des Kontos, schlafende werden je Gerät geweckt.
     */
    fun startCall(peerKey: String, video: Boolean = false, device: CallMediaDevice? = null): String? {
        if (_state.value != null) return text(R.string.call_error_already_in_call)
        // Kontakte in einem anderen Netz (x:…) ruft man über ihren Netz-Chat an (startNetCall), nicht direkt.
        if (!NetIds.isKey(peerKey)) return text(R.string.call_error_no_direct_connection)
        // Die Bridge selbst ist kein Gesprächspartner – das Gateway lehnte ab, ohne dass es je klingelt.
        if (net.isBridge(peerKey)) return text(R.string.net_call_error_bridge_contact)
        // Telefoniert ein anderes eigenes Gerät, ist das ganze Konto besetzt.
        if (accountBusy(null)) return text(R.string.call_error_other_device)
        val account = net.accountOf(peerKey)
        // Ältere Versionen kennen Zweitgeräte nicht – für sie riefe ein Unbekannter an. Sie erreicht nur das Hauptgerät.
        if (net.myDevice != me && !capable(account)) return text(R.string.call_error_older_peer)
        val online = ringTargets(account)
        val wake = wakeTargets(account)
        // Nicht verbunden: per Push wecken und kurz auf die Verbindung warten.
        if (online.isEmpty() && wake.isEmpty()) return text(R.string.call_error_no_direct_connection)
        val callId = UUID.randomUUID().toString()
        startedAt = clock()
        resetSequences()
        mediaDevice = device
        peerDevice = null
        offered.clear()
        waking.clear()
        waking += wake
        if (video && device == null) newVideo(account, callId)
        _state.value = CallState(
            callId,
            account,
            "",
            null,
            outgoing = true,
            phase = CallPhase.CALLING,
            transport = online.firstOrNull()?.let { net.transportTo(it) },
            video = video,
            cameraOn = video,
            device = device?.name,
        )
        scope.launch { fillContact(account) }
        platform.stopVoicePlayback()
        platform.startService()
        // Zurückgerufen: Der Hinweis auf den verpassten Anruf hat sich erledigt.
        platform.cancelMissedCall(account)
        online.forEach { offerTo(callId, it) }
        if (offered.isEmpty()) {
            // Erst klingeln, sobald ein geweckte Gerät verbunden ist (onPeerLinkChanged).
            timeoutJob = scope.launch {
                delay(WAKE_TIMEOUT_MS)
                if (_state.value?.callId == callId && offered.isEmpty()) finish(CallStatus.FAILED, text(R.string.call_error_unreachable))
            }
        }
        wake.forEach { scope.launch { net.wakeNow(it) } }
        refreshCallPeers()
        if (online.size + wake.size > 1) Log.i(TAG, "Anruf ${callId.take(8)}: ${online.size} Geräte klingeln, ${wake.size} werden geweckt")
        return null
    }

    /**
     * Sprachanruf an den Kontakt eines Netz-Chats [conv] über dessen Bridge (WhatsApp …, Stufe 3) – auch zurückrufen. Liefert
     * eine Fehlermeldung oder null. [device] = Ton auf diesem Computer.
     *
     * Für die App ist die Bridge B das Gerät der Gegenseite: OFFER, Ton und alles Weitere gehen an B, jedes Signal mit dem
     * Bezug auf den Netz-Chat ([CallSignal.net]). Kein Wecken und keine Mehrgeräte-Auswahl – B hängt am Mesh-Node. Steht die
     * Verbindung zu B noch nicht, wird sie angefragt; kommt sie nicht binnen [NET_LINK_TIMEOUT_MS], endet der Anruf mit einem
     * klaren Hinweis. Einen Eintrag in der Anrufliste schreibt nur die Bridge (NetEvent call, NetCall.here).
     */
    fun startNetCall(conv: ConversationEntity, device: CallMediaDevice? = null, video: Boolean = false): String? {
        if (_state.value != null) return text(R.string.call_error_already_in_call)
        val bridge = conv.bridgeKey
        val label = dir.networkName(conv.network)
        if (bridge == null || !net.isBridge(bridge) || !NetCalls.callable(conv, net.supportsCallMedia(bridge))) {
            return text(R.string.net_call_not_callable, label)
        }
        // Video nur, wo die Bridge es für diesen Chat anbietet (Stufe 4, caps.call.video) – sonst als Sprachanruf.
        @Suppress("NAME_SHADOWING")
        val video = video && NetCalls.videoCallable(conv, net.supportsCallMedia(bridge))
        // Telefoniert ein anderes eigenes Gerät, ist das ganze Konto besetzt.
        if (accountBusy(null)) return text(R.string.call_error_other_device)
        val peer = conv.peerKey ?: return text(R.string.net_call_not_callable, label)
        val callId = UUID.randomUUID().toString()
        startedAt = clock()
        resetSequences()
        mediaDevice = device
        peerDevice = null
        offered.clear()
        waking.clear()
        if (video && device == null) newVideo(peer, callId)
        _state.value = CallState(
            callId,
            peer,
            conv.title.orEmpty(),
            null,
            outgoing = true,
            phase = CallPhase.CALLING,
            transport = net.transportTo(bridge),
            video = video,
            cameraOn = video,
            device = device?.name,
            chatId = conv.id,
            net = NetCallInfo(bridge, conv.remoteChatId.orEmpty(), conv.network, label, conv.netLogin, video = NetCalls.videoCallable(conv, true)),
        )
        scope.launch { fillNetChat(callId, bridge, conv.remoteChatId.orEmpty()) }
        platform.stopVoicePlayback()
        platform.startService()
        // Zurückgerufen: Der Hinweis auf den verpassten Anruf (am Netz-Chat) hat sich erledigt.
        platform.cancelMissedCall(conv.id)
        if (net.isOnline(bridge)) offerTo(callId, bridge)
        if (offered.isEmpty()) {
            // Erst die Verbindung zu B (Tunnel über den Mesh-Node); das OFFER folgt in onOfferLinkChanged.
            waking += bridge
            net.requestLink(bridge)
            timeoutJob = scope.launch {
                delay(NET_LINK_TIMEOUT_MS)
                if (_state.value?.callId == callId && offered.isEmpty()) finish(CallStatus.FAILED, text(R.string.net_call_bridge_unreachable, label))
            }
        }
        refreshCallPeers()
        Log.i(TAG, "Anruf ${callId.take(8)} über die Bridge ${bridge.take(8)} (${conv.network})")
        return null
    }

    /** [startNetCall] für den Chat [conversationId] (Rückruf aus Anrufliste, Benachrichtigung oder vom Computer). */
    suspend fun startNetCall(conversationId: String, device: CallMediaDevice? = null, video: Boolean = false): String? {
        val conv = dir.getConversation(conversationId)?.takeIf { it.type == ConversationType.NETWORK }
            ?: return text(R.string.net_call_not_callable, dir.networkName(null))
        return startNetCall(conv, device, video)
    }

    /** Name und Bild des Gegenübers eines Netz-Anrufs, sobald der Chat geladen ist. */
    private suspend fun fillNetChat(callId: String, bridge: String, chatId: String) {
        val chat = dir.netChat(bridge, chatId) ?: return
        _state.update { s -> if (s?.callId != callId) s else s.copy(name = chat.name, avatarPath = chat.avatarPath) }
    }

    /** OFFER an [device] (ein Gerät des angerufenen Kontos); mit dem ersten beginnt die Frist fürs Klingeln. */
    private fun offerTo(callId: String, device: String) {
        val s = _state.value ?: return
        if (s.callId != callId || !s.outgoing || peerDevice != null || (s.phase != CallPhase.CALLING && s.phase != CallPhase.RINGING)) return
        if (device in offered) return
        if (!sendSignal(device, CallSignal(callId, CallSignal.OFFER, video = s.video, upgrade = true))) return
        val first = offered.isEmpty()
        offered += device
        waking -= device
        refreshCallPeers()
        if (!first) return
        if (s.transport == null) _state.update { it?.copy(transport = net.transportTo(device)) }
        startRouting()
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(RING_TIMEOUT_MS)
            if (_state.value?.callId == callId && _state.value?.phase in setOf(CallPhase.CALLING, CallPhase.RINGING)) {
                offered.forEach { sendSignal(it, CallSignal(callId, CallSignal.END)) }
                finish(CallStatus.MISSED, text(R.string.call_end_no_answer))
            }
        }
    }

    /**
     * Mehrgeräte: [device] hat als erstes angenommen – der Anruf läuft jetzt über dieses Gerät, die übrigen angeklingelten
     * Geräte des Kontos verstummen („Auf anderem Gerät angenommen“).
     */
    private fun answeredBy(device: String, s: CallState) {
        peerDevice = device
        val others = offered.filter { it != device }
        offered.clear()
        waking.clear()
        others.forEach { sendSignal(it, CallSignal(s.callId, CallSignal.END, CallSignal.REASON_ELSEWHERE)) }
        if (others.isNotEmpty()) Log.i(TAG, "Anruf ${s.callId.take(8)} auf Gerät ${device.take(8)} angenommen – ${others.size} andere verstummen")
        _state.update { it?.copy(transport = net.transportTo(device)) }
        refreshCallPeers()
    }

    /**
     * Mehrgeräte: Bevor jemand angenommen hat, endet der Anruf (abgelehnt, besetzt) – die übrigen angeklingelten Geräte
     * verstummen mit [reason].
     */
    private fun endOffers(except: String, reason: Int) {
        val s = _state.value ?: return
        offered.filter { it != except }.forEach { sendSignal(it, CallSignal(s.callId, CallSignal.END, reason)) }
        offered.clear()
        waking.clear()
    }

    /** Kommt das Signal von der Gegenseite dieses 1:1-Anrufs (bzw. von einem angeklingelten Gerät, solange niemand angenommen hat)? */
    private fun fromPeer(device: String) = device == peerDevice || (peerDevice == null && device in offered)

    /** Annehmen – hier ([device] = null) oder auf einem Computer; [camera] = dort mit eigener Kamera. */
    fun accept(device: CallMediaDevice? = null, camera: Boolean? = null) {
        val s = _state.value ?: return
        if (s.phase != CallPhase.INCOMING) return
        platform.cancelIncomingCall()
        platform.stopVoicePlayback()
        mediaDevice = device
        if (device != null) {
            releaseVideo()
            _state.update { it?.copy(device = device.name, cameraOn = camera ?: it.cameraOn) }
        }
        if (s.group) {
            if (s.video && device == null) newGroupVideo(s.callId, s.groupId!!)
            acceptGroup(s)
        } else {
            sendSignal(peerDevice ?: s.peerKey, CallSignal(s.callId, CallSignal.ACCEPT, video = s.video, upgrade = true))
            startRouting()
            connect()
        }
        platform.startService()
    }

    /** Ablehnen – gilt auf allen eigenen Geräten (Entscheidung 5). */
    fun decline() {
        val s = _state.value ?: return
        if (s.phase != CallPhase.INCOMING) return
        if (s.group) {
            val reject = CallSignal(s.callId, CallSignal.REJECT, CallSignal.REASON_DECLINED, groupId = s.groupId)
            (setOf(s.peerKey) + roster?.audioTargets().orEmpty()).flatMapTo(LinkedHashSet()) { devicesFor(it) }
                .forEach { sendSignal(it, reject) }
        } else {
            sendSignal(peerDevice ?: s.peerKey, CallSignal(s.callId, CallSignal.REJECT, CallSignal.REASON_DECLINED))
        }
        // Die anderen eigenen Geräte verstummen auch (der Anrufer sagt es ihnen ebenfalls, ältere Anrufer nicht).
        val declined = CallSignal(s.callId, CallSignal.DEVICE_STATE, CallSignal.DEVICE_DECLINED)
        ownDevices().forEach { sendSignal(it, declined) }
        finish(CallStatus.DECLINED, text(R.string.call_end_declined))
    }

    fun hangUp() {
        val s = _state.value ?: return
        when (s.phase) {
            CallPhase.INCOMING -> decline()
            CallPhase.ENDED -> Unit
            else -> {
                if (s.group) {
                    sendToGroup(CallSignal(s.callId, CallSignal.LEAVE, groupId = s.groupId), everyone = true)
                } else {
                    val end = CallSignal(s.callId, CallSignal.END)
                    // Noch nicht angenommen: Es hört auf allen angeklingelten Geräten auf.
                    peerDevice?.let { sendSignal(it, end) } ?: offered.forEach { sendSignal(it, end) }
                }
                val connected = s.connectedAt != null
                // Selbst aufgelegt: die Anrufansicht gleich schließen (keine Anzeige „Anruf beendet“ nötig).
                finish(if (connected) CallStatus.COMPLETED else CallStatus.MISSED, text(R.string.call_ended), closeAfterMs = OWN_HANG_UP_CLOSE_MS)
            }
        }
    }

    fun toggleMute() {
        setMuted(!(_state.value?.muted ?: return))
    }

    fun setMuted(muted: Boolean) {
        if (_state.value == null) return
        audio?.muted = muted
        _state.update { it?.copy(muted = muted) }
    }

    fun selectRoute(route: AudioRoute) {
        platform.selectRoute(route)
    }

    /** Lautsprecher an/aus — wie der Knopf bei WhatsApp. */
    fun toggleSpeaker() {
        val current = _state.value?.route ?: return
        platform.selectRoute(if (current == AudioRoute.SPEAKER) AudioRoute.EARPIECE else AudioRoute.SPEAKER)
    }

    // ---------------------------------------------------------------- Halten (Anmeldung bei Android)

    /**
     * „Fortsetzen“ im Anrufbildschirm: Android hält dafür das andere Gespräch an. Geht das nicht (etwa ein Telefonat, das
     * sich nicht halten lässt), bleibt der Anruf gehalten.
     */
    fun resume() {
        val s = _state.value ?: return
        if (!s.held || s.phase == CallPhase.ENDED) return
        val id = systemCall ?: return setHeld(false)
        platform.resumeSystemCall(id) { ok ->
            if (_state.value?.callId != s.callId) return@resumeSystemCall
            if (ok) setHeld(false) else platform.toast(R.string.call_ui_resume_failed)
        }
    }

    override fun onSystemAnswer(callId: String) {
        if (callId != systemCall || _state.value?.phase != CallPhase.INCOMING) return
        // Ohne Mikrofon-Berechtigung liefe der Anruf stumm: Die Anrufansicht fragt erst danach und nimmt dann an.
        if (!platform.hasPermission(Manifest.permission.RECORD_AUDIO)) {
            Log.i(TAG, "Anruf ${callId.take(8)} über Android angenommen, Mikrofon noch nicht erlaubt – die Anrufansicht fragt")
            platform.answerInCallScreen()
            return
        }
        accept()
    }

    override fun onSystemDisconnect(callId: String) {
        if (callId != systemCall) return
        Log.i(TAG, "Anruf ${callId.take(8)} über Android beendet")
        hangUp()
    }

    override fun onSystemHold(callId: String, held: Boolean) {
        if (callId == systemCall) setHeld(held)
    }

    override fun onSystemMute(callId: String, muted: Boolean) {
        if (callId == systemCall) setMuted(muted)
    }

    /**
     * Anmeldung bei Android folgt dem Zustand: angemeldet, sobald der Anruf einen Namen hat (Android zeigt ihn beim
     * Anklopfen; ausgehend kommt er gleich aus den Kontakten), laufend, sobald verbunden, abgemeldet mit dem Ende.
     */
    private fun syncSystemCall(s: CallState?) {
        val current = systemCall
        val live = s != null && s.phase != CallPhase.ENDED
        if (current != null && (!live || s.callId != current)) {
            platform.endSystemCall(current, missed = systemIncoming && !systemActive)
            systemCall = null
            systemActive = false
        }
        if (s == null || !live) return
        if (systemCall == null) {
            if (s.name.isBlank() && s.connectedAt == null) return
            systemCall = s.callId
            systemIncoming = s.phase == CallPhase.INCOMING
            platform.startSystemCall(SystemCall(s.callId, s.name.ifBlank { APP_NAME }, s.peerKey, incoming = systemIncoming, video = s.video), this)
        }
        if (!systemActive && s.connectedAt != null) {
            systemActive = true
            platform.activateSystemCall(s.callId)
        }
    }

    /**
     * Android hält den Anruf an ([held]: ein anderes Gespräch läuft) bzw. setzt ihn fort. Gehalten gibt es weder Ton noch
     * Bild – das Mikrofon gehört dem anderen Gespräch; die anderen erfahren es per HOLD bzw. UNHOLD.
     */
    private fun setHeld(held: Boolean) {
        val s = _state.value ?: return
        if (s.held == held || s.phase == CallPhase.ENDED) return
        Log.i(TAG, "Anruf ${s.callId.take(8)} " + if (held) "gehalten – ein anderes Gespräch läuft" else "fortgesetzt")
        _state.update { it?.copy(held = held) }
        if (held) {
            stopRingback()
            stopReconnectTone()
            stopLocalAudio()
        } else {
            if (s.phase == CallPhase.RINGING) startRingback()
            if (s.phase == CallPhase.RECONNECTING) startReconnectTone()
            if (s.connectedAt != null && mediaDevice == null) startLocalAudio()
        }
        updateVideo()
        updateProximity()
        if (s.connectedAt != null) announceHold(held)
    }

    /** HOLD bzw. UNHOLD an alle im Anruf – nicht an eine Bridge (im Netz gibt es das nicht, dort ist es nur still). */
    private fun announceHold(held: Boolean) {
        val s = _state.value ?: return
        if (s.net != null) return
        sendToPeers(s, CallSignal(s.callId, if (held) CallSignal.HOLD else CallSignal.UNHOLD, groupId = s.groupId))
    }

    /**
     * Eigene Kamera an/aus (Videoanruf). Die Berechtigung holt der Anrufbildschirm vorher. Solange ich frage, ob wir zu Video
     * wechseln, zieht „aus“ die Anfrage zurück.
     */
    fun setCameraOn(on: Boolean) {
        val s = _state.value ?: return
        if (!s.video) {
            if (!on && s.videoRequest == VideoRequest.SENT) cancelVideoRequest()
            return
        }
        _state.update { it?.copy(cameraOn = on) }
    }

    /** Vorder- oder Rückkamera. */
    fun switchCamera() {
        // Die andere Seite hat andere Objektive: wieder mit ihrer Hauptkamera, die Stufen meldet sie neu.
        _state.update { it?.copy(frontCamera = !it.frontCamera, zoom = 1f, zoomSteps = emptyList()) }
        // Ganz neues Motiv: lieber gleich mit einem Schlüsselbild weiter.
        videoSender?.requestKeyframe()
    }

    /** Zoom der eigenen Kamera ([CallState.zoom]): eine der Stufen – Weitwinkel, Hauptkamera, Tele. */
    fun setZoom(zoom: Float) {
        val s = _state.value ?: return
        if (s.zoom == zoom) return
        _state.update { it?.copy(zoom = zoom) }
        // Anderer Ausschnitt, womöglich ein anderes Objektiv: wie beim Kamerawechsel mit einem Schlüsselbild weiter.
        videoSender?.requestKeyframe()
    }

    /** Die laufende Kamera meldet ihre Zoom-Stufen (Anrufansicht). */
    fun onZoomSteps(steps: List<Float>) {
        _state.update { if (it == null || it.zoomSteps == steps) it else it.copy(zoomSteps = steps) }
    }

    /** Ergebnis der Berechtigungsabfrage für die Kamera. Ohne geht der Anruf ohne eigenes Bild weiter. */
    fun onCameraPermission(granted: Boolean) {
        val s = _state.value ?: return
        if (!s.video) return
        if (granted) {
            updateVideo()
            return
        }
        if (s.cameraOn) _state.update { it?.copy(cameraOn = false) }
        platform.toast(R.string.video_camera_denied)
    }

    /** Die Kamera ließ sich nicht öffnen (belegt, nicht vorhanden …). */
    fun onCameraError() {
        if (_state.value?.cameraOn != true) return
        _state.update { it?.copy(cameraOn = false) }
        platform.toast(R.string.video_camera_unavailable)
    }

    /** Anrufbildschirm sichtbar oder nicht: Ohne ihn ruht das Bild (Kamera aus, nichts dekodieren). */
    fun setUiVisible(visible: Boolean) {
        if (uiVisible == visible) return
        uiVisible = visible
        receivers.values.forEach { it.setVisible(visible) }
        updateVideo()
    }

    /** Sollte der Vordergrunddienst gerade die Kamera mit anmelden? Auch für die Vorschau, solange ich frage, ob wir zu Video wechseln. */
    fun cameraInUse(): Boolean {
        val s = _state.value ?: return false
        val wanted = s.video || s.videoRequest == VideoRequest.SENT
        return mediaDevice == null && wanted && s.cameraOn && !s.screenSharing && !s.videoBlocked && hasCameraPermission() &&
            s.phase in setOf(CallPhase.CALLING, CallPhase.RINGING, CallPhase.CONNECTED, CallPhase.RECONNECTING)
    }

    /** Profil des eigenen Bilds im 1:1-Anruf: nach Weg, Bridge-Anruf und der gewählten Videoqualität. */
    fun oneToOneProfile(s: CallState): VideoProfile? = VideoProfile.forCall(s.transport, net = s.net != null, quality = dir.videoQuality())

    /** Eigenes Bild im Gruppenanruf: nach dem langsamsten Weg ([kinds]) und der gewählten Videoqualität. */
    fun groupProfile(kinds: Collection<TransportKind?>): VideoProfile? = VideoProfile.forGroup(kinds, dir.videoQuality())

    // ---------------------------------------------------------------- Wechsel zu Video

    /** Was „Video“ im laufenden Sprachanruf gerade bedeutet (Knopf, Anfrage, Hinweis) – siehe [CallUpgrade]. */
    fun videoSwitch(): VideoSwitch = CallUpgrade.option(_state.value)

    /**
     * „Video“ im Sprachanruf: im 1:1-Anruf die Anfrage an das Gegenüber (meine Kamera läuft schon als Vorschau, das Bild geht
     * erst nach der Annahme hinaus), im Gruppenanruf die Kamera an – das macht ohne Rückfrage einen Gruppen-Videoanruf daraus.
     * Fragt das Gegenüber gerade selbst, ist es eine Annahme. Die Kamera-Berechtigung holt der Anrufbildschirm vorher.
     * false = geht gerade nicht ([videoSwitch] sagt, warum).
     */
    fun requestVideo(): Boolean {
        val s = _state.value ?: return false
        return when (CallUpgrade.option(s)) {
            VideoSwitch.REQUEST -> sendVideoRequest(s)
            VideoSwitch.ANSWER -> {
                answerVideoRequest(accept = true)
                true
            }
            VideoSwitch.CAMERA -> {
                switchGroupToVideo(camera = true)
                true
            }
            else -> false
        }
    }

    private fun sendVideoRequest(s: CallState): Boolean {
        val device = peerDevice ?: return false
        if (!sendSignal(device, CallSignal(s.callId, CallSignal.VIDEO_REQUEST))) return false
        videoAsked = true
        videoExpired = false
        // Die eigene Kamera schon als Vorschau – läuft das Bild auf einem Computer, zeigt er sie selbst.
        if (mediaDevice == null && videoSender == null) newVideo(s.peerKey, s.callId)
        clearVideoNotice()
        _state.update { it?.copy(videoRequest = VideoRequest.SENT, cameraOn = true) }
        updateProximity()
        videoRequestJob?.cancel()
        videoRequestJob = scope.launch {
            delay(CallUpgrade.REQUEST_TIMEOUT_MS)
            val now = _state.value
            if (now == null || now.callId != s.callId || now.video || now.videoRequest != VideoRequest.SENT) return@launch
            peerDevice?.let { sendSignal(it, CallSignal(s.callId, CallSignal.VIDEO_DECLINE, CallSignal.UPGRADE_EXPIRED)) }
            videoExpired = true
            Log.i(TAG, "Anruf ${s.callId.take(8)}: keine Antwort auf den Wechsel zu Video – bleibt beim Ton")
            endVideoRequest(R.string.call_video_switch_expired)
        }
        Log.i(TAG, "Anruf ${s.callId.take(8)}: Wechsel zu Video angefragt")
        return true
    }

    /** Meine Anfrage zurückziehen („Abbrechen“ bzw. Kamera aus): Es bleibt beim Ton. */
    fun cancelVideoRequest() {
        val s = _state.value ?: return
        if (s.video || s.videoRequest != VideoRequest.SENT) return
        peerDevice?.let { sendSignal(it, CallSignal(s.callId, CallSignal.VIDEO_DECLINE, CallSignal.UPGRADE_WITHDRAWN)) }
        endVideoRequest(null)
    }

    /**
     * Anfrage des Gegenübers beantworten. Angenommen läuft der Anruf auf beiden Seiten als Videoanruf weiter, meine Kamera nach
     * [camera] – ohne Kamera-Berechtigung ohne eigenes Bild (das Gegenüber sieht dann mein Profilbild, ich sein Bild).
     */
    fun answerVideoRequest(accept: Boolean, camera: Boolean = true) {
        val s = _state.value ?: return
        if (s.video || s.videoRequest != VideoRequest.RECEIVED) return
        val device = peerDevice ?: return
        videoRequestJob?.cancel()
        videoRequestJob = null
        if (!accept) {
            sendSignal(device, CallSignal(s.callId, CallSignal.VIDEO_DECLINE, CallSignal.UPGRADE_DECLINED))
            _state.update { it?.copy(videoRequest = null) }
            Log.i(TAG, "Anruf ${s.callId.take(8)}: Wechsel zu Video abgelehnt")
            return
        }
        videoAccepted = true
        sendSignal(device, CallSignal(s.callId, CallSignal.VIDEO_ACCEPT))
        switchToVideo(camera)
    }

    /** VIDEO_REQUEST, VIDEO_ACCEPT bzw. VIDEO_DECLINE vom Gerät [device] der Gegenseite eines 1:1-Anrufs. */
    private fun onVideoSwitch(device: String, signal: CallSignal, s: CallState) {
        if (s.group || s.connectedAt == null) return
        when (signal.type) {
            CallSignal.VIDEO_REQUEST -> when {
                // Schon Video (mein ACCEPT ging verloren, die Anfrage kam doppelt): noch einmal bestätigen.
                s.video -> sendSignal(device, CallSignal(s.callId, CallSignal.VIDEO_ACCEPT))
                // Beide haben zugleich gefragt: Das zählt als Annahme – auf beiden Seiten.
                s.videoRequest == VideoRequest.SENT -> {
                    videoAccepted = true
                    sendSignal(device, CallSignal(s.callId, CallSignal.VIDEO_ACCEPT))
                    switchToVideo(camera = true)
                }
                s.videoRequest == VideoRequest.RECEIVED -> Unit
                else -> {
                    clearVideoNotice()
                    _state.update { it?.copy(videoRequest = VideoRequest.RECEIVED, peerUpgrade = true) }
                    // Auffällig machen – aus WhatsApp zieht das Handy eine unbeantwortete Anfrage schon nach etwa 5 s zurück.
                    if (mediaDevice == null) platform.videoRequestAlert()
                    videoRequestJob?.cancel()
                    videoRequestJob = scope.launch {
                        // Sicherung, falls das „abgelaufen“ der Gegenseite verloren geht.
                        delay(CallUpgrade.REQUEST_TIMEOUT_MS + CallUpgrade.RECEIVED_SLACK_MS)
                        _state.update { c -> if (c != null && c.callId == s.callId && c.videoRequest == VideoRequest.RECEIVED) c.copy(videoRequest = null) else c }
                    }
                    Log.i(TAG, "Anruf ${s.callId.take(8)}: Gegenüber möchte zu Video wechseln")
                }
            }
            // Angenommen gilt auch, wenn meine Anfrage hier inzwischen abgelaufen bzw. zurückgezogen war (beides hat sich
            // gekreuzt): weiter als Videoanruf, die eigene Kamera nur, wenn ich noch wollte. Ohne je gefragt zu haben: nichts.
            CallSignal.VIDEO_ACCEPT -> if (!s.video && (s.videoRequest == VideoRequest.SENT || videoAsked)) {
                switchToVideo(camera = s.videoRequest == VideoRequest.SENT || videoExpired)
            }
            CallSignal.VIDEO_DECLINE -> when {
                // Ich hatte angenommen, drüben war die Anfrage schon zurückgezogen bzw. abgelaufen: Mein ACCEPT gilt – noch
                // einmal, damit die Gegenseite auch wechselt.
                s.video -> if (videoAccepted && signal.reason != CallSignal.UPGRADE_DECLINED) {
                    sendSignal(device, CallSignal(s.callId, CallSignal.VIDEO_ACCEPT))
                }
                // Abgelehnt – bzw. drüben abgelaufen (die Bridge meldet so, dass WhatsApp nach wenigen Sekunden ohne Antwort
                // selbst aufgibt): Es bleibt beim Ton.
                s.videoRequest == VideoRequest.SENT -> {
                    val expired = signal.reason == CallSignal.UPGRADE_EXPIRED
                    Log.i(TAG, "Anruf ${s.callId.take(8)}: Wechsel zu Video " + (if (expired) "drüben abgelaufen" else "abgelehnt") + " – bleibt beim Ton")
                    endVideoRequest(if (expired) R.string.call_video_switch_expired else R.string.call_video_switch_declined)
                }
                s.videoRequest == VideoRequest.RECEIVED -> {
                    videoRequestJob?.cancel()
                    videoRequestJob = null
                    _state.update { it?.copy(videoRequest = null) }
                }
            }
        }
    }

    /**
     * Der 1:1-Sprachanruf läuft ab jetzt als Videoanruf: Bild aufbauen (hier bzw. am Computer, der es am Stand sieht), eigene
     * Kamera nach [camera], Lautsprecher wie bei Videoanrufen, und beide Seiten beginnen mit einem Schlüsselbild. Die Kamera der
     * Gegenseite gilt als an (sie hat gefragt bzw. angenommen) – sonst sagt es ihr VIDEO_OFF gleich.
     */
    private fun switchToVideo(camera: Boolean) {
        val s = _state.value ?: return
        if (s.video || s.group) return
        videoRequestJob?.cancel()
        videoRequestJob = null
        videoNoticeJob?.cancel()
        videoNoticeJob = null
        // Die Vorschau meiner Anfrage wird zum Bild des Anrufs; sonst (angenommen) jetzt Sender und Empfänger.
        if (mediaDevice == null && (videoSender == null || receivers[s.peerKey] == null)) newVideo(s.peerKey, s.callId)
        cameraAnnounced = null
        _state.update {
            it?.copy(
                video = true,
                cameraOn = camera,
                remoteCameraOn = true,
                remotePaused = false,
                videoRequest = null,
                videoNotice = null,
                peerUpgrade = true,
            )
        }
        if (mediaDevice == null && s.route == AudioRoute.EARPIECE && !platform.headsetConnected()) platform.selectRoute(AudioRoute.SPEAKER)
        updateProximity()
        requestKeyframe()
        peerDevice?.let { sendSignal(it, CallSignal(s.callId, CallSignal.KEYFRAME)) }
        Log.i(TAG, "Anruf ${s.callId.take(8)} läuft jetzt als Videoanruf" + if (camera) "" else " (ohne eigene Kamera)")
    }

    /** Meine Anfrage endet ohne Wechsel: Vorschau aus, kurzer Hinweis [notice] (null = selbst zurückgezogen, keiner). */
    private fun endVideoRequest(@StringRes notice: Int?) {
        videoRequestJob?.cancel()
        videoRequestJob = null
        val s = _state.value ?: return
        if (s.video) return
        releaseVideo()
        _state.update { it?.copy(videoRequest = null, cameraOn = false) }
        updateProximity()
        if (notice != null) showVideoNotice(notice)
    }

    private fun showVideoNotice(@StringRes id: Int) {
        val callId = _state.value?.callId ?: return
        _state.update { it?.copy(videoNotice = text(id)) }
        // Ohne sichtbaren Anrufbildschirm (verkleinert) zusätzlich als Toast – die Leiste oben hat dafür keinen Platz.
        if (!uiVisible && mediaDevice == null) platform.toast(id)
        videoNoticeJob?.cancel()
        videoNoticeJob = scope.launch {
            delay(CallUpgrade.NOTICE_MS)
            _state.update { c -> if (c != null && c.callId == callId) c.copy(videoNotice = null) else c }
        }
    }

    private fun clearVideoNotice() {
        videoNoticeJob?.cancel()
        videoNoticeJob = null
        if (_state.value?.videoNotice != null) _state.update { it?.copy(videoNotice = null) }
    }

    /**
     * Gruppen-Sprachanruf → Gruppen-Videoanruf ohne Rückfrage (wie bei WhatsApp): weil ich die Kamera einschalte ([camera]) bzw.
     * ein anderer Teilnehmer es getan hat (JOIN/PRESENT mit video, VIDEO_ON) – dann ohne eigene Kamera. Alle erfahren es per
     * PRESENT mit video; wer nicht teilnimmt, sieht danach „Gruppen-Videoanruf läuft“.
     */
    private fun switchGroupToVideo(camera: Boolean) {
        val s = _state.value ?: return
        val groupId = s.groupId ?: return
        if (s.video || !inGroupCall(s)) return
        if (mediaDevice == null) newGroupVideo(s.callId, groupId)
        cameraAnnounced = null
        _state.value = s.copy(video = true, cameraOn = camera)
        if (mediaDevice == null && s.route == AudioRoute.EARPIECE && !platform.headsetConnected()) platform.selectRoute(AudioRoute.SPEAKER)
        updateProximity()
        publishGroup()
        _state.value?.let { sendToGroup(presentSignal(it), everyone = true) }
        Log.i(TAG, "Gruppenanruf ${s.callId.take(8)} läuft jetzt mit Video" + if (camera) " (Kamera eingeschaltet)" else "")
    }

    // ---------------------------------------------------------------- Computer als Endgerät

    /** VIDEO_ON/VIDEO_OFF u. Ä. an die Gegenseite: im Gruppenanruf an alle, die drin sind. */
    private fun sendToPeers(s: CallState, signal: CallSignal) {
        if (s.group) audioTargets.forEach { sendSignal(it, signal) } else sendSignal(peerDevice ?: s.peerKey, signal)
    }

    /**
     * Ton und Bild auf [device] verlegen (null = zurück aufs Handy). Die Gegenseite bekommt ein
     * VIDEO_OFF „pausiert“: Danach kommt Bild von einem anderen Encoder mit anderer Zeitbasis.
     */
    fun moveMedia(device: CallMediaDevice?) {
        val s = _state.value ?: return
        if (s.phase == CallPhase.ENDED || s.phase == CallPhase.INCOMING || mediaDevice === device) return
        if (s.video && s.connectedAt != null) {
            sendToPeers(s, CallSignal(s.callId, CallSignal.VIDEO_OFF, CallSignal.REASON_PAUSED, groupId = s.groupId))
        }
        cameraAnnounced = null
        // Ein geteilter Bildschirm endet mit dem Gerätewechsel (der Sender wird neu angelegt).
        screenGrant = null
        mediaDevice = device
        Log.i(TAG, "Ton und Bild jetzt auf " + (device?.name ?: "dem Handy"))
        if (device != null) {
            stopLocalAudio()
            releaseVideo()
            stopRingback()
            stopReconnectTone()
            routeJob?.cancel()
            platform.stopRouting()
            platform.proximityLock(false)
            _state.update { it?.copy(device = device.name, screenSharing = false) }
        } else {
            _state.update { it?.copy(device = null, screenSharing = false) }
            startRouting()
            if (s.connectedAt != null) startLocalAudio()
            if (s.video) {
                if (s.group) newGroupVideo(s.callId, s.groupId!!) else newVideo(s.peerKey, s.callId)
            } else if (s.videoRequest == VideoRequest.SENT) {
                // Ich frage gerade, ob wir zu Video wechseln: die Vorschau jetzt hier.
                newVideo(s.peerKey, s.callId)
            }
            updateVideo()
        }
        platform.startService()
    }

    /** Der Computer mit Ton und Bild ist weg (Verbindung getrennt): weiter auf dem Handy, sofern es darf. */
    fun deviceGone(device: CallMediaDevice) {
        if (mediaDevice !== device) return
        val s = _state.value ?: return
        if (s.phase == CallPhase.ENDED) return
        if (!platform.hasPermission(Manifest.permission.RECORD_AUDIO)) {
            hangUp()
            return
        }
        moveMedia(null)
    }

    /** Tonpaket vom Computer (Format wie bei [CallAudio]); die Nummer wird hier neu vergeben. */
    fun deviceAudio(device: CallMediaDevice, packet: ByteArray) {
        if (mediaDevice !== device) return
        val s = _state.value ?: return
        if (s.muted || s.held || (s.phase != CallPhase.CONNECTED && s.phase != CallPhase.RECONNECTING)) return
        sendAudio(packet)
    }

    /** Alle Fragmente eines Videobildes vom Computer; false = verworfen (Leitung voll). */
    fun deviceVideo(device: CallMediaDevice, fragments: List<ByteArray>): Boolean {
        if (mediaDevice !== device) return false
        val s = _state.value ?: return false
        if (!s.video || s.phase != CallPhase.CONNECTED || s.videoBlocked || s.held) return false
        if (fragments.isEmpty() || fragments.any { it.size <= VideoPackets.HEADER }) return false
        val peer = peerDevice
        val sent = if (s.group) sendGroupVideo(fragments) else peer != null && sendVideo(peer, fragments)
        if (!sent) device.videoDropped()
        return sent
    }

    /** Signal vom Computer an einen Absender (KEYFRAME, VIDEO_SLOW); im Gruppenanruf an Teilnehmer [to] (Konto). */
    fun deviceSignal(device: CallMediaDevice, type: Int, to: String? = null) {
        if (mediaDevice !== device || (type != CallSignal.KEYFRAME && type != CallSignal.VIDEO_SLOW)) return
        val s = _state.value ?: return
        if (s.connectedAt == null) return
        if (!s.group) {
            sendSignal(peerDevice ?: s.peerKey, CallSignal(s.callId, type))
        } else if (to != null && to in audioAccounts) {
            sendToAccount(to, CallSignal(s.callId, type, groupId = s.groupId))
        }
    }

    /**
     * Bild des Computers an/aus → VIDEO_ON/VIDEO_OFF an die Gegenseite; [screen] = er teilt seinen
     * Bildschirm statt der Kamera.
     */
    fun setDeviceCamera(device: CallMediaDevice, on: Boolean, screen: Boolean = false) {
        if (mediaDevice !== device) return
        val s = _state.value ?: return
        if (!s.video) return
        _state.update { it?.copy(cameraOn = on && !screen, screenSharing = on && screen) }
        if (s.connectedAt != null && cameraAnnounced != on) {
            cameraAnnounced = on
            val type = if (on) CallSignal.VIDEO_ON else CallSignal.VIDEO_OFF
            sendToPeers(s, CallSignal(s.callId, type, CallSignal.REASON_CAMERA_OFF, groupId = s.groupId))
        }
    }

    // ---------------------------------------------------------------- Gruppenanrufe

    /**
     * Gruppenanruf starten: Alle [members] (Standard: alle Mitglieder außer Pseudonymen) werden angerufen;
     * mit [video] als Gruppen-Videoanruf (höchstens [MAX_GROUP_VIDEO] Teilnehmer). Liefert eine Fehlermeldung oder null.
     */
    suspend fun startGroupCall(groupId: String, members: Collection<String>? = null, device: CallMediaDevice? = null, video: Boolean = false): String? {
        if (_state.value != null) return text(R.string.call_error_already_in_call)
        if (accountBusy(null)) return text(R.string.call_error_other_device)
        val conv = dir.getConversation(groupId)
        if (conv == null || conv.type != ConversationType.GROUP || !conv.active) return text(R.string.call_error_group_not_member)
        if (conv.selfKey != null) return text(R.string.call_error_group_pseudonym)
        // Gruppenanrufe aus (Format 3 des Gruppenstands, nur Admins schalten es um): niemand startet hier einen – auch Admins nicht.
        if (conv.callsOff) return text(R.string.group_calls_off_hint)
        val all = callableMembers(groupId)
        val selected = members?.toSet()?.intersect(all) ?: all
        if (selected.isEmpty()) return text(R.string.call_error_group_empty)
        if (selected.size > MAX_GROUP_CALL - 1) return text(R.string.call_error_group_too_many, MAX_GROUP_CALL)
        if (video && selected.size > MAX_GROUP_VIDEO - 1) return text(R.string.call_error_group_video_too_many, MAX_GROUP_VIDEO)
        // Zweitgerät: Ältere Mitglieder kennen es nicht – Gruppenanrufe mit ihnen gehen nur vom Hauptgerät.
        if (net.myDevice != me && selected.any { !capable(it) }) return text(R.string.call_error_group_older_peer)
        if (_state.value != null) return text(R.string.call_error_already_in_call)
        val callId = UUID.randomUUID().toString()
        startedAt = clock()
        resetSequences()
        mediaDevice = device
        val r = GroupRoster(clock)
        selected.forEach { r.invite(it) }
        roster = r
        groupMembers = all
        groupFanOut = fanOutFor(all)
        resetGroupDevices()
        myInvites += selected
        if (video && device == null) newGroupVideo(callId, groupId)
        _state.value = CallState(
            callId,
            me,
            conv.title ?: text(R.string.chat_group),
            conv.avatarPath,
            outgoing = true,
            phase = CallPhase.CALLING,
            groupId = groupId,
            device = device?.name,
            video = video,
            cameraOn = video,
        )
        platform.stopVoicePlayback()
        platform.startService()
        startRouting()
        publishGroup()
        sendInvites()
        startGroupLoop()
        platform.cancelMissedCall(groupId)
        Log.i(TAG, "Gruppenanruf ${callId.take(8)} in ${groupId.take(8)} mit ${selected.size} Eingeladenen" + if (groupFanOut) " (alle Geräte)" else "")
        return null
    }

    /** Einem laufenden Gruppenanruf beitreten (siehe [ongoingGroupCalls]). Liefert eine Fehlermeldung oder null. */
    suspend fun joinGroupCall(groupId: String, device: CallMediaDevice? = null): String? {
        if (_state.value != null) return text(R.string.call_error_already_in_call)
        if (accountBusy(null)) return text(R.string.call_error_other_device)
        val ongoing = _ongoing.value[groupId] ?: return text(R.string.call_error_group_over)
        val conv = dir.getConversation(groupId)
        if (conv == null || conv.type != ConversationType.GROUP || !conv.active) return text(R.string.call_error_group_not_member)
        if (conv.selfKey != null) return text(R.string.call_error_group_pseudonym)
        val all = callableMembers(groupId)
        if (net.myDevice != me && ongoing.participants.any { it != me && !capable(it) }) return text(R.string.call_error_group_older_peer)
        if (_state.value != null) return text(R.string.call_error_already_in_call)
        startedAt = clock()
        resetSequences()
        mediaDevice = device
        val r = GroupRoster(clock)
        ongoing.participants.filter { it != me }.forEach { r.hint(it) }
        roster = r
        groupMembers = all
        groupFanOut = fanOutFor(all)
        resetGroupDevices()
        _ongoing.update { it - groupId }
        if (ongoing.video && device == null) newGroupVideo(ongoing.callId, groupId)
        _state.value = CallState(
            ongoing.callId,
            me,
            conv.title ?: text(R.string.chat_group),
            conv.avatarPath,
            outgoing = false,
            phase = CallPhase.CONNECTED,
            connectedAt = clock(),
            groupId = groupId,
            device = device?.name,
            video = ongoing.video,
            cameraOn = ongoing.video,
        )
        platform.stopVoicePlayback()
        platform.startService()
        startRouting()
        sendToGroup(joinSignal(_state.value!!), everyone = true)
        startMedia()
        publishGroup()
        startGroupLoop()
        platform.cancelMissedCall(groupId)
        // Klingelte er vorhin hier unbeantwortet: in Anrufliste und Chat gleich nicht mehr verpasst.
        joinedLater(ongoing.callId, elsewhere = false)
        Log.i(TAG, "Gruppenanruf ${ongoing.callId.take(8)} beigetreten")
        return null
    }

    private fun resetGroupDevices() {
        invitesSent.clear()
        woken.clear()
        groupDevices.clear()
        invitedDevices.clear()
        myInvites.clear()
        reinvites.clear()
        upgraders.clear()
    }

    /**
     * Im laufenden Gruppenanruf weitere Mitglieder anrufen bzw. die erneut, die aufgelegt, abgelehnt oder nicht abgenommen
     * haben – von jedem Teilnehmer aus, nicht nur vom Anrufer. Die Einladung trägt [CallSignal.again]: Es klingelt auch bei
     * dem, der den Anruf schon verlassen hat. Liefert eine Fehlermeldung oder null.
     */
    suspend fun inviteToGroupCall(accounts: Collection<String>): String? {
        val s = _state.value ?: return text(R.string.call_error_group_over)
        val groupId = s.groupId
        if (groupId == null || !inGroupCall(s)) return text(R.string.call_error_group_over)
        val all = callableMembers(groupId)
        val r = roster?.takeIf { _state.value?.callId == s.callId } ?: return text(R.string.call_error_group_over)
        val wanted = accounts.distinct().filter { it in all && r.state(it) !in IN_OR_RINGING }
        if (wanted.isEmpty()) return null
        val taken = r.states().count { it.value in IN_OR_RINGING }
        if (taken + wanted.size + 1 > MAX_GROUP_CALL) return text(R.string.call_error_group_too_many, MAX_GROUP_CALL)
        if (s.video && taken + wanted.size + 1 > MAX_GROUP_VIDEO) return text(R.string.call_error_group_video_too_many, MAX_GROUP_VIDEO)
        // Zweitgerät: Ältere Mitglieder kennen es nicht (wie beim Start).
        if (net.myDevice != me && wanted.any { !capable(it) }) return text(R.string.call_error_group_older_peer)
        groupMembers = all
        groupFanOut = fanOutFor(all)
        for (account in wanted) {
            r.invite(account, again = true)
            myInvites += account
            reinvites += account
            // Frisch klingeln: Geräte, die schon eine Einladung hatten bzw. geweckt wurden, bekommen eine neue.
            invitedDevices.remove(account)?.let { invitesSent.removeAll(it) }
            candidates(account).forEach {
                invitesSent.remove(it)
                woken.remove(it)
            }
        }
        publishGroup()
        sendInvites()
        Log.i(TAG, "Gruppenanruf ${s.callId.take(8)}: ${wanted.size} nachträglich eingeladen")
        return null
    }

    /**
     * Mitglieder der Gruppe des laufenden Anrufs (ohne mich und Pseudonyme) mit Namen und Profilbild – zum Einladen; wie sie
     * gerade im Anruf stehen, sagt [CallState.participants].
     */
    suspend fun groupCallMembers(): List<GroupCallMember> {
        val groupId = _state.value?.groupId ?: return emptyList()
        return dir.members(groupId).filter { !it.anonymous && it.memberKey != me }.map { m ->
            val contact = dir.getContact(m.memberKey)
            val name = contact?.displayName() ?: m.name.takeIf { it.isNotBlank() } ?: dir.displayName(m.memberKey)
            GroupCallMember(m.memberKey, name, contact?.avatarPath)
        }
    }

    private suspend fun callableMembers(groupId: String): Set<String> =
        dir.members(groupId).filter { !it.anonymous && it.memberKey != me }.mapTo(LinkedHashSet()) { it.memberKey }

    private fun acceptGroup(s: CallState) {
        _state.update { it?.copy(phase = CallPhase.CONNECTED, connectedAt = clock()) }
        timeoutJob?.cancel()
        startRouting()
        sendToGroup(joinSignal(s), everyone = true)
        startMedia()
        publishGroup()
        Log.i(TAG, "Gruppenanruf ${s.callId.take(8)} angenommen")
    }

    /** Bin ich in diesem Gruppenanruf (nicht nur angeklingelt)? */
    private fun inGroupCall(s: CallState) = s.group && s.phase != CallPhase.INCOMING && s.phase != CallPhase.ENDED

    /**
     * Signal an die Gruppe: an alle, mit denen etwas läuft, und mit [everyone] auch an alle übrigen
     * erreichbaren Mitglieder (die sehen dann, dass ein Anruf läuft bzw. vorbei ist) – je Konto an seine Geräte.
     */
    private fun sendToGroup(signal: CallSignal, everyone: Boolean) {
        val devices = LinkedHashSet<String>()
        roster?.let { r -> r.watched().forEach { devices += devicesFor(it) } }
        if (everyone) groupMembers.forEach { account -> devicesFor(account).filterTo(devices) { net.isOnline(it) } }
        devices.removeAll { it == net.myDevice || net.accountOf(it) == me }
        devices.forEach { sendSignal(it, signal) }
    }

    private fun presentSignal(s: CallState) = CallSignal(
        s.callId,
        CallSignal.PRESENT,
        video = s.video,
        groupId = s.groupId,
        members = (roster?.audioTargets().orEmpty() + me).toList(),
        camera = cameraAnnounced == true,
        upgrade = true,
    )

    /** PRESENT an [device] – und halte ich gerade, gleich danach HOLD (PRESENT setzt „gehalten“ dort zurück). */
    private fun sendPresent(device: String, s: CallState) {
        sendSignal(device, presentSignal(s))
        if (s.held) sendSignal(device, CallSignal(s.callId, CallSignal.HOLD, groupId = s.groupId))
    }

    private fun joinSignal(s: CallState) =
        CallSignal(s.callId, CallSignal.JOIN, video = s.video, groupId = s.groupId, camera = cameraAnnounced == true, upgrade = true)

    /**
     * Einladungen an alle, die noch keine haben und jetzt erreichbar sind; wer nicht verbunden ist, wird geweckt. Je Konto
     * an jedes passende Gerät ([candidates]).
     */
    private fun sendInvites() {
        val s = _state.value ?: return
        val r = roster ?: return
        if (!inGroupCall(s)) return
        val joined = r.audioTargets()
        // Wer angerufen hat, lädt alle ein; wer beigetreten ist, nur die, die er selbst nachträglich eingeladen hat.
        val pending = r.states().filterValues { it == PeerState.INVITED || it == PeerState.RINGING }.keys
            .filterTo(LinkedHashSet()) { s.outgoing || it in myInvites }
        for (account in pending) {
            for (device in candidates(account)) {
                if (device in invitesSent) continue
                if (net.isOnline(device)) {
                    if (device != account && !supportsDeviceCalls(device)) continue
                    val invite = CallSignal(
                        s.callId,
                        CallSignal.INVITE,
                        video = s.video,
                        groupId = s.groupId,
                        members = (joined + me).toList(),
                        invited = (pending - account).toList(),
                        again = account in reinvites,
                        upgrade = true,
                    )
                    if (sendSignal(device, invite)) {
                        invitesSent += device
                        invitedDevices.getOrPut(account) { LinkedHashSet() } += device
                    }
                } else if (device !in woken && net.canWake(device)) {
                    woken += device
                    scope.launch { net.wakeNow(device) }
                }
            }
        }
    }

    /** Jede Sekunde: Fristen, Einladungen, Ende; alle 30 s ein Lebenszeichen an Mitglieder außerhalb des Anrufs. */
    private fun startGroupLoop() {
        groupJob?.cancel()
        groupJob = scope.launch {
            var ticks = 0
            while (true) {
                delay(GROUP_TICK_MS)
                val s = _state.value ?: break
                val r = roster ?: break
                if (s.phase == CallPhase.ENDED) break
                if (r.expire(RING_TIMEOUT_MS, CONFIRM_TIMEOUT_MS, RECONNECT_GRACE_MS)) publishGroup()
                sendInvites()
                if (inGroupCall(s) && ++ticks % HEARTBEAT_TICKS == 0) {
                    val present = presentSignal(s)
                    groupMembers.filter { r.state(it) != PeerState.JOINED && r.state(it) != PeerState.RECONNECTING }
                        .forEach { account -> devicesFor(account).filter { net.isOnline(it) }.forEach { sendSignal(it, present) } }
                }
                checkGroupEnd()
            }
        }
    }

    /** Teilnehmerliste, Tonziele und Phase nach einer Änderung im [roster]. */
    private fun publishGroup() {
        val s = _state.value ?: return
        val r = roster ?: return
        if (!s.group || s.phase == CallPhase.ENDED) return
        val targets = if (inGroupCall(s)) r.audioTargets() else emptySet()
        // Wer gegangen ist, braucht keinen Jitterpuffer und keinen Decoder mehr.
        (audioAccounts - targets).forEach { audio?.removeStream(it) }
        val newcomers = targets - audioAccounts
        audioAccounts = targets
        audioTargets = targets.flatMapTo(LinkedHashSet()) { groupDevices[it]?.takeIf { d -> d.isNotEmpty() } ?: setOf(it) }
        // Neu im Gespräch: Läuft mein Bild schon, erfahren sie es gleich – mein JOIN bzw. VIDEO_ON kann vor ihnen rausgegangen sein.
        if (s.video && cameraAnnounced == true) newcomers.forEach { sendToAccount(it, CallSignal(s.callId, CallSignal.VIDEO_ON, groupId = s.groupId)) }
        // Ebenso, dass ich gerade halte.
        if (s.held) newcomers.forEach { sendToAccount(it, CallSignal(s.callId, CallSignal.HOLD, groupId = s.groupId)) }
        heldPeers.retainAll(targets)
        if (s.video && videoSender != null) {
            targets.forEach { key -> addReceiver(key, s.callId) { type -> sendToAccount(key, CallSignal(s.callId, type, groupId = s.groupId)) } }
            (receivers.keys - targets).forEach { removeReceiver(it) }
        }
        val missingNames = r.keys.filter { it !in names }
        if (missingNames.isNotEmpty()) {
            missingNames.forEach { names[it] = ChatRepository.fallbackName(it) to null }
            scope.launch { fillNames(s.groupId!!, missingNames) }
        }
        val participants = r.states().map { (key, state) ->
            val (name, avatar) = names[key] ?: (ChatRepository.fallbackName(key) to null)
            CallParticipant(key, name, avatar, state, camera = s.video && cameras[key] == true, upgrade = key in upgraders, held = key in heldPeers)
        }
        var phase = s.phase
        var connectedAt = s.connectedAt
        if (s.outgoing && connectedAt == null && inGroupCall(s)) {
            if (r.anyActive()) {
                // Der Erste hat angenommen: Jetzt läuft das Gespräch.
                phase = CallPhase.CONNECTED
                connectedAt = clock()
            } else if (participants.any { it.state == PeerState.RINGING }) {
                phase = CallPhase.RINGING
            }
        }
        if (connectedAt != null && inGroupCall(s)) {
            phase = if (!r.anyJoined() && r.anyActive()) CallPhase.RECONNECTING else CallPhase.CONNECTED
        }
        _state.value = s.copy(participants = participants, phase = phase, connectedAt = connectedAt)
        if (phase == CallPhase.RINGING) startRingback() else stopRingback()
        if (s.connectedAt == null && connectedAt != null) {
            Log.i(TAG, "Gruppenanruf ${s.callId.take(8)} verbunden")
            startMedia()
            updateProximity()
        }
        if (phase == CallPhase.RECONNECTING) {
            if (reconnectTone?.isActive != true) {
                reconnectTone = scope.launch {
                    delay(RECONNECT_TONE_AFTER_MS)
                    reconnectTone = null
                    startReconnectTone()
                }
            }
        } else {
            stopReconnectTone()
        }
        net.setCallPeers(callPeersOf(_state.value))
    }

    private suspend fun fillNames(groupId: String, keys: List<String>) {
        val members = dir.members(groupId).associateBy { it.memberKey }
        for (key in keys) {
            val contact = dir.getContact(key)
            val name = contact?.displayName() ?: members[key]?.name?.takeIf { it.isNotBlank() } ?: dir.displayName(key)
            names[key] = name to contact?.avatarPath
        }
        publishGroup()
    }

    /** Niemand mehr da (und es klingelt nirgends) → Anruf vorbei. */
    private fun checkGroupEnd() {
        val s = _state.value ?: return
        val r = roster ?: return
        if (!s.group || s.phase == CallPhase.ENDED) return
        if (s.phase == CallPhase.INCOMING) {
            // Alle, die drin waren, sind weg: Es klingelt nicht mehr.
            if (!r.anyActive() && r.states().values.none { it == PeerState.CONNECTING }) finish(CallStatus.MISSED, text(R.string.call_end_missed))
            return
        }
        if (r.anyActive() || r.anyPending()) return
        when {
            s.connectedAt == null -> finish(CallStatus.MISSED, text(R.string.call_end_nobody_answered))
            r.states().values.any { it == PeerState.LEFT } -> finish(CallStatus.COMPLETED, text(R.string.call_end_everyone_left))
            else -> finish(CallStatus.COMPLETED, text(R.string.call_error_group_over))
        }
    }

    private suspend fun handleGroupSignal(device: String, signal: CallSignal) {
        val groupId = signal.groupId ?: return
        // Teilnehmer sind Konten: Signale eines Zweitgeräts gelten für sein Konto.
        val account = if (signal.type in ARRIVAL_TYPES) accountFor(device) else net.accountOf(device)
        // Eigene Geräte nehmen nie gemeinsam an einem Gruppenanruf teil – sie verständigen sich über DEVICE_STATE.
        if (account == me) return
        val s = _state.value
        val mine = s != null && s.callId == signal.callId && s.groupId == groupId && s.phase != CallPhase.ENDED
        // Nur von Mitgliedern; die des laufenden Anrufs sind bekannt, sonst nachsehen.
        val member = if (mine) account in groupMembers else account in callableMembers(groupId)
        if (!member) {
            Log.w(TAG, "Gruppenanruf-Signal von Nicht-Mitglied ${device.take(8)} ignoriert")
            return
        }
        // Gruppenanrufe aus: Neue Anrufe (etwa von einer älteren Version) klingeln nicht, kein verpasster Anruf, kein „läuft“-
        // Hinweis (LEAVE räumt einen von vorher weiterhin ab). Einen Anruf, in dem ich schon bin, lässt das Umschalten weiterlaufen.
        if (!mine && signal.type in ARRIVAL_TYPES && dir.getConversation(groupId)?.callsOff == true) {
            if (signal.type == CallSignal.INVITE) Log.i(TAG, "Gruppenanruf ${signal.callId.take(8)} in ${groupId.take(8)} ignoriert: Gruppenanrufe aus")
            return
        }
        when (signal.type) {
            CallSignal.INVITE -> {
                noteOngoing(groupId, signal.callId, signal.members.orEmpty() + account, signal.video)
                // Ausdrücklich erneut eingeladen: Verlassen bzw. Abgelehnt von vorhin gilt nicht mehr – es klingelt wieder.
                if (signal.again && !mine) {
                    leftGroupCalls.remove(signal.callId)
                    ended.remove(signal.callId)
                }
                when {
                    mine -> if (s.phase == CallPhase.INCOMING) {
                        sendSignal(device, CallSignal(signal.callId, CallSignal.RINGING, groupId = groupId))
                    } else {
                        if (signal.upgrade) upgraders += account
                        joinedFrom(account, device)
                        sendPresent(device, s)
                        publishGroup()
                    }
                    signal.callId in leftGroupCalls ->
                        sendSignal(device, CallSignal(signal.callId, CallSignal.LEAVE, groupId = groupId))
                    signal.callId in ended -> if (ended[signal.callId] == CallStatus.DECLINED) {
                        sendSignal(device, CallSignal(signal.callId, CallSignal.REJECT, CallSignal.REASON_DECLINED, groupId = groupId))
                    }
                    // Ein anderes eigenes Gerät ist schon drin – hier nicht klingeln.
                    ownDeviceIn(signal.callId) -> Unit
                    s != null || accountBusy(signal.callId) -> {
                        sendSignal(device, CallSignal(signal.callId, CallSignal.REJECT, CallSignal.REASON_BUSY, groupId = groupId))
                        logMissedGroup(account, groupId, signal.callId)
                    }
                    else -> ringGroup(device, account, groupId, signal)
                }
            }
            CallSignal.RINGING -> if (mine) {
                roster?.ringing(account)
                publishGroup()
            }
            CallSignal.JOIN -> {
                noteOngoing(groupId, signal.callId, setOf(account), signal.video)
                if (mine) {
                    cameras[account] = signal.camera
                    if (signal.upgrade) upgraders += account
                    joinedFrom(account, device)
                    silenceOthers(account, device, CallSignal.REASON_ELSEWHERE)
                    // Neu bzw. wieder beigetreten: Ein HOLD von vorher gilt nicht mehr.
                    heldPeers -= account
                    // Wer beitritt, zählt Ton und Bild wieder ab 0 (resetSequences). Stand er hier noch als „drin“ (App neu
                    // gestartet, sein LEAVE ging verloren), gälte sonst alles Neue als alt – bis die Nummern den alten Stand
                    // überholen, bliebe er stumm und ohne Bild.
                    senderRestarted(account)
                    if (inGroupCall(s)) sendPresent(device, s)
                    publishGroup()
                    // Wer mit Bild beitritt, macht aus meinem Sprachanruf einen Videoanruf (er hat die Kamera eingeschaltet).
                    if (signal.video) switchGroupToVideo(camera = false)
                }
            }
            CallSignal.PRESENT -> {
                noteOngoing(groupId, signal.callId, signal.members.orEmpty() + account, signal.video)
                if (mine) {
                    val r = roster ?: return
                    cameras[account] = signal.camera
                    if (signal.upgrade) upgraders += account
                    joinedFrom(account, device)
                    silenceOthers(account, device, CallSignal.REASON_ELSEWHERE)
                    // Wer noch hält, schickt gleich danach HOLD (sendPresent) – ein UNHOLD kann verloren gegangen sein.
                    heldPeers -= account
                    signal.members?.filter { it != me && it != account }?.forEach { r.hint(it) }
                    publishGroup()
                    // Der Anruf läuft bei den anderen schon mit Bild (jemand hat die Kamera eingeschaltet): hier auch.
                    if (signal.video) switchGroupToVideo(camera = false)
                } else if (signal.callId in leftGroupCalls) {
                    // Ich war drin und bin gegangen – das LEAVE ging wohl verloren.
                    sendSignal(device, CallSignal(signal.callId, CallSignal.LEAVE, groupId = groupId))
                }
            }
            CallSignal.LEAVE -> {
                // Ein Konto ist erst draußen, wenn keins seiner Geräte mehr drin ist.
                val gone = !mine || leftFrom(account, device)
                if (gone) forgetOngoing(groupId, signal.callId, account)
                if (mine) {
                    if (gone) {
                        roster?.left(account)
                        heldPeers -= account
                    }
                    publishGroup()
                    checkGroupEnd()
                }
            }
            CallSignal.REJECT -> if (mine) {
                if (groupDevices[account].isNullOrEmpty()) {
                    val busy = signal.reason == CallSignal.REASON_BUSY
                    roster?.rejected(account, busy = busy)
                    // Abgelehnt bzw. besetzt gilt fürs ganze Konto: Seine anderen Geräte verstummen.
                    silenceOthers(account, device, if (busy) CallSignal.REASON_BUSY else CallSignal.REASON_DECLINED_ELSEWHERE)
                }
                publishGroup()
                checkGroupEnd()
            }
            // Mehrgeräte: Wer einlädt, sagt den übrigen Geräten eines Kontos, dass eins geantwortet hat.
            CallSignal.END -> if (mine && s.phase == CallPhase.INCOMING && account == s.peerKey) {
                when (signal.reason) {
                    CallSignal.REASON_ELSEWHERE -> finishElsewhere(s)
                    CallSignal.REASON_DECLINED_ELSEWHERE -> finish(CallStatus.DECLINED, text(R.string.call_end_declined_elsewhere))
                    CallSignal.REASON_BUSY -> finish(CallStatus.MISSED, text(R.string.call_end_busy_elsewhere))
                }
            }
            // Gruppen-Videoanruf: Kamera eines Teilnehmers an/aus, Schlüsselbild bzw. weniger Bitrate für mein Bild.
            CallSignal.VIDEO_ON, CallSignal.VIDEO_OFF -> if (mine) {
                val on = signal.type == CallSignal.VIDEO_ON
                // Kamera eines Teilnehmers im Sprachanruf an: ab jetzt ein Gruppen-Videoanruf (ohne Rückfrage, wie bei WhatsApp).
                if (on && !s.video) switchGroupToVideo(camera = false)
                if (_state.value?.video == true) {
                    cameras[account] = on
                    if (!on) receivers[account]?.remoteStopped()
                    publishGroup()
                }
            }
            CallSignal.KEYFRAME -> if (mine) requestKeyframe()
            CallSignal.VIDEO_SLOW -> if (mine) {
                val media = mediaDevice
                if (media != null) media.slow() else videoSender?.onRemoteSlow()
            }
            CallSignal.HOLD, CallSignal.UNHOLD -> if (mine && account in audioAccounts) {
                if (signal.type == CallSignal.HOLD) heldPeers += account else heldPeers -= account
                publishGroup()
            }
        }
    }

    private suspend fun ringGroup(device: String, account: String, groupId: String, signal: CallSignal) {
        val conv = dir.getConversation(groupId)
        if (conv == null || conv.type != ConversationType.GROUP || !conv.active || conv.selfKey != null) return
        val contact = dir.getContact(account)
        // Blockiert: still übergehen (wie im Einzelanruf) – er erfährt nicht, ob wir erreichbar sind.
        if (contact?.blocked == true) return
        val members = dir.members(groupId)
        val inviter = contact?.displayName() ?: members.firstOrNull { it.memberKey == account }?.name?.takeIf { it.isNotBlank() }
            ?: dir.displayName(account)
        // Während der Abfragen kann ein anderer Anruf begonnen haben.
        if (_state.value != null || ownDeviceIn(signal.callId)) return
        startedAt = clock()
        resetSequences()
        mediaDevice = null
        val r = GroupRoster(clock)
        signal.members?.filter { it != me }?.forEach { r.hint(it) }
        signal.invited?.filter { it != me }?.forEach { r.invite(it) }
        roster = r
        resetGroupDevices()
        if (signal.upgrade) upgraders += account
        joinedFrom(account, device)
        groupMembers = members.filter { !it.anonymous && it.memberKey != me }.mapTo(LinkedHashSet()) { it.memberKey }
        groupFanOut = fanOutFor(groupMembers)
        val title = conv.title ?: text(R.string.chat_group)
        cameras.clear()
        if (signal.video) cameras[account] = true
        _state.value = CallState(
            callId = signal.callId,
            peerKey = account,
            name = title,
            avatarPath = conv.avatarPath,
            outgoing = false,
            phase = CallPhase.INCOMING,
            groupId = groupId,
            inviter = inviter,
            video = signal.video,
            cameraOn = signal.video,
        )
        publishGroup()
        sendSignal(device, CallSignal(signal.callId, CallSignal.RINGING, groupId = groupId))
        val text = text(if (signal.video) R.string.notif_incoming_group_video_call else R.string.notif_incoming_group_call, inviter)
        platform.showIncomingCall(signal.callId, title, conv.avatarPath, signal.video, text)
        timeoutJob = scope.launch {
            delay(RING_TIMEOUT_MS + 2000)
            if (_state.value?.phase == CallPhase.INCOMING) finish(CallStatus.MISSED, text(R.string.call_end_missed))
        }
        startGroupLoop()
        Log.i(TAG, "Gruppenanruf ${signal.callId.take(8)} von ${account.take(8)} in ${groupId.take(8)}")
    }

    private fun noteOngoing(groupId: String, callId: String, keys: Collection<String>, video: Boolean) {
        if (_state.value?.callId == callId) return
        // Ein eigenes Gerät ist drin: kein „Beitreten“ hier.
        if (ownDeviceIn(callId)) return
        val now = clock()
        _ongoing.update { map ->
            val old = map[groupId]?.takeIf { it.callId == callId }
            map + (groupId to OngoingGroupCall(callId, groupId, (old?.participants.orEmpty() + keys) - me, now, video || old?.video == true))
        }
    }

    private fun forgetOngoing(groupId: String, callId: String, key: String) {
        _ongoing.update { map ->
            val old = map[groupId]?.takeIf { it.callId == callId } ?: return@update map
            val rest = old.participants - key
            if (rest.isEmpty()) map - groupId else map + (groupId to old.copy(participants = rest))
        }
    }

    // ---------------------------------------------------------------- Netzwerk

    override fun onCallSignal(peerKey: String, signal: CallSignal) {
        scope.launch { handleSignal(peerKey, signal) }
    }

    override fun onCallAudio(peerKey: String, data: ByteArray) {
        val s = _state.value ?: return
        // Gehalten: Ich telefoniere woanders – nichts abspielen.
        if (s.held) return
        val key = if (s.group) {
            if (peerKey !in audioTargets) return
            net.accountOf(peerKey)
        } else {
            if (peerKey != peerDevice) return
            s.peerKey
        }
        val device = mediaDevice
        if (device != null) device.audio(key, data) else audio?.receive(key, data)
    }

    override fun onCallVideo(peerKey: String, data: ByteArray) {
        val s = _state.value ?: return
        if (s.held) return
        val key = if (s.group) {
            if (!s.video || peerKey !in audioTargets) return
            net.accountOf(peerKey)
        } else {
            if (peerKey != peerDevice) return
            s.peerKey
        }
        val device = mediaDevice
        if (device != null) device.video(key, data) else receivers[key]?.receive(data)
    }

    /**
     * Verbindung zur Gegenseite neu da oder weg (abgerissen bzw. hängt). Bei einem Netzwechsel baut die
     * Engine sofort einen neuen Weg auf; so lange zeigt der Anruf „Verbindung wird wiederhergestellt“.
     */
    override fun onPeerLinkChanged(peerKey: String, connected: Boolean) {
        scope.launch {
            if (isOwnDevice(peerKey)) onOwnLinkChanged(peerKey)
            val s = _state.value ?: return@launch
            if (s.phase == CallPhase.ENDED) return@launch
            if (s.group) {
                onGroupLinkChanged(s, peerKey)
                return@launch
            }
            if (s.outgoing && peerDevice == null) {
                onOfferLinkChanged(s, peerKey)
                return@launch
            }
            if (peerDevice != peerKey) return@launch
            // Meldungen können sich überholen: Es zählt, wie es jetzt ist.
            if (net.isOnline(peerKey)) {
                if (reconnectJob != null) Log.i(TAG, "Anruf wieder verbunden über ${net.transportTo(peerKey)?.name}")
                reconnectJob?.cancel()
                reconnectJob = null
                stopReconnectTone()
                _state.update {
                    it?.copy(
                        phase = if (it.phase == CallPhase.RECONNECTING) CallPhase.CONNECTED else it.phase,
                        transport = net.transportTo(peerKey),
                    )
                }
                if (connected) resync()
                return@launch
            }
            if (s.phase == CallPhase.CONNECTED) _state.update { it?.copy(phase = CallPhase.RECONNECTING) }
            // Die Frist läuft ab dem ersten Abriss; weitere Meldungen verlängern sie nicht.
            if (reconnectJob?.isActive == true) return@launch
            Log.i(TAG, "Verbindung zum Anruf weg – suche neuen Weg")
            reconnectJob = launch {
                // Kurze Aussetzer ohne Piepen; danach hört man am Ohr, dass noch versucht wird.
                delay(RECONNECT_TONE_AFTER_MS)
                startReconnectTone()
                delay(RECONNECT_GRACE_MS - RECONNECT_TONE_AFTER_MS)
                if (!net.isOnline(peerKey)) {
                    val connectedBefore = _state.value?.connectedAt != null
                    finish(if (connectedBefore) CallStatus.COMPLETED else CallStatus.FAILED, text(R.string.call_end_connection_lost))
                }
            }
        }
    }

    /**
     * Ausgehend, bevor jemand angenommen hat: Ein Gerät des angerufenen Kontos ist (wieder) verbunden – es klingelt dort
     * (auch geweckte), bzw. Signale, die mit der alten Verbindung verloren gingen, kommen nach. Sind alle angeklingelten
     * Geräte weg, endet der Anruf nach der Frist.
     */
    private fun onOfferLinkChanged(s: CallState, device: String) {
        if (net.isOnline(device)) {
            if (device in offered) {
                val signal = if (s.phase == CallPhase.CALLING) {
                    CallSignal(s.callId, CallSignal.OFFER, video = s.video, upgrade = true)
                } else {
                    CallSignal(s.callId, CallSignal.RESUME, CallSignal.STATE_WAITING, video = s.video, upgrade = true)
                }
                sendSignal(device, signal)
            } else if (s.net != null) {
                // Netz-Anruf: Die Verbindung zur Bridge steht (endlich) – jetzt das OFFER.
                if (device == s.net.bridgeKey) offerTo(s.callId, device)
            } else if (net.accountOf(device) == s.peerKey && (device == s.peerKey || supportsDeviceCalls(device))) {
                offerTo(s.callId, device)
            }
            if (offered.any { net.isOnline(it) }) {
                reconnectJob?.cancel()
                reconnectJob = null
            }
            return
        }
        if (device !in offered || offered.any { net.isOnline(it) } || reconnectJob?.isActive == true) return
        Log.i(TAG, "Verbindung zu den angerufenen Geräten weg – suche neuen Weg")
        reconnectJob = scope.launch {
            delay(RECONNECT_GRACE_MS)
            if (peerDevice == null && offered.none { net.isOnline(it) }) finish(CallStatus.FAILED, text(R.string.call_end_connection_lost))
        }
    }

    /** Gruppenanruf: Verbindung zu einem Gerät eines Teilnehmers weg bzw. (wieder) da. */
    private fun onGroupLinkChanged(s: CallState, device: String) {
        val r = roster ?: return
        val account = net.accountOf(device)
        if (account !in r.keys) return
        val inCall = groupDevices[account].orEmpty()
        // Ein anderes Gerät dieses Kontos ist im Anruf – das hier spielt keine Rolle.
        if (inCall.isNotEmpty() && device !in inCall) return
        if (!net.isOnline(device)) {
            if (inCall.none { net.isOnline(it) }) r.linkLost(account)
            publishGroup()
            return
        }
        val before = r.state(account)
        r.linkBack(account)
        // Neue Verbindung: Signale nachholen, die mit der alten verloren gingen.
        when {
            inGroupCall(s) && (before == PeerState.JOINED || before == PeerState.RECONNECTING || before == PeerState.CONNECTING) ->
                sendPresent(device, s)
            before == PeerState.INVITED || before == PeerState.RINGING -> invitesSent -= device
        }
        publishGroup()
        sendInvites()
    }

    /**
     * Neue Verbindung während eines Anrufs (Netzwechsel, Umstieg auf den Mesh-Node): Signale, die mit der
     * alten verloren gingen, nachholen. Hat die Gegenseite den Anruf nicht mehr, legt sie per END auf.
     */
    private fun resync() {
        val s = _state.value ?: return
        val device = peerDevice ?: return
        if (s.phase == CallPhase.ENDED) return
        val state = if (s.connectedAt != null) CallSignal.STATE_CONNECTED else CallSignal.STATE_WAITING
        sendSignal(device, CallSignal(s.callId, CallSignal.RESUME, state, video = s.video, upgrade = true))
        // Gehalten: gleich nach dem RESUME (das bei der Gegenseite „gehalten“ zurücksetzt).
        if (s.held && s.connectedAt != null && s.net == null) sendSignal(device, CallSignal(s.callId, CallSignal.HOLD))
        // Meine Anfrage, zu Video zu wechseln, kann mit der alten Verbindung verloren gegangen sein (doppelt schadet nicht).
        if (!s.video && s.videoRequest == VideoRequest.SENT) sendSignal(device, CallSignal(s.callId, CallSignal.VIDEO_REQUEST))
        if (s.connectedAt != null) {
            // Kamera-Stand neu melden und gleich ein Schlüsselbild – was unterwegs war, ist verloren.
            cameraAnnounced = null
            videoSender?.onNewPath()
            mediaDevice?.keyframe()
            updateVideo()
        }
    }

    private fun onResume(device: String, signal: CallSignal) {
        val s = _state.value
        // Ein anderes Gerät des Kontos hat längst angenommen.
        if (s != null && s.callId == signal.callId && s.outgoing && peerDevice != null && device != peerDevice && s.phase != CallPhase.ENDED) {
            sendSignal(device, CallSignal(signal.callId, CallSignal.END, CallSignal.REASON_ELSEWHERE))
            return
        }
        if (s == null || s.callId != signal.callId || !fromPeer(device) || s.phase == CallPhase.ENDED) {
            replyEnded(device, signal.callId)
            return
        }
        val remoteConnected = signal.reason == CallSignal.STATE_CONNECTED
        // Hält die Gegenseite noch, schickt sie gleich danach HOLD – ein UNHOLD kann mit der alten Verbindung verloren sein.
        if (s.remoteHeld) _state.update { it?.copy(remoteHeld = false) }
        when {
            // Das ACCEPT der Gegenseite ging verloren – sie hat längst angenommen.
            s.outgoing && s.connectedAt == null && remoteConnected -> {
                if (peerDevice == null) answeredBy(device, s)
                onAccepted(s, signal.video, signal.upgrade)
            }
            s.outgoing && s.phase == CallPhase.CALLING -> {
                _state.update { it?.copy(phase = CallPhase.RINGING) }
                startRingback()
            }
            // Unser ACCEPT ging verloren: noch einmal.
            !s.outgoing && s.connectedAt != null && !remoteConnected ->
                sendSignal(device, CallSignal(s.callId, CallSignal.ACCEPT, video = s.video, upgrade = true))
            s.connectedAt != null -> requestKeyframe()
        }
    }

    /** Zu diesem Anruf kam noch etwas, obwohl er hier vorbei ist: Gegenseite soll auch auflegen. */
    private fun replyEnded(device: String, callId: String) {
        Log.i(TAG, "Anruf ${callId.take(8)} ist hier schon beendet – Gegenseite legt auch auf")
        val declined = ended[callId] == CallStatus.DECLINED
        val reply = if (declined) CallSignal(callId, CallSignal.REJECT, CallSignal.REASON_DECLINED) else CallSignal(callId, CallSignal.END)
        sendSignal(device, reply)
    }

    private fun startReconnectTone() {
        if (_state.value?.phase != CallPhase.RECONNECTING || _state.value?.held == true || reconnectTone?.isActive == true || mediaDevice != null) return
        reconnectTone = scope.launch {
            while (_state.value?.phase == CallPhase.RECONNECTING) {
                platform.reconnectBeep()
                delay(RECONNECT_TONE_INTERVAL_MS)
            }
        }
    }

    private fun stopReconnectTone() {
        reconnectTone?.cancel()
        reconnectTone = null
    }

    private suspend fun handleSignal(peerKey: String, signal: CallSignal) {
        if (signal.type == CallSignal.DEVICE_STATE) {
            onDeviceState(peerKey, signal)
            return
        }
        if (signal.groupId != null || signal.type in GROUP_TYPES) {
            handleGroupSignal(peerKey, signal)
            return
        }
        val s = _state.value
        when (signal.type) {
            CallSignal.OFFER -> onOffer(peerKey, signal, s)
            CallSignal.RINGING -> if (s != null && s.callId == signal.callId && s.phase == CallPhase.CALLING && fromPeer(peerKey)) {
                _state.update { it?.copy(phase = CallPhase.RINGING) }
                startRingback()
            }
            CallSignal.ACCEPT -> if (s != null && s.callId == signal.callId && s.outgoing) {
                when {
                    // Angenommen, als hier schon aufgelegt war: Die Gegenseite soll nicht allein weitertelefonieren.
                    s.phase == CallPhase.ENDED -> if (s.connectedAt == null || peerKey != peerDevice) replyEnded(peerKey, signal.callId)
                    // Mehrgeräte: Ein anderes Gerät des Kontos war schneller.
                    peerDevice != null && peerKey != peerDevice ->
                        sendSignal(peerKey, CallSignal(signal.callId, CallSignal.END, CallSignal.REASON_ELSEWHERE))
                    s.connectedAt != null -> Unit
                    peerDevice == null && peerKey !in offered -> Unit
                    else -> {
                        if (peerDevice == null) answeredBy(peerKey, s)
                        onAccepted(s, signal.video, signal.upgrade)
                    }
                }
            }
            CallSignal.REJECT -> if (s != null && s.callId == signal.callId && fromPeer(peerKey)) {
                // Netz-Anruf: Die Bridge (bzw. das Gateway) sagt, warum es nicht ging – fehlgeschlagen, nicht verfügbar …
                netEnd(s, signal)?.let { return finish(it.status, it.reason, elsewhere = it.elsewhere) }
                val busy = signal.reason == CallSignal.REASON_BUSY
                // Mehrgeräte: Ablehnen auf einem Gerät beendet den Anruf überall; besetzt ist dann das ganze Konto.
                if (s.outgoing && peerDevice == null) endOffers(peerKey, if (busy) CallSignal.REASON_BUSY else CallSignal.REASON_DECLINED_ELSEWHERE)
                finish(CallStatus.DECLINED, text(if (busy) R.string.call_end_busy else R.string.call_end_declined))
            }
            CallSignal.END -> if (s != null && s.callId == signal.callId && fromPeer(peerKey)) onEnd(peerKey, signal, s)
            CallSignal.VIDEO_ON -> if (s != null && s.callId == signal.callId && s.video && fromPeer(peerKey)) {
                _state.update { it?.copy(remoteCameraOn = true, remotePaused = false) }
            }
            CallSignal.VIDEO_OFF -> if (s != null && s.callId == signal.callId && s.video && fromPeer(peerKey)) {
                receivers[s.peerKey]?.remoteStopped()
                _state.update { it?.copy(remoteCameraOn = false, remotePaused = signal.reason == CallSignal.REASON_PAUSED) }
            }
            CallSignal.KEYFRAME -> if (s != null && s.callId == signal.callId && fromPeer(peerKey)) requestKeyframe()
            CallSignal.VIDEO_SLOW -> if (s != null && s.callId == signal.callId && fromPeer(peerKey)) {
                val device = mediaDevice
                if (device != null) device.slow() else videoSender?.onRemoteSlow()
            }
            CallSignal.RESUME -> onResume(peerKey, signal)
            CallSignal.VIDEO_REQUEST, CallSignal.VIDEO_ACCEPT, CallSignal.VIDEO_DECLINE ->
                if (s != null && s.callId == signal.callId && s.phase != CallPhase.ENDED && fromPeer(peerKey)) onVideoSwitch(peerKey, signal, s)
            CallSignal.HOLD, CallSignal.UNHOLD -> if (s != null && s.callId == signal.callId && s.phase != CallPhase.ENDED && fromPeer(peerKey)) {
                _state.update { it?.copy(remoteHeld = signal.type == CallSignal.HOLD) }
            }
        }
    }

    /** Eingehender 1:1-Anruf von Gerät [device]. */
    private suspend fun onOffer(device: String, signal: CallSignal, s: CallState?) {
        val bridge = net.isBridge(device)
        // Von einer Bridge kommt ein Anruf nur mit Bezug auf einen Netz-Chat (sonst wäre es ein „Anruf der Bridge“) …
        if (bridge && signal.net == null) {
            Log.w(TAG, "OFFER der Bridge ${device.take(8)} ohne Netz-Chat – abgelehnt")
            net.sendCallSignal(device, CallSignal(signal.callId, CallSignal.REJECT, CallSignal.REASON_DECLINED))
            return
        }
        // … und einen Netz-Anruf gibt es nur von einer gekoppelten Bridge. „Besetzt“ statt „abgelehnt“: Wäre es doch eine
        // Bridge (Liste noch nicht geladen), lehnte „abgelehnt“ den Anruf im ganzen Netz ab – „besetzt“ nimmt nur dieses Gerät raus.
        if (!bridge && signal.net != null) {
            Log.w(TAG, "Netz-Anruf von ${device.take(8)}, das keine gekoppelte Bridge ist – abgelehnt")
            net.sendCallSignal(device, CallSignal(signal.callId, CallSignal.REJECT, CallSignal.REASON_BUSY, net = signal.net))
            return
        }
        // Blockiert: still übergehen – wie bei WhatsApp klingelt es beim Anrufer weiter, ohne dass er erfährt, ob wir erreichbar
        // sind oder gerade telefonieren (vor „besetzt“). Kein Eintrag in der Anrufliste.
        if (!bridge && dir.getContact(accountFor(device))?.blocked == true) return
        // Nach einer Unterbrechung erneut angeboten, hier aber schon vorbei (z. B. abgelehnt).
        if (signal.callId in ended || (s != null && s.callId == signal.callId && s.phase == CallPhase.ENDED)) {
            replyEnded(device, signal.callId)
            return
        }
        if (s != null) {
            // Dasselbe Angebot noch einmal (neue Verbindung, Bridge schickt es nach): nichts zu tun.
            if (s.callId != signal.callId) {
                if (bridge) {
                    // Netz-Anruf, während hier telefoniert wird: nur dieses Gerät ist besetzt – am Handy klingelt es weiter, als
                    // verpasst meldet ihn die Bridge selbst (kein eigener Eintrag, kein Einzelchat mit der Bridge).
                    net.sendCallSignal(device, CallSignal(signal.callId, CallSignal.REJECT, CallSignal.REASON_BUSY, net = netReply(signal)))
                } else {
                    sendSignal(device, CallSignal(signal.callId, CallSignal.REJECT, CallSignal.REASON_BUSY))
                    // Der Anruf zählt trotzdem als verpasst.
                    logMissed(accountFor(device), signal.callId, signal.video)
                }
            }
            return
        }
        // Mehrgeräte: Ein anderes eigenes Gerät hat diesen Anruf schon angenommen – hier nicht mehr klingeln.
        if (ownDeviceIn(signal.callId)) return
        if (bridge) {
            onNetOffer(device, signal)
            return
        }
        val account = accountFor(device)
        // Telefoniert ein anderes eigenes Gerät, ist das ganze Konto besetzt.
        if (accountBusy(signal.callId)) {
            sendSignal(device, CallSignal(signal.callId, CallSignal.REJECT, CallSignal.REASON_BUSY))
            logMissed(account, signal.callId, signal.video)
            return
        }
        val contact = dir.getContact(account)
        // Datenschutz → „Unbekannte Anrufer stummschalten": kein Klingeln, nur ein Eintrag in der Anrufliste.
        if (dir.silenceUnknownCallers() && contact?.saved != true) {
            sendSignal(device, CallSignal(signal.callId, CallSignal.REJECT, CallSignal.REASON_DECLINED))
            logMissed(account, signal.callId, signal.video)
            return
        }
        val name = contact?.displayName() ?: dir.displayName(account)
        if (_state.value != null || ownDeviceIn(signal.callId)) return
        startedAt = clock()
        resetSequences()
        mediaDevice = null
        peerDevice = device
        offered.clear()
        waking.clear()
        if (signal.video) newVideo(account, signal.callId)
        _state.value = CallState(
            callId = signal.callId,
            peerKey = account,
            name = name,
            avatarPath = contact?.avatarPath,
            outgoing = false,
            phase = CallPhase.INCOMING,
            transport = net.transportTo(device),
            video = signal.video,
            cameraOn = signal.video,
            remoteCameraOn = signal.video,
            peerUpgrade = signal.upgrade,
        )
        sendSignal(device, CallSignal(signal.callId, CallSignal.RINGING))
        platform.showIncomingCall(signal.callId, name, contact?.avatarPath, signal.video)
        timeoutJob = scope.launch {
            delay(RING_TIMEOUT_MS + 2000)
            if (_state.value?.phase == CallPhase.INCOMING) finish(CallStatus.MISSED, text(R.string.call_end_missed))
        }
    }

    /** Bezug für eine Antwort auf das Angebot [signal] der Bridge: derselbe Netz-Chat (fürs Routing im Gateway). */
    private fun netReply(signal: CallSignal): NetCallRef? = signal.net?.let { NetCallRef(chatId = it.chatId, callId = it.callId) }

    /**
     * Eingehender Anruf aus einem Netz (WhatsApp …, Stufe 3): Die Bridge [device] ruft im Namen eines Kontakts an
     * ([CallSignal.net]). Es klingelt wie bei WhatsApp immer – kein Blockieren und kein „Unbekannte stummschalten“ über
     * MeshUp-Kontakte (die gibt es für das Gegenüber nicht). Wer, steht im Netz-Chat; fehlt der noch, im Angebot selbst.
     * Ohne call.v2 der Bridge (und für Gruppenanrufe) klingelt es hier nicht: „besetzt“ nimmt nur dieses Gerät heraus.
     */
    private suspend fun onNetOffer(device: String, signal: CallSignal) {
        val ref = signal.net ?: return
        val busy = CallSignal(signal.callId, CallSignal.REJECT, CallSignal.REASON_BUSY, net = netReply(signal))
        if (!net.supportsCallMedia(device) || ref.group || ref.chatId.isEmpty() || accountBusy(signal.callId)) {
            net.sendCallSignal(device, busy)
            return
        }
        val chat = dir.netChat(device, ref.chatId)
        val conv = chat?.conversation
        if (conv?.netKind != null && conv.netKind != Networks.KIND_DM) {
            net.sendCallSignal(device, busy)
            return
        }
        val network = conv?.network ?: ref.network
        val label = dir.networkName(network)
        val conversationId = conv?.id ?: NetIds.chat(device, ref.chatId)
        val peer = conv?.peerKey ?: ref.sender?.let { NetIds.ghost(device, network ?: "net", it) } ?: conversationId
        val name = chat?.name ?: ref.name?.takeIf { it.isNotBlank() } ?: label
        // Während der Abfragen kann ein anderer Anruf begonnen haben – oder dasselbe Angebot kam doppelt und klingelt schon.
        val current = _state.value
        if (current != null || ownDeviceIn(signal.callId)) {
            if (current != null && current.callId != signal.callId) net.sendCallSignal(device, busy)
            return
        }
        startedAt = clock()
        resetSequences()
        mediaDevice = null
        peerDevice = device
        offered.clear()
        waking.clear()
        // Videoanruf aus dem Netz (Stufe 4): wie ein MeshUp-Videoanruf, das Bild kommt über die Bridge.
        if (signal.video) newVideo(peer, signal.callId)
        _state.value = CallState(
            callId = signal.callId,
            peerKey = peer,
            name = name,
            avatarPath = chat?.avatarPath,
            outgoing = false,
            phase = CallPhase.INCOMING,
            transport = net.transportTo(device),
            video = signal.video,
            cameraOn = signal.video,
            remoteCameraOn = signal.video,
            chatId = conversationId,
            net = NetCallInfo(device, ref.chatId, network, label, ref.login ?: conv?.netLogin, video = NetCalls.videoCallable(conv, true)),
            peerUpgrade = signal.upgrade,
        )
        sendSignal(device, CallSignal(signal.callId, CallSignal.RINGING))
        val ringText = text(if (signal.video) R.string.net_call_incoming_video else R.string.net_call_incoming, label)
        platform.showIncomingCall(signal.callId, name, chat?.avatarPath, video = signal.video, text = ringText)
        timeoutJob = scope.launch {
            delay(RING_TIMEOUT_MS + 2000)
            if (_state.value?.phase == CallPhase.INCOMING) finish(CallStatus.MISSED, text(R.string.call_end_missed))
        }
        Log.i(TAG, "Anruf ${signal.callId.take(8)} aus $network über die Bridge ${device.take(8)}")
    }

    /** END im 1:1-Anruf von [device]. */
    private fun onEnd(device: String, signal: CallSignal, s: CallState) {
        netEnd(s, signal)?.let { return finish(it.status, it.reason, elsewhere = it.elsewhere) }
        if (s.outgoing && peerDevice == null && offered.size > 1) {
            // Mehrgeräte: Ein angeklingeltes Gerät ist raus (etwa dort schon vorbei) – auf den anderen klingelt es weiter.
            offered -= device
            refreshCallPeers()
            return
        }
        if (!s.outgoing) {
            when (signal.reason) {
                CallSignal.REASON_ELSEWHERE -> return finishElsewhere(s)
                CallSignal.REASON_DECLINED_ELSEWHERE -> return finish(CallStatus.DECLINED, text(R.string.call_end_declined_elsewhere))
                CallSignal.REASON_BUSY -> return finish(CallStatus.MISSED, text(R.string.call_end_busy_elsewhere))
            }
        }
        val status = if (s.connectedAt != null) CallStatus.COMPLETED else CallStatus.MISSED
        finish(status, text(R.string.call_ended))
    }

    /** Ende eines Netz-Anrufs mit einem Grund aus dem Netz: Stand und Text für die Anrufansicht. */
    private class NetEnd(val status: Int, val reason: String, val elsewhere: Boolean = false)

    /**
     * REJECT bzw. END der Bridge in einem Netz-Anruf mit einem Grund, den es nur dort gibt (fehlgeschlagen, nicht verfügbar,
     * keine Antwort, am Handy angenommen bzw. abgelehnt); null = wie bei jedem Anruf (abgelehnt, besetzt, aufgelegt, auf
     * einem anderen MeshUp-Gerät angenommen).
     */
    private fun netEnd(s: CallState, signal: CallSignal): NetEnd? {
        val info = s.net ?: return null
        val onPhone = signal.type == CallSignal.END && !s.outgoing && signal.net?.where == NetCallRef.WHERE_PHONE
        return when (signal.reason) {
            CallSignal.REASON_NET_FAILED -> NetEnd(CallStatus.FAILED, netFailedText(info.label, signal.net?.error))
            CallSignal.REASON_NET_UNAVAILABLE -> NetEnd(CallStatus.FAILED, text(R.string.net_call_unavailable, info.label))
            CallSignal.REASON_NO_ANSWER -> NetEnd(CallStatus.MISSED, text(R.string.call_end_no_answer))
            CallSignal.REASON_ELSEWHERE -> if (onPhone) NetEnd(CallStatus.COMPLETED, text(R.string.net_call_end_answered_on_phone), elsewhere = true) else null
            CallSignal.REASON_DECLINED_ELSEWHERE -> if (onPhone) NetEnd(CallStatus.DECLINED, text(R.string.net_call_end_declined_on_phone)) else null
            else -> null
        }
    }

    /** „WhatsApp-Anruf fehlgeschlagen (Privatsphäre-Einstellung)“ – unbekannte Einzelheiten (etwa „server:403“) wörtlich. */
    private fun netFailedText(label: String, error: String?): String {
        val detail = when (error) {
            null, "", NetCallRef.ERROR_FAILED -> null
            NetCallRef.ERROR_PRIVACY -> text(R.string.net_call_error_privacy)
            NetCallRef.ERROR_NOT_ON_NETWORK -> text(R.string.net_call_error_not_on_network, label)
            NetCallRef.ERROR_UNSUPPORTED -> text(R.string.net_call_error_unsupported)
            NetCallRef.ERROR_MEDIA -> text(R.string.net_call_error_media)
            NetCallRef.ERROR_BUSY_HERE -> text(R.string.net_call_error_busy_here)
            NetCallRef.ERROR_RATE_LIMITED -> text(R.string.net_call_error_rate_limited)
            NetCallRef.ERROR_TIMEOUT -> text(R.string.net_call_error_timeout)
            else -> error.take(MAX_ERROR_DETAIL)
        }
        return if (detail == null) text(R.string.net_call_failed, label) else text(R.string.net_call_failed_detail, label, detail)
    }

    private fun requestKeyframe() {
        val device = mediaDevice
        if (device != null) device.keyframe() else videoSender?.requestKeyframe()
    }

    /** Angenommen; [upgrade] = die Gegenseite versteht den Wechsel zu Video. */
    private fun onAccepted(s: CallState, remoteVideo: Boolean, upgrade: Boolean) {
        stopRingback()
        if (upgrade) _state.update { it?.copy(peerUpgrade = true) }
        if (s.video && !remoteVideo) {
            // Ältere Version ohne Video bzw. im Netz nur mit Ton angenommen (die Bridge schickt ACCEPT ohne video): als
            // Sprachanruf weiter.
            releaseVideo()
            _state.update { it?.copy(video = false, cameraOn = false) }
            platform.toast(if (s.net != null) R.string.net_video_accepted_voice else R.string.video_peer_unsupported)
        } else if (s.video) {
            _state.update { it?.copy(remoteCameraOn = true) }
        }
        connect()
    }

    // ---------------------------------------------------------------- Ablauf

    private suspend fun fillContact(account: String) {
        val contact = dir.getContact(account)
        val name = contact?.displayName() ?: dir.displayName(account)
        _state.update { it?.copy(name = name, avatarPath = contact?.avatarPath) }
    }

    private fun connect() {
        timeoutJob?.cancel()
        val s = _state.value ?: return
        val device = peerDevice ?: s.peerKey
        audioTargets = setOf(device)
        audioAccounts = setOf(s.peerKey)
        startMedia()
        _state.update { it?.copy(phase = CallPhase.CONNECTED, connectedAt = clock()) }
        updateProximity()
        if (s.held) announceHold(true)
        Log.i(TAG, "Anruf verbunden über ${net.transportTo(device)?.name}" + (if (s.video) " (Video)" else "") + (mediaDevice?.let { " auf ${it.name}" } ?: ""))
    }

    /** Ton starten – auf dem Handy; läuft er auf einem Computer, schickt der seine Pakete selbst. */
    private fun startMedia() {
        if (mediaDevice == null) startLocalAudio()
    }

    private fun startLocalAudio() {
        // Gehalten gehört das Mikrofon dem anderen Gespräch; es geht mit dem Fortsetzen weiter.
        if (audio != null || _state.value?.held == true) return
        val callAudio = platform.newAudio { packet -> sendAudio(packet) } ?: return
        audio = callAudio
        callAudio.muted = _state.value?.muted == true
        callAudio.start()
        speakingJob?.cancel()
        speakingJob = scope.launch { callAudio.speaking.collect { _speaking.value = it } }
    }

    /**
     * Die Mikrofon-Berechtigung kam erst, als das Gespräch schon lief (das Gegenüber nahm ab, während der Dialog noch
     * stand): Die Aufnahme, die ohne Berechtigung gleich endete, beginnt jetzt.
     */
    fun onMicrophoneGranted() {
        val s = _state.value ?: return
        if (s.phase == CallPhase.ENDED) return
        audio?.ensureCapture()
    }

    private fun stopLocalAudio() {
        speakingJob?.cancel()
        speakingJob = null
        audio?.stop()
        audio = null
        _speaking.value = emptySet()
    }

    private fun resetSequences() {
        audioSeq.set(0)
        videoSeq.set(0)
        audioTargets = emptySet()
        audioAccounts = emptySet()
    }

    /** Ein Tonpaket an alle Teilnehmer, mit fortlaufender Nummer (Mikrofon-Thread bzw. vom Computer). */
    private fun sendAudio(packet: ByteArray) {
        if (packet.size < 2 + Adpcm.HEADER) return
        val seq = audioSeq.getAndIncrement() and 0xffff
        packet[0] = (seq shr 8).toByte()
        packet[1] = seq.toByte()
        for (device in audioTargets) net.sendCallAudio(device, packet)
    }

    /** Alle Fragmente eines Bildes mit der nächsten Bildnummer; die zählt nur weiter, wenn es rausging. */
    private fun sendVideo(device: String, fragments: List<ByteArray>): Boolean {
        val seq = videoSeq.get()
        for (f in fragments) {
            f[0] = (seq shr 24).toByte()
            f[1] = (seq shr 16).toByte()
            f[2] = (seq shr 8).toByte()
            f[3] = seq.toByte()
        }
        val sent = net.sendCallVideo(device, fragments)
        if (sent) videoSeq.set((seq + 1) and VideoPackets.U32)
        return sent
    }

    /**
     * Gruppen-Video: dasselbe Bild an alle, die drin sind – außer über Bluetooth (zu langsam). Eine
     * Bildnummer für alle; wer ein Bild nicht bekommt, sieht eine Lücke und fordert ein Schlüsselbild an.
     */
    private fun sendGroupVideo(fragments: List<ByteArray>): Boolean {
        val targets = audioTargets.filter { net.transportTo(it).let { t -> t != null && t != TransportKind.BLUETOOTH } }
        if (targets.isEmpty()) return false
        val seq = videoSeq.get()
        for (f in fragments) {
            f[0] = (seq shr 24).toByte()
            f[1] = (seq shr 16).toByte()
            f[2] = (seq shr 8).toByte()
            f[3] = seq.toByte()
        }
        var sent = false
        for (device in targets) if (net.sendCallVideo(device, fragments)) sent = true
        if (sent) videoSeq.set((seq + 1) and VideoPackets.U32)
        return sent
    }

    /** 1:1-Videoanruf: eigenes Bild an das Gerät der Gegenseite (sobald feststeht, welches) und ein Empfänger für ihr Bild. */
    private fun newVideo(account: String, callId: String) {
        releaseVideo()
        videoSender = platform.newVideoSender(
            sendFrame = { packets -> peerDevice?.let { sendVideo(it, packets) } ?: false },
            onFailure = { scope.launch { onVideoFailure(callId, sending = true) } },
            onScreenEnded = { scope.launch { onScreenEnded(callId) } },
        )
        addReceiver(account, callId) { type -> peerDevice?.let { sendSignal(it, CallSignal(callId, type)) } }
    }

    /** Gruppen-Videoanruf: eigenes Bild an alle; Empfänger entstehen je Teilnehmer in [publishGroup]. */
    private fun newGroupVideo(callId: String, groupId: String) {
        releaseVideo()
        videoSender = platform.newVideoSender(
            sendFrame = { packets -> sendGroupVideo(packets) },
            onFailure = { scope.launch { onVideoFailure(callId, sending = true) } },
            onScreenEnded = { scope.launch { onScreenEnded(callId) } },
        )
        Log.d(TAG, "Gruppen-Video für ${groupId.take(8)} bereit")
    }

    /** [callId] kommt vom Aufrufer: Beim Anlegen eines 1:1-Videoanrufs steht der Zustand noch nicht. */
    private fun addReceiver(key: String, callId: String, signal: (Int) -> Unit) {
        if (receivers.containsKey(key)) return
        val receiver = platform.newVideoReceiver(
            sendSignal = signal,
            onFailure = { scope.launch { onVideoFailure(callId, sending = false) } },
        ) ?: return
        // Lippensynchronität: Das Bild wartet so lange wie der Ton desselben Absenders (am Computer: dessen Sache).
        receiver.audioBufferMs = { audio?.bufferMs(key) ?: 0L }
        receivers[key] = receiver.also { it.setVisible(uiVisible) }
        _videoKeys.value = receivers.keys.toSet()
    }

    /**
     * Teilnehmer [key] sendet ab jetzt mit neuer Zählung (erneut beigetreten): Jitterpuffer und Bild beginnen von vorn. Der
     * Empfänger selbst bleibt – die Anrufansicht hält ihn.
     */
    private fun senderRestarted(key: String) {
        audio?.removeStream(key)
        receivers[key]?.senderRestarted()
    }

    private fun removeReceiver(key: String) {
        receivers.remove(key)?.release()
        _videoKeys.value = receivers.keys.toSet()
    }

    /** Kein Encoder (dann ohne eigenes Bild weiter) bzw. kein Decoder funktioniert. */
    private fun onVideoFailure(callId: String, sending: Boolean) {
        val s = _state.value ?: return
        if (s.callId != callId || !s.video) return
        if (sending && s.cameraOn) _state.update { it?.copy(cameraOn = false) }
        if (sending && s.screenSharing) _state.update { it?.copy(screenSharing = false) }
        platform.toast(R.string.video_unavailable)
    }

    private fun releaseVideo() {
        videoSender?.release()
        videoSender = null
        receivers.values.forEach { it.release() }
        receivers.clear()
        _videoKeys.value = emptySet()
        cameraAnnounced = null
    }

    /**
     * Eigenes Bild an den Zustand anpassen: nur verbunden, nicht über Bluetooth, und entweder mit Kamera
     * bei sichtbarem Anrufbildschirm oder beim Bildschirm teilen (dann auch, wenn man woanders ist).
     * Änderungen erfahren die anderen per VIDEO_ON/VIDEO_OFF; der Vordergrunddienst meldet Kamera bzw.
     * Bildschirmaufnahme an und ab. Läuft das Bild auf einem Computer, meldet der seine Kamera selbst
     * ([setDeviceCamera]).
     */
    private fun updateVideo() {
        val s = _state.value
        val camera = cameraInUse()
        val screen = s != null && s.screenSharing && s.phase != CallPhase.ENDED
        if ((camera != serviceCamera || screen != serviceScreen) && s != null && s.phase != CallPhase.ENDED) {
            serviceCamera = camera
            serviceScreen = screen
            platform.startService()
        }
        if (mediaDevice != null) {
            // Bild auf dem Computer: seine Kamera bzw. seinen geteilten Bildschirm (setDeviceCamera) melden, sobald verbunden –
            // auch wenn er sie schon vor dem Verbinden gemeldet hat. Sonst sähen die anderen nur das Profilbild, bis man die
            // Kamera einmal aus- und wieder einschaltet.
            if (s != null && s.video && s.phase == CallPhase.CONNECTED) {
                val on = (s.cameraOn || s.screenSharing) && !s.held
                if (cameraAnnounced != on) {
                    cameraAnnounced = on
                    val reason = if (s.held) CallSignal.REASON_PAUSED else CallSignal.REASON_CAMERA_OFF
                    sendToPeers(s, CallSignal(s.callId, if (on) CallSignal.VIDEO_ON else CallSignal.VIDEO_OFF, reason, groupId = s.groupId))
                }
            }
            return
        }
        val v = videoSender ?: return
        if (s == null) return
        val profile = when {
            !s.video -> null
            s.group -> groupProfile(audioTargets.map { net.transportTo(it) })
            else -> oneToOneProfile(s)
        }
        v.setProfile(profile)
        val connected = s.phase == CallPhase.CONNECTED
        val sending = connected && profile != null && !s.held && ((camera && uiVisible) || (s.screenSharing && v.screenActive))
        v.setSending(sending)
        // Vorschau, solange ich frage, ob wir zu Video wechseln: Im Sprachanruf meldet niemand eine Kamera.
        if (connected && s.video && cameraAnnounced != sending) {
            cameraAnnounced = sending
            val reason = if ((s.cameraOn && hasCameraPermission()) || s.screenSharing) CallSignal.REASON_PAUSED else CallSignal.REASON_CAMERA_OFF
            sendToPeers(s, CallSignal(s.callId, if (sending) CallSignal.VIDEO_ON else CallSignal.VIDEO_OFF, reason, groupId = s.groupId))
        }
    }

    // ---------------------------------------------------------------- Bildschirm teilen

    /** Läuft gerade eine Bildschirmaufnahme bzw. soll eine starten? (Vordergrunddienst-Typ mediaProjection.) */
    fun screenCaptureWanted(): Boolean = screenGrant != null || (mediaDevice == null && _state.value?.screenSharing == true)

    /**
     * Einwilligung zum Bildschirm teilen liegt vor ([resultCode]/[data] aus dem System-Dialog). Ab Android 14
     * muss der Vordergrunddienst schon mit dem Typ mediaProjection laufen, bevor die Aufnahme beginnt – deshalb
     * erst den Dienst neu melden; der ruft dann [onScreenServiceReady].
     */
    fun startScreenShare(resultCode: Int, data: Intent) {
        val s = _state.value ?: return
        if (!s.video || mediaDevice != null || s.phase == CallPhase.ENDED) return
        screenGrant = resultCode to data
        platform.startService()
    }

    /** Vom Vordergrunddienst, sobald er mit dem Typ mediaProjection läuft. */
    fun onScreenServiceReady() {
        val (code, data) = screenGrant ?: return
        screenGrant = null
        val sender = videoSender
        val s = _state.value
        if (sender == null || s == null || s.phase == CallPhase.ENDED) return
        if (!platform.startScreen(sender, code, data)) {
            platform.toast(R.string.video_screen_failed)
            return
        }
        // Gegenseite neu einstellen: anderes Bild, andere Größe.
        cameraAnnounced = null
        _state.update { it?.copy(screenSharing = true) }
        scope.launch {
            // Der Sender schaltet im eigenen Thread um; danach senden (und VIDEO_ON) erlauben.
            delay(SCREEN_SWITCH_MS)
            updateVideo()
        }
    }

    /** Zurück zur Kamera. */
    fun stopScreenShare() {
        screenGrant = null
        if (_state.value?.screenSharing != true) return
        videoSender?.stopScreen()
        cameraAnnounced = null
        _state.update { it?.copy(screenSharing = false) }
    }

    /** Das System hat die Bildschirmaufnahme beendet (Statusleiste, Einwilligung entzogen). */
    private fun onScreenEnded(callId: String) {
        if (_state.value?.callId != callId) return
        cameraAnnounced = null
        _state.update { it?.copy(screenSharing = false) }
    }

    private fun hasCameraPermission() = platform.hasPermission(Manifest.permission.CAMERA)

    private fun startRouting() {
        // Läuft der Ton auf einem Computer, bleibt das Handy still.
        if (mediaDevice != null) return
        // Videoanrufe wie bei WhatsApp über den Lautsprecher, außer ein Headset ist verbunden.
        val video = _state.value?.video == true
        platform.startRouting(if (video && !platform.headsetConnected()) AudioRoute.SPEAKER else null)
        routeJob?.cancel()
        routeJob = scope.launch {
            combine(platform.route, platform.routes) { route, routes -> route to routes }.collect { (route, routes) ->
                _state.update { it?.copy(route = route, routes = routes) }
                updateProximity()
            }
        }
    }

    /** Bildschirm am Ohr ausschalten — nur wenn der Ton aus der Hörmuschel kommt, nie bei Video. */
    private fun updateProximity() {
        val s = _state.value
        val active = s != null && s.phase in setOf(CallPhase.CALLING, CallPhase.RINGING, CallPhase.CONNECTED, CallPhase.RECONNECTING)
        // Auch nicht, solange ich frage, ob wir zu Video wechseln (meine Vorschau ist zu sehen).
        val video = s != null && (s.video || s.videoRequest == VideoRequest.SENT)
        platform.proximityLock(active && mediaDevice == null && !video && !s.held && s.route == AudioRoute.EARPIECE)
    }

    private fun startRingback() {
        if (ringbackOn || mediaDevice != null || _state.value?.held == true) return
        ringbackOn = true
        platform.ringback(true)
    }

    private fun stopRingback() {
        if (!ringbackOn) return
        ringbackOn = false
        platform.ringback(false)
    }

    /** Ein anderes eigenes Gerät hat angenommen bzw. ist beigetreten – hier ohne „verpasst“ zu Ende. */
    private fun finishElsewhere(s: CallState) {
        finish(CallStatus.COMPLETED, text(if (s.group) R.string.call_end_joined_elsewhere else R.string.call_end_answered_elsewhere), elsewhere = true)
    }

    /**
     * Anruf [callId], der hier schon als verpasst bzw. abgelehnt endete, läuft doch noch mit mir: Ich bin einem Gruppenanruf
     * über „Gruppenanruf läuft · Beitreten“ nachträglich beigetreten – hier, am Computer über dieses Handy oder auf einem
     * anderen eigenen Gerät ([elsewhere]). Dann ist er nicht mehr verpasst: „Verpasster Gruppenanruf“ weg, Anrufliste und
     * Chat zeigen ihn gleich als geführt; die Dauer kommt mit dem Ende (hier [finish], sonst vom anderen Gerät per shareCall).
     */
    private suspend fun joinedLater(callId: String, elsewhere: Boolean) {
        val local = dir.getCall(callId)?.takeIf { !it.outgoing && (it.status == CallStatus.MISSED || it.status == CallStatus.DECLINED) } ?: return
        if (callId in ended) ended[callId] = CallStatus.COMPLETED
        dir.logCall(local.copy(status = CallStatus.COMPLETED, durationSec = 0))
        if (local.status == CallStatus.MISSED) platform.cancelMissedCall(local.groupId ?: local.peerKey)
        Log.i(TAG, "Anruf ${callId.take(8)} doch noch beigetreten" + (if (elsewhere) " (anderes eigenes Gerät)" else "") + " – nicht mehr verpasst")
    }

    /**
     * Anruf zu Ende: aufräumen, in die Anrufliste und – wo er hier geführt wurde – den anderen eigenen Geräten melden.
     * [elsewhere] = ein anderes eigenes Gerät hat ihn übernommen: Dauer 0, kein „verpasst“; die Dauer kommt von dort.
     */
    /**
     * Anruf beenden. Die Anrufansicht zeigt den Grund noch [closeAfterMs] lang (legt die Gegenseite auf, sieht man so, warum
     * es endete), dann schließt sie.
     */
    private fun finish(status: Int, reason: String, elsewhere: Boolean = false, closeAfterMs: Long = ENDED_SHOWN_MS) {
        val s = _state.value ?: return
        if (s.phase == CallPhase.ENDED) return
        timeoutJob?.cancel()
        reconnectJob?.cancel()
        reconnectJob = null
        stopReconnectTone()
        routeJob?.cancel()
        groupJob?.cancel()
        groupJob = null
        stopRingback()
        offered.clear()
        waking.clear()
        stopLocalAudio()
        releaseVideo()
        mediaDevice = null
        audioTargets = emptySet()
        audioAccounts = emptySet()
        serviceCamera = false
        serviceScreen = false
        screenGrant = null
        cameras.clear()
        videoRequestJob?.cancel()
        videoRequestJob = null
        videoNoticeJob?.cancel()
        videoNoticeJob = null
        videoAsked = false
        videoExpired = false
        videoAccepted = false
        upgraders.clear()
        heldPeers.clear()
        platform.stopRouting()
        platform.proximityLock(false)
        platform.cancelIncomingCall()
        platform.stopService()
        if (s.group && s.phase != CallPhase.INCOMING) leftGroupCalls[s.callId] = true
        roster = null
        groupDevices.clear()
        invitedDevices.clear()
        names.clear()

        val duration = if (elsewhere) 0 else s.connectedAt?.let { ((clock() - it) / 1000).toInt() } ?: 0
        val finalStatus = if (elsewhere || s.connectedAt != null) CallStatus.COMPLETED else status
        ended[s.callId] = finalStatus
        s.net?.let { endedNet[s.callId] = it }
        Log.i(TAG, "Anruf ${s.callId.take(8)} beendet: $reason" + if (elsewhere) " (anderes eigenes Gerät)" else "")
        val started = startedAt
        // Netz-Anrufe trägt nur die Bridge in Anrufliste und Chat ein (NetEvent call mit „here“) und meldet dort auch verpasste –
        // hier weder Eintrag noch Abgleich noch Benachrichtigung. Ohne MeshUp-Schlüssel gäbe es auch keinen Einzelchat dafür.
        if (s.net == null && (s.group || NetIds.isKey(s.peerKey))) scope.launch {
            // Eingetragen wird, was mehr sagt (OwnCalls.logged): Ein Gruppenanruf, in dem ich schon war, wird durch erneutes,
            // unbeantwortetes Klingeln nicht „verpasst“ – und meldet sich dann auch nicht so.
            val call = dir.logCall(CallEntity(s.callId, s.peerKey, s.outgoing, started, duration, finalStatus, video = s.video, groupId = s.groupId))
            // Die Dauer eines „anderswo angenommenen“ Anrufs kennt nur das andere Gerät – es meldet ihn selbst.
            if (!elsewhere) dir.shareCall(call)
            if (!s.outgoing && call.status == CallStatus.MISSED) {
                if (s.group) {
                    platform.showMissedCall(s.groupId!!, s.name, s.avatarPath, started, group = true)
                } else {
                    platform.showMissedCall(s.peerKey, s.name, s.avatarPath, started, s.video)
                }
            }
        }
        _state.value = s.copy(phase = CallPhase.ENDED, endReason = reason)
        scope.launch {
            delay(closeAfterMs)
            if (_state.value?.callId == s.callId) _state.value = null
        }
    }

    private suspend fun logMissed(account: String, callId: String, video: Boolean) {
        val now = clock()
        val call = dir.logCall(CallEntity(callId, account, false, now, 0, CallStatus.MISSED, video = video))
        dir.shareCall(call)
        if (call.status != CallStatus.MISSED) return
        val contact = dir.getContact(account)
        platform.showMissedCall(account, contact?.displayName() ?: dir.displayName(account), contact?.avatarPath, now, video, blocked = contact?.blocked == true)
    }

    /** Besetzt, während ein Gruppenanruf hereinkam: zählt als verpasst. */
    private suspend fun logMissedGroup(account: String, groupId: String, callId: String) {
        if (callId in ended) return
        ended[callId] = CallStatus.MISSED
        val now = clock()
        val call = dir.logCall(CallEntity(callId, account, false, now, 0, CallStatus.MISSED, groupId = groupId))
        dir.shareCall(call)
        // War ich in diesem Gruppenanruf schon drin, bleibt er geführt – kein „Verpasster Gruppenanruf“.
        if (call.status != CallStatus.MISSED) return
        val conv = dir.getConversation(groupId)
        platform.showMissedCall(groupId, conv?.title ?: text(R.string.chat_group), conv?.avatarPath, now, group = true)
    }

    companion object {
        private const val TAG = "CallManager"
        private const val RING_TIMEOUT_MS = 45_000L

        /** Name für Android, solange der des Gegenübers fehlt. */
        private const val APP_NAME = "MeshUp"
        /** Schlafendes Gegenüber per Push wecken: so lange auf die Verbindung warten. */
        private const val WAKE_TIMEOUT_MS = 25_000L

        /** Netz-Anruf: so lange auf die Verbindung zur Bridge warten (sie hängt immer am Mesh-Node, Wecken gibt es nicht). */
        const val NET_LINK_TIMEOUT_MS = 10_000L

        /** Unbekannte Einzelheit eines gescheiterten Netz-Anrufs (etwa „server:403“): höchstens so lang in der Anzeige. */
        private const val MAX_ERROR_DETAIL = 40
        /** So lange nach dem ersten Abriss wird ein neuer Weg gesucht (Netzwechsel, Funkloch). */
        private const val RECONNECT_GRACE_MS = 45_000L
        private const val RECONNECT_TONE_AFTER_MS = 2_000L
        private const val RECONNECT_TONE_INTERVAL_MS = 2_500L

        /** Höchstens so viele Teilnehmer (mit mir) – jeder schickt seinen Ton an jeden. */
        /** So lange zeigt die Anrufansicht „Anruf beendet“ bzw. den Grund, wenn die Gegenseite auflegt. */
        private const val ENDED_SHOWN_MS = 1500L

        /** Selbst aufgelegt: die Ansicht schließt fast sofort (nur so lange, wie der Knopf zum Reagieren braucht). */
        private const val OWN_HANG_UP_CLOSE_MS = 150L

        /** Im Gruppenanruf oder auf dem Weg hinein – wer so steht, wird nicht noch einmal eingeladen. */
        private val IN_OR_RINGING = setOf(PeerState.INVITED, PeerState.RINGING, PeerState.CONNECTING, PeerState.JOINED, PeerState.RECONNECTING)

        const val MAX_GROUP_CALL = 8

        /** Gruppen-Videoanruf: höchstens so viele (mit mir) – jeder schickt sein Bild an jeden, jeder dekodiert alle. */
        const val MAX_GROUP_VIDEO = 4

        /** So lange braucht der Sender, um von der Kamera auf den Bildschirm umzuschalten. */
        private const val SCREEN_SWITCH_MS = 300L
        private const val GROUP_TICK_MS = 1_000L

        /** Wer laut anderen im Anruf ist, sich aber so lange nicht meldet, gilt als nicht erreichbar. */
        private const val CONFIRM_TIMEOUT_MS = 20_000L
        private const val HEARTBEAT_TICKS = 30

        /** Nach Ablauf eines fremden Gruppenanrufs noch so lange warten, bevor er aus der Liste fällt. */
        private const val ONGOING_SLACK_MS = 1_000L

        /** Ohne Lebenszeichen (alle 30 s) gilt ein fremder Gruppenanruf nach dieser Zeit als vorbei. */
        private const val ONGOING_TTL_MS = 75_000L

        /** Mehrgeräte: Ein telefonierendes eigenes Gerät meldet sich so oft; ohne Meldung gilt es nach [OWN_BUSY_TTL_MS] als frei. */
        private const val OWN_REFRESH_MS = 60_000L
        private const val OWN_BUSY_TTL_MS = 150_000L

        /** Zweitgerät, dessen Geräteliste noch unterwegs ist: so lange auf die Zuordnung zum Konto warten. */
        private const val ACCOUNT_WAIT_MS = 3_000L
        private const val ACCOUNT_POLL_MS = 100L
        private val GROUP_TYPES = setOf(CallSignal.INVITE, CallSignal.JOIN, CallSignal.PRESENT, CallSignal.LEAVE)

        /** Gruppen-Signale, mit denen ein Gerät neu dazukommt – dafür lohnt es, kurz auf seine Geräteliste zu warten. */
        private val ARRIVAL_TYPES = setOf(CallSignal.INVITE, CallSignal.JOIN, CallSignal.PRESENT)
    }
}
