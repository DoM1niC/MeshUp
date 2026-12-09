package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.mesh.protocol.DeviceKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** QR-Code des Konto-Umzugs: hin und zurück, mit und ohne Hotspot, nie mit einem Kopplungscode verwechselt. */
class MoveCodeTest {
    private val device = Crypto.randomBytes(32)
    private val secret = Crypto.randomBytes(16)

    @Test
    fun roundTripWithHotspot() {
        val code = MoveCode(device, secret, listOf("192.168.49.1:47474", "10.0.0.5:47474"), "Pixel & Co 9", DeviceKind.PHONE,
            MoveCode.Hotspot("AndroidShare_1234", "pass word+&=1", wpa3 = true))
        val parsed = MoveCode.parse(code.toUri())!!
        assertArrayEquals(device, parsed.device)
        assertArrayEquals(secret, parsed.secret)
        assertEquals(code.addresses, parsed.addresses)
        assertEquals("Pixel & Co 9", parsed.name)
        assertEquals(MoveCode.Hotspot("AndroidShare_1234", "pass word+&=1", wpa3 = true), parsed.hotspot)
    }

    @Test
    fun roundTripWithoutHotspot() {
        val parsed = MoveCode.parse(MoveCode(device, secret, emptyList(), "Neu", DeviceKind.TABLET).toUri())!!
        assertNull(parsed.hotspot)
        assertTrue(parsed.addresses.isEmpty())
        assertEquals(DeviceKind.TABLET, parsed.kind)
    }

    @Test
    fun pairAndMoveCodesAreNeverMixedUp() {
        val pair = PairCode(device, secret, emptyList(), "Neu").toUri()
        val move = MoveCode(device, secret, emptyList(), "Neu").toUri()
        assertNull(MoveCode.parse(pair))
        assertNull(PairCode.parse(move))
        assertFalse(MoveCode.looksLike(pair))
        assertFalse(PairCode.looksLike(move))
        assertTrue(MoveCode.looksLike(move))
    }

    @Test
    fun rejectsBrokenCodes() {
        val good = MoveCode(device, secret, emptyList(), "Neu").toUri()
        assertNull(MoveCode.parse(good.replace("v=1", "v=2")))
        assertNull(MoveCode.parse(good.replace("&n=Neu", "")))
        assertNull(MoveCode.parse("meshup://move?v=1&d=AAAA&s=BBBB&n=x"))
        // Zu kurzes Passwort: der Hotspot fällt weg, der Rest gilt.
        val shortPass = MoveCode(device, secret, emptyList(), "Neu", hotspot = MoveCode.Hotspot("Netz", "kurz")).toUri()
        assertNull(MoveCode.parse(shortPass)!!.hotspot)
    }
}
