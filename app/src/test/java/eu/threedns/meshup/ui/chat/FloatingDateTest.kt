package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.ui.chat.FloatingDate.Slot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Schwebendes Datum beim Scrollen: welcher Tag oben steht und wann die Pille dem Datumstrenner weicht.
 * Liste 1000 px hoch, Streifen unter dem oberen Rand 40 px; die Chatliste läuft umgekehrt (Neuestes unten).
 */
class FloatingDateTest {
    private val day1 = 1_758_700_000_000L
    private val day2 = day1 + 24 * 3600_000L
    private val band = 40

    private fun msg(time: Long, size: Int = 100) = Slot(0, size, time)
    private fun sep(time: Long, size: Int = 40) = Slot(0, size, time, separator = true)
    private fun other(size: Int) = Slot(0, size, null)

    /** Einträge von unten (Index 0, Neuestes) nach oben übereinander, der unterste bei [from] (Scrollstand). */
    private fun stack(from: Int, vararg items: Slot): List<Slot> {
        var offset = from
        return items.map { s -> s.copy(offset = offset).also { offset += s.size } }
    }

    private fun pick(slots: List<Slot>, start: Int = 0, end: Int = 1000) = FloatingDate.pick(slots, start, end, reverse = true, band = band)

    @Test
    fun theTopmostVisibleMessageGivesTheDay() {
        // Zwölf Nachrichten à 100 px: Die mit Offset 900 steht ganz oben, die darüber sind nicht mehr zu sehen.
        val slots = stack(0, *Array(12) { msg(day2 + it * 60_000L) })
        assertEquals(day2 + 9 * 60_000L, pick(slots))
    }

    @Test
    fun aMessageCutOffAtTheTopStillCounts() {
        // Unten fünf von heute, Trenner „heute“ in der Mitte, oben die von gestern – die oberste nur halb zu sehen.
        val slots = stack(0, msg(day2), msg(day2), msg(day2), msg(day2), msg(day2), sep(day2), msg(day1), msg(day1), msg(day1), msg(day1), msg(day1 + 5))
        assertEquals(day1 + 5, pick(slots))
    }

    @Test
    fun hiddenWhileASeparatorReachesIntoTheBand() {
        // Trenner „heute“ rückt beim Scrollen nach unten (zu Neuerem) an den oberen Rand: Oberkante 20 px unter ihm.
        val slots = stack(0, msg(day2), msg(day2, 900), sep(day2), msg(day1))
        assertNull(pick(slots, end = 1060))
        // 30 px tiefer liegt er außerhalb des Streifens: wieder die Pille mit „gestern“.
        assertEquals(day1, pick(slots, end = 1090))
    }

    @Test
    fun hiddenWhenTheSeparatorOfTheDayIsAtTheTop() {
        // Trenner „gestern“ oben angeschnitten, darunter die Nachrichten von gestern: Er zeigt das Datum schon.
        val slots = stack(0, msg(day1), msg(day1), msg(day1), msg(day1), msg(day1), msg(day1), msg(day1), msg(day1), msg(day1, 160), sep(day1, 60))
        assertNull(pick(slots))
    }

    @Test
    fun hiddenAtTheBeginningOfTheChat() {
        // Ganz oben der Hinweis zur Verschlüsselung (80 px), darunter der Trenner des ersten Tages – außerhalb
        // des Streifens, aber er steht direkt darunter: keine zweite Anzeige desselben Tages.
        val slots = stack(0, msg(day1, 300), msg(day1, 300), msg(day1, 280), sep(day1), other(80))
        assertNull(pick(slots))
    }

    @Test
    fun anUnreadDividerAtTheTopIsSkipped() {
        // „N ungelesene Nachrichten“ oben angeschnitten: Es zählt die Nachricht darunter.
        val slots = stack(0, msg(day2), msg(day2, 860), other(60))
        assertEquals(day2, pick(slots))
    }

    @Test
    fun nothingToShow() {
        assertNull(pick(emptyList()))
        // Nur der Hinweis zur Verschlüsselung (bevor die erste Seite da ist).
        assertNull(pick(stack(0, other(80))))
    }

    @Test
    fun contentPaddingShiftsTheViewport() {
        // Mit 20 px Innenabstand (viewportStart -20, viewportEnd 980): Offset 960 + 40 reicht 20 px über den Rand,
        // der Eintrag ist nur zur Hälfte zu sehen – und oben.
        val slots = listOf(Slot(0, 960, day2), Slot(960, 40, day1))
        assertEquals(day1, pick(slots, start = -20, end = 980))
        // Ganz über dem Rand: nicht mehr zu sehen.
        assertEquals(day2, pick(listOf(Slot(0, 960, day2), Slot(980, 40, day1)), start = -20, end = 980))
    }

    @Test
    fun alsoForAListFromTopToBottom() {
        // Ohne reverseLayout zählen die Offsets von oben.
        val slots = listOf(Slot(-30, 100, day1 + 1), Slot(70, 40, day2, separator = true), Slot(110, 900, day2))
        assertEquals(day1 + 1, FloatingDate.pick(slots, 0, 1000, reverse = false, band = band))
        assertNull(FloatingDate.pick(slots.map { it.copy(offset = it.offset - 50) }, 0, 1000, reverse = false, band = band))
    }
}
