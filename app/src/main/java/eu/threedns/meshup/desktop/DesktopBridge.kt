package eu.threedns.meshup.desktop

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import eu.threedns.meshup.BuildConfig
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
import eu.threedns.meshup.mesh.transport.defaultNetworkChanges
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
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
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * Verbindet dieses Handy mit gekoppelten Computern (MeshUp Desktop). Chats bleiben hier;
 * der Desktop fragt sie über eine Noise-verschlüsselte Verbindung ab, sendet darüber und
 * bekommt Änderungen sofort mitgeteilt. Das Handy baut die Verbindung immer selbst auf:
 * zu den Adressen aus dem QR-Code oder zu dem, was die mDNS-Suche findet – alle gleichzeitig,
 * die schnellste gewinnt.
 *
 * Gegen Standby und Netzwechsel: Lebenszeichen in beide Richtungen ([LinkLiveness]). Kommt die App
 * in den Vordergrund, geht der Bildschirm an, wechselt das Netz oder kommt ein Weckruf ([nudge]),
 * wird sofort neu verbunden bzw. die bestehende Verbindung geprüft. Weist der Computer das Handy ab
 * (dort ist jetzt ein anderes gekoppelt), wird es nur noch selten versucht ([LinkedDesktop.rejection]).
 */
class DesktopBridge(
    private val context: Context,
    /** Noise-Schlüssel der Verbindung: der Schlüssel dieses Geräts (auf dem Hauptgerät D0 = Konto). */
    private val identity: KeyPair,
    /** Das Konto als Hex (Profil am Computer). */
    accountKey: String,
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
    notifier: eu.threedns.meshup.notifications.Notifier,
    delivery: eu.threedns.meshup.delivery.PendingDeliveries,
) {
    val store = LinkedDesktopStore(settings)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessions: MutableSet<DesktopSession> = ConcurrentHashMap.newKeySet()
    private val api = DesktopApi(context, accountKey, myShortId, settings, repo, db, engine, transfers, stories, calls, scheduler, sos, scope, notifier, delivery) { message ->
        sessions.forEach { runCatching { it.send(message) } }
    }
    private val jobs = ConcurrentHashMap<String, Job>()
    private val pending = ConcurrentHashMap<String, Pending>()
    private val discovered = ConcurrentHashMap<String, InetSocketAddress>()
    private val nsd: NsdManager? = context.getSystemService(NsdManager::class.java)
    private var discovery: NsdManager.DiscoveryListener? = null
    private var discoveryStartedAt = 0L
    private val resolveLock = Mutex()

    /** Hält die CPU im Standby kurz wach, bis ein Ping des Computers beantwortet ist. */
    private val wakeLock: PowerManager.WakeLock? = context.getSystemService(PowerManager::class.java)
        ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MeshUp:desktop")
        ?.apply { setReferenceCounted(false) }

    /** Pongs, die noch raus müssen – erst wenn keiner mehr wartet, darf die CPU wieder schlafen. */
    private val pongsInFlight = AtomicInteger()

    /** Zählt die Anstöße ([nudge]); wartende Verbindungsversuche starten dann sofort. */
    private val wakeups = MutableStateFlow(0L)

    @Volatile
    private var lastDisconnect = 0L

    private val _connected = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Gerade verbundene Desktops: Schlüssel → Adresse. */
    val connected: StateFlow<Map<String, String>> = _connected

    /** Was die Benachrichtigung des Vordergrunddienstes zum Computer sagt ([notice]). */
    data class Notice(val connected: Boolean, val name: String)

    /**
     * Verbunden – oder mit wem gerade verbunden wird (ein verknüpfter Computer, der uns nicht abweist);
     * null ohne verknüpften Computer. Für die Benachrichtigung von MeshService.
     */
    val notice: StateFlow<Notice?> = combine(store.devices, _connected) { devices, connected ->
        val names = devices.associate { it.key to it.displayName }
        when {
            connected.isNotEmpty() -> Notice(true, connected.keys.firstNotNullOfOrNull { names[it] } ?: Strings.get(R.string.desktop_default_name))
            else -> devices.firstOrNull { it.rejection == null }?.let { Notice(false, it.displayName) }
        }
    }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)

    private class Pending(val link: DesktopLink, val address: String, val buffered: List<JsonObject>)

    fun start() {
        scope.launch { api.cleanUploads() }
        scope.launch { store.devices.collect { sync(it) } }
        // Netz gewechselt (anderes WLAN, Mobilfunk, neue Adresse): prüfen, neu suchen, sofort verbinden.
        scope.launch { defaultNetworkChanges(context).collect { nudge(networkChanged = true) } }
        // Bildschirm an: Das Handy lag vielleicht lange im Standby – gleich nachsehen.
        val screenOn = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = nudge()
        }
        runCatching { ContextCompat.registerReceiver(context, screenOn, IntentFilter(Intent.ACTION_SCREEN_ON), ContextCompat.RECEIVER_NOT_EXPORTED) }
            .onFailure { Log.w(TAG, "Bildschirm-Ereignisse nicht verfügbar", it) }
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
     * Anstoß – App im Vordergrund, Bildschirm an, Netz gewechselt, Weckruf per Push: Wartende Versuche
     * starten sofort und mit kurzen Abständen, bestehende Verbindungen werden mit einem Ping geprüft
     * (keine Antwort binnen [PROBE_MS] → neu verbinden). Abgewiesene Computer bleiben außen vor.
     */
    fun nudge(networkChanged: Boolean = false) {
        if (jobs.isEmpty()) return
        if (networkChanged) discovered.clear()
        // Die mDNS-Suche bleibt nach Netz- und Standby-Wechseln gern stehen: neu suchen, solange etwas fehlt.
        if (networkChanged || _connected.value.size < jobs.size) restartDiscovery(force = networkChanged)
        sessions.forEach { it.probe() }
        wakeups.update { it + 1 }
    }

    /**
     * Soll das Handy im Hintergrund wach bleiben, mit Vordergrunddienst (MeshController)? Solange ein
     * Computer verknüpft ist, der uns nicht abweist – so hält die Verbindung auch im Standby und wird
     * neu aufgebaut, ohne dass man die Akku-Optimierung ändern muss. Hat der Nutzer „Im Hintergrund
     * verbunden bleiben“ ausgeschaltet: nur, solange ein Computer verbunden ist, und
     * [LinkKeepAwake.GRACE_MS] danach (Netzwechsel, Laptop kurz zu); später weckt ihn ein Computer per Push.
     */
    fun keepAwake(): Boolean = LinkKeepAwake.needed(
        connected = _connected.value.isNotEmpty(),
        keepConnected = settings.settings.value.desktopKeepConnected,
        devices = store.current(),
        sinceDisconnectMs = lastDisconnect.takeIf { it != 0L }?.let { SystemClock.elapsedRealtime() - it },
    )

    /**
     * Koppelt einen Desktop über den gescannten QR-Code. Erfolgreich ist es erst, wenn der
     * Desktop das Geheimnis angenommen und auf ein Ping geantwortet hat. Alle Adressen aus dem
     * Code werden gleichzeitig probiert.
     */
    suspend fun pair(p: DesktopPairing): Result<String> = withContext(Dispatchers.IO) {
        var candidates = p.addresses.mapNotNull { a -> parseAddress(a)?.let { a to it } }
        if (candidates.isEmpty()) return@withContext Result.failure(IOException(Strings.get(R.string.desktop_error_no_address)))
        var error: Exception? = null
        while (candidates.isNotEmpty()) {
            val (addr, socket) = firstReachable(candidates.map { it.second }) ?: break
            val a = candidates.first { it.second == addr }.first
            candidates = candidates.filter { it.second != addr }
            val link = try {
                closeOnCancel(socket) { DesktopLink.handshake(socket, identity, p.key, hello(p.secret)) }
            } catch (e: CancellationException) {
                throw e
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
                    DesktopProtocol.rejection(m)?.let { throw DesktopRejected(it) }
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
                // Neu gekoppelt: eine frühere Absage ist damit vergessen.
                store.upsert(LinkedDesktop(keyHex, name, (listOf(a) + p.addresses).distinct(), pairedAt = now, lastSeen = now, customName = customName))
                wakeups.update { it + 1 }
                return@withContext Result.success(name)
            } catch (e: Exception) {
                watchdog.cancel()
                link.close()
                val expired = e is DesktopRejected && e.reason == DesktopProtocol.REJECT_PAIRING_EXPIRED
                error = IOException(Strings.get(if (expired) R.string.desktop_link_pairing_expired else R.string.desktop_error_pairing_rejected), e)
                // Eine Absage gilt für alle Adressen.
                if (e is DesktopRejected) break
            }
        }
        Result.failure(error ?: IOException(Strings.get(R.string.settings_linked_unreachable)))
    }

    /** Abmelden; ist der Computer gerade verbunden, erfährt er es (ab Stufe 4 vergisst er das Handy dann). */
    suspend fun unlink(key: String) {
        sessions.filter { it.remoteKeyHex == key }.forEach { session ->
            withTimeoutOrNull(UNLINK_NOTICE_MS) { runCatching { session.send(obj("t" to "unlinked")) } }
        }
        store.remove(key)
    }

    private suspend fun runDevice(key: String) {
        val backoff = ReconnectBackoff(MIN_BACKOFF_MS, MAX_BACKOFF_MS)
        val quickCloses = QuickCloses(QUICK_CLOSE_LIMIT)
        var seen = wakeups.value
        while (currentCoroutineContext().isActive) {
            var device = store.get(key) ?: return
            if (!pending.containsKey(key)) {
                val wait = LinkRetry.waitAfterRejection(device.rejection, device.rejectedAt, System.currentTimeMillis())
                if (wait != null) {
                    // Abgewiesen: nur noch selten. Sofort erst nach neuer Kopplung; ohne ausdrückliche
                    // Absage (ältere Computer) auch auf einen Anstoß hin. Danach ein Versuch.
                    val onNudge = device.rejection == DesktopProtocol.REFUSED
                    seen = waitForWakeup(wait, seen) { onNudge || pending.containsKey(key) }
                    device = store.get(key) ?: return
                }
            }
            if (discovery == null) startDiscovery()
            val p = pending.remove(key) ?: connectAny(device)
            if (p == null) {
                val before = seen
                seen = waitForWakeup(backoff.next(), seen)
                // Anstoß (Bildschirm an, Netz da …): wieder mit kurzen Abständen anfangen.
                if (seen != before) backoff.reset()
                continue
            }
            val session = DesktopSession(p.link) { accepted(key, device.name, p.address, backoff) }
            var rejection: String? = null
            try {
                session.run(p.buffered)
            } catch (e: DesktopRejected) {
                rejection = e.reason
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.i(TAG, "Desktop ${device.name} getrennt: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                p.link.close()
                if (session.accepted) {
                    _connected.update { it - key }
                    lastDisconnect = SystemClock.elapsedRealtime()
                }
            }
            if (rejection != null) {
                Log.i(TAG, "Desktop ${device.name} weist dieses Handy ab: $rejection")
                store.setRejection(key, rejection)
                quickCloses.reset()
            } else if (quickCloses.record(session.accepted)) {
                Log.i(TAG, "Desktop ${device.name} trennt jedes Mal sofort – vermutlich mit anderem Handy gekoppelt")
                store.setRejection(key, DesktopProtocol.REFUSED)
                quickCloses.reset()
            }
            val before = seen
            seen = waitForWakeup(if (session.accepted) RECONNECT_DELAY_MS else backoff.next(), seen)
            if (seen != before) backoff.reset()
        }
    }

    /** Der Computer hat die Verbindung angenommen (erstes Lebenszeichen). */
    private fun accepted(key: String, name: String, address: String, backoff: ReconnectBackoff) {
        backoff.reset()
        _connected.update { it + (key to address) }
        scope.launch { store.touch(key, address) }
        Log.i(TAG, "Desktop $name verbunden über $address")
    }

    /**
     * Wartet [ms] – kürzer, wenn seit [seen] ein Anstoß kam (und [ready] zutrifft). Liefert den
     * aktuellen Stand der Anstöße für das nächste Warten.
     */
    private suspend fun waitForWakeup(ms: Long, seen: Long, ready: () -> Boolean = { true }): Long {
        withTimeoutOrNull(ms) { wakeups.first { it != seen && ready() } }
        return wakeups.value
    }

    private suspend fun connectAny(d: LinkedDesktop): Pending? {
        var candidates = withContext(Dispatchers.IO) {
            (listOfNotNull(discovered[d.discoveryId]) + d.addresses.mapNotNull { parseAddress(it) }).distinctBy { label(it) }
        }
        while (candidates.isNotEmpty()) {
            val (addr, socket) = firstReachable(candidates) ?: return null
            candidates = candidates - addr
            try {
                val link = closeOnCancel(socket) { DesktopLink.handshake(socket, identity, d.key.hexToBytes(), hello(null)) }
                return Pending(link, label(addr), emptyList())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "Desktop unter ${label(addr)}: ${e.message}")
            }
        }
        return null
    }

    /**
     * Wählt alle Adressen gleichzeitig an, jede weitere [STAGGER_MS] später (die bevorzugte hat einen
     * kleinen Vorsprung). Die erste Verbindung gewinnt, die anderen werden geschlossen – so kostet
     * eine tote Adresse aus dem QR-Code keine Wartezeit mehr. null, wenn keine erreichbar ist.
     */
    private suspend fun firstReachable(addresses: List<InetSocketAddress>): Pair<InetSocketAddress, Socket>? = coroutineScope {
        val winner = CompletableDeferred<Pair<InetSocketAddress, Socket>?>()
        val lock = Any()
        var decided = false
        var won: Socket? = null
        val attempts = addresses.mapIndexed { i, address ->
            launch(Dispatchers.IO) {
                delay(i * STAGGER_MS)
                val socket = Socket()
                try {
                    closeOnCancel(socket) { socket.connect(address, DesktopLink.CONNECT_TIMEOUT_MS) }
                } catch (e: CancellationException) {
                    runCatching { socket.close() }
                    throw e
                } catch (e: Exception) {
                    runCatching { socket.close() }
                    Log.d(TAG, "Desktop unter ${label(address)} nicht erreichbar: ${e.message}")
                    return@launch
                }
                val first = synchronized(lock) {
                    if (decided) {
                        false
                    } else {
                        decided = true
                        won = socket
                        true
                    }
                }
                if (first) winner.complete(address to socket) else runCatching { socket.close() }
            }
        }
        launch {
            attempts.joinAll()
            winner.complete(null)
        }
        var result: Pair<InetSocketAddress, Socket>? = null
        try {
            result = winner.await()
            result
        } finally {
            val stray = synchronized(lock) {
                decided = true
                won.takeIf { result == null }
            }
            // Abgebrochen, nachdem eine Verbindung schon stand: auch die schließen.
            stray?.let { runCatching { it.close() } }
            coroutineContext.cancelChildren()
        }
    }

    /** Blockierende Arbeit an [socket]; wird die Coroutine abgebrochen, wird er geschlossen – das löst die Blockade. */
    private suspend fun <T> closeOnCancel(socket: Socket, block: () -> T): T = coroutineScope {
        val finished = AtomicBoolean(false)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!finished.get()) runCatching { socket.close() }
            }
        }
        try {
            withContext(Dispatchers.IO) { block() }
        } finally {
            finished.set(true)
            watcher.cancel()
        }
    }

    private fun hello(secret: ByteArray?): JsonObject = DesktopProtocol.hello(
        name = settings.profile.value.name,
        secret = secret?.let { DesktopPairing.encode(it) },
        appVersion = BuildConfig.VERSION_NAME,
        // Mit „Push statt Dauer-Dienst“ kann der Computer das schlafende Handy wecken.
        push = settings.settings.value.advertisedPushEndpoint,
    )

    // ---------------------------------------------------------------- mDNS

    @Suppress("DEPRECATION")
    @Synchronized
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
                synchronized(this@DesktopBridge) { if (discovery === this) discovery = null }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                scope.launch { resolve(info) }
            }
        }
        discovery = listener
        discoveryStartedAt = SystemClock.elapsedRealtime()
        runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure {
                Log.d(TAG, "discoverServices", it)
                discovery = null
            }
    }

    @Synchronized
    private fun stopDiscovery() {
        val listener = discovery ?: return
        discovery = null
        runCatching { nsd?.stopServiceDiscovery(listener) }
    }

    /** Suche neu starten – ohne [force] höchstens alle [DISCOVERY_RESTART_MS]. */
    @Synchronized
    private fun restartDiscovery(force: Boolean) {
        if (!force && discovery != null && SystemClock.elapsedRealtime() - discoveryStartedAt < DISCOVERY_RESTART_MS) return
        stopDiscovery()
        startDiscovery()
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
        val found = InetSocketAddress(host, info.port)
        val before = discovered.put(id, found)
        // Neue Adresse eines Computers, zu dem gerade keine Verbindung besteht: gleich versuchen.
        if (before != found && sessions.none { shortDiscoveryId(it.remoteKeyHex) == id }) wakeups.update { it + 1 }
    }

    // ---------------------------------------------------------------- Sitzung

    /**
     * Eine Verbindung zu einem Desktop: beantwortet Anfragen (siehe [DesktopApi]), schiebt Änderungen nach
     * und hält Lebenszeichen ([LinkLiveness]). [onAccepted] einmal, sobald der Computer etwas geschickt hat
     * oder die Verbindung [ACCEPT_GRACE_MS] hielt – ein abgewiesenes Handy kommt nie so weit.
     */
    private inner class DesktopSession(private val link: DesktopLink, private val onAccepted: () -> Unit) : DesktopApi.Session {
        private val avatars = ConcurrentHashMap<String, String>()
        override var openJob: Job? = null
        override val deviceName: String = link.remoteInfo.str("name")?.takeIf { it.isNotBlank() } ?: Strings.get(R.string.desktop_default_name)
        val remoteKeyHex: String = link.remoteKey.toHex()

        private val acceptedOnce = AtomicBoolean(false)
        val accepted: Boolean get() = acceptedOnce.get()

        /** Weckt die Lebenszeichen-Schleife nach [probe]. */
        private val kick = Channel<Unit>(Channel.CONFLATED)

        /** Ein Ping ist unterwegs (nicht doppelt anstellen, wenn das Senden gerade hängt). */
        private val pinging = AtomicBoolean(false)

        /** Bild-ID aus dem Dateinamen — der enthält den Hash und ändert sich mit dem Bild. */
        override fun register(path: String): String = File(path).name.also { avatars[it] = path }

        override fun pathOf(id: String?): String? = id?.let { avatars[it] }

        override suspend fun send(message: JsonObject) = withContext(Dispatchers.IO) { link.send(message) }

        /** Lebt die Verbindung noch? Ping senden; kommt binnen [PROBE_MS] nichts zurück, wird neu verbunden. */
        fun probe() {
            link.liveness.probe(DesktopLink.now(), PROBE_MS)
            ping()
            kick.trySend(Unit)
        }

        /**
         * Ping im Hintergrund senden: Hängt das Senden (große Nachricht, Computer weg), darf die
         * Lebenszeichen-Schleife nicht mithängen – sonst fiele die tote Verbindung nie auf.
         */
        private fun ping() {
            link.liveness.pinged(DesktopLink.now())
            if (!pinging.compareAndSet(false, true)) return
            scope.launch {
                try {
                    send(obj("t" to "ping"))
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                } finally {
                    pinging.set(false)
                }
            }
        }

        private fun accept() {
            if (acceptedOnce.compareAndSet(false, true)) onAccepted()
        }

        suspend fun run(buffered: List<JsonObject>) = coroutineScope {
            sessions += this@DesktopSession
            try {
                launch {
                    delay(ACCEPT_GRACE_MS)
                    accept()
                }
                launch { api.pushChats(this@DesktopSession) }
                launch { api.pushProfile(this@DesktopSession) }
                launch { api.pushStories(this@DesktopSession) }
                launch { api.pushCall(this@DesktopSession) }
                launch { api.pushSos(this@DesktopSession) }
                launch { heartbeat() }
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

        /**
         * Lebenszeichen: Ping, wenn wir lange nichts gesendet haben; kam vom Computer zu lange nichts
         * (oder keine Antwort auf [probe]), ist die Verbindung tot – dann neu verbinden.
         */
        private suspend fun heartbeat() {
            while (true) {
                when (link.liveness.check(DesktopLink.now())) {
                    LinkLiveness.Action.DEAD -> {
                        link.close()
                        throw IOException("Computer antwortet nicht mehr")
                    }
                    LinkLiveness.Action.PING -> ping()
                    LinkLiveness.Action.NONE -> Unit
                }
                val wait = link.liveness.nextCheckIn(DesktopLink.now()).coerceIn(MIN_CHECK_MS, MAX_CHECK_MS)
                withTimeoutOrNull(wait) { kick.receive() }
            }
        }

        private fun dispatch(scope: CoroutineScope, message: JsonObject) {
            DesktopProtocol.rejection(message)?.let { throw DesktopRejected(it) }
            accept()
            when (message.str("t")) {
                "ping" -> {
                    // Im Standby weckt das Paket die CPU nur kurz – wach halten, bis die Antwort raus ist.
                    pongsInFlight.incrementAndGet()
                    wakeLock?.acquire(PONG_WAKE_MS)
                    scope.launch {
                        try {
                            send(obj("t" to "pong"))
                        } finally {
                            if (pongsInFlight.decrementAndGet() == 0) runCatching { wakeLock?.release() }
                        }
                    }
                }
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
                DesktopProtocol.error(id, e.message ?: Strings.get(R.string.desktop_error_generic), (e as? DesktopError)?.code)
            }
            send(response)
        }
    }

    companion object {
        private const val TAG = "DesktopBridge"
        private const val SERVICE_TYPE = "_meshup-desktop._tcp"
        private const val MIN_BACKOFF_MS = 2_000L
        private const val MAX_BACKOFF_MS = 60_000L

        /** Nach einer beendeten Verbindung kurz warten, dann neu verbinden. */
        private const val RECONNECT_DELAY_MS = 1_000L
        private const val CONFIRM_TIMEOUT_MS = 6_000L
        private const val RESOLVE_TIMEOUT_MS = 8_000L

        /** Mehrere Adressen gleichzeitig: jede weitere so viel später, die bevorzugte hat einen kleinen Vorsprung. */
        private const val STAGGER_MS = 250L

        /** Nach einem Anstoß muss der Computer binnen dieser Zeit antworten, sonst wird neu verbunden. */
        const val PROBE_MS = 4_000L

        /** Als angenommen gilt die Verbindung nach dem ersten Lebenszeichen oder spätestens nach dieser Zeit. */
        private const val ACCEPT_GRACE_MS = 3_000L

        /** So oft hintereinander sofort getrennt → abgewiesen (ältere Computer ohne Absage). */
        private const val QUICK_CLOSE_LIMIT = 3

        private const val DISCOVERY_RESTART_MS = 15_000L
        private const val PONG_WAKE_MS = 2_000L
        private const val UNLINK_NOTICE_MS = 2_000L
        private const val MIN_CHECK_MS = 250L
        private const val MAX_CHECK_MS = 30_000L

        fun parseAddress(text: String): InetSocketAddress? {
            val i = text.lastIndexOf(':')
            if (i <= 0) return null
            val port = text.substring(i + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            // Löst Namen auf — nur von IO-Threads aufrufen.
            return runCatching { InetSocketAddress(text.substring(0, i).removeSurrounding("[", "]"), port) }.getOrNull()
        }

        private fun label(address: InetSocketAddress): String = "${address.hostString}:${address.port}"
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
