package eu.threedns.meshup.call

import android.Manifest
import android.content.Context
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

enum class CallPhase { CALLING, RINGING, INCOMING, CONNECTED, RECONNECTING, ENDED }

data class CallState(
    val callId: String,
    val peerKey: String,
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
) {
    /** Kein Video über Bluetooth — dafür ist die Verbindung zu langsam. */
    val videoBlocked: Boolean get() = video && transport == TransportKind.BLUETOOTH
}

/**
 * Sprach- und Videoanrufe von Gerät zu Gerät. Signalisierung, Ton und Bild laufen über die
 * bestehende Noise-verschlüsselte Verbindung (WLAN, Bluetooth oder Mesh-Node) — über
 * weitergeleitete Umschläge geht nichts in Echtzeit.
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

    /** Bild eines Videoanrufs; null bei Sprachanrufen. */
    @Volatile var video: CallVideo? = null
        private set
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

    /** Anrufbildschirm sichtbar — nur dann laufen Kamera und Bild. */
    private var uiVisible = false

    /** Zuletzt an die Gegenseite gemeldet: sendet die eigene Kamera? null = noch nichts gemeldet. */
    private var cameraAnnounced: Boolean? = null

    /** Zuletzt im Vordergrunddienst angemeldet: mit Kamera? */
    private var serviceCamera = false

    init {
        engine.realtime = this
        // Verbindungsüberwachung, Kamera, Senden und Vordergrunddienst folgen jeder Zustandsänderung.
        scope.launch {
            _state.collect { s ->
                engine.setCallPeer(s?.takeIf { it.phase != CallPhase.ENDED }?.peerKey)
                updateVideo()
            }
        }
    }

    // ---------------------------------------------------------------- Bedienung

    /** Liefert eine Fehlermeldung oder null bei Erfolg. */
    fun startCall(peerKey: String, video: Boolean = false): String? {
        if (_state.value != null) return Strings.get(R.string.call_error_already_in_call)
        val online = engine.isOnline(peerKey)
        // Nicht verbunden: per Push wecken und kurz auf die Verbindung warten.
        if (!online && !push.canWake(peerKey)) return Strings.get(R.string.call_error_no_direct_connection)
        val callId = UUID.randomUUID().toString()
        startedAt = System.currentTimeMillis()
        if (video) this.video = newVideo(peerKey, callId)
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
        )
        scope.launch { fillContact(peerKey) }
        voicePlayer.stop()
        CallService.start(context)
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

    fun accept() {
        val s = _state.value ?: return
        if (s.phase != CallPhase.INCOMING) return
        notifier.cancelIncomingCall()
        engine.sendCallSignal(s.peerKey, CallSignal(s.callId, CallSignal.ACCEPT, video = s.video))
        voicePlayer.stop()
        startRouting()
        connect()
        CallService.start(context)
    }

    fun decline() {
        val s = _state.value ?: return
        if (s.phase != CallPhase.INCOMING) return
        engine.sendCallSignal(s.peerKey, CallSignal(s.callId, CallSignal.REJECT, CallSignal.REASON_DECLINED))
        finish(CallStatus.DECLINED, Strings.get(R.string.call_end_declined))
    }

    fun hangUp() {
        val s = _state.value ?: return
        when (s.phase) {
            CallPhase.INCOMING -> decline()
            CallPhase.ENDED -> Unit
            else -> {
                engine.sendCallSignal(s.peerKey, CallSignal(s.callId, CallSignal.END))
                val connected = s.connectedAt != null
                finish(if (connected) CallStatus.COMPLETED else CallStatus.MISSED, Strings.get(R.string.call_ended))
            }
        }
    }

    fun toggleMute() {
        val muted = !(_state.value?.muted ?: return)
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
        video?.requestKeyframe()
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
        video?.setVisible(visible)
        updateVideo()
    }

    /** Sollte der Vordergrunddienst gerade die Kamera mit anmelden? */
    fun cameraInUse(): Boolean {
        val s = _state.value ?: return false
        return s.video && s.cameraOn && !s.videoBlocked && hasCameraPermission() &&
            s.phase in setOf(CallPhase.CALLING, CallPhase.RINGING, CallPhase.CONNECTED, CallPhase.RECONNECTING)
    }

    // ---------------------------------------------------------------- Netzwerk

    override fun onCallSignal(peerKey: String, signal: CallSignal) {
        scope.launch { handleSignal(peerKey, signal) }
    }

    override fun onCallAudio(peerKey: String, data: ByteArray) {
        val s = _state.value ?: return
        if (s.peerKey == peerKey) audio?.receive(data)
    }

    override fun onCallVideo(peerKey: String, data: ByteArray) {
        val s = _state.value ?: return
        if (s.peerKey == peerKey) video?.receive(data)
    }

    /**
     * Verbindung zur Gegenseite neu da oder weg (abgerissen bzw. hängt). Bei einem Netzwechsel baut die
     * Engine sofort einen neuen Weg auf; so lange zeigt der Anruf „Verbindung wird wiederhergestellt“.
     */
    override fun onPeerLinkChanged(peerKey: String, connected: Boolean) {
        scope.launch {
            val s = _state.value ?: return@launch
            if (s.peerKey != peerKey || s.phase == CallPhase.ENDED) return@launch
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
                    video?.onNewPath()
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
            s.connectedAt != null -> video?.requestKeyframe()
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
        if (_state.value?.phase != CallPhase.RECONNECTING || reconnectTone?.isActive == true) return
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
                startedAt = System.currentTimeMillis()
                val name = contact?.displayName() ?: repo.displayName(peerKey)
                if (signal.video) video = newVideo(peerKey, signal.callId)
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
                video?.remoteStopped()
                _state.update { it?.copy(remoteCameraOn = false, remotePaused = signal.reason == CallSignal.REASON_PAUSED) }
            }
            CallSignal.KEYFRAME -> if (s != null && s.callId == signal.callId) video?.requestKeyframe()
            CallSignal.VIDEO_SLOW -> if (s != null && s.callId == signal.callId) video?.onRemoteSlow()
            CallSignal.RESUME -> onResume(peerKey, signal)
        }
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
        val callAudio = CallAudio { packet -> engine.sendCallAudio(s.peerKey, packet) }
        audio = callAudio
        callAudio.muted = s.muted
        callAudio.start()
        _state.update { it?.copy(phase = CallPhase.CONNECTED, connectedAt = System.currentTimeMillis()) }
        updateProximity()
        Log.i(TAG, "Anruf verbunden über ${engine.transportTo(s.peerKey)?.label}" + if (s.video) " (Video)" else "")
    }

    private fun newVideo(peerKey: String, callId: String) = CallVideo(
        sendFrame = { packets -> engine.sendCallVideo(peerKey, packets) },
        sendSignal = { type -> engine.sendCallSignal(peerKey, CallSignal(callId, type)) },
        onFailure = { sending -> scope.launch { onVideoFailure(callId, sending) } },
    ).also { it.setVisible(uiVisible) }

    /** Kein Encoder (dann ohne eigenes Bild weiter) bzw. kein Decoder funktioniert. */
    private fun onVideoFailure(callId: String, sending: Boolean) {
        val s = _state.value ?: return
        if (s.callId != callId || !s.video) return
        if (sending && s.cameraOn) _state.update { it?.copy(cameraOn = false) }
        toast(R.string.video_unavailable)
    }

    private fun releaseVideo() {
        video?.release()
        video = null
        cameraAnnounced = null
    }

    /**
     * Kamera-Senden an den Zustand anpassen: nur verbunden, mit Kamera, mit sichtbarem
     * Anrufbildschirm und nicht über Bluetooth. Änderungen erfährt die Gegenseite per
     * VIDEO_ON/VIDEO_OFF; der Vordergrunddienst meldet die Kamera an bzw. ab.
     */
    private fun updateVideo() {
        val s = _state.value
        val camera = cameraInUse()
        if (camera != serviceCamera && s != null && s.phase != CallPhase.ENDED) {
            serviceCamera = camera
            CallService.start(context)
        }
        val v = video ?: return
        if (s == null) return
        val profile = if (s.video) VideoProfile.forTransport(s.transport) else null
        v.setProfile(profile)
        val connected = s.phase == CallPhase.CONNECTED
        val sending = connected && camera && uiVisible && profile != null
        v.setSending(sending)
        if (connected && cameraAnnounced != sending) {
            cameraAnnounced = sending
            val reason = if (s.cameraOn && hasCameraPermission()) CallSignal.REASON_PAUSED else CallSignal.REASON_CAMERA_OFF
            engine.sendCallSignal(s.peerKey, CallSignal(s.callId, if (sending) CallSignal.VIDEO_ON else CallSignal.VIDEO_OFF, reason))
        }
    }

    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun startRouting() {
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
        if (active && !s.video && s.route == AudioRoute.EARPIECE) screenLock.acquire() else screenLock.release()
    }

    private fun startRingback() {
        if (ringback != null) return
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
        stopRingback()
        offered = false
        audio?.stop()
        audio = null
        releaseVideo()
        serviceCamera = false
        router.stop()
        screenLock.release()
        notifier.cancelIncomingCall()
        CallService.stop(context)

        val duration = s.connectedAt?.let { ((System.currentTimeMillis() - it) / 1000).toInt() } ?: 0
        val finalStatus = if (s.connectedAt != null) CallStatus.COMPLETED else status
        ended[s.callId] = finalStatus
        scope.launch {
            repo.logCall(CallEntity(s.callId, s.peerKey, s.outgoing, startedAt, duration, finalStatus, video = s.video))
            if (!s.outgoing && finalStatus == CallStatus.MISSED) {
                notifier.showMissedCall(s.peerKey, s.name, s.avatarPath, startedAt, s.video)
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

    companion object {
        private const val TAG = "CallManager"
        private const val RING_TIMEOUT_MS = 45_000L
        /** Schlafendes Gegenüber per Push wecken: so lange auf die Verbindung warten. */
        private const val WAKE_TIMEOUT_MS = 25_000L
        /** So lange nach dem ersten Abriss wird ein neuer Weg gesucht (Netzwechsel, Funkloch). */
        private const val RECONNECT_GRACE_MS = 45_000L
        private const val RECONNECT_TONE_AFTER_MS = 2_000L
        private const val RECONNECT_TONE_INTERVAL_MS = 2_500L
    }
}
