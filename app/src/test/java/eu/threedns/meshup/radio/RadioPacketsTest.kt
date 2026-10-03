package eu.threedns.meshup.radio

import eu.threedns.meshup.call.Adpcm
import eu.threedns.meshup.call.AudioStream
import eu.threedns.meshup.call.CallAudio
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.RadioSignal
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Kodierung des Funkgeräts: Tonpakete und Signale, auch gegenüber älteren bzw. neueren Versionen. */
class RadioPacketsTest {

    private fun callPacket(seq: Int): ByteArray {
        val pcm = ShortArray(CallAudio.FRAME) { ((it * 37 + seq * 11) % 2000 - 1000).toShort() }
        val block = Adpcm.encode(pcm, CallAudio.FRAME, Adpcm.EncoderState())
        return byteArrayOf((seq shr 8).toByte(), seq.toByte()) + block
    }

    @Test
    fun audioPacketRoundTrip() {
        val tx = RadioPackets.newTxId()
        assertTrue(RadioPackets.isTxId(tx))
        val call = callPacket(258)
        val packet = RadioPackets.pack(tx, call)
        assertEquals(RadioPackets.HEADER + call.size, packet.size)
        val (id, body) = assertNotNullPair(RadioPackets.unpack(packet))
        assertEquals(tx, id)
        assertArrayEquals(call, body)
    }

    @Test
    fun brokenPacketsAreRejected() {
        assertNull(RadioPackets.unpack(ByteArray(5)))
        assertNull(RadioPackets.unpack(ByteArray(RadioPackets.HEADER + 2 + Adpcm.HEADER - 1)))
        assertNull(RadioPackets.unpack(ByteArray(4096)))
        assertFalse(RadioPackets.isTxId("xyz"))
        assertFalse(RadioPackets.isTxId("ABCDEF0123456789"))
    }

    @Test
    fun signalsSurviveUnknownFields() {
        val talk = RadioSignal("0123456789abcdef", RadioSignal.TALK, groupId = "g", startedAt = 42, messageId = "m")
        val bytes = Codec.cbor.encodeToByteArray(RadioSignal.serializer(), talk)
        assertEquals(talk, Codec.cbor.decodeFromByteArray(RadioSignal.serializer(), bytes))
        // Ein END ohne optionale Felder (so schickt es eine knappe Gegenseite) bekommt die Standardwerte.
        val end = Codec.cbor.decodeFromByteArray(RadioSignal.serializer(), Codec.cbor.encodeToByteArray(RadioSignal.serializer(), RadioSignal("0123456789abcdef", RadioSignal.END)))
        assertNull(end.groupId)
        assertEquals(0, end.durationMs)
        // Eine neuere Version mit zusätzlichem Feld: wird überlesen.
        val newer = Codec.cbor.encodeToByteArray(Newer.serializer(), Newer("0123456789abcdef", RadioSignal.END, 1500, "zukunft"))
        assertEquals(1500, Codec.cbor.decodeFromByteArray(RadioSignal.serializer(), newer).durationMs)
    }

    @Test
    fun shortTransmissionIsPlayedOutWhenDraining() {
        // Ein Funkspruch kürzer als der Vorlauf: nach dem END wird er trotzdem ganz abgespielt.
        val stream = AudioStream(clock = { 0L }, jitter = eu.threedns.meshup.call.JitterControl(minFrames = 6, maxFrames = 25))
        repeat(3) { stream.receive(callPacket(it)) }
        assertNull(stream.next(0))
        stream.draining = true
        var frames = 0
        while (stream.next(0) != null) frames++
        assertTrue("alle drei Blöcke plus kurzes Ausblenden (höchstens 4 Ersatzblöcke): $frames", frames in 3..7)
        assertEquals(3, stream.played)
    }

    private fun <A, B> assertNotNullPair(p: Pair<A, B>?): Pair<A, B> {
        assertNotNull(p)
        return p!!
    }
}

/** So sähe ein RadioSignal einer neueren Version mit zusätzlichem Feld aus. */
@kotlinx.serialization.Serializable
private data class Newer(val txId: String, val type: Int, val durationMs: Int, val extra: String)
