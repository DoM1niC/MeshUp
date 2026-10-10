package eu.threedns.meshup.devices

import android.util.Log
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.data.OwnGapStore
import eu.threedns.meshup.mesh.GapFrameHandler
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Mehrgeräte Phase 5b: der Lückenfüller in der App ([GapPeer], Ablauf in [GapProtocol]). Bei jeder Verbindung zu einem
 * anderen eigenen Gerät – direkt (WLAN, Bluetooth) vollständig, über den Mesh-Node nur Text – prüft es nach einer kurzen
 * Wartezeit (zuerst kommen die Umschläge, die ohnehin unterwegs sind), ob eine Runde fällig ist ([GapRules.due]): die erste
 * nach dem Koppeln sofort, danach höchstens alle paar Stunden. Frames anderer als eigener Geräte verwirft es.
 *
 * Je Gerät eine Warteschlange: Frames und Rundenbeginn laufen nacheinander. Solange eine Runde läuft (Frames kommen oder
 * gehen), hält der Vordergrunddienst die App wach ([DeviceSyncWork]); nach einer Weile Stille ist sie vorbei – war sie
 * gedeckelt, folgt gleich die nächste (höchstens [GapRules.MAX_ROUNDS] in Folge).
 */
class GapManager(
    private val c: AppContainer,
    /** Abgleich-Ereignis wie aus einem Umschlag verarbeiten (IncomingHandler.applyOwn). */
    private val applyOwn: suspend (fromDevice: String, own: Payload.Own) -> Unit,
) : GapFrameHandler {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private sealed interface Command {
        data class Frame(val message: GapMessage) : Command
        data class Start(val text: Boolean) : Command
    }

    private inner class Session(val key: String) {
        val inbox = Channel<Command>(Channel.UNLIMITED)

        @Volatile
        var lastActivity = 0L

        @Volatile
        var active = false

        /** Runden in Folge (gedeckelt → gleich noch eine). */
        var rounds = 0
        val link = object : GapLink {
            override val direct: Boolean get() = c.engine.transportTo(key)?.nearby == true

            override fun send(build: suspend () -> GapMessage?): Boolean {
                touch(this@Session)
                return c.engine.sendGapFrame(key, { build()?.let { GapProtocol.encodeFitting(it) } }, onSent = { touch(this@Session) })
            }
        }
        val peer = GapPeer(key, c.local.deviceId, OwnGapStore(c.db, c.repository, c.media, { c.transfers }, c.deviceLists, c.ownState, c.settings, c.notifier, applyOwn, key), link)
        val worker: Job = scope.launch {
            for (command in inbox) {
                touch(this@Session)
                runCatching {
                    when (command) {
                        is Command.Frame -> {
                            val m = command.message
                            Log.d(TAG, "Von ${key.take(8)}: Typ ${m.t}, ${m.days?.size ?: 0} Tage, ${m.entries?.size ?: 0} Einträge, ${m.items?.size ?: 0} Nachrichten, ${m.events?.size ?: 0} Ereignisse, ${m.clocks?.size ?: 0} Uhren")
                            peer.receive(m)
                        }
                        is Command.Start -> if (!peer.start(command.text)) Log.d(TAG, "Runde mit ${key.take(8)} nicht begonnen (keine Verbindung)")
                    }
                }.onFailure { Log.w(TAG, "Lückenfüller mit ${key.take(8)}", it) }
            }
        }
    }

    private val sessions = ConcurrentHashMap<String, Session>()

    /** Geplante Prüfungen nach dem Verbinden – je Gerät höchstens eine. */
    private val scheduled = ConcurrentHashMap<String, Job>()

    /** Wacht über das Ende laufender Runden – nur, solange eine läuft ([watchIdle]). */
    private val idleLock = Any()
    private var idleWatch: Job? = null

    init {
        scope.launch { c.engine.peers.collect { peers -> onPeers(peers.map { it.key }.toSet()) } }
        // Auch bei langen Verbindungen: gelegentlich prüfen, ob wieder eine Runde fällig ist.
        scope.launch {
            while (isActive) {
                delay(CHECK_MS)
                if (!enabled()) continue
                runCatching { c.deviceLists.otherOwnDevices().filter { c.engine.hasLinkToKey(it) }.forEach { maybeStart(it) } }
            }
        }
    }

    /**
     * Runden beenden, wenn [IDLE_MS] lang nichts mehr kommt oder geht: schläft bis zur nächsten Frist statt im festen Takt und
     * endet, sobald keine Runde mehr läuft.
     */
    private fun watchIdle() = synchronized(idleLock) {
        if (idleWatch == null) idleWatch = scope.launch { idleLoop() }
    }

    private suspend fun idleLoop() {
        while (true) {
            val now = System.currentTimeMillis()
            var next = Long.MAX_VALUE
            for (s in sessions.values) {
                if (!s.active) continue
                val due = s.lastActivity + IDLE_MS
                if (now > due) finished(s) else next = minOf(next, due)
            }
            if (next == Long.MAX_VALUE) {
                // Unter der Sperre: Eine eben begonnene Runde (touch) sieht sonst noch den alten Wächter und startet keinen neuen.
                synchronized(idleLock) {
                    if (sessions.values.none { it.active }) {
                        idleWatch = null
                        return
                    }
                }
                continue
            }
            delay((next - System.currentTimeMillis()).coerceAtLeast(1) + 1)
        }
    }

    private fun enabled(): Boolean = c.settings.settings.value.multiDevicePreview

    /** Ein anderes eigenes Gerät (kein Computer, nicht dieses). */
    private fun ownPeer(key: String): Boolean = key != c.local.deviceId && key in c.deviceLists.otherOwnDevices()

    override fun onGapFrame(peerKey: String, body: ByteArray) {
        if (!enabled() || !ownPeer(peerKey)) return
        val message = GapProtocol.decode(body) ?: return
        session(peerKey).inbox.trySend(Command.Frame(message))
    }

    private fun session(key: String): Session = sessions.getOrPut(key) { Session(key) }

    private fun touch(s: Session) {
        s.lastActivity = System.currentTimeMillis()
        if (!s.active) {
            s.active = true
            c.syncWork.begin(WORK + s.key.take(16), DeviceSyncWork.Kind.GAPS)
            watchIdle()
        }
    }

    private fun finished(s: Session) {
        s.active = false
        c.syncWork.end(WORK + s.key.take(16))
        val stats = s.peer.stats
        Log.i(TAG, "Lückenfüller mit ${s.key.take(8)} fertig: " + if (stats == GapPeer.Stats()) "nichts gefehlt" else stats.toString())
        // Gedeckelt: gleich die nächste Runde (über dieselbe Verbindung), sonst ist es für diesmal erledigt.
        if (s.peer.more && s.rounds < GapRules.MAX_ROUNDS && c.engine.hasLinkToKey(s.key)) {
            s.rounds++
            start(s, text = !s.link.direct)
        } else {
            s.rounds = 0
        }
    }

    /** Neu verbunden: nach kurzer Wartezeit prüfen, ob eine Runde fällig ist. */
    private fun onPeers(connected: Set<String>) {
        if (!enabled()) return
        for (key in connected) {
            if (!ownPeer(key) || scheduled[key]?.isActive == true) continue
            scheduled[key] = scope.launch {
                delay(GapRules.START_DELAY_MS)
                runCatching { maybeStart(key) }.onFailure { Log.w(TAG, "Lückenfüller prüfen", it) }
            }
        }
        scheduled.keys.filter { it !in connected }.forEach { scheduled.remove(it)?.cancel() }
    }

    /**
     * Von Hand (Verknüpfte Geräte): mit dem verbundenen eigenen Gerät [key] gleich eine Runde – unabhängig davon, wann die
     * letzte war. false = geht gerade nicht (nicht verbunden, kein eigenes Gerät, läuft schon).
     */
    fun syncNow(key: String): Boolean {
        if (!enabled() || !ownPeer(key) || !c.engine.hasLinkToKey(key)) return false
        val s = session(key)
        if (s.active || s.peer.waiting) return false
        val text = !s.link.direct
        scope.launch { c.ownDeviceNotes.setGap(key, System.currentTimeMillis(), text) }
        s.rounds = 0
        start(s, text)
        return true
    }

    private suspend fun maybeStart(key: String) {
        if (!enabled() || !ownPeer(key) || !c.engine.hasLinkToKey(key)) return
        val s = session(key)
        if (s.active || s.peer.waiting) return
        val note = c.ownDeviceNotes.current()[key]
        val direct = s.link.direct
        val now = System.currentTimeMillis()
        if (!GapRules.due(now, note?.gapAt ?: 0, note?.gapTextAt ?: 0, note?.pairedAt ?: 0, direct)) return
        // Gleich merken (auch wenn die Runde scheitert): Sonst begänne jede neue Verbindung wieder von vorn.
        c.ownDeviceNotes.setGap(key, now, text = !direct)
        s.rounds = 0
        start(s, text = !direct)
    }

    private fun start(s: Session, text: Boolean) {
        Log.i(TAG, "Lückenfüller mit ${s.key.take(8)}: Runde ${if (text) "nur Text (Mesh-Node)" else "vollständig"}")
        s.inbox.trySend(Command.Start(text))
    }

    private companion object {
        const val TAG = "GapSync"
        const val WORK = "gaps:"
        const val CHECK_MS = 30 * 60_000L

        /** So lange Stille: Die Runde ist vorbei. */
        const val IDLE_MS = 20_000L
    }
}
