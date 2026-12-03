package eu.threedns.meshup.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertedMessagesTest {
    private var stored: String? = null
    private fun alerted() = AlertedMessages({ stored }, { stored = it })

    @Test
    fun `erste Meldung klingelt, dieselbe noch einmal nicht`() {
        val a = alerted()
        assertTrue(a.alert("chat", listOf("m1")))
        assertFalse(a.alert("chat", listOf("m1")))
    }

    @Test
    fun `eine neue Nachricht klingelt wieder`() {
        val a = alerted()
        assertTrue(a.alert("chat", listOf("m1")))
        assertTrue(a.alert("chat", listOf("m1", "m2")))
        assertFalse(a.alert("chat", listOf("m1", "m2")))
        assertFalse(a.alert("chat", listOf("m2")))
    }

    @Test
    fun `Chats sind getrennt`() {
        val a = alerted()
        assertTrue(a.alert("a", listOf("m1")))
        assertTrue(a.alert("b", listOf("m1")))
    }

    @Test
    fun `nach einem Neustart des Prozesses weiter bekannt`() {
        assertTrue(alerted().alert("x:netz_chat", listOf("m1", "m2~abcdef12")))
        assertFalse(alerted().alert("x:netz_chat", listOf("m2~abcdef12", "m1")))
        assertTrue(alerted().alert("x:netz_chat", listOf("m3")))
    }

    @Test
    fun `ohne Nachrichten klingelt nichts`() {
        assertFalse(alerted().alert("chat", emptyList()))
    }

    @Test
    fun `nur die letzten Chats und Nachrichten bleiben`() {
        val a = alerted()
        repeat(AlertedMessages.MAX_CHATS + 5) { a.alert("chat$it", listOf("m")) }
        val chats = AlertedMessages.decode(stored)
        assertEquals(AlertedMessages.MAX_CHATS, chats.size)
        assertFalse("chat0" in chats)
        a.alert("lang", (1..AlertedMessages.MAX_MESSAGES + 8).map { "m$it" })
        assertEquals(AlertedMessages.MAX_MESSAGES, AlertedMessages.decode(stored)["lang"]!!.size)
        // Die neuesten sind noch bekannt.
        assertFalse(a.alert("lang", listOf("m${AlertedMessages.MAX_MESSAGES + 8}")))
    }

    @Test
    fun `kaputter Text wird überlesen`() {
        assertEquals(mapOf("a" to listOf("1", "2")), AlertedMessages.decode("ohne-tab\n\ta\na\t1 2\nb\t"))
    }
}
