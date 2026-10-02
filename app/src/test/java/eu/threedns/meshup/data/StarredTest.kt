package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.ui.chat.albumMetaRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Markierte Nachrichten (Stern): was sich markieren lässt und wie ein Album den Stern zeigt. */
class StarredTest {
    private fun message(id: String, kind: Int = MessageKind.TEXT, deleted: Boolean = false, starredAt: Long = 0, time: Long = 1_000) = MessageEntity(
        id = id,
        conversationId = "c",
        senderKey = "k",
        outgoing = false,
        kind = kind,
        text = "Hallo",
        timestamp = time,
        sentAt = time,
        status = MessageStatus.DELIVERED,
        deleted = deleted,
        starredAt = starredAt,
    )

    private fun row(m: MessageEntity) = MessageRow(m, null, null, null, null, null, null, null, null)

    @Test
    fun everythingSomeoneWroteOrSentCanBeStarred() {
        listOf(MessageKind.TEXT, MessageKind.IMAGE, MessageKind.VOICE, MessageKind.FILE, MessageKind.LOCATION, MessageKind.POLL).forEach {
            assertTrue("Art $it", ChatRepository.canStar(message("m", kind = it)))
        }
    }

    @Test
    fun noticesCallsAndDeletedMessagesCannotBeStarred() {
        assertFalse(ChatRepository.canStar(message("s", kind = MessageKind.SYSTEM)))
        assertFalse(ChatRepository.canStar(message("c", kind = MessageKind.CALL)))
        assertFalse(ChatRepository.canStar(message("d", deleted = true)))
    }

    @Test
    fun albumShowsTheStarAsSoonAsOnePartIsStarred() {
        val plain = listOf(row(message("a", MessageKind.IMAGE, time = 1)), row(message("b", MessageKind.IMAGE, time = 2)))
        assertEquals(0L, albumMetaRow(plain).message.starredAt)
        val oneStarred = listOf(row(message("a", MessageKind.IMAGE, time = 1)), row(message("b", MessageKind.IMAGE, starredAt = 77, time = 2)))
        val meta = albumMetaRow(oneStarred).message
        assertEquals(77L, meta.starredAt)
        // Zeit des letzten Teils, ID des ersten – wie bisher.
        assertEquals(2L, meta.timestamp)
        assertEquals("a", meta.id)
    }
}
