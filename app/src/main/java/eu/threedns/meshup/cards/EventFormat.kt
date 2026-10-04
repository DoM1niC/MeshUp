package eu.threedns.meshup.cards

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAccessor
import java.util.Locale

/**
 * Datum und Uhrzeit eines Termins in der eigenen Zeitzone [zone] und Sprache [locale] – für die Karte im Chat, die
 * Details und den Rückfalltext. [skeleton] liefert auf Android das passende Muster der Sprache
 * (DateFormat.getBestDateTimePattern); ohne (Tests) gelten feste Muster für Deutsch und Englisch. Uhrzeiten wie überall
 * in MeshUp mit 24 Stunden.
 */
class EventFormat(
    val locale: Locale,
    val zone: ZoneId,
    private val today: LocalDate = LocalDate.now(zone),
    private val skeleton: (String) -> String? = { null },
) {
    /** Kalenderblatt: Monat (kurz, groß), Tag, Wochentag (kurz). */
    class Tile(val month: String, val day: String, val weekday: String)

    /** Beginn bzw. Ende in der eigenen Zone; ganztägige und schwebende Zeiten bleiben, wie sie sind. */
    fun localStart(e: CalendarEvent): LocalDateTime = local(e.start)

    fun localEnd(e: CalendarEvent): LocalDateTime = local(e.effectiveEnd)

    private fun local(t: EventTime): LocalDateTime {
        val z = t.zone
        return if (t.allDay || z == null) t.dateTime() else t.dateTime().atZone(z).withZoneSameInstant(zone).toLocalDateTime()
    }

    fun tile(e: CalendarEvent): Tile {
        val d = localStart(e).toLocalDate()
        return Tile(format("MMM", d).trimEnd('.').uppercase(locale), d.dayOfMonth.toString(), format("EEE", d))
    }

    /**
     * Wann: „Mo., 6. Okt. · 14:00–15:00“; ganztägig nur das Datum (mehrere Tage „Mo., 6. Okt. – Mi., 8. Okt.“);
     * über Mitternacht hinaus „Mo., 6. Okt., 22:00 – Di., 7. Okt., 02:00“. Das Jahr steht nur dabei, wenn es nicht das
     * aktuelle ist oder [withYear] es verlangt; [long] schreibt Wochentag und Monat aus.
     */
    fun whenText(e: CalendarEvent, long: Boolean = false, withYear: Boolean = false): String {
        val start = localStart(e)
        val end = localEnd(e)
        val year = withYear || start.year != today.year || end.year != today.year
        fun day(d: LocalDate) = dateText(d, long, year)
        if (e.allDay) {
            val last = end.toLocalDate().minusDays(1)
            return if (!last.isAfter(start.toLocalDate())) day(start.toLocalDate()) else "${day(start.toLocalDate())} – ${day(last)}"
        }
        val from = time(start.toLocalTime())
        val sameDay = end.toLocalDate() == start.toLocalDate() ||
            (end.toLocalTime() == LocalTime.MIDNIGHT && end.toLocalDate() == start.toLocalDate().plusDays(1))
        return when {
            !end.isAfter(start) -> "${day(start.toLocalDate())} · $from"
            sameDay -> "${day(start.toLocalDate())} · $from–${time(end.toLocalTime())}"
            else -> "${day(start.toLocalDate())}, $from – ${day(end.toLocalDate())}, ${time(end.toLocalTime())}"
        }
    }

    /**
     * Weicht die Zone des Termins zum Termin von der eigenen ab: seine Zeiten dort und der Ort, etwa
     * („13:00–14:00“, „London“) – sonst null. Ganztägige und schwebende Termine haben keine Zone.
     */
    fun zoneHint(e: CalendarEvent): Pair<String, String>? {
        val z = e.start.zone ?: return null
        if (e.allDay) return null
        // UTC („…Z“, etwa WhatsApp-Termine über die Bridge und viele Exporte) sagt nichts über den Ort des Termins.
        if (z.normalized() == ZoneOffset.UTC) return null
        val instant = e.start.instant(zone)
        if (z.rules.getOffset(instant) == zone.rules.getOffset(instant)) return null
        val start = e.start.dateTime().atZone(z)
        val end = e.effectiveEnd.let { t -> t.zone?.let { t.dateTime().atZone(it).withZoneSameInstant(z) } ?: t.dateTime().atZone(z) }
        val times = if (!end.isAfter(start)) time(start.toLocalTime()) else "${time(start.toLocalTime())}–${time(end.toLocalTime())}"
        // Fällt es dort auf einen anderen Tag, steht der Wochentag davor.
        val text = if (start.toLocalDate() != localStart(e).toLocalDate()) "${format("EEE", start)} $times" else times
        return text to placeName(z)
    }

    /** Kurzname der Zone im Rückfalltext, z. B. „MESZ“ bzw. „CEST“ (sonst „GMT+03:00“). */
    fun zoneAbbreviation(at: ZonedDateTime): String = DateTimeFormatter.ofPattern("zzz", locale).format(at)

    fun time(t: LocalTime): String = "%02d:%02d".format(Locale.ROOT, t.hour, t.minute)

    /** „Mo., 6. Okt.“ bzw. „Montag, 6. Oktober 2026“. */
    fun dateText(d: LocalDate, long: Boolean, withYear: Boolean): String {
        val key = (if (long) "EEEEMMMMd" else "EEEMMMd") + if (withYear) "y" else ""
        val pattern = skeleton(key) ?: fallbackPattern(long, withYear)
        return format(pattern, d)
    }

    /** Datum ohne Wochentag, etwa für „bis 31.12.2026“. */
    fun shortDate(d: LocalDate): String = format(skeleton("yMMdd") ?: if (locale.language == "de") "dd.MM.y" else "MM/dd/y", d)

    private fun fallbackPattern(long: Boolean, withYear: Boolean): String {
        val german = locale.language == "de"
        return when {
            german && long -> if (withYear) "EEEE, d. MMMM y" else "EEEE, d. MMMM"
            german -> if (withYear) "EEE, d. MMM y" else "EEE, d. MMM"
            long -> if (withYear) "EEEE, MMMM d, y" else "EEEE, MMMM d"
            else -> if (withYear) "EEE, MMM d, y" else "EEE, MMM d"
        }
    }

    private fun format(pattern: String, t: TemporalAccessor): String = DateTimeFormatter.ofPattern(pattern, locale).format(t)

    companion object {
        /** Ort einer Zone für Menschen: „Europe/London“ → „London“, feste Abweichungen als „UTC+01:00“. */
        fun placeName(z: ZoneId): String = when (val n = z.normalized()) {
            is ZoneOffset -> if (n == ZoneOffset.UTC) "UTC" else "UTC" + n.id
            else -> z.id.substringAfterLast('/').replace('_', ' ')
        }
    }
}
