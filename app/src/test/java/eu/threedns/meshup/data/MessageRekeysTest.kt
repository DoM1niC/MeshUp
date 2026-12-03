package eu.threedns.meshup.data

import org.junit.Assert.assertEquals
import org.junit.Test

class MessageRekeysTest {
    @Test
    fun `unbekannte ID bleibt sie selbst`() {
        val moves = MessageRekeys.Moves()
        assertEquals("a", moves.current("a"))
        assertEquals("a", moves.first("a"))
    }

    @Test
    fun `neue ID wird gefunden, der Schlüssel bleibt die erste`() {
        val moves = MessageRekeys.Moves().with("txn", "event")
        assertEquals("event", moves.current("txn"))
        assertEquals("event", moves.current("event"))
        assertEquals("txn", moves.first("event"))
    }

    @Test
    fun `Kette folgt bis zur letzten ID`() {
        val moves = MessageRekeys.Moves().with("a", "b").with("b", "c")
        assertEquals("c", moves.current("a"))
        assertEquals("a", moves.first("c"))
    }

    @Test
    fun `gleiche ID ändert nichts`() {
        assertEquals(MessageRekeys.Moves(), MessageRekeys.Moves().with("a", "a"))
    }

    @Test
    fun `nur die letzten Einträge bleiben`() {
        var moves = MessageRekeys.Moves()
        repeat(MessageRekeys.MAX + 10) { moves = moves.with("old$it", "new$it") }
        assertEquals(MessageRekeys.MAX, moves.forward.size)
        assertEquals("old0", moves.current("old0"))
        assertEquals("new${MessageRekeys.MAX + 9}", moves.current("old${MessageRekeys.MAX + 9}"))
    }
}
