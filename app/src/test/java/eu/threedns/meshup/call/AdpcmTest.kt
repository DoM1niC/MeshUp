package eu.threedns.meshup.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class AdpcmTest {

    @Test
    fun sineSurvivesRoundTripWithGoodSnr() {
        val rate = 16000
        val frame = 320
        val frames = 50
        val state = Adpcm.EncoderState()
        var signalPower = 0.0
        var noisePower = 0.0
        val decoded = ShortArray(frame)
        for (f in 0 until frames) {
            val pcm = ShortArray(frame) { i ->
                val t = (f * frame + i).toDouble() / rate
                (8000 * sin(2 * PI * 440 * t) + 3000 * sin(2 * PI * 1250 * t)).toInt().toShort()
            }
            val block = Adpcm.encode(pcm, frame, state)
            assertEquals(Adpcm.HEADER + frame / 2, block.size)
            assertEquals(frame, Adpcm.decode(block, 0, block.size, decoded))
            if (f < 2) continue // Einschwingen
            for (i in 0 until frame) {
                signalPower += pcm[i].toDouble() * pcm[i]
                val e = (pcm[i] - decoded[i]).toDouble()
                noisePower += e * e
            }
        }
        val snrDb = 10 * kotlin.math.log10(signalPower / noisePower)
        assertTrue("SNR $snrDb dB zu niedrig", snrDb > 20)
    }

    @Test
    fun blocksDecodeIndependently() {
        val state = Adpcm.EncoderState()
        val pcm = ShortArray(320) { (it * 50 % 20000 - 10000).toShort() }
        Adpcm.encode(pcm, 320, state)
        val second = Adpcm.encode(pcm, 320, state)
        // Den zweiten Block ohne den ersten dekodieren: muss trotzdem nahe am Original liegen.
        val out = ShortArray(320)
        Adpcm.decode(second, 0, second.size, out)
        val rms = sqrt(pcm.indices.sumOf { val d = (pcm[it] - out[it]).toDouble(); d * d } / pcm.size)
        assertTrue("RMS-Fehler $rms", rms < 2500)
    }
}
