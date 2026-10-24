package eu.threedns.meshup.mesh

import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.CustomEmoji
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Eigene Emoji der Netze im Protokoll (Bridge-Link 1.19, emoji.v1): Payload.Message.emojis, Payload.Edit.emojis und
 * Payload.Reaction.emojiImage – optional, ans Ende der Klassen. Ohne sie bleiben die Bytes genau wie vorher (dieselben Vektoren
 * wie in relay/test/vectors/kotlin.json), ältere Versionen überlesen die Felder (Codec.cbor ignoreUnknownKeys); das Bild reist wie
 * die Medien ([eu.threedns.meshup.mesh.protocol.MediaBytesSerializer]).
 */
class CustomEmojiPayloadTest {
    private val vectors by lazy {
        Json.parseToJsonElement(File("../relay/test/vectors/kotlin.json").readText()).jsonObject.getValue("payloads").jsonArray.map { it.jsonObject }
    }

    private fun vector(name: String): JsonObject = vectors.first { it.getValue("name").jsonPrimitive.content == name }
    private fun hexOf(name: String) = vector(name).getValue("hex").jsonPrimitive.content

    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    @Test
    fun withoutEmojisTheBytesStayTheSame() {
        val text = vector("msg-text").getValue("json").jsonObject
        val message = Payload.Message(text.getValue("id").jsonPrimitive.content, text.getValue("sentAt").jsonPrimitive.long, text = text.getValue("text").jsonPrimitive.content)
        assertEquals(hexOf("msg-text"), Codec.encodePayload(message).toHex())
        assertEquals(hexOf("msg-text"), Codec.encodePayload(message.copy(emojis = emptyList())).toHex())
        val t0 = vector("edit").getValue("json").jsonObject.getValue("editedAt").jsonPrimitive.long - 60_000
        assertEquals(hexOf("edit"), Codec.encodePayload(Payload.Edit("m-1", "Hallo (bearbeitet)", t0 + 60_000, emptyList(), emptyList())).toHex())
        assertEquals(hexOf("react"), Codec.encodePayload(Payload.Reaction("m-1", "👍", at = t0 + 1, emojiImage = null)).toHex())
    }

    @Test
    fun emojisGoThroughTheCodec() {
        val m = Payload.Message(
            "\$ce:bridge.meshup.invalid",
            1,
            text = "gg :steamhappy: :steamhappy:",
            emojis = listOf(CustomEmoji(3, 12, ":steamhappy:", png, animated = true), CustomEmoji(16, 12, ":steamhappy:")),
        )
        val back = Codec.decodePayload(Codec.encodePayload(m)) as Payload.Message
        assertEquals(2, back.emojis.size)
        assertEquals(listOf(3 to 12, 16 to 12), back.emojis.map { it.start to it.length })
        assertArrayEquals(png, back.emojis[0].image)
        assertTrue(back.emojis[0].animated)
        assertNull("das Bild nur einmal je Nachricht", back.emojis[1].image)
        val e = Payload.Edit("\$ce:bridge.meshup.invalid", ":steamsad:", 2, emojis = listOf(CustomEmoji(0, 10, ":steamsad:", png)))
        val edit = Codec.decodePayload(Codec.encodePayload(e)) as Payload.Edit
        assertEquals(":steamsad:", edit.emojis.single().name)
        assertArrayEquals(png, edit.emojis.single().image)
        val r = Codec.decodePayload(Codec.encodePayload(Payload.Reaction("m-1", ":steamhappy:", at = 3, emojiImage = png))) as Payload.Reaction
        assertEquals(":steamhappy:", r.emoji)
        assertArrayEquals(png, r.emojiImage)
    }

    @Test
    fun vectorsForTheGateway() {
        // Erzeugt von GatewayVectorsTest: Feldnamen genau so, wie das Gateway sie schreibt.
        val msg = vector("msg-net-emojis").getValue("json").jsonObject
        val emojis = msg.getValue("emojis").jsonArray.map { it.jsonObject }
        assertEquals(listOf("start", "length", "name", "image", "animated"), emojis[0].keys.toList())
        assertEquals("ohne Bild und nicht animiert: nur Bereich und Name", listOf("start", "length", "name"), emojis[1].keys.toList())
        assertTrue(vector("edit-net-emojis").getValue("json").jsonObject.containsKey("emojis"))
        assertTrue(vector("react-net-emoji").getValue("json").jsonObject.containsKey("emojiImage"))
        val decoded = Codec.decodePayload(hexOf("msg-net-emojis").hexToBytes()) as Payload.Message
        assertEquals(2, decoded.emojis.size)
    }
}
