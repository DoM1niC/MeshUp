package eu.threedns.meshup.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Ab wann die Flows des offenen Chats beobachten (älteste geladene Nachricht des Fensters). */
class ChatWindowTest {
    @Test
    fun fullWindowStartsAtTheOldestLoaded() {
        assertEquals(1_000L, ChatWindow.since(previous = null, oldestLoaded = 1_000, loaded = 150, limit = 150))
    }

    @Test
    fun wholeChatLoadedMeansEverything() {
        assertEquals(Long.MIN_VALUE, ChatWindow.since(previous = null, oldestLoaded = 1_000, loaded = 40, limit = 150))
        assertEquals(Long.MIN_VALUE, ChatWindow.since(previous = null, oldestLoaded = null, loaded = 0, limit = 150))
        // Wächst der Chat danach über das Fenster: bleibt alles (er war klein).
        assertEquals(Long.MIN_VALUE, ChatWindow.since(previous = Long.MIN_VALUE, oldestLoaded = 5_000, loaded = 150, limit = 150))
    }

    @Test
    fun onlyGoesBack() {
        // Neue Nachrichten schieben das Fenster weiter: die Zeit bleibt (ein paar mehr, aber kein Neustart der Abfragen).
        assertEquals(1_000L, ChatWindow.since(previous = 1_000, oldestLoaded = 1_200, loaded = 150, limit = 150))
        // Nachladen älterer: weiter zurück.
        assertEquals(400L, ChatWindow.since(previous = 1_000, oldestLoaded = 400, loaded = 300, limit = 300))
    }

    @Test
    fun nothingLoadedYet() {
        assertNull(ChatWindow.since(previous = null, oldestLoaded = null, loaded = 150, limit = 150))
        assertEquals(700L, ChatWindow.since(previous = 700, oldestLoaded = null, loaded = 150, limit = 150))
    }
}
