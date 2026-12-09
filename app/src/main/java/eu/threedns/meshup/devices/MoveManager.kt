package eu.threedns.meshup.devices

import android.net.Network
import android.util.Log
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.BuildConfig
import eu.threedns.meshup.backup.AccountBackup
import eu.threedns.meshup.backup.BackupException
import eu.threedns.meshup.backup.BackupFormat
import eu.threedns.meshup.backup.BackupState
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.desktop.DesktopBridge
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.link.FrameType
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Socket

/**
 * Konto umziehen ([MoveProtocol]) in der App: am alten Handy [outgoing] (Suche, Verbinden, Rückfragen, Datei, Festhalten,
 * danach zurücksetzen), am neuen [incoming] (Code und Zahl zeigen, Hotspot, Empfangen, Vorbereiten, Neustart). Die
 * Oberfläche (ui.settings.MoveOutScreen, ui.onboarding.MoveInScreen) zeigt die Schritte und beantwortet die Rückfragen.
 *
 * Kopplungs-Frames kommen über [claims] aus dem PairingManager. Dateien liegen in no_backup/move: am alten Handy die
 * Umzugsdatei (out.meshup, nur solange der Umzug läuft), am neuen der empfangene Teil (PairingStore, in.meshup).
 */
class MoveManager(private val c: AppContainer) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dir = File(c.app.noBackupFilesDir, DIR)
    private val outFile = File(dir, "out.meshup")
    private val store = PairingStore(dir, c.identityStore::encrypt, c.identityStore::decrypt)
    val hotspot = MoveHotspot(c.app)
    private val join = MoveHotspot.Join(c.app)

    init {
        // Android hat den Hotspot beendet: Schalter und Code nachziehen.
        hotspot.onStopped = { _incoming.update { s -> s?.copy(code = s.code?.copy(hotspot = null), hotspot = HotspotState.Off) } }
        // Ein Umzug übersteht keinen Neustart der App: Reste weg (am alten Handy war das Annehmen nur im Speicher gesperrt).
        scope.launch {
            runCatching {
                outFile.delete()
                File(dir, "out.meshup.tmp").delete()
                if (c.settings.settings.value.onboarded) store.dropIncoming()
            }
        }
    }

    // ---------------------------------------------------------------- Altes Handy

    /** Ein neues Handy in der Nähe, das auf einen Umzug wartet (Weg per Zahl). */
    data class Nearby(val key: String, val name: String, val kind: Int, val transport: TransportKind?)

    /**
     * Stand am alten Handy. [step] = laufender Ablauf (null: sucht bzw. verbindet); [found] = gefundene neue Handys
     * (Suche per Zahl); [reason] = Fehler, bevor es losging bzw. endgültiger Abbruch; [unsure] = alles übertragen, aber nicht
     * bestätigt – der Nutzer entscheidet; [joining] = verbindet mit dem Hotspot des neuen Handys.
     */
    data class OutState(
        val target: String = "",
        val step: MoveSender.State? = null,
        val searching: Boolean = false,
        val found: List<Nearby> = emptyList(),
        val reason: Int = 0,
        val reconnecting: Boolean = false,
        val sent: Long = 0,
        val total: Long = 0,
        val joining: Boolean = false,
        val unsure: Boolean = false,
        val transport: TransportKind? = null,
    )

    private val _outgoing = MutableStateFlow<OutState?>(null)
    val outgoing: StateFlow<OutState?> = _outgoing.asStateFlow()

    private class Target(val key: String, val name: String, val code: MoveCode?)

    @Volatile
    private var sender: MoveSender? = null

    @Volatile
    private var target: Target? = null
    private var outJob: Job? = null
    private var searchJob: Job? = null

    @Volatile
    private var stopped = false

    @Volatile
    private var numberQuestion: CompletableDeferred<String?>? = null

    @Volatile
    private var numberAttempt = 0

    /** Alles ist drüben: Ab jetzt entscheidet nur noch die Antwort des neuen Handys (oder die Frage „Umzug fertig?“). */
    @Volatile
    private var allSent = false

    @Volatile
    private var confirmQuestion: CompletableDeferred<MoveOptions?>? = null

    @Volatile
    private var unsureQuestion: CompletableDeferred<Boolean>? = null

    /** Festgehalten: Dieses Handy hat sein Konto abgegeben und wird zurückgesetzt. */
    @Volatile
    var committed = false
        private set

    /**
     * Warum dieses Handy gerade nicht umziehen kann; null = es kann. Nur das Hauptgerät hat den Kontoschlüssel; läuft eine
     * Kopplung, eine Übertragung des Hauptgeräts oder ein Backup, erst das abwarten (wie beim Zurücksetzen, [Relink.busy]).
     */
    fun refusal(): Int? {
        val h = c.handover
        val pending = h.pending.value
        val busy = Relink.busy(
            transfer = h.transfer.value != null,
            offer = h.offer.value != null,
            pendingOutgoing = pending.outgoing != null,
            pendingIncoming = pending.incoming != null,
            restartPending = h.restartPending.value,
            adding = c.pairing.adding.value != null,
            linking = c.pairing.linking.value != null,
        )
        return when {
            !c.local.isPrimary || h.replaced.value -> PairProtocol.Reason.NOT_PRIMARY
            busy -> BUSY_HERE
            c.backups.state.value is BackupState.Running -> BACKUP_RUNNING
            else -> null
        }
    }

    /** Weg per Zahl: neue Handys in der Nähe suchen, die auf einen Umzug warten. */
    fun search() {
        if (outJob?.isActive == true) return
        stopped = false
        _outgoing.value = OutState(searching = true)
        searchJob?.cancel()
        searchJob = scope.launch {
            if (!c.engine.running) c.engine.start()
            val probe = MoveProtocol.Type.PROBE
            while (isActive) {
                val peers = c.engine.peers.value.filter { it.transport.nearby }
                peers.forEach { p -> c.engine.sendPairFrame(p.key, FrameType.PAIR, PairProtocol.encode(PairMessage(probe))) }
                // Wer nicht mehr verbunden ist, fällt aus der Liste.
                val keys = peers.map { it.key }.toSet()
                _outgoing.update { s -> if (s != null && s.searching) s.copy(found = s.found.filter { n -> n.key in keys }) else s }
                delay(PROBE_INTERVAL_MS)
            }
        }
    }

    private fun onHere(peer: String, m: PairMessage) {
        val name = PairCode.clean(m.name.orEmpty()).ifBlank { return }
        val transport = c.engine.transportTo(peer)
        _outgoing.update { s ->
            if (s == null || !s.searching) return@update s
            s.copy(found = (s.found.filterNot { it.key == peer } + Nearby(peer, name, m.kind, transport)).sortedBy { it.name.lowercase() })
        }
    }

    /** QR-Code des neuen Handys gescannt. */
    fun startCode(code: MoveCode) = start(Target(code.deviceKey, code.name, code), MoveSender.Auth.Code(code.secret))

    /** Weg per Zahl: dieses neue Handy aus der Suche. */
    fun startNumber(n: Nearby) = start(Target(n.key, n.name, null), MoveSender.Auth.Number)

    private fun start(t: Target, auth: MoveSender.Auth) {
        if (outJob?.isActive == true) return
        searchJob?.cancel()
        stopped = false
        committed = false
        allSent = false
        target = t
        _outgoing.value = OutState(target = t.name)
        c.syncWork.begin(WORK_OUT, DeviceSyncWork.Kind.MOVING)
        outJob = scope.launch {
            try {
                runCatching { runOut(t, auth) }.onFailure {
                    Log.e(TAG, "Umzug fehlgeschlagen", it)
                    showOut { s -> s.copy(step = MoveSender.State.Failed(PairProtocol.Reason.FAILED, false), reconnecting = false) }
                }
            } finally {
                sender = null
                c.syncWork.end(WORK_OUT)
            }
            if (committed) {
                // Gleich offline: Das neue Handy meldet sich mit demselben Schlüssel am Node, beim Gateway und bei Kontakten –
                // der Node lässt die neueste Verbindung gewinnen, beide sollen sich nicht gegenseitig verdrängen. DONE ist da
                // schon hinaus (fehlt es, übernimmt das neue Handy nach seiner Wartezeit trotzdem).
                delay(OFFLINE_AFTER_MS)
                runCatching { c.engine.stop() }.onFailure { Log.w(TAG, "Engine nach dem Umzug", it) }
                // Auch ohne offene Seite (App im Hintergrund) bald zurücksetzen – die Seite zeigt es vorher kurz.
                delay(AUTO_RESET_MS - OFFLINE_AFTER_MS)
                finishAndReset()
            }
        }
    }

    /** Zahl vom neuen Handy eingetippt. */
    fun enterNumber(attempt: Int, text: String) {
        // Nur für den gezeigten Versuch – ein Doppeltipp verbraucht keinen zweiten.
        if (attempt == numberAttempt) numberQuestion?.complete(text)
    }

    /** „Konto umziehen?“ beantwortet: mit [options] umziehen, null = nicht. */
    fun answer(options: MoveOptions?) {
        confirmQuestion?.complete(options)
    }

    /** Alles übertragen, aber unbestätigt: läuft das Konto auf dem neuen Handy ([moved])? */
    fun resolveUnsure(moved: Boolean) {
        unsureQuestion?.complete(moved)
    }

    /** Laufenden Umzug am alten Handy abbrechen (beide Seiten löschen ihren Teil). */
    fun cancelOut() {
        // Ist alles übertragen, kann das neue Handy schon vorbereitet haben und startet dann mit dem Konto – hier einfach
        // weiterzumachen ergäbe zwei Handys mit demselben Schlüssel.
        if (allSent && outJob?.isActive == true) return
        stopped = true
        numberQuestion?.complete(null)
        confirmQuestion?.complete(null)
        sender?.cancel(keep = false)
        searchJob?.cancel()
    }

    /** Seite verlassen bzw. Ergebnis gesehen. Ein laufender Umzug bricht dabei ab – außer er ist schon festgehalten. */
    fun dismissOut() {
        if (committed || (allSent && outJob?.isActive == true)) return
        cancelOut()
        _outgoing.value = null
    }

    /** Umgezogen: Kontodaten dieses Handys löschen und neu starten (Einrichtung wie nach einer Neuinstallation). */
    fun finishAndReset() {
        if (!committed) return
        c.pairing.resetAndRestart()
    }

    private fun showOut(f: (OutState) -> OutState) {
        _outgoing.update { s -> s?.let(f) }
    }

    private suspend fun runOut(t: Target, firstAuth: MoveSender.Auth) {
        refusal()?.let {
            showOut { s -> s.copy(reason = it) }
            return
        }
        var auth = firstAuth
        var resume: MoveSender.Resume? = null
        var reconnectUntil = 0L
        var held = false
        var sent = 0L
        var total = 0L
        // Die gebaute Datei – bleibt über Unterbrechungen hinweg dieselbe (dieses Handy nimmt seither nichts mehr an).
        var archive: PairArchive? = null
        try {
            while (true) {
                if (!connect(t)) {
                    if (stopped) {
                        showOut { s -> s.copy(step = MoveSender.State.Failed(PairProtocol.Reason.CANCELLED, false), reconnecting = false) }
                        return
                    }
                    if (resume == null && auth != MoveSender.Auth.Known) {
                        showOut { s -> s.copy(reason = UNREACHABLE, joining = false) }
                        return
                    }
                    if (System.currentTimeMillis() < reconnectUntil) continue
                    if (allSent) {
                        if (decideUnsure()) commitAfterUnsure() else showOut { s -> s.copy(step = MoveSender.State.Failed(PairProtocol.Reason.DISCONNECTED, false), unsure = false, reconnecting = false) }
                        return
                    }
                    showOut { s -> s.copy(step = MoveSender.State.Failed(PairProtocol.Reason.DISCONNECTED, false), reconnecting = false) }
                    return
                }
                showOut { s -> s.copy(reconnecting = false, joining = false, transport = c.engine.transportTo(t.key)) }
                val s = MoveSender(
                    device = t.key.hexToBytes(),
                    account = c.local.accountKey,
                    auth = auth,
                    link = link(t.key),
                    accountName = c.settings.profile.value.name,
                    ownName = c.pairing.deviceName(),
                    deviceName = t.name,
                    hooks = senderHooks(t) { held = true },
                    resume = resume,
                    appVersion = BuildConfig.VERSION_NAME,
                    timeouts = TIMEOUTS,
                )
                sender = s
                if (stopped) s.cancel(keep = false)
                val states = scope.launch {
                    s.state.collect { st ->
                        if (st is MoveSender.State.Sending) {
                            sent = st.sent
                            total = st.total
                            c.syncWork.progress(WORK_OUT, st.sent, st.total)
                        }
                        if (st is MoveSender.State.Finishing) allSent = true
                        showOut { o -> o.copy(step = st, target = s.name, transport = c.engine.transportTo(t.key) ?: o.transport) }
                    }
                }
                val watch = watchLink(s, t.key)
                val result = try {
                    s.run()
                } finally {
                    watch.cancel()
                    states.cancelAndJoin()
                    sender = null
                    archive = s.archive
                }
                if (result is MoveSender.State.Done) {
                    showOut { o -> o.copy(step = result, reconnecting = false) }
                    return
                }
                val failed = result as MoveSender.State.Failed
                if (s.verified) auth = MoveSender.Auth.Known
                s.options?.let { resume = MoveSender.Resume(it, s.archive) }
                if (!stopped && auth == MoveSender.Auth.Known && resumable(failed.reason)) {
                    // Neu verbinden und fortsetzen – volle Zeit nur, wenn das neue Handy in diesem Anlauf geantwortet hat
                    // (sonst liefe es endlos weiter, wenn es dieses Handy nicht mehr kennt).
                    val now = System.currentTimeMillis()
                    if (s.verified) reconnectUntil = now + RECONNECT_MS
                    if (now < reconnectUntil) {
                        showOut { o -> o.copy(step = null, reconnecting = true, sent = sent, total = total) }
                        delay(RECONNECT_PAUSE_MS)
                        continue
                    }
                }
                if ((failed.unsure || (allSent && resumable(failed.reason))) && !stopped) {
                    if (decideUnsure()) commitAfterUnsure() else showOut { o -> o.copy(step = failed.copy(unsure = false), unsure = false) }
                    return
                }
                showOut { o -> o.copy(step = failed, reconnecting = false) }
                return
            }
        } finally {
            join.release()
            archive?.let { runCatching { it.close() } }
            if (!committed) {
                outFile.delete()
                if (held) release()
            }
        }
    }

    /** Alles übertragen, aber keine Bestätigung: den Nutzer fragen, ob das Konto auf dem neuen Handy läuft. */
    private suspend fun decideUnsure(): Boolean {
        val q = CompletableDeferred<Boolean>()
        unsureQuestion = q
        showOut { s -> s.copy(unsure = true, reconnecting = false) }
        return try {
            q.await()
        } finally {
            unsureQuestion = null
        }
    }

    private fun commitAfterUnsure() {
        if (!commit()) {
            showOut { s -> s.copy(step = MoveSender.State.Failed(PairProtocol.Reason.FAILED, false), unsure = false) }
            return
        }
        showOut { s -> s.copy(step = MoveSender.State.Done(s.target), unsure = false) }
    }

    /** Festhalten: Beim nächsten Start werden die Kontodaten gelöscht (vorgemerkt, übersteht ein Beenden der App). */
    private fun commit(): Boolean = runCatching {
        AccountReset.schedule(c.app)
        committed = true
        Log.i(TAG, "Konto ist umgezogen – dieses Handy wird zurückgesetzt")
        true
    }.onFailure { Log.e(TAG, "Umzug nicht festgehalten", it) }.getOrDefault(false)

    /** Gescheitert oder abgebrochen: wieder Nachrichten annehmen und mit allen neu abgleichen (was liegen blieb, kommt jetzt). */
    private fun release() {
        if (!c.engine.holding) return
        c.engine.holding = false
        c.desktop.pause(false)
        Log.i(TAG, "Umzug vorbei – Nachrichten wieder annehmen")
        if (c.engine.running) {
            c.engine.stop()
            c.engine.start()
        }
    }

    private fun senderHooks(t: Target, onHold: () -> Unit) = object : MoveSender.Hooks {
        override suspend fun number(attempt: Int): String? {
            val q = CompletableDeferred<String?>()
            numberQuestion = q
            numberAttempt = attempt
            if (stopped) return null
            return try {
                q.await()
            } finally {
                numberQuestion = null
            }
        }

        override suspend fun estimate(): MoveSizes = withContext(Dispatchers.IO) {
            val full = AccountBackup.estimate(c)
            MoveSizes(full.total, full.videos, AccountBackup.estimateSize(c.app, includeMedia = false))
        }

        override suspend fun confirm(name: String, kind: Int, sizes: MoveSizes): MoveOptions? {
            val q = CompletableDeferred<MoveOptions?>()
            confirmQuestion = q
            // Abbruch, während noch geschätzt wurde: nicht auf eine Antwort warten, die keiner mehr geben kann.
            if (stopped) return null
            return try {
                q.await()
            } finally {
                confirmQuestion = null
            }
        }

        override fun hold() {
            c.engine.holding = true
            // Auch verknüpfte Computer: Was sie jetzt schrieben, stünde nicht mehr in der Umzugsdatei.
            c.desktop.pause(true)
            onHold()
            Log.i(TAG, "Umzug bestätigt – keine Nachrichten mehr annehmen")
        }

        override suspend fun prepare(options: MoveOptions, progress: (Float) -> Unit): PairArchive = withContext(Dispatchers.IO) {
            dir.mkdirs()
            val estimate = AccountBackup.estimate(c)
            val needed = when {
                !options.media -> AccountBackup.estimateSize(c.app, includeMedia = false)
                options.videos -> estimate.total
                else -> estimate.withoutVideos
            }
            if (c.app.noBackupFilesDir.usableSpace < needed + SPACE_RESERVE) throw PairFailure(PairProtocol.Reason.NO_SPACE)
            val tmp = File(dir, "out.meshup.tmp")
            try {
                FileOutputStream(tmp).use { out ->
                    AccountBackup.export(
                        c,
                        out,
                        BackupFormat.recipientForKey(t.key.hexToBytes()),
                        AccountBackup.Options(media = options.media, videos = options.videos),
                    ) { progress(it * EXPORT_SHARE) }
                }
                check(tmp.renameTo(outFile)) { "Umzugsdatei nicht abgelegt" }
            } catch (e: BackupException) {
                tmp.delete()
                throw PairFailure(if (e.reason == BackupException.Reason.NO_SPACE) PairProtocol.Reason.NO_SPACE else PairProtocol.Reason.FAILED)
            } catch (e: java.io.IOException) {
                tmp.delete()
                Log.e(TAG, "Umzugsdatei", e)
                throw PairFailure(PairProtocol.Reason.FAILED)
            }
            progress(EXPORT_SHARE)
            // Prüfsummen je Block (liest die Datei einmal).
            store.oneOff(outFile, PairContent.FULL).also { progress(1f) }
        }

        override fun commit(): Boolean = this@MoveManager.commit()

        override fun progress(sent: Long, total: Long) = Unit
    }

    /**
     * Zum neuen Handy verbinden: alle WLAN-Adressen aus dem Code gleichzeitig; Bluetooth und mDNS finden es von selbst. Hat es
     * einen Hotspot geöffnet und ist nach kurzer Zeit noch nicht erreicht, mit diesem verbinden (Android fragt einmal nach).
     * Nie über den Mesh-Node.
     */
    private suspend fun connect(t: Target): Boolean {
        val key = t.key
        if (c.engine.hasLinkToKey(key)) return true
        if (!c.engine.running) c.engine.start()
        val code = t.code
        val attempts = scope.launch {
            code?.addresses?.forEach { address -> launch { dial(address, join.network) } }
            val h = code?.hotspot ?: return@launch
            if (join.network != null) return@launch
            delay(HOTSPOT_AFTER_MS)
            if (c.engine.hasLinkToKey(key)) return@launch
            showOut { s -> s.copy(joining = true) }
            join.request(
                h,
                onNetwork = { network -> code.addresses.forEach { address -> scope.launch { dial(address, network) } } },
                onUnavailable = { showOut { s -> s.copy(joining = false) } },
            )
        }
        val ok = withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
            while (!stopped && !c.engine.hasLinkToKey(key)) delay(CONNECT_POLL_MS)
        } != null && !stopped
        attempts.cancel()
        return ok
    }

    private suspend fun dial(address: String, network: Network?) = withContext(Dispatchers.IO) {
        val target = DesktopBridge.parseAddress(address) ?: return@withContext
        // Nur ins lokale Netz (WLAN, Hotspot): Ein Code aus einem Link darf das Konto nie an einen Rechner im Internet lenken.
        if (!isLocal(target.address)) {
            Log.w(TAG, "Adresse im Umzugscode ist nicht lokal – übergangen")
            return@withContext
        }
        // Ist der Hotspot des neuen Handys verbunden: über dieses Netz wählen (es ist nicht das Standardnetz).
        val socket = network?.socketFactory?.createSocket() ?: Socket()
        try {
            socket.connect(target, DIAL_TIMEOUT_MS)
            socket.tcpNoDelay = true
            socket.keepAlive = true
            c.engine.connectStream(SocketStream(socket), TransportKind.LAN)
        } catch (e: Exception) {
            Log.d(TAG, "Neues Handy unter $address nicht erreichbar: ${e.message}")
            runCatching { socket.close() }
        }
    }

    // ---------------------------------------------------------------- Neues Handy

    sealed interface HotspotState {
        data object Off : HotspotState
        data object Opening : HotspotState
        data class On(val ssid: String) : HotspotState
        data class Failed(val problem: MoveHotspot.Problem) : HotspotState
    }

    /** Stand am neuen Handy; [code] fehlt, solange die Engine startet. */
    data class InState(val code: MoveCode?, val step: MoveReceiver.State, val hotspot: HotspotState = HotspotState.Off)

    private val _incoming = MutableStateFlow<InState?>(null)
    val incoming: StateFlow<InState?> = _incoming.asStateFlow()

    @Volatile
    private var receiver: MoveReceiver? = null
    private var inJob: Job? = null

    @Volatile
    private var acceptQuestion: CompletableDeferred<Boolean>? = null

    @Volatile
    private var inStopped = false

    @Volatile
    private var startedEngine = false
    private var hotspotJob: Job? = null

    /** Darf dieses Handy ein Konto übernehmen? Nur frisch installiert (noch nicht eingerichtet, eigenes Konto ohne Daten). */
    fun canReceive(): Boolean = c.local.isPrimary && !c.settings.settings.value.onboarded

    /** Code zeigen und auf das alte Handy warten. */
    fun startReceive() {
        if (inJob?.isActive == true) return
        inStopped = false
        _incoming.value = InState(null, MoveReceiver.State.Waiting)
        c.syncWork.begin(WORK_IN, DeviceSyncWork.Kind.MOVING)
        inJob = scope.launch {
            try {
                runCatching { runIn() }.onFailure {
                    Log.e(TAG, "Übernehmen fehlgeschlagen", it)
                    _incoming.update { s -> InState(s?.code, MoveReceiver.State.Failed(PairProtocol.Reason.FAILED, false), s?.hotspot ?: HotspotState.Off) }
                }
            } finally {
                receiver = null
                c.syncWork.end(WORK_IN)
            }
        }
    }

    private suspend fun runIn() {
        if (!canReceive()) {
            _incoming.value = InState(null, MoveReceiver.State.Failed(PairProtocol.Reason.FAILED, false))
            return
        }
        if (!c.engine.running) {
            c.engine.start()
            startedEngine = true
        }
        val local = c.local
        val port = awaitPort()
        val code = MoveCode(local.device.publicKey, Crypto.randomBytes(PairCode.SECRET_SIZE), addresses(port), c.pairing.deviceName(), ownKind())
        if (BuildConfig.DEBUG) Log.i(TAG, "Umzugscode: ${code.toUri()}")
        val r = MoveReceiver(code, linkTo = { link(it) }, hooks = receiverHooks(code), appVersion = BuildConfig.VERSION_NAME, timeouts = RECEIVE_TIMEOUTS)
        receiver = r
        _incoming.update { s -> InState(code, MoveReceiver.State.Waiting, s?.hotspot ?: HotspotState.Off) }
        if (inStopped) r.cancel(keep = false)
        val states = scope.launch {
            r.state.collect { st ->
                if (st is MoveReceiver.State.Receiving) c.syncWork.progress(WORK_IN, st.received, st.total)
                _incoming.update { s -> s?.copy(step = st) }
            }
        }
        val watch = scope.launch {
            c.engine.peers.collectLatest { peers ->
                val key = r.peer ?: return@collectLatest
                if (peers.none { it.key == key }) {
                    delay(LINK_GRACE_MS)
                    r.deliver(PairEvent.Down(key))
                }
            }
        }
        val result = r.run()
        watch.cancel()
        states.cancelAndJoin()
        _incoming.update { s -> s?.copy(step = result) }
        if (result !is MoveReceiver.State.Done) {
            hotspot.close()
            return
        }
        // Übernommen: auch ohne offene Seite neu starten (die Seite tut es etwas früher selbst).
        delay(RESTART_AFTER_MS)
        restartIn()
    }

    private fun receiverHooks(code: MoveCode) = object : MoveReceiver.Hooks {
        override fun partial(account: String) = store.partial(account, account)

        override suspend fun confirm(accountName: String, from: String, offer: PairOffer, options: MoveOptions): Boolean {
            val q = CompletableDeferred<Boolean>()
            acceptQuestion = q
            return try {
                q.await()
            } finally {
                acceptQuestion = null
            }
        }

        // Empfangene Datei und ausgepackt noch einmal – bis der Tausch beim Neustart erledigt ist.
        override fun checkSpace(size: Long): Int? =
            if (c.app.dataDir.usableSpace < size * 2 + SPACE_RESERVE) PairProtocol.Reason.NO_SPACE else null

        override fun openSink(account: String, accountName: String, offer: PairOffer): PairSink =
            store.openSink(account, account, accountName, offer, code.secret)

        override suspend fun stage(account: String): Int? = withContext(Dispatchers.IO) {
            try {
                val manifest = FileInputStream(store.inFile).use { input ->
                    AccountBackup.stageImport(c, input, decrypt = { it.decryptWith(c.local.device.privateKey) }) { }
                }
                if (manifest.publicKey != account) {
                    AccountBackup.restoreDir(c.app).deleteRecursively()
                    return@withContext MoveProtocol.OTHER_ACCOUNT
                }
                // Nach dem Neustart „Konto umgezogen“ statt „Wiederhergestellt“ (sonst dieselbe neue Geräteliste, R8).
                File(AccountBackup.restoreDir(c.app), HandoverStore.REISSUE_FILE)
                    .writeText(MOVE_JSON.encodeToString(HandoverStore.Reissue.serializer(), HandoverStore.Reissue(moved = true)))
                // Ausgepackt liegt alles im Bereitstellungsordner – die Datei braucht es nicht mehr.
                store.dropIncoming()
                null
            } catch (e: BackupException) {
                Log.w(TAG, "Vorbereiten fehlgeschlagen: ${e.reason}", e)
                AccountBackup.restoreDir(c.app).deleteRecursively()
                when (e.reason) {
                    BackupException.Reason.NEWER_VERSION, BackupException.Reason.NEWER_DATABASE -> PairProtocol.Reason.NEWER_VERSION
                    BackupException.Reason.NO_SPACE -> PairProtocol.Reason.NO_SPACE
                    else -> PairProtocol.Reason.FAILED
                }
            } catch (e: java.io.IOException) {
                Log.e(TAG, "Vorbereiten fehlgeschlagen", e)
                // Sonst übernähme der nächste Start ein Konto, das dem alten Handy als gescheitert gemeldet ist.
                AccountBackup.restoreDir(c.app).deleteRecursively()
                PairProtocol.Reason.FAILED
            }
        }

        override fun unstage() {
            AccountBackup.restoreDir(c.app).deleteRecursively()
            store.dropIncoming()
        }

        override fun discard(keep: Boolean) {
            if (!keep) store.dropIncoming()
        }
    }

    /** Antwort am neuen Handy: Konto übernehmen (true) oder nicht. */
    fun accept(ok: Boolean) {
        acceptQuestion?.complete(ok)
    }

    /** Am neuen Handy abbrechen (nur bis es vorbereitet hat). */
    fun cancelIn() {
        inStopped = true
        acceptQuestion?.complete(false)
        receiver?.cancel(keep = false)
    }

    /** Seite verlassen: abbrechen, Hotspot schließen, Engine wieder stoppen, wenn sie nur dafür lief. */
    fun dismissIn() {
        if (_incoming.value?.step.let { it is MoveReceiver.State.Done || it is MoveReceiver.State.Finishing }) return
        cancelIn()
        hotspotJob?.cancel()
        hotspot.close()
        _incoming.value = null
        if (startedEngine && !c.settings.settings.value.onboarded) {
            startedEngine = false
            c.engine.stop()
        }
    }

    /** Übernommen: neu starten – der Start tauscht die Daten aus (backup.AccountBackup.applyPending). */
    fun restartIn() {
        hotspot.close()
        c.pairing.restart()
    }

    /** Hotspot für den Umzug öffnen; der Code nennt dann Name, Passwort und die Adresse darin. */
    fun openHotspot() {
        if (_incoming.value == null) return
        _incoming.update { s -> s?.copy(hotspot = HotspotState.Opening) }
        hotspotJob?.cancel()
        hotspotJob = scope.launch {
            when (val result = hotspot.open()) {
                is MoveHotspot.Result.Open -> {
                    // Die Adresse im Hotspot gibt es erst, wenn er läuft.
                    delay(HOTSPOT_ADDRESS_MS)
                    val port = awaitPort()
                    _incoming.update { s ->
                        s?.copy(code = s.code?.copy(addresses = addresses(port), hotspot = result.hotspot), hotspot = HotspotState.On(result.hotspot.ssid))
                    }
                }
                is MoveHotspot.Result.Failed -> _incoming.update { s -> s?.copy(hotspot = HotspotState.Failed(result.problem)) }
            }
            // Seite inzwischen verlassen: nicht offen lassen.
            if (_incoming.value == null) hotspot.close()
        }
    }

    fun closeHotspot() {
        hotspotJob?.cancel()
        hotspot.close()
        _incoming.update { s -> s?.copy(code = s.code?.copy(hotspot = null), hotspot = HotspotState.Off) }
    }

    // ---------------------------------------------------------------- Verbindung

    /**
     * Kopplungs-Frames für den Umzug (aus PairingManager.onPairFrame). PROBE beantwortet ein wartendes neues Handy sofort;
     * HERE sammelt die Suche; sonst bekommt der laufende Ablauf, was zu ihm gehört. true = erledigt.
     */
    fun claims(peer: String, event: PairEvent): Boolean {
        val message = (event as? PairEvent.Message)?.message
        when (message?.t) {
            MoveProtocol.Type.PROBE -> {
                answerProbe(peer)
                return true
            }
            MoveProtocol.Type.HERE -> {
                onHere(peer, message)
                return true
            }
        }
        receiver?.let { r ->
            if ((message != null && MoveProtocol.Type.isMove(message.t)) || peer == r.peer) {
                r.deliver(event)
                return true
            }
        }
        sender?.let { s ->
            if (peer == target?.key) {
                s.deliver(event)
                return true
            }
        }
        return message != null && MoveProtocol.Type.isMove(message.t)
    }

    /** Ein altes Handy sucht: melden, solange hier auf einen Umzug gewartet wird. */
    private fun answerProbe(peer: String) {
        val state = _incoming.value ?: return
        val code = state.code ?: return
        if (state.step !is MoveReceiver.State.Waiting && state.step !is MoveReceiver.State.Interrupted) return
        c.engine.sendPairFrame(peer, FrameType.PAIR, PairProtocol.encode(PairMessage(MoveProtocol.Type.HERE, name = code.name, kind = code.kind)))
    }

    private fun link(peer: String) = object : PairLink {
        override fun send(message: PairMessage) = c.engine.sendPairFrame(peer, FrameType.PAIR, PairProtocol.encode(message))

        override fun sendData(offset: Long, bytes: ByteArray, length: Int) =
            c.engine.sendPairFrame(peer, FrameType.PAIR_DATA, PairProtocol.dataFrame(offset, bytes, length))

        override val direct: Boolean get() = c.engine.transportTo(peer)?.nearby == true
    }

    private fun watchLink(s: PairingSession, peer: String) = scope.launch {
        c.engine.peers.collectLatest { peers ->
            if (peers.none { it.key == peer }) {
                delay(LINK_GRACE_MS)
                s.deliver(PairEvent.Down(peer))
            }
        }
    }

    private suspend fun awaitPort(): Int {
        repeat(50) {
            val port = c.tcp.port
            if (port > 0) return port
            delay(100)
        }
        return 0
    }

    /** IPv4-Adressen dieses Handys in lokalen Netzen (auch im eigenen Hotspot) mit [port]. */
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

    private fun ownKind(): Int =
        if (c.app.resources.configuration.smallestScreenWidthDp >= 600) eu.threedns.meshup.mesh.protocol.DeviceKind.TABLET
        else eu.threedns.meshup.mesh.protocol.DeviceKind.PHONE

    private fun isLocal(a: java.net.InetAddress?): Boolean {
        if (a == null || a.isLoopbackAddress || a.isAnyLocalAddress || a.isMulticastAddress) return false
        if (a.isSiteLocalAddress || a.isLinkLocalAddress) return true
        // IPv6 nur für dieses Netz (fc00::/7).
        return a is java.net.Inet6Address && (a.address[0].toInt() and 0xfe) == 0xfc
    }

    private fun resumable(reason: Int) =
        reason == PairProtocol.Reason.DISCONNECTED || reason == PairProtocol.Reason.TIMEOUT || reason == PairProtocol.Reason.RELAY_ONLY

    companion object {
        private const val TAG = "Move"
        private val MOVE_JSON = kotlinx.serialization.json.Json { encodeDefaults = true }
        const val DIR = "move"

        /** Eigene Gründe: das neue Handy war über keinen Weg erreichbar bzw. hier läuft schon etwas. */
        const val UNREACHABLE = PairingManager.UNREACHABLE
        const val BUSY_HERE = 51
        const val BACKUP_RUNNING = 52

        private const val PROBE_INTERVAL_MS = 2_000L
        private const val CONNECT_TIMEOUT_MS = 45_000L
        private const val CONNECT_POLL_MS = 250L
        private const val DIAL_TIMEOUT_MS = 5_000
        private const val HOTSPOT_AFTER_MS = 4_000L
        private const val HOTSPOT_ADDRESS_MS = 1_500L
        private const val LINK_GRACE_MS = 8_000L
        private const val RECONNECT_MS = 3 * 60_000L
        private const val RECONNECT_PAUSE_MS = 2_000L
        private const val SPACE_RESERVE = 64L * 1024 * 1024
        private const val AUTO_RESET_MS = 10_000L
        private const val RESTART_AFTER_MS = 4_000L
        private const val OFFLINE_AFTER_MS = 1_500L

        /** Anteil der Kontodatei am Fortschritt „wird vorbereitet“; der Rest sind die Prüfsummen. */
        private const val EXPORT_SHARE = 0.9f

        private const val WORK_OUT = "move:out"
        private const val WORK_IN = "move:in"

        /** Altes Handy: Rückfrage am neuen bis 10 min, Vorbereiten dort bis 20 min (große Datenbank, viele Medien). */
        private val TIMEOUTS = PairTimeouts(info = 30_000, confirm = 10 * 60_000, stage = 20 * 60_000, finish = 60_000)

        /** Neues Handy: Rückfrage und Bau der Datei am alten (mit allen Medien) dürfen dauern. */
        private val RECEIVE_TIMEOUTS = PairTimeouts(info = 30_000, confirm = 45 * 60_000, finish = 60_000)
    }
}
