package eu.threedns.meshup.networks

import eu.threedns.meshup.crypto.SafetyNumber
import eu.threedns.meshup.mesh.transport.RelayLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Netze über eine Bridge: IDs im Namensraum `x:` und die Weiche [NetIds.isExternal] bzw. [NetIds.isKey] – keine solche ID darf
 * je als Schlüssel behandelt werden (Sicherheitsnummer, Mesh-Node, Umschläge). IDs wie von der echten Bridge (P1-Test).
 */
class NetIdsTest {
    private val bridge = "0f755c8482a01c7614362811728c17161c11c1c6c8c8bdadd37d091410e81030"
    private val chatId = "!9BGcOc0OXeaev9XHH6v4rg:bridge.meshup.invalid"
    private val ghostId = "@whatsapp_lid-227100908883975:bridge.meshup.invalid"

    @Test
    fun chatAndContactIds() {
        assertEquals("x:0f755c84:9BGcOc0OXeaev9XHH6v4rg", NetIds.chat(bridge, chatId))
        assertEquals("x:0f755c84:whatsapp:lid-227100908883975", NetIds.ghost(bridge, "whatsapp", ghostId))
        // Stabil und je Bridge verschieden.
        assertEquals(NetIds.chat(bridge, chatId), NetIds.chat(bridge, chatId))
        assertNotEquals(NetIds.chat(bridge, chatId), NetIds.chat("1" + bridge.drop(1), chatId))
        assertEquals("0f755c84", NetIds.tagOf(NetIds.chat(bridge, chatId)))
        assertNull(NetIds.tagOf(bridge))
    }

    @Test
    fun oddIdsBecomeChecksums() {
        val odd = NetIds.ghost(bridge, "whatsapp", "@whatsapp_ä ö/€:bridge.meshup.invalid")
        assertTrue(odd.startsWith("x:0f755c84:whatsapp:"))
        assertEquals(32, odd.substringAfterLast(':').length)
        assertEquals(odd, NetIds.ghost(bridge, "whatsapp", "@whatsapp_ä ö/€:bridge.meshup.invalid"))
        // Unbekanntes Netz im Namen: neutral.
        assertTrue(NetIds.ghost(bridge, "Whats App!", ghostId).startsWith("x:0f755c84:net:"))
    }

    @Test
    fun externalIsNeverAKey() {
        val ids = listOf(NetIds.chat(bridge, chatId), NetIds.ghost(bridge, "whatsapp", ghostId), "x:", "x:abcdef12:${"a".repeat(54)}")
        for (id in ids) {
            assertTrue(id, NetIds.isExternal(id))
            assertFalse(id, NetIds.isKey(id))
        }
        assertTrue(NetIds.isKey(bridge))
        assertTrue(NetIds.isKey(bridge.uppercase()))
        assertFalse(NetIds.isExternal(bridge))
        assertFalse(NetIds.isExternal(null))
        assertFalse(NetIds.isKey(null))
        assertFalse(NetIds.isKey(""))
        assertFalse(NetIds.isKey(bridge.dropLast(1)))
    }

    @Test
    fun owner() {
        assertTrue(NetIds.isOwner("@a_00000000:bridge.meshup.invalid"))
        assertFalse(NetIds.isOwner(ghostId))
        // Nennt das NetHello den Besitzer, zählt nur genau er.
        assertTrue(NetIds.isOwner("@a_12345678:bridge.meshup.invalid", "@a_12345678:bridge.meshup.invalid"))
        assertFalse(NetIds.isOwner("@a_00000000:bridge.meshup.invalid", "@a_12345678:bridge.meshup.invalid"))
        assertEquals("whatsapp", NetIds.networkOf(ghostId))
        assertNull(NetIds.networkOf("@a:bridge.meshup.invalid"))
    }

    @Test
    fun contactsOfOtherNetworksStayOut() {
        // Gateway mit WhatsApp- und Matrix-Bridge: Unter „Über Matrix“ nur Matrix-Kontakte, unter „Über WhatsApp“ keine von Matrix.
        val matrix = "@matrix_=40sophie=3amatrix.org:bridge.meshup.invalid"
        assertTrue(NetIds.inNetwork(ghostId, "whatsapp"))
        assertFalse(NetIds.inNetwork(ghostId, "matrix"))
        assertTrue(NetIds.inNetwork(matrix, "matrix"))
        assertFalse(NetIds.inNetwork(matrix, "whatsapp"))
        // Ohne erkennbares Netz (eigenes ghost_prefix): bleibt drin.
        assertTrue(NetIds.inNetwork("@a:bridge.meshup.invalid", "matrix"))
    }

    @Test
    fun noSafetyNumberForExternalContacts() {
        val x = NetIds.ghost(bridge, "whatsapp", ghostId)
        assertThrows(IllegalArgumentException::class.java) { SafetyNumber.of(bridge, x) }
        assertEquals(12, SafetyNumber.of(bridge, "1" + bridge.drop(1)).size)
    }

    @Test
    fun meshNodesNeverSeeExternalIds() {
        val x = NetIds.ghost(bridge, "whatsapp", ghostId)
        assertEquals(listOf(bridge), RelayLinks.watchList(setOf(bridge, x), setOf(NetIds.chat(bridge, chatId)), myKey = "0".repeat(64), max = 10))
    }
}
