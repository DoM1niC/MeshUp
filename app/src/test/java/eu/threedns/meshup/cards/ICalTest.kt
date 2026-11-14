package eu.threedns.meshup.cards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

class ICalTest {
    private val berlin = ZoneId.of("Europe/Berlin")

    @Test
    fun `Termin mit Zeitzone, Escapes, gefalteter Beschreibung und Wiederholung`() {
        val text = """
            BEGIN:VCALENDAR
            VERSION:2.0
            PRODID:-//Test//DE
            BEGIN:VEVENT
            UID:abc-123@example.com
            DTSTAMP:20261001T080000Z
            DTSTART;TZID=Europe/Berlin:20261006T140000
            DTEND;TZID=Europe/Berlin:20261006T153000
            SUMMARY:Teamtreffen\, Raum 3\; Kaffee ☕
            LOCATION:Büro Köln
            DESCRIPTION:Agenda:\n1. Zahlen\n2. Ausblick – eine längere Beschreibung, d
             ie gefaltet wurde.
            RRULE:FREQ=WEEKLY;BYDAY=MO,WE;UNTIL=20261231T225959Z
            BEGIN:VALARM
            ACTION:DISPLAY
            DESCRIPTION:Erinnerung
            TRIGGER:-PT15M
            END:VALARM
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()
        val e = ICal.parse(text).single()
        assertEquals("Teamtreffen, Raum 3; Kaffee ☕", e.title)
        assertEquals(EventTime(LocalDate.of(2026, 10, 6), LocalTime.of(14, 0), berlin), e.start)
        assertEquals(EventTime(LocalDate.of(2026, 10, 6), LocalTime.of(15, 30), berlin), e.end)
        assertEquals("Büro Köln", e.location)
        // Die Beschreibung der Erinnerung (VALARM) überschreibt nichts.
        assertEquals("Agenda:\n1. Zahlen\n2. Ausblick – eine längere Beschreibung, die gefaltet wurde.", e.description)
        assertEquals("FREQ=WEEKLY;BYDAY=MO,WE;UNTIL=20261231T225959Z", e.rrule)
        assertEquals("abc-123@example.com", e.uid)
        assertTrue(!e.allDay)
    }

    @Test
    fun `UTC, schwebend, ganztägig und Dauer statt Ende`() {
        fun one(body: String) = ICal.parse("BEGIN:VCALENDAR\nBEGIN:VEVENT\nSUMMARY:x\n$body\nEND:VEVENT\nEND:VCALENDAR").single()
        val utc = one("DTSTART:20261006T120000Z\nDTEND:20261006T130000Z")
        assertEquals(ZoneOffset.UTC, utc.start.zone)
        assertEquals(Instant.parse("2026-10-06T12:00:00Z"), utc.start.instant(berlin))
        val floating = one("DTSTART:20261006T090000")
        assertNull(floating.start.zone)
        assertEquals(floating.start, floating.effectiveEnd)
        val allDay = one("DTSTART;VALUE=DATE:20261224\nDTEND;VALUE=DATE:20261227")
        assertTrue(allDay.allDay)
        assertEquals(LocalDate.of(2026, 12, 27), allDay.effectiveEnd.date)
        // Ganztägig ohne Ende: ein Tag.
        assertEquals(LocalDate.of(2026, 12, 25), one("DTSTART;VALUE=DATE:20261224").effectiveEnd.date)
        val duration = one("DTSTART;TZID=Europe/Berlin:20261006T230000\nDURATION:PT1H30M")
        assertEquals(EventTime(LocalDate.of(2026, 10, 7), LocalTime.of(0, 30), berlin), duration.end)
        val days = one("DTSTART;VALUE=DATE:20261001\nDURATION:P1W")
        assertEquals(LocalDate.of(2026, 10, 8), days.end?.date)
    }

    @Test
    fun `Übergroße Dauer aus fremder Datei wirft nicht – der Termin bleibt ohne Ende`() {
        fun one(body: String) = ICal.parse("BEGIN:VCALENDAR\nBEGIN:VEVENT\nSUMMARY:x\n$body\nEND:VEVENT\nEND:VCALENDAR").single()
        // 20 Ziffern: passt in keine Zahl.
        val digits = one("DTSTART:20260101T100000Z\nDURATION:P99999999999999999999D")
        assertNull(digits.end)
        assertEquals(digits.start, digits.effectiveEnd)
        // Gültige Zahl, aber jenseits des Kalenders – mit Uhrzeit und ganztägig.
        assertNull(one("DTSTART:20260101T100000Z\nDURATION:P999999999999D").end)
        val allDay = one("DTSTART;VALUE=DATE:20260101\nDURATION:P999999999999D")
        assertNull(allDay.end)
        assertEquals(LocalDate.of(2026, 1, 2), allDay.effectiveEnd.date)
        assertNull(one("DTSTART:20260101T100000Z\nDURATION:P9223372036854775807W").end)
        assertNull(one("DTSTART:20260101T100000Z\nDURATION:PT9223372036854775807H").end)
        // Über die Karte gelesen ebenso: eine Karte, kein Absturz.
        val text = "BEGIN:VCALENDAR\nBEGIN:VEVENT\nSUMMARY:x\nDTSTART:20260101T100000Z\nDURATION:P99999999999999999999D\nEND:VEVENT\nEND:VCALENDAR"
        assertEquals("x", Cards.receive(null, text)?.summary?.lines()?.first())
    }

    @Test
    fun `Outlook mit Windows-Zonennamen, unbekannte Zone über VTIMEZONE, Mozilla-Präfix`() {
        val outlook = """
            BEGIN:VCALENDAR
            BEGIN:VTIMEZONE
            TZID:W. Europe Standard Time
            BEGIN:STANDARD
            DTSTART:16010101T030000
            TZOFFSETFROM:+0200
            TZOFFSETTO:+0100
            RRULE:FREQ=YEARLY;BYDAY=-1SU;BYMONTH=10
            END:STANDARD
            BEGIN:DAYLIGHT
            DTSTART:16010101T020000
            TZOFFSETFROM:+0100
            TZOFFSETTO:+0200
            RRULE:FREQ=YEARLY;BYDAY=-1SU;BYMONTH=3
            END:DAYLIGHT
            END:VTIMEZONE
            BEGIN:VEVENT
            SUMMARY:Outlook
            DTSTART;TZID=W. Europe Standard Time:20260715T100000
            DTEND;TZID=W. Europe Standard Time:20260715T110000
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()
        assertEquals(berlin, ICal.parse(outlook).single().start.zone)
        // Gleicher Kalender, aber eine Zone, die niemand kennt: die Abweichung aus der VTIMEZONE – Sommer und Winter.
        val custom = outlook.replace("W. Europe Standard Time", "Meine Firmenzeit")
        assertEquals(ZoneOffset.ofHours(2), ICal.parse(custom).single().start.zone)
        val winter = custom.replace("20260715", "20260115")
        assertEquals(ZoneOffset.ofHours(1), ICal.parse(winter).single().start.zone)
        // Kurz nach der Umstellung im Oktober (25.10.2026, 3 Uhr) schon wieder Winterzeit.
        assertEquals(ZoneOffset.ofHours(1), ICal.parse(custom.replace("20260715T100000", "20261025T040000")).single().start.zone)
        assertEquals(ZoneOffset.ofHours(2), ICal.parse(custom.replace("20260715T100000", "20261024T120000")).single().start.zone)
        val mozilla = "BEGIN:VEVENT\nSUMMARY:M\nDTSTART;TZID=/mozilla.org/20050126_1/Europe/Berlin:20261006T140000\nEND:VEVENT"
        assertEquals(berlin, ICal.parse(mozilla).single().start.zone)
        // Unbekannt und ohne VTIMEZONE: schwebend (Ortszeit).
        assertNull(ICal.parse("BEGIN:VEVENT\nSUMMARY:?\nDTSTART;TZID=Nirgendwo:20261006T140000\nEND:VEVENT").single().start.zone)
    }

    @Test
    fun `Ausnahmen einer Serie zählen nicht als eigener Termin, kaputte Termine fallen weg`() {
        val text = "BEGIN:VCALENDAR\n" +
            "BEGIN:VEVENT\nUID:s\nSUMMARY:Serie\nDTSTART:20261005T090000Z\nRRULE:FREQ=DAILY;COUNT=5\nEND:VEVENT\n" +
            "BEGIN:VEVENT\nUID:s\nRECURRENCE-ID:20261006T090000Z\nSUMMARY:Verschoben\nDTSTART:20261006T110000Z\nEND:VEVENT\n" +
            "BEGIN:VEVENT\nSUMMARY:Ohne Beginn\nEND:VEVENT\n" +
            "END:VCALENDAR"
        assertEquals(listOf("Serie"), ICal.parse(text).map { it.title })
        // Merkwürdige RRULE wird nicht durchgereicht.
        val odd = ICal.parse("BEGIN:VEVENT\nSUMMARY:x\nDTSTART:20261005T090000Z\nRRULE:FREQ=DAILY;X=<script>\nEND:VEVENT").single()
        assertNull(odd.rrule)
    }

    @Test
    fun `Schreiben und wieder Lesen – mit Zone, ganztägig, schwebend, UTC`() {
        val now = Instant.parse("2026-10-03T10:00:00Z")
        val events = listOf(
            CalendarEvent(
                title = "Grillen am See; mit allen, die Zeit haben – 🔥",
                start = EventTime(LocalDate.of(2026, 7, 4), LocalTime.of(18, 0), berlin),
                end = EventTime(LocalDate.of(2026, 7, 4), LocalTime.of(23, 0), berlin),
                location = "Wannsee, Strandbad",
                description = "Bitte mitbringen:\n- Würstchen\n- Salat\\Brot",
                url = "https://example.com/grillen",
                rrule = "FREQ=YEARLY",
                uid = "grillen-1@meshup",
            ),
            CalendarEvent(title = "Urlaub", start = EventTime(LocalDate.of(2026, 8, 1)), end = EventTime(LocalDate.of(2026, 8, 15))),
            CalendarEvent(title = "Aufwachen", start = EventTime(LocalDate.of(2026, 10, 6), LocalTime.of(7, 0))),
            CalendarEvent(title = "Call", start = EventTime(LocalDate.of(2026, 10, 6), LocalTime.of(15, 0), ZoneOffset.UTC)),
        )
        for (e in events) {
            val text = ICal.write(e, now)
            text.split("\r\n").forEach { assertTrue("zu lang: $it", it.toByteArray().size <= 75) }
            assertTrue(text.contains("DTSTAMP:20261003T100000Z"))
            val back = ICal.parse(text).single()
            assertEquals(e.title, back.title)
            assertEquals(e.start, back.start)
            assertEquals(e.end, back.end)
            assertEquals(e.location, back.location)
            assertEquals(e.description, back.description)
            assertEquals(e.url, back.url)
            assertEquals(e.rrule, back.rrule)
            if (e.uid != null) assertEquals(e.uid, back.uid) else assertTrue(back.uid!!.endsWith("@meshup"))
        }
    }

    @Test
    fun `VTIMEZONE aus den Regeln der Zone – und zurückgelesen stimmen die Abweichungen`() {
        val lines = ICal.vtimezone(berlin, 2026)
        assertEquals("TZID:Europe/Berlin", lines[1])
        assertTrue(lines.contains("BEGIN:DAYLIGHT"))
        assertTrue(lines.contains("RRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=-1SU"))
        assertTrue(lines.contains("RRULE:FREQ=YEARLY;BYMONTH=10;BYDAY=-1SU"))
        assertTrue(lines.contains("TZOFFSETTO:+0200"))
        // Ohne Sommerzeit nur die Abweichung.
        val tokyo = ICal.vtimezone(ZoneId.of("Asia/Tokyo"), 2026)
        assertTrue(tokyo.contains("TZOFFSETTO:+0900") && !tokyo.contains("BEGIN:DAYLIGHT"))
        // Gleiche Regeln unter fremdem Namen: Der eigene Leser rechnet daraus dieselben Abweichungen wie java.time.
        for (zone in listOf("America/New_York", "Australia/Sydney", "Europe/London", "America/Sao_Paulo")) {
            val id = ZoneId.of(zone)
            val tz = ICal.vtimezone(id, 2026).joinToString("\n").replace("TZID:$zone", "TZID:Fremd")
            for (month in 1..12) {
                val start = LocalDate.of(2026, month, 10).atTime(12, 0)
                val text = "BEGIN:VCALENDAR\n$tz\nBEGIN:VEVENT\nSUMMARY:x\nDTSTART;TZID=Fremd:${start.toString().replace("-", "").replace(":", "")}00\nEND:VEVENT\nEND:VCALENDAR"
                assertEquals("$zone $month", id.rules.getOffset(start), ICal.parse(text).single().start.zone)
            }
        }
    }
}
