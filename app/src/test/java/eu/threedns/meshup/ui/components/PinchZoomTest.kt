package eu.threedns.meshup.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Zoom mit zwei Fingern (Bildbetrachter, Foto-Status): Punkt unter den Fingern, Grenzen, Zurückfedern. */
class PinchZoomTest {
    /** Fläche 1000 × 2000 px, Mitte bei (500, 1000). */
    private val area = Size(1000f, 2000f)
    private val center = Offset(500f, 1000f)

    private fun assertNear(expected: Offset, actual: Offset, delta: Float = 1e-2f) {
        assertEquals(expected.x, actual.x, delta)
        assertEquals(expected.y, actual.y, delta)
    }

    /** Wo ein Punkt [p] der ungezoomten Fläche nach dem Zoom liegt (graphicsLayer skaliert um die Mitte, dann verschieben). */
    private fun PinchZoom.screen(p: Offset) = center + (p - center) * scale + offset

    @Test
    fun `in der Mitte gezoomt bleibt das Bild mittig`() {
        val z = PinchZoom.NONE.step(center, 2f, Offset.Zero, area)
        assertEquals(2f, z.scale, 1e-4f)
        assertNear(Offset.Zero, z.offset)
        assertTrue(z.zoomed)
    }

    @Test
    fun `was zwischen den Fingern liegt bleibt unter ihnen`() {
        val fingers = Offset(800f, 400f)
        var z = PinchZoom.NONE.step(fingers, 1.5f, Offset.Zero, area)
        assertNear(fingers, z.screen(fingers))
        // Ein zweiter Schritt um denselben Punkt: weiterhin darunter.
        val before = z
        val content = (fingers - center - before.offset) / before.scale + center
        z = z.step(fingers, 1.4f, Offset.Zero, area)
        assertNear(fingers, z.screen(content))
    }

    @Test
    fun `verschieben endet am Rand`() {
        val z = PinchZoom(2f).step(center, 1f, Offset(5000f, -5000f), area)
        // Bei Zoom 2 ragt das Bild links und rechts je eine halbe Breite über, oben und unten je eine halbe Höhe.
        assertNear(Offset(500f, -1000f), z.offset)
    }

    @Test
    fun `kleiner als die ganze Ansicht wird es nicht`() {
        assertSame(PinchZoom.NONE, PinchZoom(1.2f, Offset(50f, 50f)).step(center, 0.5f, Offset(30f, 0f), area))
        assertSame(PinchZoom.NONE, PinchZoom.NONE.step(Offset(10f, 10f), 0.8f, Offset(100f, 100f), area))
        assertFalse(PinchZoom.NONE.zoomed)
    }

    @Test
    fun `stärker als das Maximum nicht`() {
        assertEquals(PinchZoom.MAX, PinchZoom(5f).step(center, 3f, Offset.Zero, area).scale, 1e-4f)
        assertEquals(3f, PinchZoom.NONE.step(center, 10f, Offset.Zero, area, max = 3f).scale, 1e-4f)
    }

    @Test
    fun `beim Herauszoomen gleitet es in die Mitte zurück`() {
        // Ganz am rechten Rand bei Zoom 3, dann auf 1,5: die Grenze schrumpft mit, das Bild rückt nach.
        val z = PinchZoom(3f, Offset(1000f, 0f)).step(Offset(1000f, 1000f), 0.5f, Offset.Zero, area)
        assertEquals(1.5f, z.scale, 1e-4f)
        assertTrue(z.offset.x <= 250f + 1e-3f)
    }

    @Test
    fun `zurückfedern führt von diesem Zoom zur ganzen Ansicht`() {
        val z = PinchZoom(3f, Offset(400f, -200f))
        assertEquals(z, z.toward(0f))
        val half = z.toward(0.5f)
        assertEquals(2f, half.scale, 1e-4f)
        assertNear(Offset(200f, -100f), half.offset)
        assertSame(PinchZoom.NONE, z.toward(1f))
    }
}
