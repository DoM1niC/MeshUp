package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.PinEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Angepinnte Nachrichten: wer darf, wie lange, Reihenfolge der Änderungen und die Grenze von drei. */
class PinsTest {
    private val now = 1_000_000_000L
    private val day = 24 * 3600_000L

    private fun pin(id: String, pinnedAt: Long, until: Long = now + day, changedAt: Long = pinnedAt) =
        PinEntity(messageId = id, conversationId = "c", byKey = "k", pinnedAt = pinnedAt, until = until, changedAt = changedAt)

    private fun message(kind: Int = MessageKind.TEXT, deleted: Boolean = false) = MessageEntity(
        id = "m",
        conversationId = "c",
        senderKey = "k",
        outgoing = false,
        kind = kind,
        text = "Hallo",
        timestamp = 1,
        sentAt = 1,
        deleted = deleted,
    )

    @Test
    fun durationsLikeWhatsApp() {
        assertEquals(listOf(day, 7 * day, 30 * day), Pins.DURATIONS)
        assertTrue(Pins.DEFAULT_DURATION in Pins.DURATIONS)
        assertTrue(Pins.DURATIONS.all { it <= Pins.MAX_DURATION_MS })
    }

    @Test
    fun whoMayPin() {
        // Einzelchat: beide.
        assertTrue(Pins.mayPin(group = false, member = false, admin = false, adminsOnly = false))
        // Gruppe, Standard „alle Mitglieder“.
        assertTrue(Pins.mayPin(group = true, member = true, admin = false, adminsOnly = false))
        // Gruppe nur für Admins: Admins ja, andere nicht.
        assertTrue(Pins.mayPin(group = true, member = true, admin = true, adminsOnly = true))
        assertFalse(Pins.mayPin(group = true, member = true, admin = false, adminsOnly = true))
        // Wer nicht (mehr) Mitglied ist, nie.
        assertFalse(Pins.mayPin(group = true, member = false, admin = true, adminsOnly = false))
    }

    @Test
    fun receivedDurationCountsFromReceiptAndIsBounded() {
        assertEquals(0L, Pins.untilFor(0, now))
        assertEquals(now + 7 * day, Pins.untilFor(7 * day, now))
        assertNull(Pins.untilFor(-1, now))
        assertNull(Pins.untilFor(31 * day + 1, now))
    }

    @Test
    fun olderChangesNeverOverrideNewerOnes() {
        assertTrue(Pins.isNewer(null, 5))
        val existing = pin("a", pinnedAt = 1, changedAt = 10)
        assertFalse(Pins.isNewer(existing, 9))
        assertFalse(Pins.isNewer(existing, 10))
        assertTrue(Pins.isNewer(existing, 11))
    }

    @Test
    fun aFourthPinDisplacesTheOldest() {
        val active = listOf(pin("c", 30), pin("b", 20), pin("a", 10)) // neueste zuerst
        assertEquals(listOf("a"), Pins.displaced(active, "d").map { it.messageId })
        // Dieselbe Nachricht erneut anpinnen (andere Dauer) verdrängt niemanden.
        assertEquals(emptyList<String>(), Pins.displaced(active, "b").map { it.messageId })
        // Bei zwei laufenden ist Platz.
        assertEquals(emptyList<String>(), Pins.displaced(active.take(2), "d").map { it.messageId })
    }

    @Test
    fun onlyRealMessagesCanBePinned() {
        assertTrue(Pins.canPin(message()))
        assertTrue(Pins.canPin(message(MessageKind.IMAGE)))
        assertFalse(Pins.canPin(message(MessageKind.SYSTEM)))
        assertFalse(Pins.canPin(message(MessageKind.CALL)))
        assertFalse(Pins.canPin(message(deleted = true)))
    }

    @Test
    fun noticesInTheChat() {
        val en = ResourceTexts.ENGLISH
        val de = ResourceTexts.GERMAN
        assertEquals("You pinned a message.", Pins.pinnedText(null, en))
        assertEquals("Anna hat eine Nachricht angepinnt.", Pins.pinnedText("Anna", de))
        assertEquals("Du hast festgelegt, dass nur Admins Nachrichten anpinnen dürfen.", Pins.policyText(null, adminsOnly = true, texts = de))
        assertEquals("Ben hat festgelegt, dass alle Mitglieder Nachrichten anpinnen dürfen.", Pins.policyText("Ben", adminsOnly = false, texts = de))
        assertEquals("Ben changed this group's settings to allow only admins to pin messages.", Pins.policyText("Ben", adminsOnly = true, texts = en))
    }
}
