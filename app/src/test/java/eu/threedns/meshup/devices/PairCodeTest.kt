package eu.threedns.meshup.devices

import eu.threedns.meshup.mesh.protocol.DeviceKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** QR-Code „Mit bestehendem Konto verknüpfen“: meshup://pair?v=1&d=…&s=…&a=…&n=…&k=… */
class PairCodeTest {
    private val device = ByteArray(32) { (it * 7 + 1).toByte() }
    private val secret = ByteArray(16) { (200 + it).toByte() }
    private fun b64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    @Test
    fun roundTrip() {
        val code = PairCode(device, secret, listOf("192.168.1.20:7470", "[fe80::1]:7470"), "Pixel 8 – Küche", DeviceKind.TABLET)
        val uri = code.toUri()
        assertTrue(uri.startsWith("meshup://pair?v=1&d="))
        assertTrue(PairCode.looksLike(uri))
        val back = PairCode.parse(uri)!!
        assertArrayEquals(device, back.device)
        assertArrayEquals(secret, back.secret)
        assertEquals(code.addresses, back.addresses)
        assertEquals("Pixel 8 – Küche", back.name)
        assertEquals(DeviceKind.TABLET, back.kind)
        assertEquals(code.deviceKey, back.deviceKey)
    }

    @Test
    fun withoutAddressesForBluetoothAndMeshNode() {
        val back = PairCode.parse(PairCode(device, secret, emptyList(), "Tablet").toUri())!!
        assertTrue(back.addresses.isEmpty())
        assertEquals(DeviceKind.PHONE, back.kind)
    }

    @Test
    fun handWrittenCode() {
        val text = "meshup://pair?v=1&d=${b64(device)}&s=${b64(secret)}&a=10.0.2.15:7470,bad,10.0.2.15:7470,host:99999&n=Handy%20B"
        val code = PairCode.parse(text)!!
        // Ungültige und doppelte Adressen fallen weg, unbekannte Art heißt Handy.
        assertEquals(listOf("10.0.2.15:7470"), code.addresses)
        assertEquals("Handy B", code.name)
        assertEquals(DeviceKind.PHONE, code.kind)
    }

    @Test
    fun rejectsWhatIsNoPairCode() {
        val ok = "v=1&d=${b64(device)}&s=${b64(secret)}&n=X"
        assertNotNull(PairCode.parse("meshup://pair?$ok"))
        // Andere Links, andere Version, falsche Längen, fehlender Name.
        assertNull(PairCode.parse("meshup://link?$ok"))
        assertNull(PairCode.parse("https://pair?$ok"))
        assertNull(PairCode.parse("meshup://pair?v=2&d=${b64(device)}&s=${b64(secret)}&n=X"))
        assertNull(PairCode.parse("meshup://pair?d=${b64(device)}&s=${b64(secret)}&n=X"))
        assertNull(PairCode.parse("meshup://pair?v=1&d=${b64(device.copyOf(31))}&s=${b64(secret)}&n=X"))
        assertNull(PairCode.parse("meshup://pair?v=1&d=${b64(device)}&s=${b64(secret.copyOf(15))}&n=X"))
        assertNull(PairCode.parse("meshup://pair?v=1&d=${b64(device)}&s=${b64(secret)}"))
        assertNull(PairCode.parse("meshup://pair?v=1&d=%%%&s=${b64(secret)}&n=X"))
        assertFalse(PairCode.looksLike("meshup://link?k=1"))
    }

    @Test
    fun namesAreCleanedAndShortened() {
        val long = "A".repeat(100) + "\n\u0007"
        val code = PairCode.parse(PairCode(device, secret, emptyList(), long).toUri())!!
        assertEquals(PairCode.MAX_NAME, code.name.length)
        assertTrue(code.name.all { it == 'A' })
        assertEquals("Neu", PairCode.clean("  Neu\r\n"))
    }

    @Test
    fun atMostEightAddresses() {
        val many = (1..12).map { "10.0.0.$it:7470" }
        val code = PairCode.parse(PairCode(device, secret, many, "X").toUri())!!
        assertEquals(PairCode.MAX_ADDRESSES, code.addresses.size)
        assertTrue(PairCode.validAddress("mesh-node1.3xd.eu:47480"))
        assertFalse(PairCode.validAddress(":7470"))
        assertFalse(PairCode.validAddress("host:"))
        assertFalse(PairCode.validAddress("a b:1"))
    }
}
