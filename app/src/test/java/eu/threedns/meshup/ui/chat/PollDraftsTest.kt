package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.data.Polls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** Formular „Abstimmung erstellen" (Felder, Umsortieren) und Zeitangaben der „Abstimmungsdetails". */
class PollDraftsTest {
    private fun texts(list: List<OptionDraft>) = list.map { it.text }

    /** Füllt die Felder der Reihe nach, wie beim Tippen. */
    private fun typed(vararg options: String): List<OptionDraft> =
        options.fold(PollDrafts.initial()) { list, text -> PollDrafts.edit(list, list.first { it.text.isEmpty() }.id, text) }

    @Test
    fun `Zurück fragt erst nach, sobald Frage oder eine Antwort Text hat`() {
        assertFalse(PollDrafts.hasInput("", PollDrafts.initial()))
        // Nur Leerzeichen gehen nicht verloren – da fragt niemand nach.
        assertFalse(PollDrafts.hasInput("   ", PollDrafts.initial()))
        assertTrue(PollDrafts.hasInput("Wohin?", PollDrafts.initial()))
        assertTrue(PollDrafts.hasInput("", typed("Pizza")))
        // Wieder geleert: nichts mehr zu verlieren.
        val cleared = typed("Pizza").let { PollDrafts.edit(it, it[0].id, "") }
        assertFalse(PollDrafts.hasInput("", cleared))
    }

    @Test
    fun `Antworten überstehen einen Neuaufbau samt IDs und Reihenfolge`() {
        val list = PollDrafts.move(typed("Pizza", "Pasta", "Salat"), 0, 2)
        val saved = PollDrafts.save(list)
        // Nur, was in ein Bundle passt.
        assertTrue(saved.all { it is Long || it is String })
        val back = PollDrafts.restore(saved)
        assertEquals(list, back)
        // Danach bekommen neue Felder weiter neue IDs.
        val more = PollDrafts.edit(back, back.last().id, "Suppe")
        assertEquals(more.size, more.map { it.id }.toSet().size)
        // Unlesbares ergibt das leere Formular statt eines Absturzes.
        assertEquals(PollDrafts.initial(), PollDrafts.restore(emptyList()))
        assertEquals(PollDrafts.initial(), PollDrafts.restore(listOf("x", 1)))
        assertEquals(PollDrafts.initial(), PollDrafts.restore(listOf(0L, "a", 0L, "b")))
    }

    @Test
    fun `zwei leere Felder am Anfang, beim Tippen ins letzte kommt ein neues dazu`() {
        assertEquals(listOf("", ""), texts(PollDrafts.initial()))
        assertEquals(listOf("Pizza", ""), texts(typed("Pizza")))
        assertEquals(listOf("Pizza", "Pasta", ""), texts(typed("Pizza", "Pasta")))
    }

    @Test
    fun `höchstens zwölf Felder und dann kein leeres mehr`() {
        val full = typed(*Array(Polls.MAX_OPTIONS) { "Antwort ${it + 1}" })
        assertEquals(Polls.MAX_OPTIONS, full.size)
        assertEquals("Antwort 12", full.last().text)
    }

    @Test
    fun `IDs bleiben beim Tippen gleich und neue Felder bekommen neue`() {
        val list = typed("Pizza", "Pasta")
        assertEquals(list.size, list.map { it.id }.toSet().size)
        val again = PollDrafts.edit(list, list[0].id, "Pizza Margherita")
        assertEquals(list.map { it.id }, again.map { it.id })
    }

    @Test
    fun `Leeren des vorletzten Felds lässt nur ein leeres Feld unten`() {
        val list = typed("Pizza", "Pasta")
        val cleared = PollDrafts.edit(list, list[1].id, "")
        assertEquals(listOf("Pizza", ""), texts(cleared))
        // Das Feld, in dem man gerade tippt, bleibt (gleiche ID), das überzählige fällt weg.
        assertEquals(list[1].id, cleared[1].id)
    }

    @Test
    fun `entfernen nimmt die Antwort heraus, bei zwei Feldern wird nur geleert`() {
        val list = typed("Pizza", "Pasta", "Sushi")
        assertEquals(listOf("Pizza", "Sushi", ""), texts(PollDrafts.remove(list, list[1].id)))
        val two = typed("Pizza")
        assertEquals(listOf("", ""), texts(PollDrafts.remove(two, two[0].id)))
    }

    @Test
    fun `geleertes Feld mitten in der Liste verschwindet beim Verlassen, das letzte nie`() {
        val list = typed("Pizza", "Pasta", "Sushi")
        val cleared = list.map { if (it.text == "Pasta") it.copy(text = "") else it }
        assertEquals(listOf("Pizza", "Sushi", ""), texts(PollDrafts.dropIfEmpty(cleared, list[1].id)))
        assertEquals(cleared, PollDrafts.dropIfEmpty(cleared, cleared.last().id))
        assertEquals(list, PollDrafts.dropIfEmpty(list, list[0].id))
    }

    @Test
    fun `umsortieren behält die IDs`() {
        val list = typed("A", "B", "C")
        val moved = PollDrafts.move(list, 0, 2)
        assertEquals(listOf("B", "C", "A", ""), texts(moved))
        assertEquals(list.map { it.id }.toSet(), moved.map { it.id }.toSet())
        assertEquals(list, PollDrafts.move(list, 1, 1))
    }

    @Test
    fun `gezogene Antwort überholt ab halber Höhe und nie das leere Feld unten`() {
        val list = typed("A", "B", "C")
        val height = { _: Int -> 100f }
        assertEquals(0, PollDrafts.dropIndex(list, 0, 49f, height))
        assertEquals(1, PollDrafts.dropIndex(list, 0, 50f, height))
        assertEquals(2, PollDrafts.dropIndex(list, 0, 260f, height))
        // Weiter als bis zur letzten ausgefüllten Antwort geht es nicht.
        assertEquals(2, PollDrafts.dropIndex(list, 0, 900f, height))
        assertEquals(0, PollDrafts.dropIndex(list, 2, -900f, height))
        assertEquals(1, PollDrafts.dropIndex(list, 2, -120f, height))
    }

    @Test
    fun `Versatz eines Platzes ist die Summe der übersprungenen Höhen`() {
        val heights = listOf(100f, 140f, 120f)
        val height = { i: Int -> heights[i] }
        assertEquals(260f, PollDrafts.slotOffset(0, 2, height))
        assertEquals(-240f, PollDrafts.slotOffset(2, 0, height))
        assertEquals(0f, PollDrafts.slotOffset(1, 1, height))
    }

    @Test
    fun `Zeitpunkt einer Stimme wird eingeordnet`() {
        val zone = ZoneId.of("Europe/Berlin")
        fun at(day: Int, hour: Int, minute: Int) = LocalDateTime.of(2026, 10, day, hour, minute).atZone(zone).toInstant().toEpochMilli()
        val now = at(3, 14, 30)
        assertEquals(PollTimes.Kind.NOW, PollTimes.kind(at(3, 14, 30) - 30_000, now, zone))
        // Uhren gehen nicht überall gleich: eine Stimme „aus der Zukunft" ist gerade eben.
        assertEquals(PollTimes.Kind.NOW, PollTimes.kind(now + 5_000, now, zone))
        assertEquals(PollTimes.Kind.MINUTES, PollTimes.kind(at(3, 14, 25), now, zone))
        assertEquals(PollTimes.Kind.TODAY, PollTimes.kind(at(3, 9, 0), now, zone))
        assertEquals(PollTimes.Kind.YESTERDAY, PollTimes.kind(at(2, 23, 0), now, zone))
        assertEquals(PollTimes.Kind.EARLIER, PollTimes.kind(at(1, 12, 0), now, zone))
    }
}
