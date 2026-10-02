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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
import java.net.InetSocketAddress
import java.net.ProtocolException
import java.net.Socket
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Verbindung über Mesh-Nodes (Standard: mesh-node1.3xd.eu): für Kontakte, die weder im selben
 * WLAN noch per Bluetooth erreichbar sind – etwa unterwegs im Mobilfunk. Der Node vermittelt nur
 * Tunnel zwischen zwei Geräten; darin läuft die normale Noise-Verbindung der Engine Ende-zu-Ende.
 * Er sieht nur Chiffretext und speichert nichts (siehe relay/README.md).
 *
 * [watchKeys] = Kontakte, deren Erreichbarkeit uns interessiert (der Node meldet sie nur, wenn sie
 * uns ebenfalls beobachten). [wanted] = Schlüssel, für die etwas wartet (unzugestellte Nachrichten,
 * auch an Gruppenmitglieder) – zu denen fragen wir auch ohne Erreichbarkeitsmeldung einen Tunnel an.
 * [networkChanges] = Wechsel des Standardnetzes (WLAN ↔ Mobilfunk): dann sofort neu verbinden.
 */
class RelayTransport(
    private val identity: KeyPair,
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
    private val myKey = identity.publicKey.toHex()

    /** Zählt Netzwechsel; eine wartende Wiederverbindung bricht ihre Pause dann ab. */
    private val networkEpoch = MutableStateFlow(0L)

    @Synchronized
    override fun start() {
        if (scope != null) return
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = s
        val list = nodes().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (list.isEmpty()) {
            _state.value = TransportState.Unavailable(UiText.of(R.string.mesh_relay_no_nodes))
            return
        }
        _state.value = TransportState.Starting
        s.launch { networkChanges.collect { networkEpoch.update { it + 1 } } }
        list.forEach { node -> s.launch { runNode(node) } }
    }

    @Synchronized
    override fun stop() {
        scope?.cancel()
        scope = null
        links.values.forEach { it.close() }
        links.clear()
        failed.clear()
        _state.value = TransportState.Off
    }

    private fun publishState() {
        if (scope == null) return
        val connected = links.keys.toList()
        _state.value = when {
            connected.isNotEmpty() -> TransportState.Active(UiText.of(R.string.mesh_relay_connected, connected.joinToString { hostOf(it) }))
            failed.isNotEmpty() -> TransportState.Unavailable(UiText.of(R.string.mesh_relay_unreachable))
            else -> TransportState.Starting
        }
    }

    private suspend fun runNode(node: String) {
        var backoff = MIN_BACKOFF_MS
        while (currentScopeActive()) {
            val epoch = networkEpoch.value
            val link = try {
                runInterruptible { RelayControl.connect(node, identity) }
            } catch (e: Exception) {
                Log.d(TAG, "Mesh-Node $node nicht erreichbar: ${e.message}")
                null
            }
            if (link == null) {
                failed += node
                publishState()
                // Neues Netz (z. B. Mobilfunk nach WLAN aus): sofort wieder versuchen statt bis zu 2 min warten.
                backoff = if (pauseUnlessNetworkChanged(epoch, backoff)) MIN_BACKOFF_MS else (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
                continue
            }
            backoff = MIN_BACKOFF_MS
            failed -= node
            links[node] = link
            publishState()
            Log.i(TAG, "Mit Mesh-Node $node verbunden (${link.info.str("name") ?: "?"})")
            try {
                serve(node, link)
            } catch (e: Exception) {
                Log.i(TAG, "Mesh-Node $node getrennt: ${e.message}")
            } finally {
                link.close()
                links.remove(node)
                publishState()
            }
            pauseUnlessNetworkChanged(networkEpoch.value, MIN_BACKOFF_MS)
        }
    }

    /** Wartet [ms], außer das Netz wechselt (oder wechselte seit [epoch]); true = Netzwechsel. */
    private suspend fun pauseUnlessNetworkChanged(epoch: Long, ms: Long): Boolean {
        if (networkEpoch.value != epoch) return true
        return withTimeoutOrNull(ms) { networkEpoch.first { it != epoch } } != null
    }

    private fun currentScopeActive() = scope?.isActive == true

    private suspend fun serve(node: String, link: RelayControl) = coroutineScope {
        val refs = ConcurrentHashMap<Int, String>()
        val nextRef = AtomicInteger(1)
        val pendingSince = ConcurrentHashMap<String, Long>()
        // Gegenseitig beobachtete Kontakte, die gerade am Node angemeldet sind.
        val online = ConcurrentHashMap.newKeySet<String>()
        val waiting = AtomicReference(emptySet<String>())

        fun requestTunnel(key: String) {
            if (key == myKey || host.hasLinkToKey(key)) return
            val now = System.currentTimeMillis()
            // Nicht ständig neu anfragen, solange ein Tunnel im Aufbau ist.
            if ((pendingSince[key] ?: 0) > now - TUNNEL_RETRY_MS) return
            pendingSince[key] = now
            val ref = nextRef.getAndIncrement()
            refs[ref] = key
            link.send(obj("t" to "connect", "key" to key, "ref" to ref))
        }

        /** Beide sehen einander: nur das Gerät mit dem kleineren Schlüssel fragt sofort an, das andere nach einer Weile. */
        fun onPeerOnline(key: String) {
            if (host.hasLinkToKey(key)) return
            if (myKey < key) {
                requestTunnel(key)
            } else {
                launch {
                    delay(SECOND_SIDE_DELAY_MS)
                    if (!host.hasLinkToKey(key)) requestTunnel(key)
                }
            }
        }

        launch {
            watchKeys.collect { keys ->
                link.send(obj("t" to "watch", "keys" to JsonArray(keys.filter { it != myKey }.take(MAX_WATCH).map { JsonPrimitive(it) })))
            }
        }
        launch {
            while (isActive) {
                delay(PING_INTERVAL_MS)
                link.send(obj("t" to "ping"))
            }
        }
        launch {
            // Wartende Nachrichten (auch an Geräte, die uns nicht beobachten, etwa Gruppenmitglieder):
            // sofort, wenn etwas Neues wartet, danach in Abständen erneut.
            wanted.collect { keys ->
                (keys - waiting.getAndSet(keys)).forEach { requestTunnel(it) }
            }
        }
        launch {
            // Direkte Verbindung (WLAN, Bluetooth) abgerissen: gleich über den Node, nicht erst beim
            // nächsten Durchgang – sofern die Gegenseite dort ist oder etwas für sie wartet.
            host.linkLost.collect { key ->
                pendingSince.remove(key)
                when (key) {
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
            when (m.str("t")) {
                "ping" -> link.send(obj("t" to "pong"))
                "online" -> {
                    val keys = m["keys"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
                    online.retainAll(keys.toSet())
                    online += keys
                    keys.forEach { onPeerOnline(it) }
                }
                "presence" -> {
                    val key = m.str("key") ?: continue
                    if (m["online"]?.jsonPrimitive?.contentOrNull == "true") {
                        online += key
                        onPeerOnline(key)
                    } else {
                        online -= key
                    }
                }
                "ready" -> {
                    val ref = m["ref"]?.jsonPrimitive?.intOrNull ?: continue
                    val key = refs.remove(ref) ?: continue
                    val token = m.str("token") ?: continue
                    launch {
                        val stream = runCatching { runInterruptible { RelayControl.openData(node, token) } }.getOrNull()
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
                    launch {
                        val stream = runCatching { runInterruptible { RelayControl.openData(node, token) } }.getOrNull() ?: return@launch
                        // Annehmen entscheidet die Engine (blockierte Kontakte werden nach dem Handshake abgewiesen).
                        host.onStream(stream, TransportKind.RELAY, initiator = false)
                    }
                }
                // Nicht erreichbar: keine Sperre bis zum nächsten Versuch, der kommt ohnehin erst später.
                "unavailable" -> m["ref"]?.jsonPrimitive?.intOrNull?.let { refs.remove(it) }?.let { pendingSince.remove(it) }
            }
        }
    }

    companion object {
        private const val TAG = "RelayTransport"
        const val DEFAULT_NODE = "mesh-node1.3xd.eu:47480"
        private const val MIN_BACKOFF_MS = 3_000L
        private const val MAX_BACKOFF_MS = 120_000L
        private const val PING_INTERVAL_MS = 30_000L
        private const val TUNNEL_RETRY_MS = 30_000L
        private const val SECOND_SIDE_DELAY_MS = 4_000L
        private const val RECHECK_INTERVAL_MS = 15_000L
        /** Wartende Nachrichten: jede Minute erneut anfragen. */
        private const val WANTED_EVERY_TICKS = 4
        private const val MAX_WATCH = 5000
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

/** Steuerverbindung zu einem Mesh-Node: Noise_XX mit dem eigenen Schlüssel, danach JSON in Stücken. */
private class RelayControl private constructor(
    private val socket: Socket,
    private val send: CipherState,
    private val recv: CipherState,
    val info: JsonObject,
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
        return Json.parseToJsonElement(buffer.toString(Charsets.UTF_8.name())).jsonObject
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
        private const val MAX_MESSAGE = 1024 * 1024
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val HANDSHAKE_TIMEOUT_MS = 10_000
        private const val IDLE_TIMEOUT_MS = 90_000

        /**
         * Socket zum Node: alle aufgelösten Adressen der Reihe nach, damit ein kaputtes IPv6 (oder
         * IPv4) im aktuellen Netz nicht die ganze Verbindung verhindert.
         */
        private fun open(node: String): Socket {
            val (h, p) = RelayTransport.parseNode(node) ?: throw IllegalArgumentException("Ungültige Adresse $node")
            var last: Exception? = null
            for (address in InetAddress.getAllByName(h)) {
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

        fun connect(node: String, identity: KeyPair): RelayControl {
            val socket = open(node)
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
                return RelayControl(socket, send, recv, infoJson)
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw e
            }
        }

        /** Datenverbindung zum Token: danach ein durchgereichter Tunnel zum anderen Gerät. */
        fun openData(node: String, tokenBase64: String): SocketStream {
            val socket = open(node)
            try {
                val token = Base64.getDecoder().decode(tokenBase64)
                socket.getOutputStream().apply {
                    write(MAGIC_DATA + token)
                    flush()
                }
                return SocketStream(socket)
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
