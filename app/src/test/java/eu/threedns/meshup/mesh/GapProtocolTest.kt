package eu.threedns.meshup.mesh

import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.devices.GapDay
import eu.threedns.meshup.devices.GapEvent
import eu.threedns.meshup.devices.GapItem
import eu.threedns.meshup.devices.GapMessage
import eu.threedns.meshup.devices.GapProtocol
import eu.threedns.meshup.mesh.link.FrameType
import eu.threedns.meshup.mesh.link.SecureLink
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lückenfüller (Mehrgeräte Phase 5b) auf dem Draht: kompakt kodiert, nie ein zu großer Frame. */
class GapProtocolTest {
    private val anna = "a".repeat(64)

    @Test
    fun gapMessagesRoundTripAndMediaGoesAsCompactByteStrings() {
        val photo = ByteArray(300_000) { (it * 7).toByte() }
        val item = GapItem(id = "m1", chat = anna, sender = anna, outgoing = false, kind = MessageKind.IMAGE, timestamp = 5, sentAt = 4, media = photo, waveform = byteArrayOf(1, 2))
        val m = GapMessage(GapProtocol.Type.ITEMS, round = 42, items = listOf(item), events = listOf(GapEvent(byteArrayOf(9, 8, 7))))
        val bytes = GapProtocol.encode(m)
        // Kompakt: kaum mehr als das Foto selbst (eine Zahlenliste wäre fast doppelt so groß).
        assertTrue("${bytes.size}", bytes.size < photo.size + 2_000)
        val back = GapProtocol.decode(bytes)!!
        assertEquals(42L, back.round)
        assertArrayEquals(photo, back.items!!.single().media)
        assertArrayEquals(byteArrayOf(9, 8, 7), back.events!!.single().bytes)
        val summary = GapMessage(GapProtocol.Type.SUMMARY, 1, from = 10, to = 20, chats = listOf(anna), days = listOf(GapDay(0, 19_000, 3, byteArrayOf(1, 2, 3))), state = byteArrayOf(5))
        val s = GapProtocol.decode(GapProtocol.encode(summary))!!
        assertEquals(listOf(anna), s.chats)
        assertEquals(3, s.days!!.single().count)
        assertNull(GapProtocol.decode(ByteArray(0)))
        assertNull(GapProtocol.decode(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun aGapFrameNeverExceedsWhatTheConnectionCarries() {
        // Drei große Fotos in einem ITEMS: Es geht nur ein Teil (der Rest kommt in der nächsten Runde) – nie ein zu großer Frame.
        val big = { id: String -> GapItem(id = id, chat = anna, sender = anna, outgoing = false, kind = MessageKind.IMAGE, timestamp = 5, sentAt = 4, media = ByteArray(390_000)) }
        val m = GapMessage(GapProtocol.Type.ITEMS, items = listOf(big("a"), big("b"), big("c")))
        val bytes = GapProtocol.encodeFitting(m)
        assertNotNull(bytes)
        assertTrue(bytes!!.size <= GapProtocol.MAX_FRAME_BYTES)
        assertTrue(bytes.size + 1 <= SecureLink.MAX_FRAME)
        assertEquals(1, GapProtocol.decode(bytes)!!.items!!.size)
        // Eine einzelne Nachricht, die nicht passt: gar nicht senden.
        assertNull(GapProtocol.encodeFitting(GapMessage(GapProtocol.Type.ITEMS, items = listOf(big("x").copy(media = ByteArray(900_000))))))
        // Der Frame-Typ ist neu – ältere Versionen ignorieren ihn.
        assertEquals(0x27, FrameType.GAP)
    }
}
