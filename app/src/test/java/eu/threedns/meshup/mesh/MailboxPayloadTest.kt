package eu.threedns.meshup.mesh

import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.delivery.DeliveryPath
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.MailboxHint
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.RouteInfo
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Postfach im Protokoll: Hinweise in Profil und Node-Hinweis, die Quittung im Zustellweg. Alles optional – ohne die Felder bleiben
 * die Bytes wie bisher (ältere Versionen überlesen sie, siehe NodesPayloadTest für die Vektoren), und „leer“ heißt etwas anderes
 * als „fehlt“.
 */
class MailboxPayloadTest {
    private val hint = MailboxHint("mesh-node1.3xd.eu:47480", ByteArray(16) { 1 }, ByteArray(16) { 2 }, ByteArray(16) { 3 })

    @Test
    fun profileCarriesMailboxesOnlyWhenSet() {
        val plain = Payload.Profile(name = "Anna", version = 3, nodes = listOf("mesh-node1.3xd.eu:47480"))
        val with = plain.copy(mailboxes = listOf(hint))
        val decoded = Codec.decodePayload(Codec.encodePayload(with)) as Payload.Profile
        val back = decoded.mailboxes!!.single()
        assertEquals(hint.node, back.node)
        assertArrayEquals(hint.id, back.id)
        assertArrayEquals(hint.label, back.label)
        assertArrayEquals(hint.token, back.token)
        // Ohne Postfach: nichts dazu (ältere Bytes), leer: „keins (mehr)“.
        assertNull((Codec.decodePayload(Codec.encodePayload(plain)) as Payload.Profile).mailboxes)
        assertFalse(Codec.encodePayload(plain).decodeToString(throwOnInvalidSequence = false).contains("mailboxes"))
        assertEquals(emptyList<MailboxHint>(), (Codec.decodePayload(Codec.encodePayload(plain.copy(mailboxes = emptyList()))) as Payload.Profile).mailboxes)
    }

    @Test
    fun nodesHintCarriesMailboxes() {
        val plain = Payload.Nodes(listOf("a.example:47480"), 1234)
        assertEquals(plain, Codec.decodePayload(Codec.encodePayload(plain)))
        assertNull((Codec.decodePayload(Codec.encodePayload(plain)) as Payload.Nodes).mailboxes)
        val with = Codec.decodePayload(Codec.encodePayload(plain.copy(mailboxes = listOf(hint)))) as Payload.Nodes
        assertEquals("mesh-node1.3xd.eu:47480", with.mailboxes!!.single().node)
        assertEquals("03".repeat(16), with.mailboxes.single().token.toHex())
    }

    @Test
    fun routeReportCarriesTheAckOnlyFromTheMailbox() {
        val id = ByteArray(16) { 7 }
        val plain = Payload.Route(listOf(RouteInfo(id, DeliveryPath.WIFI, 4)))
        val plainBytes = Codec.encodePayload(plain)
        assertNull((Codec.decodePayload(plainBytes) as Payload.Route).entries.single().ack)
        val ack = ByteArray(32) { 9 }
        val mailbox = Payload.Route(listOf(RouteInfo(id, DeliveryPath.MAILBOX, 2, ack)))
        val decoded = (Codec.decodePayload(Codec.encodePayload(mailbox)) as Payload.Route).entries.single()
        assertEquals(DeliveryPath.MAILBOX, decoded.via)
        assertArrayEquals(ack, decoded.ack)
        // Ohne Quittung genau ein Feld weniger – ältere Versionen lesen den Rest wie bisher.
        assertTrue(Codec.encodePayload(mailbox).size > plainBytes.size)
    }
}
