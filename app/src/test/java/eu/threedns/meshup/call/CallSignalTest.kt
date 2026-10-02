package eu.threedns.meshup.call

import eu.threedns.meshup.mesh.protocol.CallSignal
import eu.threedns.meshup.mesh.protocol.Codec
import kotlinx.serialization.Serializable
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Videoanrufe dürfen ältere Versionen nicht stören. */
class CallSignalTest {
    /** So sah CallSignal vor den Videoanrufen aus. */
    @Serializable
    private data class OldCallSignal(val callId: String, val type: Int, val reason: Int = 0)

    @Test
    fun voiceSignalsAreUnchangedOnTheWire() {
        val new = Codec.cbor.encodeToByteArray(CallSignal.serializer(), CallSignal("c1", CallSignal.OFFER))
        val old = Codec.cbor.encodeToByteArray(OldCallSignal.serializer(), OldCallSignal("c1", CallSignal.OFFER))
        assertArrayEquals(old, new)
    }

    @Test
    fun oldVersionsReadVideoOffersAsVoiceCalls() {
        val bytes = Codec.cbor.encodeToByteArray(CallSignal.serializer(), CallSignal("c1", CallSignal.OFFER, video = true))
        assertEquals(OldCallSignal("c1", CallSignal.OFFER), Codec.cbor.decodeFromByteArray(OldCallSignal.serializer(), bytes))
        assertTrue(Codec.cbor.decodeFromByteArray(CallSignal.serializer(), bytes).video)
    }

    @Test
    fun resumeIsJustAnUnknownTypeForOldVersions() {
        val signal = CallSignal("c1", CallSignal.RESUME, CallSignal.STATE_CONNECTED, video = true)
        val bytes = Codec.cbor.encodeToByteArray(CallSignal.serializer(), signal)
        assertEquals(OldCallSignal("c1", CallSignal.RESUME, CallSignal.STATE_CONNECTED), Codec.cbor.decodeFromByteArray(OldCallSignal.serializer(), bytes))
        assertEquals(signal, Codec.cbor.decodeFromByteArray(CallSignal.serializer(), bytes))
    }

    @Test
    fun acceptFromOldVersionMeansNoVideo() {
        val bytes = Codec.cbor.encodeToByteArray(OldCallSignal.serializer(), OldCallSignal("c1", CallSignal.ACCEPT))
        assertFalse(Codec.cbor.decodeFromByteArray(CallSignal.serializer(), bytes).video)
    }
}
