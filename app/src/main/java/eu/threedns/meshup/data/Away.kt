package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.mesh.protocol.AwayInfo

/**
 * Abwesenheit: von [from] bis [until] (ms) steht im Einzelchat bei den Kontakten ein kleines Banner „… ist vom … bis …
 * abwesend“, dazu [text], wenn einer eingetragen ist. Nur ein Hinweis – Nachrichten kommen an wie immer, und niemand bekommt
 * eine automatische Antwort. Eingetragen wird sie unter Einstellungen → Erweitert (AppSettings.away), sie gilt auf allen
 * eigenen Geräten (AccountSync.AWAY) und geht als [AwayInfo] an die Kontakte (ChatRepository.announceAway, im Profil).
 */
data class Away(val from: Long, val until: Long, val text: String = "") {
    /** Gerade abwesend? */
    fun activeAt(now: Long): Boolean = now in from until until

    /** Vorbei? */
    fun overAt(now: Long): Boolean = now >= until

    /** Wann sich die Anzeige als Nächstes ändert (Beginn bzw. Ende); null = gar nicht mehr. */
    fun nextChange(now: Long): Long? = when {
        now < from -> from
        now < until -> until
        else -> null
    }

    companion object {
        const val MAX_TEXT = 200

        /** Länger als ein Jahr ist keine Abwesenheit (oder die Uhr der Gegenseite geht falsch). */
        const val MAX_SPAN_MS = 366L * 24 * 3600_000

        /** Geprüfte Abwesenheit; null = ungültiger Zeitraum. Zeilenumbrüche im Text werden zu Leerzeichen (das Banner ist klein). */
        fun of(from: Long, until: Long, text: String?): Away? {
            if (from <= 0 || until <= from || until - from > MAX_SPAN_MS) return null
            val clean = text.orEmpty().replace(LINE_BREAKS, " ").trim()
            // Kein halbes Emoji am Ende.
            val cut = clean.take(MAX_TEXT).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
            return Away(from, until, cut)
        }

        private val LINE_BREAKS = Regex("\\s*[\\r\\n]+\\s*")
    }
}

/**
 * Eigene Abwesenheit samt [at] = wann sie zuletzt geändert wurde; [away] null = keine (auch: beendet). Kontakte übernehmen nur
 * Neueres. Als Text für den Abgleich der eigenen Geräte: „at“ allein oder „at,von,bis,Text“.
 */
data class OwnAway(val away: Away? = null, val at: Long = 0) {
    fun encode(): String = away?.let { "$at,${it.from},${it.until},${it.text}" } ?: at.toString()

    /** Was Kontakte bekommen; null = nie eine eingetragen, dann sagt das Profil nichts dazu. */
    fun info(): AwayInfo? = when {
        at <= 0 -> null
        away == null -> AwayInfo(version = at)
        else -> AwayInfo(away.from, away.until, away.text, at)
    }

    companion object {
        /** null = ungültig. */
        fun decode(text: String): OwnAway? {
            val parts = text.split(',', limit = 4)
            val at = parts[0].toLongOrNull()?.takeIf { it >= 0 } ?: return null
            if (parts.size == 1) return OwnAway(null, at)
            if (parts.size < 4) return null
            val away = Away.of(parts[1].toLongOrNull() ?: return null, parts[2].toLongOrNull() ?: return null, parts[3]) ?: return null
            return OwnAway(away, at)
        }
    }
}

/** Abwesenheit dieses Kontakts, wie er sie zuletzt gemeldet hat – auch eine künftige oder vergangene; null = keine. */
fun ContactEntity.away(): Away? = Away.of(awayFrom, awayUntil, awayText)

/** Meldung [info] eines Kontakts übernehmen: nur Neueres; ein ungültiger Zeitraum bzw. 0 heißt „nicht (mehr) abwesend“. */
fun ContactEntity.withAway(info: AwayInfo): ContactEntity {
    if (info.version <= awayAt) return this
    val away = Away.of(info.from, info.until, info.text)
    return copy(awayFrom = away?.from ?: 0, awayUntil = away?.until ?: 0, awayText = away?.text?.ifEmpty { null }, awayAt = info.version)
}
