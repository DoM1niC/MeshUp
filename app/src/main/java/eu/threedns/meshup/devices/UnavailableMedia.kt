package eu.threedns.meshup.devices

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Mehrgeräte Phase 5b: Fotos und Sprachnachrichten in voller Größe, die das gefragte eigene Gerät beim Nachladen selbst
 * nicht hatte (MediaFetch) – dauerhaft gemerkt, damit „Fotos in voller Größe laden“ sie nicht nach jedem Neustart wieder
 * zählt und anfragt. Gelegentlich wird es doch wieder versucht ([RETRY_MS]: vielleicht hat das Gerät sie inzwischen
 * nachgeladen) und immer, wenn ein anderes Gerät gefragt wird (etwa nach einem Wechsel des Hauptgeräts).
 */
class UnavailableMedia(entries: Collection<Entry> = emptyList(), private val retryMs: Long = RETRY_MS) {
    /** Nachricht [id], deren Medium Gerät [device] seit [since] (eigene Uhr) nicht hatte. */
    @Serializable
    data class Entry(val id: String, val device: String, val since: Long)

    private val map = LinkedHashMap<String, Entry>().apply { entries.forEach { put(it.id, it) } }

    val entries: List<Entry> get() = synchronized(map) { map.values.toList() }

    /** Bei [device] gerade nicht zu holen – nicht zählen, nicht anfragen. */
    fun blocked(id: String, device: String, now: Long): Boolean = synchronized(map) {
        val e = map[id] ?: return false
        e.device == device && now - e.since in 0 until retryMs
    }

    /** [device] hatte diese nicht. true = etwas hat sich geändert (speichern). */
    fun add(ids: Collection<String>, device: String, now: Long): Boolean = synchronized(map) {
        var changed = false
        for (id in ids) {
            val old = map[id]
            if (old?.device == device && old.since == now) continue
            map[id] = Entry(id, device, now)
            changed = true
        }
        while (map.size > MAX_ENTRIES) {
            map.remove(map.keys.first())
            changed = true
        }
        changed
    }

    /** Aufräumen: was nicht mehr fehlt ([stillMissing]) und was zum erneuten Versuch fällig ist. true = geändert. */
    fun prune(stillMissing: Set<String>, now: Long): Boolean = synchronized(map) {
        val before = map.size
        map.values.removeAll { it.id !in stillMissing || now - it.since !in 0 until retryMs }
        map.size != before
    }

    fun encode(): String = json.encodeToString(ListSerializer(Entry.serializer()), entries)

    companion object {
        /** So lange nicht noch einmal beim selben Gerät anfragen. */
        const val RETRY_MS = 3 * 24 * 3600_000L

        /** Höchstens so viele merken (die ältesten fallen heraus). */
        const val MAX_ENTRIES = 20_000

        private val json = Json { ignoreUnknownKeys = true }

        fun decode(text: String?, retryMs: Long = RETRY_MS): UnavailableMedia {
            val list = text?.takeIf { it.isNotBlank() }?.let { runCatching { json.decodeFromString(ListSerializer(Entry.serializer()), it) }.getOrNull() }
            return UnavailableMedia(list.orEmpty(), retryMs)
        }
    }
}
