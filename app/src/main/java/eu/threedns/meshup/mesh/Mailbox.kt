package eu.threedns.meshup.mesh

import android.content.SharedPreferences
import android.util.Log
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.PeerNodes
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.mesh.protocol.MailboxHint
import eu.threedns.meshup.mesh.transport.RelayTransport
import eu.threedns.meshup.networks.NetIds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Postfach auf dem Mesh-Node (meshup_node/internal/mailbox): Bisher wartete eine Nachricht an einen schlafenden oder ausgeschalteten
 * Empfänger im Postausgang des Absenders, bis beide zugleich erreichbar waren – ging der Absender vorher offline, kam nichts an.
 * Jetzt legt der Absender, was er nicht zustellen kann, im Postfach des Nodes ab, an dem der Empfänger hängt; der Empfänger holt
 * beim nächsten Verbinden ab, bestätigt, und der Node löscht sofort. Danach laufen Quittung (über den Zustellweg, siehe
 * delivery.RouteReports) und Lesebestätigungen wie gewohnt.
 *
 * Eigenes Postfach: auf jedem eigenen Node, der es anbietet ("mbox"), bei jedem Verbinden eingerichtet bzw. erneuert (mbox-open)
 * – mit Kennung und Schlüssel aus einem Geheimnis dieses Geräts ([MailboxKeys]), der eigenen Push-Adresse (nur, wenn der Node
 * dorthin wecken darf) und den Kennungen blockierter Kontakte (deren Token gelten dann nicht mehr). Abgeholt wird nach dem
 * Einrichten, wenn der Node etwas Neues meldet (mbox-new) und nach einem Weckruf ([poke]). Aus: Postfach schließen (samt Inhalt).
 *
 * Kontakte erfahren die eigenen Postfächer samt einem Ablage-Token nur für sie im Profil und im Node-Hinweis ([hintsFor],
 * eu.threedns.meshup.mesh.protocol.Payload.Nodes) – ändern sie sich, gibt es einen neuen Hinweis ([onHintsChanged]).
 *
 * Ablegen ([deposit]): eigene Umschläge an Geräte, die gerade nicht verbunden sind ([MailboxRules.due]), in deren Postfach an
 * einem verbundenen Node (eigener oder Gast-Node, mesh.GuestNodes); vor dem Einschlafen alles, was noch wartet ([flush]). Nie
 * Status, nie von Pseudonymen ([MailboxState.NEVER]); „zuletzt online“ nur mit Platz ([MailboxRules.slot]). Jeder Umschlag
 * höchstens einmal; was doch noch direkt ankommt, verwirft der Empfänger über seine ID (Grabstein). Abgelegt = ✓ wie „an ein
 * Gerät übergeben“ ([onDeposited]).
 *
 * Sammel-Ablage ([fans], Node-Fähigkeit `fan`, docs/plan-sender-keys.md Etappe 1): Umschläge mit demselben Inhalt an mehrere
 * Geräte (Gruppe, Stand), deren Postfach-Hinweis es erlaubt, gehen in **einer** Anfrage je Node (mbox-fan): einmal der Blob, je Gerät
 * ein kleiner Umschlag ([Outbox.sealShared]) – und das sofort: Wer am Node ist, hört „neu“ und holt
 * gleich ab, statt dass ein Tunnel je Gerät den ganzen Inhalt trägt. Alles andere wie bisher einzeln. Abholen: Der Blob kommt mit dem
 * Eintrag und geht samt Umschlag an die Engine ([MeshEngine.receiveFromMailbox]).
 *
 * Gespeichert (SharedPreferences [prefs]): das Geheimnis, die eingerichteten Postfächer (Node → Schlüssel des Nodes, Kennung),
 * was den Kontakten zuletzt gemeldet wurde und welchen Gruppen-Admins wir unsere Postfächer genannt haben ([hintedAdmins]). Ins Log kommen nur Anzahlen und Rechnernamen der Nodes, keine Schlüssel oder Kennungen.
 */
class Mailbox(
    private val engine: MeshEngine,
    private val relay: RelayTransport,
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val peerNodes: PeerNodes,
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope,
    /** Sammel-Ablage: Inhalte an mehrere Geräte (null = aus). */
    private val fans: FanStore? = null,
    /** Sammel-Ablage: kleiner Umschlag zu einem Verweis (data.Outbox.sealShared). */
    private val sealShared: (suspend (FanStore.Ref) -> ByteArray?)? = null,
) {
    /** Umschlag liegt im Postfach – Häkchen und Zustellweg (IncomingHandler.onEnvelopeDeposited). */
    var onDeposited: (suspend (envelopeId: String, hops: Int) -> Unit)? = null

    /** Eigene Postfächer haben sich geändert – den Kontakten einen neuen Hinweis schicken (ChatRepository.announceNodes). */
    var onHintsChanged: (suspend () -> Unit)? = null

    private val envelopes = db.envelopes()

    /** Ein eingerichtetes eigenes Postfach: Schlüssel des Nodes und Kennung (Hex), [wake] = der Node kann uns wecken. */
    @Serializable
    data class Opened(val nodeKey: String, val id: String, val wake: Boolean = false)

    private val json = Json { ignoreUnknownKeys = true }
    private val openedSerializer = MapSerializer(String.serializer(), Opened.serializer())

    /** Eingerichtete eigene Postfächer je Node (Schreibweise wie NodeHints) – auch ohne Verbindung (für Profile, Hinweise). */
    private val opened = MutableStateFlow(loadOpened())

    /** Geheimnis dieses Geräts für Kennung, Schlüssel und Token (32 Byte); beim ersten Gebrauch erzeugt. */
    private val master: ByteArray by lazy { loadSecret() }

    /** Je Node: womit er in dieser Verbindung schon eingerichtet ist (Verbindung, Kennung, Push, Sperren) – nicht doppelt. */
    private val openedWith = ConcurrentHashMap<String, Int>()
    private val closedIn = ConcurrentHashMap<String, Long>()
    private val fetchLock = Mutex()
    private val courierLock = Mutex()

    /** Umschlag → frühestens wieder versuchen (voll, zu groß); Node → vorerst nichts (zu viele, keine Antwort). */
    private val retryAt = ConcurrentHashMap<String, Long>()
    private val pausedUntil = ConcurrentHashMap<String, Long>()

    fun start() {
        scope.launch { ownBoxes() }
        scope.launch { relay.mailboxNews.collect { node -> scope.launch { fetch(node) } } }
        scope.launch { courier() }
        scope.launch { announcements() }
    }

    // ---------------------------------------------------------------- eigenes Postfach

    /** Eigene Postfächer bei jeder Änderung von Verbindungen, Schalter, Push-Adresse und Sperren abgleichen. */
    private suspend fun ownBoxes() {
        val blocked = db.contacts().observeAll()
            .map { list -> list.filter { it.blocked && NetIds.isKey(it.key) }.mapTo(sortedSetOf()) { it.key } }
            .distinctUntilChanged()
        val options = settings.settings.map { Triple(it.mailboxEnabled, it.advertisedPushEndpoint, it.meshNodes) }.distinctUntilChanged()
        // Nur eigene Nodes – kommen und gehen Gast-Verbindungen, ändert sich am eigenen Postfach nichts.
        val own = relay.mailboxNodes.map { nodes -> nodes.filterValues { !it.guest } }.distinctUntilChanged()
        combine(own, options, blocked) { nodes, p, b -> Triple(nodes, p, b) }
            .collectLatest { (nodes, p, b) ->
                runCatching { syncOwn(nodes, p.first, p.second, b) }.onFailure { Log.w(TAG, "Eigenes Postfach abgleichen", it) }
            }
    }

    private suspend fun syncOwn(nodes: Map<String, RelayTransport.MailboxNode>, enabled: Boolean, push: String?, blocked: Set<String>) {
        // Konto zieht um (MeshEngine.holding): das Postfach gehört gleich dem neuen Handy mit demselben Schlüssel – nicht
        // einrichten (der Node zöge sonst dessen Inhalt zurück in dieses). Bricht der Umzug ab, verbindet die Engine neu.
        if (engine.holding) return
        if (!enabled) {
            // Kontakte erfahren sofort, dass es keins mehr gibt; die Nodes schließen beim nächsten Verbinden.
            if (opened.value.isNotEmpty()) {
                markClosing(opened.value.keys)
                saveOpened(emptyMap())
            }
            openedWith.clear()
        } else if (closing().isNotEmpty()) {
            // Wieder an, bevor alle geschlossen waren: Kennung und Schlüssel sind dieselben, das Einrichten erneuert sie.
            prefs.edit().remove(KEY_CLOSING).apply()
        }
        val advertised = NodeHints.advertised(true, settings.settings.value.meshNodes).toSet()
        // Aus der Liste entfernte Nodes: vergessen (der Node löscht das Postfach nach 30 Tagen ohne Erneuerung).
        if (opened.value.keys.any { it !in advertised }) saveOpened(opened.value.filterKeys { it in advertised })
        for ((node, info) in nodes) {
            if (info.nodeKey.size != 32) continue
            if (!enabled) {
                if (node in closing() && closedIn[node] != info.session) {
                    closedIn[node] = info.session
                    val reply = relay.mailboxCall(node, buildJsonObject { put("t", "mbox-close") }, "mbox-closed")
                    if (reply != null) {
                        Log.i(TAG, "Postfach auf ${hostOf(node)} geschlossen")
                        markClosing(closing() - node, replace = true)
                    }
                }
                continue
            }
            if (node !in advertised) continue
            val id = MailboxKeys.boxId(master, info.nodeKey)
            val key = MailboxKeys.boxKey(master, info.nodeKey)
            val wakePush = push?.takeIf { MailboxRules.pushAllowed(it, info.wakeHosts) }
            val revoked = blocked.map { MailboxKeys.label(master, info.nodeKey, it.hexToBytes()).toHex() }.sorted()
            val signature = listOf(info.session, id.toHex(), wakePush, revoked).hashCode()
            if (openedWith[node] == signature) continue
            val message = buildJsonObject {
                put("t", "mbox-open")
                put("id", id.toHex())
                put("key", key.toHex())
                if (wakePush != null) put("push", wakePush)
                put("revoked", JsonArray(revoked.map { JsonPrimitive(it) }))
            }
            val reply = relay.mailboxCall(node, message, "mbox-opened") ?: continue
            openedWith[node] = signature
            if (reply.bool("ok") != true) {
                Log.w(TAG, "Postfach auf ${hostOf(node)} nicht eingerichtet: ${reply.str("error")}")
                if (node in opened.value) saveOpened(opened.value - node)
                continue
            }
            val box = Opened(info.nodeKey.toHex(), id.toHex(), reply.bool("wake") == true)
            if (opened.value[node] != box) {
                Log.i(TAG, "Postfach auf ${hostOf(node)} eingerichtet${if (box.wake) ", der Node weckt per Push" else ""}")
                saveOpened(opened.value + (node to box))
            }
            if ((reply.int("count") ?: 0) > 0) scope.launch { fetch(node) }
        }
    }

    /** Nach einem Weckruf: auf allen eigenen Nodes nachsehen (die Steuerverbindung stand vielleicht schon). */
    fun poke() {
        if (!settings.settings.value.mailboxEnabled) return
        relay.mailboxNodes.value.filterValues { !it.guest }.keys.forEach { node -> scope.launch { fetch(node) } }
    }

    /**
     * Eigenes Postfach auf [node] leeren: abholen, an die Engine geben ([MeshEngine.receiveFromMailbox]) und bestätigen – was gerade
     * nicht angenommen wird, bleibt liegen. In Runden zu höchstens einigen Umschlägen (der Node begrenzt), weiter ab dem letzten.
     */
    suspend fun fetch(node: String) {
        if (!settings.settings.value.mailboxEnabled || !engine.running || engine.holding) return
        fetchLock.withLock {
            var after: Pair<String, Long>? = null
            var total = 0
            var rounds = 0
            while (rounds++ < MAX_FETCH_ROUNDS) {
                val items = mutableListOf<Triple<String, Long, ByteArray>>()
                val round = MailboxRules.FetchRound()
                val message = buildJsonObject {
                    put("t", "mbox-fetch")
                    after?.let { (id, at) ->
                        put("after", id)
                        put("afterAt", at)
                    }
                }
                val blobs = HashMap<String, ByteArray>()
                val done = relay.mailboxCall(node, message, "mbox-fetched") { m ->
                    if (m.str("t") != "mbox-item") return@mailboxCall
                    val id = m.str("id") ?: return@mailboxCall
                    // Mehr, als ein Node in einer Runde schicken darf, nicht im Speicher sammeln – der Rest kommt in der nächsten.
                    if (!round.take((m.str("env")?.length ?: 0) + (m.str("blob")?.length ?: 0))) return@mailboxCall
                    val bytes = m.str("env")?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() } ?: return@mailboxCall
                    // Sammel-Ablage: der Blob kommt mit dem Eintrag.
                    m.str("blob")?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }?.let { blobs[id] = it }
                    items += Triple(id, m.long("at") ?: 0L, bytes)
                } ?: break
                val ack = items.filter { (id, _, bytes) -> engine.receiveFromMailbox(bytes, blobs[id]) != MailboxIntake.HELD }.map { it.first }
                if (ack.isNotEmpty()) {
                    relay.mailboxCall(node, buildJsonObject {
                        put("t", "mbox-ack")
                        put("ids", JsonArray(ack.map { JsonPrimitive(it) }))
                    }, "mbox-acked")
                    total += ack.size
                }
                if (done.bool("busy") == true) {
                    delay(((done.long("retryAfter") ?: 2L).coerceIn(1, 30)) * 1000)
                    continue
                }
                if (done.bool("more") != true && !round.cut) break
                after = items.lastOrNull()?.let { it.first to it.second } ?: break
            }
            if (total > 0) Log.i(TAG, "$total Umschläge aus dem Postfach auf ${hostOf(node)} abgeholt")
        }
    }

    /**
     * Hinweise auf die eigenen Postfächer für Kontakt [contact] (Konto): Kennung und ein Ablage-Token nur für ihn. Leer, wenn das
     * Postfach aus ist, Mesh-Nodes aus sind oder er blockiert ist.
     */
    suspend fun hintsFor(contact: String): List<MailboxHint> {
        val s = settings.settings.value
        if (!s.mailboxEnabled || !s.meshNodesEnabled || !NetIds.isKey(contact)) return emptyList()
        if (db.contacts().get(contact)?.blocked == true) return emptyList()
        val advertised = NodeHints.advertised(true, s.meshNodes).toSet()
        val key = contact.hexToBytes()
        return opened.value.filterKeys { it in advertised }.map { (node, box) -> MailboxKeys.hint(master, node, box.nodeKey.hexToBytes(), key) }
    }

    /** Eigene Postfächer geändert (eingerichtet, Schalter, anderer Node): Kontakte bekommen einen neuen Hinweis – nicht bei jedem Start. */
    private suspend fun announcements() {
        combine(opened, settings.settings.map { it.mailboxEnabled }.distinctUntilChanged()) { boxes, enabled ->
            MailboxRules.fingerprint(enabled, boxes.mapValues { it.value.id })
        }.distinctUntilChanged().collectLatest { print ->
            val announced = prefs.getString(KEY_ANNOUNCED, null)
            if (print == announced) return@collectLatest
            // Noch nie etwas gemeldet und noch kein Postfach: nichts zu sagen.
            if (announced == null && print == MailboxRules.fingerprint(true, emptyMap())) {
                prefs.edit().putString(KEY_ANNOUNCED, print).apply()
                return@collectLatest
            }
            delay(ANNOUNCE_DELAY_MS)
            runCatching { onHintsChanged?.invoke() }
                .onSuccess { prefs.edit().putString(KEY_ANNOUNCED, print).apply() }
                .onFailure { Log.w(TAG, "Postfächer an Kontakte melden", it) }
        }
    }

    // ---------------------------------------------------------------- bei anderen ablegen

    /** Etwas wartet nur noch kurz ([MailboxRules.wait]): dann gleich wieder nachsehen, nicht erst beim nächsten Takt. */
    private val again = Channel<Unit>(Channel.CONFLATED)
    private var timer: Job? = null

    /** In [ms] Millisekunden wieder nachsehen (nur aus [deposit], also nie zweimal zugleich). */
    private fun lookAgain(ms: Long) {
        timer?.cancel()
        timer = scope.launch {
            delay(ms)
            again.trySend(Unit)
        }
    }

    /**
     * Bei jeder Änderung (Umschläge, Verbindungen, Nodes), sobald die Wartezeit eines Umschlags um ist ([lookAgain]), und alle
     * [COURIER_TICK_MS] nachsehen, was abzulegen ist.
     */
    private suspend fun courier() {
        val ticker = flow {
            while (true) {
                emit(Unit)
                delay(COURIER_TICK_MS)
            }
        }
        merge(ticker, again.receiveAsFlow(), engine.peers.map { }, relay.mailboxNodes.map { }, envelopes.observePendingDevices().map { })
            .conflate()
            .collect { runCatching { deposit(beforeSleep = false) }.onFailure { Log.w(TAG, "Ablegen im Postfach", it) } }
    }

    /** Die App schläft gleich ein: alles, was noch auf nicht verbundene Geräte wartet, jetzt ablegen. Liefert die Anzahl. */
    suspend fun flush(): Int = runCatching { deposit(beforeSleep = true) }.getOrElse {
        Log.w(TAG, "Ablegen vor dem Einschlafen", it)
        0
    }

    private suspend fun deposit(beforeSleep: Boolean): Int = courierLock.withLock {
        if (!settings.settings.value.mailboxEnabled || !engine.running || engine.holding) return 0
        val nodes = relay.mailboxNodes.value
        if (nodes.isEmpty()) return 0
        val now = System.currentTimeMillis()
        val linked = engine.peers.value.mapTo(HashSet()) { it.key }
        val connected = nodes.keys.filterTo(HashSet()) { (pausedUntil[it] ?: 0) <= now }
        // Nur Geräte mit einem Postfach auf einem Node, der gerade erreichbar ist: Sonst füllten die Umschläge an die übrigen die
        // Liste (CANDIDATE_LIMIT, älteste zuerst), und an alle anderen ginge nichts mehr ins Postfach.
        val devices = peerNodes.mailboxesFor(peerNodes.keysWithMailboxes().filter { it !in linked })
            .filterValues { hints -> hints.any { it.node in connected } }.keys.toList()
        if (devices.isEmpty()) return 0
        // „Zuletzt online“ nach allem anderen: Die Ablagen je Minute sind begrenzt, Nachrichten gehen vor. Was per Sammel-Ablage
        // gehen kann (Verweis in [fans]), ist sofort dran.
        // Was gerade auf einen neuen Versuch wartet (etwa ein volles Postfach), zählt nicht in die Grenze.
        val limit = CANDIDATE_LIMIT + retryAt.values.count { it > now }
        val waiting = devices.chunked(SQL_CHUNK).flatMap { envelopes.mailboxCandidates(now, it, limit) }.filter { (retryAt[it.id] ?: 0) <= now }
        if (!beforeSleep) {
            waiting.map { MailboxRules.wait(it, now, fan = fans?.ref(it.id) != null) }.filter { it in 1 until COURIER_TICK_MS }.minOrNull()?.let(::lookAgain)
        }
        val due = waiting
            .sortedWith(compareBy<eu.threedns.meshup.data.db.MailboxCandidate>({ it.messageId == eu.threedns.meshup.data.Outbox.SEEN_TAG }, { it.storedAt }))
            .filter { MailboxRules.due(it, linked, now, beforeSleep, shared = fans?.ref(it.id) != null) }
            .take(CANDIDATE_LIMIT)
        if (due.isEmpty()) return 0
        val hints = HashMap(peerNodes.mailboxesFor(due.map { it.device }))
        if (hints.isEmpty()) return 0
        // Sammel-Ablagen zuerst; was dort nicht ging, kommt unten einzeln dran (sofern es so weit ist).
        val fanned = fanOut(due, hints, nodes, connected, now)
        var stored = fanned.size
        for (c in due) {
            if (c.id in fanned || (!beforeSleep && MailboxRules.wait(c, now, fan = fans?.ref(c.id) != null) > 0)) continue
            // Mit Platz („zuletzt online“) nur an Nodes, die ihn kennen – sonst sammelten sich dort die Hinweise.
            val slot = MailboxRules.slot(c.messageId)
            val usable = if (slot == null) connected else connected.filterTo(HashSet()) { nodes[it]?.slots == true }
            val hint = MailboxRules.target(hints[c.device].orEmpty(), usable) ?: continue
            val node = nodes[hint.node] ?: continue
            val entity = envelopes.get(c.id) ?: continue
            if (entity.mailbox != MailboxState.OPEN || engine.isOnline(c.device)) continue
            if (node.maxEnvelope > 0 && entity.size > node.maxEnvelope) {
                retryAt[c.id] = Long.MAX_VALUE
                continue
            }
            val message = buildJsonObject {
                put("t", "mbox-put")
                put("id", hint.id)
                put("label", hint.label)
                put("token", hint.token)
                put("env", Base64.getEncoder().encodeToString(entity.data))
                put("wake", MailboxRules.wakes(c.messageId))
                if (slot != null) put("slot", slot)
            }
            val reply = relay.mailboxCall(hint.node, message, "mbox-stored")
            when (val o = MailboxRules.outcome(reply?.str("status"), reply?.bool("wake") == true, System.currentTimeMillis(), reply?.long("retryAfter"))) {
                is MailboxRules.Outcome.Deposited -> {
                    envelopes.setMailbox(c.id, o.state)
                    retryAt.remove(c.id)
                    fans?.done(c.id, viaFan = false)
                    stored++
                    runCatching { onDeposited?.invoke(c.id, entity.hops) }.onFailure { Log.w(TAG, "Häkchen nach dem Ablegen", it) }
                }
                is MailboxRules.Outcome.Retry -> retryAt[c.id] = o.at
                MailboxRules.Outcome.Forget -> {
                    Log.i(TAG, "Ein Postfach auf ${hostOf(hint.node)} gilt nicht mehr – bis das Gegenüber ein neues nennt")
                    peerNodes.forgetMailbox(c.device, hint.node)
                    hints[c.device] = hints[c.device].orEmpty().filter { it.node != hint.node }
                }
                is MailboxRules.Outcome.Pause -> {
                    pausedUntil[hint.node] = o.at
                    connected -= hint.node
                }
            }
        }
        if (stored > 0) Log.i(TAG, "$stored Umschläge im Postfach abgelegt${if (beforeSleep) " (vor dem Einschlafen)" else ""}")
        if (retryAt.size > RETRY_MAX) {
            retryAt.entries.removeIf { it.value <= now }
            // Zu Großes wartet ohne Frist ([Long.MAX_VALUE]) – vergessen, sobald es den Umschlag nicht mehr gibt.
            val left = retryAt.keys.toList().chunked(SQL_CHUNK).flatMapTo(HashSet()) { envelopes.existingIds(it) }
            retryAt.keys.retainAll(left)
        }
        stored
    }

    /**
     * Sammel-Ablagen ([FanPlan]): je Inhalt und Node eine Anfrage (mbox-fan) – der Blob einmal, je Gerät der kleine Umschlag. Liefert,
     * was abgelegt wurde (✓ wie bei einzelnen Ablagen); was nicht ging, legt [deposit] danach einzeln ab bzw. versucht es später.
     */
    private suspend fun fanOut(
        due: List<eu.threedns.meshup.data.db.MailboxCandidate>,
        hints: MutableMap<String, List<MailboxRules.Hint>>,
        nodes: Map<String, RelayTransport.MailboxNode>,
        connected: MutableSet<String>,
        now: Long,
    ): Set<String> {
        val store = fans ?: return emptySet()
        val seal = sealShared ?: return emptySet()
        val fanNodes = connected.filterTo(HashSet()) { nodes[it]?.fan != null }
        if (fanNodes.isEmpty()) return emptySet()
        val byId = due.associateBy { it.id }
        val picks = due.mapNotNull { c ->
            if (MailboxRules.slot(c.messageId) != null) return@mapNotNull null
            FanPlan.pick(c.id, c.device, store.ref(c.id), hints[c.device].orEmpty(), fanNodes)
        }
        val done = HashSet<String>()
        for (group in FanPlan.groups(picks)) {
            val nodeName = group.first().hint.node
            if (nodeName !in connected) continue
            val node = nodes[nodeName] ?: continue
            val fan = node.fan ?: continue
            val content = store.content(group.first().content) ?: continue
            // Kleine Umschläge versiegeln – nur für Geräte, die gerade nicht direkt verbunden sind.
            val entries = group.mapNotNull { p ->
                if (engine.isOnline(p.device)) return@mapNotNull null
                val ref = store.ref(p.envelopeId) ?: return@mapNotNull null
                val env = runCatching { seal(ref) }.getOrNull() ?: return@mapNotNull null
                if (fan.env > 0 && env.size > fan.env) return@mapNotNull null
                val item = buildJsonObject {
                    put("id", p.hint.id)
                    put("label", p.hint.label)
                    put("token", p.hint.token)
                    put("env", Base64.getEncoder().encodeToString(env))
                    put("wake", MailboxRules.wakes(byId[p.envelopeId]?.messageId))
                }
                Triple(p, ref, item)
            }
            if (entries.size < FanPlan.MIN_ITEMS) continue
            if (fan.blob > 0 && content.blob.data.size > fan.blob) continue
            val blob = Base64.getEncoder().encodeToString(content.blob.data)
            val chunks = FanPlan.chunks(entries.map { it.third.toString().length }, blob.length, fan.message, fan.items)
            var paused = false
            for (range in chunks) {
                if (paused) break
                val part = entries.subList(range.first, range.last + 1)
                val items = JsonArray(part.map { it.third })
                suspend fun send(withData: Boolean) = relay.mailboxCall(nodeName, buildJsonObject {
                    put("t", "mbox-fan")
                    if (withData) put("blob", blob) else put("blobId", content.blob.id.toHex())
                    put("items", items)
                }, "mbox-fanned")
                var reply = send(withData = nodeName !in content.nodes)
                if (reply?.str("blob") == "missing") reply = send(withData = true)
                if (reply == null) {
                    pausedUntil[nodeName] = System.currentTimeMillis() + MailboxRules.RETRY_MS / 30
                    connected -= nodeName
                    break
                }
                val answer: JsonObject = reply
                val blobStatus = answer.str("blob")
                if (blobStatus == "stored" || blobStatus == "duplicate") content.nodes += nodeName
                val status = (answer["status"] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                val wakes = (answer["wake"] as? JsonArray)?.map { (it as? JsonPrimitive)?.booleanOrNull == true }.orEmpty()
                part.forEachIndexed { i, (p, ref, _) ->
                    when (val o = MailboxRules.outcome(status.getOrNull(i), wakes.getOrNull(i) == true, System.currentTimeMillis(), answer.long("retryAfter"))) {
                        is MailboxRules.Outcome.Deposited -> {
                            envelopes.setMailbox(p.envelopeId, o.state)
                            retryAt.remove(p.envelopeId)
                            store.done(p.envelopeId, viaFan = true)
                            done += p.envelopeId
                            runCatching { onDeposited?.invoke(p.envelopeId, ref.hops) }.onFailure { Log.w(TAG, "Häkchen nach der Sammel-Ablage", it) }
                        }
                        // Zu groß bzw. vom Node nicht anzunehmen: dann eben einzeln (der Verweis fällt weg).
                        is MailboxRules.Outcome.Retry -> if (o.at == Long.MAX_VALUE) store.done(p.envelopeId, viaFan = false) else retryAt[p.envelopeId] = o.at
                        MailboxRules.Outcome.Forget -> {
                            peerNodes.forgetMailbox(p.device, p.hint.node)
                            hints[p.device] = hints[p.device].orEmpty().filter { it.node != p.hint.node }
                        }
                        is MailboxRules.Outcome.Pause -> {
                            pausedUntil[nodeName] = o.at
                            connected -= nodeName
                            paused = true
                        }
                    }
                }
            }
        }
        if (done.isNotEmpty()) Log.i(TAG, "${done.size} Umschläge per Sammel-Ablage abgelegt")
        return done
    }

    // ---------------------------------------------------------------- Admins der eigenen Gruppen

    /** Gruppen-Admins, denen wir unsere Postfächer genannt haben (ChatRepository.shareMailboxWithAdmins) – sie bekommen Änderungen mit. */
    fun hintedAdmins(): Set<String> = prefs.getStringSet(KEY_ADMINS, null).orEmpty()

    fun markHinted(keys: Collection<String>) {
        if (keys.isEmpty()) return
        val next = (hintedAdmins() + keys).toList().takeLast(MAX_ADMINS)
        prefs.edit().putStringSet(KEY_ADMINS, HashSet(next)).apply()
    }

    // ---------------------------------------------------------------- Speicher

    private fun loadSecret(): ByteArray {
        prefs.getString(KEY_SECRET, null)?.takeIf { it.length == 64 }?.let { hex -> runCatching { hex.hexToBytes() }.getOrNull()?.let { return it } }
        val secret = Crypto.randomBytes(32)
        prefs.edit().putString(KEY_SECRET, secret.toHex()).apply()
        return secret
    }

    private fun loadOpened(): Map<String, Opened> =
        prefs.getString(KEY_OPENED, null)?.let { runCatching { json.decodeFromString(openedSerializer, it) }.getOrNull() }.orEmpty()

    private fun saveOpened(boxes: Map<String, Opened>) {
        opened.value = boxes
        prefs.edit().putString(KEY_OPENED, json.encodeToString(openedSerializer, boxes)).apply()
    }

    private fun closing(): Set<String> = prefs.getStringSet(KEY_CLOSING, null).orEmpty()

    private fun markClosing(nodes: Set<String>, replace: Boolean = false) {
        val next = if (replace) nodes else closing() + nodes
        prefs.edit().putStringSet(KEY_CLOSING, HashSet(next)).apply()
    }

    private fun hostOf(node: String): String = RelayTransport.parseNode(node)?.first ?: node

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

    companion object {
        private const val TAG = "Mailbox"

        /** SharedPreferences dieses Moduls. */
        const val PREFS = "mailbox"
        private const val KEY_SECRET = "secret"
        private const val KEY_OPENED = "opened"
        private const val KEY_CLOSING = "closing"
        private const val KEY_ANNOUNCED = "announced"
        private const val KEY_ADMINS = "admins"
        private const val MAX_ADMINS = 2_000

        private const val COURIER_TICK_MS = 15_000L
        private const val ANNOUNCE_DELAY_MS = 10_000L
        private const val CANDIDATE_LIMIT = 200
        private const val SQL_CHUNK = 500
        private const val MAX_FETCH_ROUNDS = 50
        private const val RETRY_MAX = 5_000
    }
}
