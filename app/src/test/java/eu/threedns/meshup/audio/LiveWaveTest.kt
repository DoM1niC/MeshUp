package eu.threedns.meshup.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Live-Wellenform beim Aufnehmen: Im Emulator ist das Mikrofon stumm, Debug-Builds können deshalb einen
 * Testpegel nehmen (VoiceRecorder). Er muss wie Sprache aussehen – und die Live-Anzeige wie die gesendete
 * Wellenform ihm folgen.
 */
class LiveWaveTest {
    private val frames = (0 until 200).map { VoiceWaveform.testPeak(it * VoiceWaveform.FRAME_MS.toLong()) }

    @Test
    fun testLevelLooksLikeSpeech() {
        // Atempausen (fast still) und Silben (deutlich lauter), alles im gültigen Bereich.
        assertTrue(frames.all { it in 0f..1f })
        assertTrue(frames.count { it < 0.01f } > 20)
        assertTrue(frames.count { it > 0.2f } > 20)
        // Fest vorgegeben: zweimal gleich.
        assertEquals(frames, (0 until 200).map { VoiceWaveform.testPeak(it * VoiceWaveform.FRAME_MS.toLong()) })
    }

    @Test
    fun liveLevelsFollowTheTestLevel() {
        val live = frames.map { VoiceWaveform.liveLevel(it) }
        // Pausen ganz unten, Silben weit oben – die Anzeige bewegt sich also wirklich.
        assertTrue(live.min() == 0f)
        assertTrue("höchster Pegel ${live.max()}", live.max() > 0.7f)
        assertTrue(live.distinct().size > 30)
    }

    @Test
    fun sentWaveformIsNotFlat() {
        val bars = VoiceWaveform.fromFrames(frames.toFloatArray())
        assertEquals(VoiceWaveform.BARS, bars.size)
        val values = bars.map { it.toInt() and 0xff }
        // Pausen flach, Betonungen hoch – kein gleichmäßiger Block.
        assertTrue(values.count { it < 30 } >= 4)
        assertTrue(values.max() > 200)
        assertTrue(!VoiceWaveform.needsAnalysis(bars))
    }
}
