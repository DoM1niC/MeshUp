package eu.threedns.meshup.devices

import eu.threedns.meshup.data.AccountSync
import eu.threedns.meshup.data.AppSettings
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.mesh.protocol.Payload

/**
 * Logische Uhren der abgeglichenen Werte (in der App die Tabelle own_clocks, in Tests der RAM). Namen siehe [OwnStateRules].
 */
interface OwnClocks {
    suspend fun get(item: String): Long?
    suspend fun set(items: Collection<String>, at: Long)
}

/**
 * Mehrgeräte Phase 4: Regeln des Zustandsabgleichs ohne Android (Design „Abgleich der Geräte“). Je abgeglichenem Wert
 * gewinnt die letzte Änderung nach der logischen Uhr ([LogicalClock]) – auch wenn eine Geräteuhr falsch geht: Ein Gerät
 * gibt einer Änderung nie einen Zeitstempel unter dem letzten, den es für diesen Wert kennt (auch von den anderen). Alles
 * ist idempotent: Derselbe Abgleich zweimal ändert nichts, ein älterer nach einem neueren auch nicht.
 */
object OwnStateRules {
    const val SAVED = "saved"
    const val ALIAS = "alias"
    const val BLOCKED = "blocked"
    const val VERIFIED = "verified"
    const val PINNED = "pinned"
    const val MUTED = "muted"
    const val FAVORITE = "favorite"

    /** Chat gesperrt (data.ChatLocks). */
    const val LOCKED = "locked"

    /** Chat archiviert. */
    const val ARCHIVED = "archived"
    const val CLEARED = "cleared"
    const val TIMER = "timer"

    /** Uhr des eigenen Profils (Name, Info, Bilder). */
    const val PROFILE = "profile"

    fun contactItem(key: String, field: String) = "contact:$key:$field"
    fun chatItem(chat: String, field: String) = "chat:$chat:$field"
    fun settingItem(key: String) = "setting:$key"

    /** Kontakt nach einem Abgleich ([contact]) und die Uhren, die mit der Uhr des Ereignisses gelten ([items]). */
    class ContactUpdate(val contact: ContactEntity, val items: Set<String>)

    /**
     * Kontakt-Abgleich [e] auf [current] (null = hier unbekannt; dann neu mit seinem Namen) anwenden – nur die Felder, deren
     * Änderung neuer ist als die gespeicherte ([clock]). null = nichts gilt (schon bekannt oder überholt).
     */
    suspend fun applyContact(key: String, current: ContactEntity?, e: Payload.OwnContact, clock: OwnClocks, now: Long, maxName: Int): ContactUpdate? {
        val fields = buildList {
            if (e.saved != null) add(SAVED)
            if (e.alias != null) add(ALIAS)
            if (e.blocked != null) add(BLOCKED)
            if (e.verified != null) add(VERIFIED)
        }
        val won = fields.filter { LogicalClock.wins(e.at, clock.get(contactItem(key, it))) }.toSet()
        if (won.isEmpty()) return null
        val name = e.name.trim().take(maxName)
        var c = current ?: ContactEntity(key = key, name = name, createdAt = now)
        if (SAVED in won) c = c.copy(saved = e.saved!!)
        if (ALIAS in won) c = c.copy(alias = e.alias!!.trim().ifBlank { null }?.take(maxName))
        if (BLOCKED in won) c = c.copy(blocked = e.blocked!!)
        if (VERIFIED in won) c = c.copy(verified = e.verified!!)
        if (c.name.isBlank() && name.isNotBlank()) c = c.copy(name = name)
        return ContactUpdate(c, won.map { contactItem(key, it) }.toSet())
    }

    /** Was ein Chat-Abgleich ändert: Schalter (null = bleibt), ob geleert bzw. gelöscht wird, und die geltenden Uhren. */
    data class ChatUpdate(
        val pinned: Boolean?,
        val muted: Boolean?,
        val favorite: Boolean?,
        val clear: Boolean,
        val delete: Boolean,
        val items: Set<String>,
        /** Gesperrt bzw. entsperrt; null = bleibt. */
        val locked: Boolean? = null,
        /** Archiviert bzw. zurückgeholt; null = bleibt. */
        val archived: Boolean? = null,
    )

    /** Chat-Abgleich [e]: was davon gilt. null = nichts (schon bekannt oder überholt). */
    suspend fun chatUpdate(e: Payload.OwnChat, clock: OwnClocks): ChatUpdate? {
        suspend fun wins(field: String, set: Boolean) = set && LogicalClock.wins(e.at, clock.get(chatItem(e.chat, field)))
        val pinned = wins(PINNED, e.pinned != null)
        val muted = wins(MUTED, e.muted != null)
        val favorite = wins(FAVORITE, e.favorite != null)
        val locked = wins(LOCKED, e.locked != null)
        val archived = wins(ARCHIVED, e.archived != null)
        // Leeren ist eine Handlung, kein Wert: dasselbe (oder ein älteres) Leeren noch einmal bleibt ohne Wirkung.
        val clear = wins(CLEARED, e.cleared > 0)
        if (!pinned && !muted && !favorite && !locked && !archived && !clear) return null
        val items = buildSet {
            if (pinned) add(chatItem(e.chat, PINNED))
            if (muted) add(chatItem(e.chat, MUTED))
            if (favorite) add(chatItem(e.chat, FAVORITE))
            if (locked) add(chatItem(e.chat, LOCKED))
            if (archived) add(chatItem(e.chat, ARCHIVED))
            if (clear) add(chatItem(e.chat, CLEARED))
        }
        return ChatUpdate(
            pinned = e.pinned.takeIf { pinned },
            muted = e.muted.takeIf { muted },
            favorite = e.favorite.takeIf { favorite },
            clear = clear,
            delete = clear && e.deleted,
            items = items,
            locked = e.locked.takeIf { locked },
            archived = e.archived.takeIf { archived },
        )
    }

    /**
     * Bis wohin (lokale Zeit) ein anderswo geleerter Chat hier geleert wird: bis zur Nachricht [upToTimestamp], wie sie hier
     * steht – so bleibt, was danach kam, auch bei falsch gehender Uhr. Fehlt sie hier, bis zum Zeitpunkt des Leerens in der
     * Uhr des anderen Geräts, nie in die Zukunft.
     */
    fun clearCutoff(upToTimestamp: Long?, cleared: Long, now: Long): Long = upToTimestamp ?: minOf(cleared, now)
}

/**
 * Mehrgeräte Phase 4: ausgehende Abgleich-Ereignisse mit logischer Uhr. Ohne weitere eigene Geräte ([hasOthers]) entsteht
 * nichts – kein Umschlag, keine Uhr: Wer nur ein Gerät hat, merkt vom Abgleich nichts.
 */
class OwnEvents(
    private val clocks: OwnClocks,
    private val hasOthers: () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** Zeitstempel einer Änderung an [items] – nie früher als die letzte bekannte – und gleich gespeichert. */
    private suspend fun stamp(items: Collection<String>): Long {
        val at = LogicalClock.next(now(), items.mapNotNull { clocks.get(it) }.maxOrNull())
        clocks.set(items, at)
        return at
    }

    /** Kontakt [key] hier geändert (nur die gesetzten Felder; [alias] "" = entfernt). */
    suspend fun contact(key: String, name: String, saved: Boolean? = null, alias: String? = null, blocked: Boolean? = null, verified: Boolean? = null): Payload.OwnContact? {
        if (!hasOthers()) return null
        val fields = buildList {
            if (saved != null) add(OwnStateRules.SAVED)
            if (alias != null) add(OwnStateRules.ALIAS)
            if (blocked != null) add(OwnStateRules.BLOCKED)
            if (verified != null) add(OwnStateRules.VERIFIED)
        }
        if (fields.isEmpty()) return null
        val at = stamp(fields.map { OwnStateRules.contactItem(key, it) })
        return Payload.OwnContact(key, at, saved = saved, alias = alias, blocked = blocked, verified = verified, name = name)
    }

    /** Schalter eines Chats hier geändert (nur die gesetzten). */
    suspend fun chat(
        chat: String,
        pinned: Boolean? = null,
        muted: Boolean? = null,
        favorite: Boolean? = null,
        locked: Boolean? = null,
        archived: Boolean? = null,
    ): Payload.OwnChat? {
        if (!hasOthers()) return null
        val fields = buildList {
            if (pinned != null) add(OwnStateRules.PINNED)
            if (muted != null) add(OwnStateRules.MUTED)
            if (favorite != null) add(OwnStateRules.FAVORITE)
            if (locked != null) add(OwnStateRules.LOCKED)
            if (archived != null) add(OwnStateRules.ARCHIVED)
        }
        if (fields.isEmpty()) return null
        val at = stamp(fields.map { OwnStateRules.chatItem(chat, it) })
        return Payload.OwnChat(chat, at, pinned = pinned, muted = muted, favorite = favorite, locked = locked, archived = archived)
    }

    /** Chat hier geleert bzw. gelöscht ([deleted]); [upTo] = neueste Nachricht, die auch die anderen Geräte haben. */
    suspend fun cleared(chat: String, upTo: String?, deleted: Boolean): Payload.OwnChat? {
        if (!hasOthers()) return null
        val at = stamp(listOf(OwnStateRules.chatItem(chat, OwnStateRules.CLEARED)))
        return Payload.OwnChat(chat, at, cleared = at, upTo = upTo, deleted = deleted)
    }

    /** Nachrichtendauer eines Chats hier umgestellt: Uhr für ChatTimer.at; 0 ohne weitere Geräte (dieselben Bytes wie bisher). */
    suspend fun timer(chat: String): Long = if (!hasOthers()) 0 else stamp(listOf(OwnStateRules.chatItem(chat, OwnStateRules.TIMER)))

    /** Konto-Einstellungen [keys] hier geändert ([s] = neuer Stand). */
    suspend fun settings(s: AppSettings, keys: Collection<String>): Payload.OwnSettings? {
        if (!hasOthers()) return null
        val synced = keys.filter { AccountSync.isSynced(it) }.distinct()
        if (synced.isEmpty()) return null
        val at = synced.associateWith { stamp(listOf(OwnStateRules.settingItem(it))) }
        return Payload.OwnSettings(AccountSync.entries(s, synced) { at.getValue(it) }).takeIf { it.entries.isNotEmpty() }
    }

    /** Eigenes Profil hier geändert: Uhr für Profile.version im Abgleich; null ohne weitere Geräte. */
    suspend fun profile(): Long? = if (!hasOthers()) null else stamp(listOf(OwnStateRules.PROFILE))
}

/**
 * Mehrgeräte Phase 4: Abgleich-Zustand einer Nachricht, die hier noch fehlt (Tabelle own_pending). Der Abgleich ist
 * schneller als die Nachricht, wenn sie über einen anderen Weg kommt: „gelesen“ auf dem einen Gerät, bevor das andere sie
 * hat. Kommt sie dann, gilt der Zustand sofort – keine Benachrichtigung für Gelesenes, nichts für Gelöschtes.
 */
object OwnPending {
    /** Auf einem anderen eigenen Gerät gelesen. */
    const val READ = 1

    /** Dort abgespielt bzw. „Einmal ansehen“ geöffnet. */
    const val OPENED = 2

    /** Dort „für mich“ gelöscht (auch beim Leeren eines Chats). */
    const val DELETED = 3

    /** Eigene Nachricht: Zustellstand bei einem Empfänger, bevor ihr Abgleich hier ist. */
    const val DELIVERED_TO = 4
    const val READ_BY = 5
    const val OPENED_BY = 6

    /** So lange wie ein Umschlag unterwegs sein kann. */
    const val TTL_MS = 14 * 24 * 3600_000L

    /**
     * Phase 5b: „für mich gelöscht“ ([DELETED]) bleibt länger – so lange, wie der Lückenfüller zurückschaut (GapRules), damit
     * er Gelöschtes nicht von einem anderen eigenen Gerät zurückbringt.
     */
    const val DELETED_TTL_MS = 100 * 24 * 3600_000L

    /** Was mit einer ankommenden Nachricht geschieht: verwerfen, schon gelesen, schon geöffnet bzw. abgespielt. */
    data class Arrival(val drop: Boolean, val read: Boolean, val opened: Boolean) {
        val any get() = drop || read || opened
    }

    fun arrival(kinds: Collection<Int>): Arrival =
        Arrival(drop = DELETED in kinds, read = READ in kinds || OPENED in kinds, opened = OPENED in kinds)

    val NONE = Arrival(drop = false, read = false, opened = false)
}

/**
 * Mehrgeräte Phase 4: Zustellquittungen eigener Nachrichten sammeln, bevor sie an die anderen eigenen Geräte gehen
 * (Payload.OwnReceipts) – eine Gruppennachricht an zehn Mitglieder bringt zehn Quittungen, abgeglichen wird einmal.
 */
class OwnReceiptBatch(private val maxIds: Int = MAX_IDS, private val maxRecipients: Int = MAX_RECIPIENTS) {
    private val delivered = LinkedHashMap<String, LinkedHashSet<String>>()

    /** Nachricht [messageId] ist bei [recipient] angekommen. true = erste im Stapel (dann das Senden einplanen). */
    @Synchronized
    fun add(messageId: String, recipient: String): Boolean {
        val first = delivered.isEmpty()
        delivered.getOrPut(recipient) { LinkedHashSet() }.add(messageId)
        return first
    }

    /**
     * Gesammeltes als Zustellstände mit Zeitpunkt [at] – höchstens [maxRecipients] Empfänger mit je [maxIds] Nachrichten
     * (passt sicher in einen Umschlag); der Rest bleibt für den nächsten Umschlag ([isEmpty]).
     */
    @Synchronized
    fun drain(at: Long): List<Payload.OwnReceipt> {
        val list = mutableListOf<Payload.OwnReceipt>()
        val it = delivered.entries.iterator()
        while (it.hasNext() && list.size < maxRecipients) {
            val (recipient, ids) = it.next()
            val take = ids.take(maxIds)
            list += Payload.OwnReceipt(take, recipient, delivered = at)
            ids.removeAll(take.toSet())
            if (ids.isEmpty()) it.remove()
        }
        return list
    }

    @Synchronized
    fun isEmpty(): Boolean = delivered.isEmpty()

    companion object {
        /** Je Umschlag höchstens so viele Empfänger mit je so vielen Nachrichten – rund 200 KB, weit unter der Grenze. */
        const val MAX_RECIPIENTS = 50
        const val MAX_IDS = 100
    }
}
