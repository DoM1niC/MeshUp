package eu.threedns.meshup.desktop

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import eu.threedns.meshup.R
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.StoryRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Verbindet dieses Handy mit gekoppelten Computern (MeshUp Desktop). Chats bleiben hier;
 * der Desktop fragt sie über eine Noise-verschlüsselte Verbindung ab, sendet darüber und
 * bekommt Änderungen sofort mitgeteilt. Das Handy baut die Verbindung immer selbst auf:
 * zu den Adressen aus dem QR-Code oder zu dem, was die mDNS-Suche findet.
 */
class DesktopBridge(
    private val context: Context,
    private val identity: KeyPair,
    private val settings: SettingsRepository,
    repo: ChatRepository,
    db: AppDatabase,
    engine: MeshEngine,
    myShortId: String,
    transfers: FileTransfers,
    stories: StoryRepository,
    calls: eu.threedns.meshup.call.CallManager,
    scheduler: eu.threedns.meshup.data.ScheduledMessages,
    sos: eu.threedns.meshup.sos.SosManager,
) {
    val store = LinkedDesktopStore(settings)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessions: MutableSet<DesktopSession> = ConcurrentHashMap.newKeySet()
    private val api = DesktopApi(context, identity, myShortId, settings, repo, db, engine, transfers, stories, calls, scheduler, sos, scope) { message ->
        sessions.forEach { runCatching { it.send(message) } }
    }
    private val jobs = ConcurrentHashMap<String, Job>()
    private val pending = ConcurrentHashMap<String, Pending>()
    private val discovered = ConcurrentHashMap<String, InetSocketAddress>()
    private val nsd: NsdManager? = context.getSystemService(NsdManager::class.java)
    private var discovery: NsdManager.DiscoveryListener? = null
    private val resolveLock = Mutex()

    private val _connected = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Gerade verbundene Desktops: Schlüssel → Adresse. */
    val connected: StateFlow<Map<String, String>> = _connected

    private class Pending(val link: DesktopLink, val address: String, val buffered: List<JsonObject>)

    fun start() {
        scope.launch { api.cleanUploads() }
        scope.launch { store.devices.collect { sync(it) } }
    }

    private fun sync(devices: List<LinkedDesktop>) {
        val keys = devices.map { it.key }.toSet()
        jobs.keys.filter { it !in keys }.forEach { key ->
            jobs.remove(key)?.cancel()
            pending.remove(key)?.link?.close()
        }
        devices.forEach { d -> jobs.computeIfAbsent(d.key) { scope.launch { runDevice(d.key) } } }
        if (devices.isEmpty()) stopDiscovery() else startDiscovery()
    }

    /**
     * Koppelt einen Desktop über den gescannten QR-Code. Erfolgreich ist es erst, wenn der
     * Desktop das Geheimnis angenommen und auf ein Ping geantwortet hat.
     */
    suspend fun pair(p: DesktopPairing): Result<String> = withContext(Dispatchers.IO) {
        var error: Exception? = null
        for (a in p.addresses) {
            val addr = parseAddress(a) ?: continue
            val link = try {
                DesktopLink.connect(addr, identity, p.key, hello(p.secret))
            } catch (e: Exception) {
                error = e
                continue
            }
            // Antwortet der Desktop nicht (Geheimnis abgelaufen → er legt auf), bricht der Wächter ab.
            val watchdog = scope.launch {
                delay(CONFIRM_TIMEOUT_MS)
                link.close()
            }
            try {
                link.send(JsonObject(mapOf("t" to JsonPrimitive("ping"))))
                val buffered = ArrayList<JsonObject>()
                while (true) {
                    val m = link.receive()
                    if (m.str("t") == "pong") break
                    buffered += m
                }
                watchdog.cancel()
                val keyHex = p.key.toHex()
                val name = link.remoteInfo.str("name")?.take(64)?.ifBlank { null } ?: p.name
                pending[keyHex]?.link?.close()
                pending[keyHex] = Pending(link, a, buffered)
                val now = System.currentTimeMillis()
                val customName = store.get(keyHex)?.customName
                store.upsert(LinkedDesktop(keyHex, name, (listOf(a) + p.addresses).distinct(), pairedAt = now, lastSeen = now, customName = customName))
                return@withContext Result.success(name)
            } catch (e: Exception) {
                watchdog.cancel()
                link.close()
                error = IOException(Strings.get(R.string.desktop_error_pairing_rejected), e)
            }
        }
        Result.failure(error ?: IOException(Strings.get(R.string.desktop_error_no_address)))
    }

    suspend fun unlink(key: String) {
        store.remove(key)
    }

    private suspend fun runDevice(key: String) {
        var backoff = MIN_BACKOFF_MS
        while (currentCoroutineContext().isActive) {
            val device = store.get(key) ?: return
            if (discovery == null) startDiscovery()
            val p = pending.remove(key) ?: connectAny(device)
            if (p == null) {
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
                continue
            }
            backoff = MIN_BACKOFF_MS
            store.touch(key, p.address)
            _connected.update { it + (key to p.address) }
            Log.i(TAG, "Desktop ${device.name} verbunden über ${p.address}")
            try {
                DesktopSession(p.link).run(p.buffered)
            } catch (e: Exception) {
                Log.i(TAG, "Desktop ${device.name} getrennt: ${e.message}")
            } finally {
                p.link.close()
                _connected.update { it - key }
            }
            delay(MIN_BACKOFF_MS)
        }
    }

    private suspend fun connectAny(d: LinkedDesktop): Pending? = runInterruptible {
        val candidates = (listOfNotNull(discovered[d.discoveryId]) + d.addresses.mapNotNull { parseAddress(it) })
            .distinctBy { "${it.hostString}:${it.port}" }
        for (addr in candidates) {
            try {
                val link = DesktopLink.connect(addr, identity, d.key.hexToBytes(), hello(null))
                return@runInterruptible Pending(link, "${addr.hostString}:${addr.port}", emptyList())
            } catch (e: Exception) {
                Log.d(TAG, "Desktop unter $addr nicht erreichbar: ${e.message}")
            }
        }
        null
    }

    private fun hello(secret: ByteArray?): JsonObject = JsonObject(
        mapOf(
            "name" to JsonPrimitive(settings.profile.value.name),
            "secret" to (secret?.let { JsonPrimitive(DesktopPairing.encode(it)) } ?: JsonNull),
            "version" to JsonPrimitive(1),
            // Anrufe über den Computer (Protokoll in DesktopCalls).
            "calls" to JsonPrimitive(1),
        ),
    )

    // ---------------------------------------------------------------- mDNS

    @Suppress("DEPRECATION")
    private fun startDiscovery() {
        val nsd = nsd ?: return
        if (discovery != null) return
        // Ohne Erlaubnis fürs lokale Netz (Android 17) zeigt das System sonst eine Geräteauswahl –
        // dann nur die gespeicherten Adressen nutzen; nach der Erlaubnis startet die Suche beim nächsten Versuch.
        if (!eu.threedns.meshup.mesh.transport.TcpTransport.hasPermission(context)) return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.d(TAG, "Desktop-Suche nicht möglich: $errorCode")
                discovery = null
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                scope.launch { resolve(info) }
            }
        }
        discovery = listener
        runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure {
                Log.d(TAG, "discoverServices", it)
                discovery = null
            }
    }

    private fun stopDiscovery() {
        val listener = discovery ?: return
        discovery = null
        runCatching { nsd?.stopServiceDiscovery(listener) }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(service: NsdServiceInfo) = resolveLock.withLock {
        val nsd = nsd ?: return@withLock
        val info = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) {
            suspendCancellableCoroutine<NsdServiceInfo?> { cont ->
                val listener = object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }

                    override fun onServiceResolved(info: NsdServiceInfo) {
                        if (cont.isActive) cont.resume(info)
                    }
                }
                runCatching { nsd.resolveService(service, listener) }.onFailure { if (cont.isActive) cont.resume(null) }
            }
        } ?: return@withLock
        val id = info.attributes["k"]?.decodeToString()?.takeIf { it.length == 16 } ?: return@withLock
        val hosts = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses else listOfNotNull(info.host)
        val host = hosts.firstOrNull { it is Inet4Address } ?: hosts.firstOrNull() ?: return@withLock
        discovered[id] = InetSocketAddress(host, info.port)
    }

    // ---------------------------------------------------------------- Sitzung

    /** Eine Verbindung zu einem Desktop: beantwortet Anfragen (siehe [DesktopApi]), schiebt Änderungen nach. */
    private inner class DesktopSession(private val link: DesktopLink) : DesktopApi.Session {
        private val avatars = ConcurrentHashMap<String, String>()
        override var openJob: Job? = null
        override val deviceName: String = link.remoteInfo.str("name")?.takeIf { it.isNotBlank() } ?: Strings.get(R.string.desktop_default_name)

        /** Bild-ID aus dem Dateinamen — der enthält den Hash und ändert sich mit dem Bild. */
        override fun register(path: String): String = File(path).name.also { avatars[it] = path }

        override fun pathOf(id: String?): String? = id?.let { avatars[it] }

        override suspend fun send(message: JsonObject) = withContext(Dispatchers.IO) { link.send(message) }

        suspend fun run(buffered: List<JsonObject>) = coroutineScope {
            sessions += this@DesktopSession
            try {
                launch { api.pushChats(this@DesktopSession) }
                launch { api.pushProfile(this@DesktopSession) }
                launch { api.pushStories(this@DesktopSession) }
                launch { api.pushCall(this@DesktopSession) }
                launch { api.pushSos(this@DesktopSession) }
                launch {
                    while (isActive) {
                        delay(PING_INTERVAL_MS)
                        send(obj("t" to "ping"))
                    }
                }
                buffered.forEach { dispatch(this, it) }
                while (true) {
                    val message = runInterruptible(Dispatchers.IO) { link.receive() }
                    dispatch(this, message)
                }
            } finally {
                sessions -= this@DesktopSession
                api.sessionClosed(this@DesktopSession)
            }
        }

        private fun dispatch(scope: CoroutineScope, message: JsonObject) {
            when (message.str("t")) {
                "ping" -> scope.launch { send(obj("t" to "pong")) }
                "pong" -> Unit
                // Ton und Bild eines Anrufs: sofort und der Reihe nach weiter.
                "ca", "cv" -> api.callMedia(this, message)
                else -> scope.launch { handle(scope, message) }
            }
        }

        private suspend fun handle(scope: CoroutineScope, request: JsonObject) {
            val id = request["id"]?.jsonPrimitive?.intOrNull ?: return
            val response = try {
                val result = api.handle(this, scope, request)
                JsonObject(result + ("id" to JsonPrimitive(id)) + ("ok" to JsonPrimitive(true)))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                obj("id" to id, "ok" to false, "error" to (e.message ?: Strings.get(R.string.desktop_error_generic)))
            }
            send(response)
        }
    }

    companion object {
        private const val TAG = "DesktopBridge"
        private const val SERVICE_TYPE = "_meshup-desktop._tcp"
        private const val MIN_BACKOFF_MS = 3_000L
        private const val MAX_BACKOFF_MS = 60_000L
        private const val PING_INTERVAL_MS = 30_000L
        private const val CONFIRM_TIMEOUT_MS = 6_000L
        private const val RESOLVE_TIMEOUT_MS = 8_000L

        fun parseAddress(text: String): InetSocketAddress? {
            val i = text.lastIndexOf(':')
            if (i <= 0) return null
            val port = text.substring(i + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            // Löst Namen auf — nur von IO-Threads aufrufen.
            return runCatching { InetSocketAddress(text.substring(0, i).removeSurrounding("[", "]"), port) }.getOrNull()
        }

    }
}

/** JSON-Objekt aus Paaren; null wird zu JSON null, Zahlen/Booleans/Strings zu Primitiven. */
internal fun obj(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(pairs.associate { (k, v) -> k to toJson(v) })

private fun toJson(v: Any?): JsonElement = when (v) {
    null -> JsonNull
    is JsonElement -> v
    is String -> JsonPrimitive(v)
    is Number -> JsonPrimitive(v)
    is Boolean -> JsonPrimitive(v)
    else -> JsonPrimitive(v.toString())
}

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

internal fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

internal fun JsonObject.array(key: String): List<JsonElement> = (this[key] as? JsonArray).orEmpty()
