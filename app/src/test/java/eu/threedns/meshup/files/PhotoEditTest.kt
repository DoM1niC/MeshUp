package eu.threedns.meshup.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Foto vor dem Senden drehen und zuschneiden: Rahmen ziehen (frei und mit festem Seitenverhältnis), Griffe treffen,
 * Drehen samt Ausschnitt und der Pixel-Ausschnitt im ungedrehten Bild, aus dem gerechnet wird.
 */
class PhotoEditTest {
    private val eps = 1e-4f

    private fun assertBox(expected: CropBox, actual: CropBox) {
        assertEquals("links", expected.left, actual.left, eps)
        assertEquals("oben", expected.top, actual.top, eps)
        assertEquals("rechts", expected.right, actual.right, eps)
        assertEquals("unten", expected.bottom, actual.bottom, eps)
    }

    private fun inside(box: CropBox) = box.left >= -eps && box.top >= -eps && box.right <= 1 + eps && box.bottom <= 1 + eps

    @Test
    fun nothingChangedSendsTheOriginal() {
        assertTrue(PhotoEdit().unchanged)
        assertFalse(PhotoEdit(rotation = 90).unchanged)
        assertFalse(PhotoEdit(crop = CropBox(0.1f, 0f, 1f, 1f)).unchanged)
        // Viermal gedreht ist wieder das Original.
        var edit = PhotoEdit()
        repeat(4) { edit = edit.rotatedClockwise() }
        assertTrue(edit.unchanged)
    }

    @Test
    fun cornerDragResizesFreely() {
        val box = CropBox.FULL.resized(CropHandle.TOP_LEFT, 0.2f, 0.1f, 0.1f, 0.1f)
        assertBox(CropBox(0.2f, 0.1f, 1f, 1f), box)
        val edge = box.resized(CropHandle.RIGHT, -0.3f, 0.5f, 0.1f, 0.1f)
        // Die rechte Kante bewegt nur rechts – senkrecht zu ziehen ändert nichts.
        assertBox(CropBox(0.2f, 0.1f, 0.7f, 1f), edge)
    }

    @Test
    fun neverSmallerThanMinimumNorOutside() {
        val shrunk = CropBox.FULL.resized(CropHandle.BOTTOM_RIGHT, -5f, -5f, 0.2f, 0.25f)
        assertBox(CropBox(0f, 0f, 0.2f, 0.25f), shrunk)
        val grown = CropBox(0.2f, 0.2f, 0.6f, 0.6f).resized(CropHandle.TOP_LEFT, -3f, -3f, 0.1f, 0.1f)
        assertBox(CropBox(0f, 0f, 0.6f, 0.6f), grown)
        // Schon kleiner als das Minimum (etwa nach dem Drehen des Geräts): kein Absturz, bleibt im Bild.
        val tiny = CropBox(0f, 0f, 0.05f, 0.05f)
        for (h in CropHandle.entries) assertTrue(h.name, inside(tiny.resized(h, 0.01f, 0.01f, 0.1f, 0.1f)))
    }

    @Test
    fun moveStaysInsideAndKeepsSize() {
        val box = CropBox(0.2f, 0.2f, 0.6f, 0.5f)
        assertBox(CropBox(0.6f, 0f, 1f, 0.3f), box.moved(0.9f, -0.9f))
        assertBox(box, box.resized(CropHandle.MOVE, 0f, 0f, 0.1f, 0.1f))
    }

    @Test
    fun lockedRatioKeepsRatioAndOppositeCorner() {
        // Quadrat auf einem 4:3-Foto: in Bruchteilen 3/4 so breit wie hoch.
        val ratio = CropAspect.SQUARE.ratioIn(4f / 3)!!
        assertEquals(0.75f, ratio, eps)
        val box = CropBox.FULL.withRatio(ratio)
        assertBox(CropBox(0.125f, 0f, 0.875f, 1f), box)
        val dragged = box.resized(CropHandle.BOTTOM_RIGHT, -0.3f, -0.1f, 0.05f, 0.05f, ratio)
        assertEquals(box.left, dragged.left, eps)
        assertEquals(box.top, dragged.top, eps)
        assertEquals(ratio, dragged.width / dragged.height, eps)
        // Weit hinaus gezogen: so groß, wie es im Bild geht – Verhältnis bleibt.
        val far = dragged.resized(CropHandle.BOTTOM_RIGHT, 5f, 5f, 0.05f, 0.05f, ratio)
        assertTrue(inside(far))
        assertEquals(ratio, far.width / far.height, eps)
        assertEquals(1f, far.bottom, eps)
        // Kanten ziehen mit festem Verhältnis nichts.
        assertBox(box, box.resized(CropHandle.LEFT, 0.2f, 0f, 0.05f, 0.05f, ratio))
    }

    @Test
    fun ratioFitsAroundCurrentCenter() {
        // 16:9 auf einem Hochformat (3:4): volle Breite, mittig um die bisherige Mitte.
        val ratio = CropAspect.LANDSCAPE_16_9.ratioIn(3f / 4)!!
        val box = CropBox(0f, 0.6f, 1f, 1f).withRatio(ratio)
        assertEquals(1f, box.width, eps)
        assertEquals(ratio, box.width / box.height, eps)
        assertTrue(inside(box))
        assertEquals(1f, box.bottom, eps)
        assertNull(CropAspect.FREE.ratioIn(1.5f))
        assertEquals(1f, CropAspect.ORIGINAL.ratioIn(1.5f)!!, eps)
    }

    @Test
    fun handlesAreFound() {
        val box = CropBox(0.2f, 0.2f, 0.8f, 0.8f)
        assertEquals(CropHandle.TOP_LEFT, box.handleAt(0.21f, 0.19f, 0.05f, 0.05f))
        assertEquals(CropHandle.BOTTOM_RIGHT, box.handleAt(0.83f, 0.78f, 0.05f, 0.05f))
        assertEquals(CropHandle.TOP, box.handleAt(0.5f, 0.22f, 0.05f, 0.05f))
        assertEquals(CropHandle.RIGHT, box.handleAt(0.79f, 0.5f, 0.05f, 0.05f))
        assertEquals(CropHandle.MOVE, box.handleAt(0.5f, 0.5f, 0.05f, 0.05f))
        assertNull(box.handleAt(0.05f, 0.5f, 0.05f, 0.05f))
        // Ohne Kanten (festes Verhältnis) verschiebt es dort.
        assertEquals(CropHandle.MOVE, box.handleAt(0.5f, 0.22f, 0.05f, 0.05f, edges = false))
    }

    @Test
    fun cropTurnsWithThePhoto() {
        // Linke Hälfte, dann 90° im Uhrzeigersinn: aus links wird oben.
        val edit = PhotoEdit(crop = CropBox(0f, 0f, 0.5f, 1f)).rotatedClockwise()
        assertEquals(90, edit.rotation)
        assertBox(CropBox(0f, 0f, 1f, 0.5f), edit.crop)
        // Im ungedrehten Bild ist es dieselbe linke Hälfte.
        assertBox(CropBox(0f, 0f, 0.5f, 1f), edit.sourceBox())
        assertEquals(4000 to 3000, PhotoEdit(rotation = 0).rotatedSize(4000, 3000))
        assertEquals(3000 to 4000, edit.rotatedSize(4000, 3000))
        assertEquals(CropAspect.PORTRAIT_3_4, CropAspect.LANDSCAPE_4_3.rotated())
        assertEquals(CropAspect.SQUARE, CropAspect.SQUARE.rotated())
    }

    @Test
    fun sourceBoxForEveryRotation() {
        // Oberes rechtes Viertel des gedrehten Bildes – wo liegt es im ungedrehten?
        val crop = CropBox(0.5f, 0f, 1f, 0.5f)
        assertBox(crop, PhotoEdit(0, crop).sourceBox())
        assertBox(CropBox(0f, 0f, 0.5f, 0.5f), PhotoEdit(90, crop).sourceBox())
        assertBox(CropBox(0f, 0.5f, 0.5f, 1f), PhotoEdit(180, crop).sourceBox())
        assertBox(CropBox(0.5f, 0.5f, 1f, 1f), PhotoEdit(270, crop).sourceBox())
        // Mitdrehen und Zurückrechnen passen zusammen: der Ausschnitt im Original bleibt derselbe.
        var edit = PhotoEdit(crop = CropBox(0.1f, 0.2f, 0.4f, 0.9f))
        repeat(3) {
            edit = edit.rotatedClockwise()
            assertBox(CropBox(0.1f, 0.2f, 0.4f, 0.9f), edit.sourceBox())
        }
    }

    @Test
    fun pixelsStayInsideTheBitmap() {
        assertEquals(PixelBox(0, 0, 4000, 3000), PhotoEdit().sourcePixels(4000, 3000))
        assertEquals(PixelBox(2000, 0, 2000, 1500), PhotoEdit(crop = CropBox(0.5f, 0f, 1f, 0.5f)).sourcePixels(4000, 3000))
        // Winzig am Rand: mindestens ein Pixel, nie darüber hinaus.
        val p = PhotoEdit(crop = CropBox(0.9999f, 0.9999f, 1f, 1f)).sourcePixels(100, 100)
        assertTrue(p.width >= 1 && p.height >= 1 && p.x + p.width <= 100 && p.y + p.height <= 100)
    }
}
