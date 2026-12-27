package eu.threedns.meshup.files

import eu.threedns.meshup.audio.MusicWaveform
import eu.threedns.meshup.ui.stories.StoryMusicRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Musik im Status: Länge des Ausschnitts, Maße des Videos aus einem Standbild, Wellenform. */
class SoundtrackTest {
    @Test
    fun `Musik endet spätestens mit dem Video`() {
        val sound = Soundtrack(File("lied"), ClipRange(40_000, 70_000))
        assertEquals(ClipRange(40_000, 52_000), sound.limited(12_000).clip)
        assertSame(sound, sound.limited(30_000))
        assertSame(sound, sound.limited(90_000))
        // Länge des Videos unbekannt: nichts kürzen.
        assertSame(sound, sound.limited(0))
    }

    @Test
    fun `Griffe schieben die Auswahl an der Höchstlänge mit`() {
        val r = ClipRange(60_000, 72_000)
        fun start(to: Long) = VideoTrim.pushStart(r, to, 200_000, 12_000)
        fun end(to: Long) = VideoTrim.pushEnd(r, to, 200_000, 12_000)
        assertEquals(ClipRange(40_000, 52_000), start(40_000))
        assertEquals(ClipRange(100_000, 112_000), end(112_000))
        // Nach innen wird sie kürzer, nie unter eine Sekunde; an den Rändern des Titels ist Schluss.
        assertEquals(ClipRange(65_000, 72_000), start(65_000))
        assertEquals(ClipRange(71_000, 72_000), start(90_000))
        assertEquals(ClipRange(60_000, 61_000), end(10_000))
        assertEquals(ClipRange(0, 12_000), start(-5_000))
        assertEquals(ClipRange(188_000, 200_000), end(300_000))
        // Titel kürzer als die Mindestlänge.
        assertEquals(ClipRange(0, 500), VideoTrim.pushEnd(ClipRange(0, 500), 100, 500, 12_000))
        assertEquals(ClipRange(0, 500), VideoTrim.pushStart(ClipRange(0, 500), 300, 500, 12_000))
    }

    @Test
    fun `Vorschlag beim Öffnen`() {
        assertEquals(ClipRange(0, 30_000), StoryMusicRules.initial(200_000, StoryMusicRules.DEFAULT_MS, 90_000))
        // Kurzer Titel ganz, unter einem Video so lang wie dieses, nie über 90 s.
        assertEquals(ClipRange(0, 8_000), StoryMusicRules.initial(8_000, StoryMusicRules.DEFAULT_MS, 90_000))
        assertEquals(ClipRange(0, 12_000), StoryMusicRules.initial(200_000, 12_000, 12_000))
        assertEquals(ClipRange(0, 90_000), StoryMusicRules.initial(200_000, 100_000, 90_000))
    }

    @Test
    fun `Video aus einem Bild bleibt in Full HD und hat gerade Maße`() {
        assertEquals(1080 to 1920, StillVideo.size(1080, 1920))
        assertEquals(1080 to 1440, StillVideo.size(1536, 2048))
        assertEquals(1440 to 1080, StillVideo.size(2048, 1536))
        // Hoher Screenshot: Die lange Seite begrenzt.
        assertEquals(864 to 1920, StillVideo.size(1080, 2400))
        // Nie vergrößert.
        assertEquals(300 to 200, StillVideo.size(301, 201))
        assertEquals(1920 to 2, StillVideo.size(4000, 1))
    }

    @Test
    fun `Wellenform spreizt laute Musik`() {
        // Leises Intro, dann Refrain: Das Intro ist deutlich niedriger, obwohl es in dB nah dran ist.
        val bars = MusicWaveform.of(FloatArray(1000) { if (it < 500) 0.5f else 0.9f }, 10)
        assertEquals(10, bars.size)
        assertEquals(1f, bars.last(), 0.001f)
        assertTrue("${bars[0]}", bars[0] in 0.1f..0.4f)
        assertTrue(MusicWaveform.of(FloatArray(100), 4).all { it == MusicWaveform.MIN })
        assertTrue(MusicWaveform.of(FloatArray(0), 4).all { it == MusicWaveform.MIN })
        // Weniger Fenster als Balken (sehr kurzer Titel).
        assertEquals(8, MusicWaveform.of(floatArrayOf(0.2f, 0.8f), 8).size)
    }
}
