package eu.threedns.meshup.devices

import eu.threedns.meshup.data.StickerPacks
import eu.threedns.meshup.data.Stickers
import eu.threedns.meshup.mesh.protocol.OwnStickerFavorite
import eu.threedns.meshup.mesh.protocol.OwnStickerPack

/**
 * Abgleich der eigenen Sticker-Sammlung zwischen den eigenen Geräten (data.StickerSync) – Regeln ohne Android. Wie beim übrigen
 * Zustand (Mehrgeräte Phase 4, [OwnStateRules]) gewinnt je Wert die letzte Änderung nach der logischen Uhr ([LogicalClock]);
 * die Uhren stehen in own_clocks:
 *
 * - „stickerpack:<ID>“ – das Paket besteht bzw. ist gelöscht (gelöscht bleibt es, bis es anderswo später wieder angelegt wird),
 * - „stickerpack:<ID>:name“ – Name und Ersteller,
 * - „stickerpack:<ID>:items“ – welche Sticker darin sind und in welcher Reihenfolge (die Liste als Ganzes),
 * - „stickerpacks:order“ – Reihenfolge der Pakete,
 * - „stickerfav:<Sticker-ID>“ – Favorit ja/nein.
 *
 * Eine Sammlung von vor dem Abgleich (ohne Uhren) führt der Erstabgleich ([Payload.OwnStickers.merge]) zusammen: Sticker eines
 * Pakets aus beiden Geräten, Favoriten beider, Pakete beider – nichts geht verloren; was ein Gerät mehr hat, schickt es mit
 * neuer Uhr zurück ([PackUpdate.echo]), danach gilt wieder „die letzte Änderung gewinnt“. Alles ist idempotent.
 */
object StickerSyncRules {
    const val PACK_PREFIX = "stickerpack:"
    const val FAVORITE_PREFIX = "stickerfav:"
    const val ORDER = "stickerpacks:order"

    /** Merkzeichen „Erstabgleich verschickt“ (nur auf diesem Gerät; der Lückenfüller vergleicht es nicht). */
    const val SNAPSHOT = "stickers:snapshot"

    private const val NAME = ":name"
    private const val ITEMS = ":items"

    fun packItem(id: String) = PACK_PREFIX + id
    fun packNameItem(id: String) = PACK_PREFIX + id + NAME
    fun packItemsItem(id: String) = PACK_PREFIX + id + ITEMS
    fun favoriteItem(id: String) = FAVORITE_PREFIX + id

    /** Gehört die Uhr [item] zum Sticker-Abgleich (und soll der Lückenfüller sie vergleichen)? */
    fun isItem(item: String): Boolean = item == ORDER || packOf(item) != null || favoriteOf(item) != null

    /** Paket-ID einer Uhr „stickerpack:<ID>[:name|:items]“; null = keine. */
    fun packOf(item: String): String? {
        if (!item.startsWith(PACK_PREFIX)) return null
        val id = item.removePrefix(PACK_PREFIX).removeSuffix(NAME).removeSuffix(ITEMS)
        return id.takeIf { StickerPacks.validPackId(it) }
    }

    /** Sticker-ID einer Uhr „stickerfav:<ID>“; null = keine. */
    fun favoriteOf(item: String): String? = item.removePrefix(FAVORITE_PREFIX).takeIf { item.startsWith(FAVORITE_PREFIX) && Stickers.isId(it) }

    /** Sticker-IDs eines Eintrags: gültig, ohne doppelte, höchstens [Stickers.MAX_PER_PACK]. */
    fun cleanItems(items: List<String>): List<String> =
        items.asSequence().map { it.lowercase() }.filter { Stickers.isId(it) }.distinct().take(Stickers.MAX_PER_PACK).toList()

    /** Ein Paket auf diesem Gerät. */
    data class LocalPack(val id: String, val name: String, val publisher: String?, val items: List<String>)

    /** Was ein Paket-Eintrag hier ändert. */
    data class PackUpdate(
        val id: String,
        /** Paket hier löschen. */
        val delete: Boolean = false,
        /** Paket hier anlegen (mit [name], [publisher], [items]). */
        val create: Boolean = false,
        /** Neuer Name bzw. Ersteller (nur mit [rename]). */
        val rename: Boolean = false,
        val name: String? = null,
        val publisher: String? = null,
        /** Neue Sticker-Liste; null = bleibt. */
        val items: List<String>? = null,
        /** Uhren, die jetzt gelten. */
        val clocks: Map<String, Long> = emptyMap(),
        /** Zusammengeführt mit mehr als im Eintrag: mit neuer Uhr an die anderen eigenen Geräte zurückschicken. */
        val echo: Boolean = false,
        /** Hier später gelöscht als dort (wieder) angelegt: das Löschen an die anderen zurückschicken. */
        val echoDelete: Boolean = false,
    ) {
        val changes: Boolean get() = delete || create || rename || items != null
    }

    /**
     * Paket-Eintrag [e] auf das Paket hier ([local], null = gibt es hier nicht) anwenden; [merge] = Erstabgleich. null = nichts
     * zu tun (unbekannt, schon bekannt oder überholt).
     */
    suspend fun applyPack(e: OwnStickerPack, local: LocalPack?, clocks: OwnClocks, merge: Boolean): PackUpdate? {
        if (!StickerPacks.validPackId(e.id)) return null
        val existence = clocks.get(packItem(e.id))
        if (e.deleted) {
            if (merge || !LogicalClock.wins(e.at, existence)) return null
            return PackUpdate(e.id, delete = local != null, clocks = mapOf(packItem(e.id) to e.at))
        }
        val items = e.items?.let(::cleanItems)
        val name = Stickers.clip(e.name, Stickers.MAX_NAME)
        val publisher = Stickers.clip(e.publisher, Stickers.MAX_NAME)
        if (local == null) {
            // Hier gelöscht, und zwar nach dem (letzten) Anlegen dort: bleibt gelöscht – das Löschen geht zurück.
            if (existence != null && !LogicalClock.wins(e.at, existence)) return PackUpdate(e.id, echoDelete = true)
            val clocksNow = buildMap {
                put(packItem(e.id), e.at)
                if (e.nameAt > 0) put(packNameItem(e.id), e.nameAt)
                if (e.itemsAt > 0) put(packItemsItem(e.id), e.itemsAt)
            }.filterValues { it > 0 }
            return PackUpdate(e.id, create = true, name = name, publisher = publisher, items = items.orEmpty(), clocks = clocksNow)
        }
        val clocksNow = LinkedHashMap<String, Long>()
        if (e.at > 0 && LogicalClock.wins(e.at, existence)) clocksNow[packItem(e.id)] = e.at
        // Name: im Erstabgleich bleibt der eigene; sonst gewinnt der neuere.
        var rename = false
        if (!merge && name != null) {
            val stored = clocks.get(packNameItem(e.id))
            if (LogicalClock.wins(e.nameAt, stored)) {
                if (e.nameAt > 0) clocksNow[packNameItem(e.id)] = e.nameAt
                rename = name != local.name || publisher != local.publisher
            }
        }
        var newItems: List<String>? = null
        var echo = false
        if (items != null) {
            if (merge) {
                val merged = mergeItems(items, local.items)
                if (merged != local.items) newItems = merged
                echo = merged != items
            } else if (LogicalClock.wins(e.itemsAt, clocks.get(packItemsItem(e.id)))) {
                if (e.itemsAt > 0) clocksNow[packItemsItem(e.id)] = e.itemsAt
                if (items != local.items) newItems = items
            }
        }
        val update = PackUpdate(e.id, rename = rename, name = name.takeIf { rename }, publisher = publisher.takeIf { rename }, items = newItems, clocks = clocksNow, echo = echo)
        return update.takeIf { it.changes || it.echo || it.clocks.isNotEmpty() }
    }

    /**
     * Sticker eines Pakets aus zwei Geräten zusammenführen: die Reihenfolge von [incoming], dahinter, was nur [local] hat (in
     * seiner Reihenfolge) – höchstens [Stickers.MAX_PER_PACK].
     */
    fun mergeItems(incoming: List<String>, local: List<String>): List<String> =
        (incoming + local.filter { it !in incoming }).distinct().take(Stickers.MAX_PER_PACK)

    /**
     * Reihenfolge der Pakete nach [order] (dort genannte zuerst, in dieser Reihenfolge; die übrigen dahinter, wie sie standen).
     * [local] = Pakete hier in ihrer Reihenfolge.
     */
    fun applyOrder(order: List<String>, local: List<String>): List<String> {
        val known = local.toSet()
        val first = order.filter { it in known }.distinct()
        return first + local.filter { it !in first }
    }

    /** Favorit-Eintrag [f]: neuer Stand (Favorit seit [OwnStickerFavorite.at] bzw. 0) oder null (überholt, ungültige ID). */
    suspend fun applyFavorite(f: OwnStickerFavorite, clocks: OwnClocks): Long? {
        if (!Stickers.isId(f.id) || f.at <= 0) return null
        if (!LogicalClock.wins(f.at, clocks.get(favoriteItem(f.id)))) return null
        return if (f.favorite) f.at else 0L
    }
}
