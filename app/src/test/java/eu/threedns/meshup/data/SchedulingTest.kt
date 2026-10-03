package eu.threedns.meshup.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** Geplante Nachrichten: gültige Zeitpunkte, Datum + Uhrzeit, Vorschlag und Art des Weckers. */
class SchedulingTest {
    private val berlin = ZoneId.of("Europe/Berlin")

    private fun at(text: String): Long = ZonedDateTime.parse(text).toInstant().toEpochMilli()

    private fun utcMidnight(date: String): Long = Instant.parse("${date}T00:00:00Z").toEpochMilli()

    @Test
    fun onlyFutureTimesUpToAYear() {
        val now = at("2026-10-03T18:00+02:00[Europe/Berlin]")
        assertFalse(Scheduling.isValid(now, now))
        assertFalse(Scheduling.isValid(now - 60_000, now))
        assertTrue(Scheduling.isValid(now + 60_000, now))
        assertTrue(Scheduling.isValid(now + Scheduling.MAX_AHEAD_MS, now))
        assertFalse(Scheduling.isValid(now + Scheduling.MAX_AHEAD_MS + 1, now))
    }

    @Test
    fun exactAlarmOnlyWhenAllowed() {
        assertEquals(Scheduling.Alarm.EXACT, Scheduling.alarmFor(exactAllowed = true))
        assertEquals(Scheduling.Alarm.WINDOW, Scheduling.alarmFor(exactAllowed = false))
        // Kürzeres Fenster nimmt Android ab Version 12 nicht an.
        assertEquals(10 * 60_000L, Scheduling.INEXACT_WINDOW_MS)
    }

    @Test
    fun dateFromThePickerAndTimeBecomeALocalPointInTime() {
        // Der Datumswähler liefert Mitternacht in UTC; 18:30 gilt in der lokalen Zone.
        assertEquals(at("2026-10-03T18:30+02:00[Europe/Berlin]"), Scheduling.combine(utcMidnight("2026-10-03"), 18, 30, berlin))
        // Winterzeit: eine Stunde weniger Abstand zu UTC.
        assertEquals(at("2026-12-24T09:05+01:00[Europe/Berlin]"), Scheduling.combine(utcMidnight("2026-12-24"), 9, 5, berlin))
        // Zeitumstellung im Frühjahr: 02:30 gibt es nicht – dann die nächste gültige Zeit.
        assertEquals(at("2027-03-28T03:30+02:00[Europe/Berlin]"), Scheduling.combine(utcMidnight("2027-03-28"), 2, 30, berlin))
    }

    @Test
    fun localDateForThePicker() {
        // Kurz vor Mitternacht in Berlin ist es in UTC noch derselbe Tag – gemeint ist der lokale.
        assertEquals(utcMidnight("2026-10-03"), Scheduling.dateUtcMillis(at("2026-10-03T23:30+02:00[Europe/Berlin]"), berlin))
        assertEquals(utcMidnight("2026-10-04"), Scheduling.dateUtcMillis(at("2026-10-04T00:30+02:00[Europe/Berlin]"), berlin))
    }

    @Test
    fun suggestionLeavesAtLeastHalfAnHour() {
        assertEquals(at("2026-10-03T19:00+02:00[Europe/Berlin]"), Scheduling.suggestion(at("2026-10-03T18:10+02:00[Europe/Berlin]"), berlin))
        assertEquals(at("2026-10-03T20:00+02:00[Europe/Berlin]"), Scheduling.suggestion(at("2026-10-03T18:40+02:00[Europe/Berlin]"), berlin))
    }

    @Test
    fun todayAndTomorrow() {
        val now = at("2026-10-03T22:00+02:00[Europe/Berlin]")
        assertEquals(0L, Scheduling.daysFromToday(at("2026-10-03T23:59+02:00[Europe/Berlin]"), now, berlin))
        assertEquals(1L, Scheduling.daysFromToday(at("2026-10-04T08:00+02:00[Europe/Berlin]"), now, berlin))
        assertEquals(7L, Scheduling.daysFromToday(at("2026-10-10T08:00+02:00[Europe/Berlin]"), now, berlin))
    }
}
