package eu.threedns.meshup.files

import eu.threedns.meshup.mesh.protocol.FileOffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Videonotizen: Zuschnitt, Längenregeln und wann ein empfangenes Video als Videonotiz gilt. */
class VideoNoteTest {
    private fun offer(mime: String = "video/mp4", videoNote: Boolean = true) =
        FileOffer(ByteArray(16), "PTV_1.mp4", mime, 1_000, 262_144, ByteArray(32), ByteArray(0), videoNote = videoNote)

    @Test
    fun `Quadrat aus der kurzen Seite, höchstens 480, gerade`() {
        // Hochkant aufgenommen (HD): die Breite ist die kurze Seite.
        assertEquals(480, VideoNote.side(720, 1280))
        assertEquals(480, VideoNote.side(1920, 1080))
        // Kleinere Aufnahmen werden nicht vergrößert, aber gerade.
        assertEquals(360, VideoNote.side(360, 640))
        assertEquals(354, VideoNote.side(355, 640))
        assertEquals(0, VideoNote.side(0, 640))
        assertEquals(0, VideoNote.side(640, -1))
    }

    @Test
    fun `zu lange Aufnahmen auf die erste Minute gekürzt`() {
        assertNull(VideoNote.clip(5_000))
        assertNull("genau eine Minute bleibt ganz", VideoNote.clip(VideoNote.MAX_MS))
        assertNull("Länge unbekannt", VideoNote.clip(0))
        assertEquals(ClipRange(0, 60_000), VideoNote.clip(61_500))
    }

    @Test
    fun `Ring der Aufnahme läuft bis zur Höchstlänge`() {
        assertEquals(0f, VideoNote.progress(0), 0f)
        assertEquals(0.5f, VideoNote.progress(30_000), 0.0001f)
        assertEquals(1f, VideoNote.progress(90_000), 0f)
        assertEquals(0f, VideoNote.progress(-5), 0f)
    }

    @Test
    fun `eine volle Minute bleibt klein`() {
        val minute = VideoNote.estimatedBytes(VideoNote.MAX_MS, withAudio = true)
        assertTrue("$minute Bytes", minute in 5_000_000L..6_500_000L)
        assertTrue(VideoNote.estimatedBytes(VideoNote.MAX_MS, withAudio = false) < minute)
        assertEquals("höchstens eine Minute", minute, VideoNote.estimatedBytes(10 * VideoNote.MAX_MS, withAudio = true))
    }

    @Test
    fun `nur ein gekennzeichnetes Video ist eine Videonotiz`() {
        assertTrue(VideoNote.accepts(offer()))
        assertFalse("ohne Kennzeichen", VideoNote.accepts(offer(videoNote = false)))
        assertFalse("kein Video", VideoNote.accepts(offer(mime = "image/jpeg")))
        assertFalse("lange Sprachnachricht", VideoNote.accepts(offer(), voiceFile = true))
        assertFalse("einmal ansehen", VideoNote.accepts(offer(), viewOnce = true))
        assertFalse(VideoNote.accepts(null))
    }
}
