package eu.threedns.meshup.networks

import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.Codec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bearbeiten in Netz-Chats: Texte immer, Bildunterschriften nur mit captionEdit der Bridge (Bridge-Link 1.32). */
class NetEditTest {
    private val t0 = 1_000_000L
    private val whatsapp = NetCaps.parse("""{"edit":2,"edit_max_age":900}""", "whatsapp")
    private val endless = NetCaps.parse("""{"edit":2}""", "telegram")

    private fun message(kind: Int = MessageKind.IMAGE, text: String? = "Am See", status: Int = MessageStatus.SENT) =
        MessageEntity(id = "m", conversationId = "c", senderKey = "k", outgoing = true, kind = kind, text = text, timestamp = t0, sentAt = t0, status = status)

    private fun can(m: MessageEntity, captions: Boolean = true, caps: NetCaps = whatsapp, now: Long = t0 + 1) = NetEdit.can(m, caps, captions, now)

    @Test
    fun captionsNeedTheBridge() {
        for (kind in listOf(MessageKind.IMAGE, MessageKind.FILE)) {
            assertTrue(can(message(kind)))
            assertFalse(can(message(kind), captions = false))
        }
        assertTrue(can(message(MessageKind.TEXT), captions = false))
        assertTrue(NetCaps.captionEdit("""{"captionEdit":true}"""))
        assertFalse(NetCaps.captionEdit("""{"captionEdit":false}"""))
        assertFalse(NetCaps.captionEdit("{}"))
        assertFalse(NetCaps.captionEdit(null))
    }

    @Test
    fun onlyMessagesWithAnEditableCaption() {
        assertFalse(can(message(text = null)))
        assertFalse(can(message(text = " ")))
        assertFalse(can(message().copy(viewOnce = true)))
        assertFalse(can(message(MessageKind.FILE).copy(videoNote = true)))
        assertFalse(can(message(MessageKind.VOICE)))
        assertFalse(can(message(MessageKind.POLL)))
        assertFalse(can(message().copy(outgoing = false)))
        assertFalse(can(message().copy(deleted = true)))
        // Das Netz kennt sie noch nicht.
        assertFalse(can(message(status = MessageStatus.PENDING)))
    }

    @Test
    fun windowOfTheNetworkAndOfTheBridge() {
        assertTrue(can(message(), now = t0 + 900_000))
        assertFalse(can(message(), now = t0 + 900_001))
        assertTrue(can(message(), caps = endless, now = t0 + NetEdit.CAPTION_MAX_AGE_MS))
        assertFalse(can(message(), caps = endless, now = t0 + NetEdit.CAPTION_MAX_AGE_MS + 1))
        // Die Grenze der Bridge gilt nur für Medien.
        assertTrue(can(message(MessageKind.TEXT), caps = endless, now = t0 + 10 * NetEdit.CAPTION_MAX_AGE_MS))
    }

    @Test
    fun meshChatsEditCaptionsOfFilesToo() {
        assertTrue(ChatRepository.canEdit(message(MessageKind.FILE), t0 + 1))
        assertTrue(ChatRepository.canEdit(message(MessageKind.IMAGE), t0 + 1))
        assertFalse(ChatRepository.canEdit(message(MessageKind.FILE, text = null), t0 + 1))
        assertFalse(ChatRepository.canEdit(message(MessageKind.FILE).copy(videoNote = true), t0 + 1))
        assertFalse(ChatRepository.canEdit(message(MessageKind.FILE), t0 + ChatRepository.EDIT_WINDOW_MS + 1))
    }

    @Test
    fun captionIsWrittenOnlyWhenSet() {
        val plain = Payload.Edit("m", "neu", 5)
        assertArrayEquals(Codec.encodePayload(plain), Codec.encodePayload(plain.copy(caption = false)))
        assertEquals(plain.copy(caption = true), Codec.decodePayload(Codec.encodePayload(plain.copy(caption = true))))
    }
}
