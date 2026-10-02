package eu.threedns.meshup.data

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
    fun `Antworten und Auswahl überstehen das Speichern`() {
        val options = listOf("Ja, \"klar\"", "Nein, danke", "Vielleicht 🤔")
        assertEquals(options, Polls.decodeOptions(Polls.encodeOptions(options)))
        assertEquals(setOf(0, 2), Polls.decodeChoices(Polls.encodeChoices(listOf(2, 0, 2))))
        assertEquals(emptySet<Int>(), Polls.decodeChoices(Polls.encodeChoices(emptyList())))
    }
}
