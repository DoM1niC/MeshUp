package eu.threedns.meshup.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fehlte beim Zeigen ein Profilbild, wird die Benachrichtigung still neu gebaut, sobald es da ist – nur die gezeigten. */
class NotificationAvatarsTest {
    @Test
    fun keysTellPersonsFromChats() {
        val person = NotificationAvatars.person("x:wa:123")
        val chat = NotificationAvatars.chat("x:wa:g1")
        assertEquals("x:wa:123", NotificationAvatars.personKey(person))
        assertNull(NotificationAvatars.chatId(person))
        assertEquals("x:wa:g1", NotificationAvatars.chatId(chat))
        assertNull(NotificationAvatars.personKey(chat))
    }

    @Test
    fun readyNeedsPathAndFile() {
        assertFalse(NotificationAvatars.ready(null) { true })
        assertFalse(NotificationAvatars.ready("/a.jpg") { false })
        assertTrue(NotificationAvatars.ready("/a.jpg") { it == "/a.jpg" })
    }

    @Test
    fun dueOnlyWhereAMissingPictureArrivedAndStillShown() {
        val marco = NotificationAvatars.person("marco")
        val laura = NotificationAvatars.person("laura")
        val group = NotificationAvatars.chat("g")
        val missing = mapOf(1 to setOf(marco), 2 to setOf(laura, group), 3 to setOf(marco))
        // Marcos Bild ist da: seine beiden Benachrichtigungen – die weggewischte (3) nicht.
        assertEquals(listOf(1), NotificationAvatars.due(missing, setOf(1, 2)) { it == marco })
        // Das Gruppenbild reicht für Benachrichtigung 2.
        assertEquals(listOf(1, 2), NotificationAvatars.due(missing, setOf(1, 2, 4)) { it == marco || it == group })
        assertEquals(emptyList<Int>(), NotificationAvatars.due(missing, setOf(1, 2, 3)) { false })
    }
}
