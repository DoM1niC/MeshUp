@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.mesh

import eu.threedns.meshup.data.ResourceTexts
import eu.threedns.meshup.data.ViewOnce
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.Cbor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * So sah das Protokoll vor den Chat-Extras aus (Auszug, gleiche Namen auf dem Draht): ohne „pin“
 * und „opened“, Nachricht ohne viewOnce, Gruppenstand ohne pinAdminsOnly. Damit lässt sich prüfen,
 * wie ältere Versionen die neuen Umschläge lesen – und wie neue die der älteren.
 */
@Serializable
private sealed class OldPayload {
    @Serializable
    @SerialName("msg")
    data class Message(
        val id: String,
        val sentAt: Long,
        val groupId: String? = null,
        val text: String? = null,
        val image: ByteArray? = null,
        val audio: ByteArray? = null,
    ) : OldPayload()

    @Serializable
    @SerialName("group")
    data class GroupUpdate(
        val groupId: String,
        val name: String,
        val members: List<GroupMember>,
        val admins: List<ByteArray>,
        val version: Long,
    ) : OldPayload()
}

class ChatExtrasProtocolTest {
    /** Wie Codec in älteren Versionen: unbekannte Felder überlesen. */
    private val oldCbor = Cbor { ignoreUnknownKeys = true }

    private fun decodeAsOld(bytes: ByteArray): OldPayload = oldCbor.decodeFromByteArray(OldPayload.serializer(), bytes)

    @Test
    fun pinRoundTrip() {
        val pin = Payload.Pin(messageId = "m1", durationMs = 7 * 24 * 3600_000L, groupId = "g1", at = 42)
        assertEquals(pin, Codec.decodePayload(Codec.encodePayload(pin)))
        val unpin = Payload.Pin(messageId = "m1", durationMs = 0, at = 43)
        assertEquals(unpin, Codec.decodePayload(Codec.encodePayload(unpin)))
    }

    @Test
    fun olderVersionsRejectAPinOnlyAndKeepReadingMessages() {
        // Ältere Versionen kennen „pin“ nicht: Das Dekodieren scheitert, IncomingHandler verwirft den
        // Umschlag mit einer Warnung im Log (runCatching) – kein Absturz.
        val pin = Codec.encodePayload(Payload.Pin(messageId = "m1", durationMs = 1000, at = 1))
        assertTrue(runCatching { decodeAsOld(pin) }.isFailure)
        // Nachrichten danach lesen sie wie immer.
        val message = decodeAsOld(Codec.encodePayload(Payload.Message(id = "m2", sentAt = 2, text = "Hallo")))
        assertEquals("Hallo", (message as OldPayload.Message).text)
    }

    @Test
    fun olderVersionsSeeOnlyTheNoticeOfAViewOnceMessage() {
        val plain = Payload.Message(id = "m3", sentAt = 3, image = byteArrayOf(1, 2, 3), imageWidth = 10, imageHeight = 10)
        val wire = ViewOnce.wrap(plain, ViewOnce.Kind.PHOTO, ResourceTexts.GERMAN)
        val old = decodeAsOld(Codec.encodePayload(wire)) as OldPayload.Message
        // Die Nachricht kommt an (wird nicht verschluckt) – als Hinweis, das Foto selbst sehen sie nie.
        assertEquals(wire.text, old.text)
        assertNull(old.image)
        assertNull(old.audio)
        // Neue Versionen lesen das Medium.
        val decoded = Codec.decodePayload(Codec.encodePayload(wire)) as Payload.Message
        assertArrayEquals(byteArrayOf(1, 2, 3), ViewOnce.unwrap(decoded)!!.image)
    }

    @Test
    fun openedRoundTripAndOlderVersionsRejectIt() {
        val opened = Payload.Opened(ids = listOf("m3"), at = 9)
        assertEquals(opened, Codec.decodePayload(Codec.encodePayload(opened)))
        assertTrue(runCatching { decodeAsOld(Codec.encodePayload(opened)) }.isFailure)
    }

    @Test
    fun groupStateOfAnOlderAdminLeavesThePinSettingAlone() {
        val old = OldPayload.GroupUpdate("g1", "Freunde", listOf(GroupMember(ByteArray(32), "Anna")), listOf(ByteArray(32)), 7)
        val decoded = Codec.decodePayload(oldCbor.encodeToByteArray(OldPayload.serializer(), old)) as Payload.GroupUpdate
        assertEquals("Freunde", decoded.name)
        // null = unbekannt: Der Empfänger behält seine Einstellung.
        assertNull(decoded.pinAdminsOnly)
    }

    @Test
    fun olderVersionsReadTheNewGroupState() {
        val update = Payload.GroupUpdate(
            groupId = "g1",
            name = "Freunde",
            members = listOf(GroupMember(ByteArray(32), "Anna")),
            admins = listOf(ByteArray(32)),
            version = 8,
            pinAdminsOnly = true,
        )
        val decoded = decodeAsOld(Codec.encodePayload(update)) as OldPayload.GroupUpdate
        assertEquals(8L, decoded.version)
        assertEquals("Freunde", decoded.name)
        assertEquals(true, (Codec.decodePayload(Codec.encodePayload(update)) as Payload.GroupUpdate).pinAdminsOnly)
    }
}
