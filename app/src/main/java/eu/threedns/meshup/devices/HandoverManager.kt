package eu.threedns.meshup.devices

import android.content.Context
import android.util.Log
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.backup.AccountBackup
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.IdentityStore
import eu.threedns.meshup.data.db.PushEndpointEntity
import eu.threedns.meshup.mesh.MeshService
import eu.threedns.meshup.mesh.link.FrameType
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream

/**
 * Hauptgerät übertragen, übernehmen und ersetzt werden in der App (Mehrgeräte Phase 8) – verbindet die Abläufe aus
 * [HandoverPrimary]/[HandoverTarget] mit Engine, Gerätelisten, Ablage ([HandoverStore]) und Oberfläche. Die Regeln stehen
 * in [Handover].
 *
 * - **Übertragen** ([startTransfer], am Hauptgerät, nach Rückfrage und Fingerabdruck/PIN in der Oberfläche): nur über
 *   WLAN oder Bluetooth. Abgeschlossen startet das bisherige Hauptgerät als Zweitgerät mit frischem Schlüssel neu, das
 *   Zielgerät mit A als Hauptgerät. Ein Abbruch nach dem Senden des Kontoschlüssels klärt sich beim nächsten Verbinden
 *   ([onMessage], [onPeers]) oder an der neuen Liste ([guard]).
 * - **Übernehmen** ([prepareTakeover] aus einem Backup des Hauptgeräts, [forceTakeover] aus einer unbestätigten
 *   Übertragung): Zweitgerät wird nach dem Neustart Hauptgerät und signiert eine Liste mit höherer Version.
 * - **Ersetzt** ([guard]): Das Hauptgerät sieht eine gültige höhere Liste, die es nicht signiert hat – es verbindet sich
 *   nicht mehr (zwei Geräte mit A verdrängten sich gegenseitig) und bietet an, die Daten zu löschen.
 * - **Nach dem Wiederherstellen** eines Backups des Hauptgeräts: neue Liste beim ersten Start ([applyAtStart]).
 */
class HandoverManager(private val c: AppContainer) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = storeOf(c.app, c.identityStore)
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    /** Am Hauptgerät: Übertragung an [target] ([name]); [step] = Stand des Ablaufs (null = verbindet), [reason] = ging nicht los. */
    data class Transfer(val target: String, val name: String, val step: HandoverPrimary.State?, val reason: Int = 0)

    /** Am Zielgerät: Angebot vom Hauptgerät [name] und Stand der Übernahme. */
    data class Offer(val peer: String, val name: String, val step: HandoverTarget.State)

    /** Festgehaltener Stand, der noch auf das andere Gerät wartet (Karten unter Verknüpfte Geräte). */
    data class Pending(val outgoing: HandoverStore.Outgoing? = null, val incoming: HandoverStore.Incoming? = null)

    /** Einmal nach dem Neustart zeigen, was sich geändert hat. */
    enum class Notice { BECAME_PRIMARY, BECAME_SECONDARY, TOOK_OVER, REISSUED, MOVED }

    private val _transfer = MutableStateFlow<Transfer?>(null)
    val transfer: StateFlow<Transfer?> = _transfer.asStateFlow()

    private val _offer = MutableStateFlow<Offer?>(null)
    val offer: StateFlow<Offer?> = _offer.asStateFlow()

    private val _pending = MutableStateFlow(Pending())
    val pending: StateFlow<Pending> = _pending.asStateFlow()

    private val _replaced = MutableStateFlow(false)

    /** Dieses Hauptgerät wurde ersetzt: Es verbindet sich nicht mehr. */
    val replaced: StateFlow<Boolean> = _replaced.asStateFlow()

    private val _restart = MutableStateFlow(false)

    /** Die Rolle wechselt: Die App muss neu starten (die Oberfläche tut das). */
    val restartPending: StateFlow<Boolean> = _restart.asStateFlow()

    private val _notice = MutableStateFlow<Notice?>(null)
    val notice: StateFlow<Notice?> = _notice.asStateFlow()

    private val _lost = MutableStateFlow(false)

    /** Übertragen, aber das neue Hauptgerät hat die Kopie verloren – übernehmen geht nur noch aus einem Backup. */
    val lost: StateFlow<Boolean> = _lost.asStateFlow()

    @Volatile
    private var sender: HandoverPrimary? = null

    @Volatile
    private var target: HandoverTarget? = null
    private var job: Job? = null

    @Volatile
    private var question: CompletableDeferred<Boolean>? = null

    /**
     * Zuletzt verbundene Geräte – geklärt wird nur, wenn das andere Gerät neu dazukommt. Steht vor init: Das Beobachten dort
     * startet sofort (anderer Thread) und fand das Feld sonst manchmal noch ungesetzt (null).
     */
    private var connected = emptySet<String>()

    init {
        if (store.replaced() != null && c.local.isPrimary) {
            c.engine.blocked = true
            _replaced.value = true
        }
        refreshPending()
        scope.launch { c.engine.peers.collectLatest { peers -> runCatching { onPeers(peers.map { it.key }.toSet()) }.onFailure { Log.w(TAG, "Verbunden", it) } } }
    }

    private fun refreshPending() {
        val out = store.outgoing()?.takeIf { it.account == c.local.accountId }
        val inc = store.incoming()?.takeIf { !it.committed }
        _pending.value = Pending(
            outgoing = out?.takeIf { (it.phase != Handover.OldPhase.COMMITTED) || !it.switched },
            incoming = inc,
        )
    }

    // ---------------------------------------------------------------- Beim Start

    /**
     * Erster Start nach einem Rollenwechsel (in AppContainer, vor dem ersten Verbindungsaufbau): neue bzw. übernommene
     * Liste, Einstellungen, Push-Adressen und Namen der eigenen Geräte. true = die eigene Liste hat sich geändert und soll
     * gleich an Kontakte und eigene Geräte gehen.
     */
    suspend fun applyAtStart(): Boolean {
        val local = c.local
        val lists = c.deviceLists
        var changed = false
        // Dieses Gerät ist (wieder) Hauptgerät geworden: Eine frühere Übertragung von hier und ein altes „ersetzt“ gelten nicht mehr.
        if (local.isPrimary && (store.reissue() != null || store.takeover()?.switched == true || store.incoming()?.switched == true)) {
            store.dropOutgoing()
            if (store.replaced() != null) {
                store.dropReplaced()
                _replaced.value = false
                c.engine.blocked = false
            }
        }
        // Nach dem Wiederherstellen eines Backups des Hauptgeräts: neue Liste über alles Bekannte hinaus (Risiko R8).
        store.reissue()?.let { r ->
            if (local.isPrimary && lists.becomePrimary(null, r.previous) != null) {
                r.previous?.let { c.db.pushEndpoints().delete(it) }
                _notice.value = if (r.moved) Notice.MOVED else Notice.REISSUED
                changed = true
            }
            store.dropReissue()
        }
        // Übernommen (aus einem Backup oder einer unbestätigten Übertragung).
        store.takeover()?.takeIf { it.switched }?.let { t ->
            if (local.isPrimary && local.accountId == t.account && lists.becomePrimary(t.base(), t.previous) != null) {
                c.settings.becamePrimary(null)
                c.db.pushEndpoints().delete(local.accountId)
                t.previous?.let { c.db.pushEndpoints().delete(it) }
                val name = c.pairing.deviceName()
                c.ownDeviceNotes.transform { notes ->
                    val mine = t.previous?.let { notes[it] }
                    (notes - setOfNotNull(local.accountId, t.previous)) + (local.accountId to (mine ?: OwnDeviceNote(local.accountId, name = name)).copy(key = local.accountId))
                }
                _notice.value = Notice.TOOK_OVER
                changed = true
            }
            store.dropTakeover()
            store.dropIncoming()
        }
        // Übertragung an dieses Gerät abgeschlossen: Es ist jetzt Hauptgerät (D0 = A).
        store.incoming()?.takeIf { it.committed && it.switched }?.let { i ->
            if (local.isPrimary && lists.adoptOwn(i.list())) {
                val extras = i.extra?.let { runCatching { json.decodeFromString(HandoverExtras.serializer(), it) }.getOrNull() }
                c.settings.becamePrimary(extras)
                val pushes = c.db.pushEndpoints()
                pushes.delete(local.accountId)
                pushes.delete(i.previous)
                i.push?.let { pushes.upsert(PushEndpointEntity(i.newKey, local.accountId, it, System.currentTimeMillis())) }
                val name = c.pairing.deviceName()
                c.ownDeviceNotes.transform { notes ->
                    val merged = notes.toMutableMap()
                    extras?.names?.forEach { (key, n) -> if (merged[key] == null) merged[key] = OwnDeviceNote(key, name = PairCode.clean(n)) }
                    Handover.renameNotes(merged, local.accountId, i.previous, i.newKey, self = local.accountId, selfName = name)
                }
                _notice.value = Notice.BECAME_PRIMARY
                changed = true
                Log.i(TAG, "Dieses Gerät ist jetzt Hauptgerät (Liste Version ${i.version})")
            } else {
                Log.e(TAG, "Übertragung an dieses Gerät nicht übernommen")
            }
            store.dropIncoming()
        }
        // Übertragung von diesem Gerät abgeschlossen: Es ist jetzt Zweitgerät mit frischem Schlüssel.
        store.outgoing()?.takeIf { it.phase == Handover.OldPhase.COMMITTED && it.switched && !it.applied }?.let { o ->
            if (!local.isPrimary && lists.adoptOwn(o.list())) {
                c.settings.becameSecondary(o.push)
                val pushes = c.db.pushEndpoints()
                pushes.delete(o.target)
                o.push?.let { pushes.upsert(PushEndpointEntity(local.accountId, local.accountId, it, System.currentTimeMillis())) }
                val name = c.pairing.deviceName()
                c.ownDeviceNotes.transform { Handover.renameNotes(it, local.accountId, o.target, o.newKey, self = o.newKey, selfName = name) }
                _notice.value = Notice.BECAME_SECONDARY
                Log.i(TAG, "Dieses Gerät ist jetzt Zweitgerät, Hauptgerät ist ${o.targetName.ifBlank { o.target.take(8) }}")
            } else {
                Log.e(TAG, "Liste der Übertragung nicht übernommen")
            }
            store.saveOutgoing(o.copy(applied = true))
        }
        refreshPending()
        return changed
    }

    fun dismissNotice() {
        _notice.value = null
    }

    fun dismissLost() {
        _lost.value = false
    }

    // ---------------------------------------------------------------- Nachrichten

    /**
     * Ein Kopplungs-Frame von [peer] gehört zur Übertragung, wenn sein Typ dazugehört – oder wenn gerade eine Übertragung mit
     * diesem Gerät läuft (dann auch CANCEL). true = hier verarbeitet.
     */
    fun claims(peer: String, message: PairMessage): Boolean {
        val running = sender?.takeIf { it.peer == peer } ?: target?.takeIf { it.peer == peer }
        if (running != null && (PairProtocol.Type.isHandover(message.t) || message.t == PairProtocol.Type.CANCEL)) {
            val sid = message.sid
            val id = (running as? HandoverPrimary)?.id ?: (running as? HandoverTarget)?.id
            if (message.t == PairProtocol.Type.CANCEL || (sid != null && id != null && sid.contentEquals(id))) {
                running.deliver(PairEvent.Message(peer, message))
                return true
            }
        }
        if (!PairProtocol.Type.isHandover(message.t)) return false
        scope.launch { runCatching { onMessage(peer, message) }.onFailure { Log.w(TAG, "Nachricht zur Übertragung", it) } }
        return true
    }

    /** Nachricht außerhalb eines laufenden Ablaufs: neues Angebot oder Klärung eines abgebrochenen Versuchs. */
    private suspend fun onMessage(peer: String, m: PairMessage) = mutex.withLock {
        if (m.t == PairProtocol.Type.HANDOVER_OFFER) {
            onOffer(peer, m)
            return@withLock
        }
        val sid = m.sid ?: return@withLock
        val out = store.outgoing()?.takeIf { it.target == peer && it.account == c.local.accountId }
        val inc = store.incoming()?.takeIf { it.from == peer || it.newKey == peer }
        when {
            out != null -> act(peer, sid, m, Handover.oldReply(out.phase, out.id == sid.toHex(), m.t))
            inc != null -> act(peer, sid, m, Handover.newReply(!inc.committed, inc.id == sid.toHex(), m.t))
            // Kein Stand: auf eine Rückfrage „nichts hier“, eine Bestätigung des Abbruchs ebenso quittieren.
            else -> {
                // Ohne Stand auf beiden Seiten quittierten zwei Geräte einander jeden ABORT endlos: nur einmal je Weile.
                if (m.t == PairProtocol.Type.HANDOVER_ABORT && !abortAcks.allow(peer, sid.toHex(), System.currentTimeMillis())) return@withLock
                act(peer, sid, m, Handover.newReply(false, false, m.t))
            }
        }
    }

    /** Quittungen für ABORT ohne eigenen Stand – gebremst, siehe [Handover.AbortAcks]. Nur unter [mutex]. */
    private val abortAcks = Handover.AbortAcks()

    private suspend fun act(peer: String, sid: ByteArray, m: PairMessage, reply: Handover.Reply) {
        if (reply != Handover.Reply.NONE) Log.i(TAG, "Übertragung ${sid.toHex().take(8)} mit ${peer.take(8)}: ${m.t} → $reply")
        val link = link(peer)
        when (reply) {
            Handover.Reply.NONE -> Unit
            Handover.Reply.COMMIT_AND_DONE -> {
                commitOld(m.push)
                link.send(PairMessage(PairProtocol.Type.HANDOVER_DONE, sid = sid))
                stopForRestart()
            }
            Handover.Reply.DONE -> link.send(PairMessage(PairProtocol.Type.HANDOVER_DONE, sid = sid))
            Handover.Reply.ABORT -> link.send(PairMessage(PairProtocol.Type.HANDOVER_ABORT, sid = sid))
            Handover.Reply.FORGET -> {
                store.dropOutgoing()
                refreshPending()
            }
            Handover.Reply.LOST -> _lost.value = true
            Handover.Reply.COMMIT -> commitNew()
            Handover.Reply.DISCARD_AND_ABORT -> {
                store.dropIncoming()
                refreshPending()
                link.send(PairMessage(PairProtocol.Type.HANDOVER_ABORT, sid = sid))
            }
            Handover.Reply.STAGED -> link.send(PairMessage(PairProtocol.Type.HANDOVER_STAGED, sid = sid, push = c.settings.settings.value.advertisedPushEndpoint))
        }
    }

    /** Neu verbunden: einen offenen Stand mit dem anderen Gerät klären ([all] = alle Verbundenen, auch schon bekannte). */
    private suspend fun onPeers(all: Set<String>, force: Boolean = false) = mutex.withLock {
        val peers = if (force) all else all - connected
        connected = all
        val local = c.local
        store.outgoing()?.takeIf { it.account == local.accountId }?.let { o ->
            val id = o.id.hexToBytes()
            when {
                // Das neue Hauptgerät verbindet sich mit A: Es hat abgeschlossen – nichts mehr zu klären.
                o.phase == Handover.OldPhase.COMMITTED && o.switched && local.accountId in peers && !local.isPrimary -> {
                    store.dropOutgoing()
                    refreshPending()
                }
                o.target !in peers || sender != null -> Unit
                o.phase == Handover.OldPhase.PENDING -> link(o.target).send(PairMessage(PairProtocol.Type.HANDOVER_QUERY, sid = id))
                o.phase == Handover.OldPhase.ABORTED -> link(o.target).send(PairMessage(PairProtocol.Type.HANDOVER_ABORT, sid = id))
                o.phase == Handover.OldPhase.COMMITTED -> link(o.target).send(PairMessage(PairProtocol.Type.HANDOVER_DONE, sid = id))
            }
        }
        store.incoming()?.takeIf { !it.committed && target == null }?.let { i ->
            when {
                // Den frischen Schlüssel benutzt das bisherige Hauptgerät erst nach dem Abschluss: also abgeschlossen.
                i.newKey in peers -> commitNew()
                i.from in peers -> link(i.from).send(PairMessage(PairProtocol.Type.HANDOVER_QUERY, sid = i.id.hexToBytes()))
            }
        }
    }

    /**
     * Gültige, neuere eigene Liste (siehe DeviceLists.ownListGuard). Hauptgerät: bestätigt sie die eigene Übertragung (sie
     * nennt den frischen Schlüssel dieses Geräts), wird es Zweitgerät; sonst ist es ersetzt. Zweitgerät mit einer Kopie aus
     * einer Übertragung: Nennt sie den frischen Schlüssel des bisherigen Hauptgeräts, hat es abgeschlossen – abschließen.
     */
    fun guard(from: String, list: VerifiedDeviceList): Boolean {
        val local = c.local
        if (local.isPrimary) {
            val mine = store.outgoing()?.takeIf { it.account == local.accountId }
            // Schon übertragen, Neustart steht bevor: Die neue Liste gehört dazu.
            if (mine?.phase == Handover.OldPhase.COMMITTED && !mine.switched) return true
            val o = mine
            if (o != null && Handover.confirmsTransfer(list, o.newKey, o.target)) {
                Log.i(TAG, "Liste Version ${list.version} bestätigt die Übertragung an ${o.target.take(8)}")
                scope.launch {
                    mutex.withLock { commitOld(null) }
                    stopForRestart()
                }
            } else if (!_replaced.value) {
                scope.launch { onReplaced(list, from) }
            }
            return true
        }
        val i = store.incoming() ?: return false
        if (i.committed) return true
        if (list.version >= i.version && Handover.confirmsTransfer(list, i.newKey, local.deviceId)) {
            Log.i(TAG, "Liste Version ${list.version} von ${from.take(8)} bestätigt die Übertragung an dieses Gerät")
            scope.launch { mutex.withLock { commitNew() } }
            return true
        }
        return false
    }

    /** Ersetzt: festhalten, nicht mehr verbinden, Oberfläche zeigt es. */
    private fun onReplaced(list: VerifiedDeviceList, from: String) {
        if (store.replaced() == null) store.saveReplaced(HandoverStore.Replaced(list.version, System.currentTimeMillis()))
        Log.w(TAG, "Dieses Hauptgerät ist ersetzt: Liste Version ${list.version} (über ${from.take(8)}) hat ein anderes Gerät signiert")
        c.engine.blocked = true
        MeshService.stop(c.app)
        c.engine.stop()
        _replaced.value = true
    }

    /** Bisheriges Hauptgerät: Übertragung festhalten (COMMITTED). Die Engine hält danach an, die App startet neu. */
    private fun commitOld(push: String?) {
        val o = store.outgoing() ?: return
        if (o.phase != Handover.OldPhase.COMMITTED) store.saveOutgoing(o.copy(phase = Handover.OldPhase.COMMITTED, push = push ?: o.push))
        refreshPending()
    }

    /** Zielgerät: Übernahme festhalten; nach dem Neustart ist es Hauptgerät. */
    private fun commitNew() {
        val i = store.incoming() ?: return
        if (!i.committed) store.saveIncoming(i.copy(committed = true))
        refreshPending()
        stopForRestart()
    }

    /** Nicht mehr verbinden (gleich gilt die neue Rolle) und die Oberfläche neu starten lassen. */
    private fun stopForRestart() {
        c.engine.blocked = true
        MeshService.stop(c.app)
        c.engine.stop()
        _restart.value = true
    }

    // ---------------------------------------------------------------- Übertragen (Hauptgerät)

    /** Übertragung an das eigene Zweitgerät [targetKey] beginnen (Rückfrage und Ausweis hat die Oberfläche erledigt). */
    fun startTransfer(targetKey: String) {
        if (job?.isActive == true) return
        val name = nameOf(targetKey)
        _transfer.value = Transfer(targetKey, name, null)
        job = scope.launch {
            val reason = try {
                runTransfer(targetKey, name)
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Abgebrochen, bevor der Ablauf begann (beim Verbinden): nichts geschehen.
                _transfer.value = null
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Übertragung fehlgeschlagen", e)
                PairProtocol.Reason.FAILED
            }
            if (reason != null) _transfer.value = Transfer(targetKey, name, null, reason)
            sender = null
            refreshPending()
        }
    }

    /** Laufende Übertragung abbrechen; nach dem Senden des Schlüssels wird ABORTED festgehalten. */
    fun cancelTransfer() {
        val running = sender
        if (running != null) running.cancel(keep = false) else job?.cancel()
    }

    /** Ergebnis gesehen. */
    fun dismissTransfer() {
        if (job?.isActive != true) _transfer.value = null
    }

    /** Offener Stand am Hauptgerät (PENDING): abbrechen – das andere Gerät soll seine Kopie verwerfen. */
    fun abortPending() {
        scope.launch {
            mutex.withLock {
                val o = store.outgoing() ?: return@withLock
                if (o.phase != Handover.OldPhase.PENDING) return@withLock
                store.saveOutgoing(o.copy(phase = Handover.OldPhase.ABORTED))
                link(o.target).send(PairMessage(PairProtocol.Type.HANDOVER_ABORT, sid = o.id.hexToBytes(), reason = PairProtocol.Reason.CANCELLED))
                refreshPending()
            }
        }
    }

    private suspend fun runTransfer(targetKey: String, name: String): Int? {
        val local = c.local
        val lists = c.deviceLists
        val account = local.account ?: return PairProtocol.Reason.NOT_PRIMARY
        if (store.outgoing()?.takeIf { it.account == local.accountId && it.phase != Handover.OldPhase.COMMITTED } != null) return PairProtocol.Reason.FAILED
        val current = lists.own ?: return PairProtocol.Reason.FAILED
        if (current.devices.none { it.key == targetKey && !it.primary && !it.desktop }) return PairProtocol.Reason.FAILED
        if (!awaitDirect(targetKey)) {
            return if (c.engine.transportTo(targetKey) != null) PairProtocol.Reason.RELAY_ONLY else PairingManager.UNREACHABLE
        }
        val id = Crypto.randomBytes(Handover.ID_SIZE)
        val session = HandoverPrimary(
            id = id,
            peer = targetKey,
            link = link(targetKey),
            currentList = current.signed,
            accountName = c.settings.profile.value.name,
            hooks = object : HandoverPrimary.Hooks {
                override suspend fun prepare(): HandoverPrimary.Prepared {
                    val fresh = KeyPair.generate()
                    val proof = DeviceListCodec.proof(fresh.privateKey, local.accountKey)
                    val list = lists.transferList(targetKey, fresh.publicKey, proof) ?: throw PairFailure(PairProtocol.Reason.FAILED)
                    store.saveOutgoing(
                        HandoverStore.Outgoing(
                            id = id.toHex(),
                            account = local.accountId,
                            target = targetKey,
                            targetName = name,
                            phase = Handover.OldPhase.PENDING,
                            listBody = list.signed.body.toHex(),
                            listSig = list.signed.sig.toHex(),
                            version = list.version,
                            newKey = fresh.publicKey.toHex(),
                            newSealed = store.sealKey(fresh.privateKey),
                            at = System.currentTimeMillis(),
                        ),
                    )
                    fresh.privateKey.fill(0)
                    val names = c.ownDeviceNotes.names() + (local.deviceId to (c.ownDeviceNotes.names()[local.deviceId] ?: c.pairing.deviceName()))
                    val extras = json.encodeToString(HandoverExtras.serializer(), c.settings.handoverExtras(names))
                    Log.i(TAG, "Übertragung an ${targetKey.take(8)}: neue Liste Version ${list.version}, frischer Schlüssel ${fresh.publicKey.toHex().take(8)}")
                    return HandoverPrimary.Prepared(list.signed, account.privateKey.copyOf(), extras, c.settings.settings.value.advertisedPushEndpoint)
                }

                override suspend fun commit(push: String?) = mutex.withLock { commitOld(push) }

                override suspend fun abort(forget: Boolean) = mutex.withLock {
                    val o = store.outgoing() ?: return@withLock
                    if (o.id != id.toHex()) return@withLock
                    if (forget) store.dropOutgoing() else store.saveOutgoing(o.copy(phase = Handover.OldPhase.ABORTED))
                    refreshPending()
                }
            },
            timeouts = TIMEOUTS,
        )
        sender = session
        val states = scope.launch { session.state.collect { _transfer.value = Transfer(targetKey, name, it) } }
        val watch = watchLink(session, targetKey)
        val result = session.run()
        watch.cancel()
        states.cancelAndJoin()
        sender = null
        _transfer.value = Transfer(targetKey, name, result)
        refreshPending()
        // Ungeklärt, aber noch verbunden: gleich nachfragen statt bis zum nächsten Verbinden zu warten.
        if (result is HandoverPrimary.State.Unresolved) onPeers(c.engine.connectedKeys().toSet(), force = true)
        if (result is HandoverPrimary.State.Done) {
            Log.i(TAG, "Hauptgerät an $name übertragen – dieses Gerät startet als Zweitgerät neu")
            // DONE kurz Zeit lassen, bevor die Verbindung endet.
            delay(DONE_GRACE_MS)
            stopForRestart()
        }
        return null
    }

    /** Direkt (WLAN, Bluetooth) mit [key] verbunden – Bluetooth und mDNS verbinden eigene Geräte von selbst; höchstens 30 s. */
    private suspend fun awaitDirect(key: String): Boolean {
        if (!c.engine.running) c.engine.start()
        return withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
            while (c.engine.transportTo(key)?.nearby != true) delay(CONNECT_POLL_MS)
        } != null
    }

    // ---------------------------------------------------------------- Übernehmen (Zielgerät)

    /** Antwort auf „Hauptgerät werden?“. */
    fun answerOffer(ok: Boolean) {
        question?.complete(ok)
    }

    fun dismissOffer() {
        if (target == null) _offer.value = null
    }

    private suspend fun onOffer(peer: String, m: PairMessage) {
        val local = c.local
        val link = link(peer)
        fun refuse(reason: Int) {
            Log.w(TAG, "Angebot von ${peer.take(8)} abgelehnt: $reason")
            link.send(PairMessage.cancel(reason))
        }
        if (target != null || sender != null) return refuse(PairProtocol.Reason.FAILED)
        if (local.isPrimary) return refuse(PairProtocol.Reason.NOT_PRIMARY)
        if (store.incoming() != null || c.deviceLists.removed.value) return refuse(PairProtocol.Reason.FAILED)
        val id = m.sid?.takeIf { it.size == Handover.ID_SIZE } ?: return refuse(PairProtocol.Reason.FAILED)
        val offered = m.list()?.let { DeviceListRules.check(local.accountId, it) as? DeviceListRules.Check.Valid }?.list
            ?: return refuse(PairProtocol.Reason.BAD_LIST)
        // Nur vom eigenen Hauptgerät (D0 = A, im Handshake geprüft) mit der aktuellen Liste, die dieses Gerät nennt.
        if (peer != local.accountId || offered.devices.none { it.key == peer && it.primary } || offered.devices.none { it.key == local.deviceId }) {
            return refuse(PairProtocol.Reason.BAD_LIST)
        }
        if (offered.version < c.deviceLists.ownVersion()) return refuse(PairProtocol.Reason.BAD_LIST)
        if (!link.direct) return refuse(PairProtocol.Reason.RELAY_ONLY)
        val name = nameOf(peer).takeIf { it.isNotBlank() } ?: PairCode.clean(m.name.orEmpty())
        val session = HandoverTarget(
            id = id,
            peer = peer,
            account = local.accountId,
            device = local.deviceId,
            offered = offered,
            link = link,
            hooks = object : HandoverTarget.Hooks {
                override suspend fun confirm(): Boolean {
                    val q = CompletableDeferred<Boolean>()
                    question = q
                    return try {
                        withTimeoutOrNull(TIMEOUTS.confirm) { q.await() } == true
                    } finally {
                        question = null
                    }
                }

                override fun ownVersion() = c.deviceLists.ownVersion()

                override suspend fun stage(accountKey: KeyPair, list: VerifiedDeviceList, newKey: String, extra: String?, push: String?): Int? = mutex.withLock {
                    store.saveIncoming(
                        HandoverStore.Incoming(
                            id = id.toHex(),
                            from = peer,
                            fromName = name,
                            newKey = newKey,
                            previous = local.deviceId,
                            listBody = list.signed.body.toHex(),
                            listSig = list.signed.sig.toHex(),
                            version = list.version,
                            accountSealed = store.sealKey(accountKey.privateKey),
                            extra = extra,
                            push = push,
                            at = System.currentTimeMillis(),
                        ),
                    )
                    accountKey.privateKey.fill(0)
                    Log.i(TAG, "Kontoschlüssel und Liste Version ${list.version} von ${peer.take(8)} abgelegt – warte auf den Abschluss")
                    refreshPending()
                    null
                }

                override fun push(): String? = c.settings.settings.value.advertisedPushEndpoint

                override suspend fun commit() = mutex.withLock { commitNew() }

                override suspend fun discard() = mutex.withLock {
                    store.dropIncoming()
                    refreshPending()
                }
            },
            timeouts = TIMEOUTS,
        )
        target = session
        scope.launch {
            val states = launch { session.state.collect { _offer.value = Offer(peer, name, it) } }
            val watch = watchLink(session, peer)
            val result = try {
                session.run()
            } finally {
                watch.cancel()
                target = null
            }
            states.cancelAndJoin()
            _offer.value = Offer(peer, name, result)
            refreshPending()
            if (result is HandoverTarget.State.Unresolved) onPeers(c.engine.connectedKeys().toSet(), force = true)
            if (result is HandoverTarget.State.Failed && result.reason == PairProtocol.Reason.DECLINED) _offer.value = null
        }
    }

    /**
     * Übernehmen aus einem Backup des Hauptgeräts (Zweitgerät, Hauptgerät kaputt oder verloren): nur den Kontoschlüssel
     * lesen und prüfen, Übernahme festhalten. Danach neu starten ([restartPending]); der Start macht dieses Gerät zum
     * Hauptgerät und signiert die neue Liste. Wirft eine BackupException mit verständlichem Text.
     */
    suspend fun prepareTakeover(input: InputStream, password: CharArray): AccountBackup.Manifest {
        val local = c.local
        check(!local.isPrimary) { "Schon Hauptgerät" }
        val (manifest, key) = AccountBackup.readAccountKey(input, password, local.accountId)
        mutex.withLock {
            store.saveTakeover(HandoverStore.Takeover(local.accountId, store.sealKey(key), previous = local.deviceId, at = System.currentTimeMillis()))
            key.fill(0)
            store.dropIncoming()
        }
        Log.i(TAG, "Übernahme vorbereitet (Backup vom ${manifest.createdAt}) – nach dem Neustart Hauptgerät")
        return manifest
    }

    /** Nach [prepareTakeover]: neu starten. */
    fun finishTakeover() = stopForRestart()

    /**
     * Unbestätigte Übertragung an dieses Gerät (STAGED, das bisherige Hauptgerät antwortet nicht mehr) trotzdem abschließen:
     * Übernahme mit der Kopie des Kontoschlüssels, auf Grundlage der Liste der Übertragung – sie nennt den frischen
     * Schlüssel des bisherigen Hauptgeräts, das so (falls es doch abgeschlossen hat) Zweitgerät bleibt.
     */
    fun forceTakeover() {
        scope.launch {
            mutex.withLock {
                val i = store.incoming()?.takeIf { !it.committed } ?: return@withLock
                store.saveTakeover(
                    HandoverStore.Takeover(c.local.accountId, i.accountSealed, previous = c.local.deviceId, baseBody = i.listBody, baseSig = i.listSig, at = System.currentTimeMillis()),
                )
                store.dropIncoming()
                Log.w(TAG, "Übertragung ohne Bestätigung abgeschlossen – Übernahme")
            }
            stopForRestart()
        }
    }

    // ---------------------------------------------------------------- Ersetzt

    /** Ersetztes Hauptgerät: alle Daten löschen und neu einrichten (danach als Zweitgerät verknüpfen). */
    fun resetReplaced() = c.pairing.resetAndRestart()

    // ---------------------------------------------------------------- Hilfen

    private fun nameOf(key: String): String = c.ownDeviceNotes.current()[key]?.displayName.orEmpty()

    private fun link(peer: String) = object : PairLink {
        override fun send(message: PairMessage) = c.engine.sendPairFrame(peer, FrameType.PAIR, PairProtocol.encode(message))

        override fun sendData(offset: Long, bytes: ByteArray, length: Int) = false

        override val direct: Boolean get() = c.engine.transportTo(peer)?.nearby == true
    }

    /** Verbindung zu [peer] weg (länger als ein Wechsel des Transports dauert): der Ablauf bricht ab. */
    private fun watchLink(s: PairingSession, peer: String) = scope.launch {
        c.engine.peers.collectLatest { peers ->
            if (peers.none { it.key == peer }) {
                delay(LINK_GRACE_MS)
                s.deliver(PairEvent.Down(peer))
            }
        }
    }

    companion object {
        private const val TAG = "Handover"
        private const val CONNECT_TIMEOUT_MS = 30_000L
        private const val CONNECT_POLL_MS = 250L
        private const val LINK_GRACE_MS = 8_000L
        private const val DONE_GRACE_MS = 1_500L

        /** Rückfrage am Zielgerät 5 min, Schlüssel 30 s, Bestätigung und Abschluss je 60 s. */
        private val TIMEOUTS = PairTimeouts(info = 30_000, confirm = 5 * 60_000, finish = 60_000)

        private fun storeOf(context: Context, identity: IdentityStore) =
            HandoverStore(File(context.noBackupFilesDir, HandoverStore.DIR), identity::encrypt, identity::decrypt)

        /** Beim Start der App, vor AppContainer: festgehaltene Rollenwechsel an den Identitätsdateien ausführen. */
        fun applyIdentity(context: Context): Boolean {
            val identity = IdentityStore(context)
            return storeOf(context, identity).applyIdentity(identity)
        }
    }
}
