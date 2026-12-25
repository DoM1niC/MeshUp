package eu.threedns.meshup.discovery

import android.app.Application
import android.util.Log
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.mesh.transport.RelayTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Freiwilliges Verzeichnis der Mesh-Nodes (siehe meshup_node/README.md): die eigene Telefonnummer bzw.
 * E-Mail-Adresse als Prüfsumme eintragen, damit andere einen aus ihrem Adressbuch finden – und
 * umgekehrt Kontakte aus dem eigenen Adressbuch finden.
 *
 * Eingetragen wird bei jedem verbundenen Node mit Verzeichnis: bei jeder neuen Verbindung, nach
 * Änderungen und alle 12 Stunden (der Node vergisst Einträge nach 30 Tagen ohne Erneuerung).
 * Abschalten trägt bei den Nodes aus, sobald sie verbunden sind ([discoveryNodes][eu.threedns.meshup.data.AppSettings.discoveryNodes]).
 *
 * Das Adressbuch wird nur gelesen, wenn der Nutzer den Abgleich eingeschaltet hat: auf Knopfdruck
 * (höchstens alle 30 s) oder beim Öffnen von „Neuer Chat“, wenn der letzte Abgleich einen Tag her ist.
 * Nummern und Namen verlassen das Gerät nie und landen nie im Log; die Vorschläge liegen nur auf
 * diesem Gerät (noBackupFilesDir – nicht in der Kontoübertragung).
 */
class Discovery(
    private val app: Application,
    private val settings: SettingsRepository,
    private val relay: RelayTransport,
    private val repository: ChatRepository,
    private val scope: CoroutineScope,
    /**
     * Mehrgeräte: Eintragen darf nur das Hauptgerät – der Node trägt für den Schlüssel der Verbindung ein, auf einem
     * Zweitgerät wäre das sein Geräteschlüssel statt des Kontos. Nachschlagen geht von jedem Gerät.
     */
    private val mayRegister: Boolean = true,
) {
    /** Stand bei einem Node: eingetragene bzw. von anderen Schlüsseln belegte Prüfsummen, Ablauf. */
    data class NodeStatus(
        val working: Boolean = false,
        val registered: Set<String> = emptySet(),
        val taken: Set<String> = emptySet(),
        val expires: Long = 0,
        /** Kontingent des Nodes erschöpft (zu viele neue Einträge aus diesem Netz). */
        val limited: Boolean = false,
        val full: Boolean = false,
        val noAnswer: Boolean = false,
        val removed: Boolean = false,
    )

    sealed interface Sync {
        data object Idle : Sync

        /** Läuft; [done] von [total] Prüfsummen fertig ([total] 0: liest das Adressbuch bzw. fragt nach). */
        data class Running(val done: Int = 0, val total: Int = 0) : Sync
        data class Done(val found: Int, val limited: Boolean) : Sync
        data class Failed(val error: SyncError) : Sync
    }

    enum class SyncError { NO_PERMISSION, NO_NODE, NO_ANSWER }

    private val _status = MutableStateFlow<Map<String, NodeStatus>>(emptyMap())

    /** Stand der Eintragung je verbundenem Node mit Verzeichnis. */
    val status: StateFlow<Map<String, NodeStatus>> = _status.asStateFlow()

    /** Verbundene Nodes, mit und ohne Verzeichnis. */
    val nodes: StateFlow<Map<String, RelayTransport.NodeSession>> get() = relay.nodeSessions

    private val _sync = MutableStateFlow<Sync>(Sync.Idle)
    val sync: StateFlow<Sync> = _sync.asStateFlow()

    private val _matches = MutableStateFlow<List<DirectoryMatch>>(emptyList())

    /** Vorschläge aus dem letzten Abgleich (auch schon gespeicherte Kontakte – die Oberfläche filtert). */
    val matches: StateFlow<List<DirectoryMatch>> = _matches.asStateFlow()

    private val nodeLocks = ConcurrentHashMap<String, Mutex>()
    private val syncLock = Mutex()

    /** Eingabe (`tel:…`) → Prüfsumme, solange der Prozess lebt: ein zweiter Abgleich rechnet nur Neues. */
    private val hashCache = ConcurrentHashMap<String, String>()
    private val matchesFile = File(app.noBackupFilesDir, "discovery/matches.json")
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var lastManualSync = 0L

    fun start() {
        scope.launch(Dispatchers.IO) {
            if (settings.settings.value.contactSync) _matches.value = loadMatches() else matchesFile.delete()
        }
        scope.launch {
            val renewals = flow {
                var round = 0
                while (true) {
                    emit(round++)
                    delay(RENEW_MS)
                }
            }
            val wanted = settings.settings.map { it.discoveryIds }.distinctUntilChanged()
            var handled = emptyMap<String, Any>()
            combine(relay.nodeSessions, wanted, renewals) { sessions, ids, round -> Triple(sessions, ids, round) }
                .collect { (sessions, ids, round) ->
                    val directoryNodes = sessions.filterValues { it.directory }
                    val marks = directoryNodes.mapValues { (_, session) -> Triple(session.id, ids, round) }
                    for ((node, mark) in marks) if (handled[node] != mark) launch { reconcile(node) }
                    handled = marks
                    _status.update { it.filterKeys { node -> node in directoryNodes } }
                }
        }
    }

    // ---------------------------------------------------------------- Eigene Kennungen

    /** Nummer (E.164) und E-Mail auf einmal verknüpfen; null = nicht verknüpfen. Rechnet die Prüfsummen. */
    suspend fun link(phone: String?, email: String?) {
        val inputs = listOfNotNull(phone?.let(DiscoveryIds::phoneInput), email?.let(DiscoveryIds::emailInput))
        val hashes = DiscoveryIds.hashAll(inputs, workers = 1)
        settings.setDiscovery(phone, phone?.let { hashes[DiscoveryIds.phoneInput(it)] }, email, email?.let { hashes[DiscoveryIds.emailInput(it)] })
    }

    /** Nummer ändern (E.164) oder mit null entfernen. */
    suspend fun setPhone(phone: String?) {
        val id = phone?.let { hashOne(DiscoveryIds.phoneInput(it)) }
        settings.setDiscoveryPhone(phone, id)
    }

    /** E-Mail ändern (normalisiert) oder mit null entfernen. */
    suspend fun setEmail(email: String?) {
        val id = email?.let { hashOne(DiscoveryIds.emailInput(it)) }
        settings.setDiscoveryEmail(email, id)
    }

    suspend fun setDiscoverable(on: Boolean) = settings.setDiscoverable(on)

    private suspend fun hashOne(input: String): String = DiscoveryIds.hashAll(listOf(input), workers = 1).getValue(input)

    /** Eintragung bei [node] auf den gewünschten Stand bringen: eintragen bzw. erneuern oder austragen. */
    private suspend fun reconcile(node: String) = nodeLocks.getOrPut(node) { Mutex() }.withLock {
        val s = settings.settings.value
        val ids = if (mayRegister) s.discoveryIds else emptyList()
        when {
            ids.isNotEmpty() -> register(node, ids)
            node in s.discoveryNodes -> remove(node)
            else -> _status.update { it - node }
        }
    }

    private suspend fun register(node: String, ids: List<String>) {
        setStatus(node, NodeStatus(working = true))
        val reply = relay.directoryRequest(node, request("dir-register", ids, "ttl" to JsonPrimitive(TTL_SECONDS)))
        if (reply == null) {
            setStatus(node, NodeStatus(noAnswer = true))
            return
        }
        val status = NodeStatus(
            registered = reply.strings("ids"),
            taken = reply.strings("taken"),
            expires = reply.long("expires"),
            limited = reply.flag("limited"),
            full = reply.flag("full"),
        )
        setStatus(node, status)
        if (status.limited) return
        // Was der Node angenommen hat, muss er beim Abschalten wieder vergessen – auch wenn er dann gerade fehlt.
        if (status.registered.isNotEmpty()) settings.addDiscoveryNode(node) else settings.removeDiscoveryNode(node)
        if (status.taken.isNotEmpty()) Log.i(TAG, "${status.taken.size} Kennung(en) bei $node schon von einem anderen Schlüssel belegt")
    }

    private suspend fun remove(node: String) {
        setStatus(node, NodeStatus(working = true))
        val reply = relay.directoryRequest(node, JsonObject(mapOf("t" to JsonPrimitive("dir-remove"))))
        if (reply == null || reply.flag("limited")) {
            setStatus(node, NodeStatus(noAnswer = reply == null, limited = reply != null))
            return
        }
        settings.removeDiscoveryNode(node)
        setStatus(node, NodeStatus(removed = true))
    }

    private fun setStatus(node: String, status: NodeStatus) = _status.update { it + (node to status) }

    // ---------------------------------------------------------------- Adressbuch

    /** Abgleich ein- oder ausschalten; aus = Vorschläge und zwischengespeicherte Prüfsummen weg. */
    suspend fun setContactSync(on: Boolean) {
        settings.setContactSync(on)
        if (!on) {
            _matches.value = emptyList()
            _sync.value = Sync.Idle
            hashCache.clear()
            withContext(Dispatchers.IO) { matchesFile.delete() }
        }
    }

    /**
     * Adressbuch abgleichen: lesen, Prüfsummen bilden (parallel), bei allen verbundenen Nodes mit
     * Verzeichnis nachschlagen. [manual] = vom Nutzer angestoßen (höchstens alle 30 s); sonst nur, wenn
     * der letzte Abgleich einen Tag her ist. false, wenn nichts lief.
     */
    suspend fun syncAddressBook(manual: Boolean): Boolean {
        val s = settings.settings.value
        if (!s.contactSync) return false
        val now = System.currentTimeMillis()
        if (manual && now - lastManualSync < MANUAL_COOLDOWN_MS) return false
        if (!manual && now - s.contactSyncAt < AUTO_SYNC_MS) return false
        if (!syncLock.tryLock()) return false
        try {
            if (manual) lastManualSync = now
            if (!PhoneInfo.canReadContacts(app)) return fail(SyncError.NO_PERMISSION)
            val nodes = relay.nodeSessions.value.filterValues { it.directory }.keys
            if (nodes.isEmpty()) return fail(SyncError.NO_NODE)
            _sync.value = Sync.Running()
            val entries = withContext(Dispatchers.IO) { AddressBook.read(app) }
            val own = setOfNotNull(s.discoveryPhone?.let(DiscoveryIds::phoneInput), s.discoveryEmail?.let(DiscoveryIds::emailInput))
            val inputs = DirectoryMatching.inputs(entries, PhoneInfo.countryIso(app), PhoneInfo::e164, own)
            if (hashCache.size > MAX_CACHE) hashCache.clear()
            val missing = inputs.keys.filter { !hashCache.containsKey(it) }
            if (missing.isNotEmpty()) {
                val started = System.currentTimeMillis()
                hashCache.putAll(DiscoveryIds.hashAll(missing) { done -> _sync.value = Sync.Running(done, missing.size) })
                Log.i(TAG, "${missing.size} Prüfsummen in ${System.currentTimeMillis() - started} ms (${DiscoveryIds.workerCount()} Rechenwerke)")
            }
            val hashes = inputs.keys.associateWith { hashCache.getValue(it) }
            _sync.value = Sync.Running()
            val found = HashMap<String, MutableSet<String>>()
            var answered = hashes.isEmpty()
            var limited = false
            for (node in nodes) {
                for (chunk in hashes.values.distinct().chunked(LOOKUP_CHUNK)) {
                    val reply = relay.directoryRequest(node, request("dir-lookup", chunk)) ?: break
                    answered = true
                    reply.matches().forEach { (id, key) -> found.getOrPut(id) { LinkedHashSet() } += key }
                    if (reply.flag("limited")) {
                        limited = true
                        if (reply["retryAfter"] != null) break // Tageskontingent aufgebraucht
                    }
                }
            }
            if (!answered) return fail(SyncError.NO_ANSWER)
            val result = DirectoryMatching.merge(entries, inputs, hashes, found, repository.myKey)
            _matches.value = result
            withContext(Dispatchers.IO) { saveMatches(result) }
            settings.setContactSyncAt(System.currentTimeMillis())
            _sync.value = Sync.Done(result.size, limited)
            Log.i(TAG, "Adressbuch: ${inputs.size} Kennungen, ${result.size} Treffer${if (limited) ", begrenzt" else ""}")
            return true
        } finally {
            syncLock.unlock()
        }
    }

    private fun fail(error: SyncError): Boolean {
        _sync.value = Sync.Failed(error)
        return false
    }

    /** Kontaktanfrage an einen Vorschlag – derselbe Weg wie beim Hinzufügen per Einladung (unverifiziert). */
    suspend fun sendRequest(match: DirectoryMatch): String =
        repository.addContact(match.key, match.name, verified = false, viaDirectory = true)

    /**
     * Ist jemand aus einer geteilten Visitenkarte bei MeshUp („In MeshUp schreiben“)? Nur mit eingeschaltetem Abgleich –
     * dieselbe Einwilligung wie fürs Adressbuch – und nur über Prüfsummen bei den verbundenen Nodes mit Verzeichnis, wie
     * [syncAddressBook]; Nummern und Adressen verlassen das Gerät nicht. Eindeutiger Treffer oder null.
     */
    suspend fun lookup(entry: AddressEntry): DirectoryMatch? {
        val s = settings.settings.value
        if (!s.contactSync) return null
        val nodes = relay.nodeSessions.value.filterValues { it.directory }.keys
        if (nodes.isEmpty()) return null
        val own = setOfNotNull(s.discoveryPhone?.let(DiscoveryIds::phoneInput), s.discoveryEmail?.let(DiscoveryIds::emailInput))
        val inputs = DirectoryMatching.inputs(listOf(entry), PhoneInfo.countryIso(app), PhoneInfo::e164, own)
        if (inputs.isEmpty() || inputs.size > MAX_CARD_LOOKUP) return null
        val missing = inputs.keys.filter { !hashCache.containsKey(it) }
        if (missing.isNotEmpty()) hashCache.putAll(DiscoveryIds.hashAll(missing))
        val hashes = inputs.keys.associateWith { hashCache.getValue(it) }
        val found = HashMap<String, MutableSet<String>>()
        for (node in nodes) {
            val reply = relay.directoryRequest(node, request("dir-lookup", hashes.values.distinct())) ?: continue
            reply.matches().forEach { (id, key) -> found.getOrPut(id) { LinkedHashSet() } += key }
        }
        return DirectoryMatching.merge(listOf(entry), inputs, hashes, found, repository.myKey).singleOrNull()?.takeIf { !it.ambiguous }
    }

    @Serializable
    private data class Stored(val matches: List<DirectoryMatch>)

    private fun loadMatches(): List<DirectoryMatch> =
        runCatching { json.decodeFromString(Stored.serializer(), matchesFile.readText()).matches }.getOrDefault(emptyList())

    /** Atomar: erst in eine temporäre Datei, dann umbenennen. */
    private fun saveMatches(list: List<DirectoryMatch>) {
        runCatching {
            matchesFile.parentFile?.mkdirs()
            val tmp = File(matchesFile.path + ".tmp")
            tmp.writeText(json.encodeToString(Stored.serializer(), Stored(list)))
            if (!tmp.renameTo(matchesFile)) tmp.delete()
        }.onFailure { Log.w(TAG, "Vorschläge nicht gespeichert", it) }
    }

    companion object {
        private const val TAG = "Discovery"

        /** Erneuern, solange die Verbindung steht. */
        private const val RENEW_MS = 12 * 3600_000L

        /** Gültigkeit beim Node (höchstens 30 Tage). */
        private const val TTL_SECONDS = 30 * 24 * 3600
        private const val AUTO_SYNC_MS = 24 * 3600_000L
        private const val MANUAL_COOLDOWN_MS = 30_000L
        private const val LOOKUP_CHUNK = 500
        private const val MAX_CACHE = 20_000

        /** Eine Visitenkarte nachschlagen: höchstens so viele Nummern und Adressen (Prüfsummen kosten Rechenzeit). */
        private const val MAX_CARD_LOOKUP = 12

        private fun request(type: String, ids: List<String>, vararg extra: Pair<String, JsonElement>) =
            JsonObject(mapOf("t" to JsonPrimitive(type), "ids" to JsonArray(ids.map { JsonPrimitive(it) })) + extra)

        private fun JsonObject.strings(key: String): Set<String> =
            (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet().orEmpty()

        private fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true

        private fun JsonObject.long(key: String): Long = (this[key] as? JsonPrimitive)?.longOrNull ?: 0

        private fun JsonObject.matches(): List<Pair<String, String>> = (this["matches"] as? JsonArray).orEmpty().mapNotNull { m ->
            val o = m as? JsonObject ?: return@mapNotNull null
            val id = (o["id"] as? JsonPrimitive)?.contentOrNull
            val key = (o["key"] as? JsonPrimitive)?.contentOrNull
            if (id != null && key != null) id to key else null
        }
    }
}
