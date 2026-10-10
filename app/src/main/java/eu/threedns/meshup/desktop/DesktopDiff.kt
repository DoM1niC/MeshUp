package eu.threedns.meshup.desktop

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Stufe 28: Teil-Updates statt ganzer Listen an Computer, die sie verstehen ([wanted]).
 *
 * Bisher schickte das Handy bei jeder Änderung die ganze Chatliste (auch bei jedem Tippen und Online-Wechsel, bis zu fünfmal
 * je Sekunde) und zu jeder Quittung, Reaktion oder jedem Dateifortschritt im offenen Chat alle (80) Nachrichten. Jetzt:
 *  - Ereignis „chats“ mit `partial: true`: `chats` = nur die geänderten bzw. neuen Chats, `order` = alle IDs in der Reihenfolge
 *    der Liste (fehlt eine, ist der Chat weg). Das erste Ereignis einer Verbindung ist immer ganz.
 *  - Ereignis „messages“ mit `partial: true`: `messages` = nur geänderte bzw. neue Nachrichten (der Computer sortiert sie
 *    nach der Zeit ein), `removed` = IDs, die innerhalb des beobachteten Fensters fehlen (gelöscht – nicht bloß aus dem
 *    Fenster der neuesten gerutscht); Pins und geplante Nachrichten wie bisher. Die Antwort auf „open“ ist der Ausgangsstand.
 *  - Unverändertes (gleiches JSON) geht gar nicht mehr hinaus – auch nicht an ältere Computer.
 * Ältere Computer bekommen weiter die ganzen Listen.
 */
internal object DesktopDiff {
    const val API = 28

    /** Versteht der Computer ([remoteApi] aus seiner Info im Handshake) Teil-Updates? */
    fun wanted(remoteApi: Int?): Boolean = (remoteApi ?: 0) >= API

    class Diff(val changed: List<JsonObject>, val removed: List<String>, val order: List<String>, val reordered: Boolean) {
        /** Nichts zu schicken: weder geändert noch weg noch umsortiert. */
        val isEmpty: Boolean get() = changed.isEmpty() && removed.isEmpty() && !reordered
    }

    fun idOf(o: JsonObject): String? = (o["id"] as? JsonPrimitive)?.contentOrNull

    /** Stand je ID in der Reihenfolge der Liste. */
    fun byId(list: List<JsonElement>): LinkedHashMap<String, JsonObject> {
        val out = LinkedHashMap<String, JsonObject>()
        for (e in list) {
            val o = e as? JsonObject ?: continue
            out[idOf(o) ?: continue] = o
        }
        return out
    }

    /**
     * Was sich gegenüber [before] geändert hat; null ohne Ausgangsstand (dann die ganze Liste). [gone]: ob eine fehlende ID
     * wirklich weg ist – im Verlauf nur, wenn sie innerhalb des Fensters lag (sonst ist sie nur älter als die neuesten).
     */
    fun of(before: Map<String, JsonObject>?, after: List<JsonElement>, gone: (JsonObject) -> Boolean = { true }): Diff? {
        if (before == null) return null
        val now = byId(after)
        val changed = now.values.filter { o -> before[idOf(o)] != o }
        val removed = before.entries.filter { (id, o) -> id !in now && gone(o) }.map { it.key }
        val order = now.keys.toList()
        val reordered = order != before.keys.filter { it in now }
        return Diff(changed, removed, order, reordered)
    }

    /** Nachrichten-Diff: weg ist nur, was nicht älter als die älteste Nachricht im neuen Fenster ist. */
    fun ofMessages(before: Map<String, JsonObject>?, after: List<JsonElement>): Diff? {
        val oldest = after.mapNotNull { ((it as? JsonObject)?.get("time") as? JsonPrimitive)?.longOrNull }.minOrNull()
        return of(before, after) { o -> oldest == null || (((o["time"] as? JsonPrimitive)?.longOrNull) ?: Long.MAX_VALUE) >= oldest }
    }

    /** Ereignis „chats“: ganz (ältere Computer bzw. ohne Ausgangsstand) oder als Teil-Update; null = nichts zu schicken. */
    fun chatsEvent(diff: Diff?, full: JsonArray, unchanged: Boolean): JsonObject? = when {
        diff == null -> if (unchanged) null else obj("t" to "event", "e" to "chats", "chats" to full)
        diff.isEmpty -> null
        else -> obj("t" to "event", "e" to "chats", "chats" to JsonArray(diff.changed), "order" to JsonArray(diff.order.map(::JsonPrimitive)), "partial" to true)
    }
}
