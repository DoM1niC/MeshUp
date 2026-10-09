package eu.threedns.meshup.ui.stories

import eu.threedns.meshup.ui.stories.Collage.Pan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CollageTest {
    @Test
    fun layoutsForTwoToSixPhotosCoverTheWholeStatus() {
        for (n in Collage.MIN_PHOTOS..Collage.MAX_PHOTOS) {
            val layouts = Collage.layouts(n)
            assertTrue("$n Fotos: mehrere Layouts", layouts.size >= 2)
            for ((i, cells) in layouts.withIndex()) {
                assertEquals("$n Fotos, Layout $i: ein Feld je Foto", n, cells.size)
                assertTrue("$n Fotos, Layout $i: ohne Lücken und Überlappung", Collage.covers(cells))
            }
            assertEquals("$n Fotos: keine doppelten Layouts", layouts.size, layouts.toSet().size)
        }
        assertTrue(Collage.layouts(1).isEmpty())
        assertTrue(Collage.layouts(7).isEmpty())
    }

    @Test
    fun linesOnlyBetweenCells() {
        val (top, bottom) = Collage.layouts(2).first()
        val a = Collage.box(top, 1080f, 1920f)
        val b = Collage.box(bottom, 1080f, 1920f)
        // Außen bündig, dazwischen 4 px Linie.
        assertEquals(0f, a.left, 0.01f)
        assertEquals(0f, a.top, 0.01f)
        assertEquals(1080f, a.right, 0.01f)
        assertEquals(1920f, b.bottom, 0.01f)
        assertEquals(4f, b.top - a.bottom, 0.01f)
        // Auf der Linie trifft man kein Feld, sonst das richtige.
        val cells = listOf(top, bottom)
        assertEquals(0, Collage.hit(cells, 1080f, 1920f, 500f, 100f))
        assertEquals(1, Collage.hit(cells, 1080f, 1920f, 500f, 1500f))
        assertEquals(-1, Collage.hit(cells, 1080f, 1920f, 500f, 960f))
    }

    @Test
    fun photoAlwaysFillsItsCell() {
        val cell = Collage.Box(0f, 0f, 540f, 960f)
        // Querformat 4:3 im hohen Feld: Höhe passt, Breite ragt hinaus, mittig.
        val placed = Collage.place(cell, 400f, 300f, Pan())
        assertEquals(960f, placed.height, 0.01f)
        assertEquals(1280f, placed.width, 0.01f)
        assertEquals(-370f, placed.left, 0.01f)
        // Verschieben nur so weit, dass kein Rand frei wird; senkrecht gar nicht.
        val moved = Collage.gesture(Pan(), cell, 400f, 300f, dx = 10_000f, dy = 500f, zoom = 1f)
        val p = Collage.place(cell, 400f, 300f, moved)
        assertEquals(0f, p.left, 0.01f)
        assertEquals(0f, moved.y, 0.0001f)
        // Herauszoomen geht nicht unter „füllt das Feld“, hinein höchstens bis MAX_ZOOM.
        assertEquals(1f, Collage.gesture(Pan(), cell, 400f, 300f, 0f, 0f, 0.2f).zoom, 0.0001f)
        assertEquals(Collage.MAX_ZOOM, Collage.gesture(Pan(), cell, 400f, 300f, 0f, 0f, 50f).zoom, 0.0001f)
        // Zoom und Versatz sind Anteile: In doppelter Auflösung liegt das Foto gleich.
        val zoomed = Collage.gesture(Pan(), cell, 400f, 300f, -100f, 50f, 2f)
        val big = Collage.place(Collage.Box(0f, 0f, 1080f, 1920f), 400f, 300f, zoomed)
        val small = Collage.place(cell, 400f, 300f, zoomed)
        assertEquals(small.left * 2, big.left, 0.05f)
        assertEquals(small.top * 2, big.top, 0.05f)
    }
}
