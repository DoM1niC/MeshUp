package eu.threedns.meshup.data

import android.util.Log
import androidx.room3.withWriteTransaction
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.OwnClockEntity
import eu.threedns.meshup.data.db.StickerEntity
import eu.threedns.meshup.data.db.StickerPackEntity
import eu.threedns.meshup.data.db.StickerPackItemEntity
import eu.threedns.meshup.devices.DeviceLists
import eu.threedns.meshup.devices.LogicalClock
import eu.threedns.meshup.devices.OwnClocks
import eu.threedns.meshup.devices.StickerSyncRules
import eu.threedns.meshup.mesh.protocol.OwnStickerFavorite
import eu.threedns.meshup.mesh.protocol.OwnStickerPack
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.StickerData
import eu.threedns.meshup.mesh.protocol.StickerInfo
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Die eigene Sticker-Sammlung auf allen eigenen Handys (Mehrgeräte): Pakete anlegen, umbenennen, löschen, Sticker hinein,
 * heraus und verschieben, die Reihenfolge der Pakete und Favoriten gelten auch auf den anderen eigenen Geräten
 * ([Payload.OwnStickers] im Abgleich-Kanal, Regeln in devices.StickerSyncRules). „Zuletzt benutzt“ bleibt je Gerät.
 *
 * Medien: Wer einen Sticker neu in ein Paket bzw. zu den Favoriten nimmt, schickt sein Medium gleich mit (je Umschlag bis
 * [MAX_DATA_BYTES]); fehlt einem Gerät trotzdem einer (Erstabgleich, verlorener Umschlag), bittet es das Gerät, von dem der
 * Abgleich kam, darum ([Payload.OwnStickers.want]). Beim Start fragt es nach Stickern, die seine Pakete nennen, die aber fehlen.
 *
 * Eine Sammlung von vor dem Abgleich gleicht einmal der Erstabgleich ab ([Payload.OwnStickers.merge], Merkzeichen
 * [StickerSyncRules.SNAPSHOT] in own_clocks – es kommt beim Koppeln mit, ein neues Gerät hat ja denselben Stand). Danach
 * bringt auch der Lückenfüller (Phase 5b, data.OwnGapStore) über eine direkte Verbindung nach, was ein Gerät verpasst hat:
 * Die Uhren stehen wie alle anderen in own_clocks. Ohne weitere eigene Geräte entsteht nichts – kein Umschlag, keine Uhr.
 */
class StickerSync(
    private val db: AppDatabase,
    private val store: StickerStore,
    private val outbox: Outbox,
    private val devices: DeviceLists,
    private val scope: CoroutineScope,
) {
    private val dao = db.stickers()
    private val own = db.ownState()
    private val lock = Mutex()

    private val clocks = object : OwnClocks {
        override suspend fun get(item: String): Long? = own.clock(item)
        override suspend fun set(items: Collection<String>, at: Long) {
            if (items.isNotEmpty()) own.setClocks(items.map { OwnClockEntity(it, at) })
        }
    }

    /** Wann um welchen fehlenden Sticker zuletzt gebeten wurde (gegen Dauerfragen). */
    private val asked = ConcurrentHashMap<String, Long>()

    /** Wann welchem Gerät welcher Sticker zuletzt geschickt wurde. */
    private val answered = ConcurrentHashMap<String, Long>()

    /** Wann welchem Gerät zuletzt der eigene Erstabgleich als Antwort ging. */
    private val replied = ConcurrentHashMap<String, Long>()

    /** Gibt es weitere eigene Geräte (ohne Computer)? Sonst gleicht nichts ab. */
    fun hasOthers(): Boolean = devices.syncDevices().isNotEmpty()

    /** Nach dem Start: einmal den Erstabgleich, danach fehlende Sticker erbitten. */
    fun start() {
        scope.launch {
            delay(START_DELAY_MS)
            guard("Erstabgleich") { snapshotOnce() }
            guard("Fehlende Sticker") { repair() }
        }
    }

    // ---------------------------------------------------------------- Hier geändert → an die anderen eigenen Geräte

    /**
     * Paket [id] hier geändert: [created] angelegt (auch durch „Hinzufügen“ eines geteilten Pakets), [renamed] Name bzw. Ersteller,
     * [items] Sticker darin oder ihre Reihenfolge; [added] = neu hineingenommene Sticker (ihr Medium geht mit).
     */
    suspend fun packChanged(id: String, created: Boolean = false, renamed: Boolean = false, items: Boolean = false, added: Collection<String> = emptyList()) =
        guard("Paket") {
            if (!hasOthers()) return@guard
            val entry = lock.withLock {
                val names = buildList {
                    if (created) add(StickerSyncRules.packItem(id))
                    if (created || renamed) add(StickerSyncRules.packNameItem(id))
                    if (created || items) add(StickerSyncRules.packItemsItem(id))
                }
                if (names.isNotEmpty()) stamp(names)
                packEntry(id)
            } ?: return@guard
            send(Payload.OwnStickers(packs = listOf(entry)), data = added)
        }

    suspend fun packDeleted(id: String) = guard("Paket gelöscht") {
        if (!hasOthers()) return@guard
        val at = lock.withLock { stamp(listOf(StickerSyncRules.packItem(id))) }
        send(Payload.OwnStickers(packs = listOf(OwnStickerPack(id, at, deleted = true))))
    }

    /** Reihenfolge der Pakete hier geändert. */
    suspend fun orderChanged() = guard("Reihenfolge") {
        if (!hasOthers()) return@guard
        val (order, at) = lock.withLock { dao.packs().map { it.id } to stamp(listOf(StickerSyncRules.ORDER)) }
        send(Payload.OwnStickers(order = order, orderAt = at))
    }

    /** Sticker [id] hier zu den Favoriten bzw. heraus ([favorite]); als Favorit geht sein Medium mit. */
    suspend fun favoriteChanged(id: String, favorite: Boolean) = guard("Favorit") {
        if (!hasOthers()) return@guard
        val at = lock.withLock {
            stamp(listOf(StickerSyncRules.favoriteItem(id))).also { at ->
                // Dieselbe Zeit wie auf den anderen Geräten (Reihenfolge der Favoriten).
                if (favorite && dao.get(id) != null) dao.setFavorite(id, at)
            }
        }
        send(Payload.OwnStickers(favorites = listOf(OwnStickerFavorite(id, at, favorite))), data = if (favorite) listOf(id) else emptyList())
    }

    // ---------------------------------------------------------------- Von einem anderen eigenen Gerät

    /** Abgleich [p] vom eigenen Gerät [from] (schon geprüft: steht in der eigenen aktuellen Liste). */
    suspend fun apply(from: String, p: Payload.OwnStickers) {
        val echo = mutableListOf<OwnStickerPack>()
        var removed = false
        lock.withLock {
            // Medien zuerst – dann stehen Pakete und Favoriten gleich vollständig da.
            for (d in p.stickers.take(MAX_STICKERS)) receive(d)
            for (e in p.packs.take(MAX_PACKS)) {
                val pack = dao.pack(e.id)
                val local = pack?.let { StickerSyncRules.LocalPack(it.id, it.name, it.publisher, dao.items(it.id).map { i -> i.stickerId }) }
                val u = StickerSyncRules.applyPack(e, local, clocks, p.merge) ?: continue
                applyPack(u, pack, e)
                if (u.delete || (local != null && u.items != null && local.items.any { it !in u.items })) removed = true
                u.clocks.forEach { (item, at) -> clocks.set(listOf(item), at) }
                if (u.echo) {
                    // Hier mehr als dort: mit neuer Uhr zurück, dann gilt überall die Vereinigung.
                    val item = StickerSyncRules.packItemsItem(e.id)
                    val at = LogicalClock.next(System.currentTimeMillis(), maxOf(e.itemsAt, clocks.get(item) ?: 0))
                    clocks.set(listOf(item), at)
                    packEntry(e.id)?.let { echo += it }
                }
                if (u.echoDelete) echo += OwnStickerPack(e.id, clocks.get(StickerSyncRules.packItem(e.id)) ?: System.currentTimeMillis(), deleted = true)
            }
            val order = p.order
            if (!p.merge && order != null && LogicalClock.wins(p.orderAt, clocks.get(StickerSyncRules.ORDER))) {
                reorder(StickerSyncRules.applyOrder(order, dao.packs().map { it.id }))
                if (p.orderAt > 0) clocks.set(listOf(StickerSyncRules.ORDER), p.orderAt)
            }
            for (f in p.favorites.take(MAX_FAVORITES)) {
                val id = f.id.lowercase()
                val value = StickerSyncRules.applyFavorite(f.copy(id = id), clocks) ?: continue
                if (dao.get(id) == null) {
                    // Favorit ohne Medium hier: erst mit dem Medium (die Antwort auf die Bitte bringt beides).
                    if (value > 0) continue
                } else {
                    dao.setFavorite(id, value)
                }
                if (value == 0L) removed = true
                clocks.set(listOf(StickerSyncRules.favoriteItem(id)), f.at)
            }
        }
        if (p.want.isNotEmpty()) answer(from, p.want)
        requestMissing(from, p)
        if (removed) store.sweep()
        if (echo.isNotEmpty()) send(Payload.OwnStickers(packs = echo))
        // Erstabgleich des anderen Geräts: einmal mit dem eigenen antworten (es kann ihn verpasst haben, etwa mit einer älteren Version).
        if (p.merge && !p.reply) replySnapshot(from)
    }

    /** Medium eines Stickers übernehmen (geprüft wie beim Hinzufügen eines Pakets). */
    private suspend fun receive(d: StickerData) {
        val u = StickerPacks.unpack(d) ?: return
        runCatching { store.put(u.bytes, StickerInfo(emoji = u.emoji, lottie = u.mime == Stickers.MIME_LOTTIE), u.still) }
            .onFailure { Log.w(TAG, "Sticker ${u.id.take(8)} vom anderen Gerät nicht übernommen: ${it.message}") }
    }

    private suspend fun applyPack(u: StickerSyncRules.PackUpdate, pack: StickerPackEntity?, e: OwnStickerPack) {
        val now = System.currentTimeMillis()
        db.withWriteTransaction {
            when {
                u.delete -> {
                    dao.deleteItems(u.id)
                    dao.deletePack(u.id)
                }
                u.create -> {
                    val position = (dao.packs().maxOfOrNull { it.position } ?: -1) + 1
                    val name = u.name ?: Strings.get(R.string.sticker_pack_default_name)
                    dao.upsertPack(StickerPackEntity(u.id, name, u.publisher, position, e.createdAt.takeIf { it in 1..now } ?: now, now))
                    setItems(u.id, u.items.orEmpty(), now)
                }
                pack != null -> {
                    if (u.rename && u.name != null) dao.upsertPack(pack.copy(name = u.name, publisher = u.publisher, updatedAt = now))
                    u.items?.let { setItems(u.id, it, now) }
                }
            }
        }
    }

    private suspend fun setItems(packId: String, items: List<String>, at: Long) {
        dao.deleteItems(packId)
        items.forEachIndexed { i, id -> dao.insertItem(StickerPackItemEntity(packId, id, i, at)) }
    }

    private suspend fun reorder(order: List<String>) = db.withWriteTransaction {
        order.forEachIndexed { i, id -> dao.setPackPosition(id, i) }
    }

    /** Um fehlende Sticker bitten, die [p] nennt (Pakete, Favoriten) – beim Gerät, von dem es kam. */
    private suspend fun requestMissing(from: String, p: Payload.OwnStickers) {
        val named = LinkedHashSet<String>()
        for (e in p.packs.take(MAX_PACKS)) if (!e.deleted && dao.pack(e.id) != null) named += dao.items(e.id).map { it.stickerId }
        p.favorites.take(MAX_FAVORITES).filter { it.favorite }.mapTo(named) { it.id.lowercase() }
        want(named, from)
    }

    /** Beim Start: Sticker, die eigene Pakete nennen, die hier aber fehlen (etwa ein Umschlag ging verloren) – bei allen erbitten. */
    private suspend fun repair() {
        if (!hasOthers()) return
        val named = dao.packs().flatMap { p -> dao.items(p.id).map { it.stickerId } }
        want(named, null)
    }

    private suspend fun want(ids: Collection<String>, to: String?) {
        val now = System.currentTimeMillis()
        val missing = ids.asSequence().filter { Stickers.isId(it) }.distinct()
            .filter { (asked[it] ?: 0) < now - ASK_INTERVAL_MS }
            .toList()
            .filter { dao.get(it) == null }
            .take(MAX_WANT)
        if (missing.isEmpty()) return
        missing.forEach { asked[it] = now }
        Log.i(TAG, "${missing.size} fehlende Sticker erbeten${to?.let { " bei ${it.take(8)}" } ?: ""}")
        seal(Payload.OwnStickers(want = missing), to)
    }

    /** Bitte von [from] um Sticker [ids]: was hier ist, geht nur an das Gerät – samt Favoriten-Stand der Sticker. */
    private suspend fun answer(from: String, ids: List<String>) {
        val now = System.currentTimeMillis()
        val rows = ids.asSequence().map { it.lowercase() }.filter { Stickers.isId(it) }.distinct().take(MAX_WANT)
            .filter { (answered["$from:$it"] ?: 0) < now - ANSWER_INTERVAL_MS }
            .toList()
            .mapNotNull { dao.get(it) }
        if (rows.isEmpty()) return
        rows.forEach { answered["$from:${it.id}"] = now }
        var chunk = mutableListOf<StickerData>()
        var favorites = mutableListOf<OwnStickerFavorite>()
        var bytes = 0
        for (s in rows) {
            val d = withContext(Dispatchers.IO) { stickerData(s) } ?: continue
            val size = StickerPacks.size(d)
            if (size > MAX_DATA_BYTES) continue
            if (chunk.isNotEmpty() && bytes + size > MAX_DATA_BYTES) {
                seal(Payload.OwnStickers(favorites = favorites, stickers = chunk), from)
                chunk = mutableListOf()
                favorites = mutableListOf()
                bytes = 0
            }
            chunk += d
            bytes += size
            favoriteEntry(s)?.let { favorites += it }
        }
        if (chunk.isNotEmpty()) seal(Payload.OwnStickers(favorites = favorites, stickers = chunk), from)
        Log.i(TAG, "${rows.size} Sticker an ${from.take(8)} geschickt")
    }

    // ---------------------------------------------------------------- Erstabgleich und Lückenfüller

    /** Einmal: die Sammlung von vor dem Abgleich an die anderen eigenen Geräte (zusammenführen, nicht ersetzen). */
    private suspend fun snapshotOnce() {
        if (clocks.get(StickerSyncRules.SNAPSHOT) != null || !hasOthers()) return
        sendSnapshot(to = null, reply = false)
        clocks.set(listOf(StickerSyncRules.SNAPSHOT), System.currentTimeMillis())
    }

    private suspend fun replySnapshot(to: String) {
        val now = System.currentTimeMillis()
        if ((replied[to] ?: 0) > now - ANSWER_INTERVAL_MS) return
        replied[to] = now
        sendSnapshot(to, reply = true)
    }

    private suspend fun sendSnapshot(to: String?, reply: Boolean) {
        val (packs, favorites) = lock.withLock {
            dao.packs().mapNotNull { packEntry(it.id) } to dao.all().filter { it.favoriteAt > 0 }.mapNotNull { favoriteEntry(it) }
        }
        if (packs.isEmpty() && favorites.isEmpty()) return
        val parts = packs.chunked(SNAPSHOT_PACKS).map { Payload.OwnStickers(packs = it, merge = true, reply = reply) } +
            favorites.chunked(MAX_FAVORITES).map { Payload.OwnStickers(favorites = it, merge = true, reply = reply) }
        parts.forEach { seal(it, to) }
        Log.i(TAG, "Erstabgleich: ${packs.size} Pakete, ${favorites.size} Favoriten${if (reply) " (Antwort)" else ""}")
    }

    /**
     * Phase 5b: Abgleich-Ereignisse zu den Uhren [items] (Lückenfüller) – der Stand, wie er hier ist; Medien erbittet das andere
     * Gerät dann selbst.
     */
    suspend fun events(items: Collection<String>): List<Payload.OwnStickers> = lock.withLock {
        val out = mutableListOf<Payload.OwnStickers>()
        items.mapNotNull { StickerSyncRules.packOf(it) }.distinct().mapNotNull { packEntry(it) }.chunked(GAP_PACKS).forEach { out += Payload.OwnStickers(packs = it) }
        if (StickerSyncRules.ORDER in items) {
            clocks.get(StickerSyncRules.ORDER)?.let { out += Payload.OwnStickers(order = dao.packs().map { p -> p.id }, orderAt = it) }
        }
        items.mapNotNull { StickerSyncRules.favoriteOf(it) }.distinct().mapNotNull { id ->
            clocks.get(StickerSyncRules.favoriteItem(id))?.let { at -> OwnStickerFavorite(id, at, (dao.get(id)?.favoriteAt ?: 0) > 0) }
        }.chunked(MAX_FAVORITES).forEach { out += Payload.OwnStickers(favorites = it) }
        out
    }

    // ---------------------------------------------------------------- Bausteine

    /** Zeitstempel einer Änderung an [items] – nie früher als der letzte bekannte – und gleich gespeichert. */
    private suspend fun stamp(items: Collection<String>): Long {
        val at = LogicalClock.next(System.currentTimeMillis(), items.mapNotNull { clocks.get(it) }.maxOrNull())
        clocks.set(items, at)
        return at
    }

    /** Paket [id], wie es hier steht (gelöscht mit seiner Uhr; null = unbekannt). */
    private suspend fun packEntry(id: String): OwnStickerPack? {
        val pack = dao.pack(id)
        val at = clocks.get(StickerSyncRules.packItem(id))
        if (pack == null) return at?.let { OwnStickerPack(id, it, deleted = true) }
        return OwnStickerPack(
            id = id,
            at = at ?: 0,
            name = pack.name,
            publisher = pack.publisher,
            nameAt = clocks.get(StickerSyncRules.packNameItem(id)) ?: 0,
            items = dao.items(id).map { it.stickerId },
            itemsAt = clocks.get(StickerSyncRules.packItemsItem(id)) ?: 0,
            createdAt = pack.createdAt,
        )
    }

    /** Favoriten-Stand eines Stickers mit seiner Uhr (ohne Uhr, aber Favorit: seit wann); null = nichts zu sagen. */
    private suspend fun favoriteEntry(s: StickerEntity): OwnStickerFavorite? {
        val at = clocks.get(StickerSyncRules.favoriteItem(s.id))
        return when {
            at != null -> OwnStickerFavorite(s.id, at, s.favoriteAt > 0)
            s.favoriteAt > 0 -> OwnStickerFavorite(s.id, s.favoriteAt, true)
            else -> null
        }
    }

    private fun stickerData(s: StickerEntity): StickerData? = store.packed(s)

    /**
     * [payload] an die anderen eigenen Geräte (bzw. nur an [to]); die Medien [data] gehen mit – der erste Teil im selben Umschlag,
     * der Rest in weiteren (je höchstens [MAX_DATA_BYTES]).
     */
    private suspend fun send(payload: Payload.OwnStickers, data: Collection<String> = emptyList(), to: String? = null) {
        var head: Payload.OwnStickers? = payload
        var chunk = mutableListOf<StickerData>()
        var bytes = 0
        suspend fun flush() {
            val p = (head ?: Payload.OwnStickers()).copy(stickers = chunk.toList())
            head = null
            chunk = mutableListOf()
            bytes = 0
            if (p.packs.isEmpty() && p.favorites.isEmpty() && p.order == null && p.stickers.isEmpty() && p.want.isEmpty()) return
            seal(p, to)
        }
        for (id in data.distinct()) {
            val s = dao.get(id) ?: continue
            val d = withContext(Dispatchers.IO) { stickerData(s) } ?: continue
            val size = StickerPacks.size(d)
            if (size > MAX_DATA_BYTES) {
                Log.w(TAG, "Sticker ${id.take(8)} zu groß für den Abgleich ($size Byte)")
                continue
            }
            if (chunk.isNotEmpty() && bytes + size > MAX_DATA_BYTES) flush()
            chunk += d
            bytes += size
        }
        flush()
    }

    private suspend fun seal(p: Payload.OwnStickers, to: String?) {
        val ids = runCatching { if (to != null) outbox.syncOwnTo(to, null, p) else outbox.syncOwn(null, p) }
            .onFailure { Log.w(TAG, "Sticker-Abgleich nicht versiegelt: ${it.message}") }
            .getOrDefault(emptyList())
        outbox.announce(ids)
    }

    private suspend fun guard(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "$what: Abgleich gescheitert", e)
        }
    }

    companion object {
        private const val TAG = "StickerSync"
        private const val START_DELAY_MS = 20_000L

        /** Medien je Umschlag höchstens (Umschläge fassen 768 KB, Platz für Hüllen und Kodierung bleibt). */
        const val MAX_DATA_BYTES = 560 * 1024

        private const val MAX_STICKERS = 256
        private const val MAX_PACKS = 64
        private const val MAX_FAVORITES = 512
        private const val MAX_WANT = 240
        private const val SNAPSHOT_PACKS = 16
        private const val GAP_PACKS = 8

        /** Um denselben fehlenden Sticker höchstens so oft bitten bzw. ihn demselben Gerät schicken. */
        private const val ASK_INTERVAL_MS = 10 * 60_000L
        private const val ANSWER_INTERVAL_MS = 2 * 60_000L
    }
}
