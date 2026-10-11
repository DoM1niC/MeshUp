package eu.threedns.meshup.data

import android.util.Log
import androidx.room3.withWriteTransaction
import eu.threedns.meshup.R
import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.GroupBanEntity
import eu.threedns.meshup.data.db.GroupMemberEntity
import eu.threedns.meshup.data.db.PseudonymDeviceEntity
import eu.threedns.meshup.devices.DeviceEnvelopes
import eu.threedns.meshup.devices.DeviceLists
import eu.threedns.meshup.devices.PseudonymRules
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.mesh.PseudonymHandler
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.PayloadBudget
import eu.threedns.meshup.mesh.protocol.PseudonymDevice
import eu.threedns.meshup.mesh.protocol.PseudonymItem
import eu.threedns.meshup.mesh.protocol.PseudonymTransfer
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Mehrgeräte Phase 7: anonyme Gruppen auf allen eigenen Geräten – die Übergabe eines Pseudonyms (Regeln und Begründung in
 * devices.PseudonymRules).
 *
 * Ist ein anderes Gerät der eigenen Liste über WLAN oder Bluetooth direkt verbunden (nie über einen Mesh-Node), bekommt es
 * nach einer zufälligen Wartezeit – frühestens zehn Minuten nach dem Beitritt – jedes Pseudonym, das es noch nicht hat,
 * samt Gruppenstand (Frame PSEUDONYM, OFFER, in der Noise-Verbindung der beiden Geräteschlüssel). Es antwortet mit seinem
 * Zustellschlüssel (ACCEPT). Danach reichen die Geräte einander über [PseudonymFanout] weiter, was an P ging und was sie als
 * P schickten. Frühere Nachrichten der Gruppe bleiben auf dem Gerät, das beigetreten ist.
 */
class PseudonymDevices(
    private val db: AppDatabase,
    private val identities: Identities,
    private val repo: ChatRepository,
    private val media: MediaFiles,
    private val devices: DeviceLists,
    private val fanout: PseudonymFanout,
    private val engine: () -> MeshEngine,
    private val scope: CoroutineScope,
) : PseudonymHandler {
    private val dao = db.pseudonymDevices()
    private val conversations = db.conversations()
    private val local get() = identities.local
    private val lock = Mutex()

    /** Wartezeit und Übergaben je direkt verbundenem eigenen Gerät. */
    private val linkJobs = ConcurrentHashMap<String, Job>()

    /** Übergaben in dieser Verbindung: „Gerät:Pseudonym“ – je Verbindung höchstens einmal angeboten. */
    private val offered = ConcurrentHashMap.newKeySet<String>()

    fun start() {
        // Zustellschlüssel nach dem Wiederherstellen nicht mehr lesbar (Keystore): neu erzeugen und den anderen melden.
        scope.launch {
            runCatching {
                for (p in identities.pseudonymKeys()) {
                    if (identities.deliveryKey(p) != null || dao.of(p).none { it.deviceKey != local.deviceId }) continue
                    identities.ensureDeliveryKey(p)
                    fanout.devicesChanged(p)
                }
            }.onFailure { Log.w(TAG, "Zustellschlüssel prüfen", it) }
        }
        scope.launch {
            engine().peers
                .map { peers -> peers.filter { it.transport.nearby && it.key != local.deviceId && devices.isOwnDevice(it.key) }.map { it.key }.toSet() }
                .distinctUntilChanged()
                .collect { onNearby(it) }
        }
    }

    /** Eigene Geräte in der Nähe haben sich geändert: für neue die Wartezeit starten, für fortgegangene beenden. */
    private fun onNearby(nearby: Set<String>) {
        linkJobs.keys.filter { it !in nearby }.forEach { peer ->
            linkJobs.remove(peer)?.cancel()
            offered.removeAll { it.startsWith("$peer:") }
        }
        for (peer in nearby) {
            if (linkJobs[peer]?.isActive == true) continue
            val linkUpAt = System.currentTimeMillis()
            linkJobs[peer] = scope.launch {
                runCatching { offerLoop(peer, linkUpAt) }.onFailure { Log.w(TAG, "Übergabe an ${peer.take(8)}", it) }
            }
        }
    }

    /**
     * Solange [peer] in der Nähe verbunden ist: jedes Pseudonym, das es noch nicht hat, nach der zufälligen Wartezeit und
     * frühestens [PseudonymRules.MIN_AGE_MS] nach dem Beitritt übergeben.
     */
    private suspend fun offerLoop(peer: String, linkUpAt: Long) {
        val wait = PseudonymRules.offerDelay()
        while (currentCoroutineContext().isActive) {
            val candidates = candidates(peer)
            if (candidates.isEmpty()) return
            val now = System.currentTimeMillis()
            val due = candidates.associateWith { PseudonymRules.offerAt(it.createdAt, linkUpAt, wait) }
            val ready = due.filterValues { it <= now }.keys
            if (ready.isEmpty()) {
                delay((due.values.min() - now).coerceAtLeast(1_000))
                continue
            }
            if (!engine().hasNearbyLink(peer)) return
            for (c in ready) lock.withLock { offer(peer, c.key) }
        }
    }

    private class Candidate(val key: String, val createdAt: Long)

    /** Pseudonyme, die [peer] jetzt bekommen darf (devices.PseudonymRules.mayOffer) und in dieser Verbindung noch nicht angeboten. */
    private suspend fun candidates(peer: String): List<Candidate> {
        val supports = engine().helloOf(peer)?.supports(Hello.FEATURE_DEVICE_GROUPS) == true
        return db.identities().all().mapNotNull { e ->
            if ("$peer:${e.key}" in offered) return@mapNotNull null
            val conv = conversations.get(e.groupId)?.takeIf { it.selfKey == e.key && it.type == ConversationType.GROUP }
            val have = dao.of(e.key).map { it.deviceKey }
            val ok = PseudonymRules.mayOffer(
                peer = peer,
                thisDevice = local.deviceId,
                nearby = true,
                ownDevice = devices.isOwnDevice(peer),
                supports = supports,
                haveDevices = have,
                groupActive = conv?.active == true,
            )
            if (ok) Candidate(e.key, e.createdAt) else null
        }
    }

    /** Pseudonym [p] samt Gruppenstand an [peer] – nur über die direkte Verbindung (MeshEngine.sendPseudonymFrame). */
    private suspend fun offer(peer: String, p: String) {
        if (!offered.add("$peer:$p")) return
        val entity = identities.pseudonymEntity(p) ?: return
        val keys = identities.keyPair(p)?.takeIf { it.publicKey.toHex() == p } ?: return
        val conv = conversations.get(entity.groupId)?.takeIf { it.selfKey == p && it.active } ?: return
        val group = repo.groupStateForOwnDevice(entity.groupId) ?: return
        identities.ensureDeliveryKey(p) { created -> if (created) fanout.devicesChanged(p) }
        val known = dao.of(p).map { PseudonymDevice(it.deliveryKey.hexToBytes(), it.deviceKey.hexToBytes()) }
        val transfer = PseudonymTransfer(
            kind = PseudonymTransfer.OFFER,
            pseudonym = keys.publicKey,
            privateKey = keys.privateKey,
            name = entity.name,
            groupId = entity.groupId,
            createdAt = entity.createdAt,
            group = Codec.encodePayload(group),
            disappearingMs = conv.disappearingMs,
            devices = known,
        )
        if (engine().sendPseudonymFrame(peer, Codec.cbor.encodeToByteArray(PseudonymTransfer.serializer(), transfer))) {
            Log.i(TAG, "Pseudonym ${p.take(8)} direkt an eigenes Gerät ${peer.take(8)} übergeben (Gruppe ${entity.groupId.take(8)})")
        } else {
            offered.remove("$peer:$p")
        }
    }

    override fun onPseudonymFrame(peerKey: String, kind: TransportKind, body: ByteArray) {
        // Nie über einen Mesh-Node – auch nicht, wenn die Gegenseite es dennoch schickte.
        if (!kind.nearby) {
            Log.w(TAG, "Pseudonym-Frame über ${kind.name} von ${peerKey.take(8)} verworfen – nur direkt")
            return
        }
        scope.launch {
            runCatching { lock.withLock { frame(peerKey, body) } }.onFailure { Log.w(TAG, "Pseudonym-Frame von ${peerKey.take(8)}", it) }
        }
    }

    private suspend fun frame(peer: String, body: ByteArray) {
        if (peer == local.deviceId || !devices.isOwnDevice(peer) || devices.isRevokedDevice(peer)) return
        val t = Codec.cbor.decodeFromByteArray(PseudonymTransfer.serializer(), body)
        if (t.pseudonym.size != 32) return
        when (t.kind) {
            PseudonymTransfer.OFFER -> onOffer(peer, t)
            PseudonymTransfer.ACCEPT -> onAccept(peer, t)
        }
    }

    /** Ein anderes eigenes Gerät übergibt Pseudonym P: übernehmen (falls neu) und mit dem eigenen Zustellschlüssel antworten. */
    private suspend fun onOffer(peer: String, t: PseudonymTransfer) {
        val p = t.pseudonym.toHex()
        if (!GroupInvite.isValidGroupId(t.groupId)) return
        val existing = conversations.get(t.groupId)
        // Eine Gruppe, aus der das Konto entfernt wurde bzw. die es verlassen hat, ersetzt das Pseudonym – wie beim Beitritt
        // auf dem anderen Gerät (ChatRepository.joinGroup); eine aktive unter anderer Identität nie.
        val conflicting = existing != null && existing.selfKey != p &&
            (existing.type != ConversationType.GROUP || existing.active || existing.selfKey != null)
        if (!PseudonymRules.mayAccept(nearby = true, ownDevice = true, conflictingGroup = conflicting)) {
            Log.w(TAG, "Pseudonym ${p.take(8)} nicht übernommen: Gruppe ${t.groupId.take(8)} besteht hier unter einer anderen Identität")
            return
        }
        if (p !in identities.pseudonymKeys()) {
            val group = t.group?.let { DeviceEnvelopes.innerOf(it) } as? Payload.GroupUpdate ?: return
            if (group.groupId != t.groupId) return
            val now = System.currentTimeMillis()
            identities.importPseudonym(p, t.privateKey ?: return, t.name.take(ChatRepository.MAX_NAME), t.groupId, t.createdAt.coerceIn(1, now)) ?: run {
                Log.w(TAG, "Pseudonym ${p.take(8)}: Schlüssel passt nicht")
                return
            }
            applyGroup(p, group, t.disappearingMs)
            repo.addSystemMessage(t.groupId, Strings.get(R.string.data_sys_pseudonym_from_other_device, t.name.ifBlank { Strings.get(R.string.data_anonymous) }))
            Log.i(TAG, "Pseudonym ${p.take(8)} direkt von eigenem Gerät ${peer.take(8)} übernommen (Gruppe ${t.groupId.take(8)})")
        }
        val q = identities.ensureDeliveryKey(p)
        learnDevices(p, t.devices)
        val accept = PseudonymTransfer(kind = PseudonymTransfer.ACCEPT, pseudonym = t.pseudonym, delivery = q.hexToBytes())
        engine().sendPseudonymFrame(peer, Codec.cbor.encodeToByteArray(PseudonymTransfer.serializer(), accept))
    }

    /** Das andere Gerät hat P und nennt seinen Zustellschlüssel – ab jetzt reichen alle Geräte mit P ihm weiter. */
    private suspend fun onAccept(peer: String, t: PseudonymTransfer) {
        val p = t.pseudonym.toHex()
        val q = t.delivery?.takeIf { it.size == 32 }?.toHex() ?: return
        if (p !in identities.pseudonymKeys() || q == identities.deliveryKey(p)) return
        val rows = dao.of(p)
        if (rows.any { it.deliveryKey == q && it.deviceKey == peer }) return
        // Ein Gerät hat je Pseudonym genau einen Zustellschlüssel: ein neuer ersetzt den alten (etwa nach dem Wiederherstellen).
        rows.filter { it.deviceKey == peer }.forEach { dao.delete(p, it.deliveryKey) }
        dao.upsert(listOf(PseudonymDeviceEntity(p, q, peer, null, System.currentTimeMillis())))
        fanout.devicesChanged(p)
        Log.i(TAG, "Pseudonym ${p.take(8)} jetzt auch auf eigenem Gerät ${peer.take(8)}")
    }

    /**
     * Zustellschlüssel anderer eigener Geräte für [p] (aus der Übergabe bzw. dem Abgleich): Die Menge wächst nur – entfernt
     * werden Geräte allein durch die Geräteliste (widerrufen), dann reicht niemand mehr an sie weiter.
     */
    suspend fun learnDevices(p: String, list: List<PseudonymDevice>) {
        if (p !in identities.pseudonymKeys()) return
        val mine = identities.deliveryKey(p)
        val now = System.currentTimeMillis()
        val current = dao.of(p)
        val rows = list.asSequence()
            .filter { it.delivery.size == 32 && it.device.size == 32 }
            .map { it.delivery.toHex() to it.device.toHex() }
            .filter { (q, d) -> d != local.deviceId && q != mine && devices.isOwnDevice(d) }
            .filter { (q, d) -> current.none { it.deliveryKey == q && it.deviceKey == d } }
            .take(PseudonymRules.MAX_DEVICES)
            .toList()
        if (rows.isEmpty()) return
        rows.forEach { (_, d) -> current.filter { it.deviceKey == d }.forEach { dao.delete(p, it.deliveryKey) } }
        dao.upsert(rows.map { (q, d) -> PseudonymDeviceEntity(p, q, d, null, now) })
    }

    /** Anonyme Gruppe aus der Übergabe anlegen: Stand, Mitglieder, Sperren und Bilder wie beim Gerät, das beigetreten ist. */
    private suspend fun applyGroup(p: String, u: Payload.GroupUpdate, disappearingMs: Long) {
        val now = System.currentTimeMillis()
        val members = u.members.filter { it.key.size == 32 }.associate { it.key.toHex() to it.name.take(ChatRepository.MAX_NAME) }
        val admins = u.admins.filter { it.size == 32 }.map { it.toHex() }.toSet()
        val anonymous = u.anonymous.filter { it.size == 32 }.map { it.toHex() }.toSet()
        val avatar = u.avatar?.takeIf { bytes ->
            bytes.size <= MediaFiles.MAX_AVATAR_BYTES * 2 && u.avatarHash?.toHex() == MediaFiles.avatarHash(bytes)
        }?.let { media.saveAvatar(u.groupId, it) }
        val banner = u.banner?.takeIf { bytes ->
            bytes.size <= MediaFiles.MAX_BANNER_BYTES * 2 && u.bannerHash?.toHex() == MediaFiles.avatarHash(bytes)
        }?.let { media.saveBanner(u.groupId, it) }
        val conv = ConversationEntity(
            id = u.groupId,
            type = ConversationType.GROUP,
            title = u.name.take(ChatRepository.MAX_NAME).ifBlank { Strings.get(R.string.data_group) },
            createdAt = now,
            lastActivity = now,
            groupVersion = u.version,
            active = p in members,
            selfKey = p,
            inviteSecret = if (p in admins) u.invite?.takeIf { it.size == 16 }?.toHex() else null,
            disappearingMs = disappearingMs.coerceIn(0, IncomingHandler.MAX_TIMER_MS),
            avatarPath = avatar?.first,
            avatarHash = avatar?.second,
            bannerPath = banner?.first,
            bannerHash = banner?.second,
            pinAdminsOnly = u.pinAdminsOnly ?: false,
        )
        db.withWriteTransaction {
            conversations.upsert(conv)
            db.groups().deleteAll(u.groupId)
            db.groups().upsertAll(members.map { (key, name) -> GroupMemberEntity(u.groupId, key, name, key in admins, key in anonymous) })
            db.groups().deleteBans(u.groupId)
            db.groups().upsertBans(
                u.banned.filter { it.key.size == 32 }.map { GroupBanEntity(u.groupId, it.key.toHex(), it.name.take(ChatRepository.MAX_NAME), now) },
            )
        }
        // Signierte Gruppe: Gründer, Zufall und Ernennungen wie beim Gerät, das beigetreten ist (zum Signieren als Admin P).
        repo.saveGroupTrust(u.groupId, eu.threedns.meshup.groups.GroupTrust().adopt(u.groupId, u.auth, admins))
        // Namen der Mitglieder kennen; anonyme bewusst nicht als Kontakt anlegen (wie beim Empfang eines Gruppenstands).
        members.forEach { (key, name) -> if (!identities.isMine(key) && key !in anonymous) repo.ensureContact(key, name) }
    }

    companion object {
        private const val TAG = "Pseudonyms"
    }
}

/**
 * Mehrgeräte Phase 7: Weiterreichen zwischen den eigenen Geräten, die dasselbe Pseudonym P haben (Payload.PseudonymSync).
 * Absender P, Empfänger der Zustellschlüssel Q des anderen Geräts – kein Konto- und kein Geräteschlüssel. Gesammelt und mit
 * zufälliger Verzögerung (devices.PseudonymRules.fanoutDelay): Auf einen Umschlag an P folgt nicht sofort ein neuer Umschlag
 * desselben Geräts. Was wartet, liegt in einem eigenen Ordner, damit es einen Neustart übersteht.
 */
class PseudonymFanout(
    private val db: AppDatabase,
    private val identities: Identities,
    private val outbox: Outbox,
    private val devices: DeviceLists,
    private val dir: File,
    private val scope: CoroutineScope,
) {
    private val dao = db.pseudonymDevices()
    private val local get() = identities.local
    private val lock = Mutex()
    private val seq = AtomicLong(System.currentTimeMillis() * 1000)
    private var flushJob: Job? = null

    /** Pseudonyme, deren Zustellschlüssel sich geändert haben – der neue Satz geht mit dem nächsten Abgleich mit. */
    private val dirtyDevices = ConcurrentHashMap.newKeySet<String>()

    @Serializable
    private class Queued(val pseudonym: String, val item: PseudonymItem)

    fun start() {
        if (dir.list()?.isNotEmpty() == true) schedule()
    }

    /** Hat [pseudonym] Zustellschlüssel anderer eigener Geräte? */
    suspend fun hasOtherDevices(pseudonym: String): Boolean = targets(pseudonym).isNotEmpty()

    /** Dieses Gerät hat als [pseudonym] in seiner Gruppe [chat] [payload] geschickt – an die anderen Geräte mit P. */
    suspend fun mirror(pseudonym: String, chat: String, payload: Payload) {
        if (!PseudonymRules.mirrorable(payload)) return
        enqueue(pseudonym, chat, payload, from = null)
    }

    /** Dieses Gerät hat als [pseudonym] von [from] [payload] bekommen – an die anderen Geräte mit P. */
    suspend fun forward(pseudonym: String, from: String, payload: Payload) {
        if (!PseudonymRules.forwardable(payload) || !hasOtherDevices(pseudonym)) return
        val chat = db.conversations().getBySelfKey(pseudonym)?.id ?: return
        enqueue(pseudonym, chat, payload, from)
    }

    /** Zustellschlüssel von [pseudonym] geändert: der neue Satz geht an die anderen Geräte mit P. */
    fun devicesChanged(pseudonym: String) {
        dirtyDevices += pseudonym
        schedule()
    }

    private suspend fun enqueue(pseudonym: String, chat: String, payload: Payload, from: String?) {
        if (!hasOtherDevices(pseudonym)) return
        val groupOf = when (payload) {
            is Payload.Message -> payload.groupId
            is Payload.GroupUpdate -> payload.groupId
            is Payload.GroupLeave -> payload.groupId
            is Payload.ChatTimer -> payload.groupId
            is Payload.Reaction -> payload.groupId
            is Payload.Vote -> payload.groupId
            is Payload.PollClose -> payload.groupId
            is Payload.Pin -> payload.groupId
            else -> chat
        }
        if (groupOf != chat) return
        val item = PseudonymItem(chat, Codec.encodePayload(payload), from)
        runCatching {
            dir.mkdirs()
            File(dir, "%020d.item".format(seq.incrementAndGet()))
                .writeBytes(Codec.cbor.encodeToByteArray(Queued.serializer(), Queued(pseudonym, item)))
        }.onFailure { Log.w(TAG, "Pseudonym-Abgleich nicht vorgemerkt", it) }
        schedule()
    }

    @Synchronized
    private fun schedule() {
        if (flushJob?.isActive == true) return
        flushJob = scope.launch {
            delay(PseudonymRules.fanoutDelay())
            runCatching { flush() }.onFailure { Log.w(TAG, "Pseudonym-Abgleich", it) }
            if (dir.list()?.isNotEmpty() == true || dirtyDevices.isNotEmpty()) {
                synchronized(this@PseudonymFanout) { flushJob = null }
                schedule()
            }
        }
    }

    /** Zustellschlüssel der anderen eigenen Geräte mit [pseudonym] (Schlüssel → Gerät), ohne widerrufene. */
    private suspend fun targets(pseudonym: String): Map<String, String> {
        val rows = dao.of(pseudonym).associate { it.deliveryKey to it.deviceKey }
        val current = devices.ownDevices().map { it.key }
        return PseudonymRules.fanoutTargets(rows, local.deviceId, current).associateWith { rows.getValue(it) }
    }

    private suspend fun flush() = lock.withLock {
        val files = dir.listFiles { f -> f.name.endsWith(".item") }?.sortedBy { it.name }.orEmpty()
        val queued = files.mapNotNull { f ->
            runCatching { f to Codec.cbor.decodeFromByteArray(Queued.serializer(), f.readBytes()) }.getOrElse {
                f.delete()
                null
            }
        }
        val pseudonyms = (queued.map { it.second.pseudonym } + dirtyDevices).distinct()
        val ids = mutableListOf<String>()
        for (p in pseudonyms) {
            val items = queued.filter { it.second.pseudonym == p }
            val keys = identities.keyPair(p)?.takeIf { it.publicKey.toHex() == p }
            val targets = targets(p)
            val withDevices = dirtyDevices.remove(p)
            if (keys != null && targets.isNotEmpty()) {
                val deviceList = if (withDevices) {
                    dao.of(p).filter { it.deviceKey == local.deviceId || it.deviceKey in targets.values }
                        .map { PseudonymDevice(it.deliveryKey.hexToBytes(), it.deviceKey.hexToBytes()) }
                } else {
                    null
                }
                val list = items.map { it.second.item }
                val batches = if (list.isEmpty()) listOf(IntRange.EMPTY) else {
                    PseudonymRules.batches(list.map { it.inner.size + it.chat.length + (it.from?.length ?: 0) + 32 }) { PayloadBudget.fitsEncoded(it + 2048) }
                }
                for ((q, device) in targets) {
                    batches.forEachIndexed { i, range ->
                        val sync = Payload.PseudonymSync(items = list.slice(range), devices = deviceList.takeIf { i == 0 })
                        runCatching { ids += outbox.sealToPseudonymDevice(keys, q, device, sync) }
                            .onFailure { Log.w(TAG, "Pseudonym-Abgleich an ${device.take(8)} nicht versiegelt: ${it.message}") }
                    }
                }
                Log.i(TAG, "Pseudonym ${p.take(8)}: ${list.size} Einträge${if (deviceList != null) " und Zustellschlüssel" else ""} an ${targets.size} eigene Geräte")
            }
            items.forEach { it.first.delete() }
        }
        outbox.announce(ids)
    }

    companion object {
        private const val TAG = "Pseudonyms"
    }
}
