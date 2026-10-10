package eu.threedns.meshup.location

import org.junit.Assert.assertEquals
import org.junit.Test

/** Wer den Live-Standort sieht – für die Benachrichtigung: höchstens drei Namen, der Rest als Zahl. */
class LiveShareTest {
    private val more = "%1\$s und %2\$d weitere"

    @Test
    fun names() {
        assertEquals("Ben", LiveShare.names(listOf("Ben"), more))
        assertEquals("Ben, Anna", LiveShare.names(listOf("Ben", "Anna", "Ben", " "), more))
        assertEquals("Ben, Anna, Cleo", LiveShare.names(listOf("Ben", "Anna", "Cleo"), more))
        assertEquals("Ben, Anna, Cleo und 2 weitere", LiveShare.names(listOf("Ben", "Anna", "Cleo", "Dora", "Emil"), more))
        assertEquals("", LiveShare.names(emptyList(), more))
    }

    @Test
    fun sameStateMeansNoRepost() {
        assertEquals(LiveShare(listOf("Ben"), "k", 10, 5, 3f), LiveShare(listOf("Ben"), "k", 10, 5, 3f))
    }
}
