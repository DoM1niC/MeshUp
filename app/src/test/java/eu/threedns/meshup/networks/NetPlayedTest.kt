package eu.threedns.meshup.networks

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * „Abgespielt“ bei Sprachnachrichten (Bridge-Link 1.20, played.v1): played übersteht die Kodierung von NetReceipt und
 * NetRead, ohne Angabe bleibt es aus; welches Netz es kennt, sagt caps „played“.
 */
class NetPlayedTest {
    @Test
    fun playedRoundTrips() {
        val rr = Payload.NetReceipt("!chat:bridge.meshup.invalid", "@whatsapp_lid-1:bridge.meshup.invalid", "\$voice", 42, played = true)
        assertEquals(rr, Codec.decodePayload(Codec.encodePayload(rr)))
        val read = Payload.NetRead("!chat:bridge.meshup.invalid", "\$voice", 42, played = true)
        assertEquals(read, Codec.decodePayload(Codec.encodePayload(read)))
        assertFalse((Codec.decodePayload(Codec.encodePayload(Payload.NetReceipt("!c", "r", "\$e"))) as Payload.NetReceipt).played)
        assertFalse((Codec.decodePayload(Codec.encodePayload(Payload.NetRead("!c", "\$e"))) as Payload.NetRead).played)
        assertEquals("played.v1", Networks.PLAYED)
    }

    @Test
    fun networkCapsSayWhichNetworkReportsPlayed() {
        assertTrue(NetCaps.played("""{"played":true,"videoNote":true}"""))
        assertFalse(NetCaps.played("""{"videoNote":true}"""))
        assertFalse(NetCaps.played(null))
    }
}
