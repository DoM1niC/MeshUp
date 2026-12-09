package eu.threedns.meshup.data

import android.util.Log
import androidx.room3.withWriteTransaction
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ChatListEntity
import eu.threedns.meshup.data.db.ChatListMemberEntity
import eu.threedns.meshup.data.db.OwnClockEntity
import eu.threedns.meshup.devices.ChatFilterOrder
import eu.threedns.meshup.devices.ChatListSync
import eu.threedns.meshup.devices.DeviceLists
import eu.threedns.meshup.devices.ItemMerge
import eu.threedns.meshup.devices.LogicalClock
import eu.threedns.meshup.mesh.protocol.OwnClockInfo
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * „Eigene Listen“ der Chatliste wie „Neue Liste“ bei WhatsApp – nur in MeshUp (nie in einem Netz), aber auf allen eigenen
 * Handys und am Computer gleich: Name, Emoji, Farbe und die Chats darin (Einzelchats, Gruppen, Broadcast-Listen, Netz-Chats).
 * Ein Chat kann in mehreren Listen sein; ein gelöschter Chat fällt aus allen (ChatRepository.deleteChat). Die Chatliste trägt
 * die Listen je Chat (ChatListRow.listIds), die Chips kommen aus [lists].
 *
 * Abgleich: Jede Änderung geht vollständig an die anderen eigenen Geräte ([Payload.OwnChatList] im Abgleich-Kanal), die Uhren je
 * Eintrag stehen in own_clocks (`list:<ID>:…`, Regeln in devices.ChatListSync) – so bringt auch der Lückenfüller (Phase 5b,
 * data.OwnGapStore) nach, was ein Gerät verpasst hat. Beim Koppeln kommen Tabellen und Uhren mit dem Schnappschuss. Ohne weitere
 * eigene Geräte entsteht nichts – kein Umschlag, keine Uhr.
 *
 * Filter-Chips: Die Listen stehen mit „Ungelesen“, „Favoriten“, „Gruppen“ und den Netz-Chips (WhatsApp, Signal …) in einer
 * gemeinsamen Reihenfolge (devices.ChatFilterOrder – [filterOrder], [reorderFilters]); deren Zahlen und „ausgeblendet“ liegen in
 * den Konto-Einstellungen ([settings], abgeglichen über data.AccountSync), die der Listen wie bisher hier.
 */
class ChatLists(
    private val db: AppDatabase,
    private val outbox: Outbox,
    private val devices: DeviceLists,
    /** Konto-Einstellungen mit Reihenfolge und „ausgeblendet“ der eingebauten Filter und Netze; null = keine (Tests). */
    private val settings: SettingsRepository? = null,
) {
    private val dao = db.chatLists()
    private val own = db.ownState()
    private val lock = Mutex()

    /** Die Listen der Chips (ohne gelöschte), in ihrer Reihenfolge. */
    val lists: Flow<List<ChatListEntity>> = dao.observe()

    /** Alle Zuordnungen Liste → Chat der nicht gelöschten Listen. */
    val members: Flow<List<ChatListMemberEntity>> = dao.observeMembers()

    /** Netze, in denen es Chats gibt – nur sie haben einen Chip (wie die Chatliste, ui.home.HomeViewModel.chatNetworks). */
    val networks: Flow<List<String>> = db.net().observeChatNetworks().distinctUntilChanged()

    private val fixedPositions: Flow<Map<String, Long>> =
        settings?.settings?.map { it.chatFilterPositions }?.distinctUntilChanged() ?: flowOf(emptyMap())

    /**
     * Alle sortierbaren Filter-Chips in ihrer Reihenfolge – eingebaute („@unread“ …), Netze mit Chats („@net:whatsapp“ …) und
     * eigene Listen (ID), ausgeblendete eingeschlossen (devices.ChatFilterOrder.order).
     */
    val filterOrder: Flow<List<String>> =
        combine(lists, fixedPositions, networks) { l, p, n -> ChatFilterOrder.order(l.map { it.id to it.position }, p, n) }

    /** Ausgeblendete Filter-Chips (eingebaute und Netze). */
    val hiddenFilters: Flow<Set<String>> = settings?.settings?.map { it.chatFiltersHidden }?.distinctUntilChanged() ?: flowOf(emptySet())

    /** Gibt es weitere eigene Geräte (ohne Computer)? Sonst gleicht nichts ab. */
    private fun hasOthers(): Boolean = devices.syncDevices().isNotEmpty()

    /** Liste [id] (null = gibt es nicht bzw. gelöscht). */
    suspend fun get(id: String): ChatListEntity? = dao.get(id)?.takeIf { !it.deleted }

    suspend fun all(): List<ChatListEntity> = dao.all()

    /** Chats in Liste [id] – auch solche, die es hier (noch) nicht gibt. */
    suspend fun chats(id: String): Set<String> = dao.chats(id).toSet()

    /** Neue Liste; null = Name leer bzw. schon [ChatListSync.MAX_LISTS] Listen. */
    suspend fun create(name: String, emoji: String?, color: String?, chats: Collection<String>): String? {
        val clean = ChatListSync.cleanName(name).takeIf { it.isNotEmpty() } ?: return null
        val id = UUID.randomUUID().toString()
        val payload = lock.withLock {
            // Ohne Grabsteine gelöschter Listen: Die bleiben für immer – mitgezählt ließe sich nach 200 je angelegten Listen
            // keine neue mehr anlegen.
            if (dao.countActive() >= ChatListSync.MAX_LISTS) return null
            val now = System.currentTimeMillis()
            // Hinter allen Chips – auch hinter einem eingebauten Filter oder Netz, das jemand ans Ende geschoben hat (Netze ohne
            // gespeicherte Zahl stehen ohnehin dahinter).
            val position = ChatFilterOrder.newPosition(now, dao.all().map { it.position }, settings?.chatFilterPositions().orEmpty())
            val state = ChatListSync.State(
                name = clean,
                emoji = ChatListSync.cleanEmoji(emoji).orEmpty(),
                color = ChatListSync.cleanColor(color),
                position = position,
                chats = chats.filter { ChatListSync.validChat(it) }.take(ChatListSync.MAX_CHATS).toCollection(LinkedHashSet()),
            )
            write(id, null, state, now)
            stamp(id, null, state, now)
        }
        Log.i(TAG, "Liste ${id.take(8)} angelegt (${chats.size} Chats)")
        payload?.let { send(it) }
        return id
    }

    /**
     * Liste [id] ändern: Name, Emoji ("" bzw. null = keins), Farbe und genau diese Chats. Mit [shown] kannte der Bildschirm nur
     * diese Chats (Computer ohne gesperrte, Chats, die es hier noch nicht gibt) – die übrigen bleiben darin. false = gibt es
     * nicht (mehr) bzw. Name leer.
     */
    suspend fun update(id: String, name: String, emoji: String?, color: String?, chats: Collection<String>, shown: Set<String>? = null): Boolean {
        val clean = ChatListSync.cleanName(name).takeIf { it.isNotEmpty() } ?: return false
        val payload = lock.withLock {
            val (entity, before) = current(id) ?: return false
            val wanted = if (shown != null) ChatListSync.keepHidden(before.chats, shown, chats) else chats.filter { ChatListSync.validChat(it) }.toSet()
            val state = before.copy(
                name = clean,
                emoji = ChatListSync.cleanEmoji(emoji).orEmpty(),
                color = ChatListSync.cleanColor(color),
                chats = wanted.take(ChatListSync.MAX_CHATS).toCollection(LinkedHashSet()),
            )
            if (state == before) return true
            write(id, before, state, entity.createdAt)
            stamp(id, before, state, entity.createdAt)
        }
        payload?.let { send(it) }
        return true
    }

    /** Chats [chats] in Liste [id] aufnehmen ([on]) bzw. herausnehmen. false = Liste gibt es nicht (mehr). */
    suspend fun setChats(id: String, chats: Collection<String>, on: Boolean): Boolean {
        val payload = lock.withLock {
            val (entity, before) = current(id) ?: return false
            val valid = chats.filter { ChatListSync.validChat(it) }
            val next = if (on) (before.chats + valid).take(ChatListSync.MAX_CHATS).toSet() else before.chats - valid.toSet()
            if (next == before.chats) return true
            val state = before.copy(chats = next)
            write(id, before, state, entity.createdAt)
            stamp(id, before, state, entity.createdAt)
        }
        payload?.let { send(it) }
        return true
    }

    /**
     * Reihenfolge der Chips („Listen ordnen“, am Computer „Nach links/rechts“): [order] = IDs in der gewünschten Reihenfolge
     * (fehlende bleiben dahinter, unbekannte fallen weg). Nur die Listen, deren Reihenfolge sich ändert, bekommen eine neue Zahl
     * (ChatListSync.reorder) und gehen an die anderen eigenen Geräte – meist nur die verschobene.
     */
    suspend fun reorder(order: List<String>) {
        val payloads = lock.withLock {
            val moves = ChatListSync.reorder(dao.all().map { it.id to it.position }, order)
            if (moves.isNotEmpty()) Log.i(TAG, "Listen neu geordnet (${moves.size} verschoben)")
            move(moves)
        }
        payloads.forEach { send(it) }
    }

    /**
     * Gemeinsame Reihenfolge der Filter-Chips („Listen ordnen“ mit „Ungelesen“, „Favoriten“, „Gruppen“ und den Netzen; am
     * Computer ab Stufe 54 „Nach links/rechts“ an jedem Chip, ab Stufe 55 auch an Netz-Chips): [order] = Schlüssel (eingebaute
     * „@unread“ …, Netze „@net:whatsapp“ … und IDs der Listen) in der gewünschten Reihenfolge; fehlende Listen und eingebaute
     * bleiben dahinter, fehlende Netze an ihrem Platz, unbekannte fallen weg. Verschobene Listen gehen wie bei [reorder] an die
     * anderen eigenen Geräte, verschobene eingebaute und Netze als Konto-Einstellung (data.AccountSync).
     */
    suspend fun reorderFilters(order: List<String>) {
        val payloads = lock.withLock {
            val stored = settings?.chatFilterPositions().orEmpty()
            val moves = ChatFilterOrder.reorder(dao.all().map { it.id to it.position }, stored, order, networks.first())
            if (moves.isEmpty()) return
            Log.i(TAG, "Filter-Chips neu geordnet (${moves.lists.size} Listen, ${moves.fixed.size} eingebaute bzw. Netze verschoben)")
            settings?.setChatFilterPositions(moves.fixed)
            move(moves.lists)
        }
        payloads.forEach { send(it) }
    }

    /**
     * Eingebauten Filter-Chip („@unread“ …) bzw. Netz-Chip („@net:whatsapp“) [filter] aus- bzw. einblenden – auf allen eigenen
     * Handys und am Computer. Beim Netz nur den Chip: Seine Chats bleiben unter „Alle“.
     */
    suspend fun setFilterHidden(filter: String, hidden: Boolean) {
        if (!ChatFilterOrder.isFixed(filter)) return
        settings?.setChatFilterHidden(filter, hidden)
    }

    /** Neue Reihenfolge [moves] (ID → Zahl) schreiben; liefert, was an die anderen eigenen Geräte geht. */
    private suspend fun move(moves: Map<String, Long>): List<Payload.OwnChatList> =
        moves.mapNotNull { (id, position) ->
            val (entity, before) = current(id) ?: return@mapNotNull null
            val state = before.copy(position = position)
            write(id, before, state, entity.createdAt)
            stamp(id, before, state, entity.createdAt)
        }

    /** Liste löschen (bleibt als Grabstein ohne Chats). false = gibt es nicht (mehr). */
    suspend fun delete(id: String): Boolean {
        val payload = lock.withLock {
            val (entity, before) = current(id) ?: return false
            val state = before.copy(deleted = true, chats = emptySet())
            write(id, before, state, entity.createdAt)
            stamp(id, before, state, entity.createdAt)
        }
        Log.i(TAG, "Liste ${id.take(8)} gelöscht")
        payload?.let { send(it) }
        return true
    }

    // ---------------------------------------------------------------- Von einem anderen eigenen Gerät

    /** Liste von einem anderen eigenen Gerät (schon geprüft: steht in der eigenen aktuellen Liste). */
    suspend fun apply(p: Payload.OwnChatList) {
        if (!ChatListSync.validId(p.id)) return
        val result = lock.withLock {
            val existing = dao.get(p.id)
            if (existing == null && !p.deleted && dao.countActive() >= ChatListSync.MAX_LISTS) return
            val local = existing?.let { stateOf(it, dao.chats(it.id).toSet()) }
            val name = ChatListSync.cleanName(p.name).ifEmpty { local?.name.orEmpty() }
            if (name.isEmpty() && !p.deleted) return
            val remote = ChatListSync.State(
                name = name,
                emoji = ChatListSync.cleanEmoji(p.emoji).orEmpty(),
                color = ChatListSync.cleanColor(p.color),
                position = p.position,
                deleted = p.deleted,
                chats = if (p.deleted) emptySet() else p.chats.asSequence().filter { ChatListSync.validChat(it) }.take(ChatListSync.MAX_CHATS).toCollection(LinkedHashSet()),
            )
            val remoteClocks = ItemMerge.clocksOf(p.clocks, ChatListSync::validItem, ChatListSync.MAX_CLOCKS)
            val merge = ChatListSync.merge(local, clocksOf(p.id), remote, remoteClocks)
            if (local != null && merge.changed.isEmpty() && merge.state == local) {
                saveClocks(p.id, merge.clocks)
                return
            }
            val now = System.currentTimeMillis()
            write(p.id, local, merge.state, existing?.createdAt ?: p.createdAt.takeIf { it in 1..now } ?: now)
            saveClocks(p.id, merge.clocks)
            merge
        }
        Log.i(TAG, "Liste ${p.id.take(8)} von einem anderen Gerät: ${if (result.state.deleted) "gelöscht" else "${result.changed.size} Änderung(en), ${result.state.chats.size} Chats"}")
    }

    /** Phase 5b: Abgleich-Ereignisse zu den Uhren [items] (Lückenfüller) – die Listen, wie sie hier stehen. */
    suspend fun events(items: Collection<String>): List<Payload.OwnChatList> = lock.withLock {
        items.mapNotNull { ChatListSync.parseClock(it)?.first }.distinct().mapNotNull { id ->
            val entity = dao.get(id) ?: return@mapNotNull null
            payloadOf(entity, stateOf(entity, dao.chats(id).toSet()), clocksOf(id))
        }
    }

    // ---------------------------------------------------------------- Bausteine

    private suspend fun current(id: String): Pair<ChatListEntity, ChatListSync.State>? {
        val entity = dao.get(id)?.takeIf { !it.deleted } ?: return null
        return entity to stateOf(entity, dao.chats(id).toSet())
    }

    private fun stateOf(e: ChatListEntity, chats: Set<String>) = ChatListSync.State(
        name = e.name,
        emoji = e.emoji.orEmpty(),
        color = e.color,
        position = e.position,
        deleted = e.deleted,
        chats = if (e.deleted) emptySet() else chats,
    )

    /** Stand [after] (vorher [before]) in die Datenbank – Liste und die geänderten Zuordnungen in einem Zug. */
    private suspend fun write(id: String, before: ChatListSync.State?, after: ChatListSync.State, createdAt: Long) {
        val now = System.currentTimeMillis()
        val old = before?.chats.orEmpty()
        db.withWriteTransaction {
            dao.upsert(ChatListEntity(id, after.name, after.emoji.ifEmpty { null }, after.color, after.position, createdAt, after.deleted))
            if (after.deleted) {
                dao.clearMembers(id)
            } else {
                (old - after.chats).chunked(SQL_CHUNK).forEach { dao.removeMembers(id, it) }
                dao.addMembers((after.chats - old).map { ChatListMemberEntity(id, it, now) })
            }
        }
    }

    /**
     * Hier geändert: neue Uhr für die geänderten Einträge (nie früher als die letzte bekannte), dann der ganze Stand für die
     * anderen eigenen Geräte. Ohne weitere eigene Geräte nichts (null).
     */
    private suspend fun stamp(id: String, before: ChatListSync.State?, after: ChatListSync.State, createdAt: Long): Payload.OwnChatList? {
        if (!hasOthers()) return null
        val changed = ChatListSync.changedItems(before, after)
        val known = clocksOf(id)
        if (changed.isNotEmpty()) {
            val at = LogicalClock.next(System.currentTimeMillis(), changed.mapNotNull { known[it] }.maxOrNull())
            saveClocks(id, changed.associateWith { at })
        }
        val entity = ChatListEntity(id, after.name, after.emoji.ifEmpty { null }, after.color, after.position, createdAt, after.deleted)
        return payloadOf(entity, after, clocksOf(id))
    }

    private fun payloadOf(e: ChatListEntity, state: ChatListSync.State, clocks: Map<String, Long>) = Payload.OwnChatList(
        id = e.id,
        name = state.name,
        emoji = state.emoji,
        color = state.color,
        position = state.position,
        chats = state.chats.toList(),
        deleted = state.deleted,
        clocks = ChatListSync.ordered(state, clocks).map { (item, at) -> OwnClockInfo(item, at) },
        createdAt = e.createdAt,
    )

    /** Uhren der Liste [id] (Einträge ohne Präfix). */
    private suspend fun clocksOf(id: String): Map<String, Long> {
        val prefix = ChatListSync.clockPrefix(id)
        return own.clocksWithPrefix(prefix).mapNotNull { row -> row.item.removePrefix(prefix).takeIf { ChatListSync.validItem(it) }?.let { it to row.at } }.toMap()
    }

    private suspend fun saveClocks(id: String, clocks: Map<String, Long>) {
        if (clocks.isEmpty()) return
        own.setClocks(clocks.map { (item, at) -> OwnClockEntity(ChatListSync.clockItem(id, item), at) })
    }

    private suspend fun send(payload: Payload.OwnChatList) {
        val ids = runCatching { outbox.syncOwn(null, payload) }
            .onFailure { Log.w(TAG, "Liste ${payload.id.take(8)} nicht versiegelt: ${it.message}") }
            .getOrDefault(emptyList())
        outbox.announce(ids)
    }

    private companion object {
        const val TAG = "ChatLists"
        const val SQL_CHUNK = 500
    }
}
