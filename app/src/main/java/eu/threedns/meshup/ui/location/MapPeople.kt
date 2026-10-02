package eu.threedns.meshup.ui.location

import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.MapLocationRow
import eu.threedns.meshup.data.db.MessageEntity

/** Wie aktuell ein Standort ist. */
enum class Freshness {
    /** Live-Standort läuft, Position frisch. */
    LIVE,

    /** Live-Standort läuft, aber seit [MapPeople.STALE_AFTER_MS] keine neue Position. */
    STALE,

    /** Fester Standort (kein Live-Standort). */
    FIXED,

    /** Live-Standort beendet oder abgelaufen. */
    ENDED,
}

/** Eine Person bzw. ein Standort auf der Karte und in der Liste darunter. */
data class MapPerson(
    /** Stabile Marker-ID: [MapPeople.ME], „live:<Schlüssel>“ oder „msg:<Nachricht>“. */
    val id: String,
    val messageId: String,
    val senderKey: String,
    /** Anzeigename; für eigene Einträge schreibt die Oberfläche „Du“. */
    val name: String,
    val avatarPath: String?,
    val own: Boolean,
    val lat: Double,
    val lon: Double,
    val accuracy: Float,
    /** Lokale Zeit der letzten Position. */
    val updatedAt: Long,
    /** Ende der Freigabe; 0 = fester Standort. */
    val liveUntil: Long,
    val freshness: Freshness,
    /** Die Standort-Nachricht, mit der die Karte geöffnet wurde. */
    val focused: Boolean,
    /** Eigene Freigaben: in wie vielen Chats gerade geteilt wird. */
    val shares: Int = 1,
)

object MapPeople {
    const val ME = "me"

    /** Live-Standorte melden sich alle zwei Minuten; nach fünf ohne Nachricht gelten sie als veraltet. */
    const val STALE_AFTER_MS = 5 * 60_000L

    /**
     * Wer auf die Karte kommt: [focus] (die geöffnete Standort-Nachricht, auch fest oder beendet)
     * und alle laufenden Live-Standorte aus [live] – je Absender nur die neueste Position, eigene
     * Freigaben zusammengefasst. Beendete erscheinen nur, wenn man sie selbst geöffnet hat.
     * Reihenfolge: geöffneter Standort, dann laufende, veraltete, feste (je nach Name), eigener zuletzt.
     */
    fun build(focus: MapLocationRow?, live: List<MapLocationRow>, now: Long): List<MapPerson> {
        val running = live.filter { it.message.liveUntil > now && it.message.latitude != null && it.message.longitude != null }
        val people = LinkedHashMap<String, MapPerson>()
        val own = running.filter { it.message.outgoing }
        own.maxByOrNull { updatedAt(it.message) }?.let { latest ->
            people[ME] = person(ME, latest, now).copy(shares = own.size, liveUntil = own.maxOf { it.message.liveUntil })
        }
        running.filter { !it.message.outgoing }.groupBy { it.message.senderKey }.forEach { (key, rows) ->
            val id = "live:$key"
            people[id] = person(id, rows.maxBy { updatedAt(it.message) }, now)
        }
        val f = focus?.message
        if (f != null && f.latitude != null && f.longitude != null) {
            // Ein laufender Live-Standort gehört zu seiner Person; sonst ein eigener Eintrag.
            val liveId = when {
                f.liveUntil <= now -> null
                f.outgoing -> ME
                else -> "live:${f.senderKey}"
            }
            val existing = liveId?.let { people[it] }
            if (liveId != null && existing != null) {
                people[liveId] = existing.copy(focused = true)
            } else {
                val id = "msg:${f.id}"
                people[id] = person(id, focus, now).copy(focused = true)
            }
        }
        return people.values.sortedWith(
            compareBy<MapPerson>({ !it.focused }, { it.own }, { it.freshness.ordinal }, { it.name.lowercase() }),
        )
    }

    private fun person(id: String, row: MapLocationRow, now: Long): MapPerson {
        val m = row.message
        val updated = updatedAt(m)
        val freshness = when {
            m.liveUntil == 0L -> Freshness.FIXED
            m.liveUntil <= now -> Freshness.ENDED
            !m.outgoing && now - updated > STALE_AFTER_MS -> Freshness.STALE
            else -> Freshness.LIVE
        }
        return MapPerson(
            id = id,
            messageId = m.id,
            senderKey = m.senderKey,
            name = row.senderName?.takeIf { it.isNotBlank() } ?: ChatRepository.fallbackName(m.senderKey),
            avatarPath = row.senderAvatar,
            own = m.outgoing,
            lat = m.latitude ?: 0.0,
            lon = m.longitude ?: 0.0,
            accuracy = m.accuracy,
            updatedAt = updated,
            liveUntil = m.liveUntil,
            freshness = freshness,
            focused = false,
        )
    }

    private fun updatedAt(m: MessageEntity): Long = m.locationUpdatedAt.takeIf { it > 0 } ?: m.timestamp
}
