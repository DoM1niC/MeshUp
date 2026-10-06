package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.ui.chat.VideoNotes.Seen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Videonotizen im Chat: Größe des Kreises und welche gerade stumm läuft. */
class VideoNotesTest {
    @Test
    fun `sichtbarer Anteil eines Eintrags`() {
        assertEquals(1f, VideoNotes.share(offset = 100, size = 300, viewportStart = 0, viewportEnd = 1000), 0f)
        assertEquals(0.5f, VideoNotes.share(offset = -150, size = 300, viewportStart = 0, viewportEnd = 1000), 0.0001f)
        assertEquals(0.25f, VideoNotes.share(offset = 925, size = 300, viewportStart = 0, viewportEnd = 1000), 0.0001f)
        assertEquals(0f, VideoNotes.share(offset = 1200, size = 300, viewportStart = 0, viewportEnd = 1000), 0f)
        assertEquals(0f, VideoNotes.share(offset = 0, size = 0, viewportStart = 0, viewportEnd = 1000), 0f)
        // Höher als die Liste (Querformat, mit Zitat): ganz im Bild, soweit es passt, zählt voll.
        assertEquals(1f, VideoNotes.share(offset = -100, size = 600, viewportStart = 0, viewportEnd = 400), 0f)
        assertEquals(0.5f, VideoNotes.share(offset = 200, size = 600, viewportStart = 0, viewportEnd = 400), 0.0001f)
    }

    @Test
    fun `nur eine stumm, die am weitesten sichtbare, beim Scrollen keine`() {
        val seen = listOf(Seen("neu", 0.8f), Seen("alt", 1f), Seen("halb", 0.5f))
        assertEquals("alt", VideoNotes.autoplay(seen, scrolling = false))
        assertNull(VideoNotes.autoplay(seen, scrolling = true))
        // Gleichstand: die erste (die Liste steht neueste zuerst).
        assertEquals("a", VideoNotes.autoplay(listOf(Seen("a", 1f), Seen("b", 1f)), scrolling = false))
        // Zu wenig zu sehen: keine.
        assertNull(VideoNotes.autoplay(listOf(Seen("a", 0.7f)), scrolling = false))
        assertNull(VideoNotes.autoplay(emptyList(), scrolling = false))
    }

    @Test
    fun `angetippte läuft weiter, solange sie zu sehen ist`() {
        val seen = listOf(Seen("a", 0.3f), Seen("b", 0.1f))
        assertEquals(setOf("a"), VideoNotes.visible(seen))
    }

    @Test
    fun `Kreis etwa zwei Drittel der Breite, in Grenzen`() {
        assertEquals(0.68f * 411, VideoNotes.diameterDp(411, 891), 0.01f)
        // Querformat: höchstens die halbe Höhe – sonst passt er nicht in die Liste zwischen Leiste und Eingabe.
        assertEquals(0.5f * 411, VideoNotes.diameterDp(891, 411), 0.01f)
        assertEquals(VideoNotes.MAX_DIAMETER_DP, VideoNotes.diameterDp(1280, 1200), 0f)
        assertEquals(VideoNotes.MIN_DIAMETER_DP, VideoNotes.diameterDp(200, 300), 0f)
        assertEquals(VideoNotes.MAX_DIAMETER_DP * VideoNotes.EXPANDED_SCALE, 364.8f, 0.01f)
    }

    @Test
    fun `Zeit und Ring`() {
        assertEquals(5_000L, VideoNotes.clockMs(loud = false, positionMs = 1_200, durationMs = 5_000))
        assertEquals(1_200L, VideoNotes.clockMs(loud = true, positionMs = 1_200, durationMs = 5_000))
        assertEquals(0.24f, VideoNotes.progress(1_200, 5_000), 0.0001f)
        assertEquals(0f, VideoNotes.progress(1_200, 0), 0f)
        assertEquals(1f, VideoNotes.progress(9_000, 5_000), 0f)
    }
}
