package eu.threedns.meshup.mesh

import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Erwähnungen im Protokoll: Payload.Message.mentions und Payload.Edit.mentions. Ohne Erwähnungen bleiben die Bytes genau wie
 * vor dem Feld (dieselben Vektoren wie in relay/test/vectors/kotlin.json, dort von der Zeit vor den Erwähnungen) – ältere
 * Versionen lesen neue Nachrichten, sie überlesen das unbekannte Feld (Codec.cbor ignoreUnknownKeys).
 */
class MentionPayloadTest {
    private val vectors by lazy {
        Json.parseToJsonElement(File("../relay/test/vectors/kotlin.json").readText()).jsonObject.getValue("payloads").jsonArray.map { it.jsonObject }
    }

    private fun hexOf(name: String) = vectors.first { it.getValue("name").jsonPrimitive.content == name }.getValue("hex").jsonPrimitive.content
    private fun sentAtOf(name: String) =
        vectors.first { it.getValue("name").jsonPrimitive.content == name }.getValue("json").jsonObject.getValue("sentAt").jsonPrimitive.long

    @Test
    fun withoutMentionsTheBytesStayTheSame() {
        val group = Payload.Message("m-g", sentAtOf("msg-group"), groupId = "6f1c3c1e-0000-4000-8000-000000000001", text = "In der Gruppe")
        assertEquals(hexOf("msg-group"), Codec.encodePayload(group).toHex())
        assertEquals(hexOf("msg-group"), Codec.encodePayload(group.copy(mentions = emptyList())).toHex())
        val edit = Codec.decodePayload(Codec.encodePayload(Payload.Edit("m-1", "x", 5))) as Payload.Edit
        assertTrue(edit.mentions.isEmpty())
        assertEquals(
            Codec.encodePayload(Payload.Edit("m-1", "x", 5)).toHex(),
            Codec.encodePayload(Payload.Edit("m-1", "x", 5, emptyList())).toHex(),
        )
    }

    @Test
    fun mentionsGoThroughTheCodec() {
        val m = Payload.Message(
            "m-mn",
            1,
            groupId = "6f1c3c1e-0000-4000-8000-000000000001",
            text = "😀 @Anna und @alle",
            mentions = listOf(Mention("ab".repeat(32), 3, 5), Mention(Mention.ALL, 13, 5)),
        )
        assertEquals(m.mentions, (Codec.decodePayload(Codec.encodePayload(m)) as Payload.Message).mentions)
        assertEquals("@Anna", m.text!!.substring(3, 8))
        val e = Payload.Edit("m-mn", "@Bea bitte", 7, listOf(Mention("@whatsapp_lid-222:bridge.meshup.invalid", 0, 4)))
        assertEquals(e, Codec.decodePayload(Codec.encodePayload(e)))
    }
}
