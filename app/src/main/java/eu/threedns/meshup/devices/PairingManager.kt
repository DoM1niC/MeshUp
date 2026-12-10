package eu.threedns.meshup.devices

import android.content.pm.ApplicationInfo
import android.os.Build
import android.provider.Settings
import android.util.Log
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.BuildConfig
import eu.threedns.meshup.RestartActivity
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.hexToBytes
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
import kotlinx.coroutines.cancelAndJoin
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
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/**
 * Kopplung in der App (Mehrgeräte Phase 2, Fortsetzen und Auswahl Phase 5a): verbindet die Abläufe aus [PairingSession]
 * mit Engine, Transporten, Kopplungsdatei ([PairingArchive]), Teilstand ([PairingStore]) und Oberfläche.
 *
 * - Hauptgerät ([startAdd]): Code gescannt → über WLAN (Adressen aus dem Code), den Mesh-Node (Tunnel zum
 *   Geräteschlüssel) oder Bluetooth/mDNS (verbinden von selbst) zum neuen Gerät verbinden, dann [PairingPrimary]. Reißt
 *   die Verbindung ab, verbindet es eine Weile von selbst neu und setzt fort; danach bleibt die Kopplungsdatei liegen
 *   ([stored]) und „Fortsetzen“ geht auch nach einem Neustart – mit dem gespeicherten Code, ohne neuen Scan.
 * - Neues Gerät ([startLink]): Engine starten (in der Einrichtung läuft sie sonst noch nicht), Code zeigen, auf das
 *   Hauptgerät warten ([PairingSecondary]); danach Neustart als Zweitgerät. Mit einem Teilstand zeigt es denselben Code
 *   wie zuvor (gleiches Geheimnis), sonst einen mit frischem Geheimnis.
 *
 * Rückfragen („hinzufügen?“ mit Auswahl, „verknüpfen?“) stellt die Oberfläche anhand von [adding] bzw. [linking] und
 * beantwortet sie mit [answerAdd] bzw. [answer].
 */
class PairingManager(private val c: AppContainer) : PairingHandler {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Teilstand abgebrochener Kopplungen (Phase 5a) – an den Keystore dieses Geräts versiegelt. */
    private val store = PairingStore(File(c.app.noBackupFilesDir, "pairing"), c.identityStore::encrypt, c.identityStore::decrypt)

    /**
     * Stand am Hauptgerät; null = keine Kopplung. [sent]/[total] = übertragen bis zur letzten Unterbrechung,
     * [reconnecting] = Verbindung weg, es wird neu verbunden, um fortzusetzen.
     */
    data class AddState(
        val code: PairCode,
        val step: PairingPrimary.State?,
        val reason: Int = 0,
        val sent: Long = 0,
        val total: Long = 0,
        val reconnecting: Boolean = false,
    ) {
        /** Verbindet noch (vor dem ersten Schritt des Ablaufs). */
        val connecting: Boolean get() = step == null && reason == 0 && !reconnecting
    }

    /** Stand am neuen Gerät; [code] fehlt, solange die Engine startet. */
    data class LinkState(val code: PairCode?, val step: PairingSecondary.State)

    private val _adding = MutableStateFlow<AddState?>(null)
    val adding: StateFlow<AddState?> = _adding.asStateFlow()

    private val _linking = MutableStateFlow<LinkState?>(null)
    val linking: StateFlow<LinkState?> = _linking.asStateFlow()

    private val _stored = MutableStateFlow<PairingStore.Outgoing?>(null)

    /** Hauptgerät: Kopplungsdatei eines abgebrochenen Versuchs, der sich fortsetzen lässt (für „Fortsetzen“). */
    val stored: StateFlow<PairingStore.Outgoing?> = _stored.asStateFlow()

    @Volatile
    private var session: PairingSession? = null
    private var job: Job? = null

    /** Beendet (Abbrechen gedrückt oder Seite verlassen): nicht mehr neu verbinden. */
    @Volatile
    private var stopped = false

    /** Abbrechen gedrückt: Die Kopplungsdatei kommt weg, auch wenn gerade neu verbunden wird. */
    @Volatile
    private var aborted = false

    /** Ergebnis gesehen bzw. Seite verlassen: Ein später endender Ablauf zeigt nichts mehr an. */
    @Volatile
    private var dismissed = false

    @Volatile
    private var question: CompletableDeferred<PairContent?>? = null

    /** Engine für die Kopplung gestartet (Einrichtung) – beim Verlassen wieder stoppen. */
    @Volatile
    private var startedEngine = false

    init {
        scope.launch {
            runCatching {
                // Reste von Phase 2 (Kopplungsdateien im Cache).
                File(c.app.cacheDir, "pairing").deleteRecursively()
                val stale = store.cleanup()
                // Phase 5b: Ein abgebrochener Versuch, der sich fortsetzen lässt, bekommt weiter vorab, was hier geschieht.
                restorePairingDevice()
                stale?.let { forgetPairingDevice(it) }
                val onboarded = c.settings.settings.value.onboarded
                // Ein Zweitgerät schickt nie eine Kopplungsdatei; ein eingerichtetes Gerät braucht keinen Teilstand mehr.
                if (!c.local.isPrimary) store.dropOutgoing()
                if (!c.local.isPrimary || onboarded) store.dropIncoming()
                refreshStored()
                if (!c.local.isPrimary) pruneUnavailable()
            }.onFailure { Log.w(TAG, "Aufräumen", it) }
        }
    }

    // ---------------------------------------------------------------- Nachlieferung (Phase 5b)

    /** Kopplungsdatei eines abgebrochenen Versuchs liegt noch: dessen Gerät bekommt weiter vorab, was hier geschieht. */
    private fun restorePairingDevice() {
        if (!c.local.isPrimary) return
        val out = store.outgoing()?.takeIf { it.account == c.local.accountId && !c.deviceLists.isOwnDevice(it.device) } ?: return
        c.deviceLists.pairingDevice = out.device
        Log.i(TAG, "Kopplung mit ${out.device.take(8)} lässt sich fortsetzen – es bekommt vorab, was seit dem Schnappschuss geschieht")
    }

    /**
     * Ab dem Schnappschuss (gleich danach gebaut) bekommt das neue Gerät Abgleich und Brücke vorab; die Umschläge warten
     * hier, bis es als Zweitgerät läuft. Dazu die laufenden Status – die kommen nicht mit der Kopplungsdatei.
     */
    private suspend fun beginPairingDevice(device: String) {
        c.deviceLists.pairingDevice = device
        val ids = runCatching { c.stories.shareActiveWithOwnDevice(device) }.onFailure { Log.w(TAG, "Laufende Status", it) }.getOrDefault(emptyList())
        c.outbox.announce(ids)
        // Status aus den Netzen (WhatsApp …) schickt das Gateway dem neuen Gerät nicht – die reicht das Hauptgerät nach.
        c.handOverNetStories(device)
    }

    /**
     * Kopplung mit [device] endgültig vorbei: Steht es jetzt in der Liste, gilt der normale Abgleich. Sonst (abgebrochen,
     * abgelehnt, verworfen) sind die vorab versiegelten Umschläge überflüssig – weg damit, sonst weckte und suchte dieses
     * Gerät noch zwei Wochen lang nach dem fremden Schlüssel.
     */
    private suspend fun forgetPairingDevice(device: String) {
        if (c.deviceLists.pairingDevice == device) c.deviceLists.pairingDevice = null
        if (c.deviceLists.isOwnDevice(device)) return
        val dropped = runCatching { c.db.envelopes().deleteOwnForDevice(device) }.getOrDefault(0)
        if (dropped > 0) Log.i(TAG, "$dropped vorab versiegelte Umschläge für ${device.take(8)} verworfen")
    }

    /** Antwort am neuen Gerät: verknüpfen (true) oder nicht. */
    fun answer(ok: Boolean) {
        question?.complete(if (ok) PairContent.PREVIEWS else null)
    }

    /** Antwort am Hauptgerät: hinzufügen mit [content] (was mitkommt); null = nicht hinzufügen. */
    fun answerAdd(content: PairContent?) {
        question?.complete(content)
    }

    private suspend fun ask(): PairContent? {
        val q = CompletableDeferred<PairContent?>()
        question = q
        return try {
            q.await()
        } finally {
            question = null
        }
    }

    /** Laufende Kopplung abbrechen: Die Gegenseite bekommt CANCEL, beide Seiten löschen ihren Teil. */
    fun cancel() {
        aborted = true
        stopped = true
        question?.complete(null)
        session?.cancel(keep = false)
    }

    /**
     * Ergebnis gesehen bzw. Seite verlassen: Zustand vergessen; eine noch laufende Kopplung nur unterbrechen (der Teil
     * bleibt für einen neuen Versuch). Am neuen Gerät die Engine wieder stoppen, wenn sie nur dafür lief.
     */
    fun dismiss() {
        stopped = true
        dismissed = true
        question?.complete(null)
        session?.cancel(keep = true)
        _adding.value = null
        _linking.value = null
        if (startedEngine && !c.settings.settings.value.onboarded) {
            startedEngine = false
            c.engine.stop()
        }
    }

    /** Stand eines laufenden Ablaufs zeigen – nicht mehr, wenn die Seite schon verlassen ist ([dismiss]). */
    private fun showAdd(state: AddState) {
        if (!dismissed) _adding.value = state
    }

    private fun showLink(state: LinkState) {
        if (!dismissed) _linking.value = state
    }

    override fun onPairFrame(peerKey: String, type: Int, body: ByteArray) {
        val event = when (type) {
            FrameType.PAIR -> PairProtocol.decode(body)?.let { PairEvent.Message(peerKey, it) }
            FrameType.PAIR_DATA -> PairProtocol.parseData(body)?.let { (offset, bytes) -> PairEvent.Data(peerKey, offset, bytes) }
            else -> null
        } ?: return
        // Phase 8: Übertragung des Hauptgeräts (eigene Nachrichtentypen; CANCEL, solange sie mit diesem Gerät läuft).
        if (event is PairEvent.Message && c.handover.claims(peerKey, event.message)) return
        // Konto umziehen (eigene Nachrichtentypen; alles vom Gegenüber, solange der Umzug läuft).
        if (c.move.claims(peerKey, event)) return
        // Nachladen mit einem eigenen Gerät (Phase 5a) läuft neben einer Kopplung, getrennt nach Gerät.
        fetches[peerKey]?.let {
            it.deliver(event)
            return
        }
        if (event is PairEvent.Message && event.message.t == PairProtocol.Type.FETCH) {
            serve(peerKey, event.message)
            return
        }
        session?.deliver(event)
    }

    private fun link(peer: String) = object : PairLink {
        override fun send(message: PairMessage) = c.engine.sendPairFrame(peer, FrameType.PAIR, PairProtocol.encode(message))

        override fun sendData(offset: Long, bytes: ByteArray, length: Int) =
            c.engine.sendPairFrame(peer, FrameType.PAIR_DATA, PairProtocol.dataFrame(offset, bytes, length))

        // Über einen Tunnel des Mesh-Nodes nur Texte und Vorschaubilder (Entscheidung 8).
        override val direct: Boolean get() = c.engine.transportTo(peer)?.nearby == true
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

    /** Gerät aus dem gescannten (oder gespeicherten) Code hinzufügen. */
    fun startAdd(code: PairCode) {
        if (job?.isActive == true) return
        stopped = false
        aborted = false
        dismissed = false
        _adding.value = AddState(code, null)
        // Phase 5b: Vordergrunddienst, damit die Kopplung auch im Hintergrund weiterläuft.
        c.syncWork.begin(WORK_ADD, DeviceSyncWork.Kind.ADDING)
        job = scope.launch {
            try {
                val reason = runCatching { runAdd(code) }.getOrElse {
                    Log.e(TAG, "Kopplung fehlgeschlagen", it)
                    PairProtocol.Reason.FAILED
                }
                if (reason != null) showAdd(AddState(code, null, reason))
                session = null
                refreshStored()
            } finally {
                c.syncWork.end(WORK_ADD)
            }
        }
    }

    /** Abgebrochene Kopplung mit dem gespeicherten Code fortsetzen (nach einem Neustart, ohne neuen Scan). */
    fun resumeStored() {
        val code = _stored.value?.code() ?: return
        startAdd(code)
    }

    /** Gespeicherte Kopplungsdatei verwerfen. */
    fun discardStored() {
        if (job?.isActive == true) return
        scope.launch {
            val device = store.outgoing()?.device
            store.dropOutgoing()
            device?.let { forgetPairingDevice(it) }
            refreshStored()
        }
    }

    private fun refreshStored() {
        _stored.value = if (c.local.isPrimary) store.outgoing()?.takeIf { it.account == c.local.accountId && !c.deviceLists.isOwnDevice(it.device) } else null
    }

    /**
     * null = der Ablauf lief (Ergebnis in [adding]), sonst Grund, warum er gar nicht erst begann. Reißt die Verbindung
     * während der Übertragung ab, wird bis zu [RECONNECT_MS] lang neu verbunden und fortgesetzt – ohne erneute
     * Rückfrage, die gilt für diesen Lauf.
     */
    private suspend fun runAdd(code: PairCode): Int? {
        val lists = c.deviceLists
        val local = c.local
        if (!local.isPrimary) return PairProtocol.Reason.NOT_PRIMARY
        lists.refusal(code.deviceKey, code.kind, null)?.let { return it }
        var answered: PairContent? = null
        var sent = 0L
        var total = 0L
        var lastFailureAt = -1L
        var reconnectUntil = 0L
        while (true) {
            val current = lists.own ?: return PairProtocol.Reason.FAILED
            if (!connect(code)) {
                if (answered == null) return if (stopped) PairProtocol.Reason.CANCELLED else UNREACHABLE
                if (stopped || System.currentTimeMillis() > reconnectUntil) {
                    // Abbrechen beim Wiederverbinden löscht die Datei; sonst bleibt sie für „Fortsetzen“.
                    if (aborted) store.dropOutgoing()
                    val reason = if (aborted) PairProtocol.Reason.CANCELLED else PairProtocol.Reason.DISCONNECTED
                    showAdd(AddState(code, PairingPrimary.State.Failed(reason, false), sent = sent, total = total))
                    return null
                }
                continue
            }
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

                    override suspend fun stored(): PairArchive? =
                        store.outgoing()?.takeIf { it.device == code.deviceKey && it.account == local.accountId }?.let { store.archive(it) }

                    override suspend fun estimate(): PairSizes =
                        runCatching { PairingArchive.estimate(c) }.onFailure { Log.w(TAG, "Größe nicht geschätzt", it) }.getOrDefault(PairSizes(0, 0))

                    override suspend fun confirm(name: String, kind: Int, request: PairRequest): PairContent? {
                        // Neu verbunden: Die Antwort gilt für diesen Lauf – weiter mit der Datei, die schon unterwegs war.
                        answered?.let { return request.resume?.content ?: it }
                        return ask().also { answered = it }
                    }

                    override suspend fun prepare(content: PairContent): PairArchive {
                        store.dropOutgoing()
                        val names = c.ownDeviceNotes.names() + (local.deviceId to (c.ownDeviceNotes.names()[local.deviceId] ?: deviceName()))
                        // Was danach am Hauptgerät geschieht, bekommt das neue Gerät nachgeliefert (Phase 5b): ab hier vorab
                        // versiegelt, noch vor dem Schnappschuss – lieber etwas doppelt als eine Lücke.
                        val createdAt = System.currentTimeMillis()
                        beginPairingDevice(code.deviceKey)
                        PairingArchive.export(c, code.device, store.outFile, names, content, snapshotAt = createdAt)
                        val meta = store.describeOutgoing(code, local.accountId, createdAt, content, Crypto.randomBytes(PairProtocol.SNAPSHOT_SIZE))
                        store.saveOutgoing(meta)
                        Log.i(TAG, "Kopplungsdatei ${meta.size} Byte (${content.name}) für ${code.deviceKey.take(8)}")
                        return store.archive(meta)
                    }

                    override suspend fun sign(kind: Int, proof: ByteArray) = lists.addDevice(code.deviceKey, kind, proof)

                    override fun release(archive: PairArchive, keep: Boolean) {
                        archive.close()
                        if (!keep) store.dropOutgoing()
                    }

                    override fun progress(sent: Long, total: Long) {
                        if (sent > 0 && sent / PROGRESS_LOG_STEP != (sent - 1) / PROGRESS_LOG_STEP || sent == total) Log.i(TAG, "Übertragen: $sent von $total")
                    }
                },
            )
            session = primary
            val states = scope.launch {
                primary.state.collect { step ->
                    if (step is PairingPrimary.State.Sending) {
                        sent = step.sent
                        total = step.total
                    }
                    if (step is PairingPrimary.State.Sending) c.syncWork.progress(WORK_ADD, step.sent, step.total)
                    // Neu verbunden: Anmelden und die schon beantwortete Rückfrage zeigt die Oberfläche als „verbinde neu“.
                    val again = answered != null && (step is PairingPrimary.State.Authenticating || step is PairingPrimary.State.Confirm)
                    showAdd(AddState(code, step, sent = sent, total = total, reconnecting = again))
                }
            }
            val watch = watchLink(primary) { code.deviceKey }
            val result = primary.run()
            watch.cancel()
            states.cancelAndJoin()
            session = null
            if (result is PairingPrimary.State.Failed && reconnects(result.reason) && answered != null && !stopped) {
                // Fortschritt seit dem letzten Abbruch: neue Frist zum Wiederverbinden.
                if (sent > lastFailureAt) reconnectUntil = System.currentTimeMillis() + RECONNECT_MS
                lastFailureAt = sent
                if (System.currentTimeMillis() < reconnectUntil) {
                    Log.i(TAG, "Verbindung weg bei $sent von $total – verbinde neu")
                    showAdd(AddState(code, result, sent = sent, total = total, reconnecting = true))
                    delay(RECONNECT_PAUSE_MS)
                    continue
                }
            }
            // Abgebrochen, bevor der Ablauf die Datei in der Hand hatte (etwa beim Anmelden): trotzdem weg.
            if (aborted) store.dropOutgoing()
            // Phase 5b: Ohne Datei für einen neuen Versuch ist die Kopplung vorbei – mit Erfolg oder ohne.
            if (result is PairingPrimary.State.Done || store.outgoing()?.device != code.deviceKey) forgetPairingDevice(code.deviceKey)
            showAdd(AddState(code, result, sent = sent, total = total))
            if (result is PairingPrimary.State.Done) {
                c.ownDeviceNotes.setName(code.deviceKey, result.name)
                // Zeitpunkt des Schnappschusses dauerhaft merken (OFFER.at): Was danach geschah, ist vorab versiegelt, und der
                // erste Lückenfüller mit dem neuen Gerät läuft ohne Wartezeit.
                if (result.snapshotAt > 0) c.ownDeviceNotes.setPaired(code.deviceKey, result.snapshotAt, System.currentTimeMillis())
                Log.i(TAG, "Gerät ${result.name} gekoppelt (${if (result.confirmed) "bestätigt" else "ohne Bestätigung"})")
                // Risiko R5: Ohne Backup des Hauptgeräts ließe sich die Liste nach seinem Verlust nicht mehr ändern – gleich
                // sichern, wenn automatische Backups eingerichtet sind; sonst weist die Oberfläche darauf hin.
                if (c.backups.settings.value.autoReady) {
                    Log.i(TAG, "Backup des Hauptgeräts nach dem Koppeln")
                    withContext(Dispatchers.Main) { c.backups.startAutomaticNow() }
                }
            }
            return null
        }
    }

    /** Nach diesen Gründen verbindet das Hauptgerät von selbst neu (die Gegenseite wartet mit demselben Code). */
    private fun reconnects(reason: Int) = reason == PairProtocol.Reason.DISCONNECTED || reason == PairProtocol.Reason.TIMEOUT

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
        val ok = withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
            while (!stopped && c.engine.peers.value.none { it.key == key }) delay(CONNECT_POLL_MS)
        } != null && !stopped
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

    /** Teilstand einer abgebrochenen Verknüpfung (für die Einrichtung: „unterbrochen – fortsetzen“). */
    fun linkPartial(): LinkPartial? {
        if (!c.local.isPrimary || c.settings.settings.value.onboarded) return null
        val meta = store.incoming() ?: return null
        return LinkPartial(meta.accountName, store.have(meta), meta.size)
    }

    /** Was von einer abgebrochenen Verknüpfung schon da ist: [have] von [size] Byte vom Konto [accountName]. */
    data class LinkPartial(val accountName: String, val have: Long, val size: Long)

    /** Code zeigen und auf das Hauptgerät warten. Mit Teilstand derselbe Code wie zuvor, sonst ein frisches Geheimnis. */
    fun startLink() {
        if (job?.isActive == true) return
        stopped = false
        aborted = false
        dismissed = false
        _linking.value = LinkState(null, PairingSecondary.State.Waiting)
        // Phase 5b: Vordergrunddienst – legt man dieses Gerät während der Kopplung weg, läuft die Übertragung weiter.
        c.syncWork.begin(WORK_LINK, DeviceSyncWork.Kind.LINKING)
        job = scope.launch {
            try {
                runCatching { runLink() }.onFailure {
                    Log.e(TAG, "Verknüpfen fehlgeschlagen", it)
                    showLink(LinkState(_linking.value?.code, PairingSecondary.State.Failed(PairProtocol.Reason.FAILED, false)))
                }
                session = null
            } finally {
                c.syncWork.end(WORK_LINK)
            }
        }
    }

    private suspend fun runLink() {
        val local = c.local
        if (!local.isPrimary || c.settings.settings.value.onboarded) {
            showLink(LinkState(null, PairingSecondary.State.Failed(PairProtocol.Reason.FAILED, false)))
            return
        }
        if (!c.engine.running) {
            c.engine.start()
            startedEngine = true
        }
        // Teilstand da: dasselbe Geheimnis – ein Hauptgerät mit dem alten Code verbindet sich ohne neuen Scan wieder.
        val secret = store.incoming()?.secret?.let { runCatching { it.hexToBytes() }.getOrNull() }?.takeIf { it.size == PairCode.SECRET_SIZE }
            ?: Crypto.randomBytes(PairCode.SECRET_SIZE)
        val code = PairCode(local.device.publicKey, secret, addresses(awaitPort()), deviceName(), ownKind())
        if (c.app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) Log.i(TAG, "Kopplungscode: ${code.toUri()}")
        val secondary = PairingSecondary(
            code = code,
            devicePrivateKey = local.device.privateKey,
            linkTo = { link(it) },
            appVersion = BuildConfig.VERSION_NAME,
            hooks = object : PairingSecondary.Hooks {
                override fun partial(account: String, primary: String) = store.partial(account, primary)

                override suspend fun confirm(accountName: String, account: String, offer: PairOffer) = ask() != null

                override fun checkSpace(size: Long): Int? =
                    if (c.app.dataDir.usableSpace < size * 3 + SPACE_RESERVE) PairProtocol.Reason.NO_SPACE else null

                override fun openSink(account: String, primary: String, accountName: String, offer: PairOffer): PairSink =
                    store.openSink(account, primary, accountName, offer, code.secret).also {
                        if (it.start > 0) Log.i(TAG, "Setze fort bei ${it.start} von ${offer.size}")
                    }

                // Die Datei bleibt bis zur Freigabe: Fehlt danach nur die Liste, setzt ein neuer Versuch am Ende fort.
                override suspend fun stage(account: String) = PairingArchive.stage(c, store.inFile, account)

                override suspend fun finalize(list: VerifiedDeviceList) = PairingArchive.finalize(c, list).also { if (it == null) store.dropIncoming() }

                override fun discard(keep: Boolean) {
                    PairingArchive.discard(c.app)
                    if (!keep) store.dropIncoming()
                }

                override fun progress(received: Long, total: Long) {
                    if (received > 0 && received / PROGRESS_LOG_STEP != (received - 1) / PROGRESS_LOG_STEP || received == total) {
                        Log.i(TAG, "Empfangen: $received von $total")
                    }
                }
            },
        )
        session = secondary
        // Die Seite wurde schon verlassen, bevor es den Ablauf gab ([dismiss] fand nichts zum Unterbrechen): gleich beenden –
        // sonst wartete er ohne Ende auf das Hauptgerät, und „Verknüpfen“ ginge bis zum Neustart der App nicht mehr.
        if (stopped) {
            secondary.cancel(keep = true)
            // Lief [dismiss] schon vor dem Start der Engine, läuft sie sonst weiter.
            if (startedEngine && !c.settings.settings.value.onboarded) {
                startedEngine = false
                c.engine.stop()
            }
        }
        val states = scope.launch {
            secondary.state.collect {
                if (it is PairingSecondary.State.Receiving) c.syncWork.progress(WORK_LINK, it.received, it.total)
                showLink(LinkState(code, it))
            }
        }
        val watch = watchLink(secondary) { secondary.peer }
        val result = secondary.run()
        watch.cancel()
        states.cancelAndJoin()
        showLink(LinkState(code, result))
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
        DeviceSyncService.stop(c.app)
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

    // ---------------------------------------------------------------- Nachladen (Phase 5a)

    /** Laufendes Nachladen je Gerät – anfragend ([MediaFetch]) oder liefernd ([MediaServe]). */
    private val fetches = ConcurrentHashMap<String, PairingSession>()

    /**
     * Stand des Nachladens auf dem Zweitgerät; null = noch nicht gestartet. [received]/[total] = laufende Runde,
     * [applied] = Nachrichten, die ihr Foto bzw. ihre Sprachnachricht bekommen haben, [reason] = fehlgeschlagen.
     */
    data class FetchState(val running: Boolean, val received: Long = 0, val total: Long = 0, val applied: Int = 0, val reason: Int = 0)

    private val _fetching = MutableStateFlow<FetchState?>(null)
    val fetching: StateFlow<FetchState?> = _fetching.asStateFlow()
    private var fetchJob: Job? = null

    /**
     * Vergeblich angefragt (das gefragte Gerät hat sie auch nicht): nicht mehr zählen und anfragen – dauerhaft gemerkt, mit
     * gelegentlichem erneuten Versuch (Phase 5b, [UnavailableMedia]).
     */
    private val unavailableFile = File(c.app.noBackupFilesDir, "media-unavailable.json")
    private val unavailable: UnavailableMedia by lazy { UnavailableMedia.decode(runCatching { unavailableFile.readText() }.getOrNull()) }

    private fun saveUnavailable() {
        runCatching {
            val tmp = File(unavailableFile.path + ".tmp")
            tmp.writeText(unavailable.encode())
            check(tmp.renameTo(unavailableFile))
        }.onFailure { Log.w(TAG, "„Nicht verfügbar“ nicht gespeichert", it) }
    }

    /** Was nicht mehr fehlt oder zum erneuten Versuch fällig ist, nicht mehr als „nicht verfügbar“ führen. */
    private suspend fun pruneUnavailable() {
        val missing = c.db.messages().missingFullMedia(PairingArchive.PREVIEW_SUFFIX).toSet()
        if (unavailable.prune(missing, System.currentTimeMillis())) saveUnavailable()
    }

    /** Was hier in voller Größe fehlt: Fotos nur als Vorschau, Sprachnachrichten ohne Tondatei, Original-Fotos. */
    suspend fun missingFullMedia(): Int {
        val primary = primaryKey()
        val now = System.currentTimeMillis()
        return c.db.messages().missingFullMedia(PairingArchive.PREVIEW_SUFFIX).count { primary == null || !unavailable.blocked(it, primary, now) } +
            c.db.files().incompleteImages().size
    }

    /** Hauptgerät des Kontos (auf einem Zweitgerät). */
    private fun primaryKey(): String? = c.deviceLists.ownDevices().firstOrNull { it.primary && it.key != c.local.deviceId }?.key

    /**
     * Zweitgerät: Fotos und Sprachnachrichten in voller Größe vom Hauptgerät nachladen – nur über WLAN oder Bluetooth,
     * in Runden zu [PairProtocol.FETCH_MAX]. Als Original gesendete Fotos lädt es wie jede P2P-Datei.
     */
    fun fetchFullMedia() {
        if (fetchJob?.isActive == true || c.local.isPrimary) return
        _fetching.value = FetchState(running = true)
        c.syncWork.begin(WORK_FETCH, DeviceSyncWork.Kind.MEDIA)
        fetchJob = scope.launch {
            try {
                _fetching.value = runCatching { runFetch() }.getOrElse {
                    Log.e(TAG, "Nachladen fehlgeschlagen", it)
                    FetchState(running = false, reason = PairProtocol.Reason.FAILED)
                }
            } finally {
                c.syncWork.end(WORK_FETCH)
            }
        }
    }

    /** Nachladen abbrechen (die laufende Runde; Übernommenes bleibt). */
    fun cancelFetch() {
        fetches.values.filterIsInstance<MediaFetch>().forEach { it.cancel() }
    }

    private suspend fun runFetch(): FetchState {
        // Original-Fotos (P2P-Dateien): wie jede Datei von einem verbundenen Gerät, das sie hat.
        c.db.files().incompleteImages().forEach { c.transfers.startDownload(it) }
        var applied = 0
        val file = File(c.app.cacheDir, "pairing-fetch/in.meshup")
        while (true) {
            val primary = primaryKey() ?: return FetchState(false, applied = applied, reason = PairProtocol.Reason.FAILED)
            when (c.engine.transportTo(primary)) {
                null -> return FetchState(false, applied = applied, reason = UNREACHABLE)
                TransportKind.RELAY -> return FetchState(false, applied = applied, reason = PairProtocol.Reason.RELAY_ONLY)
                else -> Unit
            }
            val now = System.currentTimeMillis()
            val ids = c.db.messages().missingFullMedia(PairingArchive.PREVIEW_SUFFIX).filter { !unavailable.blocked(it, primary, now) }.take(PairProtocol.FETCH_MAX)
            if (ids.isEmpty()) return FetchState(false, applied = applied)
            val fetch = MediaFetch(
                peer = primary,
                link = link(primary),
                ids = ids,
                hooks = object : MediaFetch.Hooks {
                    override fun openSink(offer: PairOffer) = store.oneOffSink(file)
                    override suspend fun apply() = PairingArchive.applyMedia(c, file)
                    override fun discard() {
                        file.delete()
                    }
                    override fun progress(received: Long, total: Long) {
                        _fetching.value = FetchState(true, received, total, applied)
                        c.syncWork.progress(WORK_FETCH, received, total)
                    }
                },
            )
            fetches[primary] = fetch
            val watch = watchLink(fetch) { primary }
            val result = try {
                fetch.run()
            } finally {
                watch.cancel()
                fetches.remove(primary, fetch)
            }
            when (result) {
                is MediaFetch.State.Done -> {
                    applied += result.applied
                    Log.i(TAG, "Nachgeladen: ${result.applied} von ${ids.size}")
                    // Was das Hauptgerät nicht hatte, nicht noch einmal anfragen – auch nach einem Neustart nicht (Phase 5b).
                    val still = c.db.messages().missingFullMedia(PairingArchive.PREVIEW_SUFFIX).toSet()
                    val missing = ids.filter { it in still }
                    if (missing.isNotEmpty() && unavailable.add(missing, primary, System.currentTimeMillis())) saveUnavailable()
                }
                is MediaFetch.State.Failed -> return FetchState(false, applied = applied, reason = result.reason)
                else -> return FetchState(false, applied = applied, reason = PairProtocol.Reason.FAILED)
            }
        }
    }

    /** Ein eigenes Gerät lädt Fotos und Sprachnachrichten in voller Größe nach – nur über WLAN oder Bluetooth. */
    private fun serve(peer: String, request: PairMessage) {
        val link = link(peer)
        if (!c.deviceLists.isOwnDevice(peer) || !link.direct) {
            Log.w(TAG, "Nachladen für ${peer.take(8)} abgelehnt")
            link.send(PairMessage.cancel(if (link.direct) PairProtocol.Reason.FAILED else PairProtocol.Reason.RELAY_ONLY))
            return
        }
        val file = File(c.app.cacheDir, "pairing-fetch/${peer.take(16)}.meshup")
        val serving = MediaServe(
            peer = peer,
            link = link,
            request = request,
            hooks = object : MediaServe.Hooks {
                override suspend fun prepare(ids: List<String>): PairArchive? {
                    val count = PairingArchive.exportMedia(c, peer.hexToBytes(), file, ids)
                    Log.i(TAG, "Nachladen für ${peer.take(8)}: $count von ${ids.size}")
                    return if (count == 0) null else store.oneOff(file, PairContent.FULL)
                }

                override fun release(archive: PairArchive) {
                    archive.close()
                    file.delete()
                }
            },
        )
        if (fetches.putIfAbsent(peer, serving) != null) return
        val work = WORK_SERVE + peer.take(16)
        c.syncWork.begin(work, DeviceSyncWork.Kind.MEDIA)
        scope.launch {
            val watch = watchLink(serving) { peer }
            try {
                serving.run()
            } finally {
                watch.cancel()
                fetches.remove(peer, serving)
                file.delete()
                c.syncWork.end(work)
            }
        }
    }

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

    @Volatile
    private var resetting = false

    /**
     * Alle Kontodaten dieses Geräts löschen und neu einrichten (abgemeldet, entfernt, ersetzt oder „Mit anderem Konto
     * verknüpfen“) – so gründlich wie eine Neuinstallation: Vorgemerkt wird zuerst (bricht danach etwas ab, setzt der nächste
     * Start trotzdem zurück), dann Push-Anmeldung aufheben (höchstens [RESET_PUSH_MS]) und was sonst außerhalb des
     * App-Ordners liegt ([AccountReset.releaseSystemState]), dann Neustart. [link]: danach gleich der QR-Code zum Verknüpfen.
     */
    fun resetAndRestart(link: Boolean = false) {
        if (resetting) return
        resetting = true
        AccountReset.schedule(c.app, link)
        stopForRestart()
        scope.launch {
            withTimeoutOrNull(RESET_PUSH_MS) { runCatching { c.push.retire() }.onFailure { Log.w(TAG, "Push beim Zurücksetzen", it) } }
            AccountReset.releaseSystemState(c.app)
            RestartActivity.restart(c.app)
        }
    }

    companion object {
        private const val TAG = "Pairing"

        /** Eigener Grund: das neue Gerät war über keinen Weg erreichbar. */
        const val UNREACHABLE = 50
        private const val CONNECT_TIMEOUT_MS = 60_000L
        private const val CONNECT_POLL_MS = 250L
        private const val DIAL_TIMEOUT_MS = 5_000
        private const val RELAY_RETRY_MS = 5_000L
        private const val LINK_GRACE_MS = 8_000L
        private const val LEAVE_TIMEOUT_MS = 12_000L

        /** So lange darf das Abmelden beim Push-Verteiler bzw. bei FCM vor dem Zurücksetzen dauern. */
        private const val RESET_PUSH_MS = 4_000L
        private const val SPACE_RESERVE = 64L * 1024 * 1024

        /** So lange verbindet das Hauptgerät nach einem Abbruch von selbst neu (je Fortschritt neu). */
        private const val RECONNECT_MS = 3 * 60_000L
        private const val RECONNECT_PAUSE_MS = 2_000L
        private const val PROGRESS_LOG_STEP = 4L * 1024 * 1024

        /** Aufgaben für den Vordergrunddienst (DeviceSyncWork). */
        private const val WORK_ADD = "add"
        private const val WORK_LINK = "link"
        private const val WORK_FETCH = "fetch"
        private const val WORK_SERVE = "serve:"
    }
}
