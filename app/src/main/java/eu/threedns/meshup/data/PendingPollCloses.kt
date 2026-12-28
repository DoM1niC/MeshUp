package eu.threedns.meshup.data

import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Endstände von Umfragen ([Payload.PollClose]), die vor der Umfrage selbst ankommen – etwa wenn die Umfrage über einen
 * Umweg (Mesh-Node, Weiterleitung, später nachgereicht) kommt, der Endstand aber direkt. Früher verworfen; jetzt gemerkt,
 * bis die Umfrage eintrifft – dann gilt der Endstand wie sonst auch –, höchstens [MAX_AGE_MS] lang und höchstens
 * [MAX_ENTRIES] Stück (die ältesten fallen zuerst heraus). Je Umfrage und Absender zählt der zuletzt gekommene.
 *
 * Absender kann jeder sein: Gemerkt wird nur, was [Polls.finalVotes] später überhaupt übernähme, je Absender höchstens
 * [MAX_PER_SENDER] Endstände und alle zusammen mit höchstens [MAX_VOTES] Stimmen – die Datei wird jedes Mal ganz geschrieben.
 *
 * Reine Logik ohne Android (PendingPollClosesTest); [encode]/[decode] für eine kleine Datei, damit das Gemerkte einen
 * Neustart der App übersteht (IncomingHandler).
 */
class PendingPollCloses(
    private val maxAgeMs: Long = MAX_AGE_MS,
    private val maxEntries: Int = MAX_ENTRIES,
    private val maxPerSender: Int = MAX_PER_SENDER,
    private val maxVotes: Int = MAX_VOTES,
) {
    /** [senderKey]: Absender (Konto bzw. Pseudonym), [self]: eigene Identität, an die er ging; [receivedAt]: eigene Uhr. */
    @Serializable
    data class Entry(val senderKey: String, val self: String, val close: Payload.PollClose, val receivedAt: Long) {
        fun matches(pollId: String, sender: String): Boolean = close.pollId == pollId && senderKey == sender
    }

    /** In der Reihenfolge des Eintreffens. */
    private val entries = ArrayList<Entry>()

    val size: Int
        @Synchronized get() = entries.size

    /** Merken; ein früherer Endstand derselben Umfrage vom selben Absender wird ersetzt. false = unbrauchbar, nicht gemerkt. */
    @Synchronized
    fun add(entry: Entry, now: Long): Boolean {
        prune(now)
        if ((entry.close.groupId?.length ?: 0) > MAX_GROUP_ID) return false
        val votes = entry.close.votes.filter { Polls.plausible(it) }
        entries.removeAll { it.matches(entry.close.pollId, entry.senderKey) }
        entries += entry.copy(close = entry.close.copy(votes = votes))
        val same = entries.filter { it.senderKey == entry.senderKey }
        if (same.size > maxPerSender) entries.removeAll(same.take(same.size - maxPerSender).toSet())
        while (entries.size > maxEntries || (entries.size > 1 && entries.sumOf { it.close.votes.size } > maxVotes)) entries.removeAt(0)
        return true
    }

    /** Endstand der eben eingetroffenen Umfrage [pollId] von [senderKey] herausnehmen; null, wenn keiner wartet. */
    @Synchronized
    fun take(pollId: String, senderKey: String, now: Long): Entry? {
        prune(now)
        val i = entries.indexOfFirst { it.matches(pollId, senderKey) }
        return if (i < 0) null else entries.removeAt(i)
    }

    /** Zu alte vergessen; true, wenn sich etwas geändert hat. */
    @Synchronized
    fun prune(now: Long): Boolean = entries.removeAll { now - it.receivedAt > maxAgeMs }

    /** Für die Datei; leer = nichts gemerkt. */
    @Synchronized
    fun encode(): String = if (entries.isEmpty()) "" else json.encodeToString(serializer, entries)

    companion object {
        /** So lange wartet ein Endstand auf seine Umfrage (wie lange eine Nachricht unterwegs sein kann). */
        const val MAX_AGE_MS = 14 * 24 * 3600_000L

        /** Höchstens so viele zugleich – mehr kommt nur, wenn jemand Unsinn schickt. */
        const val MAX_ENTRIES = 100
        const val MAX_PER_SENDER = 20

        /** Stimmen aller gemerkten Endstände zusammen (einer trägt höchstens 1024). */
        const val MAX_VOTES = 10_000

        /** Gruppen-IDs sind höchstens 64 Zeichen lang (Hex). */
        private const val MAX_GROUP_ID = 64

        private val json = Json { ignoreUnknownKeys = true }
        private val serializer = ListSerializer(Entry.serializer())

        /** Aus der Datei; kaputt oder leer = nichts gemerkt. Zu alte fallen gleich heraus. */
        fun decode(text: String?, now: Long, maxAgeMs: Long = MAX_AGE_MS, maxEntries: Int = MAX_ENTRIES): PendingPollCloses {
            val p = PendingPollCloses(maxAgeMs, maxEntries)
            val list = text?.takeIf { it.isNotBlank() }?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()
            list.forEach { p.add(it, now) }
            p.prune(now)
            return p
        }
    }
}
