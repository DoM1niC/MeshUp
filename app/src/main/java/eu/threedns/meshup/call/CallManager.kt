package eu.threedns.meshup.call

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.util.Log
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.AudioRoute
import eu.threedns.meshup.audio.AudioRouter
import eu.threedns.meshup.audio.ProximityScreenLock
import eu.threedns.meshup.audio.RouteOption
import eu.threedns.meshup.audio.VoicePlayer
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.db.CallEntity
import eu.threedns.meshup.data.db.CallStatus
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.mesh.RealtimeHandler
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.protocol.CallSignal
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class CallPhase { CALLING, RINGING, INCOMING, CONNECTED, RECONNECTING, ENDED }

/** Ein anderer Teilnehmer eines Gruppenanrufs; [camera] = sein Bild kommt (Gruppen-Videoanruf). */
data class CallParticipant(val key: String, val name: String, val avatarPath: String?, val state: PeerState, val camera: Boolean = false)

data class CallState(
    val callId: String,
    /** 1:1: das Gegenüber. Gruppenanruf: wer eingeladen hat (eingehend) bzw. ich (ausgehend, beigetreten). */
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
    /** Kamera der Gegenseite sendet (laut VIDEO_ON/VIDEO_OFF). */
    val remoteCameraOn: Boolean = false,
    /** Gegenseite hat nur pausiert (Anrufbildschirm verlassen o. Ä.), nicht ausgeschaltet. */
    val remotePaused: Boolean = false,
    /** Gruppenanruf (nur Ton): die Gruppe; null = Anruf mit einer Person. */
    val groupId: String? = null,
    /** Gruppenanruf: die anderen Teilnehmer, ohne mich. */
    val participants: List<CallParticipant> = emptyList(),
    /** Gruppenanruf, eingehend: Name dessen, der eingeladen hat. */
    val inviter: String? = null,
    /** Ton und Bild laufen auf einem gekoppelten Computer (dessen Name) statt auf dem Handy. */
    val device: String? = null,
    /** Ich teile meinen Bildschirm (statt der Kamera). */
    val screenSharing: Boolean = false,
) {
    /** Kein Video über Bluetooth — dafür ist die Verbindung zu langsam. */
    val videoBlocked: Boolean get() = video && transport == TransportKind.BLUETOOTH
    val group: Boolean get() = groupId != null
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

    /** Tonpaket von Teilnehmer [from] (Netzwerk-Thread). */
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
 * Sprach- und Videoanrufe von Gerät zu Gerät sowie Gruppenanrufe (nur Ton, jeder schickt an jeden).
 * Signalisierung, Ton und Bild laufen über die bestehende Noise-verschlüsselte Verbindung (WLAN,
 * Bluetooth oder Mesh-Node) — über weitergeleitete Umschläge geht nichts in Echtzeit. Ton und Bild
 * kann ein gekoppelter Computer übernehmen ([CallMediaDevice]).
 */
class CallManager(
    private val context: Context,
    private val engine: MeshEngine,
    private val repo: ChatRepository,
    private val settings: SettingsRepository,
    private val notifier: Notifier,
    private val voicePlayer: VoicePlayer,
    private val push: eu.threedns.meshup.push.PushManager,
) : RealtimeHandler {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val router = AudioRouter(context)
    private val screenLock = ProximityScreenLock(context)

    private val _state = MutableStateFlow<CallState?>(null)
    val state: StateFlow<CallState?> = _state.asStateFlow()

    @Volatile private var audio: CallAudio? = null

    /** Eigenes Bild (Kamera oder Bildschirm); null bei Sprachanrufen und wenn ein Computer das Bild übernommen hat. */
    @Volatile var videoSender: VideoSender? = null
        private set

    /** Bild der anderen, je Absender (1:1: das Gegenüber; Gruppe: jeder Teilnehmer). */
    private val receivers = ConcurrentHashMap<String, VideoReceiver>()
    private val _videoKeys = MutableStateFlow<Set<String>>(emptySet())

    /** Von wem es gerade einen Empfänger gibt – damit die Oberfläche neu zeichnet, wenn einer dazukommt. */
    val videoKeys: StateFlow<Set<String>> = _videoKeys.asStateFlow()

    /** Bild von [key] für die Anzeige. */
    fun receiver(key: String): VideoReceiver? = receivers[key]

    /** Über welchen Weg [key] gerade erreichbar ist (für das Video-Profil am Computer). */
    fun transportTo(key: String): TransportKind? = engine.transportTo(key)

    /** Gruppen-Videoanruf: wessen Kamera gerade sendet (laut JOIN/PRESENT/VIDEO_ON/VIDEO_OFF). */
    private val cameras = HashMap<String, Boolean>()

    /** Einwilligung zum Bildschirm teilen, bis der Vordergrunddienst mit dem passenden Typ läuft. */
    private var screenGrant: Pair<Int, Intent>? = null

    /** Computer, auf dem Ton und Bild laufen; null = dieses Handy. */
    @Volatile var mediaDevice: CallMediaDevice? = null
        private set

    /** An sie geht mein Ton (1:1: das Gegenüber, sobald verbunden; Gruppe: wer drin ist). */
    @Volatile private var audioTargets: Set<String> = emptySet()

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
    private var ringback: ToneGenerator? = null
    private var startedAt = 0L

    /** OFFER ist raus (beim Wecken per Push erst, sobald die Verbindung steht). */
    private var offered = false

    /** Zuletzt beendete Anrufe (ID → Status): Späte Signale dazu werden beantwortet statt übergangen. */
    private val ended = object : LinkedHashMap<String, Int>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) = size > 16
    }

    /** Gruppenanrufe, in denen ich war: Wer mich danach noch für anwesend hält, bekommt ein LEAVE. */
    private val leftGroupCalls = object : LinkedHashMap<String, Boolean>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > 16
    }

    // Gruppenanruf (nur im Main-Thread).
    private var roster: GroupRoster? = null

    /** Alle anderen Mitglieder der Gruppe (ohne Pseudonyme) – sie erfahren von JOIN und LEAVE. */
    private var groupMembers: Set<String> = emptySet()
    private val invitesSent = HashSet<String>()
    private val woken = HashSet<String>()
    private var groupJob: Job? = null
    private val names = HashMap<String, Pair<String, String?>>()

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

    init {
        engine.realtime = this
        // Verbindungsüberwachung, Kamera, Senden und Vordergrunddienst folgen jeder Zustandsänderung.
        scope.launch {
            _state.collect { s ->
                engine.setCallPeers(callPeersOf(s))
                updateVideo()
            }
        }
        scope.launch {
            // Fremde Gruppenanrufe ohne Lebenszeichen vergessen.
            while (true) {
                delay(ONGOING_CHECK_MS)
                val now = System.currentTimeMillis()
                _ongoing.update { map -> map.filterValues { now - it.seenAt < ONGOING_TTL_MS } }
            }
        }
    }

    private fun callPeersOf(s: CallState?): Set<String> = when {
        s == null || s.phase == CallPhase.ENDED -> emptySet()
        s.group -> roster?.watched().orEmpty()
        else -> setOf(s.peerKey)
    }

    // ---------------------------------------------------------------- Bedienung

    /** Liefert eine Fehlermeldung oder null bei Erfolg. [device] = Ton und Bild auf diesem Computer. */
    fun startCall(peerKey: String, video: Boolean = false, device: CallMediaDevice? = null): String? {
        if (_state.value != null) return Strings.get(R.string.call_error_already_in_call)
        val online = engine.isOnline(peerKey)
        // Nicht verbunden: per Push wecken und kurz auf die Verbindung warten.
        if (!online && !push.canWake(peerKey)) return Strings.get(R.string.call_error_no_direct_connection)
        val callId = UUID.randomUUID().toString()
        startedAt = System.currentTimeMillis()
        resetSequences()
        mediaDevice = device
        if (video && device == null) newVideo(peerKey, callId)
        _state.value = CallState(
            callId,
            peerKey,
            "",
            null,
            outgoing = true,
            phase = CallPhase.CALLING,
            transport = engine.transportTo(peerKey),
            video = video,
            cameraOn = video,
            device = device?.name,
        )
        scope.launch { fillContact(peerKey) }
        voicePlayer.stop()
        CallService.start(context)
        // Zurückgerufen: Der Hinweis auf den verpassten Anruf hat sich erledigt.
        notifier.cancelMissedCall(peerKey)
        if (online) {
            offer(callId, peerKey)
        } else {
            timeoutJob = scope.launch {
                push.wakeNow(peerKey)
                val linked = withTimeoutOrNull(WAKE_TIMEOUT_MS) { engine.peers.first { list -> list.any { it.key == peerKey } } } != null
                if (_state.value?.callId != callId) return@launch
                if (linked) {
                    _state.update { it?.copy(transport = engine.transportTo(peerKey)) }
                    offer(callId, peerKey)
                } else {
                    finish(CallStatus.FAILED, Strings.get(R.string.call_error_unreachable))
                }
            }
        }
        return null
    }

    private fun offer(callId: String, peerKey: String) {
        val video = _state.value?.video == true
        engine.sendCallSignal(peerKey, CallSignal(callId, CallSignal.OFFER, video = video))
        offered = true
        startRouting()
        timeoutJob = scope.launch {
            delay(RING_TIMEOUT_MS)
            if (_state.value?.phase in setOf(CallPhase.CALLING, CallPhase.RINGING)) {
                engine.sendCallSignal(peerKey, CallSignal(callId, CallSignal.END))
                finish(CallStatus.MISSED, Strings.get(R.string.call_end_no_answer))
            }
        }
    }

    /** Annehmen – hier ([device] = null) oder auf einem Computer; [camera] = dort mit eigener Kamera. */
    fun accept(device: CallMediaDevice? = null, camera: Boolean? = null) {
        val s = _state.value ?: return
        if (s.phase != CallPhase.INCOMING) return
        notifier.cancelIncomingCall()
        voicePlayer.stop()
        mediaDevice = device
        if (device != null) {
            releaseVideo()
            _state.update { it?.copy(device = device.name, cameraOn = camera ?: it.cameraOn) }
        }
        if (s.group) {
            if (s.video && device == null) newGroupVideo(s.callId, s.groupId!!)
            acceptGroup(s)
        } else {
            engine.sendCallSignal(s.peerKey, CallSignal(s.callId, CallSignal.ACCEPT, video = s.video))
            startRouting()
            connect()
        }
        CallService.start(context)
    }

    fun decline() {
        val s = _state.value ?: return
        if (s.phase != CallPhase.INCOMING) return
        if (s.group) {
            val reject = CallSignal(s.callId, CallSignal.REJECT, CallSignal.REASON_DECLINED, groupId = s.groupId)
            (setOf(s.peerKey) + roster?.audioTargets().orEmpty()).forEach { engine.sendCallSignal(it, reject) }
        } else {
            engine.sendCallSignal(s.peerKey, CallSignal(s.callId, CallSignal.REJECT, CallSignal.REASON_DECLINED))
        }
        finish(CallStatus.DECLINED, Strings.get(R.string.call_end_declined))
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
                    engine.sendCallSignal(s.peerKey, CallSignal(s.callId, CallSignal.END))
                }
                val connected = s.connectedAt != null
                finish(if (connected) CallStatus.COMPLETED else CallStatus.MISSED, Strings.get(R.string.call_ended))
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
        router.select(route)
    }

    /** Lautsprecher an/aus — wie der Knopf bei WhatsApp. */
    fun toggleSpeaker() {
        val current = _state.value?.route ?: return
        router.select(if (current == AudioRoute.SPEAKER) AudioRoute.EARPIECE else AudioRoute.SPEAKER)
    }

    /** Eigene Kamera an/aus (Videoanruf). Die Berechtigung holt der Anrufbildschirm vorher. */
    fun setCameraOn(on: Boolean) {
        if (_state.value?.video != true) return
        _state.update { it?.copy(cameraOn = on) }
    }

    /** Vorder- oder Rückkamera. */
    fun switchCamera() {
        _state.update { it?.copy(frontCamera = !it.frontCamera) }
        // Ganz neues Motiv: lieber gleich mit einem Schlüsselbild weiter.
        videoSender?.requestKeyframe()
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
        toast(R.string.video_camera_denied)
    }

    /** Die Kamera ließ sich nicht öffnen (belegt, nicht vorhanden …). */
    fun onCameraError() {
        if (_state.value?.cameraOn != true) return
        _state.update { it?.copy(cameraOn = false) }
        toast(R.string.video_camera_unavailable)
    }

    /** Anrufbildschirm sichtbar oder nicht: Ohne ihn ruht das Bild (Kamera aus, nichts dekodieren). */
    fun setUiVisible(visible: Boolean) {
        if (uiVisible == visible) return
        uiVisible = visible
        receivers.values.forEach { it.setVisible(visible) }
        updateVideo()
    }

    /** Sollte der Vordergrunddienst gerade die Kamera mit anmelden? */
    fun cameraInUse(): Boolean {
        val s = _state.value ?: return false
        return mediaDevice == null && s.video && s.cameraOn && !s.screenSharing && !s.videoBlocked && hasCameraPermission() &&
            s.phase in setOf(CallPhase.CALLING, CallPhase.RINGING, CallPhase.CONNECTED, CallPhase.RECONNECTING)
    }

    // ---------------------------------------------------------------- Computer als Endgerät

    /**
     * Ton und Bild auf [device] verlegen (null = zurück aufs Handy). Die Gegenseite bekommt ein
     * VIDEO_OFF „pausiert“: Danach kommt Bild von einem anderen Encoder mit anderer Zeitbasis.
     */
    fun moveMedia(device: CallMediaDevice?) {
        val s = _state.value ?: return
        if (s.phase == CallPhase.ENDED || s.phase == CallPhase.INCOMING || mediaDevice === device) return
        if (s.video && s.connectedAt != null) {
            val off = CallSignal(s.callId, CallSignal.VIDEO_OFF, CallSignal.REASON_PAUSED, groupId = s.groupId)
            if (s.group) audioTargets.forEach { engine.sendCallSignal(it, off) } else engine.sendCallSignal(s.peerKey, off)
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
            router.stop()
            screenLock.release()
            _state.update { it?.copy(device = device.name, screenSharing = false) }
        } else {
            _state.update { it?.copy(device = null, screenSharing = false) }
            startRouting()
            if (s.connectedAt != null) startLocalAudio()
            if (s.video) {
                if (s.group) newGroupVideo(s.callId, s.groupId!!) else newVideo(s.peerKey, s.callId)
            }
            updateVideo()
        }
        CallService.start(context)
    }

    /** Der Computer mit Ton und Bild ist weg (Verbindung getrennt): weiter auf dem Handy, sofern es darf. */
    fun deviceGone(device: CallMediaDevice) {
        if (mediaDevice !== device) return
        val s = _state.value ?: return
        if (s.phase == CallPhase.ENDED) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            hangUp()
            return
        }
        moveMedia(null)
    }

    /** Tonpaket vom Computer (Format wie bei [CallAudio]); die Nummer wird hier neu vergeben. */
    fun deviceAudio(device: CallMediaDevice, packet: ByteArray) {
        if (mediaDevice !== device) return
        val s = _state.value ?: return
        if (s.muted || (s.phase != CallPhase.CONNECTED && s.phase != CallPhase.RECONNECTING)) return
        sendAudio(packet)
    }

    /** Alle Fragmente eines Videobildes vom Computer; false = verworfen (Leitung voll). */
    fun deviceVideo(device: CallMediaDevice, fragments: List<ByteArray>): Boolean {
        if (mediaDevice !== device) return false
        val s = _state.value ?: return false
        if (!s.video || s.phase != CallPhase.CONNECTED || s.videoBlocked) return false
        if (fragments.isEmpty() || fragments.any { it.size <= VideoPackets.HEADER }) return false
        val sent = if (s.group) sendGroupVideo(fragments) else sendVideo(s.peerKey, fragments)
        if (!sent) device.videoDropped()
        return sent
    }

    /** Signal vom Computer an einen Absender (KEYFRAME, VIDEO_SLOW); im Gruppenanruf an [to]. */
    fun deviceSignal(device: CallMediaDevice, type: Int, to: String? = null) {
        if (mediaDevice !== device || (type != CallSignal.KEYFRAME && type != CallSignal.VIDEO_SLOW)) return
        val s = _state.value ?: return
        if (s.connectedAt == null) return
        if (!s.group) {
            engine.sendCallSignal(s.peerKey, CallSignal(s.callId, type))
        } else if (to != null && to in audioTargets) {
            engine.sendCallSignal(to, CallSignal(s.callId, type, groupId = s.groupId))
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
            val signal = CallSignal(s.callId, type, CallSignal.REASON_CAMERA_OFF, groupId = s.groupId)
            if (s.group) audioTargets.forEach { engine.sendCallSignal(it, signal) } else engine.sendCallSignal(s.peerKey, signal)
        }
    }

    // ---------------------------------------------------------------- Gruppenanrufe

    /**
     * Gruppenanruf starten: Alle [members] (Standard: alle Mitglieder außer Pseudonymen) werden angerufen;
     * mit [video] als Gruppen-Videoanruf (höchstens [MAX_GROUP_VIDEO] Teilnehmer). Liefert eine Fehlermeldung oder null.
     */
    suspend fun startGroupCall(groupId: String, members: Collection<String>? = null, device: CallMediaDevice? = null, video: Boolean = false): String? {
        if (_state.value != null) return Strings.get(R.string.call_error_already_in_call)
        val conv = repo.getConversation(groupId)
        if (conv == null || conv.type != ConversationType.GROUP || !conv.active) return Strings.get(R.string.call_error_group_not_member)
        if (conv.selfKey != null) return Strings.get(R.string.call_error_group_pseudonym)
        val all = callableMembers(groupId)
        val selected = members?.toSet()?.intersect(all) ?: all
        if (selected.isEmpty()) return Strings.get(R.string.call_error_group_empty)
        if (selected.size > MAX_GROUP_CALL - 1) return Strings.get(R.string.call_error_group_too_many, MAX_GROUP_CALL)
        if (video && selected.size > MAX_GROUP_VIDEO - 1) return Strings.get(R.string.call_error_group_video_too_many, MAX_GROUP_VIDEO)
        if (_state.value != null) return Strings.get(R.string.call_error_already_in_call)
        val callId = UUID.randomUUID().toString()
        startedAt = System.currentTimeMillis()
        resetSequences()
        mediaDevice = device
        val r = GroupRoster()
        selected.forEach { r.invite(it) }
        roster = r
        groupMembers = all
        invitesSent.clear()
        woken.clear()
        if (video && device == null) newGroupVideo(callId, groupId)
        _state.value = CallState(
            callId,
            engine.myKey,
            conv.title ?: Strings.get(R.string.chat_group),
            conv.avatarPath,
            outgoing = true,
            phase = CallPhase.CALLING,
            groupId = groupId,
            device = device?.name,
            video = video,
            cameraOn = video,
        )
        voicePlayer.stop()
        CallService.start(context)
        startRouting()
        publishGroup()
        sendInvites()
        startGroupLoop()
        notifier.cancelMissedCall(groupId)
        Log.i(TAG, "Gruppenanruf ${callId.take(8)} in ${groupId.take(8)} mit ${selected.size} Eingeladenen")
        return null
    }

    /** Einem laufenden Gruppenanruf beitreten (siehe [ongoingGroupCalls]). Liefert eine Fehlermeldung oder null. */
    suspend fun joinGroupCall(groupId: String, device: CallMediaDevice? = null): String? {
        if (_state.value != null) return Strings.get(R.string.call_error_already_in_call)
        val ongoing = _ongoing.value[groupId] ?: return Strings.get(R.string.call_error_group_over)
        val conv = repo.getConversation(groupId)
        if (conv == null || conv.type != ConversationType.GROUP || !conv.active) return Strings.get(R.string.call_error_group_not_member)
        if (conv.selfKey != null) return Strings.get(R.string.call_error_group_pseudonym)
        val all = callableMembers(groupId)
        if (_state.value != null) return Strings.get(R.string.call_error_already_in_call)
        startedAt = System.currentTimeMillis()
        resetSequences()
        mediaDevice = device
        val r = GroupRoster()
        ongoing.participants.filter { it != engine.myKey }.forEach { r.hint(it) }
        roster = r
        groupMembers = all
        invitesSent.clear()
        woken.clear()
        _ongoing.update { it - groupId }
        if (ongoing.video && device == null) newGroupVideo(ongoing.callId, groupId)
        _state.value = CallState(
            ongoing.callId,
            engine.myKey,
            conv.title ?: Strings.get(R.string.chat_group),
            conv.avatarPath,
            outgoing = false,
            phase = CallPhase.CONNECTED,
            connectedAt = System.currentTimeMillis(),
            groupId = groupId,
            device = device?.name,
            video = ongoing.video,
            cameraOn = ongoing.video,
        )
        voicePlayer.stop()
        CallService.start(context)
        startRouting()
        sendToGroup(joinSignal(_state.value!!), everyone = true)
        startMedia()
        publishGroup()
        startGroupLoop()
        notifier.cancelMissedCall(groupId)
        Log.i(TAG, "Gruppenanruf ${ongoing.callId.take(8)} beigetreten")
        return null
    }

    private suspend fun callableMembers(groupId: String): Set<String> =
        repo.members(groupId).filter { !it.anonymous && it.memberKey != engine.myKey }.mapTo(LinkedHashSet()) { it.memberKey }

    private fun acceptGroup(s: CallState) {
        _state.update { it?.copy(phase = CallPhase.CONNECTED, connectedAt = System.currentTimeMillis()) }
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
     * erreichbaren Mitglieder (die sehen dann, dass ein Anruf läuft bzw. vorbei ist).
     */
    private fun sendToGroup(signal: CallSignal, everyone: Boolean) {
        val keys = LinkedHashSet<String>()
        roster?.let { keys += it.watched() }
        if (everyone) keys += groupMembers.filter { engine.isOnline(it) }
        keys.remove(engine.myKey)
        keys.forEach { engine.sendCallSignal(it, signal) }
    }

    private fun presentSignal(s: CallState) = CallSignal(
        s.callId,
        CallSignal.PRESENT,
        video = s.video,
        groupId = s.groupId,
        members = (roster?.audioTargets().orEmpty() + engine.myKey).toList(),
        camera = cameraAnnounced == true,
    )

    private fun joinSignal(s: CallState) = CallSignal(s.callId, CallSignal.JOIN, video = s.video, groupId = s.groupId, camera = cameraAnnounced == true)

    /** Einladungen an alle, die noch keine haben und jetzt erreichbar sind; wer nicht verbunden ist, wird geweckt. */
    private fun sendInvites() {
        val s = _state.value ?: return
        val r = roster ?: return
        if (!s.outgoing || !inGroupCall(s)) return
        val joined = r.audioTargets()
        val pending = r.states().filterValues { it == PeerState.INVITED || it == PeerState.RINGING }.keys
        for (key in pending) {
            if (key in invitesSent) continue
            if (engine.isOnline(key)) {
                val invite = CallSignal(
                    s.callId,
                    CallSignal.INVITE,
                    video = s.video,
                    groupId = s.groupId,
                    members = (joined + engine.myKey).toList(),
                    invited = (pending - key).toList(),
                )
                if (engine.sendCallSignal(key, invite)) invitesSent += key
            } else if (key !in woken && push.canWake(key)) {
                woken += key
                scope.launch { push.wakeNow(key) }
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
                    groupMembers.filter { r.state(it) != PeerState.JOINED && r.state(it) != PeerState.RECONNECTING && engine.isOnline(it) }
                        .forEach { engine.sendCallSignal(it, present) }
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
        (audioTargets - targets).forEach { audio?.removeStream(it) }
        audioTargets = targets
        if (s.video && videoSender != null) {
            targets.forEach { key -> addReceiver(key) { type -> engine.sendCallSignal(key, CallSignal(s.callId, type, groupId = s.groupId)) } }
            (receivers.keys - targets).forEach { removeReceiver(it) }
        }
        val missingNames = r.keys.filter { it !in names }
        if (missingNames.isNotEmpty()) {
            missingNames.forEach { names[it] = ChatRepository.fallbackName(it) to null }
            scope.launch { fillNames(s.groupId!!, missingNames) }
        }
        val participants = r.states().map { (key, state) ->
            val (name, avatar) = names[key] ?: (ChatRepository.fallbackName(key) to null)
            CallParticipant(key, name, avatar, state, camera = s.video && cameras[key] == true)
        }
        var phase = s.phase
        var connectedAt = s.connectedAt
        if (s.outgoing && connectedAt == null && inGroupCall(s)) {
            if (r.anyActive()) {
                // Der Erste hat angenommen: Jetzt läuft das Gespräch.
                phase = CallPhase.CONNECTED
                connectedAt = System.currentTimeMillis()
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
        engine.setCallPeers(callPeersOf(_state.value))
    }

    private suspend fun fillNames(groupId: String, keys: List<String>) {
        val members = repo.members(groupId).associateBy { it.memberKey }
        for (key in keys) {
            val contact = repo.getContact(key)
            val name = contact?.displayName() ?: members[key]?.name?.takeIf { it.isNotBlank() } ?: repo.displayName(key)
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
            if (!r.anyActive() && r.states().values.none { it == PeerState.CONNECTING }) finish(CallStatus.MISSED, Strings.get(R.string.call_end_missed))
            return
        }
        if (r.anyActive() || r.anyPending()) return
        when {
            s.connectedAt == null -> finish(CallStatus.MISSED, Strings.get(R.string.call_end_nobody_answered))
            r.states().values.any { it == PeerState.LEFT } -> finish(CallStatus.COMPLETED, Strings.get(R.string.call_end_everyone_left))
            else -> finish(CallStatus.COMPLETED, Strings.get(R.string.call_error_group_over))
        }
    }

    private suspend fun handleGroupSignal(peerKey: String, signal: CallSignal) {
        val groupId = signal.groupId ?: return
        val s = _state.value
        val mine = s != null && s.callId == signal.callId && s.groupId == groupId && s.phase != CallPhase.ENDED
        // Nur von Mitgliedern; die des laufenden Anrufs sind bekannt, sonst nachsehen.
        val member = if (mine) peerKey in groupMembers else peerKey in callableMembers(groupId)
        if (!member) {
            Log.w(TAG, "Gruppenanruf-Signal von Nicht-Mitglied ${peerKey.take(8)} ignoriert")
            return
        }
        when (signal.type) {
            CallSignal.INVITE -> {
                noteOngoing(groupId, signal.callId, signal.members.orEmpty() + peerKey, signal.video)
                when {
                    mine -> if (s!!.phase == CallPhase.INCOMING) {
                        engine.sendCallSignal(peerKey, CallSignal(signal.callId, CallSignal.RINGING, groupId = groupId))
                    } else {
                        roster?.joined(peerKey)
                        engine.sendCallSignal(peerKey, presentSignal(s))
                        publishGroup()
                    }
                    signal.callId in leftGroupCalls ->
                        engine.sendCallSignal(peerKey, CallSignal(signal.callId, CallSignal.LEAVE, groupId = groupId))
                    signal.callId in ended -> if (ended[signal.callId] == CallStatus.DECLINED) {
                        engine.sendCallSignal(peerKey, CallSignal(signal.callId, CallSignal.REJECT, CallSignal.REASON_DECLINED, groupId = groupId))
                    }
                    s != null -> {
                        engine.sendCallSignal(peerKey, CallSignal(signal.callId, CallSignal.REJECT, CallSignal.REASON_BUSY, groupId = groupId))
                        logMissedGroup(peerKey, groupId, signal.callId)
                    }
                    else -> ringGroup(peerKey, groupId, signal)
                }
            }
            CallSignal.RINGING -> if (mine) {
                roster?.ringing(peerKey)
                publishGroup()
            }
            CallSignal.JOIN -> {
                noteOngoing(groupId, signal.callId, setOf(peerKey), signal.video)
                if (mine) {
                    cameras[peerKey] = signal.camera
                    roster?.joined(peerKey)
                    if (inGroupCall(s!!)) engine.sendCallSignal(peerKey, presentSignal(s))
                    publishGroup()
                }
            }
            CallSignal.PRESENT -> {
                noteOngoing(groupId, signal.callId, signal.members.orEmpty() + peerKey, signal.video)
                if (mine) {
                    val r = roster ?: return
                    cameras[peerKey] = signal.camera
                    r.joined(peerKey)
                    signal.members?.filter { it != engine.myKey && it != peerKey }?.forEach { r.hint(it) }
                    publishGroup()
                } else if (signal.callId in leftGroupCalls) {
                    // Ich war drin und bin gegangen – das LEAVE ging wohl verloren.
                    engine.sendCallSignal(peerKey, CallSignal(signal.callId, CallSignal.LEAVE, groupId = groupId))
                }
            }
            CallSignal.LEAVE -> {
                forgetOngoing(groupId, signal.callId, peerKey)
                if (mine) {
                    roster?.left(peerKey)
                    publishGroup()
                    checkGroupEnd()
                }
            }
            CallSignal.REJECT -> if (mine) {
                roster?.rejected(peerKey, busy = signal.reason == CallSignal.REASON_BUSY)
                publishGroup()
                checkGroupEnd()
            }
            // Gruppen-Videoanruf: Kamera eines Teilnehmers an/aus, Schlüsselbild bzw. weniger Bitrate für mein Bild.
            CallSignal.VIDEO_ON, CallSignal.VIDEO_OFF -> if (mine && s!!.video) {
                val on = signal.type == CallSignal.VIDEO_ON
                cameras[peerKey] = on
                if (!on) receivers[peerKey]?.remoteStopped()
                publishGroup()
            }
            CallSignal.KEYFRAME -> if (mine) requestKeyframe()
            CallSignal.VIDEO_SLOW -> if (mine) {
                val device = mediaDevice
                if (device != null) device.slow() else videoSender?.onRemoteSlow()
            }
        }
    }

    private suspend fun ringGroup(peerKey: String, groupId: String, signal: CallSignal) {
        val conv = repo.getConversation(groupId)
        if (conv == null || conv.type != ConversationType.GROUP || !conv.active || conv.selfKey != null) return
        val contact = repo.getContact(peerKey)
        if (contact?.blocked == true) {
            engine.sendCallSignal(peerKey, CallSignal(signal.callId, CallSignal.REJECT, CallSignal.REASON_DECLINED, groupId = groupId))
            return
        }
        val members = repo.members(groupId)
        val inviter = contact?.displayName() ?: members.firstOrNull { it.memberKey == peerKey }?.name?.takeIf { it.isNotBlank() }
            ?: repo.displayName(peerKey)
        // Während der Abfragen kann ein anderer Anruf begonnen haben.
        if (_state.value != null) return
        startedAt = System.currentTimeMillis()
        resetSequences()
        mediaDevice = null
        val r = GroupRoster()
        signal.members?.filter { it != engine.myKey }?.forEach { r.hint(it) }
        signal.invited?.filter { it != engine.myKey }?.forEach { r.invite(it) }
        r.joined(peerKey)
        roster = r
        groupMembers = members.filter { !it.anonymous && it.memberKey != engine.myKey }.mapTo(LinkedHashSet()) { it.memberKey }
        invitesSent.clear()
        woken.clear()
        val title = conv.title ?: Strings.get(R.string.chat_group)
        cameras.clear()
        if (signal.video) cameras[peerKey] = true
        _state.value = CallState(
            callId = signal.callId,
            peerKey = peerKey,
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
        engine.sendCallSignal(peerKey, CallSignal(signal.callId, CallSignal.RINGING, groupId = groupId))
        val text = Strings.get(if (signal.video) R.string.notif_incoming_group_video_call else R.string.notif_incoming_group_call, inviter)
        notifier.showIncomingCall(signal.callId, title, conv.avatarPath, signal.video, text)
        timeoutJob = scope.launch {
            delay(RING_TIMEOUT_MS + 2000)
            if (_state.value?.phase == CallPhase.INCOMING) finish(CallStatus.MISSED, Strings.get(R.string.call_end_missed))
        }
        startGroupLoop()
        Log.i(TAG, "Gruppenanruf ${signal.callId.take(8)} von ${peerKey.take(8)} in ${groupId.take(8)}")
    }

    private fun noteOngoing(groupId: String, callId: String, keys: Collection<String>, video: Boolean) {
        if (_state.value?.callId == callId) return
        val now = System.currentTimeMillis()
        _ongoing.update { map ->
            val old = map[groupId]?.takeIf { it.callId == callId }
            map + (groupId to OngoingGroupCall(callId, groupId, (old?.participants.orEmpty() + keys) - engine.myKey, now, video || old?.video == true))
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
        if (s.group) {
            if (peerKey !in audioTargets) return
        } else if (s.peerKey != peerKey) {
            return
        }
        val device = mediaDevice
        if (device != null) device.audio(peerKey, data) else audio?.receive(peerKey, data)
    }

    override fun onCallVideo(peerKey: String, data: ByteArray) {
        val s = _state.value ?: return
        if (s.group) {
            if (!s.video || peerKey !in audioTargets) return
        } else if (s.peerKey != peerKey) {
            return
        }
        val device = mediaDevice
        if (device != null) device.video(peerKey, data) else receivers[peerKey]?.receive(data)
    }

    /**
     * Verbindung zur Gegenseite neu da oder weg (abgerissen bzw. hängt). Bei einem Netzwechsel baut die
     * Engine sofort einen neuen Weg auf; so lange zeigt der Anruf „Verbindung wird wiederhergestellt“.
     */
    override fun onPeerLinkChanged(peerKey: String, connected: Boolean) {
        scope.launch {
            val s = _state.value ?: return@launch
            if (s.phase == CallPhase.ENDED) return@launch
            if (s.group) {
                onGroupLinkChanged(s, peerKey)
                return@launch
            }
            if (s.peerKey != peerKey) return@launch
            // Meldungen können sich überholen: Es zählt, wie es jetzt ist.
            if (engine.isOnline(peerKey)) {
                if (reconnectJob != null) Log.i(TAG, "Anruf wieder verbunden über ${engine.transportTo(peerKey)?.label}")
                reconnectJob?.cancel()
                reconnectJob = null
                stopReconnectTone()
                _state.update {
                    it?.copy(
                        phase = if (it.phase == CallPhase.RECONNECTING) CallPhase.CONNECTED else it.phase,
                        transport = engine.transportTo(peerKey),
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
                if (!engine.isOnline(peerKey)) {
                    val connectedBefore = _state.value?.connectedAt != null
                    finish(if (connectedBefore) CallStatus.COMPLETED else CallStatus.FAILED, Strings.get(R.string.call_end_connection_lost))
                }
            }
        }
    }

    /** Gruppenanruf: Verbindung zu einem Teilnehmer weg bzw. (wieder) da. */
    private fun onGroupLinkChanged(s: CallState, peerKey: String) {
        val r = roster ?: return
        if (peerKey !in r.keys) return
        if (!engine.isOnline(peerKey)) {
            r.linkLost(peerKey)
            publishGroup()
            return
        }
        val before = r.state(peerKey)
        r.linkBack(peerKey)
        // Neue Verbindung: Signale nachholen, die mit der alten verloren gingen.
        when {
            inGroupCall(s) && (before == PeerState.JOINED || before == PeerState.RECONNECTING || before == PeerState.CONNECTING) ->
                engine.sendCallSignal(peerKey, presentSignal(s))
            before == PeerState.INVITED || before == PeerState.RINGING -> invitesSent -= peerKey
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
        when {
            s.phase == CallPhase.ENDED -> Unit
            s.outgoing && s.phase == CallPhase.CALLING -> {
                if (offered) engine.sendCallSignal(s.peerKey, CallSignal(s.callId, CallSignal.OFFER, video = s.video))
            }
            else -> {
                val state = if (s.connectedAt != null) CallSignal.STATE_CONNECTED else CallSignal.STATE_WAITING
                engine.sendCallSignal(s.peerKey, CallSignal(s.callId, CallSignal.RESUME, state, video = s.video))
                if (s.connectedAt != null) {
                    // Kamera-Stand neu melden und gleich ein Schlüsselbild – was unterwegs war, ist verloren.
                    cameraAnnounced = null
                    videoSender?.onNewPath()
                    mediaDevice?.keyframe()
                    updateVideo()
                }
            }
        }
    }

    private fun onResume(peerKey: String, signal: CallSignal) {
        val s = _state.value
        if (s == null || s.callId != signal.callId || s.peerKey != peerKey || s.phase == CallPhase.ENDED) {
            replyEnded(peerKey, signal.callId)
            return
        }
        val remoteConnected = signal.reason == CallSignal.STATE_CONNECTED
        when {
            // Das ACCEPT der Gegenseite ging verloren – sie hat längst angenommen.
            s.outgoing && s.connectedAt == null && remoteConnected -> onAccepted(s, signal.video)
            s.outgoing && s.phase == CallPhase.CALLING -> {
                _state.update { it?.copy(phase = CallPhase.RINGING) }
                startRingback()
            }
            // Unser ACCEPT ging verloren: noch einmal.
            !s.outgoing && s.connectedAt != null && !remoteConnected ->
                engine.sendCallSignal(peerKey, CallSignal(s.callId, CallSignal.ACCEPT, video = s.video))
            s.connectedAt != null -> requestKeyframe()
        }
    }

    /** Zu diesem Anruf kam noch etwas, obwohl er hier vorbei ist: Gegenseite soll auch auflegen. */
    private fun replyEnded(peerKey: String, callId: String) {
        Log.i(TAG, "Anruf ${callId.take(8)} ist hier schon beendet – Gegenseite legt auch auf")
        val declined = ended[callId] == CallStatus.DECLINED
        val reply = if (declined) CallSignal(callId, CallSignal.REJECT, CallSignal.REASON_DECLINED) else CallSignal(callId, CallSignal.END)
        engine.sendCallSignal(peerKey, reply)
    }

    private fun startReconnectTone() {
        if (_state.value?.phase != CallPhase.RECONNECTING || reconnectTone?.isActive == true || mediaDevice != null) return
        reconnectTone = scope.launch {
            val tone = runCatching { ToneGenerator(AudioManager.STREAM_VOICE_CALL, 40) }.getOrNull() ?: return@launch
            try {
                while (_state.value?.phase == CallPhase.RECONNECTING) {
                    tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 300)
                    delay(RECONNECT_TONE_INTERVAL_MS)
                }
            } finally {
                tone.release()
            }
        }
    }

    private fun stopReconnectTone() {
        reconnectTone?.cancel()
        reconnectTone = null
    }

    private suspend fun handleSignal(peerKey: String, signal: CallSignal) {
        if (signal.groupId != null || signal.type in GROUP_TYPES) {
            handleGroupSignal(peerKey, signal)
            return
        }
        val s = _state.value
        when (signal.type) {
            CallSignal.OFFER -> {
                // Nach einer Unterbrechung erneut angeboten, hier aber schon vorbei (z. B. abgelehnt).
                if (signal.callId in ended || (s != null && s.callId == signal.callId && s.phase == CallPhase.ENDED)) {
                    replyEnded(peerKey, signal.callId)
                    return
                }
                if (s != null) {
                    if (s.callId != signal.callId) {
                        engine.sendCallSignal(peerKey, CallSignal(signal.callId, CallSignal.REJECT, CallSignal.REASON_BUSY))
                        // Der Anruf zählt trotzdem als verpasst.
                        logMissed(peerKey, signal.callId, signal.video)
                    }
                    return
                }
                val contact = repo.getContact(peerKey)
                if (contact?.blocked == true) {
                    engine.sendCallSignal(peerKey, CallSignal(signal.callId, CallSignal.REJECT, CallSignal.REASON_DECLINED))
                    return
                }
                // Datenschutz → „Unbekannte Anrufer stummschalten": kein Klingeln, nur ein Eintrag in der Anrufliste.
                if (settings.settings.value.silenceUnknownCallers && contact?.saved != true) {
                    engine.sendCallSignal(peerKey, CallSignal(signal.callId, CallSignal.REJECT, CallSignal.REASON_DECLINED))
                    logMissed(peerKey, signal.callId, signal.video)
                    return
                }
                if (_state.value != null) return
                startedAt = System.currentTimeMillis()
                resetSequences()
                mediaDevice = null
                val name = contact?.displayName() ?: repo.displayName(peerKey)
                if (signal.video) newVideo(peerKey, signal.callId)
                _state.value = CallState(
                    callId = signal.callId,
                    peerKey = peerKey,
                    name = name,
                    avatarPath = contact?.avatarPath,
                    outgoing = false,
                    phase = CallPhase.INCOMING,
                    transport = engine.transportTo(peerKey),
                    video = signal.video,
                    cameraOn = signal.video,
                    remoteCameraOn = signal.video,
                )
                engine.sendCallSignal(peerKey, CallSignal(signal.callId, CallSignal.RINGING))
                notifier.showIncomingCall(signal.callId, name, contact?.avatarPath, signal.video)
                timeoutJob = scope.launch {
                    delay(RING_TIMEOUT_MS + 2000)
                    if (_state.value?.phase == CallPhase.INCOMING) finish(CallStatus.MISSED, Strings.get(R.string.call_end_missed))
                }
            }
            CallSignal.RINGING -> if (s != null && s.callId == signal.callId && s.phase == CallPhase.CALLING) {
                _state.update { it?.copy(phase = CallPhase.RINGING) }
                startRingback()
            }
            CallSignal.ACCEPT -> if (s != null && s.callId == signal.callId && s.outgoing && s.connectedAt == null) {
                // Angenommen, als hier schon aufgelegt war: Die Gegenseite soll nicht allein weitertelefonieren.
                if (s.phase == CallPhase.ENDED) replyEnded(peerKey, signal.callId) else onAccepted(s, signal.video)
            }
            CallSignal.REJECT -> if (s != null && s.callId == signal.callId) {
                val busy = signal.reason == CallSignal.REASON_BUSY
                finish(CallStatus.DECLINED, Strings.get(if (busy) R.string.call_end_busy else R.string.call_end_declined))
            }
            CallSignal.END -> if (s != null && s.callId == signal.callId) {
                val status = when {
                    s.connectedAt != null -> CallStatus.COMPLETED
                    else -> CallStatus.MISSED
                }
                finish(status, Strings.get(R.string.call_ended))
            }
            CallSignal.VIDEO_ON -> if (s != null && s.callId == signal.callId && s.video) {
                _state.update { it?.copy(remoteCameraOn = true, remotePaused = false) }
            }
            CallSignal.VIDEO_OFF -> if (s != null && s.callId == signal.callId && s.video) {
                receivers[peerKey]?.remoteStopped()
                _state.update { it?.copy(remoteCameraOn = false, remotePaused = signal.reason == CallSignal.REASON_PAUSED) }
            }
            CallSignal.KEYFRAME -> if (s != null && s.callId == signal.callId) requestKeyframe()
            CallSignal.VIDEO_SLOW -> if (s != null && s.callId == signal.callId) {
                val device = mediaDevice
                if (device != null) device.slow() else videoSender?.onRemoteSlow()
            }
            CallSignal.RESUME -> onResume(peerKey, signal)
        }
    }

    private fun requestKeyframe() {
        val device = mediaDevice
        if (device != null) device.keyframe() else videoSender?.requestKeyframe()
    }

    private fun onAccepted(s: CallState, remoteVideo: Boolean) {
        stopRingback()
        if (s.video && !remoteVideo) {
            // Ältere Version ohne Video: als Sprachanruf weiter.
            releaseVideo()
            _state.update { it?.copy(video = false, cameraOn = false) }
            toast(R.string.video_peer_unsupported)
        } else if (s.video) {
            _state.update { it?.copy(remoteCameraOn = true) }
        }
        connect()
    }

    // ---------------------------------------------------------------- Ablauf

    private suspend fun fillContact(peerKey: String) {
        val contact = repo.getContact(peerKey)
        val name = contact?.displayName() ?: repo.displayName(peerKey)
        _state.update { it?.copy(name = name, avatarPath = contact?.avatarPath) }
    }

    private fun connect() {
        timeoutJob?.cancel()
        val s = _state.value ?: return
        audioTargets = setOf(s.peerKey)
        startMedia()
        _state.update { it?.copy(phase = CallPhase.CONNECTED, connectedAt = System.currentTimeMillis()) }
        updateProximity()
        Log.i(TAG, "Anruf verbunden über ${engine.transportTo(s.peerKey)?.label}" + (if (s.video) " (Video)" else "") + (mediaDevice?.let { " auf ${it.name}" } ?: ""))
    }

    /** Ton starten – auf dem Handy; läuft er auf einem Computer, schickt der seine Pakete selbst. */
    private fun startMedia() {
        if (mediaDevice == null) startLocalAudio()
    }

    private fun startLocalAudio() {
        if (audio != null) return
        val callAudio = CallAudio { packet -> sendAudio(packet) }
        audio = callAudio
        callAudio.muted = _state.value?.muted == true
        callAudio.start()
        speakingJob?.cancel()
        speakingJob = scope.launch { callAudio.speaking.collect { _speaking.value = it } }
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
    }

    /** Ein Tonpaket an alle Teilnehmer, mit fortlaufender Nummer (Mikrofon-Thread bzw. vom Computer). */
    private fun sendAudio(packet: ByteArray) {
        if (packet.size < 2 + Adpcm.HEADER) return
        val seq = audioSeq.getAndIncrement() and 0xffff
        packet[0] = (seq shr 8).toByte()
        packet[1] = seq.toByte()
        for (key in audioTargets) engine.sendCallAudio(key, packet)
    }

    /** Alle Fragmente eines Bildes mit der nächsten Bildnummer; die zählt nur weiter, wenn es rausging. */
    private fun sendVideo(peerKey: String, fragments: List<ByteArray>): Boolean {
        val seq = videoSeq.get()
        for (f in fragments) {
            f[0] = (seq shr 24).toByte()
            f[1] = (seq shr 16).toByte()
            f[2] = (seq shr 8).toByte()
            f[3] = seq.toByte()
        }
        val sent = engine.sendCallVideo(peerKey, fragments)
        if (sent) videoSeq.set((seq + 1) and VideoPackets.U32)
        return sent
    }

    /**
     * Gruppen-Video: dasselbe Bild an alle, die drin sind – außer über Bluetooth (zu langsam). Eine
     * Bildnummer für alle; wer ein Bild nicht bekommt, sieht eine Lücke und fordert ein Schlüsselbild an.
     */
    private fun sendGroupVideo(fragments: List<ByteArray>): Boolean {
        val targets = audioTargets.filter { engine.transportTo(it).let { t -> t != null && t != TransportKind.BLUETOOTH } }
        if (targets.isEmpty()) return false
        val seq = videoSeq.get()
        for (f in fragments) {
            f[0] = (seq shr 24).toByte()
            f[1] = (seq shr 16).toByte()
            f[2] = (seq shr 8).toByte()
            f[3] = seq.toByte()
        }
        var sent = false
        for (key in targets) if (engine.sendCallVideo(key, fragments)) sent = true
        if (sent) videoSeq.set((seq + 1) and VideoPackets.U32)
        return sent
    }

    /** 1:1-Videoanruf: eigenes Bild an [peerKey] und ein Empfänger für dessen Bild. */
    private fun newVideo(peerKey: String, callId: String) {
        releaseVideo()
        videoSender = VideoSender(
            sendFrame = { packets -> sendVideo(peerKey, packets) },
            onFailure = { scope.launch { onVideoFailure(callId, sending = true) } },
            onScreenEnded = { scope.launch { onScreenEnded(callId) } },
        )
        addReceiver(peerKey) { type -> engine.sendCallSignal(peerKey, CallSignal(callId, type)) }
    }

    /** Gruppen-Videoanruf: eigenes Bild an alle; Empfänger entstehen je Teilnehmer in [publishGroup]. */
    private fun newGroupVideo(callId: String, groupId: String) {
        releaseVideo()
        videoSender = VideoSender(
            sendFrame = { packets -> sendGroupVideo(packets) },
            onFailure = { scope.launch { onVideoFailure(callId, sending = true) } },
            onScreenEnded = { scope.launch { onScreenEnded(callId) } },
        )
        Log.d(TAG, "Gruppen-Video für ${groupId.take(8)} bereit")
    }

    private fun addReceiver(key: String, signal: (Int) -> Unit) {
        if (receivers.containsKey(key)) return
        val callId = _state.value?.callId
        receivers[key] = VideoReceiver(
            sendSignal = signal,
            onFailure = { scope.launch { callId?.let { onVideoFailure(it, sending = false) } } },
        ).also { it.setVisible(uiVisible) }
        _videoKeys.value = receivers.keys.toSet()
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
        toast(R.string.video_unavailable)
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
            CallService.start(context)
        }
        if (mediaDevice != null) return
        val v = videoSender ?: return
        if (s == null) return
        val profile = when {
            !s.video -> null
            s.group -> VideoProfile.forGroup(audioTargets.map { engine.transportTo(it) })
            else -> VideoProfile.forTransport(s.transport)
        }
        v.setProfile(profile)
        val connected = s.phase == CallPhase.CONNECTED
        val sending = connected && profile != null && ((camera && uiVisible) || (s.screenSharing && v.screenActive))
        v.setSending(sending)
        if (connected && cameraAnnounced != sending) {
            cameraAnnounced = sending
            val reason = if ((s.cameraOn && hasCameraPermission()) || s.screenSharing) CallSignal.REASON_PAUSED else CallSignal.REASON_CAMERA_OFF
            val signal = CallSignal(s.callId, if (sending) CallSignal.VIDEO_ON else CallSignal.VIDEO_OFF, reason, groupId = s.groupId)
            if (s.group) audioTargets.forEach { engine.sendCallSignal(it, signal) } else engine.sendCallSignal(s.peerKey, signal)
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
        CallService.start(context)
    }

    /** Vom Vordergrunddienst, sobald er mit dem Typ mediaProjection läuft. */
    fun onScreenServiceReady() {
        val (code, data) = screenGrant ?: return
        screenGrant = null
        val sender = videoSender
        val s = _state.value
        if (sender == null || s == null || s.phase == CallPhase.ENDED) return
        val manager = context.getSystemService(MediaProjectionManager::class.java)
        val projection = runCatching { manager.getMediaProjection(code, data) }
            .onFailure { Log.w(TAG, "Bildschirmaufnahme nicht möglich: ${it.message}") }
            .getOrNull()
        if (projection == null) {
            toast(R.string.video_screen_failed)
            return
        }
        val metrics = context.resources.displayMetrics
        sender.startScreen(projection, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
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

    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun startRouting() {
        // Läuft der Ton auf einem Computer, bleibt das Handy still.
        if (mediaDevice != null) return
        // Videoanrufe wie bei WhatsApp über den Lautsprecher, außer ein Headset ist verbunden.
        val video = _state.value?.video == true
        router.start(if (video && !router.headsetConnected()) AudioRoute.SPEAKER else null)
        routeJob?.cancel()
        routeJob = scope.launch {
            combine(router.current, router.available) { route, routes -> route to routes }.collect { (route, routes) ->
                _state.update { it?.copy(route = route, routes = routes) }
                updateProximity()
            }
        }
    }

    /** Bildschirm am Ohr ausschalten — nur wenn der Ton aus der Hörmuschel kommt, nie bei Video. */
    private fun updateProximity() {
        val s = _state.value
        val active = s != null && s.phase in setOf(CallPhase.CALLING, CallPhase.RINGING, CallPhase.CONNECTED, CallPhase.RECONNECTING)
        if (active && mediaDevice == null && !s.video && s.route == AudioRoute.EARPIECE) screenLock.acquire() else screenLock.release()
    }

    private fun startRingback() {
        if (ringback != null || mediaDevice != null) return
        ringback = runCatching {
            ToneGenerator(AudioManager.STREAM_VOICE_CALL, 70).also { it.startTone(ToneGenerator.TONE_SUP_RINGTONE) }
        }.getOrNull()
    }

    private fun stopRingback() {
        ringback?.stopTone()
        ringback?.release()
        ringback = null
    }

    private fun toast(@StringRes text: Int) {
        Toast.makeText(context, Strings.get(text), Toast.LENGTH_LONG).show()
    }

    private fun finish(status: Int, reason: String) {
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
        offered = false
        stopLocalAudio()
        releaseVideo()
        mediaDevice = null
        audioTargets = emptySet()
        serviceCamera = false
        serviceScreen = false
        screenGrant = null
        cameras.clear()
        router.stop()
        screenLock.release()
        notifier.cancelIncomingCall()
        CallService.stop(context)
        if (s.group && s.phase != CallPhase.INCOMING) leftGroupCalls[s.callId] = true
        roster = null
        names.clear()

        val duration = s.connectedAt?.let { ((System.currentTimeMillis() - it) / 1000).toInt() } ?: 0
        val finalStatus = if (s.connectedAt != null) CallStatus.COMPLETED else status
        ended[s.callId] = finalStatus
        scope.launch {
            repo.logCall(CallEntity(s.callId, s.peerKey, s.outgoing, startedAt, duration, finalStatus, video = s.video, groupId = s.groupId))
            if (!s.outgoing && finalStatus == CallStatus.MISSED) {
                if (s.group) {
                    notifier.showMissedCall(s.groupId!!, s.name, s.avatarPath, startedAt, group = true)
                } else {
                    notifier.showMissedCall(s.peerKey, s.name, s.avatarPath, startedAt, s.video)
                }
            }
        }
        _state.value = s.copy(phase = CallPhase.ENDED, endReason = reason)
        scope.launch {
            delay(1500)
            if (_state.value?.callId == s.callId) _state.value = null
        }
    }

    private suspend fun logMissed(peerKey: String, callId: String, video: Boolean) {
        val now = System.currentTimeMillis()
        repo.logCall(CallEntity(callId, peerKey, false, now, 0, CallStatus.MISSED, video = video))
        val contact = repo.getContact(peerKey)
        notifier.showMissedCall(peerKey, contact?.displayName() ?: repo.displayName(peerKey), contact?.avatarPath, now, video)
    }

    /** Besetzt, während ein Gruppenanruf hereinkam: zählt als verpasst. */
    private suspend fun logMissedGroup(peerKey: String, groupId: String, callId: String) {
        if (callId in ended) return
        ended[callId] = CallStatus.MISSED
        val now = System.currentTimeMillis()
        repo.logCall(CallEntity(callId, peerKey, false, now, 0, CallStatus.MISSED, groupId = groupId))
        val conv = repo.getConversation(groupId)
        notifier.showMissedCall(groupId, conv?.title ?: Strings.get(R.string.chat_group), conv?.avatarPath, now, group = true)
    }

    companion object {
        private const val TAG = "CallManager"
        private const val RING_TIMEOUT_MS = 45_000L
        /** Schlafendes Gegenüber per Push wecken: so lange auf die Verbindung warten. */
        private const val WAKE_TIMEOUT_MS = 25_000L
        /** So lange nach dem ersten Abriss wird ein neuer Weg gesucht (Netzwechsel, Funkloch). */
        private const val RECONNECT_GRACE_MS = 45_000L
        private const val RECONNECT_TONE_AFTER_MS = 2_000L
        private const val RECONNECT_TONE_INTERVAL_MS = 2_500L

        /** Höchstens so viele Teilnehmer (mit mir) – jeder schickt seinen Ton an jeden. */
        const val MAX_GROUP_CALL = 8

        /** Gruppen-Videoanruf: höchstens so viele (mit mir) – jeder schickt sein Bild an jeden, jeder dekodiert alle. */
        const val MAX_GROUP_VIDEO = 4

        /** So lange braucht der Sender, um von der Kamera auf den Bildschirm umzuschalten. */
        private const val SCREEN_SWITCH_MS = 300L
        private const val GROUP_TICK_MS = 1_000L

        /** Wer laut anderen im Anruf ist, sich aber so lange nicht meldet, gilt als nicht erreichbar. */
        private const val CONFIRM_TIMEOUT_MS = 20_000L
        private const val HEARTBEAT_TICKS = 30
        private const val ONGOING_CHECK_MS = 10_000L

        /** Ohne Lebenszeichen (alle 30 s) gilt ein fremder Gruppenanruf nach dieser Zeit als vorbei. */
        private const val ONGOING_TTL_MS = 75_000L
        private val GROUP_TYPES = setOf(CallSignal.INVITE, CallSignal.JOIN, CallSignal.PRESENT, CallSignal.LEAVE)
    }
}
