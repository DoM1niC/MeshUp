package eu.threedns.meshup.mesh

import eu.threedns.meshup.cards.CardField
import eu.threedns.meshup.cards.Cards
import eu.threedns.meshup.cards.ContactCard
import eu.threedns.meshup.cards.VCard
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.EnvelopeCrypto
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.PayloadBudget
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.Cbor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** So sah eine Nachricht auf dem Draht vor den Karten aus (Stand 4d8b92c, Auszug mit gleichen Namen). */
@Serializable
private sealed class PreCardPayload {
    @Serializable
    @SerialName("msg")
    data class Message(val id: String, val sentAt: Long, val groupId: String? = null, val text: String? = null, val replyTo: String? = null, val forwarded: Boolean = false) : PreCardPayload()
}

class CardProtocolTest {
    /** Wie Codec in älteren Versionen: unbekannte Felder überlesen. */
    private val oldCbor = Cbor { ignoreUnknownKeys = true }

    private val vcard = VCard.write(listOf(ContactCard(formattedName = "Max Mustermann", phones = listOf(CardField("+49 170 1234567", setOf("cell"))))))

    @Test
    fun cardFieldsRoundTrip() {
        val msg = Payload.Message(id = "c1", sentAt = 1, text = "👤 Max Mustermann\n📞 +49 170 1234567", vcard = vcard)
        val back = Codec.decodePayload(Codec.encodePayload(msg)) as Payload.Message
        assertEquals(vcard, back.vcard)
        assertNull(back.ics)
        val ics = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nSUMMARY:x\r\nDTSTART:20261006T120000Z\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
        assertEquals(ics, (Codec.decodePayload(Codec.encodePayload(Payload.Message(id = "e1", sentAt = 1, text = "📅 x", ics = ics))) as Payload.Message).ics)
    }

    @Test
    fun olderVersionsSeeTheReadableText() {
        val text = "👤 Max Mustermann\n📞 +49 170 1234567 (Mobil)"
        val msg = Payload.Message(id = "c1", sentAt = 7, text = text, replyTo = "r1", forwarded = true, vcard = vcard)
        val old = oldCbor.decodeFromByteArray(PreCardPayload.serializer(), Codec.encodePayload(msg)) as PreCardPayload.Message
        assertEquals(text, old.text)
        assertEquals("r1", old.replyTo)
        assertTrue(old.forwarded)
    }

    @Test
    fun withoutCardTheBytesStayTheSame() {
        val plain = Payload.Message(id = "t1", sentAt = 1, text = "Hallo")
        val old = PreCardPayload.Message(id = "t1", sentAt = 1, text = "Hallo")
        assertArrayEquals(oldCbor.encodeToByteArray(PreCardPayload.serializer(), old), Codec.encodePayload(plain))
        // Und neue Versionen lesen Nachrichten der älteren ohne Karte.
        assertNull((Codec.decodePayload(oldCbor.encodeToByteArray(PreCardPayload.serializer(), old)) as Payload.Message).vcard)
    }

    @Test
    fun largestCardWithFallbackFitsIntoAnEnvelope() {
        // Größte erlaubte Karte samt längstem Rückfalltext, Zitat, Gruppe und Selbstlöschen.
        val note = "x".repeat(Cards.MAX_CARD_BYTES - 200)
        val data = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:A\r\nNOTE:$note\r\nEND:VCARD\r\n"
        assertTrue(data.toByteArray().size <= Cards.MAX_CARD_BYTES)
        val msg = Payload.Message(
            id = "3f1c2a9e-0000-4000-8000-000000000001",
            sentAt = 1_790_000_000_000,
            groupId = "3f1c2a9e-0000-4000-8000-0000000000ff",
            text = "ä".repeat(ChatRepository.MAX_TEXT),
            replyTo = "3f1c2a9e-0000-4000-8000-000000000002",
            expiresInMs = 7 * 24 * 3600_000L,
            forwarded = true,
            vcard = data,
        )
        assertTrue(PayloadBudget.fits(msg))
        EnvelopeCrypto.seal(KeyPair.generate(), KeyPair.generate().publicKey, Codec.encodePayload(msg), 0, 1000)
    }
}
