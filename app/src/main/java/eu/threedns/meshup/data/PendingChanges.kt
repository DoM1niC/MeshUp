package eu.threedns.meshup.data

import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.util.Mentions
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * „Für alle gelöscht“ und Bearbeitungen, die vor ihrer Nachricht ankommen – etwa wenn die Nachricht über einen Umweg
 * (Weiterreichen, Postfach) kommt, die Änderung aber direkt. Früher verworfen: Eine gelöschte Nachricht erschien danach doch
 * noch, eine bearbeitete blieb in der alten Fassung. Jetzt gemerkt, bis die Nachricht eintrifft, höchstens [maxAgeMs] lang und
 * höchstens [maxEntries] Stück, davon [maxPerSender] je Absender (die ältesten fallen zuerst heraus). Auch der Text wartender
 * Bearbeitungen ist begrenzt ([maxChars], [maxCharsPerSender]): Absender kann jeder sein, und die Datei wird bei jeder Änderung
 * ganz geschrieben und beim Start ganz gelesen.
 *
 * Gilt nur für Nachrichten desselben Absenders. Eine Löschung bleibt gemerkt, auch wenn die Nachricht schon einmal kam: Sie kann
 * auf mehreren Wegen eintreffen. Eine Bearbeitung gilt einmal; je Nachricht zählt die mit dem neuesten [Payload.Edit.editedAt].
 *
 * Reine Logik ohne Android (PendingChangesTest); [encode]/[decode] für eine kleine Datei, damit das Gemerkte einen Neustart der
 * App übersteht – der Umschlag ist beim Absender da schon quittiert, er kommt nicht noch einmal.
 */
class PendingChanges(
    private val maxAgeMs: Long = MAX_AGE_MS,
    private val maxEntries: Int = MAX_ENTRIES,
    private val maxPerSender: Int = MAX_PER_SENDER,
    private val maxChars: Int = MAX_CHARS,
    private val maxCharsPerSender: Int = MAX_CHARS_PER_SENDER,
) {
    /** [senderKey]: Absender (Konto bzw. Pseudonym); [edit] = null: gelöscht; [receivedAt]: eigene Uhr. */
    @Serializable
    data class Entry(val senderKey: String, val messageId: String, val edit: Payload.Edit? = null, val receivedAt: Long) {
        fun matches(id: String, sender: String): Boolean = messageId == id && senderKey == sender

        /** Umfang für die Grenzen ([maxChars]): Text und die IDs der Erwähnungen. */
        val chars: Int get() = edit?.let { e -> e.text.length + e.mentions.sumOf { it.id.length } } ?: 0
    }

    /** In der Reihenfolge des Eintreffens. */
    private val entries = ArrayList<Entry>()

    val size: Int
        @Synchronized get() = entries.size

    /** [messageIds] von [senderKey] sind gelöscht, bevor sie hier ankamen. Bearbeitungen dazu sind damit hinfällig. */
    @Synchronized
    fun addDeleted(senderKey: String, messageIds: Collection<String>, now: Long) {
        prune(now)
        val ids = messageIds.toSet()
        entries.removeAll { it.senderKey == senderKey && it.messageId in ids }
        ids.forEach { entries += Entry(senderKey, it, null, now) }
        limit(senderKey)
    }

    /** Bearbeitung [edit] kam vor ihrer Nachricht. false = nicht gemerkt (schon gelöscht oder eine neuere wartet schon). */
    @Synchronized
    fun addEdit(senderKey: String, edit: Payload.Edit, now: Long): Boolean {
        prune(now)
        val known = entries.firstOrNull { it.matches(edit.id, senderKey) }
        if (known != null && (known.edit == null || known.edit.editedAt >= edit.editedAt)) return false
        entries.remove(known)
        // Nur, was onEdit für MeshUp-Chats braucht – neue Medien gibt es nur in Netz-Chats, und die gehen nicht hierüber.
        // Erwähnungen nur, soweit sie zum Text passen: Ungeprüft könnte ihre Liste einen ganzen Umschlag füllen.
        entries += Entry(senderKey, edit.id, Payload.Edit(edit.id, edit.text, edit.editedAt, Mentions.clean(edit.mentions, edit.text)), now)
        limit(senderKey)
        return true
    }

    /** Hat [senderKey] seine Nachricht [messageId] schon gelöscht? Bleibt gemerkt. */
    @Synchronized
    fun isDeleted(messageId: String, senderKey: String, now: Long): Boolean {
        prune(now)
        return entries.any { it.matches(messageId, senderKey) && it.edit == null }
    }

    /** Bearbeitung der eben eingetroffenen Nachricht [messageId] von [senderKey] herausnehmen; null, wenn keine wartet. */
    @Synchronized
    fun takeEdit(messageId: String, senderKey: String, now: Long): Payload.Edit? {
        prune(now)
        val i = entries.indexOfFirst { it.matches(messageId, senderKey) && it.edit != null }
        return if (i < 0) null else entries.removeAt(i).edit
    }

    /** Zu alte vergessen; true, wenn sich etwas geändert hat. */
    @Synchronized
    fun prune(now: Long): Boolean = entries.removeAll { now - it.receivedAt > maxAgeMs }

    /** Je Absender und zusammen begrenzt – sonst verdrängte einer, der Unsinn schickt, alle anderen. */
    private fun limit(senderKey: String) {
        val same = entries.filter { it.senderKey == senderKey }
        val dropped = maxOf(same.size - maxPerSender, surplus(same, maxCharsPerSender))
        if (dropped > 0) entries.removeAll(same.take(dropped).toSet())
        repeat(maxOf(entries.size - maxEntries, surplus(entries, maxChars))) { entries.removeAt(0) }
    }

    /** Wie viele der ältesten aus [list] weg müssen, damit der Rest höchstens [max] Zeichen Text hat. */
    private fun surplus(list: List<Entry>, max: Int): Int {
        var chars = list.sumOf { it.chars.toLong() }
        var n = 0
        while (chars > max) chars -= list[n++].chars
        return n
    }

    /** Für die Datei; leer = nichts gemerkt. */
    @Synchronized
    fun encode(): String = if (entries.isEmpty()) "" else json.encodeToString(serializer, entries)

    companion object {
        /** So lange kann eine Nachricht unterwegs sein (MeshEngine.ENVELOPE_TTL_MS). */
        const val MAX_AGE_MS = 14 * 24 * 3600_000L
        const val MAX_ENTRIES = 2_000
        const val MAX_PER_SENDER = 400

        /** Zeichen Text wartender Bearbeitungen, zusammen und je Absender (eine hat höchstens ChatRepository.MAX_TEXT = 8000). */
        const val MAX_CHARS = 2_000_000
        const val MAX_CHARS_PER_SENDER = 400_000

        private val json = Json { ignoreUnknownKeys = true }
        private val serializer = ListSerializer(Entry.serializer())

        /** Aus der Datei; kaputt oder leer = nichts gemerkt. Zu alte fallen gleich heraus. */
        fun decode(text: String?, now: Long): PendingChanges {
            val p = PendingChanges()
            val list = text?.takeIf { it.isNotBlank() }?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()
            synchronized(p) {
                p.entries += list
                p.prune(now)
            }
            return p
        }
    }
}
