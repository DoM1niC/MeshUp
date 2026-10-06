package eu.threedns.meshup.devices

import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mehrgeräte Phase 5b: was eine Lieferung des Lückenfüllers hier bewirkt – eine fehlende Nachricht wird genau die Zeile des
 * anderen Geräts (alt, gelesen bzw. ungelesen wie dort, ohne Benachrichtigung), eine vorhandene gleicht nur ihren Zustand
 * nach vorn an; dieselbe Lieferung zweimal ändert nichts.
 */
class GapItemsTest {
    private val now = 1_800_000_000_000L
    private val me = "c".repeat(64)
    private val anna = "a".repeat(64)
    private val myDevice = "d".repeat(64)
    private val otherDevice = "e".repeat(64)
    private val group = "12345678-1234-1234-1234-123456789abc"

    private fun item(
        id: String = "m1",
        chat: String = anna,
        outgoing: Boolean = false,
        kind: Int = MessageKind.TEXT,
        timestamp: Long = now - 30 * GapRules.DAY_MS,
    ) = GapItem(
        id = id,
        chat = chat,
        sender = if (outgoing) me else anna,
        outgoing = outgoing,
        kind = kind,
        timestamp = timestamp,
        sentAt = timestamp - 2_000,
        text = "Hallo",
        read = false,
        status = if (outgoing) MessageStatus.DELIVERED else MessageStatus.DELIVERED,
    )

    @Test
    fun onlyMessagesThatFitThisAccountAreValid() {
        assertTrue(GapItems.valid(item(), me))
        assertTrue(GapItems.valid(item(outgoing = true), me))
        assertTrue(GapItems.valid(item(chat = group), me))
        assertTrue(GapItems.valid(item(id = "m1~0a1b2c3d"), me))
        // Eigene tragen das eigene Konto, fremde ein anderes; im Einzelchat schreibt nur das Gegenüber.
        assertFalse(GapItems.valid(item().copy(sender = me), me))
        assertFalse(GapItems.valid(item(outgoing = true).copy(sender = anna), me))
        assertFalse(GapItems.valid(item().copy(sender = "f".repeat(64)), me))
        // Kein Chat mit sich selbst, keine Hinweise und Anrufe, keine seltsamen IDs.
        assertFalse(GapItems.valid(item(chat = me, outgoing = true), me))
        assertFalse(GapItems.valid(item(kind = MessageKind.SYSTEM), me))
        assertFalse(GapItems.valid(item(kind = MessageKind.CALL), me))
        assertFalse(GapItems.valid(item(id = "../x"), me))
        assertFalse(GapItems.valid(item(chat = "kein-chat"), me))
    }

    @Test
    fun aMissingMessageBecomesTheRowOfTheOtherDeviceOldAndUnreadAsThere() {
        val e = GapItems.entity(item(), me, myDevice, now, null, null, null)!!
        // Alt wie dort – nicht „jetzt“ wie beim Empfang; ungelesen bleibt ungelesen (zählt mit), Benachrichtigung gibt es keine.
        assertEquals(now - 30 * GapRules.DAY_MS, e.timestamp)
        assertFalse(e.read)
        assertEquals(MessageStatus.DELIVERED, e.status)
        assertEquals(0L, e.starredAt)
        assertNull(e.broadcastId)
        // Nie in der Zukunft.
        assertEquals(now, GapItems.entity(item(timestamp = now + 99_999), me, myDevice, now, null, null, null)!!.timestamp)
        // Eigene sind gelesen und abgespielt, ihr Häkchen bleibt.
        val own = GapItems.entity(item(outgoing = true), me, myDevice, now, null, null, null)!!
        assertTrue(own.read)
        assertTrue(own.played)
        assertEquals(MessageStatus.DELIVERED, own.status)
    }

    @Test
    fun aVideoNoteStaysAVideoNote() {
        val offer = eu.threedns.meshup.mesh.protocol.FileOffer(ByteArray(16), "PTV_1.mp4", "video/mp4", 1_000, 262_144, ByteArray(32), ByteArray(32), videoNote = true)
        val note = GapItems.entity(item(kind = MessageKind.FILE).copy(file = offer), me, myDevice, now, "/t.jpg", null, "f")!!
        assertTrue(note.videoNote)
        // Ohne Kennzeichen, ohne Datei hier bzw. als „Einmal ansehen“: ein gewöhnliches Video.
        assertFalse(GapItems.entity(item(kind = MessageKind.FILE).copy(file = offer.copy(videoNote = false)), me, myDevice, now, null, null, "f")!!.videoNote)
        assertFalse(GapItems.entity(item(kind = MessageKind.FILE).copy(file = offer), me, myDevice, now, null, null, null)!!.videoNote)
        assertFalse(GapItems.entity(item(kind = MessageKind.FILE).copy(file = offer, viewOnce = true), me, myDevice, now, null, null, "f")!!.videoNote)
    }

    @Test
    fun stateOnlyExpiredAndInvalidDeliveriesAreNotInserted() {
        assertNull(GapItems.entity(item().copy(full = false), me, myDevice, now, null, null, null))
        assertNull(GapItems.entity(item().copy(expiresAt = now - 1), me, myDevice, now, null, null, null))
        assertNotNull(GapItems.entity(item().copy(expiresAt = now + 1), me, myDevice, now, null, null, null))
        assertNull(GapItems.entity(item().copy(sender = me), me, myDevice, now, null, null, null))
    }

    @Test
    fun deletedViewOnceAndLiveLocationsArriveAsTheyShould() {
        val deleted = GapItems.entity(item().copy(deleted = true, linkUrl = "https://x.de"), me, myDevice, now, "/m.jpg", "/l.jpg", "f")!!
        assertTrue(deleted.deleted)
        assertNull(deleted.text)
        assertNull(deleted.mediaPath)
        assertNull(deleted.linkUrl)
        assertNull(deleted.fileId)
        // „Einmal ansehen“ kommt ohne Medium – eingehend gilt es hier als geöffnet.
        val viewOnce = GapItems.entity(item(kind = MessageKind.IMAGE).copy(viewOnce = true), me, myDevice, now, "/m.jpg", null, null)!!
        assertNull(viewOnce.mediaPath)
        assertEquals(now, viewOnce.viewedAt)
        // Eigener Live-Standort, den das andere Gerät teilt: läuft hier mit dessen Positionen – teilt ihn dieses, gilt es selbst.
        val live = item(outgoing = true, kind = MessageKind.LOCATION).copy(latitude = 50.0, longitude = 8.0, liveUntil = now + 60_000, liveDevice = otherDevice)
        assertEquals(otherDevice, GapItems.entity(live, me, myDevice, now, null, null, null)!!.liveDevice)
        assertNull(GapItems.entity(live.copy(liveDevice = myDevice), me, myDevice, now, null, null, null)!!.liveDevice)
        assertNull(GapItems.entity(live.copy(liveUntil = now - 1), me, myDevice, now, null, null, null)!!.liveDevice)
        // Unsinnige Koordinaten nicht.
        assertNull(GapItems.entity(live.copy(latitude = 91.0), me, myDevice, now, null, null, null)!!.latitude)
    }

    @Test
    fun theStateOfAnExistingMessageOnlyMovesForward() {
        val local = GapItems.entity(item(), me, myDevice, now, null, null, null)!!
        // Gelesen, abgespielt, gelöscht, bearbeitet (neuer): ja.
        val change = GapItems.stateChange(local, item().copy(read = true, deleted = true, full = false))!!
        assertTrue(change.read)
        assertTrue(change.delete)
        val edit = GapItems.stateChange(local.copy(editedAt = 100), item().copy(text = "neu", editedAt = 200))!!
        assertEquals("neu" to 200L, edit.edit)
        // Älter bearbeitet, ungelesen gegen gelesen, nicht gelöscht gegen gelöscht: nichts zurücknehmen.
        assertNull(GapItems.stateChange(local.copy(editedAt = 300), item().copy(text = "alt", editedAt = 200)))
        assertNull(GapItems.stateChange(local.copy(read = true), item().copy(read = false)))
        assertNull(GapItems.stateChange(local.copy(deleted = true, text = null), item()))
        // Eine gelöschte wird nicht mehr bearbeitet.
        assertNull(GapItems.stateChange(local.copy(deleted = true, text = null), item().copy(text = "neu", editedAt = 999)))
        // Abgespielt nur bei Sprachnachrichten, geöffnet nur bei „Einmal ansehen“.
        assertNull(GapItems.stateChange(local, item().copy(played = true)))
        val voice = local.copy(kind = MessageKind.VOICE)
        assertTrue(GapItems.stateChange(voice, item(kind = MessageKind.VOICE).copy(played = true))!!.played)
        val viewOnce = local.copy(viewOnce = true, viewedAt = 0)
        assertEquals(5L, GapItems.stateChange(viewOnce, item().copy(viewOnce = true, viewedAt = 5))!!.viewedAt)
    }

    @Test
    fun theSameDeliveryTwiceChangesNothing() {
        val local = GapItems.entity(item(), me, myDevice, now, null, null, null)!!
        val delivery = item().copy(read = true, text = "neu", editedAt = 200, full = false)
        val change = GapItems.stateChange(local, delivery)!!
        // Wie die App sie anwendet: gelesen und neuer Text.
        val edit = change.edit!!
        val after = local.copy(read = change.read || local.read, text = edit.first, editedAt = edit.second)
        assertNull(GapItems.stateChange(after, delivery))
        // Danach haben beide denselben Zustand – der Vergleich der Tage findet nichts mehr.
        assertEquals(
            GapRules.stateOf(delivery),
            GapRules.state(after.outgoing, after.kind, after.deleted, after.editedAt, after.read, after.played, after.viewOnce, after.viewedAt, after.status),
        )
    }

    @Test
    fun whatComesLateNeverNotifies() {
        // Gewöhnlich: benachrichtigen – außer schon live gehört oder anderswo gelesen.
        assertTrue(GapItems.notifies(heardLive = false, readElsewhere = false, catchUp = false))
        assertFalse(GapItems.notifies(heardLive = true, readElsewhere = false, catchUp = false))
        assertFalse(GapItems.notifies(heardLive = false, readElsewhere = true, catchUp = false))
        // Nachgeliefert (kam während der Kopplung am Hauptgerät an): nie – ungelesen bleibt es trotzdem.
        assertFalse(GapItems.notifies(heardLive = false, readElsewhere = false, catchUp = true))
        val unread = GapItems.entity(item(), me, myDevice, now, null, null, null)!!
        assertFalse(unread.read)
    }

    @Test
    fun receiptsOfOwnMessagesComeAlongForMerging() {
        val own = GapItems.entity(item(outgoing = true), me, myDevice, now, null, null, null)!!
        val receipts = listOf(GapReceipt(anna, sent = 1, delivered = 2, read = 3))
        assertEquals(receipts, GapItems.stateChange(own, item(outgoing = true).copy(receipts = receipts))!!.receipts)
        // Bei fremden Nachrichten gibt es keine Häkchen.
        assertNull(GapItems.stateChange(GapItems.entity(item(), me, myDevice, now, null, null, null)!!, item().copy(receipts = receipts)))
    }
}
