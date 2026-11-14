package eu.threedns.meshup.cards

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.time.zone.ZoneOffsetTransitionRule
import java.util.Locale
import java.util.UUID

/**
 * Zeitpunkt eines Termins: ganztägig (nur [date]), mit Zeitzone ([zone]; UTC bei „…Z“, feste Abweichung, wenn nur die
 * Angaben der VTIMEZONE bekannt sind) oder schwebend (Uhrzeit ohne Zone – gilt überall als Ortszeit).
 */
data class EventTime(val date: LocalDate, val time: LocalTime? = null, val zone: ZoneId? = null) {
    val allDay: Boolean get() = time == null

    fun dateTime(): LocalDateTime = date.atTime(time ?: LocalTime.MIDNIGHT)

    /** Als Zeitpunkt; schwebende Zeiten und ganztägige Daten gelten in [local]. */
    fun instant(local: ZoneId): Instant = dateTime().atZone(zone ?: local).toInstant()
}

/** Ein Termin (iCalendar VEVENT) mit dem, was MeshUp zeigt und weitergibt. */
data class CalendarEvent(
    val title: String,
    val start: EventTime,
    val end: EventTime? = null,
    val location: String? = null,
    val description: String? = null,
    val url: String? = null,
    /** Wiederholung als RRULE-Wert ohne „RRULE:“, z. B. „FREQ=WEEKLY;BYDAY=MO“. */
    val rrule: String? = null,
    val uid: String? = null,
) {
    val allDay: Boolean get() = start.allDay

    /** Ende, wie es gilt: angegeben (und nach dem Beginn), sonst ganztägig der Folgetag, sonst der Beginn. */
    val effectiveEnd: EventTime
        get() {
            val e = end
            return when {
                allDay -> e?.takeIf { it.allDay && it.date.isAfter(start.date) } ?: start.copy(date = start.date.plusDays(1))
                e != null && !e.allDay && e.instant(ZoneOffset.UTC).isAfter(start.instant(ZoneOffset.UTC)) -> e
                else -> start
            }
        }
}

/**
 * iCalendar lesen und schreiben (RFC 5545): Termine mit Zeitzone, ganztägig, Ort, Beschreibung und Wiederholung
 * (RRULE wird durchgereicht). Zeitzonen kommen als IANA-Name (auch in Präfixen wie „/mozilla.org/…/Europe/Berlin“),
 * als Windows-Name (Outlook, über [WindowsZones] bzw. die übergebene Zuordnung) oder notfalls aus der mitgeschickten
 * VTIMEZONE. Geschrieben wird mit VTIMEZONE aus den Regeln der Zone, damit auch Outlook und Co. den Termin richtig setzen.
 */
object ICal {
    private const val MAX_TEXT = 4000
    private const val MAX_SHORT = 500
    private const val MAX_EVENTS = 1000

    private val DATE = DateTimeFormatter.BASIC_ISO_DATE
    private val LOCAL = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss", Locale.ROOT)
    private val UTC = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)

    /**
     * Alle Termine im Text, ohne Ausnahmen einer Serie (RECURRENCE-ID). [windowsZone]: Windows-Zonenname → IANA-Name
     * (auf Android über ICU, in Tests die kleine Tabelle).
     */
    fun parse(text: String, windowsZone: (String) -> String? = WindowsZones::iana): List<CalendarEvent> {
        val zones = HashMap<String, VTimeZone>()
        val events = ArrayList<List<ContentLine>>()
        // Stapel der offenen Bestandteile: VCALENDAR, VEVENT, VALARM, VTIMEZONE, STANDARD, DAYLIGHT …
        val stack = ArrayList<String>()
        var event: MutableList<ContentLine>? = null
        var tzid: String? = null
        var observances = ArrayList<Observance>()
        var observance: MutableList<ContentLine>? = null
        for (raw in ContentLines.unfold(text, quotedPrintable = false)) {
            val line = ContentLines.parse(raw) ?: continue
            val value = line.rawValue.trim().uppercase(Locale.ROOT)
            when (line.name) {
                "BEGIN" -> {
                    stack += value
                    when {
                        value == "VEVENT" && stack.size <= 2 -> event = ArrayList()
                        value == "VTIMEZONE" -> {
                            tzid = null
                            observances = ArrayList()
                        }
                        (value == "STANDARD" || value == "DAYLIGHT") && stack.getOrNull(stack.size - 2) == "VTIMEZONE" -> observance = ArrayList()
                    }
                }
                "END" -> {
                    when {
                        value == "VEVENT" && event != null && stack.lastOrNull() == "VEVENT" -> {
                            if (events.size < MAX_EVENTS) events += event
                            event = null
                        }
                        (value == "STANDARD" || value == "DAYLIGHT") && observance != null -> {
                            observanceOf(value == "DAYLIGHT", observance)?.let { observances += it }
                            observance = null
                        }
                        value == "VTIMEZONE" -> tzid?.let { zones[it] = VTimeZone(observances) }
                    }
                    if (stack.lastOrNull() == value) stack.removeAt(stack.lastIndex)
                }
                else -> when (stack.lastOrNull()) {
                    "VEVENT" -> event?.add(line)
                    "VTIMEZONE" -> if (line.name == "TZID") tzid = line.text().trim()
                    "STANDARD", "DAYLIGHT" -> observance?.add(line)
                }
            }
        }
        // Fremde Dateien: Ein Termin, der sich nicht lesen lässt (Werte jenseits des Kalenders), fällt weg – nie eine Ausnahme.
        return events.filter { props -> props.none { it.name == "RECURRENCE-ID" } }
            .mapNotNull { runCatching { eventOf(it, zones, windowsZone) }.getOrNull() }
    }

    private fun eventOf(props: List<ContentLine>, zones: Map<String, VTimeZone>, windowsZone: (String) -> String?): CalendarEvent? {
        fun first(name: String) = props.firstOrNull { it.name == name }
        fun text(name: String, max: Int) = first(name)?.text()?.trim()?.take(max)?.ifEmpty { null }
        val start = first("DTSTART")?.let { time(it, zones, windowsZone) } ?: return null
        val end = first("DTEND")?.let { time(it, zones, windowsZone) }
            ?: first("DURATION")?.let { duration(it.rawValue) }?.let { plus(start, it) }
        val rrule = first("RRULE")?.rawValue?.trim()?.uppercase(Locale.ROOT)?.takeIf { RRULE.matches(it) && "FREQ=" in it }
        return CalendarEvent(
            title = text("SUMMARY", MAX_SHORT)?.replace('\n', ' ') ?: "",
            start = start,
            end = end,
            location = text("LOCATION", MAX_SHORT),
            description = text("DESCRIPTION", MAX_TEXT),
            url = text("URL", MAX_SHORT),
            rrule = rrule,
            uid = text("UID", MAX_SHORT),
        )
    }

    private val RRULE = Regex("^[A-Z0-9=;,:+\\-]{1,300}$")

    /** DTSTART/DTEND: Datum (ganztägig), UTC („Z“), mit TZID oder schwebend. Etwas großzügig („2026-10-06T14:00“). */
    private fun time(line: ContentLine, zones: Map<String, VTimeZone>, windowsZone: (String) -> String?): EventTime? {
        val v = line.rawValue.trim().uppercase(Locale.ROOT).replace("-", "").replace(":", "")
        val dateOnly = line.param("VALUE")?.equals("DATE", ignoreCase = true) == true || Regex("^\\d{8}$").matches(v)
        if (dateOnly) return runCatching { EventTime(LocalDate.parse(v.take(8), DATE)) }.getOrNull()
        val m = Regex("^(\\d{8})T(\\d{2})(\\d{2})(\\d{2})?(?:\\.\\d+)?(Z?)$").find(v) ?: return null
        val (d, hh, mm, ss, z) = m.destructured
        val date = runCatching { LocalDate.parse(d, DATE) }.getOrNull() ?: return null
        val time = runCatching { LocalTime.of(hh.toInt(), mm.toInt(), ss.ifEmpty { "0" }.toInt().coerceAtMost(59)) }.getOrNull() ?: return null
        val zone = when {
            z == "Z" -> ZoneOffset.UTC
            else -> line.param("TZID")?.let { resolveZone(it, date.atTime(time), zones, windowsZone) }
        }
        return EventTime(date, time, zone)
    }

    /** TZID → Zone: IANA (auch mit Präfix), Windows-Name, sonst die Abweichung aus der VTIMEZONE; null = schwebend. */
    private fun resolveZone(tzid: String, local: LocalDateTime, zones: Map<String, VTimeZone>, windowsZone: (String) -> String?): ZoneId? {
        val id = tzid.trim().removeSurrounding("\"")
        zoneOf(id)?.let { return it }
        val segments = id.split('/').filter { it.isNotEmpty() }
        for (n in 3 downTo 1) if (segments.size > n) zoneOf(segments.takeLast(n).joinToString("/"))?.let { return it }
        windowsZone(id)?.let { zoneOf(it) }?.let { return it }
        return zones[id]?.offsetAt(local)
    }

    private fun zoneOf(id: String): ZoneId? = runCatching { ZoneId.of(id, ZoneId.SHORT_IDS) }.getOrNull()

    /** RFC-5545-Dauer: „PT1H30M“, „P1D“, „P2W“ (auch mit Vorzeichen). */
    private fun duration(raw: String): Duration? {
        val s = raw.trim().uppercase(Locale.ROOT)
        val negative = s.startsWith("-")
        val m = Regex("^P(?:(\\d+)W)?(?:(\\d+)D)?(?:T(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?)?$").find(s.removePrefix("-").removePrefix("+")) ?: return null
        val (w, d, h, min, sec) = m.destructured
        // Fremde Dateien: zu viele Ziffern bzw. Werte jenseits dessen, was Duration fasst – dann keine Dauer statt eines Absturzes.
        fun n(x: String): Long = if (x.isEmpty()) 0L else x.toLongOrNull() ?: throw NumberFormatException(x)
        return runCatching {
            val days = Math.addExact(Math.multiplyExact(n(w), 7L), n(d))
            val total = Duration.ofDays(days).plusHours(n(h)).plusMinutes(n(min)).plusSeconds(n(sec))
            if (negative) total.negated() else total
        }.getOrNull()
    }

    /** Ende aus Beginn und Dauer; null bei negativer Dauer oder einem Ende jenseits des Kalenders (riesige Dauer aus fremder Datei). */
    private fun plus(start: EventTime, d: Duration): EventTime? {
        if (d.isNegative) return null
        return runCatching {
            if (start.allDay) {
                start.copy(date = start.date.plusDays(d.toDays().coerceAtLeast(1)))
            } else {
                val end = start.dateTime().plus(d)
                EventTime(end.toLocalDate(), end.toLocalTime(), start.zone)
            }
        }.getOrNull()?.takeIf { it.date.year <= MAX_YEAR }
    }

    /** Spätestes Jahr eines errechneten Endes – so weit reichen auch die Datumsformate (vierstellig). */
    private const val MAX_YEAR = 9999

    // ---------------------------------------------------------------- VTIMEZONE lesen

    private class Observance(val daylight: Boolean, val start: LocalDateTime, val to: ZoneOffset, val rule: Map<String, String>?) {
        /** Beginn dieser Zeit im Jahr [year] (Ortszeit) – nach der Jahresregel, sonst nur im Jahr von DTSTART. */
        fun onset(year: Int): LocalDateTime? {
            if (year < start.year) return null
            val r = rule ?: return start.takeIf { it.year == year }
            if (r["FREQ"] != "YEARLY") return start.takeIf { it.year == year }
            r["UNTIL"]?.take(4)?.toIntOrNull()?.let { if (year > it) return null }
            val month = r["BYMONTH"]?.substringBefore(',')?.toIntOrNull()?.takeIf { it in 1..12 } ?: start.monthValue
            val first = LocalDate.of(year, month, 1)
            val days = r["BYMONTHDAY"]?.split(',')?.mapNotNull { it.toIntOrNull() }.orEmpty()
            val date = r["BYDAY"]?.split(',')?.firstOrNull()?.let { byDay ->
                val m = Regex("^([+-]?\\d+)?([A-Z]{2})$").find(byDay) ?: return null
                val dow = DAY_CODES.entries.firstOrNull { it.value == m.groupValues[2] }?.key ?: return null
                val n = m.groupValues[1].toIntOrNull()
                when {
                    n != null && n != 0 -> first.with(TemporalAdjusters.dayOfWeekInMonth(n, dow))
                    days.isNotEmpty() -> days.map { if (it < 0) first.lengthOfMonth() + 1 + it else it }
                        .filter { it in 1..first.lengthOfMonth() }.sorted().map { first.withDayOfMonth(it) }.firstOrNull { it.dayOfWeek == dow }
                    else -> first.with(TemporalAdjusters.firstInMonth(dow))
                }
            } ?: days.firstOrNull()?.let { first.withDayOfMonth(it.coerceIn(1, first.lengthOfMonth())) }
                ?: first.withDayOfMonth(start.dayOfMonth.coerceAtMost(first.lengthOfMonth()))
            return date.atTime(start.toLocalTime())
        }
    }

    private class VTimeZone(val observances: List<Observance>) {
        /** Abweichung, die zu dieser Ortszeit gilt: die zuletzt begonnene Zeit (Sommer- bzw. Normalzeit). */
        fun offsetAt(local: LocalDateTime): ZoneOffset? {
            if (observances.isEmpty()) return null
            var best: Pair<LocalDateTime, Observance>? = null
            for (o in observances) for (year in listOf(local.year - 1, local.year)) {
                val onset = o.onset(year) ?: continue
                if (!onset.isAfter(local) && (best == null || onset.isAfter(best.first))) best = onset to o
            }
            return (best?.second ?: observances.firstOrNull { !it.daylight } ?: observances.first()).to
        }
    }

    private fun observanceOf(daylight: Boolean, props: List<ContentLine>): Observance? {
        val start = props.firstOrNull { it.name == "DTSTART" }?.rawValue?.trim()
            ?.let { runCatching { LocalDateTime.parse(it.take(15), LOCAL) }.getOrNull() } ?: return null
        val to = props.firstOrNull { it.name == "TZOFFSETTO" }?.rawValue?.let(::offset) ?: return null
        val rule = props.firstOrNull { it.name == "RRULE" }?.rawValue?.trim()?.uppercase(Locale.ROOT)
            ?.split(';')?.mapNotNull { part -> part.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }?.toMap()
        return Observance(daylight, start, to, rule)
    }

    /** „+0200“, „-0430“, „+013000“ → Abweichung. */
    private fun offset(raw: String): ZoneOffset? {
        val m = Regex("^([+-])(\\d{2})(\\d{2})(\\d{2})?$").find(raw.trim()) ?: return null
        val sign = if (m.groupValues[1] == "-") -1 else 1
        return runCatching {
            ZoneOffset.ofHoursMinutesSeconds(sign * m.groupValues[2].toInt(), sign * m.groupValues[3].toInt(), sign * m.groupValues[4].ifEmpty { "0" }.toInt())
        }.getOrNull()
    }

    private val DAY_CODES = mapOf(
        DayOfWeek.MONDAY to "MO",
        DayOfWeek.TUESDAY to "TU",
        DayOfWeek.WEDNESDAY to "WE",
        DayOfWeek.THURSDAY to "TH",
        DayOfWeek.FRIDAY to "FR",
        DayOfWeek.SATURDAY to "SA",
        DayOfWeek.SUNDAY to "SU",
    )

    /** „MO“ → Montag (für Wiederholungen „am Mo., Mi.“). */
    fun dayOf(code: String): DayOfWeek? = DAY_CODES.entries.firstOrNull { it.value == code.uppercase(Locale.ROOT) }?.key

    // ---------------------------------------------------------------- Schreiben

    /** Ein VCALENDAR mit genau diesem Termin, Zeilen gefaltet, CRLF. [now] = Zeitstempel (DTSTAMP). */
    fun write(event: CalendarEvent, now: Instant = Instant.now()): String {
        val out = StringBuilder()
        fun line(s: String) = ContentLines.appendFolded(out, s)
        fun esc(s: String) = ContentLines.escape(s)
        line("BEGIN:VCALENDAR")
        line("VERSION:2.0")
        line("PRODID:-//3DNS//MeshUp//EN")
        line("CALSCALE:GREGORIAN")
        line("METHOD:PUBLISH")
        // Eine VTIMEZONE je benannter Zone (feste Abweichungen und UTC gehen als „…Z“).
        listOfNotNull(event.start, event.end).filter { !it.allDay }.mapNotNull { it.zone?.takeIf(::isRegion) }.distinct().forEach { zone ->
            vtimezone(zone, event.start.date.year).forEach(::line)
        }
        line("BEGIN:VEVENT")
        line("UID:" + esc(event.uid ?: (UUID.randomUUID().toString() + "@meshup")))
        line("DTSTAMP:" + UTC.format(now))
        line(timeLine("DTSTART", event.start))
        event.end?.let { line(timeLine("DTEND", it)) }
        line("SUMMARY:" + esc(event.title))
        event.location?.let { line("LOCATION:" + esc(it)) }
        event.description?.let { line("DESCRIPTION:" + esc(it)) }
        event.url?.let { line("URL:" + esc(it)) }
        event.rrule?.let { line("RRULE:$it") }
        line("END:VEVENT")
        line("END:VCALENDAR")
        return out.toString()
    }

    private fun isRegion(zone: ZoneId): Boolean = zone.normalized() !is ZoneOffset

    private fun timeLine(name: String, t: EventTime): String {
        val zone = t.zone
        return when {
            t.time == null -> "$name;VALUE=DATE:" + DATE.format(t.date)
            zone == null -> "$name:" + LOCAL.format(t.dateTime())
            !isRegion(zone) -> "$name:" + UTC.format(t.dateTime().atZone(zone).toInstant())
            else -> "$name;TZID=${zone.id}:" + LOCAL.format(t.dateTime())
        }
    }

    /** VTIMEZONE aus den Regeln der Zone: Sommer- und Normalzeit als Jahresregel, ohne Umstellung nur die Abweichung. */
    internal fun vtimezone(zone: ZoneId, year: Int): List<String> {
        val rules = zone.rules
        val lines = mutableListOf("BEGIN:VTIMEZONE", "TZID:${zone.id}")
        val transitions = rules.transitionRules
        if (transitions.isNotEmpty()) {
            for (r in transitions) {
                val t = r.createTransition(year)
                val daylight = t.offsetAfter.totalSeconds > rules.getStandardOffset(t.instant).totalSeconds
                val kind = if (daylight) "DAYLIGHT" else "STANDARD"
                lines += "BEGIN:$kind"
                // Die Regel gilt ab 1970 (wie bei den meisten Kalendern) – so auch für Termine früh im Jahr.
                lines += "DTSTART:" + LOCAL.format(r.createTransition(1970).dateTimeBefore)
                lines += "TZOFFSETFROM:" + offsetText(t.offsetBefore)
                lines += "TZOFFSETTO:" + offsetText(t.offsetAfter)
                lines += "RRULE:FREQ=YEARLY;BYMONTH=${r.month.value};" + byDay(r)
                lines += "END:$kind"
            }
        } else {
            val offset = offsetText(rules.getOffset(LocalDate.of(year, 1, 1).atStartOfDay().atZone(zone).toInstant()))
            lines += listOf("BEGIN:STANDARD", "DTSTART:19700101T000000", "TZOFFSETFROM:$offset", "TZOFFSETTO:$offset", "END:STANDARD")
        }
        lines += "END:VTIMEZONE"
        return lines
    }

    /**
     * Tag der Umstellung als RRULE-Teil: „BYDAY=-1SU“ (letzter Sonntag – java.time kennt ihn als „Sonntag ab dem 25.“),
     * „BYDAY=2SU“ oder mit BYMONTHDAY.
     */
    private fun byDay(r: ZoneOffsetTransitionRule): String {
        val dow = r.dayOfWeek ?: return "BYMONTHDAY=${r.dayOfMonthIndicator}"
        val code = DAY_CODES.getValue(dow)
        val d = r.dayOfMonthIndicator
        val fixedLength = r.month.minLength() == r.month.maxLength()
        return when {
            d == -1 || (d > 0 && fixedLength && d + 6 == r.month.maxLength()) -> "BYDAY=-1$code"
            d < 0 -> "BYDAY=$code;BYMONTHDAY=" + ((d - 6)..d).joinToString(",")
            (d - 1) % 7 == 0 -> "BYDAY=${(d - 1) / 7 + 1}$code"
            else -> "BYDAY=$code;BYMONTHDAY=" + (d..(d + 6).coerceAtMost(31)).joinToString(",")
        }
    }

    private fun offsetText(o: ZoneOffset): String {
        val total = o.totalSeconds
        val sign = if (total < 0) "-" else "+"
        val abs = kotlin.math.abs(total)
        return "%s%02d%02d".format(Locale.ROOT, sign, abs / 3600, abs / 60 % 60)
    }
}

/**
 * Windows-Zonennamen (Outlook, Exchange) → IANA – die häufigsten; auf Android ergänzt ICU den Rest
 * (siehe cards.CardStore). Stand CLDR windowsZones.xml, Gebiet „001“.
 */
object WindowsZones {
    private val MAP = mapOf(
        "W. Europe Standard Time" to "Europe/Berlin",
        "Central Europe Standard Time" to "Europe/Budapest",
        "Central European Standard Time" to "Europe/Warsaw",
        "Romance Standard Time" to "Europe/Paris",
        "GMT Standard Time" to "Europe/London",
        "Greenwich Standard Time" to "Atlantic/Reykjavik",
        "E. Europe Standard Time" to "Europe/Chisinau",
        "FLE Standard Time" to "Europe/Kiev",
        "GTB Standard Time" to "Europe/Bucharest",
        "Russian Standard Time" to "Europe/Moscow",
        "Turkey Standard Time" to "Europe/Istanbul",
        "Israel Standard Time" to "Asia/Jerusalem",
        "Arabian Standard Time" to "Asia/Dubai",
        "India Standard Time" to "Asia/Calcutta",
        "China Standard Time" to "Asia/Shanghai",
        "Tokyo Standard Time" to "Asia/Tokyo",
        "Korea Standard Time" to "Asia/Seoul",
        "Singapore Standard Time" to "Asia/Singapore",
        "AUS Eastern Standard Time" to "Australia/Sydney",
        "New Zealand Standard Time" to "Pacific/Auckland",
        "Eastern Standard Time" to "America/New_York",
        "Central Standard Time" to "America/Chicago",
        "Mountain Standard Time" to "America/Denver",
        "US Mountain Standard Time" to "America/Phoenix",
        "Pacific Standard Time" to "America/Los_Angeles",
        "Alaskan Standard Time" to "America/Anchorage",
        "Hawaiian Standard Time" to "Pacific/Honolulu",
        "Atlantic Standard Time" to "America/Halifax",
        "E. South America Standard Time" to "America/Sao_Paulo",
        "Argentina Standard Time" to "America/Buenos_Aires",
        "South Africa Standard Time" to "Africa/Johannesburg",
        "Egypt Standard Time" to "Africa/Cairo",
        "UTC" to "UTC",
        "Coordinated Universal Time" to "UTC",
    )

    fun iana(windowsId: String): String? = MAP[windowsId.trim()]
}
