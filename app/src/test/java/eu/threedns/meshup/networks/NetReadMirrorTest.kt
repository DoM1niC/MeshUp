package eu.threedns.meshup.networks

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** „Gelesen“ ohne Lesebestätigungen (readmirror.v1): mirrorOnly übersteht die Kodierung, ohne Angabe bleibt es aus. */
class NetReadMirrorTest {
    @Test
    fun mirrorOnlyRoundTrips() {
        val p = Payload.NetRead("!chat:bridge.meshup.invalid", "\$event", 42, mirrorOnly = true)
        assertEquals(p, Codec.decodePayload(Codec.encodePayload(p)))
        val plain = Payload.NetRead("!chat:bridge.meshup.invalid", "\$event", 42)
        assertFalse((Codec.decodePayload(Codec.encodePayload(plain)) as Payload.NetRead).mirrorOnly)
        assertEquals("readmirror.v1", Networks.READ_MIRROR)
    }
}
