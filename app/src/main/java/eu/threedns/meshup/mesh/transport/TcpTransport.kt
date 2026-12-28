package eu.threedns.meshup.mesh.transport

import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import eu.threedns.meshup.R
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.data.shortIdOf
import eu.threedns.meshup.mesh.TransportFix
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.SystemClock
import android.util.Log
import eu.threedns.meshup.mesh.LinkHost
import eu.threedns.meshup.mesh.Transport
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.TransportState
import eu.threedns.meshup.mesh.link.DuplexStream
import eu.threedns.meshup.net.NetProxy
import eu.threedns.meshup.net.ProxyConfig
import eu.threedns.meshup.util.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

class SocketStream(private val socket: Socket) : DuplexStream {
    override val input: InputStream = socket.getInputStream()
    override val output: OutputStream = socket.getOutputStream()
    override val remoteHost: String? = socket.inetAddress?.hostAddress?.substringBefore('%')
    override val description: String = "$remoteHost:${socket.port}"

    override fun setRealtime(enabled: Boolean) {
        runCatching { socket.sendBufferSize = if (enabled) REALTIME_SEND_BUFFER else BULK_SEND_BUFFER }
    }

    override fun close() = socket.close()

    private companion object {
        /** Linux verdoppelt den Wert; reicht für Ton und Video, staut aber kaum etwas auf. */
        const val REALTIME_SEND_BUFFER = 16 * 1024

        /** Nach dem Anruf wieder reichlich für Dateien (die automatische Anpassung bleibt aus). */
        const val BULK_SEND_BUFFER = 512 * 1024
    }
}

/**
 * TCP-Transport: ein Server-Socket für eingehende Verbindungen, mDNS/DNS-SD
 * ("_meshup._tcp") zum Finden von Geräten im selben WLAN bzw. Hotspot, und
 * feste Adressen (host:port) für Netze ohne Multicast, etwa ein VPN.
 */
class TcpTransport(
    private val context: Context,
    private val host: LinkHost,
    private val manualPeers: () -> Set<String>,
) : Transport {
    override val kind = TransportKind.LAN

    private val _state = MutableStateFlow<TransportState>(TransportState.Off)
    override val state: StateFlow<TransportState> = _state.asStateFlow()

    private val nsd: NsdManager? = context.getSystemService(NsdManager::class.java)
    private val connectivity: ConnectivityManager? = context.getSystemService(ConnectivityManager::class.java)

    private var scope: CoroutineScope? = null
    private var server: ServerSocket? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var refreshJob: Job? = null
    private val resolveLock = Mutex()

    private class Endpoint(
        val shortId: String,
        @Volatile var service: NsdServiceInfo,
        val firstSeen: Long = SystemClock.elapsedRealtime(),
    ) {
        @Volatile var address: InetSocketAddress? = null
        @Volatile var lastAttempt = 0L
        @Volatile var failures = 0
        @Volatile var connecting = false
    }

    private class ManualEndpoint {
        @Volatile var key: String? = null
        @Volatile var lastAttempt = 0L
        @Volatile var failures = 0
        @Volatile var connecting = false
    }

    private val endpoints = ConcurrentHashMap<String, Endpoint>()
    private val manual = ConcurrentHashMap<String, ManualEndpoint>()
    private val wakeup = Wakeup()
    private val schedule = ConnectSchedule(BASE_BACKOFF_MS, MAX_BACKOFF_MS, YIELD_MS)

    val port: Int get() = server?.localPort ?: 0

    @Synchronized
    override fun start() {
        if (scope != null) return
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = sc
        _state.value = TransportState.Starting
        sc.launch {
            val ss = try {
                openServer()
            } catch (e: Exception) {
                Log.e(TAG, "Server-Socket", e)
                _state.value = TransportState.Unavailable(UiText.of(R.string.mesh_tcp_port_unavailable))
                return@launch
            }
            // Unter derselben Sperre wie [stop]: Kam es während des Öffnens, räumte es nichts mehr weg – Port, Gerätesuche und
            // Netzwerk-Callback blieben sonst offen.
            val current = synchronized(this@TcpTransport) {
                if (scope !== sc) return@synchronized false
                server = ss
                // Ohne Berechtigung (Android 17+) keine Gerätesuche im WLAN; feste Adressen,
                // etwa über ein VPN, funktionieren trotzdem.
                if (hasPermission(context)) startNsd(ss.localPort)
                registerNetworkCallback()
                updateState()
                true
            }
            if (!current) {
                runCatching { ss.close() }
                return@launch
            }
            launch { acceptLoop(ss) }
            // Abgerissene Verbindung bzw. ein Anruf beginnt (dann öfter versuchen): gleich neu rechnen.
            launch { host.linkLost.collect { wakeup.poke() } }
            launch { host.callPeers.collect { wakeup.poke() } }
            connectLoop()
        }
    }

    @Synchronized
    override fun stop() {
        val sc = scope ?: return
        scope = null
        unregisterNetworkCallback()
        stopNsd()
        runCatching { server?.close() }
        server = null
        sc.cancel()
        endpoints.clear()
        _state.value = TransportState.Off
    }

    private fun openServer(): ServerSocket {
        val ss = ServerSocket()
        ss.reuseAddress = true
        try {
            ss.bind(InetSocketAddress(DEFAULT_PORT))
        } catch (e: Exception) {
            Log.w(TAG, "Port $DEFAULT_PORT belegt, nehme freien Port")
            ss.bind(InetSocketAddress(0))
        }
        return ss
    }

    private suspend fun acceptLoop(ss: ServerSocket) = withContext(Dispatchers.IO) {
        while (isActive && !ss.isClosed) {
            val socket = try {
                ss.accept()
            } catch (e: Exception) {
                if (!ss.isClosed) Log.w(TAG, "accept", e)
                break
            }
            // Eben abgewiesenes (blockiertes) Gerät: gleich schließen, noch vor dem Handshake – sonst sähe es uns bei jedem
            // neuen Versuch kurz als verbunden, und auch eine ältere App wartet dann immer länger bis zum nächsten.
            if (socket.inetAddress?.hostAddress?.substringBefore('%')?.let(host::refusesAddress) == true) {
                runCatching { socket.close() }
                continue
            }
            configure(socket)
            host.onStream(SocketStream(socket), TransportKind.LAN, initiator = false)
        }
    }

    private fun configure(socket: Socket) {
        socket.tcpNoDelay = true
        socket.keepAlive = true
    }

    /**
     * Wählt gefundene und feste Adressen nach Fristen an statt im festen Takt: schläft bis zum nächsten fälligen Versuch,
     * bis mDNS ein Gerät meldet, eine Verbindung abreißt oder ein Anruf beginnt. Feste Adressen können sich in den
     * Einstellungen ändern, ohne dass wir davon hören – ohne Frist wird deshalb nach [IDLE_CHECK_MS] nachgesehen.
     */
    private suspend fun connectLoop() {
        while (scope != null) {
            val now = SystemClock.elapsedRealtime()
            var next = Long.MAX_VALUE
            // Läuft ein Anruf über den Mesh-Node, das Gegenüber im WLAN öfter versuchen: direkt ist besser.
            val callShortIds = host.callPeers.value.mapTo(HashSet()) { shortIdOf(it.hexToBytes()) }
            for (ep in endpoints.values) {
                if (ep.connecting || host.hasLink(ep.shortId, TransportKind.LAN) || host.refusesShortId(ep.shortId)) continue
                val wait = schedule.backoff(ep.failures).let { if (ep.shortId in callShortIds) minOf(it, CALL_BACKOFF_MS) else it }
                // Gleichzeitiges Wählen vermeiden: die größere Kurz-ID wartet kurz.
                val due = schedule.dueAt(ep.lastAttempt, ep.failures, ep.firstSeen, host.shouldInitiateFirst(ep.shortId), wait)
                if (now < due) {
                    next = minOf(next, due)
                    continue
                }
                ep.connecting = true
                ep.lastAttempt = now
                scope?.launch {
                    try {
                        val ok = connectEndpoint(ep)
                        ep.failures = if (ok) 0 else ep.failures + 1
                    } finally {
                        ep.connecting = false
                        wakeup.poke()
                    }
                }
            }
            for (address in manualPeers()) {
                val ep = manual.getOrPut(address) { ManualEndpoint() }
                val known = ep.key
                if (ep.connecting || (known != null && host.hasLinkToKey(known))) continue
                val due = ep.lastAttempt + schedule.backoff(ep.failures)
                if (now < due) {
                    next = minOf(next, due)
                    continue
                }
                ep.connecting = true
                ep.lastAttempt = now
                scope?.launch {
                    try {
                        val key = connectTo(address)
                        if (key != null) ep.key = key
                        ep.failures = if (key != null) 0 else ep.failures + 1
                    } finally {
                        ep.connecting = false
                        wakeup.poke()
                    }
                }
            }
            manual.keys.retainAll(manualPeers())
            val wait = if (next == Long.MAX_VALUE) IDLE_CHECK_MS else (next - SystemClock.elapsedRealtime()).coerceIn(MIN_WAIT_MS, IDLE_CHECK_MS)
            wakeup.await(wait)
        }
    }

    private suspend fun connectEndpoint(ep: Endpoint): Boolean {
        // Gemerkt vor dem Einschalten des Proxys: neu auswählen.
        val address = ep.address?.takeIf { lanAddress(listOf(it.address)) != null } ?: resolve(ep.service)?.also { ep.address = it } ?: return false
        val key = openAndConnect(TransportKind.LAN) { openDirect(address) }
        if (key == null) ep.address = null // beim nächsten Mal neu auflösen
        return key != null
    }

    /** Verbindet zu "host:port" (Port optional). Liefert den Schlüssel der Gegenseite. */
    suspend fun connectTo(address: String): String? {
        val (hostPart, portPart) = parseAddress(address) ?: return null
        return openAndConnect(TransportKind.DIRECT) { openFixed(hostPart, portPart) }
    }

    private suspend fun openAndConnect(kind: TransportKind, open: () -> Socket): String? {
        val opened = AtomicReference<Socket?>(null)
        val socket = try {
            withContext(Dispatchers.IO) {
                try {
                    open().also(opened::set).also(::configure)
                } catch (e: Exception) {
                    Log.d(TAG, "Verbindung fehlgeschlagen: ${e.message}")
                    runCatching { opened.get()?.close() }
                    null
                }
            } ?: return null
        } catch (e: CancellationException) {
            runCatching { opened.get()?.close() }
            throw e
        }
        return host.connectStream(SocketStream(socket), kind)
    }

    // ---------------------------------------------------------------- mDNS

    private fun serviceName() = "$SERVICE_PREFIX${host.myShortId}"

    private fun startNsd(port: Int) {
        val nsd = nsd ?: return
        val myId = host.myShortId
        val name = serviceName()
        val info = NsdServiceInfo().apply {
            serviceName = name
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute("id", myId)
            setAttribute("v", "1")
        }
        val reg = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                Log.d(TAG, "Angemeldet als ${info.serviceName}")
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "Anmeldung fehlgeschlagen: $errorCode")
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        val disc = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                Log.d(TAG, "Suche gestartet")
            }

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "Suche fehlgeschlagen: $errorCode")
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit

            override fun onServiceFound(info: NsdServiceInfo) {
                val id = shortIdFromName(info.serviceName) ?: return
                if (id == host.myShortId) return
                val existing = endpoints[id]
                if (existing == null) {
                    Log.d(TAG, "Gefunden: ${info.serviceName}")
                    endpoints[id] = Endpoint(id, info)
                    wakeup.poke()
                } else {
                    existing.service = info
                    existing.address = null
                }
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                val id = shortIdFromName(info.serviceName) ?: return
                endpoints.remove(id)
            }
        }
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, reg) }
            .onSuccess { registration = reg }
            .onFailure { Log.w(TAG, "registerService", it) }
        runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, disc) }
            .onSuccess { discovery = disc }
            .onFailure { Log.w(TAG, "discoverServices", it) }
    }

    private fun stopNsd() {
        val nsd = nsd ?: return
        registration?.let { runCatching { nsd.unregisterService(it) } }
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        registration = null
        discovery = null
    }

    /** NSD erlaubt vor Android 14 nur eine Auflösung gleichzeitig. */
    @Suppress("DEPRECATION")
    private suspend fun resolve(service: NsdServiceInfo): InetSocketAddress? = resolveLock.withLock {
        val nsd = nsd ?: return null
        withTimeoutOrNull(RESOLVE_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val listener = object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                        Log.d(TAG, "Auflösen fehlgeschlagen: $errorCode")
                        if (cont.isActive) cont.resume(null)
                    }

                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val addr = pickAddress(info)
                        if (cont.isActive) cont.resume(addr?.let { InetSocketAddress(it, info.port) })
                    }
                }
                runCatching { nsd.resolveService(service, listener) }.onFailure { if (cont.isActive) cont.resume(null) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun pickAddress(info: NsdServiceInfo): InetAddress? {
        val all = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses else listOfNotNull(info.host)
        return lanAddress(all)
    }

    private fun shortIdFromName(name: String): String? {
        if (!name.startsWith(SERVICE_PREFIX)) return null
        val id = name.removePrefix(SERVICE_PREFIX).take(16)
        return id.takeIf { it.length == 16 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
    }

    // ---------------------------------------------------------------- Netzwerkwechsel

    private fun registerNetworkCallback() {
        val cm = connectivity ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = scheduleRefresh()
            override fun onLost(network: Network) = scheduleRefresh()
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        runCatching { cm.registerNetworkCallback(request, cb) }.onSuccess { networkCallback = cb }
    }

    private fun unregisterNetworkCallback() {
        networkCallback?.let { cb -> runCatching { connectivity?.unregisterNetworkCallback(cb) } }
        networkCallback = null
    }

    /** Nach einem Netzwechsel mDNS neu anmelden; sonst bleiben alte Einträge hängen. */
    private fun scheduleRefresh() {
        val sc = scope ?: return
        refreshJob?.cancel()
        refreshJob = sc.launch {
            delay(2000)
            synchronized(this@TcpTransport) {
                if (scope !== sc) return@launch
                stopNsd()
                endpoints.clear()
                server?.localPort?.let { if (hasPermission(context)) startNsd(it) }
                updateState()
            }
        }
    }

    private fun updateState() {
        val addresses = localAddresses()
        _state.value = if (!hasPermission(context)) {
            TransportState.Unavailable(UiText.of(R.string.mesh_tcp_local_network_denied), TransportFix.GRANT_PERMISSION)
        } else if (addresses.isEmpty()) {
            TransportState.Active(UiText.of(R.string.mesh_tcp_no_wifi, port))
        } else {
            TransportState.Active(UiText.Plain(addresses.joinToString(", ") { "$it:$port" }))
        }
    }

    fun localAddresses(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .map { it.hostAddress ?: "" }
            .filter { it.isNotEmpty() }
    }.getOrDefault(emptyList())

    companion object {
        private const val TAG = "TcpTransport"
        const val DEFAULT_PORT = 47474

        private fun openDirect(address: InetSocketAddress): Socket {
            val s = Socket()
            try {
                s.connect(address, CONNECT_TIMEOUT_MS)
                return s
            } catch (e: Exception) {
                runCatching { s.close() }
                throw e
            }
        }

        /**
         * Adresse eines per mDNS gefundenen Geräts, IPv4 zuerst. Mit Proxy ([proxied]) nur lokale: Die Antwort gibt irgendwer im
         * WLAN – mit einer öffentlichen Adresse darin ginge die Verbindung sonst am Proxy vorbei ins Internet.
         */
        internal fun lanAddress(all: List<InetAddress>, proxied: Boolean = NetProxy.current != null): InetAddress? {
            val usable = if (proxied) all.filter { NetProxy.isLocalLiteral(it.hostAddress.orEmpty().substringBefore('%')) } else all
            return usable.firstOrNull { it is Inet4Address } ?: usable.firstOrNull()
        }

        /**
         * Feste Adresse anwählen. Ist ein Proxy eingestellt, geht alles außer lokalen IP-Adressen (WLAN, VPN) über ihn – auch die
         * Namensauflösung; scheitert er, scheitert die Verbindung (net.NetProxy).
         */
        internal fun openFixed(host: String, port: Int, proxy: ProxyConfig? = NetProxy.forHost(host)): Socket =
            if (proxy != null) NetProxy.connect(proxy, host, port, CONNECT_TIMEOUT_MS) else openDirect(InetSocketAddress(InetAddress.getByName(host), port))

        private const val SERVICE_TYPE = "_meshup._tcp"
        private const val SERVICE_PREFIX = "MeshUp-"
        private const val CONNECT_TIMEOUT_MS = 6000
        private const val RESOLVE_TIMEOUT_MS = 8000L

        /** Kürzeste bzw. längste Wartezeit der Verbindungsschleife. */
        private const val MIN_WAIT_MS = 200L
        private const val IDLE_CHECK_MS = 30_000L
        private const val YIELD_MS = 8000L
        private const val BASE_BACKOFF_MS = 4000L
        private const val MAX_BACKOFF_MS = 120_000L
        private const val CALL_BACKOFF_MS = 6_000L

        /** Android 17 (API 37) verlangt eine Laufzeit-Berechtigung für das lokale Netz. */
        const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

        fun requiredPermissions(): Array<String> =
            if (Build.VERSION.SDK_INT >= 37) arrayOf(LOCAL_NETWORK_PERMISSION) else emptyArray()

        fun hasPermission(context: Context): Boolean = requiredPermissions().all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }

        fun parseAddress(address: String): Pair<String, Int>? {
            val trimmed = address.trim()
            if (trimmed.isEmpty()) return null
            // [IPv6]:port, host:port oder nur host
            if (trimmed.startsWith("[")) {
                val end = trimmed.indexOf(']')
                if (end < 0) return null
                val h = trimmed.substring(1, end)
                val p = trimmed.substring(end + 1).removePrefix(":").toIntOrNull() ?: DEFAULT_PORT
                return h to p
            }
            val colons = trimmed.count { it == ':' }
            if (colons == 1) {
                val p = trimmed.substringAfter(':').toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
                return trimmed.substringBefore(':') to p
            }
            return trimmed to DEFAULT_PORT
        }
    }
}
