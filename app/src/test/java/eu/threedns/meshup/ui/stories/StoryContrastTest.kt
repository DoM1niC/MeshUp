package eu.threedns.meshup.ui.stories

import eu.threedns.meshup.data.Stories
import eu.threedns.meshup.data.db.StoryKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lesbarkeit im Status-Betrachter: wann ein Textstatus als hell gilt und welche Farben die Bedienelemente dann haben. */
class StoryContrastTest {
    private fun argb(rgb: Long) = (0xFF000000 or rgb).toInt()

    @Test
    fun leuchtdichteNachWcag() {
        assertEquals(1.0, StoryContrast.luminance(argb(0xFFFFFF)), 1e-9)
        assertEquals(0.0, StoryContrast.luminance(argb(0x000000)), 1e-9)
        // Bekannte Werte: Mittelgrau #777777 ≈ 0,184, reines Grün ≈ 0,7152.
        assertEquals(0.184, StoryContrast.luminance(argb(0x777777)), 1e-3)
        assertEquals(0.7152, StoryContrast.luminance(argb(0x00FF00)), 1e-4)
        // Alpha zählt nicht.
        assertEquals(StoryContrast.luminance(argb(0x0078D4)), StoryContrast.luminance(0x000078D4), 1e-9)
    }

    @Test
    fun farbenDesEditorsBleibenDunkelMitWeisserSchrift() {
        for (bg in Stories.BACKGROUNDS) {
            assertFalse("%08X".format(bg), StoryContrast.isLight(bg))
            assertEquals(0xFFFFFFFF.toInt(), StoryContrast.textColor(bg))
            assertSame(StoryChrome.OnColor, StoryChrome.of(StoryKind.TEXT, bg, dimmed = false))
        }
        // Ältere Status ohne Farbe (0) sind schwarz.
        assertFalse(StoryContrast.isLight(0))
    }

    @Test
    fun helleFarbenAusWhatsAppBekommenDunkleSchriftUndSymbole() {
        for (rgb in listOf(0xFFFFFFL, 0xFFEB3BL, 0xE0E0E0L, 0xFFF59DL, 0xA5D6A7L, 0x90CAF9L, 0xFFCC80L)) {
            val bg = argb(rgb)
            assertTrue("%06X".format(rgb), StoryContrast.isLight(bg))
            assertEquals(StoryContrast.DARK_TEXT, StoryContrast.textColor(bg))
            assertSame(StoryChrome.OnLight, StoryChrome.of(StoryKind.TEXT, bg, dimmed = false))
        }
        // Kräftige mittlere Farben (Rosa, Hellorange, Lila) behalten weiße Schrift.
        for (rgb in listOf(0xFF8A8CL, 0xF48FB1L, 0xC69FCCL, 0xFF8A65L)) assertFalse("%06X".format(rgb), StoryContrast.isLight(argb(rgb)))
    }

    @Test
    fun fotosVideosUndAbgedunkeltImmerWeissMitVerlauf() {
        val white = argb(0xFFFFFF)
        assertSame(StoryChrome.OnMedia, StoryChrome.of(StoryKind.IMAGE, white, dimmed = false))
        assertSame(StoryChrome.OnMedia, StoryChrome.of(StoryKind.VIDEO, 0, dimmed = false))
        // Beim Antworten liegt Schwarz über dem Status – auch auf Weiß dann helle Elemente.
        assertSame(StoryChrome.OnMedia, StoryChrome.of(StoryKind.TEXT, white, dimmed = true))
        assertTrue(StoryChrome.OnMedia.hasShade && StoryChrome.OnMedia.scrim in 0.45f..0.55f && !StoryChrome.OnMedia.light)
        assertTrue(StoryChrome.OnColor.scrim < StoryChrome.OnMedia.scrim)
        assertTrue(!StoryChrome.OnLight.hasShade && StoryChrome.OnLight.scrim == 0f && StoryChrome.OnLight.light)
    }
}
