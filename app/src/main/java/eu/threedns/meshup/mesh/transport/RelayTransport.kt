package eu.threedns.meshup.mesh.transport

import android.util.Log
import eu.threedns.meshup.R
import eu.threedns.meshup.crypto.CipherState
import eu.threedns.meshup.crypto.HandshakePattern
import eu.threedns.meshup.crypto.HandshakeState
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.LinkHost
import eu.threedns.meshup.mesh.Transport
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.TransportState
import eu.threedns.meshup.util.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import eu.threedns.meshup.net.NetProxy
import eu.threedns.meshup.net.ProxyException
import java.net.InetSocketAddress
import java.net.ProtocolException
import java.net.Socket
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Verbindung über Mesh-Nodes (Standard: mesh-node1.3xd.eu): für Kontakte, die weder im selben
 * WLAN noch per Bluetooth erreichbar sind – etwa unterwegs im Mobilfunk. Der Node vermittelt nur
 * Tunnel zwischen zwei Geräten; darin läuft die normale Noise-Verbindung der Engine Ende-zu-Ende.
 * Er sieht nur Chiffretext; gespeichert wird höchstens das freiwillige Verzeichnis (siehe meshup_node/README.md).
 *
 * [watchKeys] = Kontakte, deren Erreichbarkeit uns interessiert (der Node meldet sie nur, wenn sie
 * uns ebenfalls beobachten). [wanted] = Schlüssel, für die etwas wartet (unzugestellte Nachrichten,
 * auch an Gruppenmitglieder) – zu denen fragen wir auch ohne Erreichbarkeitsmeldung einen Tunnel an.
 * [networkChanges] = Wechsel des Standardnetzes (WLAN ↔ Mobilfunk): dann sofort neu verbinden.
 * Für die Gegenüber eines laufenden Anrufs ([LinkHost.callPeers]) wird ohne Zögern ein neuer Tunnel
 * aufgebaut, sobald die Verbindung abreißt oder hängt.
 *
 * Nodes mit freiwilligem Verzeichnis (Handshake-Feld `features` enthält "dir") stehen in
 * [nodeSessions]; [directoryRequest] schickt ihnen dir-register/-remove/-lookup (siehe Discovery).
 *
 * Angemeldet wird mit dem Schlüssel dieses Geräts ([device]; auf dem Hauptgerät D0 = Konto).
 *
 * Verknüpfte Computer bzw. Browser, die über den Node erreichbar sind (MeshUp im Browser, [setLinkKeys]), beobachtet die
 * Steuerverbindung mit; sie sind keine Mesh-Geräte: Ist einer am Node, steht er in [linkOnline], und DesktopBridge holt sich
 * mit [openLink] einen Tunnel, in dem sie das Desktop-Protokoll spricht. Tunnel zu ihnen baut nur das Handy auf.
 *
 * Postfach (Handshake-Feld `features` enthält "mbox", mesh.Mailbox): Verbundene Nodes mit Postfach – eigene wie Gast-Nodes –
 * stehen in [mailboxNodes]; [mailboxCall] schickt ihnen mbox-*-Anfragen, [mailboxNews] meldet „etwas abgelegt“ von eigenen.
 *
 * Gast-Nodes ([setGuests], mesh.GuestNodes): Nutzt ein Gegenüber einen Node, den wir nicht haben, verbindet sich die App bei
 * Bedarf als Gast mit seinem. Dort beobachtet und fragt sie nur nach den Schlüsseln, derentwegen sie da ist (unsere übrige
 * Kontaktliste erfährt der fremde Node nicht), meldet sich nicht im Verzeichnis an und baut keine Computer-Tunnel. Fällt ein
 * Gast-Node aus der Planung, bleibt die Verbindung noch [GUEST_LINGER_MS] (Antworten, Quittungen) und endet dann.
 */
class RelayTransport(
    private val device: KeyPair,
    private val host: LinkHost,
    private val nodes: () -> List<String>,
    private val watchKeys: Flow<Set<String>>,
    private val wanted: Flow<Set<String>>,
    private val networkChanges: Flow<Unit> = emptyFlow(),
) : Transport {
    override val kind = TransportKind.RELAY
    private val _state = MutableStateFlow<TransportState>(TransportState.Off)
    override val state: StateFlow<TransportState> = _state.asStateFlow()

    private var scope: CoroutineScope? = null
    private val links = ConcurrentHashMap<String, RelayControl>()
    private val failed = ConcurrentHashMap.newKeySet<String>()
    private val myKey = device.publicKey.toHex()

    /** Zählt Netzwechsel; eine bestehende Steuerverbindung zieht dann ins neue Netz um. */
    private val networkEpoch = MutableStateFlow(0L)

    /** Zählt Anlässe, eine Wartepause abzubrechen: Netzwechsel und Anrufbeginn. */
    private val wakeups = MutableStateFlow(0L)

    /** Eine Steuerverbindung: [id] ist je Verbindung neu, [directory] = Node bietet das Verzeichnis an. */
    data class NodeSession(val id: Long, val directory: Boolean)

    private val _nodeSessions = MutableStateFlow<Map<String, NodeSession>>(emptyMap())

    /** Gerade verbundene Nodes; nach jedem Neuverbinden mit neuer [NodeSession.id]. */
    val nodeSessions: StateFlow<Map<String, NodeSession>> = _nodeSessions.asStateFlow()
    private val sessionIds = AtomicLong(0)
    private val directoryLinks = ConcurrentHashMap<String, DirectoryLink>()

    /** Tunnel, um die von außen gebeten wird ([connectTo]). */
    private val requests = MutableSharedFlow<String>(extraBufferCapacity = 16)

    /** Verknüpfte Computer bzw. Browser über den Node ([setLinkKeys]) – beobachtet, aber keine Mesh-Geräte. */
    private val linkKeys = MutableStateFlow<Set<String>>(emptySet())

    /** Je verbundenem Node: welche [linkKeys] dort gerade gemeldet sind. */
    private val linkOnlineByNode = ConcurrentHashMap<String, Set<String>>()
    private val _linkOnline = MutableStateFlow<Set<String>>(emptySet())

    /** [linkKeys], die gerade an einem verbundenen Node sind (gegenseitig beobachtet) – per [openLink] erreichbar. */
    val linkOnline: StateFlow<Set<String>> = _linkOnline.asStateFlow()

    private val _linkAnnounced = MutableSharedFlow<String>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * Ein verknüpfter Computer bzw. Browser hat sich an einem Node gemeldet – jede Meldung, auch wenn er schon in
     * [linkOnline] stand: Er hat sich dann neu angemeldet (Seite neu geladen, Rechner aus dem Ruhezustand) oder klopft an,
     * weil er auf das Handy wartet. DesktopBridge verbindet daraufhin bzw. prüft die bestehende Sitzung.
     */
    val linkAnnounced: SharedFlow<String> = _linkAnnounced.asSharedFlow()

    /** Je verbundenem Node: Tunnel zu einem Schlüssel anfragen (connect) – liefert das Token oder null. */
    private val linkRequesters = ConcurrentHashMap<String, suspend (String) -> String?>()

    /** Je verbundenem Node: nach Stille nachfragen, ob die Steuerverbindung noch lebt ([check]). */
    private val checkers = ConcurrentHashMap<String, () -> Unit>()

    /** Gewünschte Gast-Nodes: Node → Schlüssel, für die die App dort ist ([setGuests]). */
    @Volatile
    private var guestPlan: Flow<Map<String, Set<String>>> = emptyFlow()

    /** Schlüssel je laufendem Gast-Node (auch in der Nachlaufzeit) – nur sie werden dort beobachtet und angefragt. */
    private val guestKeys = MutableStateFlow<Map<String, Set<String>>>(emptyMap())

    /** Verbundene Gast-Nodes. */
    private val guestLinks = ConcurrentHashMap<String, RelayControl>()

    private val _guestDown = MutableStateFlow<Set<String>>(emptySet())

    /** Gast-Nodes, die gerade nicht erreichbar sind – mesh.GuestNodes nimmt dann den nächsten Node des Gegenübers. */
    val guestDown: StateFlow<Set<String>> = _guestDown.asStateFlow()

    /**
     * Ein verbundener Node mit Postfach (mesh.Mailbox): [node] wie verbunden, [nodeKey] sein statischer Schlüssel (Noise), [maxEnvelope]
     * und [days] seine Grenzen, [wakeHosts] = an diese Rechner darf er wecken, [guest] = als Gast verbunden, [session] je Verbindung neu,
     * [slots] = er kennt Plätze (ein neuer Umschlag ersetzt den alten desselben Absenders, mesh.MailboxRules.slot).
     */
    class MailboxNode(
        val node: String,
        val nodeKey: ByteArray,
        val maxEnvelope: Int,
        val days: Int,
        val wakeHosts: Set<String>,
        val guest: Boolean,
        val session: Long,
        val slots: Boolean = false,
        /** Sammel-Ablage (mbox.fan): Grenzen des Nodes; null = kann er nicht (ältere Nodes). */
        val fan: FanLimits? = null,
    )

    /** Grenzen einer Sammel-Ablage laut Node: Einträge je Anfrage, Blob, kleiner Umschlag, ganze Nachricht (Zeichen). */
    class FanLimits(val items: Int, val blob: Int, val env: Int, val message: Int)

    private val _mailboxNodes = MutableStateFlow<Map<String, MailboxNode>>(emptyMap())

    /** Verbundene Nodes mit Postfach – eigene und Gast-Nodes. */
    val mailboxNodes: StateFlow<Map<String, MailboxNode>> = _mailboxNodes.asStateFlow()
    private val mailboxLinks = ConcurrentHashMap<String, MailboxLink>()
    private val _mailboxNews = MutableSharedFlow<String>(extraBufferCapacity = 16)

    /** Ein eigener Node meldet: Im eigenen Postfach liegt etwas Neues (mbox-new) – abholen. */
    val mailboxNews: SharedFlow<String> = _mailboxNews.asSharedFlow()

    /**
     * Postfach-Anfrage an [node] (eigener oder Gast-Node mit "mbox"): schickt [message] mit eigener ref und sammelt die Antworten,
     * bis eine vom Typ [last] kommt (die liefert sie); alles davor (mbox-item) geht an [onEach]. null: nicht verbunden, getrennt
     * oder keine Antwort binnen [timeoutMs]. Solange sie läuft (große Umschläge), hält der Wachhund der Steuerverbindung still.
     */
    suspend fun mailboxCall(
        node: String,
        message: JsonObject,
        last: String,
        timeoutMs: Long = MAILBOX_TIMEOUT_MS,
        onEach: suspend (JsonObject) -> Unit = {},
    ): JsonObject? {
        val mbox = mailboxLinks[node] ?: return null
        val ref = mbox.nextRef.getAndIncrement()
        val replies = Channel<JsonObject>(Channel.UNLIMITED)
        mbox.pending[ref] = replies
        mbox.busy.incrementAndGet()
        return try {
            withContext(Dispatchers.IO) { mbox.link.send(JsonObject(message + ("ref" to JsonPrimitive(ref)))) }
            withTimeoutOrNull(timeoutMs) {
                var reply: JsonObject
                while (true) {
                    reply = replies.receive()
                    if (reply.str("t") == last) break
                    onEach(reply)
                }
                reply
            }
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            null // Verbindung getrennt
        } catch (e: Exception) {
            Log.d(TAG, "Postfach-Anfrage an ${hostOf(node)}: ${e.message}")
            null
        } finally {
            mbox.pending.remove(ref)
            mbox.quietUntil = System.currentTimeMillis() + REPLY_TIMEOUT_MS
            mbox.busy.decrementAndGet()
        }
    }

    /** Gast-Verbindungen nach Plan ([eu.threedns.meshup.mesh.GuestNodes]): Node → Schlüssel. Vor [start] setzen. */
    fun setGuests(plan: Flow<Map<String, Set<String>>>) {
        guestPlan = plan
    }

    /** Ein Tunnel zu einem verknüpften Computer: Datenverbindung [socket] über [node]. */
    class LinkTunnel(val socket: Socket, val node: String)

    /** Diese Computer bzw. Browser am Node beobachten (DesktopBridge: verknüpfte mit „über Mesh-Node“). */
    fun setLinkKeys(keys: Set<String>) {
        linkKeys.value = keys
    }

    private fun setLinkOnline(node: String, keys: Set<String>) {
        synchronized(linkOnlineByNode) {
            if (keys.isEmpty()) linkOnlineByNode.remove(node) else linkOnlineByNode[node] = keys
            _linkOnline.value = linkOnlineByNode.values.flatten().toSet()
        }
    }

    /**
     * Tunnel zu einem verknüpften Computer bzw. Browser [key]: über den Node, an dem er gemeldet ist, sonst der Reihe nach
     * über alle verbundenen (zum Koppeln – dann beobachtet ihn noch niemand). Im Tunnel spricht das Handy als Initiator das
     * Desktop-Protokoll (DesktopLink.handshake). null: an keinem verbundenen Node erreichbar.
     */
    suspend fun openLink(key: String): LinkTunnel? {
        for (node in RelayLinks.nodeOrder(linkOnlineByNode, linkRequesters.keys.toList(), key)) {
            val request = linkRequesters[node] ?: continue
            val token = try {
                request(key)
            } catch (e: CancellationException) {
                if (!currentCoroutineContext().isActive) throw e
                null
            } catch (e: java.io.IOException) {
                // Steuerverbindung gerade abgerissen (die Anfrage ging nicht mehr hinaus): wie „nicht erreichbar“.
                Log.d(TAG, "Tunnel-Anfrage an ${hostOf(node)}: ${e.message}")
                null
            } ?: continue
            val socket = opening { RelayControl.openDataSocket(node, token) } ?: continue
            return LinkTunnel(socket, node)
        }
        return null
    }

    /**
     * Tunnel zu [key] anfragen, ohne dass er beobachtet wird oder etwas für ihn wartet – für die Kopplung eines neuen
     * Geräts (Mehrgeräte), das noch niemand kennt. Ohne verbundenen Node geht die Bitte verloren; der Aufrufer wiederholt.
     */
    fun connectTo(key: String) {
        requests.tryEmit(key)
    }

    /**
     * Beim Öffnen der App: Kam von einem Node länger nichts, kurz nachfragen. Hängt die Steuerverbindung (Standby,
     * abgelaufene NAT-Zuordnung), wird nach [QUIET_REPLY_MS] neu verbunden – nicht erst beim nächsten Ping bzw. nach
     * [REPLY_TIMEOUT_MS], wenn man schon sendet.
     */
    fun check() {
        val s = scope ?: return
        val list = checkers.values.toList()
        // Ohne Auffangen beendete eine Ausnahme hier den Prozess (der Scope hat keinen Handler).
        if (list.isNotEmpty()) s.launch { list.forEach { check -> runCatching { check() }.onFailure { Log.d(TAG, "Nachfrage beim Mesh-Node: ${it.message}") } } }
    }

    /**
     * Anfrage ans Verzeichnis von [node] (dir-register, dir-remove, dir-lookup). Liefert die Antwort
     * mit derselben ref oder null: nicht verbunden, kein Verzeichnis, getrennt oder keine Antwort.
     */
    suspend fun directoryRequest(node: String, message: JsonObject, timeoutMs: Long = DIRECTORY_TIMEOUT_MS): JsonObject? {
        val dir = directoryLinks[node] ?: return null
        val ref = dir.nextRef.getAndIncrement()
        val reply = CompletableDeferred<JsonObject>()
        dir.pending[ref] = reply
        return try {
            withContext(Dispatchers.IO) { dir.link.send(JsonObject(message + ("ref" to JsonPrimitive(ref)))) }
            withTimeoutOrNull(timeoutMs) { reply.await() }
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            null // Verbindung getrennt
        } catch (e: Exception) {
            Log.d(TAG, "Verzeichnis-Anfrage an $node: ${e.message}")
            null
        } finally {
            dir.pending.remove(ref)
        }
    }

    @Synchronized
    override fun start() {
        if (scope != null) return
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = s
        val list = nodes().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        // Gäste auch ohne eigene Nodes: Kontakte mit Nodes erreicht die App dann über deren.
        s.launch { manageGuests(s, list.toSet()) }
        if (list.isEmpty()) {
            _state.value = TransportState.Unavailable(UiText.of(R.string.mesh_relay_no_nodes))
            return
        }
        _state.value = TransportState.Starting
        s.launch {
            networkChanges.collect {
                networkEpoch.update { it + 1 }
                wakeups.update { it + 1 }
            }
        }
        s.launch { host.callPeers.collect { if (it.isNotEmpty()) wakeups.update { n -> n + 1 } } }
        list.forEach { node -> s.launch { runNode(node) } }
    }

    @Synchronized
    override fun stop() {
        scope?.cancel()
        scope = null
        links.values.forEach { it.close() }
        links.clear()
        guestLinks.values.forEach { it.close() }
        guestLinks.clear()
        guestKeys.value = emptyMap()
        _guestDown.value = emptySet()
        failed.clear()
        proxyFailed = false
        directoryLinks.clear()
        mailboxLinks.clear()
        _mailboxNodes.value = emptyMap()
        linkRequesters.clear()
        checkers.clear()
        synchronized(linkOnlineByNode) {
            linkOnlineByNode.clear()
            _linkOnline.value = emptySet()
        }
        _nodeSessions.value = emptyMap()
        _state.value = TransportState.Off
    }

    private fun publishState() {
        if (scope == null) return
        val connected = links.keys.toList()
        val guests = guestLinks.keys.toList()
        _state.value = when {
            connected.isNotEmpty() && guests.isNotEmpty() -> TransportState.Active(
                UiText.of(R.string.mesh_relay_connected_guests, connected.joinToString { hostOf(it) }, guests.joinToString { hostOf(it) }),
            )
            connected.isNotEmpty() -> TransportState.Active(UiText.of(R.string.mesh_relay_connected, connected.joinToString { hostOf(it) }))
            guests.isNotEmpty() -> TransportState.Active(UiText.of(R.string.mesh_relay_guest_only, guests.joinToString { hostOf(it) }))
            failed.isNotEmpty() -> TransportState.Unavailable(UiText.of(if (proxyFailed) R.string.mesh_relay_proxy_failed else R.string.mesh_relay_unreachable))
            else -> TransportState.Starting
        }
    }

    /** Letzter Versuch zu einem eigenen Node scheiterte am Proxy (net.NetProxy) – die Anzeige sagt dann das statt „nicht erreichbar“. */
    @Volatile
    private var proxyFailed = false

    /**
     * Gast-Nodes nach [guestPlan] starten und beenden. Eigene Nodes ([own]) sind nie Gast. Fällt ein Node aus dem Plan, läuft
     * er noch [GUEST_LINGER_MS] weiter (mit seinen bisherigen Schlüsseln) – kommt er bis dahin wieder vor, bleibt er einfach.
     */
    private suspend fun manageGuests(s: CoroutineScope, own: Set<String>) {
        val jobs = HashMap<String, Job>()
        val stops = HashMap<String, Job>()
        val lock = Mutex()
        guestPlan.map { plan -> plan.filterKeys { it !in own } }.distinctUntilChanged().collect { plan ->
            lock.withLock {
                guestKeys.update { current -> current.filterKeys { it in jobs && it !in plan } + plan }
                for (node in plan.keys) {
                    stops.remove(node)?.cancel()
                    if (jobs[node]?.isActive != true) jobs[node] = s.launch { runNode(node, guest = true) }
                }
                for (node in jobs.keys - plan.keys - stops.keys) {
                    stops[node] = s.launch {
                        delay(GUEST_LINGER_MS)
                        lock.withLock {
                            stops.remove(node)
                            jobs.remove(node)?.cancel()
                            guestKeys.update { it - node }
                            _guestDown.update { it - node }
                        }
                    }
                }
            }
        }
    }

    /** Verbindung zu [node] halten, solange der Transport läuft; [guest] = nur als Gast (siehe [setGuests]). */
    private suspend fun runNode(node: String, guest: Boolean = false) {
        var backoff = MIN_BACKOFF_MS
        while (currentScopeActive()) {
            val epoch = networkEpoch.value
            val wake = wakeups.value
            val opened = AtomicReference<RelayControl?>(null)
            val link = try {
                runInterruptible { RelayControl.connect(node, device, guest).also(opened::set) }.also { if (!guest) proxyFailed = false }
            } catch (e: CancellationException) {
                // Beendet (stop, Gast nicht mehr gebraucht), nicht „nicht erreichbar“ – und eine eben fertige Verbindung nicht offen lassen.
                opened.get()?.close()
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "Mesh-Node $node${if (guest) " (Gast)" else ""} nicht erreichbar: ${e.message}")
                if (!guest) proxyFailed = e is ProxyException
                null
            }
            if (link == null) {
                if (guest) _guestDown.update { it + node } else failed += node
                publishState()
                // Neues Netz (z. B. Mobilfunk nach WLAN aus) oder ein Anruf beginnt: sofort wieder versuchen
                // statt bis zu 2 min zu warten. Während eines Anrufs ohnehin nie lange.
                val max = if (host.callPeers.value.isNotEmpty()) CALL_MAX_BACKOFF_MS else MAX_BACKOFF_MS
                backoff = if (pauseUnlessWoken(wake, backoff.coerceAtMost(max))) MIN_BACKOFF_MS else (backoff * 2).coerceAtMost(max)
                continue
            }
            backoff = MIN_BACKOFF_MS
            // Ältere Nodes schicken keine features: dann kein Verzeichnis. Als Gast nie (dort meldet sich die App nicht an).
            val dir = if (!guest && "dir" in link.features()) DirectoryLink(link) else null
            val session = if (guest) null else NodeSession(sessionIds.incrementAndGet(), dir != null)
            // Postfach (mesh.Mailbox): eigene und Gast-Nodes – Umschläge legt die App auch bei fremden Nodes ab.
            val mbox = if ("mbox" in link.features()) MailboxLink(link) else null
            val mboxKey = NodeHintsKey.of(node)
            mbox?.let { m ->
                mailboxLinks[mboxKey] = m
                _mailboxNodes.update { it + (mboxKey to link.mailboxNode(mboxKey, guest, sessionIds.incrementAndGet())) }
            }
            if (guest) {
                _guestDown.update { it - node }
                guestLinks[node] = link
            } else {
                failed -= node
                links[node] = link
                dir?.let { directoryLinks[node] = it }
                _nodeSessions.update { it + (node to session!!) }
            }
            publishState()
            Log.i(TAG, "Mit Mesh-Node $node verbunden${if (guest) " (Gast)" else ""} (${link.info.str("name") ?: "?"}${if (dir != null) ", Verzeichnis" else ""})")
            val since = System.currentTimeMillis()
            try {
                serve(node, link, epoch, dir, guest)
            } catch (e: Exception) {
                Log.i(TAG, "Mesh-Node $node getrennt: ${e.message}")
            } finally {
                link.close()
                if (guest) guestLinks.remove(node, link) else links.remove(node)
                if (dir != null) {
                    directoryLinks.remove(node, dir)
                    dir.pending.values.forEach { it.cancel() }
                }
                if (mbox != null) {
                    if (mailboxLinks.remove(mboxKey, mbox)) _mailboxNodes.update { it - mboxKey }
                    mbox.pending.values.forEach { it.close() }
                }
                // Nach stop()/start() kann schon die nächste Verbindung eingetragen sein – die bleibt.
                if (session != null) _nodeSessions.update { if (it[node] == session) it - node else it }
                publishState()
            }
            // Lief die Verbindung eine Weile (Netzwechsel, Funkloch), gleich wieder; sonst kurz Luft holen.
            val stable = System.currentTimeMillis() - since > STABLE_MS
            pauseUnlessWoken(wake, if (stable) QUICK_RETRY_MS else MIN_BACKOFF_MS)
        }
    }

    /**
     * Datenverbindung öffnen ([block] blockiert); null, wenn es nicht klappt. Endet währenddessen die Steuerverbindung, wird die
     * eben geöffnete gleich geschlossen – niemand nähme sie sonst noch entgegen.
     */
    private suspend fun <T : Closeable> opening(block: () -> T): T? {
        val opened = AtomicReference<T?>(null)
        return try {
            runInterruptible(Dispatchers.IO) { block().also(opened::set) }
        } catch (e: CancellationException) {
            runCatching { opened.get()?.close() }
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** Wartet [ms], außer es gibt einen Anlass (oder gab ihn seit [wake]); true = Anlass. */
    private suspend fun pauseUnlessWoken(wake: Long, ms: Long): Boolean {
        if (wakeups.value != wake) return true
        return withTimeoutOrNull(ms) { wakeups.first { it != wake } } != null
    }

    private fun currentScopeActive() = scope?.isActive == true

    /** [epoch] = Stand der Netzwechsel beim Verbinden; [dir] = offene Verzeichnis-Anfragen (falls angeboten); [guest] = Gast-Node. */
    private suspend fun serve(node: String, link: RelayControl, epoch: Long, dir: DirectoryLink?, guest: Boolean) {
        val linkRefs = ConcurrentHashMap<Int, CompletableDeferred<String?>>()
        val requester = AtomicReference<(suspend (String) -> String?)?>(null)
        val checker = AtomicReference<(() -> Unit)?>(null)
        try {
            serveControl(node, link, epoch, dir, linkRefs, requester, checker, guest)
        } finally {
            linkRefs.values.forEach { it.complete(null) }
            // Nach stop()/start() kann schon die nächste Verbindung zu diesem Node eingetragen sein – die bleibt.
            requester.get()?.let { linkRequesters.remove(node, it) }
            checker.get()?.let { checkers.remove(node, it) }
            if (!linkRequesters.containsKey(node)) setLinkOnline(node, emptySet())
        }
    }

    private suspend fun serveControl(
        node: String,
        link: RelayControl,
        epoch: Long,
        dir: DirectoryLink?,
        linkRefs: ConcurrentHashMap<Int, CompletableDeferred<String?>>,
        requester: AtomicReference<(suspend (String) -> String?)?>,
        checker: AtomicReference<(() -> Unit)?>,
        guest: Boolean,
    ) = coroutineScope {
        // Schreibweise des Nodes für das Postfach (mailboxNodes, mailboxLinks).
        val mboxKey = NodeHintsKey.of(node)
        // Als Gast nur die Schlüssel, derentwegen die App hier ist – sonst erführe der fremde Node, wen wir alles suchen.
        val relevant: (String) -> Boolean = if (guest) { key -> key in guestKeys.value[node].orEmpty() } else { _ -> true }
        val refs = ConcurrentHashMap<Int, String>()
        val nextRef = AtomicInteger(1)
        val pendingSince = ConcurrentHashMap<String, Long>()
        // Gegenseitig beobachtete Kontakte, die gerade am Node angemeldet sind.
        val online = ConcurrentHashMap.newKeySet<String>()
        // Angebotene Tunnel, deren Datenverbindung gerade aufgebaut wird ([MAX_INCOMING]).
        val accepting = AtomicInteger(0)
        val waiting = AtomicReference(emptySet<String>())

        // Seit wann eine Anfrage (connect, ping) ohne Antwort (ready/unavailable, pong) ist; 0 = keine offen.
        // Andere Meldungen des Nodes zählen nicht: Kommt nur unsere Richtung nicht mehr durch, hängt es trotzdem.
        val askedAt = AtomicLong(0)

        // Gibt es gerade eine offene Frage? Der Wachhund schläft, solange nicht (kein Sekundentakt im Leerlauf).
        val open = MutableStateFlow(false)

        // Zuletzt etwas vom Node gehört; nach längerer Stille gilt für die nächste Anfrage die kurze Frist [deadline].
        val lastHeard = AtomicLong(System.currentTimeMillis())
        val deadline = AtomicLong(0)

        fun ask(message: JsonObject) {
            val now = System.currentTimeMillis()
            // Nach Stille (Standby, Netz kurz weg) lebt die Verbindung oft nicht mehr: nicht 6 s warten, bis es auffällt.
            if (askedAt.compareAndSet(0, now) && now - lastHeard.get() > QUIET_MS) deadline.set(now + QUIET_REPLY_MS)
            open.value = true
            link.send(message)
        }

        fun answered() {
            askedAt.set(0)
            deadline.set(0)
            open.value = false
        }

        // Läuft außerhalb dieser Verbindung ([check]): Lässt sich nicht mehr schreiben (Socket schon zu bzw. zurückgesetzt), ist sie
        // tot – schließen, dann verbindet [runNode] neu.
        val checkQuiet: () -> Unit = {
            if (System.currentTimeMillis() - lastHeard.get() > QUIET_MS) {
                runCatching { ask(obj("t" to "ping")) }.onFailure { link.close() }
            }
        }
        checker.set(checkQuiet)
        checkers[node] = checkQuiet

        fun requestTunnel(key: String, retryMs: Long = TUNNEL_RETRY_MS) {
            // Blockierte nie anfragen: Der Node meldete ihnen den Tunnel – und damit, dass wir da sind.
            if (key == myKey || host.hasLinkToKey(key) || !eu.threedns.meshup.networks.NetIds.isKey(key) || !relevant(key) || host.refuses(key)) return
            val now = System.currentTimeMillis()
            // Nicht ständig neu anfragen, solange ein Tunnel im Aufbau ist – und nichts nachschieben, solange der
            // Node schweigt: Sonst kommen nach einem Funkloch alle gestauten Anfragen auf einmal an.
            if ((pendingSince[key] ?: 0) > now - retryMs) return
            val asked = askedAt.get()
            if (asked != 0L && now - asked > UNANSWERED_MS) return
            pendingSince[key] = now
            val ref = nextRef.getAndIncrement()
            refs[ref] = key
            // „call“ nur im Anruf: Daran erkennt ihn der Node und lässt ein schlafendes iPhone per VoIP-Push klingeln (callwake.go
            // in meshup_node). Für Nachrichten darf das nie passieren – iOS zeigt jeden VoIP-Push als Anruf.
            ask(if (key in host.callPeers.value) obj("t" to "connect", "key" to key, "ref" to ref, "call" to true) else obj("t" to "connect", "key" to key, "ref" to ref))
            Log.d(TAG, "Tunnel zu ${key.take(8)} angefragt")
        }

        /**
         * Beide sehen einander: nur das Gerät mit dem kleineren Schlüssel fragt sofort an, das andere nach einer
         * Weile. Im Anruf zählt jede Sekunde – da fragt jeder sofort, doppelte Tunnel räumt die Engine auf.
         */
        fun onPeerOnline(key: String) {
            if (host.hasLinkToKey(key)) return
            if (key in host.callPeers.value) {
                requestTunnel(key, CALL_TUNNEL_RETRY_MS)
            } else if (myKey < key) {
                requestTunnel(key)
            } else {
                launch {
                    delay(SECOND_SIDE_DELAY_MS)
                    if (!host.hasLinkToKey(key)) requestTunnel(key)
                }
            }
        }

        // Tunnel zu einem verknüpften Computer bzw. Browser (openLink): connect, Antwort ready mit Token oder unavailable.
        val requestLink: suspend (String) -> String? = { key ->
            val ref = nextRef.getAndIncrement()
            val reply = CompletableDeferred<String?>()
            linkRefs[ref] = reply
            try {
                withContext(Dispatchers.IO) { ask(obj("t" to "connect", "key" to key, "ref" to ref)) }
                withTimeoutOrNull(LINK_REPLY_MS) { reply.await() }
            } finally {
                linkRefs.remove(ref)
            }
        }
        // Computer-Tunnel nur über eigene Nodes (dort beobachtet die App ihre verknüpften Computer).
        if (!guest) {
            requester.set(requestLink)
            linkRequesters[node] = requestLink
        }
        launch { requests.collect { requestTunnel(it, CALL_TUNNEL_RETRY_MS) } }
        // Tunnel zu uns erst nach unserer Zusage melden (Node-Fähigkeit „gate“, ältere Nodes überlesen es): Sonst verriete schon
        // das „ready“ an einen Blockierten, dass wir am Node sind. Zusagen heißt die Datenverbindung öffnen, sonst „decline“.
        link.send(obj("t" to "gate"))
        launch {
            val watched = if (guest) {
                guestKeys.map { RelayLinks.watchList(it[node].orEmpty(), emptySet(), myKey, MAX_WATCH) }
            } else {
                // Verknüpfte Computer zuerst – sie fallen nie aus der Liste, auch bei sehr vielen Kontakten.
                combine(watchKeys, linkKeys) { keys, links -> RelayLinks.watchList(keys, links, myKey, MAX_WATCH) }
            }
            watched.distinctUntilChanged().collect { keys ->
                link.send(obj("t" to "watch", "keys" to JsonArray(keys.map { JsonPrimitive(it) })))
            }
        }
        launch {
            // Der Node pingt selbst alle 30 s: Nur nachfragen, wenn von ihm so lange nichts kam (spart je Node einen
            // Ping und ein Pong alle 30 s – das Modem kommt öfter zur Ruhe).
            while (isActive) {
                delay(PING_INTERVAL_MS)
                if (System.currentTimeMillis() - lastHeard.get() >= PING_INTERVAL_MS - PING_SLACK_MS) ask(obj("t" to "ping"))
            }
        }
        launch {
            // Der Node beantwortet jede Anfrage sofort. Bleibt alles still, hängt die Steuerverbindung
            // (Funkloch, neue IP) – neu verbinden, statt bis zur Zeitüberschreitung ins Leere zu fragen.
            while (isActive) {
                open.first { it }
                delay(WATCHDOG_TICK_MS)
                val asked = askedAt.get()
                val now = System.currentTimeMillis()
                val short = deadline.get()
                // Ein großer Umschlag fürs Postfach geht gerade raus bzw. kommt herein: Ein Ping dahinter wartet nur.
                val bulk = mailboxLinks[mboxKey]?.takeIf { it.link === link }?.let { it.busy.get() > 0 || now < it.quietUntil } == true
                if (!bulk && asked != 0L && (now - asked > REPLY_TIMEOUT_MS || short != 0L && now > short)) {
                    Log.i(TAG, "Mesh-Node $node antwortet nicht${if (short != 0L) " (nach Stille)" else ""} – neu verbinden")
                    link.close()
                    break
                }
            }
        }
        launch {
            // Neues Standardnetz (WLAN ↔ Mobilfunk): Die Steuerverbindung zieht sofort mit um, statt auf dem
            // alten Netz zu hängen. Bestehende Tunnel (laufende Anrufe) bleiben davon unberührt.
            networkEpoch.first { it != epoch }
            Log.i(TAG, "Netzwechsel – Mesh-Node $node neu verbinden")
            link.close()
        }
        launch {
            // Anruf ohne brauchbare Verbindung (Netzwechsel, Funkloch): alle 2 s einen Tunnel anfragen, auch
            // ohne Erreichbarkeitsmeldung. Das Gerät mit dem kleineren Schlüssel sofort, das andere eine Runde
            // später – sonst kreuzen sich oft zwei Tunnel.
            host.callPeers.collectLatest { peers ->
                val keys = peers - myKey
                if (keys.isEmpty()) return@collectLatest
                val missing = HashMap<String, Int>()
                while (true) {
                    for (key in keys) {
                        if (!relevant(key)) continue
                        if (host.hasLinkToKey(key)) {
                            missing.remove(key)
                        } else {
                            val n = (missing[key] ?: 0) + 1
                            missing[key] = n
                            if (n > (if (myKey < key) 0 else 1)) requestTunnel(key, CALL_TUNNEL_RETRY_MS)
                        }
                    }
                    delay(CALL_CHECK_MS)
                }
            }
        }
        launch {
            // Wartende Nachrichten (auch an Geräte, die uns nicht beobachten, etwa Gruppenmitglieder):
            // sofort, wenn etwas Neues wartet, danach in Abständen erneut.
            wanted.collect { keys ->
                (keys - waiting.getAndSet(keys)).forEach { requestTunnel(it) }
            }
        }
        if (guest) launch {
            // Neu eingeplante Schlüssel auf diesem Gast-Node gleich anfragen (wartende Nachrichten, Anruf) – nicht erst
            // in der nächsten Runde.
            guestKeys.map { it[node].orEmpty() }.distinctUntilChanged().collect { keys ->
                keys.forEach { key -> if (key in waiting.get() || key in host.callPeers.value) requestTunnel(key) }
            }
        }
        launch {
            // Direkte Verbindung (WLAN, Bluetooth) abgerissen: gleich über den Node, nicht erst beim
            // nächsten Durchgang – sofern die Gegenseite dort ist oder etwas für sie wartet.
            host.linkLost.collect { key ->
                if (!relevant(key)) return@collect
                pendingSince.remove(key)
                when (key) {
                    // Wer den Abriss zuerst merkt (etwa beim eigenen Netzwechsel), fragt sofort an.
                    in host.callPeers.value -> requestTunnel(key, CALL_TUNNEL_RETRY_MS)
                    in online -> onPeerOnline(key)
                    in waiting.get() -> requestTunnel(key)
                }
            }
        }
        launch {
            var ticks = 0
            while (isActive) {
                delay(RECHECK_INTERVAL_MS)
                // Verbindung abgerissen (z. B. WLAN verlassen), beide aber noch am Node? Neu aufbauen.
                online.forEach { onPeerOnline(it) }
                if (++ticks % WANTED_EVERY_TICKS == 0) waiting.get().forEach { requestTunnel(it) }
            }
        }
        while (isActive) {
            val m = runInterruptible { link.receive() }
            lastHeard.set(System.currentTimeMillis())
            when (m.str("t")) {
                "ping" -> link.send(obj("t" to "pong"))
                "pong" -> answered()
                // „gate“ beim Ziel: Der Node hat die Anfrage, „ready“ bzw. „unavailable“ folgt, sobald das Ziel entscheidet.
                "pending" -> answered()
                "online" -> {
                    val keys = m["keys"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
                    val (computers, reported) = RelayLinks.split(keys, linkKeys.value)
                    val peers = RelayLinks.reported(reported, relevant, MAX_WATCH)
                    setLinkOnline(node, computers)
                    computers.forEach { _linkAnnounced.tryEmit(it) }
                    online.retainAll(peers.toSet())
                    online += peers
                    peers.forEach { onPeerOnline(it) }
                }
                "presence" -> {
                    val key = m.str("key") ?: continue
                    if (key in linkKeys.value) {
                        // Verknüpfter Computer bzw. Browser: nur merken – verbinden tut DesktopBridge.
                        val now = linkOnlineByNode[node].orEmpty()
                        val there = m["online"]?.jsonPrimitive?.contentOrNull == "true"
                        setLinkOnline(node, if (there) now + key else now - key)
                        if (there) _linkAnnounced.tryEmit(key)
                        continue
                    }
                    if (m["online"]?.jsonPrimitive?.contentOrNull == "true") {
                        // Mehr als die beobachteten kann es nicht geben – was der Node darüber hinaus nennt, zählt nicht.
                        if (key !in online && online.size >= MAX_WATCH || RelayLinks.reported(listOf(key), relevant, 1).isEmpty()) continue
                        online += key
                        // Neu angemeldet: Anfragen an die alte Steuerverbindung laufen ins Leere.
                        pendingSince.remove(key)
                        onPeerOnline(key)
                    } else {
                        online -= key
                    }
                }
                "ready" -> {
                    answered()
                    val ref = m["ref"]?.jsonPrimitive?.intOrNull ?: continue
                    linkRefs.remove(ref)?.let {
                        it.complete(m.str("token"))
                        continue
                    }
                    val key = refs.remove(ref) ?: continue
                    val token = m.str("token") ?: continue
                    launch {
                        val stream = opening { RelayControl.openData(node, token, guest) }
                        if (stream == null) {
                            pendingSince.remove(key)
                            return@launch
                        }
                        val remote = host.connectStream(stream, TransportKind.RELAY)
                        if (remote != key) Log.w(TAG, "Tunnel zu ${key.take(8)} landete bei ${remote?.take(8)}")
                        pendingSince.remove(key)
                    }
                }
                "incoming" -> {
                    val token = m.str("token") ?: continue
                    // Blockierte: ablehnen – mit „gate“ hört der Anfragende dann nur „unavailable“, wie wenn wir nicht da wären,
                    // und unser Hello (Name, Info) erreicht ihn nicht. Verknüpfte Computer fragen keine Tunnel an – das tut
                    // immer das Handy (openLink).
                    // Auch zu viele auf einmal: Jedes Angebot kostet hier Thread und Socket, und der Node (auch ein fremder, als Gast)
                    // könnte beliebig viele melden. Wer es ernst meint, fragt nach einer Weile noch einmal.
                    if (accepting.get() >= MAX_INCOMING || m.str("from").let { it == null || it in linkKeys.value || host.refuses(it) }) {
                        link.send(obj("t" to "decline", "token" to token))
                        continue
                    }
                    Log.d(TAG, "Tunnel von ${m.str("from")?.take(8)} angeboten")
                    accepting.incrementAndGet()
                    launch {
                        val stream = try {
                            opening { RelayControl.openData(node, token, guest) }
                        } finally {
                            accepting.decrementAndGet()
                        } ?: return@launch
                        // Annehmen entscheidet die Engine (auch blockierte Geräte, die wir hier noch nicht kannten).
                        host.onStream(stream, TransportKind.RELAY, initiator = false)
                    }
                }
                // Nicht erreichbar: keine Sperre bis zum nächsten Versuch, der kommt ohnehin erst später.
                "unavailable" -> m["ref"]?.jsonPrimitive?.intOrNull?.also { answered() }?.also { linkRefs.remove(it)?.complete(null) }?.let { refs.remove(it) }?.let {
                    pendingSince.remove(it)
                    Log.d(TAG, "${it.take(8)} ist nicht am Mesh-Node")
                }
                "dir-registered", "dir-removed", "dir-result" -> {
                    val ref = m["ref"]?.jsonPrimitive?.intOrNull ?: continue
                    dir?.pending?.remove(ref)?.complete(m)
                }
                // Postfach (mesh.Mailbox): Antworten an die laufende Anfrage; „neu abgelegt“ nur vom eigenen Node.
                "mbox-new" -> if (!guest) _mailboxNews.tryEmit(mboxKey)
                in MAILBOX_REPLIES -> {
                    val ref = m["ref"]?.jsonPrimitive?.intOrNull ?: continue
                    mailboxLinks[mboxKey]?.takeIf { it.link === link }?.pending?.get(ref)?.trySend(m)
                }
            }
        }
    }

    companion object {
        private const val TAG = "RelayTransport"
        const val DEFAULT_NODE = "mesh-node1.3xd.eu:47480"
        private const val MIN_BACKOFF_MS = 3_000L
        private const val MAX_BACKOFF_MS = 120_000L

        /** Während eines Anrufs höchstens so lange zwischen zwei Verbindungsversuchen. */
        private const val CALL_MAX_BACKOFF_MS = 2_000L

        /** Steuerverbindung lief so lange: danach gleich ([QUICK_RETRY_MS]) neu verbinden. */
        private const val STABLE_MS = 10_000L
        private const val QUICK_RETRY_MS = 500L
        private const val WATCHDOG_TICK_MS = 1_000L
        private const val REPLY_TIMEOUT_MS = 6_000L

        /** So lange nichts vom Node: Die nächste Anfrage bekommt nur [QUIET_REPLY_MS] Frist ([check]). Der Node antwortet sofort. */
        private const val QUIET_MS = 10_000L
        private const val QUIET_REPLY_MS = 3_000L

        /** So lange unbeantwortet: keine weiteren Anfragen auf diese Steuerverbindung. */
        private const val UNANSWERED_MS = 1_500L

        /** Anruf ohne Verbindung: so oft prüfen bzw. höchstens so oft einen Tunnel anfragen. */
        private const val CALL_CHECK_MS = 2_000L
        private const val CALL_TUNNEL_RETRY_MS = 5_000L
        private const val PING_INTERVAL_MS = 30_000L

        /** Kam vom Node seit [PING_INTERVAL_MS] minus so viel etwas, braucht es keinen eigenen Ping. */
        private const val PING_SLACK_MS = 1_000L

        /** So lange bleibt ein Gast-Node verbunden, nachdem er aus der Planung fiel (Antworten, Quittungen, Rückweg). */
        const val GUEST_LINGER_MS = 90_000L
        private const val TUNNEL_RETRY_MS = 30_000L
        private const val SECOND_SIDE_DELAY_MS = 4_000L
        private const val RECHECK_INTERVAL_MS = 15_000L
        /** Wartende Nachrichten: jede Minute erneut anfragen. */
        private const val WANTED_EVERY_TICKS = 4
        private const val MAX_WATCH = 5000

        /** So viele angebotene Tunnel baut eine Steuerverbindung zugleich auf. */
        private const val MAX_INCOMING = 32
        private const val DIRECTORY_TIMEOUT_MS = 10_000L

        /** So lange auf ready bzw. unavailable für einen Tunnel zu einem verknüpften Computer warten. */
        private const val LINK_REPLY_MS = 6_000L

        /** Postfach: so lange auf die Antwort warten – ein Umschlag bis 768 KiB geht auch über ein langsames Mobilnetz. */
        const val MAILBOX_TIMEOUT_MS = 90_000L

        /**
         * Antworten des Nodes auf Postfach-Anfragen (meshup_node/internal/mailbox) – sie gehen an die wartende Anfrage ([mailboxCall]).
         * Fehlt hier ein Typ, läuft die Anfrage in die Zeitüberschreitung, obwohl der Node geantwortet hat.
         */
        internal val MAILBOX_REPLIES = setOf("mbox-opened", "mbox-closed", "mbox-item", "mbox-fetched", "mbox-acked", "mbox-stored", "mbox-fanned")
        const val DEFAULT_PORT = 47480

        /** "host", "host:port" oder "[IPv6]:port"; ohne Port gilt der Standard-Port der Nodes. */
        fun parseNode(node: String): Pair<String, Int>? {
            val t = node.trim()
            val hasPort = if (t.startsWith("[")) t.substringAfter(']', "").startsWith(":") else t.count { it == ':' } == 1
            val (h, p) = TcpTransport.parseAddress(t) ?: return null
            if (h.isBlank()) return null
            return h to if (hasPort) p else DEFAULT_PORT
        }

        /** Einheitliche Schreibweise zum Speichern, mit Port; null bei ungültiger Eingabe. */
        fun normalizeNode(node: String): String? =
            parseNode(node)?.let { (h, p) -> if (h.contains(':')) "[$h]:$p" else "$h:$p" }

        private fun hostOf(node: String): String = parseNode(node)?.first ?: node

        private fun obj(vararg pairs: Pair<String, Any>): JsonObject = JsonObject(
            pairs.associate { (k, v) ->
                k to when (v) {
                    is JsonArray -> v
                    is Number -> JsonPrimitive(v)
                    is Boolean -> JsonPrimitive(v)
                    else -> JsonPrimitive(v.toString())
                }
            },
        )

        private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}

/**
 * Reine Logik zu verknüpften Computern am Node (testbar ohne Netz): was beobachtet wird, was davon Computer sind, über
 * welchen Node ein Tunnel zuerst versucht wird.
 */
internal object RelayLinks {
    /** Beobachtete Schlüssel: verknüpfte Computer zuerst (sie dürfen nie wegfallen), dann Kontakte; ohne den eigenen. */
    fun watchList(contacts: Set<String>, links: Set<String>, myKey: String, max: Int): List<String> =
        // Nur MeshUp-Schlüssel – x:-IDs (Netze über eine Bridge) erfährt kein Mesh-Node.
        (links + contacts).filter { it != myKey && eu.threedns.meshup.networks.NetIds.isKey(it) }.distinct().take(max)

    /** Gemeldete Schlüssel aufteilen: verknüpfte Computer und Mesh-Geräte. */
    fun split(keys: Collection<String>, links: Set<String>): Pair<Set<String>, Set<String>> {
        val (computers, peers) = keys.partition { it in links }
        return computers.toSet() to peers.toSet()
    }

    /**
     * Als erreichbar gemeldete Mesh-Geräte, die zählen: nur MeshUp-Schlüssel, die hier gesucht sind ([relevant]), und höchstens so
     * viele, wie beobachtet werden ([max]) – der Node könnte sonst beliebig viele nennen, und jeder bliebe im Speicher.
     */
    fun reported(keys: Collection<String>, relevant: (String) -> Boolean, max: Int): List<String> =
        keys.asSequence().filter { eu.threedns.meshup.networks.NetIds.isKey(it) && relevant(it) }.distinct().take(max).toList()

    /**
     * Nachricht des Nodes lesen. Der Parser ruft sich je Ebene selbst auf: Hunderttausende öffnende Klammern (auch von einem
     * fremden Node, als Gast) ließen den Stapel überlaufen – das wäre keine Exception, sondern beendete die App.
     */
    fun parse(text: String): JsonObject = try {
        Json.parseToJsonElement(text).jsonObject
    } catch (e: StackOverflowError) {
        throw ProtocolException("Nachricht zu tief verschachtelt")
    }

    /** Verbundene Nodes, die zuerst, an denen [key] gerade gemeldet ist. */
    fun nodeOrder(onlineByNode: Map<String, Set<String>>, connected: List<String>, key: String): List<String> =
        connected.sortedBy { if (key in onlineByNode[it].orEmpty()) 0 else 1 }
}

/** Fähigkeiten des Nodes aus der Handshake-Nachricht 2 (z. B. "dir"); ältere Nodes: keine. */
private fun RelayControl.features(): Set<String> =
    (info["features"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet().orEmpty()

/** Offene Verzeichnis-Anfragen einer Steuerverbindung, nach ref. */
private class DirectoryLink(val link: RelayControl) {
    val nextRef = AtomicInteger(1)
    val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonObject>>()
}

/** Offene Postfach-Anfragen einer Steuerverbindung, nach ref; [busy] = laufende, [quietUntil] = Wachhund still bis dahin. */
private class MailboxLink(val link: RelayControl) {
    val nextRef = AtomicInteger(1)
    val pending = ConcurrentHashMap<Int, Channel<JsonObject>>()
    val busy = AtomicInteger(0)

    @Volatile
    var quietUntil = 0L
}

/** Postfach-Angaben aus der Handshake-Nachricht 2 (`mbox`, `wake.hosts`) – Grenzen, die der Node nennt. */
private fun RelayControl.mailboxNode(node: String, guest: Boolean, session: Long): RelayTransport.MailboxNode {
    val mbox = info["mbox"] as? JsonObject
    val max = (mbox?.get("max") as? JsonPrimitive)?.intOrNull ?: 0
    val days = (mbox?.get("days") as? JsonPrimitive)?.intOrNull ?: 0
    val slots = (mbox?.get("slots") as? JsonPrimitive)?.booleanOrNull == true
    val hosts = ((info["wake"] as? JsonObject)?.get("hosts") as? JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.lowercase() }?.toSet().orEmpty()
    val fan = (mbox?.get("fan") as? JsonObject)?.let { f ->
        fun int(k: String) = (f[k] as? JsonPrimitive)?.intOrNull ?: 0
        // Nachrichten liest die App bis 1,25 MiB, der Node nimmt Sammel-Ablagen bis zu seiner Grenze an.
        RelayTransport.FanLimits(int("items").coerceIn(0, 4096), int("blob").coerceIn(0, 768 * 1024), int("env"), int("message").coerceIn(0, 4 * 1024 * 1024))
            .takeIf { it.items > 0 && it.blob > 0 && it.message > 0 }
    }
    return RelayTransport.MailboxNode(node, nodeKey, max.coerceIn(0, 768 * 1024), days, hosts, guest, session, slots, fan)
}

/** Schreibweise der Nodes für das Postfach: wie in den Hinweisen der Gegenüber (mesh.NodeHints.normalize), sonst unverändert. */
internal object NodeHintsKey {
    fun of(node: String): String = eu.threedns.meshup.mesh.NodeHints.normalize(node) ?: node
}

/** Steuerverbindung zu einem Mesh-Node: Noise_XX mit dem eigenen Schlüssel, danach JSON in Stücken. */
private class RelayControl private constructor(
    private val socket: Socket,
    private val send: CipherState,
    private val recv: CipherState,
    val info: JsonObject,
    /** Statischer Schlüssel des Nodes aus dem Handshake (für das Postfach, mesh.MailboxKeys). */
    val nodeKey: ByteArray,
) : Closeable {
    private val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 16 * 1024))
    private val inp = DataInputStream(BufferedInputStream(socket.getInputStream(), 16 * 1024))
    private val writeLock = Any()

    fun send(message: JsonObject) {
        val bytes = message.toString().encodeToByteArray()
        synchronized(writeLock) {
            var offset = 0
            while (true) {
                val n = minOf(CHUNK, bytes.size - offset)
                val last = offset + n >= bytes.size
                val plain = ByteArray(1 + n)
                plain[0] = if (last) 1 else 0
                System.arraycopy(bytes, offset, plain, 1, n)
                val cipher = send.encryptWithAd(EMPTY, plain)
                out.writeShort(cipher.size)
                out.write(cipher)
                offset += n
                if (last) break
            }
            out.flush()
        }
    }

    fun receive(): JsonObject {
        val buffer = ByteArrayOutputStream()
        while (true) {
            val plain = recv.decryptWithAd(EMPTY, readFrame(inp))
            if (plain.isEmpty()) throw ProtocolException("Leeres Stück")
            buffer.write(plain, 1, plain.size - 1)
            if (buffer.size() > MAX_MESSAGE) throw ProtocolException("Nachricht zu groß")
            if (plain[0].toInt() and 1 == 1) break
        }
        return RelayLinks.parse(buffer.toString(Charsets.UTF_8.name()))
    }

    override fun close() {
        runCatching { socket.close() }
    }

    companion object {
        private val EMPTY = ByteArray(0)
        private val MAGIC_CONTROL = byteArrayOf(0x4d, 0x53, 0x48, 0x52, 0x01) // „MSHR“ 1
        private val MAGIC_DATA = byteArrayOf(0x4d, 0x53, 0x48, 0x52, 0x02) // „MSHR“ 2
        private val PROLOGUE = "MeshUp-relay/1".toByteArray()
        private const val CHUNK = 60_000

        /** Postfach: ein Umschlag bis 768 KiB als Base64 (1 MiB) samt JSON drumherum. */
        private const val MAX_MESSAGE = 1280 * 1024
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val HANDSHAKE_TIMEOUT_MS = 10_000
        private const val IDLE_TIMEOUT_MS = 90_000

        /**
         * Socket zum Node: alle aufgelösten Adressen der Reihe nach, damit ein kaputtes IPv6 (oder
         * IPv4) im aktuellen Netz nicht die ganze Verbindung verhindert.
         */
        private fun open(node: String, guest: Boolean = false): Socket {
            val (h, p) = RelayTransport.parseNode(node) ?: throw IllegalArgumentException("Ungültige Adresse $node")
            // Mit Proxy (net.NetProxy): der Name geht an den Proxy, hier wird nichts aufgelöst – und nie direkt daran vorbei.
            // Lokale IP-Adressen (Node im eigenen Netz) bleiben direkt – für Gast-Nodes gilt dann die Prüfung unten.
            NetProxy.forHost(h)?.let { proxy ->
                val socket = NetProxy.connect(proxy, h, p, CONNECT_TIMEOUT_MS)
                socket.tcpNoDelay = true
                return socket
            }
            var last: Exception? = null
            for (address in InetAddress.getAllByName(h)) {
                // Adressen von Gast-Nodes stammen von anderen: nie aufs eigene Gerät oder ins lokale Segment zeigen lassen.
                if (guest && (address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress || address.isMulticastAddress)) continue
                val socket = Socket()
                try {
                    socket.connect(InetSocketAddress(address, p), CONNECT_TIMEOUT_MS)
                    socket.tcpNoDelay = true
                    return socket
                } catch (e: Exception) {
                    runCatching { socket.close() }
                    last = e
                }
            }
            throw last ?: java.io.IOException("Keine Adresse für $h")
        }

        fun connect(node: String, identity: KeyPair, guest: Boolean = false): RelayControl {
            val socket = open(node, guest)
            try {
                socket.soTimeout = HANDSHAKE_TIMEOUT_MS
                val out = DataOutputStream(socket.getOutputStream())
                val inp = DataInputStream(socket.getInputStream())
                val hs = HandshakeState(HandshakePattern.XX, true, PROLOGUE, identity)
                out.write(MAGIC_CONTROL)
                writeFrame(out, hs.writeMessage(EMPTY))
                val info = hs.readMessage(readFrame(inp))
                writeFrame(out, hs.writeMessage("{\"version\":1}".toByteArray()))
                val (send, recv) = hs.split()
                socket.soTimeout = IDLE_TIMEOUT_MS
                val infoJson = runCatching { Json.parseToJsonElement(info.decodeToString()).jsonObject }.getOrElse { JsonObject(emptyMap()) }
                return RelayControl(socket, send, recv, infoJson, hs.remoteStaticKey?.copyOf() ?: ByteArray(0))
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw e
            }
        }

        /** Datenverbindung zum Token: danach ein durchgereichter Tunnel zum anderen Gerät. */
        fun openData(node: String, tokenBase64: String, guest: Boolean = false): SocketStream = SocketStream(openDataSocket(node, tokenBase64, guest))

        /**
         * Wie [openData], aber der rohe Socket – für den Tunnel zu einem verknüpften Computer (DesktopLink). [guest]: Für die
         * Datenverbindung zu einem Gast-Node gilt dieselbe Adressprüfung wie für seine Steuerverbindung ([open]) – der Name wird
         * hier neu aufgelöst und könnte inzwischen woandershin zeigen.
         */
        fun openDataSocket(node: String, tokenBase64: String, guest: Boolean = false): Socket {
            val socket = open(node, guest)
            try {
                val token = Base64.getDecoder().decode(tokenBase64)
                socket.getOutputStream().apply {
                    write(MAGIC_DATA + token)
                    flush()
                }
                return socket
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw e
            }
        }

        private fun writeFrame(out: DataOutputStream, message: ByteArray) {
            out.writeShort(message.size)
            out.write(message)
            out.flush()
        }

        private fun readFrame(inp: DataInputStream): ByteArray {
            val len = inp.readUnsignedShort()
            if (len == 0) throw ProtocolException("Leere Noise-Nachricht")
            return ByteArray(len).also { inp.readFully(it) }
        }
    }
}
