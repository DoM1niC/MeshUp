package eu.threedns.meshup.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioStreamTest {
    private var now = 0L
    private val stream = AudioStream { now }

    private fun frame(value: Int) = ShortArray(CallAudio.FRAME) { value.toShort() }

    private fun packet(seq: Int, value: Int): ByteArray {
        val block = Adpcm.encode(frame(value), CallAudio.FRAME, Adpcm.EncoderState())
        return byteArrayOf((seq shr 8).toByte(), seq.toByte()) + block
    }

    @Test
    fun waitsUntilTheJitterBufferIsFilled() {
        repeat(JitterControl.MIN_FRAMES - 1) { stream.offer(frame(1000)) }
        assertNull(stream.next(0))
        assertFalse(stream.primed)
        stream.offer(frame(1000))
        assertEquals(1000, stream.next(0)!![0].toInt())
        assertTrue(stream.primed)
    }

    @Test
    fun gapsAreConcealedThenTheBufferRefills() {
        repeat(JitterControl.MIN_FRAMES) { stream.offer(frame(2000)) }
        repeat(JitterControl.MIN_FRAMES) { stream.next(0) }
        // Erster fehlender Block: der letzte, halb so laut; danach Stille.
        assertEquals(1000, stream.next(0)!![0].toInt())
        assertEquals(0, stream.next(0)!![0].toInt())
        stream.next(0)
        stream.next(0)
        // Mehr als drei Lücken: wieder vorpuffern.
        assertFalse(stream.primed)
        assertNull(stream.next(0))
    }

    @Test
    fun decodesPacketsAndDropsStaleOnesAfterAPathChange() {
        stream.receive(packet(10, 3000))
        stream.receive(packet(11, 3000))
        // Altes von der vorigen Verbindung kommt zu spät.
        stream.receive(packet(5, -3000))
        stream.receive(packet(12, 3000))
        // Wäre das alte Paket nicht verworfen worden, käme hier ein negativer Block.
        var last = ShortArray(0)
        repeat(3) {
            last = stream.next(0)!!
            assertTrue("Block ${last[100]}", last[100] > 2000)
        }
        assertEquals(last[100] / 2, stream.next(0)!![100].toInt())
    }

    @Test
    fun quietFramesCountAsPauses() {
        assertTrue(AudioStream.isQuiet(frame(100)))
        assertFalse(AudioStream.isQuiet(frame(5000)))
    }

    @Test
    fun remembersWhenSomeoneLastSpoke() {
        repeat(JitterControl.MIN_FRAMES) { stream.offer(frame(100)) }
        now = 1000
        repeat(JitterControl.MIN_FRAMES) { stream.next(0) }
        assertEquals(0, stream.voiceAt)
        val loud = frame(6000)
        stream.offer(loud)
        now = 2000
        assertSame(loud, stream.next(0))
        assertEquals(2000, stream.voiceAt)
    }
}
