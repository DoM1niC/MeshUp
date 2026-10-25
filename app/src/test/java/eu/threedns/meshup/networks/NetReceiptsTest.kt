package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.data.db.ReceiptEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bestätigungen aus einem Netz für die Nachrichteninfo: was eine Bestätigung abdeckt und was die Info daraus macht. */
class NetReceiptsTest {
    private val anna = "x:ac8bed5d:whatsapp:lid-111"
    private val ben = "x:ac8bed5d:whatsapp:lid-222"
    private val carl = "x:ac8bed5d:whatsapp:lid-333"
    private val t0 = 1_760_000_000_000L
    private val day = 24 * 3_600_000L

    private fun r(key: String, delivered: Long? = null, read: Long? = null, played: Long? = null) =
        ReceiptEntity("\$m:bridge.meshup.invalid", key, envelopeId = null, sentAt = delivered ?: read, deliveredAt = delivered ?: read, readAt = read, openedAt = played)

    // ------------------------------------------------------------ Was eine Bestätigung abdeckt

    @Test
    fun receiptCoversOnlySinceTheLastConfirmationOrMessageOfTheReader() {
        // Noch nichts bekannt: höchstens eine Woche zurück (der Verlauf aus dem Netz kennt keine Bestätigungen).
        assertEquals(t0 - NetReceipts.WINDOW_MS, NetReceipts.coversFrom(t0, lastConfirmed = null, lastFromReader = null))
        // Schon bis t0 - 1 h gelesen gemeldet: ältere Nachrichten bekommen nicht die neue Zeit.
        assertEquals(t0 - 3_600_000, NetReceipts.coversFrom(t0, lastConfirmed = t0 - 3_600_000, lastFromReader = null))
        // Der Leser hat danach selbst geschrieben – damals hat das Netz sein Lesen gemeldet.
        assertEquals(t0 - 60_000, NetReceipts.coversFrom(t0, lastConfirmed = t0 - 3_600_000, lastFromReader = t0 - 60_000))
        // Uralte Angaben zählen nicht mehr als die Woche.
        assertEquals(t0 - NetReceipts.WINDOW_MS, NetReceipts.coversFrom(t0, lastConfirmed = t0 - 30 * day, lastFromReader = t0 - 10 * day))
    }

    @Test
    fun receiptTimeIsTheNetworkTimeWhenPlausible() {
        val now = t0 + 5_000
        assertEquals(t0, NetReceipts.timeOf(t0, now))
        // Ohne Zeit (0) bzw. aus der Zukunft: die Ankunft.
        assertEquals(now, NetReceipts.timeOf(0, now))
        assertEquals(now, NetReceipts.timeOf(now + 60_000, now))
    }

    // ------------------------------------------------------------ Einzelchat

    @Test
    fun directChatShowsReadDeliveredAndSent() {
        val info = NetReceipts.info(MessageStatus.READ, t0, voice = false, group = false, peerKey = anna, receipts = listOf(r(anna, delivered = t0 + 1_000, read = t0 + 60_000)), readReceipts = true)
        assertEquals(NetReceipts.State.SENT, info.state)
        assertEquals(t0, info.sentAt)
        assertEquals(t0 + 60_000, info.readAt)
        assertEquals(t0 + 1_000, info.deliveredAt)
        assertTrue(info.showRead && info.showDelivered)
        assertFalse(info.readTimeUnknown || info.deliveredTimeUnknown)
        assertEquals(emptyList<NetReceipts.Hint>(), info.hints)
    }

    @Test
    fun directChatWithoutAnyReportShowsOnlySentAndSaysSo() {
        val info = NetReceipts.info(MessageStatus.SENT, t0, voice = false, group = false, peerKey = anna, receipts = emptyList(), readReceipts = true)
        assertEquals(t0, info.sentAt)
        assertFalse(info.showRead)
        assertFalse(info.showDelivered)
        assertEquals(listOf(NetReceipts.Hint.NOTHING_YET), info.hints)
    }

    @Test
    fun deliveredButNotReadShowsReadAsNotYet() {
        val info = NetReceipts.info(MessageStatus.DELIVERED, t0, voice = false, group = false, peerKey = anna, receipts = listOf(r(anna, delivered = t0 + 2_000)), readReceipts = true)
        assertTrue(info.showRead)
        assertNull(info.readAt)
        assertFalse(info.readTimeUnknown)
        assertEquals(t0 + 2_000, info.deliveredAt)
        assertEquals(emptyList<NetReceipts.Hint>(), info.hints)
    }

    @Test
    fun ticksWithoutStoredTimesAreNotInvented() {
        // Blau, aber von vor dem Update (keine Zeile in receipts): „gelesen“, Zeitpunkt nicht bekannt – kein Hinweis „nichts gemeldet“.
        val info = NetReceipts.info(MessageStatus.READ, t0, voice = false, group = false, peerKey = anna, receipts = emptyList(), readReceipts = true)
        assertTrue(info.readTimeUnknown)
        assertTrue(info.deliveredTimeUnknown)
        assertNull(info.readAt)
        assertTrue(info.showRead && info.showDelivered)
        assertEquals(emptyList<NetReceipts.Hint>(), info.hints)
    }

    @Test
    fun voiceMessageSaysThatPlayedIsNotReported() {
        val info = NetReceipts.info(MessageStatus.READ, t0, voice = true, group = false, peerKey = anna, receipts = listOf(r(anna, read = t0 + 5_000)), readReceipts = true)
        assertNull(info.playedAt)
        assertEquals(listOf(NetReceipts.Hint.NO_PLAYED), info.hints)
        // Meldet ein Netz es eines Tages: dann „Abgespielt“ mit Zeit und kein Hinweis.
        val played = NetReceipts.info(MessageStatus.READ, t0, voice = true, group = false, peerKey = anna, receipts = listOf(r(anna, read = t0 + 5_000, played = t0 + 9_000)), readReceipts = true)
        assertEquals(t0 + 9_000, played.playedAt)
        assertEquals(emptyList<NetReceipts.Hint>(), played.hints)
    }

    @Test
    fun voiceMessageWithoutHintWhenTheNetworkReportsPlayed() {
        // Bridge-Link 1.20 (played.v1, WhatsApp): noch nicht abgespielt heißt nur „noch nicht“ – kein Hinweis, dass es fehlt.
        val dm = NetReceipts.info(MessageStatus.READ, t0, voice = true, group = false, peerKey = anna, receipts = listOf(r(anna, read = t0 + 5_000)), readReceipts = true, playedReported = true)
        assertNull(dm.playedAt)
        assertEquals(emptyList<NetReceipts.Hint>(), dm.hints)
        val group = NetReceipts.info(MessageStatus.READ, t0, voice = true, group = true, peerKey = null, receipts = listOf(r(anna, read = t0 + 5_000)), readReceipts = true, playedReported = true)
        assertEquals(listOf(NetReceipts.Hint.NO_GROUP_DELIVERY), group.hints)
    }

    @Test
    fun sendingAndFailedShowNoTimes() {
        val sending = NetReceipts.info(MessageStatus.PENDING, t0, voice = false, group = false, peerKey = anna, receipts = emptyList(), readReceipts = true)
        assertEquals(NetReceipts.State.SENDING, sending.state)
        assertNull(sending.sentAt)
        assertEquals(emptyList<NetReceipts.Hint>(), sending.hints)
        val failed = NetReceipts.info(MessageStatus.FAILED, t0, voice = true, group = true, peerKey = null, receipts = emptyList(), readReceipts = true)
        assertEquals(NetReceipts.State.FAILED, failed.state)
        assertNull(failed.sentAt)
        assertFalse(failed.readByUnknown)
        assertEquals(emptyList<NetReceipts.Hint>(), failed.hints)
    }

    @Test
    fun ownReadReceiptsOffIsMentioned() {
        val info = NetReceipts.info(MessageStatus.DELIVERED, t0, voice = false, group = false, peerKey = anna, receipts = listOf(r(anna, delivered = t0 + 1_000)), readReceipts = false)
        assertEquals(listOf(NetReceipts.Hint.READ_RECEIPTS_OFF), info.hints)
    }

    // ------------------------------------------------------------ Gruppe

    @Test
    fun groupListsReadersNewestFirstAndSaysDeliveriesAreNotReported() {
        val rows = listOf(r(anna, read = t0 + 60_000), r(ben, read = t0 + 120_000), r(carl, read = t0 + 30_000))
        val info = NetReceipts.info(MessageStatus.READ, t0, voice = false, group = true, peerKey = null, receipts = rows, readReceipts = true)
        assertTrue(info.group)
        assertEquals(listOf(ben, anna, carl), info.readBy.map { it.recipientKey })
        assertEquals(emptyList<ReceiptEntity>(), info.deliveredTo)
        assertFalse(info.readByUnknown)
        assertEquals(t0, info.sentAt)
        assertEquals(listOf(NetReceipts.Hint.NO_GROUP_DELIVERY), info.hints)
    }

    @Test
    fun groupWithoutReadersShowsSentAndBothHints() {
        val info = NetReceipts.info(MessageStatus.SENT, t0, voice = true, group = true, peerKey = null, receipts = emptyList(), readReceipts = true)
        assertEquals(emptyList<ReceiptEntity>(), info.readBy)
        assertEquals(listOf(NetReceipts.Hint.NOBODY_READ, NetReceipts.Hint.NO_GROUP_DELIVERY, NetReceipts.Hint.NO_PLAYED), info.hints)
    }

    @Test
    fun groupSortsEachPersonIntoTheHighestStage() {
        // Zustellungen in Gruppen meldet WhatsApp heute nicht – kämen sie, stünden sie unter „Zugestellt an“, ohne Hinweis.
        val rows = listOf(r(anna, delivered = t0 + 1_000), r(ben, read = t0 + 5_000), r(carl, read = t0 + 4_000, played = t0 + 8_000))
        val info = NetReceipts.info(MessageStatus.READ, t0, voice = true, group = true, peerKey = null, receipts = rows, readReceipts = true)
        assertEquals(listOf(carl), info.playedBy.map { it.recipientKey })
        assertEquals(listOf(ben), info.readBy.map { it.recipientKey })
        assertEquals(listOf(anna), info.deliveredTo.map { it.recipientKey })
        assertEquals(emptyList<NetReceipts.Hint>(), info.hints)
    }

    @Test
    fun groupReadWithoutKnownReaders() {
        // Blau aus der Zeit vor dem Update: gelesen, aber wer und wann ist nicht bekannt.
        val info = NetReceipts.info(MessageStatus.READ, t0, voice = false, group = true, peerKey = null, receipts = emptyList(), readReceipts = true)
        assertTrue(info.readByUnknown)
        assertEquals(listOf(NetReceipts.Hint.NO_GROUP_DELIVERY), info.hints)
    }

    @Test
    fun hintKeysAreStableForTheComputer() {
        assertEquals(
            listOf("nothingYet", "nobodyRead", "noGroupDelivery", "noPlayed", "readReceiptsOff"),
            NetReceipts.Hint.entries.map { it.key },
        )
    }
}
