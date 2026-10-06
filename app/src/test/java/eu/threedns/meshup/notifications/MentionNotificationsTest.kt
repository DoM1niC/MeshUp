package eu.threedns.meshup.notifications

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Erwähnungen und Benachrichtigungen wie bei WhatsApp: Stumme Chats melden sich, wenn ich (oder alle) erwähnt bin. */
class MentionNotificationsTest {

    private fun msg(id: String, mentionsMe: Boolean = false, outgoing: Boolean = false, deleted: Boolean = false) = MessageEntity(
        id = id,
        conversationId = "g",
        senderKey = if (outgoing) "me" else "anna",
        outgoing = outgoing,
        kind = MessageKind.TEXT,
        text = "Hallo",
        timestamp = id.hashCode().toLong(),
        sentAt = 1,
        read = false,
        deleted = deleted,
        mentionsMe = mentionsMe,
    )

    @Test
    fun notMutedShowsEverything() {
        val unread = listOf(msg("1"), msg("2", mentionsMe = true))
        assertEquals(unread, MentionNotifications.shown(muted = false, unread))
        assertTrue(MentionNotifications.allowed(muted = false, unread))
        assertTrue(MentionNotifications.allowed(muted = false, emptyList()))
    }

    @Test
    fun mutedButMentionedShowsOnlyTheMentions() {
        val unread = listOf(msg("1"), msg("2", mentionsMe = true), msg("3"))
        assertEquals(listOf("2"), MentionNotifications.shown(muted = true, unread).map { it.id })
        assertTrue(MentionNotifications.allowed(muted = true, unread))
        assertTrue(MentionNotifications.marked(MentionNotifications.shown(muted = true, unread)))
    }

    @Test
    fun mutedWithoutMentionStaysSilent() {
        val unread = listOf(msg("1"), msg("2"))
        assertTrue(MentionNotifications.shown(muted = true, unread).isEmpty())
        assertFalse(MentionNotifications.allowed(muted = true, unread))
        assertFalse(MentionNotifications.marked(unread))
    }

    @Test
    fun ownAndDeletedNeverCount() {
        // Eigene Nachrichten (auch von einem anderen eigenen Gerät) und gelöschte melden sich nie.
        val unread = listOf(msg("1", mentionsMe = true, outgoing = true), msg("2", mentionsMe = true, deleted = true))
        assertFalse(MentionNotifications.allowed(muted = true, unread))
        assertFalse(MentionNotifications.marked(unread))
    }
}
