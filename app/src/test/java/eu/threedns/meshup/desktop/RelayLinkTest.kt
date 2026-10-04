package eu.threedns.meshup.desktop

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Computer bzw. Browser über den Mesh-Node (Stufe 9): QR-Code mit r=1, gespeicherte Geräte, Abmelden vom Computer. */
class RelayLinkTest {
    private val key = ByteArray(32) { (it + 1).toByte() }
    private val secret = ByteArray(16) { (0xa0 + it).toByte() }
    private val k = DesktopPairing.encode(key)
    private val s = DesktopPairing.encode(secret)

    private fun parse(text: String) = DesktopPairing.parse(text) { "Computer" }

    @Test
    fun browserCodeWithoutAddressesButViaNode() {
        // So zeigt ihn MeshUp im Browser (desktop/src/shared/link.js, encodeURIComponent).
        val p = parse("meshup://link?k=$k&s=$s&r=1&n=Browser%20(Firefox%2C%20Linux)&v=1")
        assertNotNull(p)
        p!!
        assertArrayEquals(key, p.key)
        assertArrayEquals(secret, p.secret)
        assertTrue(p.relay)
        assertEquals(emptyList<String>(), p.addresses)
        assertEquals("Browser (Firefox, Linux)", p.name)
    }

    @Test
    fun computerCodeAsBeforeAndWithNode() {
        val old = parse("meshup://link?k=$k&s=$s&a=192.168.1.20%3A47475%2C10.0.0.5%3A47475&n=Linux%20%C2%B7%20laptop&v=1")!!
        assertFalse(old.relay)
        assertEquals(listOf("192.168.1.20:47475", "10.0.0.5:47475"), old.addresses)
        assertEquals("Linux · laptop", old.name)
        // Computer unterwegs: Adressen und Mesh-Node – im lokalen Netz zuerst.
        val both = parse("meshup://link?k=$k&s=$s&a=192.168.1.20:47475&r=1&n=PC&v=1")!!
        assertTrue(both.relay)
        assertEquals(listOf("192.168.1.20:47475"), both.addresses)
        // Ein Plus im Namen bleibt ein Plus (encodeURIComponent schreibt Leerzeichen als %20).
        assertEquals("C++ Rechner", parse("meshup://link?k=$k&s=$s&r=1&n=C%2B%2B%20Rechner&v=1")!!.name)
        assertEquals("ohne Namen", "Computer", parse("meshup://link?k=$k&s=$s&r=1&v=1")!!.name)
    }

    @Test
    fun unusableCodesAreRejected() {
        assertNull("weder Adresse noch Node", parse("meshup://link?k=$k&s=$s&n=X&v=1"))
        assertNull("r=0 ist kein Node", parse("meshup://link?k=$k&s=$s&r=0&v=1"))
        assertNull("Schlüssel zu kurz", parse("meshup://link?k=${DesktopPairing.encode(ByteArray(31))}&s=$s&r=1&v=1"))
        assertNull("ohne Geheimnis", parse("meshup://link?k=$k&r=1&v=1"))
        assertNull("anderer Link", parse("meshup://pair?k=$k&s=$s&r=1&v=1"))
        assertNull("kaputt", parse("meshup://link?k=%%%&s=$s&r=1"))
        assertNull(parse("https://meshup.3xd.eu/web/"))
    }

    @Test
    fun tunnelIsNoAddressForTheLocalNetwork() {
        val d = LinkedDesktop("ab", "Browser", emptyList(), pairedAt = 1, relay = true)
        assertEquals(emptyList<String>(), d.reachedAt(LinkAddress.node("mesh-node1.3xd.eu:47480")))
        assertTrue(LinkAddress.isNode(LinkAddress.node("10.0.2.2:47480")))
        val pc = LinkedDesktop("cd", "PC", listOf("10.0.0.2:47475"), pairedAt = 1)
        assertEquals(listOf("192.168.1.9:47475", "10.0.0.2:47475"), pc.reachedAt("192.168.1.9:47475"))
        assertEquals(listOf("10.0.0.2:47475"), pc.reachedAt("10.0.0.2:47475"))
    }

    @Test
    fun linkedDevicesFromOlderAppsStillLoadAndNewFieldsSurvive() {
        val json = Json { ignoreUnknownKeys = true }
        val old = json.decodeFromString(LinkedDesktop.serializer(), """{"key":"ab","name":"Laptop","addresses":["10.0.0.2:47475"],"pairedAt":1}""")
        assertFalse(old.relay)
        assertNull(old.kind)
        assertFalse(old.isBrowser)
        assertFalse("ohne die neuen Felder bleibt das JSON wie bisher", json.encodeToString(LinkedDesktop.serializer(), old).contains("relay"))
        val browser = old.copy(relay = true, kind = DesktopProtocol.KIND_BROWSER, addresses = emptyList())
        val again = json.decodeFromString(LinkedDesktop.serializer(), json.encodeToString(LinkedDesktop.serializer(), browser))
        assertEquals(browser, again)
        assertTrue(again.isBrowser)
    }

    @Test
    fun computerCanUnlinkThePhoneFromLevel9() {
        assertEquals(9, DesktopProtocol.RELAY_API)
        assertTrue(DesktopProtocol.API_LEVEL >= DesktopProtocol.RELAY_API)
        assertTrue(DesktopProtocol.unlinked(JsonObject(mapOf("t" to JsonPrimitive("unlinked")))))
        assertFalse(DesktopProtocol.unlinked(JsonObject(mapOf("t" to JsonPrimitive("pong")))))
        assertFalse(DesktopProtocol.unlinked(JsonObject(mapOf("t" to JsonPrimitive("chats"), "id" to JsonPrimitive(1)))))
    }
}
