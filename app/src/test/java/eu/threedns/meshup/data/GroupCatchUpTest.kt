package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupCatchUpTest {
    private val hour = 3600_000L
    private val now = 1_800_000_000_000L

    private fun own(kind: Int = MessageKind.TEXT, sentAt: Long = now, status: Int = MessageStatus.DELIVERED, deleted: Boolean = false, outgoing: Boolean = true) =
        MessageEntity(
            id = "m",
            conversationId = "g",
            senderKey = "ich",
            outgoing = outgoing,
            kind = kind,
            text = "Hallo",
            timestamp = sentAt,
            sentAt = sentAt,
            status = status,
            deleted = deleted,
        )

    @Test
    fun `ab der Änderung beim Admin – nichts aus der Zeit davor`() {
        assertEquals(now - hour, GroupCatchUp.since(now - hour, now))
        // Stand aus der Zukunft (Uhr des Admins geht vor): dann eben nichts.
        assertEquals(now + 5000, GroupCatchUp.since(now + 5000, now))
    }

    @Test
    fun `höchstens einen Tag zurück, auch wenn der Stand länger unterwegs war`() {
        assertEquals(now - GroupCatchUp.WINDOW_MS, GroupCatchUp.since(now - 3 * 24 * hour, now))
    }

    @Test
    fun `nur eigene, gesendete Nachrichten`() {
        assertTrue(GroupCatchUp.eligible(own()))
        assertTrue("auch schon gelesene", GroupCatchUp.eligible(own(status = MessageStatus.READ)))
        assertTrue(GroupCatchUp.eligible(own(kind = MessageKind.IMAGE)))
        assertFalse("fremde", GroupCatchUp.eligible(own(outgoing = false)))
        assertFalse("gelöscht", GroupCatchUp.eligible(own(deleted = true)))
        assertFalse("nie gesendet (Vorbereitung gescheitert)", GroupCatchUp.eligible(own(sentAt = 0)))
        assertFalse("fehlgeschlagen – „Erneut senden“ erreicht alle heutigen Mitglieder", GroupCatchUp.eligible(own(status = MessageStatus.FAILED)))
        assertFalse("Hinweis", GroupCatchUp.eligible(own(kind = MessageKind.SYSTEM)))
        assertFalse("Anruf", GroupCatchUp.eligible(own(kind = MessageKind.CALL)))
    }

    @Test
    fun `nur an die, die sie noch nicht haben`() {
        assertEquals(listOf("cara"), GroupCatchUp.targets(listOf("cara", "dora"), setOf("anna", "dora")))
        assertEquals(listOf("cara"), GroupCatchUp.targets(listOf("cara", "cara"), emptySet()))
        assertTrue(GroupCatchUp.targets(listOf("cara"), setOf("cara")).isEmpty())
    }
}
