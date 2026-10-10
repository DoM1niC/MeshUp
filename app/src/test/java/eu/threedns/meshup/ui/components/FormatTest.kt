package eu.threedns.meshup.ui.components

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

/** Tage als Zahl (epochDay) statt Calendar, Mitternacht, „Heute/Gestern/Wochentag/Datum“ und die Formatierer. */
class FormatTest {
    private val berlin = TimeZone.getTimeZone("Europe/Berlin")
    private lateinit var savedZone: TimeZone
    private lateinit var savedLocale: Locale

    /** 2026-10-10 12:00 in Berlin (Sommerzeit, UTC+2). */
    private val noon = 1_791_626_400_000L

    @Before
    fun setUp() {
        savedZone = TimeZone.getDefault()
        savedLocale = Locale.getDefault()
        TimeZone.setDefault(berlin)
        Locale.setDefault(Locale.GERMANY)
    }

    @After
    fun tearDown() {
        TimeZone.setDefault(savedZone)
        Locale.setDefault(savedLocale)
    }

    @Test
    fun epochDayFollowsTheLocalCalendarDay() {
        val day = Format.epochDay(noon, berlin)
        // 00:30 Ortszeit ist noch derselbe Tag, 23:59 auch – obwohl es in UTC schon bzw. noch der Vortag ist.
        assertEquals(day, Format.epochDay(noon - 11 * 3_600_000L - 30 * 60_000L, berlin))
        assertEquals(day, Format.epochDay(noon + 11 * 3_600_000L + 59 * 60_000L, berlin))
        assertEquals(day + 1, Format.epochDay(noon + 12 * 3_600_000L, berlin))
        assertEquals(day - 1, Format.epochDay(noon - 12 * 3_600_000L - 1, berlin))
        assertTrue(Format.isSameDay(noon, noon + 3_600_000L))
        assertFalse(Format.isSameDay(noon, noon + 12 * 3_600_000L))
    }

    @Test
    fun midnightIsTwelveHoursAfterNoon() {
        assertEquals(12 * 3_600_000L, Format.untilNextDay(noon, berlin))
        assertEquals(1L, Format.untilNextDay(noon + 12 * 3_600_000L - 1, berlin))
        // Genau um Mitternacht: der ganze nächste Tag.
        assertEquals(24 * 3_600_000L, Format.untilNextDay(noon + 12 * 3_600_000L, berlin))
    }

    @Test
    fun dayKinds() {
        val today = 20_000L
        assertEquals(Format.DayKind.TODAY, Format.dayKind(today, today))
        assertEquals(Format.DayKind.YESTERDAY, Format.dayKind(today - 1, today))
        assertEquals(Format.DayKind.WEEKDAY, Format.dayKind(today - 2, today))
        assertEquals(Format.DayKind.WEEKDAY, Format.dayKind(today - 6, today))
        // Eine Woche zurück wäre derselbe Wochentag wie heute: dann das Datum.
        assertEquals(Format.DayKind.DATE, Format.dayKind(today - 7, today))
        // Zukunft (Uhr des Absenders vorgestellt): Datum statt „Heute“.
        assertEquals(Format.DayKind.DATE, Format.dayKind(today + 1, today))
    }

    @Test
    fun timesAndDatesInGerman() {
        assertEquals("12:00", Format.time(noon))
        assertEquals("10. Oktober", Format.date(noon, withYear = false))
        assertEquals("10. Oktober 2026", Format.date(noon, withYear = true))
        assertEquals("10.10.2026, 12:00", Format.fullDateTime(noon))
        // Andere Sprache: eigener Formatierer, nicht der zwischengespeicherte deutsche.
        Locale.setDefault(Locale.US)
        assertEquals("10. October", Format.date(noon, withYear = false))
    }
}
