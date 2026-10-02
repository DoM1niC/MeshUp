package eu.threedns.meshup.call

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.util.Log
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
)

/**
 * Sprachanrufe von Gerät zu Gerät. Signalisierung und Ton laufen über die
 * bestehende Noise-verschlüsselte Verbindung — ein Anruf braucht daher eine
 * direkte Verbindung (WLAN oder Bluetooth), über weitergeleitete Umschläge geht
 * kein Echtzeit-Ton.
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
    private var timeoutJob: Job? = null
    private var reconnectJob: Job? = null
    private var routeJob: Job? = null
    private var ringback: ToneGenerator? = null
    private var startedAt = 0L

    init {
        engine.realtime = this
    }

    // ---------------------------------------------------------------- Bedienung

    /** Liefert eine Fehlermeldung oder null bei Erfolg. */
    fun startCall(peerKey: String): String? {
        if (_state.value != null) return Strings.get(R.string.call_error_already_in_call)
        val online = engine.isOnline(peerKey)
        // Nicht verbunden: per Push wecken und kurz auf die Verbindung warten.
        if (!online && !push.canWake(peerKey)) return Strings.get(R.string.call_error_no_direct_connection)
        val callId = UUID.randomUUID().toString()
        startedAt = System.currentTimeMillis()
        _state.value = CallState(callId, peerKey, "", null, outgoing = true, phase = CallPhase.CALLING, transport = engine.transportTo(peerKey))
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
        engine.sendCallSignal(peerKey, CallSignal(callId, CallSignal.OFFER))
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
        engine.sendCallSignal(s.peerKey, CallSignal(s.callId, CallSignal.ACCEPT))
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

    // ---------------------------------------------------------------- Netzwerk

    override fun onCallSignal(peerKey: String, signal: CallSignal) {
        scope.launch { handleSignal(peerKey, signal) }
    }

    override fun onCallAudio(peerKey: String, data: ByteArray) {
        val s = _state.value ?: return
        if (s.peerKey == peerKey) audio?.receive(data)
    }

    override fun onPeerLinkChanged(peerKey: String, connected: Boolean) {
        scope.launch {
            val s = _state.value ?: return@launch
            if (s.peerKey != peerKey || s.phase == CallPhase.ENDED) return@launch
            if (connected) {
                reconnectJob?.cancel()
                _state.update {
                    it?.copy(
                        phase = if (it.phase == CallPhase.RECONNECTING) CallPhase.CONNECTED else it.phase,
                        transport = engine.transportTo(peerKey),
                    )
                }
                return@launch
            }
            if (s.phase == CallPhase.CONNECTED) _state.update { it?.copy(phase = CallPhase.RECONNECTING) }
            reconnectJob?.cancel()
            reconnectJob = launch {
                delay(RECONNECT_GRACE_MS)
                if (!engine.isOnline(peerKey)) {
                    val connectedBefore = _state.value?.connectedAt != null
                    finish(if (connectedBefore) CallStatus.COMPLETED else CallStatus.FAILED, Strings.get(R.string.call_end_connection_lost))
                }
            }
        }
    }

    private suspend fun handleSignal(peerKey: String, signal: CallSignal) {
        val s = _state.value
        when (signal.type) {
            CallSignal.OFFER -> {
                if (s != null) {
                    if (s.callId != signal.callId) {
                        engine.sendCallSignal(peerKey, CallSignal(signal.callId, CallSignal.REJECT, CallSignal.REASON_BUSY))
                        // Der Anruf zählt trotzdem als verpasst.
                        logMissed(peerKey, signal.callId)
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
                    logMissed(peerKey, signal.callId)
                    return
                }
                startedAt = System.currentTimeMillis()
                val name = contact?.displayName() ?: repo.displayName(peerKey)
                _state.value = CallState(
                    callId = signal.callId,
                    peerKey = peerKey,
                    name = name,
                    avatarPath = contact?.avatarPath,
                    outgoing = false,
                    phase = CallPhase.INCOMING,
                    transport = engine.transportTo(peerKey),
                )
                engine.sendCallSignal(peerKey, CallSignal(signal.callId, CallSignal.RINGING))
                notifier.showIncomingCall(signal.callId, name, contact?.avatarPath)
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
                stopRingback()
                connect()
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
        }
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
        Log.i(TAG, "Anruf verbunden über ${engine.transportTo(s.peerKey)?.label}")
    }

    private fun startRouting() {
        router.start()
        routeJob?.cancel()
        routeJob = scope.launch {
            combine(router.current, router.available) { route, routes -> route to routes }.collect { (route, routes) ->
                _state.update { it?.copy(route = route, routes = routes) }
                updateProximity()
            }
        }
    }

    /** Bildschirm am Ohr ausschalten — nur wenn der Ton aus der Hörmuschel kommt. */
    private fun updateProximity() {
        val s = _state.value
        val active = s != null && s.phase in setOf(CallPhase.CALLING, CallPhase.RINGING, CallPhase.CONNECTED, CallPhase.RECONNECTING)
        if (active && s.route == AudioRoute.EARPIECE) screenLock.acquire() else screenLock.release()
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

    private fun finish(status: Int, reason: String) {
        val s = _state.value ?: return
        if (s.phase == CallPhase.ENDED) return
        timeoutJob?.cancel()
        reconnectJob?.cancel()
        routeJob?.cancel()
        stopRingback()
        audio?.stop()
        audio = null
        router.stop()
        screenLock.release()
        notifier.cancelIncomingCall()
        CallService.stop(context)

        val duration = s.connectedAt?.let { ((System.currentTimeMillis() - it) / 1000).toInt() } ?: 0
        val finalStatus = if (s.connectedAt != null) CallStatus.COMPLETED else status
        scope.launch {
            repo.logCall(CallEntity(s.callId, s.peerKey, s.outgoing, startedAt, duration, finalStatus))
            if (!s.outgoing && finalStatus == CallStatus.MISSED) {
                notifier.showMissedCall(s.peerKey, s.name, s.avatarPath, startedAt)
            }
        }
        _state.value = s.copy(phase = CallPhase.ENDED, endReason = reason)
        scope.launch {
            delay(1500)
            if (_state.value?.callId == s.callId) _state.value = null
        }
    }

    private suspend fun logMissed(peerKey: String, callId: String) {
        val now = System.currentTimeMillis()
        repo.logCall(CallEntity(callId, peerKey, false, now, 0, CallStatus.MISSED))
        val contact = repo.getContact(peerKey)
        notifier.showMissedCall(peerKey, contact?.displayName() ?: repo.displayName(peerKey), contact?.avatarPath, now)
    }

    companion object {
        private const val TAG = "CallManager"
        private const val RING_TIMEOUT_MS = 45_000L
        /** Schlafendes Gegenüber per Push wecken: so lange auf die Verbindung warten. */
        private const val WAKE_TIMEOUT_MS = 25_000L
        private const val RECONNECT_GRACE_MS = 15_000L
    }
}
