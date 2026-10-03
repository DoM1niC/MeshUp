package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.PollVoteEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PollsTest {
    @Test
    fun `Antworten werden getrimmt, leere und doppelte entfallen`() {
        assertEquals(listOf("Pizza", "Pasta"), Polls.cleanOptions(listOf(" Pizza ", "", "Pasta", "Pizza", "  ")))
    }

    @Test
    fun `weniger als zwei oder mehr als zwölf Antworten gehen nicht`() {
        assertNull(Polls.cleanOptions(listOf("Nur eine", "")))
        assertNull(Polls.cleanOptions((1..13).map { "Antwort $it" }))
        assertEquals(12, Polls.cleanOptions((1..12).map { "Antwort $it" })?.size)
    }

    @Test
    fun `zu lange Antworten werden gekürzt`() {
        val long = "x".repeat(Polls.MAX_OPTION + 50)
        assertEquals(Polls.MAX_OPTION, Polls.cleanOptions(listOf(long, "kurz"))!!.first().length)
    }

    @Test
    fun `Auswahl muss zur Umfrage passen`() {
        assertTrue(Polls.validChoices(setOf(0, 2), optionCount = 3, multiple = true))
        assertFalse(Polls.validChoices(setOf(0, 2), optionCount = 3, multiple = false))
        assertTrue(Polls.validChoices(emptySet(), optionCount = 3, multiple = false))
        assertFalse(Polls.validChoices(setOf(3), optionCount = 3, multiple = true))
        assertFalse(Polls.validChoices(setOf(-1), optionCount = 3, multiple = true))
    }

    @Test
    fun `Antippen wählt ab, nimmt dazu oder wechselt`() {
        assertEquals(setOf(0, 2), Polls.toggle(setOf(0), 2, multiple = true))
        assertEquals(setOf(2), Polls.toggle(setOf(0), 2, multiple = false))
        assertEquals(emptySet<Int>(), Polls.toggle(setOf(1), 1, multiple = false))
        assertEquals(setOf(0), Polls.toggle(setOf(0, 1), 1, multiple = true))
    }

    @Test
    fun `Auszählung je Antwort, neueste Stimme zuerst, zurückgezogene zählen nicht`() {
        val votes = listOf(
            PollVoteEntity("p", "anna", "0,1", at = 10),
            PollVoteEntity("p", "ben", "1", at = 30),
            PollVoteEntity("p", "carl", "", at = 40),
            PollVoteEntity("p", "dora", "1", at = 20),
        )
        val tally = Polls.tally(3, votes)
        assertEquals(listOf("anna"), tally[0].map { it.voterKey })
        assertEquals(listOf("ben", "dora", "anna"), tally[1].map { it.voterKey })
        assertTrue(tally[2].isEmpty())
    }

    @Test
    fun `Stern bei den meisten Stimmen, bei Gleichstand bei allen, ohne Stimmen bei keiner`() {
        assertEquals(setOf(1), Polls.leading(listOf(1, 3, 0)))
        assertEquals(setOf(0, 2), Polls.leading(listOf(2, 1, 2)))
        assertEquals(emptySet<Int>(), Polls.leading(listOf(0, 0)))
        assertEquals(emptySet<Int>(), Polls.leading(emptyList()))
    }

    @Test
    fun `Antworten und Auswahl überstehen das Speichern`() {
        val options = listOf("Ja, \"klar\"", "Nein, danke", "Vielleicht 🤔")
        assertEquals(options, Polls.decodeOptions(Polls.encodeOptions(options)))
        assertEquals(setOf(0, 2), Polls.decodeChoices(Polls.encodeChoices(listOf(2, 0, 2))))
        assertEquals(emptySet<Int>(), Polls.decodeChoices(Polls.encodeChoices(emptyList())))
    }
}
