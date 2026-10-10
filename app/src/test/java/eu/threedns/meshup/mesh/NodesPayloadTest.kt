package eu.threedns.meshup.mesh

import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/**
 * Mesh-Nodes im Protokoll: Profile.nodes, der Hinweis Payload.Nodes und GroupMember.nodes. Ohne Nodes bleiben die Bytes wie vor
 * den Feldern (Vektoren aus relay/test/vectors/kotlin.json) – ältere Versionen überlesen die neuen Felder. Beim Profil heißt
 * „fehlt“ (null) etwas anderes als „leer“: Eine ältere Version sagt nichts dazu, eine neue ohne Nodes sagt „keine“.
 */
class NodesPayloadTest {
    private val vectors by lazy {
        Json.parseToJsonElement(File("../relay/test/vectors/kotlin.json").readText()).jsonObject.getValue("payloads").jsonArray.map { it.jsonObject }
    }

    private fun hexOf(name: String) = vectors.first { it.getValue("name").jsonPrimitive.content == name }.getValue("hex").jsonPrimitive.content

    @Test
    fun profileWithoutNodesKeepsItsBytes() {
        val profile = Payload.Profile(name = "Anna", version = 3, intro = true, pushEndpoint = "https://push.example.org/upAbC?up=1")
        assertEquals(hexOf("profile"), Codec.encodePayload(profile).toHex())
        assertNull((Codec.decodePayload(Codec.encodePayload(profile)) as Payload.Profile).nodes)
    }

    @Test
    fun profileTellsNoneApartFromUnknown() {
        val none = Codec.decodePayload(Codec.encodePayload(Payload.Profile(name = "A", version = 1, nodes = emptyList()))) as Payload.Profile
        assertEquals(emptyList<String>(), none.nodes)
        val some = Codec.decodePayload(Codec.encodePayload(Payload.Profile(name = "A", version = 1, nodes = listOf("n.example:47480")))) as Payload.Profile
        assertEquals(listOf("n.example:47480"), some.nodes)
    }

    @Test
    fun nodesHintRoundTrip() {
        val hint = Payload.Nodes(listOf("a.example:47480", "[2001:db8:0:0:0:0:0:1]:47480"), 1234)
        assertEquals(hint, Codec.decodePayload(Codec.encodePayload(hint)))
    }

    @Test
    fun groupMembersCarryNodesOnlyWhenKnown() {
        val key = ByteArray(32) { it.toByte() }
        val plain = Payload.GroupUpdate("6f1c3c1e-0000-4000-8000-000000000001", "G", listOf(GroupMember(key, "A")), listOf(key), 7)
        val withNodes = plain.copy(members = listOf(GroupMember(key, "A", listOf("a.example:47480"))))
        val decoded = Codec.decodePayload(Codec.encodePayload(withNodes)) as Payload.GroupUpdate
        assertEquals(listOf("a.example:47480"), decoded.members.single().nodes)
        val old = Codec.decodePayload(Codec.encodePayload(plain)) as Payload.GroupUpdate
        assertEquals(emptyList<String>(), old.members.single().nodes)
    }
}

/** Gebündelte Net*-Payloads (Payload.NetBatch): packen, auspacken, Abgeschnittenes fällt weg. */
class NetBatchTest {
    @Test
    fun packAndUnpack() {
        val a = Codec.encodePayload(Payload.NetChatGone("x:1:a"))
        val b = Codec.encodePayload(Payload.NetChatGone("x:1:b", reason = "left"))
        val items = Payload.NetBatch.pack(listOf(a, b))
        val back = Payload.NetBatch.unpack(items)
        assertEquals(2, back.size)
        assertEquals(Payload.NetChatGone("x:1:b", reason = "left"), Codec.decodePayload(back[1]))
        assertEquals("abgeschnitten: nur das Vollständige", 1, Payload.NetBatch.unpack(items.copyOf(items.size - 3)).size)
        val decoded = Codec.decodePayload(Codec.encodePayload(Payload.NetBatch(items))) as Payload.NetBatch
        assertEquals(2, Payload.NetBatch.unpack(decoded.items).size)
    }
}
