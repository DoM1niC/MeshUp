package eu.threedns.meshup.call

import android.content.Intent
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.AudioRoute
import eu.threedns.meshup.audio.RouteOption
import eu.threedns.meshup.data.db.CallEntity
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.GroupMemberEntity
import eu.threedns.meshup.mesh.RealtimeHandler
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.protocol.CallSignal
import eu.threedns.meshup.mesh.protocol.Hello
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestDispatcher

/**
 * Simulierte Engine für Anruf-Tests (Mehrgeräte Phase 6, Risiko R7): Geräte mit Konten und Gerätelisten, direkte
 * Verbindungen, die man auf- und abbaut, Push zum Wecken und ein Protokoll aller Signale. Auf jedem Gerät läuft der echte
 * [CallManager] – nur Netz, Datenbank und Android sind nachgebildet. Signale kommen wie über eine Verbindung der Reihe nach
 * und erst beim nächsten Schritt des Test-Dispatchers an.
 */
class SimCallNetwork(val dispatcher: TestDispatcher) {
    val phones = LinkedHashMap<String, SimPhone>()
    private val links = HashSet<Set<String>>()

    /** Konto → Geräte laut (geprüfter) Liste, D0 = Konto zuerst. Ohne Eintrag hat ein Konto nur sich selbst. */
    private val lists = HashMap<String, List<String>>()

    /** Alle Signale: „Anna B→Carl: ACCEPT“ usw. */
    val trace = mutableListOf<String>()

    /** Dieselben Signale vollständig: (Absender-Gerät, Empfänger-Gerät, Signal). */
    val sent = mutableListOf<Triple<String, String, CallSignal>>()

    /** Tonpakete: Absender-Gerät → Empfänger-Gerät. */
    val audio = mutableListOf<Pair<String, String>>()

    /** Fehler in den Koroutinen der Geräte – ein Test endet mit einer leeren Liste. */
    val errors = mutableListOf<Throwable>()

    private val scope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineExceptionHandler { _, e -> errors += e })

    /** Was beim Wecken passiert (Standard: nach 2 s verbunden mit dem, der weckt). */
    var onWake: (target: SimPhone, by: SimPhone) -> Unit = { target, by -> scope.launch { delay(2_000); link(target, by) } }

    fun phone(name: String, device: String, account: String = device, features: Int = Hello.FEATURES): SimPhone {
        val p = SimPhone(this, name, device, account, features)
        phones[device] = p
        p.start()
        return p
    }

    /** Geräteliste eines Kontos (alle Geräte kennen sie – wie Kontakte nach dem Abgleich der Listen). */
    fun list(account: String, vararg devices: String) {
        lists[account] = devices.toList()
    }

    fun accountOf(device: String): String = lists.entries.firstOrNull { device in it.value }?.key ?: device
    fun devicesOf(account: String): List<String> = lists[account] ?: listOf(account)

    fun linked(a: String, b: String) = setOf(a, b) in links

    fun link(a: SimPhone, b: SimPhone) {
        if (!links.add(setOf(a.device, b.device))) return
        a.handler?.onPeerLinkChanged(b.device, true)
        b.handler?.onPeerLinkChanged(a.device, true)
    }

    fun unlink(a: SimPhone, b: SimPhone) {
        if (!links.remove(setOf(a.device, b.device))) return
        a.handler?.onPeerLinkChanged(b.device, false)
        b.handler?.onPeerLinkChanged(a.device, false)
    }

    /** Alle mit allen verbinden (wie im selben WLAN). */
    fun linkAll(vararg ps: SimPhone) {
        for (i in ps.indices) for (j in i + 1 until ps.size) link(ps[i], ps[j])
    }

    internal fun send(from: SimPhone, to: String, signal: CallSignal): Boolean {
        val target = phones[to] ?: return false
        if (!linked(from.device, to)) return false
        trace += "${from.name}→${target.name}: ${describe(signal)}"
        sent += Triple(from.device, to, signal)
        scope.launch { if (linked(from.device, to)) target.handler?.onCallSignal(from.device, signal) }
        return true
    }

    internal fun sendAudio(from: SimPhone, to: String, data: ByteArray): Boolean {
        val target = phones[to] ?: return false
        if (!linked(from.device, to)) return false
        audio += from.device to to
        target.handler?.onCallAudio(from.device, data)
        return true
    }

    internal fun wake(target: String, by: SimPhone) {
        phones[target]?.let { onWake(it, by) }
    }

    /** Signale von [from] an [to], kurz beschrieben. */
    fun signals(from: SimPhone, to: SimPhone): List<String> = trace.filter { it.startsWith("${from.name}→${to.name}: ") }.map { it.substringAfter(": ") }

    fun close() {
        phones.values.forEach { it.close() }
        scope.cancel()
    }

    companion object {
        private val TYPES = mapOf(
            CallSignal.OFFER to "OFFER", CallSignal.RINGING to "RINGING", CallSignal.ACCEPT to "ACCEPT", CallSignal.REJECT to "REJECT",
            CallSignal.END to "END", CallSignal.VIDEO_ON to "VIDEO_ON", CallSignal.VIDEO_OFF to "VIDEO_OFF", CallSignal.KEYFRAME to "KEYFRAME",
            CallSignal.VIDEO_SLOW to "VIDEO_SLOW", CallSignal.RESUME to "RESUME", CallSignal.INVITE to "INVITE", CallSignal.JOIN to "JOIN",
            CallSignal.PRESENT to "PRESENT", CallSignal.LEAVE to "LEAVE", CallSignal.DEVICE_STATE to "DEVICE_STATE",
            CallSignal.VIDEO_REQUEST to "VIDEO_REQUEST", CallSignal.VIDEO_ACCEPT to "VIDEO_ACCEPT", CallSignal.VIDEO_DECLINE to "VIDEO_DECLINE",
            CallSignal.HOLD to "HOLD", CallSignal.UNHOLD to "UNHOLD",
        )

        fun describe(signal: CallSignal): String {
            val type = TYPES[signal.type] ?: "TYPE${signal.type}"
            val reason = when {
                signal.type == CallSignal.END && signal.reason == CallSignal.REASON_ELSEWHERE -> " elsewhere"
                signal.type == CallSignal.END && signal.reason == CallSignal.REASON_DECLINED_ELSEWHERE -> " declined-elsewhere"
                signal.type == CallSignal.END && signal.reason == CallSignal.REASON_BUSY -> " busy"
                signal.type == CallSignal.REJECT && signal.reason == CallSignal.REASON_BUSY -> " busy"
                signal.type == CallSignal.DEVICE_STATE && signal.reason == CallSignal.DEVICE_BUSY -> " busy"
                signal.type == CallSignal.DEVICE_STATE && signal.reason == CallSignal.DEVICE_DECLINED -> " declined"
                signal.type == CallSignal.DEVICE_STATE -> " idle"
                signal.reason == CallSignal.REASON_NET_FAILED && (signal.type == CallSignal.END || signal.type == CallSignal.REJECT) -> " net-failed"
                signal.reason == CallSignal.REASON_NET_UNAVAILABLE && (signal.type == CallSignal.END || signal.type == CallSignal.REJECT) -> " net-unavailable"
                signal.reason == CallSignal.REASON_NO_ANSWER && signal.type == CallSignal.END -> " no-answer"
                signal.type == CallSignal.VIDEO_DECLINE && signal.reason == CallSignal.UPGRADE_DECLINED -> " declined"
                signal.type == CallSignal.VIDEO_DECLINE && signal.reason == CallSignal.UPGRADE_WITHDRAWN -> " withdrawn"
                signal.type == CallSignal.VIDEO_DECLINE && signal.reason == CallSignal.UPGRADE_EXPIRED -> " expired"
                else -> ""
            }
            // Netz-Anrufe: mit Bezug auf den Netz-Chat.
            return type + reason + if (signal.net != null) " [net]" else ""
        }
    }
}

/** Beginn der simulierten Zeit (irgendwann 2026). */
private const val START = 1_790_000_000_000L

/** Ein simuliertes Gerät mit echtem [CallManager]: zugleich sein [CallNet]. */
class SimPhone(
    private val sim: SimCallNetwork,
    val name: String,
    val device: String,
    val account: String,
    /** Hello-Fähigkeiten dieses Geräts. */
    var features: Int,
) : CallNet {
    val dir = MemoryCallDirectory()
    val platform = FakeCallPlatform()
    private val scope = CoroutineScope(SupervisorJob() + sim.dispatcher + CoroutineExceptionHandler { _, e -> sim.errors += e })
    lateinit var calls: CallManager
        private set
    internal var handler: RealtimeHandler? = null

    /** Per Push weckbar. */
    var pushable = false

    /** Wen dieses Gerät geweckt hat. */
    val woke = mutableListOf<String>()

    /** Geräte, die der CallManager gerade eng beobachtet. */
    var callPeers: Set<String> = emptySet()
        private set

    /** Gespeicherte Fähigkeiten anderer Konten (wie contacts.features). */
    val knownFeatures = HashMap<String, Int>()

    /** false = kennt keine Gerätelisten, wie eine Version vor den Mehrgeräten: jedes Konto ist genau ein Gerät. */
    var knowsLists = true

    fun start() {
        calls = CallManager(this, dir, platform, scope, clock = { START + sim.dispatcher.scheduler.currentTime })
    }

    fun close() = scope.cancel()

    val state: CallState? get() = calls.state.value
    val phase: CallPhase? get() = state?.phase

    override val myDevice: String get() = device
    override val myAccount: String get() = account

    override fun attach(handler: RealtimeHandler) {
        this.handler = handler
    }

    override fun isOnline(device: String) = sim.linked(this.device, device)
    override fun transportTo(device: String): TransportKind? = if (isOnline(device)) TransportKind.LAN else null
    override fun sendCallSignal(device: String, signal: CallSignal) = sim.send(this, device, signal)
    override fun sendCallAudio(device: String, data: ByteArray) = sim.sendAudio(this, device, data)
    override fun sendCallVideo(device: String, fragments: List<ByteArray>) = isOnline(device)

    override fun setCallPeers(devices: Set<String>) {
        callPeers = devices
    }

    override fun accountOf(device: String) = if (knowsLists) sim.accountOf(device) else device
    override fun devicesOf(account: String) = if (knowsLists) sim.devicesOf(account) else listOf(account)
    override fun featuresOf(device: String) = if (isOnline(device)) sim.phones[device]?.features ?: 0 else 0
    override fun accountFeatures(account: String) = knownFeatures[account] ?: 0
    override fun claimsAccount(device: String) = false
    override fun canWake(device: String) = sim.phones[device]?.pushable == true

    override suspend fun wakeNow(device: String): Boolean {
        woke += device
        sim.wake(device, this)
        return true
    }

    /** Gekoppelte Bridges (Anrufe über ein Netz) und die, die Anrufe führen (call.v2). */
    val bridges = HashSet<String>()
    val callBridges = HashSet<String>()

    /** Wen der CallManager um eine Verbindung gebeten hat (Tunnel zur Bridge) – und was dann geschieht. */
    val linkRequests = mutableListOf<String>()
    var onRequestLink: (String) -> Unit = {}

    override fun isBridge(device: String) = device in bridges
    override fun supportsCallMedia(bridgeKey: String) = bridgeKey in callBridges

    override fun requestLink(device: String) {
        linkRequests += device
        onRequestLink(device)
    }
}

/** Kontakte, Gruppen und Anrufliste im RAM. */
class MemoryCallDirectory : CallDirectory {
    val contacts = HashMap<String, ContactEntity>()
    val conversations = HashMap<String, ConversationEntity>()
    val groupMembers = HashMap<String, List<GroupMemberEntity>>()

    /** Anrufliste (ID → Eintrag), wie sie zuletzt geschrieben wurde. */
    val log = LinkedHashMap<String, CallEntity>()

    /** Was an die anderen eigenen Geräte ging. */
    val shared = mutableListOf<CallEntity>()

    /** Abgleich an die anderen eigenen Geräte (im Test: direkt dort übernehmen). */
    var onShare: (CallEntity) -> Unit = {}
    var silence = false

    fun contact(key: String, name: String, saved: Boolean = true) {
        contacts[key] = ContactEntity(key = key, name = name, saved = saved, createdAt = 1)
    }

    fun group(id: String, title: String, members: List<String>) {
        conversations[id] = ConversationEntity(id = id, type = ConversationType.GROUP, title = title, createdAt = 1, lastActivity = 1)
        groupMembers[id] = members.map { GroupMemberEntity(id, it, "", admin = false) }
    }

    override suspend fun getContact(key: String) = contacts[key]
    override suspend fun displayName(key: String) = contacts[key]?.name ?: ("~" + key.take(8))
    override suspend fun getConversation(id: String) = conversations[id]
    override suspend fun members(groupId: String) = groupMembers[groupId].orEmpty()

    /** Wie ChatRepository.logCall: nichts wird schlechter ([OwnCalls.logged]). */
    override suspend fun logCall(call: CallEntity): CallEntity = OwnCalls.logged(log[call.id], call).also { log[call.id] = it }

    override suspend fun getCall(id: String) = log[id]

    override suspend fun shareCall(call: CallEntity) {
        shared += call
        onShare(call)
    }

    override fun silenceUnknownCallers() = silence

    /** Netz-Chats für Anrufe über eine Bridge: (Bridge, Chat-ID im Gateway) → Chat mit Name und Bild des Gegenübers. */
    val netChats = HashMap<Pair<String, String>, NetChatInfo>()

    override suspend fun netChat(bridgeKey: String, chatId: String) = netChats[bridgeKey to chatId]

    override fun networkName(network: String?) = if (network == "whatsapp") "WhatsApp" else super.networkName(network)
}

/** Android-Seite zum Nachsehen: was klingelt, was als verpasst gemeldet wird, welche Texte. */
class FakeCallPlatform : CallPlatform {
    /** Anruf-ID, für die gerade die Benachrichtigung „eingehender Anruf“ steht. */
    var incoming: String? = null
        private set

    /** Verpasste Anrufe (Konto bzw. Gruppe), wie gemeldet. */
    val missed = mutableListOf<String>()
    val toasts = mutableListOf<String>()
    var ringback = false
        private set

    /** Ressourcen-Name statt Text – Tests vergleichen mit „call_end_answered_elsewhere“ usw. */
    override fun text(id: Int, vararg args: Any): String = nameOf(id)

    override fun toast(id: Int) {
        toasts += nameOf(id)
    }

    override fun hasPermission(permission: String) = true
    override fun startService() = Unit
    override fun stopService() = Unit
    override fun stopVoicePlayback() = Unit

    /** Name und Text der zuletzt gezeigten Benachrichtigung „eingehender Anruf“. */
    var incomingName: String? = null
        private set
    var incomingText: String? = null
        private set

    /** Wo „verpasster Anruf“ weggenommen wurde (zurückgerufen). */
    val missedCancelled = mutableListOf<String>()

    override fun showIncomingCall(callId: String, name: String, avatarPath: String?, video: Boolean, text: String?) {
        incoming = callId
        incomingName = name
        incomingText = text
    }

    override fun cancelIncomingCall() {
        incoming = null
    }

    override fun showMissedCall(key: String, name: String, avatarPath: String?, time: Long, video: Boolean, group: Boolean, blocked: Boolean) {
        missed += key
    }

    override fun cancelMissedCall(key: String) {
        missedCancelled += key
    }
    override val route = MutableStateFlow(AudioRoute.EARPIECE)
    override val routes = MutableStateFlow(emptyList<RouteOption>())
    override fun startRouting(preferred: AudioRoute?) = Unit
    override fun stopRouting() = Unit

    override fun selectRoute(route: AudioRoute) {
        this.route.value = route
    }

    override fun headsetConnected() = false
    override fun proximityLock(on: Boolean) = Unit

    override fun ringback(on: Boolean) {
        ringback = on
    }

    override fun reconnectBeep() = Unit

    /** Wie oft eine Anfrage, zu Video zu wechseln, angeklopft hat (Ton und Vibrieren). */
    var videoAlerts = 0
        private set

    override fun videoRequestAlert() {
        videoAlerts++
    }
    /** Anmeldung bei Android, der Reihe nach: „start Ben out“, „active“, „resume“, „end“ bzw. „end missed“. */
    val system = mutableListOf<String>()

    /** Wohin Android antwortet, und für welchen Anruf (zum Nachstellen von Halten, Auflegen, Annehmen). */
    var systemEvents: SystemCallEvents? = null
        private set
    var systemCallId: String? = null
        private set

    /** Lässt Android das Fortsetzen zu (das andere Gespräch lässt sich halten)? */
    var resumeAllowed = true

    override fun startSystemCall(call: SystemCall, events: SystemCallEvents) {
        system += "start ${call.name} " + (if (call.incoming) "in" else "out") + (if (call.video) " video" else "")
        systemEvents = events
        systemCallId = call.callId
    }

    override fun activateSystemCall(callId: String) {
        system += "active"
    }

    override fun resumeSystemCall(callId: String, done: (Boolean) -> Unit) {
        system += "resume"
        done(resumeAllowed)
    }

    override fun endSystemCall(callId: String, missed: Boolean) {
        system += if (missed) "end missed" else "end"
    }

    /** Android hält den angemeldeten Anruf an bzw. setzt ihn fort. */
    fun systemHold(held: Boolean) = systemEvents!!.onSystemHold(systemCallId!!, held)

    /** Stummgeschaltet bzw. wieder an über Android (Auto, Uhr, Headset). */
    fun systemMute(muted: Boolean) = systemEvents!!.onSystemMute(systemCallId!!, muted)

    override fun newAudio(send: (ByteArray) -> Unit): CallAudio? = null
    override fun newVideoSender(sendFrame: (List<ByteArray>) -> Boolean, onFailure: () -> Unit, onScreenEnded: () -> Unit): VideoSender? = null
    override fun newVideoReceiver(sendSignal: (Int) -> Unit, onFailure: () -> Unit): VideoReceiver? = null
    override fun startScreen(sender: VideoSender, resultCode: Int, data: Intent) = false

    companion object {
        fun nameOf(id: Int): String = R.string::class.java.fields.firstOrNull { it.getInt(null) == id }?.name ?: "#$id"
    }
}

/** Ein Computer als Endgerät im Test: zählt, wessen Ton bei ihm ankommt. */
class FakeMediaDevice(override val name: String) : CallMediaDevice {
    val audioFrom = mutableListOf<String>()
    override fun audio(from: String, packet: ByteArray) {
        audioFrom += from
    }

    override fun video(from: String, packet: ByteArray) = Unit
    override fun keyframe() = Unit
    override fun slow() = Unit
    override fun videoDropped() = Unit
}
