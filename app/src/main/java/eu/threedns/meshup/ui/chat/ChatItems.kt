package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.data.db.ThreadSummaryRow
import eu.threedns.meshup.ui.components.Format
import java.util.TimeZone

/** Einträge der Chatliste (von neu nach alt): Nachrichten bzw. Alben, Datums-Chips, „ungelesen“-Trenner, Hinweis oben. */
internal sealed interface ChatItem {
    val key: String

    /** Art für die LazyColumn (contentType): Gleiches wird wiederverwendet, ein Foto nicht aus einer Textblase gebaut. */
    val contentType: Any

    /**
     * Eine Nachricht – oder ein Album ([album] = alle Teile, zeitlich; [row] trägt Zeit und Status). [thread] = Zusammenfassung des
     * Threads, dessen Wurzel sie ist (data.Threads) – steht wie bei Element unter der Blase; null = keiner.
     *
     * Gruppe ([ChatItems.CLUSTER_GAP_MS]): [first] = oberste Blase (darüber mehr Abstand, außen runde Ecken), [last] = unterste
     * (Zeit und Häkchen darunter, in Gruppen das Profilbild daneben). [showSender] = Name darüber (nur bei neuem Absender).
     */
    data class Msg(
        val row: MessageRow,
        val first: Boolean,
        val showSender: Boolean,
        val album: List<MessageRow>? = null,
        val thread: ThreadSummaryRow? = null,
        val last: Boolean = true,
        /**
         * Schlüssel in der Liste: in Netz-Chats die Kennung der Sendung (netTxn, die ursprüngliche ID) – bestätigt die Bridge,
         * bekommt die Nachricht eine neue ID (Networks.rekey), die Zeile bleibt aber dieselbe (sonst blendete sie kurz aus und
         * wieder ein). Sonst die ID. Eindeutig macht ihn [ChatItems.build].
         */
        val listKey: String = row.message.id,
    ) : ChatItem {
        override val key get() = listKey

        /**
         * Alle Nachrichten des Eintrags – ein Album wird als Ganzes ausgewählt, weitergeleitet und gelöscht. Einmal angelegt
         * (kein Getter): Die Aktionen der Blase fassen die Liste, eine neue je Zusammensetzung machte jede Blase „anders“.
         */
        val ids: List<String> = album?.map { it.message.id } ?: listOf(row.message.id)

        override val contentType: Any = ChatItems.messageType(row.message, album != null)

        /** Gehört die Nachricht [id] zu diesem Eintrag (auch als Teil des Albums)? */
        fun has(id: String?): Boolean = row.message.id == id || album?.any { it.message.id == id } == true
    }

    data class Day(val time: Long) : ChatItem {
        override val key get() = "day-$time"
        override val contentType: Any get() = ChatItems.TYPE_DAY
    }

    data class Unread(val count: Int) : ChatItem {
        override val key get() = "unread"
        override val contentType: Any get() = ChatItems.TYPE_UNREAD
    }

    data object Encryption : ChatItem {
        override val key get() = "e2e"
        override val contentType: Any get() = ChatItems.TYPE_ENCRYPTION
    }

    /** Thread-Ansicht: Trenner „N Antworten“ unter der Wurzel. */
    data class ThreadHeader(val count: Int) : ChatItem {
        override val key get() = "thread-header"
        override val contentType: Any get() = ChatItems.TYPE_THREAD_HEADER
    }

    /** Thread-Ansicht: Die Wurzel liegt hier nicht (älter als der Verlauf) – „Ursprüngliche Nachricht nicht verfügbar“. */
    data object ThreadRootMissing : ChatItem {
        override val key get() = "thread-root-missing"
        override val contentType: Any get() = ChatItems.TYPE_THREAD_ROOT
    }
}

/** Aufbau der Chatliste aus den geladenen Nachrichten – ohne Compose, damit er auch abseits des Hauptthreads laufen kann. */
internal object ChatItems {
    const val TYPE_DAY = -1
    const val TYPE_UNREAD = -2
    const val TYPE_ENCRYPTION = -3
    const val TYPE_THREAD_HEADER = -4
    const val TYPE_THREAD_ROOT = -5

    /**
     * Höchstens so weit auseinander bilden Nachrichten desselben Absenders eine Gruppe (eng gestapelte Blasen, Zeit nur unter
     * der letzten) – sonst stünde unter der Gruppe eine Zeit, die für die oberen Nachrichten nicht stimmt.
     */
    const val CLUSTER_GAP_MS = 3 * 60_000L

    /** Ab so vielen Nachrichten wird die Liste im Hintergrund gebaut (Dispatchers.Default) statt in der Zusammensetzung. */
    const val BACKGROUND_FROM = 600

    /**
     * contentType einer Nachricht: die Art ([MessageKind]) und was die Blase sonst ganz anders macht – Album, Videonotiz,
     * Datei mit Vorschaubild (Foto/Video statt Dokumentzeile), Linkvorschau, gelöscht.
     */
    fun messageType(m: MessageEntity, album: Boolean): Int {
        var flags = 0
        if (album) flags = flags or 1
        if (m.deleted) flags = flags or 2
        if (m.videoNote) flags = flags or 4
        if (m.kind == MessageKind.FILE && m.mediaPath != null) flags = flags or 8
        if (m.linkUrl != null) flags = flags or 16
        return m.kind * 32 + flags
    }

    /**
     * Liste von neu nach alt (reverseLayout): Datums-Chips und Trenner stehen *nach* der Nachricht. Der Trenner
     * „[unreadAtOpen] ungelesene Nachrichten“ steht über [firstUnreadId], der ältesten beim Öffnen ungelesenen.
     *
     * Einträge aus [previous], die sich nicht geändert haben, kommen unverändert (dasselbe Objekt) zurück – so erkennt Compose
     * sie auch ohne Vergleich als gleich und lässt ihre Blasen stehen. Tage werden über [Format.epochDay] verglichen.
     *
     * Threads (data.Threads): [threads] = Zusammenfassungen je Wurzel, die unter ihren Blasen stehen (Haupt-Timeline). In der
     * Thread-Ansicht ([threadRoot]) steht die Wurzel oben, darunter der Trenner „N Antworten“ ([ChatItem.ThreadHeader]) – fehlt sie
     * (älter als der Verlauf), sobald alles geladen ist, „Ursprüngliche Nachricht nicht verfügbar“; kein Hinweis zur Verschlüsselung.
     */
    fun build(
        rows: List<MessageRow>,
        isGroup: Boolean,
        unreadAtOpen: Int,
        firstUnreadId: String?,
        complete: Boolean,
        previous: List<ChatItem> = emptyList(),
        zone: TimeZone = TimeZone.getDefault(),
        threads: Map<String, ThreadSummaryRow> = emptyMap(),
        threadRoot: String? = null,
    ): List<ChatItem> {
        val reuse = if (previous.isEmpty()) emptyMap() else HashMap<String, ChatItem.Msg>(previous.size * 2).also { map ->
            for (item in previous) if (item is ChatItem.Msg) map[item.row.message.id] = item
        }
        // Schlüssel der Liste, jeder nur einmal (eine Kennung, die zweimal vorkäme, fiele auf die eindeutige ID zurück).
        val usedKeys = HashSet<String>(rows.size * 2)
        val out = ArrayList<ChatItem>(rows.size + 16)
        // Tag je Zeile nur einmal ausrechnen (jede Zeile ist einmal „diese“ und einmal „die ältere“).
        val days = LongArray(rows.size) { Format.epochDay(rows[it].message.timestamp, zone) }
        var i = 0
        while (i < rows.size) {
            // Album: aufeinanderfolgende Teile (die Liste läuft von neu nach alt) werden ein Eintrag.
            var j = i
            if (albumCandidate(rows[i])) {
                val head = rows[i].message
                while (j + 1 < rows.size && albumCandidate(rows[j + 1]) &&
                    rows[j + 1].message.let { it.albumId == head.albumId && it.senderKey == head.senderKey && it.outgoing == head.outgoing }
                ) {
                    j++
                }
            }
            val album = if (j > i) rows.subList(i, j + 1).asReversed().toList() else null
            val m = rows[j].message
            val older = rows.getOrNull(j + 1)?.message
            val newDay = older == null || days[j + 1] != days[j]
            // Die Wurzel eines Threads steht über dem Trenner „N Antworten“ – die erste Antwort gehört nicht zu ihrer Gruppe.
            val sameSenderAsOlder = !newDay && groupable(older) && groupable(m) && older.senderKey == m.senderKey && older.outgoing == m.outgoing &&
                older.id != threadRoot
            val row = if (album != null) albumMetaRow(album) else rows[i]
            // Über der ältesten ungelesenen Nachricht steht der Trenner – dort endet die Gruppe ebenso.
            val unreadHere = (i..j).any { rows[it].message.id == firstUnreadId }
            val first = !sameSenderAsOlder || m.timestamp - older.timestamp > CLUSTER_GAP_MS || unreadHere
            // Die neuere Nachricht (Liste von neu nach alt) setzt die Gruppe fort? Beim Album zählt sein neuester Teil.
            val newest = rows[i].message
            val newer = rows.getOrNull(i - 1)?.message
            val last = !(
                newer != null && days[i - 1] == days[i] && groupable(newer) && groupable(newest) &&
                    newer.senderKey == newest.senderKey && newer.outgoing == newest.outgoing && newest.id != threadRoot &&
                    newer.timestamp - newest.timestamp <= CLUSTER_GAP_MS && newer.id != firstUnreadId
                )
            val showSender = isGroup && !m.outgoing && !sameSenderAsOlder
            // Zusammenfassung (nur in der Haupt-Timeline): beim Album die des Teils, der Wurzel ist.
            val thread = if (threadRoot != null || threads.isEmpty()) null else (album?.firstNotNullOfOrNull { threads[it.message.id] } ?: threads[row.message.id])
            val before = reuse[row.message.id]
            val txn = row.message.netTxn
            val listKey = when {
                txn != null && usedKeys.add(txn) -> txn
                usedKeys.add(row.message.id) -> row.message.id
                // Die ID ist schon die Kennung einer anderen Zeile (Sendung und Bestätigung zugleich in der Liste).
                else -> ("#" + row.message.id).also { usedKeys.add(it) }
            }
            // Noch ohne Antworten (gerade „Im Thread antworten“): kein „0 Antworten“.
            if (row.message.id == threadRoot && rows.size > 1) out += ChatItem.ThreadHeader(rows.size - 1)
            out += if (before != null && before.first == first && before.last == last && before.showSender == showSender && before.row == row &&
                before.album == album && before.thread == thread && before.listKey == listKey
            ) {
                before
            } else {
                ChatItem.Msg(row, first = first, showSender = showSender, album = album, thread = thread, last = last, listKey = listKey)
            }
            if (unreadHere) out += ChatItem.Unread(unreadAtOpen)
            if (newDay && (older != null || complete)) out += ChatItem.Day(m.timestamp)
            i = j + 1
        }
        if (threadRoot != null) {
            // Wurzel unbekannt: Die Antworten bilden trotzdem den Thread, oben der Platzhalter.
            if (complete && rows.none { it.message.id == threadRoot }) {
                out += ChatItem.ThreadHeader(rows.size)
                out += ChatItem.ThreadRootMissing
            }
        } else if (complete) {
            out += ChatItem.Encryption
        }
        return out
    }

    private fun groupable(x: MessageEntity?): Boolean = x != null && x.kind != MessageKind.SYSTEM && x.kind != MessageKind.CALL
}
