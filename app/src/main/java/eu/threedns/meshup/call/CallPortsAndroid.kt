package eu.threedns.meshup.call

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import eu.threedns.meshup.BuildConfig
import eu.threedns.meshup.audio.AudioRoute
import eu.threedns.meshup.audio.AudioRouter
import eu.threedns.meshup.audio.ProximityScreenLock
import eu.threedns.meshup.audio.RouteOption
import eu.threedns.meshup.audio.VoicePlayer
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.Outbox
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.db.CallEntity
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.GroupMemberEntity
import eu.threedns.meshup.data.db.NetDao
import eu.threedns.meshup.devices.DeviceLists
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.mesh.RealtimeHandler
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.protocol.CallSignal
import eu.threedns.meshup.networks.NetIds
import eu.threedns.meshup.networks.Networks
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.push.PushManager
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** [CallNet] der App: Verbindungen der MeshEngine, Zuordnung Gerät → Konto aus den Gerätelisten, Wecken per Push. */
class MeshCallNet(
    private val engine: MeshEngine,
    private val devices: DeviceLists,
    private val push: PushManager,
    /** Gespeicherte Fähigkeiten je Konto (contacts.features). */
    contactFeatures: Flow<Map<String, Int>>,
    scope: CoroutineScope,
    /** Anrufe über eine Bridge: gekoppelte Bridges, ob sie Anrufe führen (networks.Networks), Tunnel anfragen (RelayTransport). */
    private val bridges: (String) -> Boolean = { false },
    private val callMedia: (String) -> Boolean = { false },
    private val tunnel: (String) -> Unit = {},
) : CallNet {
    private val stored: StateFlow<Map<String, Int>> = contactFeatures.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, emptyMap())

    override val myDevice: String get() = engine.myKey
    override val myAccount: String get() = devices.local.accountId

    override fun attach(handler: RealtimeHandler) {
        engine.realtime = handler
    }

    override fun isOnline(device: String) = engine.isOnline(device)
    override fun transportTo(device: String): TransportKind? = engine.transportTo(device)
    override fun sendCallSignal(device: String, signal: CallSignal) = engine.sendCallSignal(device, signal)
    override fun sendCallAudio(device: String, data: ByteArray) = engine.sendCallAudio(device, data)
    override fun sendCallVideo(device: String, fragments: List<ByteArray>) = engine.sendCallVideo(device, fragments)
    override fun setCallPeers(devices: Set<String>) = engine.setCallPeers(devices)
    override fun accountOf(device: String) = devices.accountOf(device)
    override fun devicesOf(account: String) = devices.callDevicesOf(account)
    override fun featuresOf(device: String) = engine.helloOf(device)?.features ?: 0
    override fun accountFeatures(account: String) = stored.value[account] ?: 0
    override fun claimsAccount(device: String) = engine.helloOf(device)?.account != null && devices.accountOf(device) == device
    override fun canWake(device: String) = push.canWake(device)
    override suspend fun wakeNow(device: String) = push.wakeNow(device)
    override fun isBridge(device: String) = bridges(device)
    override fun supportsCallMedia(bridgeKey: String) = callMedia(bridgeKey)
    override fun requestLink(device: String) = tunnel(device)
}

/** [CallDirectory] der App: Kontakte, Gruppen und Anrufliste aus der Datenbank, Abgleich über die Outbox. */
class RepoCallDirectory(
    private val repo: ChatRepository,
    private val settings: SettingsRepository,
    private val outbox: Outbox,
    /** Netz-Chats und Kontakte im Netz (Anrufe über eine Bridge). */
    private val netDao: NetDao? = null,
    private val networks: Networks? = null,
) : CallDirectory {
    override suspend fun getContact(key: String): ContactEntity? = repo.getContact(key)
    override suspend fun displayName(key: String) = repo.displayName(key)
    override suspend fun getConversation(id: String): ConversationEntity? = repo.getConversation(id)
    override suspend fun members(groupId: String): List<GroupMemberEntity> = repo.members(groupId)
    override suspend fun logCall(call: CallEntity) = repo.logCall(call)
    override suspend fun getCall(id: String) = repo.getCall(id)

    override suspend fun shareCall(call: CallEntity) {
        // Anonyme Gruppen (Pseudonym) bleiben auf dem Gerät, das beigetreten ist – die anderen kennen sie nicht.
        if (call.groupId != null && repo.getConversation(call.groupId)?.selfKey != null) return
        runCatching {
            val ids = outbox.syncOwn(call.groupId ?: call.peerKey, OwnCalls.payload(call))
            if (ids.isNotEmpty()) outbox.announce(ids)
        }.onFailure { Log.w(TAG, "Anruf an die eigenen Geräte", it) }
    }

    override fun silenceUnknownCallers() = settings.settings.value.silenceUnknownCallers

    override fun videoQuality() = settings.settings.value.callVideoQuality

    override suspend fun netChat(bridgeKey: String, chatId: String): NetChatInfo? {
        val conv = repo.getConversation(NetIds.chat(bridgeKey, chatId))
            ?.takeIf { it.type == ConversationType.NETWORK && it.bridgeKey == bridgeKey } ?: return null
        val peer = conv.peerKey?.let { netDao?.extContact(it) }
        val name = conv.title?.takeIf { it.isNotBlank() } ?: peer?.name?.takeIf { it.isNotBlank() } ?: conv.peerKey?.let { repo.displayName(it) }
            ?: networkName(conv.network)
        return NetChatInfo(conv, name, peer?.avatarPath ?: conv.avatarPath)
    }

    override fun networkName(network: String?): String = networks?.displayName(network) ?: super.networkName(network)

    private companion object {
        const val TAG = "CallManager"
    }
}

/**
 * [CallPlatform] der App: Benachrichtigungen, Vordergrunddienst, Tonweg, Töne, Mikrofon, Kamera und Bildschirm – und die
 * Anmeldung der Anrufe bei Android ([SystemCalls]). Den Tonweg führt Android, sobald der Anruf dort angemeldet ist; ohne
 * Anmeldung der [AudioRouter]. Steht die Anmeldung noch aus oder läuft sie, wartet der Tonweg auf ihr Ergebnis – nie beide
 * nebeneinander. Die Anrufansicht sieht davon nur [route] und [routes].
 */
class AndroidCallPlatform(
    private val context: Context,
    private val notifier: Notifier,
    private val voicePlayer: VoicePlayer,
) : CallPlatform {
    private val router = AudioRouter(context)
    private val systemCalls = SystemCalls(context, BuildConfig.SYSTEM_CALLS)
    private val screenLock = ProximityScreenLock(context)
    private val ringbackTone = RingbackTone()
    private var beeper: ToneGenerator? = null
    private val audioManager = context.getSystemService(AudioManager::class.java)

    /** Audiofokus des Anrufs, solange der AudioRouter den Tonweg führt – mit Anmeldung bei Android holt ihn Telecom. */
    private var focus: AudioFocusRequest? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _route = MutableStateFlow(AudioRoute.EARPIECE)
    private val _routes = MutableStateFlow<List<RouteOption>>(emptyList())

    /** Ein Anruf hält gerade den Tonweg ([startRouting] bis [stopRouting]). */
    private var routing = false

    /** Gewünschter Tonweg: anfangs der vom CallManager, dann die Wahl in der Anrufansicht – geht beim Wechsel mit. */
    private var chosen: AudioRoute? = null

    /** Angemeldeter Anruf, über den der Tonweg gerade läuft; null = AudioRouter (bzw. noch keiner, siehe [own]). */
    private var system: SystemCalls.Session? = null

    /** Der AudioRouter führt den Tonweg. Weder er noch [system]: Die Anmeldung bei Android läuft noch. */
    private var own = false

    /** Frist, in der die Anmeldung bei Android beginnen darf, bevor der AudioRouter den Tonweg nimmt ([startRouting]). */
    private var grace: Job? = null
    private var mirror: Job? = null

    init {
        // Android führt den Anruf jetzt (bzw. nicht mehr, bzw. die Anmeldung ist gescheitert): Tonweg dorthin bzw. zum AudioRouter.
        scope.launch { combine(systemCalls.ready, systemCalls.pending) { _, _ -> }.collect { onSystemChange() } }
    }

    override fun text(id: Int, vararg args: Any): String = Strings.get(id, *args)

    override fun toast(id: Int) {
        Toast.makeText(context, Strings.get(id), Toast.LENGTH_LONG).show()
    }

    override fun hasPermission(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    override fun startService() = CallService.start(context)
    override fun stopService() = CallService.stop(context)
    override fun stopVoicePlayback() = voicePlayer.stop()

    override fun showIncomingCall(callId: String, name: String, avatarPath: String?, video: Boolean, text: String?) =
        notifier.showIncomingCall(callId, name, avatarPath, video, text)

    override fun cancelIncomingCall() = notifier.cancelIncomingCall()

    override fun showMissedCall(key: String, name: String, avatarPath: String?, time: Long, video: Boolean, group: Boolean, blocked: Boolean) =
        notifier.showMissedCall(key, name, avatarPath, time, video, group, blocked = blocked)

    override fun cancelMissedCall(key: String) = notifier.cancelMissedCall(key)

    override val route: StateFlow<AudioRoute> = _route.asStateFlow()
    override val routes: StateFlow<List<RouteOption>> = _routes.asStateFlow()

    override fun startRouting(preferred: AudioRoute?) {
        routing = true
        chosen = preferred
        val session = systemCalls.ready.value
        grace?.cancel()
        grace = null
        when {
            session != null -> routeViaSystem(session)
            own -> routeViaRouter()
            // Die Anmeldung läuft oder beginnt gleich (ausgehend erst, wenn der Name da ist – einen Augenblick nach dem Tonweg):
            // Android übernimmt mit ihr Modus und Gerät. Finge der AudioRouter jetzt an und gäbe gleich wieder ab, käme er Android
            // in die Quere – mit Headset baute er sogar dessen Verbindung auf und wieder ab. Eingehend ist längst angemeldet.
            systemCalls.pending.value -> Log.i(TAG, "Tonweg wartet auf die Anmeldung bei Android")
            systemCalls.available -> {
                Log.i(TAG, "Tonweg wartet auf die Anmeldung bei Android")
                grace = scope.launch {
                    delay(SYSTEM_GRACE_MS)
                    grace = null
                    onSystemChange()
                }
            }
            else -> routeViaRouter()
        }
        // Bis der Gesprächston läuft, hält die (stille) Wiedergabe Kommunikationsmodus und Tonweg – siehe RingbackTone.
        ringbackTone.start()
    }

    override fun stopRouting() {
        routing = false
        chosen = null
        mirror?.cancel()
        mirror = null
        system = null
        own = false
        grace?.cancel()
        grace = null
        // Der nächste Anruf beginnt nicht mit dem Stand dieses Anrufs (etwa „Lautsprecher“), bis sein Tonweg feststeht.
        _route.value = AudioRoute.EARPIECE
        _routes.value = emptyList()
        ringbackTone.stop()
        router.stop()
        abandonFocus()
        beeper?.release()
        beeper = null
    }

    override fun selectRoute(route: AudioRoute) {
        chosen = route
        val session = system
        if (session != null) session.select(route) else router.select(route)
    }

    override fun headsetConnected() = router.headsetConnected()

    private fun onSystemChange() {
        if (!routing) return
        val session = systemCalls.ready.value
        when {
            session != null -> if (session !== system) routeViaSystem(session)
            // Noch unterwegs: weiter warten (bzw. der AudioRouter führt schon, weil die Anmeldung erst danach begann).
            systemCalls.pending.value -> Unit
            // Sie beginnt gleich ([grace]).
            grace != null -> Unit
            // Nicht (mehr) angemeldet, gescheitert oder gar nicht erst begonnen: selbst führen.
            !own -> routeViaRouter()
        }
    }

    /** Android führt den Tonweg: den eigenen abgeben (Modus, Gerät) und Androids Stand anzeigen. */
    private fun routeViaSystem(session: SystemCalls.Session) {
        system = session
        own = false
        grace?.cancel()
        grace = null
        router.stop()
        // Ab jetzt hält Android den Fokus für den Anruf.
        abandonFocus()
        mirror?.cancel()
        mirror = scope.launch {
            combine(session.endpoint, session.endpoints) { endpoint, list -> endpoint to list }.collect { (endpoint, list) ->
                _routes.value = SystemCalls.options(list)
                SystemCalls.routeOf(endpoint)?.let { _route.value = it }
            }
        }
        chosen?.let { session.select(it) }
        Log.i(TAG, "Tonweg über Android")
    }

    /** Ohne Anmeldung (bzw. nicht mehr): der AudioRouter wie bisher. */
    private fun routeViaRouter() {
        val wasSystem = system != null
        system = null
        own = true
        grace?.cancel()
        grace = null
        mirror?.cancel()
        mirror = scope.launch {
            combine(router.current, router.available) { current, list -> current to list }.collect { (current, list) ->
                _routes.value = list
                _route.value = current
            }
        }
        router.start(chosen ?: if (wasSystem) _route.value else null)
        requestFocus()
    }

    /**
     * Ohne Anmeldung bei Android (Gerät ohne Telecom, Anmeldung gescheitert) meldet niemand den Anruf als Tonquelle an:
     * Musik – auch die aus MeshUp – liefe im Gespräch weiter. Vorübergehender Fokus hält sie an; danach spielt sie weiter.
     */
    private fun requestFocus() {
        if (focus != null) return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            // Der Anruf läuft weiter, auch wenn eine andere App den Fokus nimmt.
            .setOnAudioFocusChangeListener { }
            .build()
        focus = request
        runCatching { audioManager.requestAudioFocus(request) }.onFailure { Log.w(TAG, "Audiofokus: ${it.message}") }
    }

    private fun abandonFocus() {
        focus?.let { request -> runCatching { audioManager.abandonAudioFocusRequest(request) } }
        focus = null
    }

    override fun startSystemCall(call: SystemCall, events: SystemCallEvents) = systemCalls.start(call, events)
    override fun activateSystemCall(callId: String) = systemCalls.activate(callId)
    override fun resumeSystemCall(callId: String, done: (Boolean) -> Unit) = systemCalls.resume(callId, done)
    override fun endSystemCall(callId: String, missed: Boolean) = systemCalls.end(callId, missed)

    override fun proximityLock(on: Boolean) {
        if (on) screenLock.acquire() else screenLock.release()
    }

    override fun ringback(on: Boolean) {
        if (on) ringbackTone.start()
        ringbackTone.ringing = on
    }

    override fun reconnectBeep() {
        val tone = beeper ?: runCatching { ToneGenerator(AudioManager.STREAM_VOICE_CALL, 40) }.getOrNull()?.also { beeper = it } ?: return
        tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 300)
    }

    override fun videoRequestAlert() {
        // Anklopf-Ton über den Weg des Gesprächs (Hörmuschel, Lautsprecher, Headset) …
        val tone = beeper ?: runCatching { ToneGenerator(AudioManager.STREAM_VOICE_CALL, 40) }.getOrNull()?.also { beeper = it }
        tone?.startTone(ToneGenerator.TONE_SUP_CALL_WAITING, VIDEO_REQUEST_ALERT_MS)
        // … und kurz vibrieren, falls das Handy gerade nicht am Ohr ist.
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            context.getSystemService(Vibrator::class.java)
        }
        runCatching { vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 180, 120, 180), -1)) }
    }

    override fun answerInCallScreen() {
        runCatching { context.startActivity(CallActivity.intent(context, CallActivity.ACTION_ANSWER)) }
            .onFailure { Log.w(TAG, "Anrufansicht nicht zu öffnen: ${it.message}") }
    }

    override fun newAudio(send: (ByteArray) -> Unit): CallAudio {
        // Ab jetzt hält der Gesprächston den Modus; seine Wiedergabe soll den Weg für Sprache bekommen, nicht das Freizeichen.
        ringbackTone.stop()
        return CallAudio(send)
    }

    override fun newVideoSender(sendFrame: (List<ByteArray>) -> Boolean, onFailure: () -> Unit, onScreenEnded: () -> Unit) =
        VideoSender(sendFrame = sendFrame, onFailure = onFailure, onScreenEnded = onScreenEnded)

    override fun newVideoReceiver(sendSignal: (Int) -> Unit, onFailure: () -> Unit) = VideoReceiver(sendSignal = sendSignal, onFailure = onFailure)

    override fun startScreen(sender: VideoSender, resultCode: Int, data: Intent): Boolean {
        val manager = context.getSystemService(MediaProjectionManager::class.java)
        val projection = runCatching { manager.getMediaProjection(resultCode, data) }
            .onFailure { Log.w(TAG, "Bildschirmaufnahme nicht möglich: ${it.message}") }
            .getOrNull() ?: return false
        val metrics = context.resources.displayMetrics
        sender.startScreen(projection, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
        return true
    }

    private companion object {
        const val TAG = "CallManager"

        /**
         * So lange darf die Anmeldung bei Android nach dem Beginn des Tonwegs auf sich warten lassen (Name aus den Kontakten,
         * erster Kontakt zu Telecom) – auf dem A063 rund 60 ms. Danach führt der AudioRouter, bis sie doch noch kommt.
         */
        const val SYSTEM_GRACE_MS = 800L

        /** Anklopf-Ton, wenn das Gegenüber zu Video wechseln möchte. */
        const val VIDEO_REQUEST_ALERT_MS = 700
    }
}
