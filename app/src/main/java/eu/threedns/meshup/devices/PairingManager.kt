package eu.threedns.meshup.devices

import android.app.NotificationManager
import android.content.pm.ApplicationInfo
import android.os.Build
import android.provider.Settings
import android.util.Log
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.BuildConfig
import eu.threedns.meshup.RestartActivity
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.desktop.DesktopBridge
import eu.threedns.meshup.mesh.MeshService
import eu.threedns.meshup.mesh.PairingHandler
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.link.FrameType
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.transport.SocketStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Socket

/**
 * Kopplung in der App (Mehrgeräte Phase 2): verbindet die Abläufe aus [PairingSession] mit Engine, Transporten,
 * Kopplungsdatei ([PairingArchive]) und Oberfläche.
 *
 * - Hauptgerät ([startAdd]): Code gescannt → über WLAN (Adressen aus dem Code), den Mesh-Node (Tunnel zum
 *   Geräteschlüssel) oder Bluetooth/mDNS (verbinden von selbst) zum neuen Gerät verbinden, dann [PairingPrimary].
 * - Neues Gerät ([startLink]): Engine starten (in der Einrichtung läuft sie sonst noch nicht), Code mit frischem
 *   Geheimnis zeigen, auf das Hauptgerät warten ([PairingSecondary]); danach Neustart als Zweitgerät.
 *
 * Rückfragen („hinzufügen?“, „verknüpfen?“) stellt die Oberfläche anhand von [adding] bzw. [linking] und beantwortet sie
 * mit [answer].
 */
class PairingManager(private val c: AppContainer) : PairingHandler {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Stand am Hauptgerät; null = keine Kopplung. */
    data class AddState(val code: PairCode, val step: PairingPrimary.State?, val reason: Int = 0) {
        /** Verbindet noch (vor dem ersten Schritt des Ablaufs). */
        val connecting: Boolean get() = step == null && reason == 0
    }

    /** Stand am neuen Gerät; [code] fehlt, solange die Engine startet. */
    data class LinkState(val code: PairCode?, val step: PairingSecondary.State)

    private val _adding = MutableStateFlow<AddState?>(null)
    val adding: StateFlow<AddState?> = _adding.asStateFlow()

    private val _linking = MutableStateFlow<LinkState?>(null)
    val linking: StateFlow<LinkState?> = _linking.asStateFlow()

    @Volatile
    private var session: PairingSession? = null
    private var job: Job? = null

    @Volatile
    private var question: CompletableDeferred<Boolean>? = null

    /** Engine für die Kopplung gestartet (Einrichtung) – beim Verlassen wieder stoppen. */
    @Volatile
    private var startedEngine = false

    private val outFile get() = File(c.app.cacheDir, "pairing/out.meshup")
    private val inFile get() = File(c.app.cacheDir, "pairing/in.meshup")

    /** Antwort auf die aktuelle Rückfrage (true = hinzufügen bzw. verknüpfen). */
    fun answer(ok: Boolean) {
        question?.complete(ok)
    }

    private suspend fun ask(): Boolean {
        val q = CompletableDeferred<Boolean>()
        question = q
        return try {
            q.await()
        } finally {
            question = null
        }
    }

    /** Laufende Kopplung abbrechen (die Gegenseite bekommt CANCEL). */
    fun cancel() {
        question?.complete(false)
        session?.cancel()
    }

    /** Ergebnis gesehen: Zustand vergessen; am neuen Gerät die Engine wieder stoppen, wenn sie nur dafür lief. */
    fun dismiss() {
        cancel()
        _adding.value = null
        _linking.value = null
        if (startedEngine && !c.settings.settings.value.onboarded) {
            startedEngine = false
            c.engine.stop()
        }
    }

    override fun onPairFrame(peerKey: String, type: Int, body: ByteArray) {
        val s = session ?: return
        when (type) {
            FrameType.PAIR -> PairProtocol.decode(body)?.let { s.deliver(PairEvent.Message(peerKey, it)) }
            FrameType.PAIR_DATA -> PairProtocol.parseData(body)?.let { (offset, bytes) -> s.deliver(PairEvent.Data(peerKey, offset, bytes)) }
        }
    }

    private fun link(peer: String) = object : PairLink {
        override fun send(message: PairMessage) = c.engine.sendPairFrame(peer, FrameType.PAIR, PairProtocol.encode(message))

        override fun sendData(offset: Long, bytes: ByteArray, length: Int) =
            c.engine.sendPairFrame(peer, FrameType.PAIR_DATA, PairProtocol.dataFrame(offset, bytes, length))
    }

    /** Verbindung zu [peer] weg (länger als ein Wechsel des Transports dauert): der Ablauf bricht ab. */
    private fun watchLink(s: PairingSession, peer: () -> String?) = scope.launch {
        c.engine.peers.collectLatest { peers ->
            val key = peer() ?: return@collectLatest
            if (peers.none { it.key == key }) {
                delay(LINK_GRACE_MS)
                s.deliver(PairEvent.Down(key))
            }
        }
    }

    // ---------------------------------------------------------------- Hauptgerät

    /** Gerät aus dem gescannten Code hinzufügen. */
    fun startAdd(code: PairCode) {
        if (job?.isActive == true) return
        _adding.value = AddState(code, null)
        job = scope.launch {
            val reason = runCatching { runAdd(code) }.getOrElse {
                Log.e(TAG, "Kopplung fehlgeschlagen", it)
                PairProtocol.Reason.FAILED
            }
            if (reason != null) _adding.value = AddState(code, null, reason)
            session = null
            outFile.delete()
        }
    }

    /** null = der Ablauf lief (Ergebnis in [adding]), sonst Grund, warum er gar nicht erst begann. */
    private suspend fun runAdd(code: PairCode): Int? {
        val lists = c.deviceLists
        val local = c.local
        if (!c.settings.settings.value.multiDevicePreview) return PairProtocol.Reason.FAILED
        if (!local.isPrimary) return PairProtocol.Reason.NOT_PRIMARY
        lists.refusal(code.deviceKey, code.kind, null)?.let { return it }
        val current = lists.own ?: return PairProtocol.Reason.FAILED
        if (!connect(code)) return UNREACHABLE
        val primary = PairingPrimary(
            code = code,
            link = link(code.deviceKey),
            account = local.accountKey,
            primary = local.device.publicKey,
            accountName = c.settings.profile.value.name,
            currentList = current.signed,
            appVersion = BuildConfig.VERSION_NAME,
            hooks = object : PairingPrimary.Hooks {
                override suspend fun precheck(kind: Int, proof: ByteArray) = lists.refusal(code.deviceKey, kind, proof)
                override suspend fun confirm(name: String, kind: Int) = ask()
                override suspend fun prepare(): PairArchive {
                    val names = c.ownDeviceNotes.names() + (local.deviceId to (c.ownDeviceNotes.names()[local.deviceId] ?: deviceName()))
                    PairingArchive.export(c, code.device, outFile, names)
                    return FileArchive(outFile)
                }
                override suspend fun sign(kind: Int, proof: ByteArray) = lists.addDevice(code.deviceKey, kind, proof)
            },
        )
        session = primary
        val states = scope.launch { primary.state.collect { _adding.value = AddState(code, it) } }
        val watch = watchLink(primary) { code.deviceKey }
        val result = primary.run()
        watch.cancel()
        states.cancel()
        _adding.value = AddState(code, result)
        if (result is PairingPrimary.State.Done) {
            c.ownDeviceNotes.setName(code.deviceKey, result.name)
            Log.i(TAG, "Gerät ${result.name} gekoppelt (${if (result.confirmed) "bestätigt" else "ohne Bestätigung"})")
        }
        return null
    }

    /**
     * Zum neuen Gerät verbinden: alle WLAN-Adressen aus dem Code gleichzeitig, dazu wiederholt ein Tunnel über die
     * Mesh-Nodes; Bluetooth und mDNS finden es von selbst. Fertig, sobald eine Verbindung mit genau diesem Schlüssel steht.
     */
    private suspend fun connect(code: PairCode): Boolean {
        val key = code.deviceKey
        if (c.engine.hasLinkToKey(key)) return true
        if (!c.engine.running) c.engine.start()
        val attempts = scope.launch {
            code.addresses.forEach { address -> launch { dial(address) } }
            while (isActive) {
                c.relay.connectTo(key)
                delay(RELAY_RETRY_MS)
            }
        }
        val ok = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { c.engine.peers.first { peers -> peers.any { it.key == key } } } != null
        attempts.cancel()
        return ok
    }

    private suspend fun dial(address: String) = withContext(Dispatchers.IO) {
        val target = DesktopBridge.parseAddress(address) ?: return@withContext
        val socket = Socket()
        try {
            socket.connect(target, DIAL_TIMEOUT_MS)
            socket.tcpNoDelay = true
            socket.keepAlive = true
            c.engine.connectStream(SocketStream(socket), TransportKind.LAN)
        } catch (e: Exception) {
            Log.d(TAG, "Neues Gerät unter $address nicht erreichbar: ${e.message}")
            runCatching { socket.close() }
        }
    }

    // ---------------------------------------------------------------- Neues Gerät

    /** Code zeigen und auf das Hauptgerät warten. Jeder Start bringt ein frisches Geheimnis. */
    fun startLink() {
        if (job?.isActive == true) return
        _linking.value = LinkState(null, PairingSecondary.State.Waiting)
        job = scope.launch {
            runCatching { runLink() }.onFailure {
                Log.e(TAG, "Verknüpfen fehlgeschlagen", it)
                _linking.value = LinkState(_linking.value?.code, PairingSecondary.State.Failed(PairProtocol.Reason.FAILED, false))
            }
            session = null
            inFile.delete()
        }
    }

    private suspend fun runLink() {
        val local = c.local
        if (!local.isPrimary || c.settings.settings.value.onboarded) {
            _linking.value = LinkState(null, PairingSecondary.State.Failed(PairProtocol.Reason.FAILED, false))
            return
        }
        if (!c.engine.running) {
            c.engine.start()
            startedEngine = true
        }
        val code = PairCode(local.device.publicKey, Crypto.randomBytes(PairCode.SECRET_SIZE), addresses(awaitPort()), deviceName(), ownKind())
        if (c.app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) Log.i(TAG, "Kopplungscode: ${code.toUri()}")
        val secondary = PairingSecondary(
            code = code,
            devicePrivateKey = local.device.privateKey,
            linkTo = { link(it) },
            appVersion = BuildConfig.VERSION_NAME,
            hooks = object : PairingSecondary.Hooks {
                override suspend fun confirm(accountName: String, account: String, size: Long) = ask()
                override fun checkSpace(size: Long): Int? =
                    if (c.app.dataDir.usableSpace < size * 3 + SPACE_RESERVE) PairProtocol.Reason.NO_SPACE else null
                override fun openSink(): PairSink = FileSink(inFile)
                override suspend fun stage(account: String) = PairingArchive.stage(c, inFile, account).also { inFile.delete() }
                override suspend fun finalize(list: VerifiedDeviceList) = PairingArchive.finalize(c, list)
                override fun discard() {
                    inFile.delete()
                    PairingArchive.discard(c.app)
                }
            },
        )
        session = secondary
        val states = scope.launch { secondary.state.collect { _linking.value = LinkState(code, it) } }
        val watch = watchLink(secondary) { secondary.peer }
        val result = secondary.run()
        watch.cancel()
        states.cancel()
        _linking.value = LinkState(code, result)
    }

    /** Fertig gekoppelt: neu starten – der nächste Start übernimmt Konto und Geräteschlüssel. */
    fun restart() {
        stopForRestart()
        RestartActivity.restart(c.app)
    }

    /**
     * Engine und Vordergrunddienst anhalten, bevor der Prozess endet: Der Dienst ist „sticky“ – Android startete ihn sonst
     * im neuen Prozess gleich wieder, mit Engine, noch vor der Einrichtung.
     */
    private fun stopForRestart() {
        MeshService.stop(c.app)
        c.engine.stop()
    }

    /** Port des eigenen TCP-Servers, sobald er läuft (höchstens ein paar Sekunden). */
    private suspend fun awaitPort(): Int {
        repeat(50) {
            val port = c.tcp.port
            if (port > 0) return port
            delay(100)
        }
        return 0
    }

    /** IPv4-Adressen dieses Geräts im lokalen Netz mit [port] – für den Code. */
    private fun addresses(port: Int): List<String> {
        if (port <= 0) return emptyList()
        return runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                .map { "${it.hostAddress}:$port" }
                .distinct()
                .take(PairCode.MAX_ADDRESSES)
        }.getOrDefault(emptyList())
    }

    /** Name dieses Geräts, wie es sich beim Koppeln meldet (Gerätename aus den Android-Einstellungen, sonst Modell). */
    fun deviceName(): String =
        PairCode.clean(runCatching { Settings.Global.getString(c.app.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull() ?: Build.MODEL)
            .ifBlank { Build.MODEL }

    private fun ownKind(): Int = if (c.app.resources.configuration.smallestScreenWidthDp >= 600) DeviceKind.TABLET else DeviceKind.PHONE

    // ---------------------------------------------------------------- Abmelden

    /**
     * Zweitgerät meldet sich ab: Bitte ans Hauptgerät (Umschlag, über jeden Weg). true = es hat sie bekommen
     * (Zustellquittung binnen weniger Sekunden). Gelöscht wird danach in jedem Fall ([resetAndRestart]).
     */
    suspend fun leave(): Boolean {
        val local = c.local
        if (local.isPrimary) return false
        if (!c.engine.running) c.engine.start()
        val ids = c.outbox.seal(local.accountId, Payload.DeviceLeave(System.currentTimeMillis()))
        c.outbox.announce(ids)
        return withTimeoutOrNull(LEAVE_TIMEOUT_MS) { c.deviceLists.delivered.first { it in ids } } != null
    }

    /** Alle Kontodaten dieses Geräts löschen und neu einrichten (abgemeldet oder entfernt). */
    fun resetAndRestart() {
        stopForRestart()
        runCatching { c.app.getSystemService(NotificationManager::class.java)?.cancelAll() }
        AccountReset.schedule(c.app)
        RestartActivity.restart(c.app)
    }

    /** Kopplungsdatei zum Senden, Stück für Stück gelesen. */
    private class FileArchive(file: File) : PairArchive {
        private val raf = RandomAccessFile(file, "r")
        override val size: Long = raf.length()

        override fun read(offset: Long, buffer: ByteArray): Int {
            raf.seek(offset)
            return raf.read(buffer, 0, minOf(buffer.size.toLong(), size - offset).toInt())
        }

        override fun close() = raf.close()
    }

    private class FileSink(file: File) : PairSink {
        private val out = file.apply { parentFile?.mkdirs() }.outputStream().buffered(SINK_BUFFER)

        override fun write(bytes: ByteArray, offset: Int, length: Int) = out.write(bytes, offset, length)

        override fun close() = out.close()
    }

    companion object {
        private const val TAG = "Pairing"

        /** Eigener Grund: das neue Gerät war über keinen Weg erreichbar. */
        const val UNREACHABLE = 50
        private const val CONNECT_TIMEOUT_MS = 60_000L
        private const val DIAL_TIMEOUT_MS = 5_000
        private const val RELAY_RETRY_MS = 5_000L
        private const val LINK_GRACE_MS = 8_000L
        private const val LEAVE_TIMEOUT_MS = 12_000L
        private const val SPACE_RESERVE = 64L * 1024 * 1024
        private const val SINK_BUFFER = 256 * 1024
    }
}
