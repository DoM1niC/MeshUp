package eu.threedns.meshup.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class CameraZoomTest {
    // A063 hinten: Hauptkamera, Weitwinkel als eigene Kamera, dazu eine „logische“ Kamera ohne Zoombereich.
    private val a063Back = listOf(Lens(0, 1f, 1f, 8f), Lens(2, 0.603f, 1f, 8f), Lens(3, 1f, 1f, 1f))

    // Pixel hinten: eine Kamera, die über ihren Zoombereich selbst zwischen Weitwinkel, Haupt- und Telekamera umschaltet.
    private val pixelBack = listOf(Lens(0, 1f, 0.5f, 30f))

    @Test
    fun separateWideLensBecomesStep() {
        val lenses = CameraZoom.lenses(a063Back)
        // Die logische Kamera ohne Zoombereich zeigt dasselbe wie die Hauptkamera – diese bleibt.
        assertEquals(listOf(2, 0), lenses.map { it.id })
        assertEquals(listOf(0.603f, 1f, 2f), CameraZoom.steps(lenses))
    }

    @Test
    fun pickPrefersOpticsOverCrop() {
        val lenses = CameraZoom.lenses(a063Back)
        assertEquals(2 to 1f, CameraZoom.pick(lenses, 0.603f)!!.let { it.first.id to it.second })
        // Ab 1× die Hauptkamera – nicht das Weitwinkel mit Ausschnitt.
        assertEquals(0 to 1f, CameraZoom.pick(lenses, 1f)!!.let { it.first.id to it.second })
        assertEquals(0 to 2f, CameraZoom.pick(lenses, 2f)!!.let { it.first.id to it.second })
        // Zwischen den Objektiven: das Weitwinkel, etwas hineingezoomt.
        val between = CameraZoom.pick(lenses, 0.8f)!!
        assertEquals(2, between.first.id)
        assertEquals(0.8f / 0.603f, between.second, 0.001f)
        // Außerhalb: so weit es geht.
        assertEquals(2 to 1f, CameraZoom.pick(lenses, 0.3f)!!.let { it.first.id to it.second })
        assertEquals(0 to 8f, CameraZoom.pick(lenses, 20f)!!.let { it.first.id to it.second })
        assertNull(CameraZoom.pick(emptyList(), 1f))
    }

    @Test
    fun oneCameraSwitchingLensesItself() {
        val lenses = CameraZoom.lenses(pixelBack)
        // Weitwinkel (kleinster Zoom), Hauptkamera, 2× als Ausschnitt und das Tele, das die Kamera selbst einschaltet.
        assertEquals(listOf(0.5f, 1f, 2f, 5f), CameraZoom.steps(lenses, optical = listOf(0.5f, 1f, 5f)))
        assertEquals(0 to 0.5f, CameraZoom.pick(lenses, 0.5f)!!.let { it.first.id to it.second })
        assertEquals(0 to 5f, CameraZoom.pick(lenses, 5f)!!.let { it.first.id to it.second })
        // Ein Tele jenseits der Grenze für Anrufe gibt keine Stufe.
        assertEquals(listOf(0.5f, 1f, 2f), CameraZoom.steps(lenses, optical = listOf(12f)))
    }

    @Test
    fun frontCameraWithWideAngle() {
        // Vorn mit Weitwinkel im Zoombereich (wie bei Pixel): „0,7×“ und „1×“, dazu der Ausschnitt.
        assertEquals(listOf(0.7f, 1f, 2f), CameraZoom.steps(CameraZoom.lenses(listOf(Lens(1, 1f, 0.7f, 6f)))))
        // Eine Kamera ganz ohne Zoom: nichts zu wählen.
        assertEquals(emptyList<Float>(), CameraZoom.steps(CameraZoom.lenses(listOf(Lens(1, 1f, 1f, 1f)))))
        assertEquals(emptyList<Float>(), CameraZoom.steps(emptyList()))
    }

    @Test
    fun stepsStayApart() {
        // Ein Tele bei 1,9× und der Ausschnitt 2× wären fast dasselbe: Es bleibt, was näher an der Hauptkamera liegt.
        assertEquals(listOf(1f, 1.9f), CameraZoom.steps(listOf(Lens(0, 1f, 1f, 8f)), optical = listOf(1.9f)))
        // Dicht an der Hauptkamera bleibt „1×“.
        assertEquals(listOf(1f, 2f), CameraZoom.steps(listOf(Lens(0, 1f, 1f, 8f)), optical = listOf(1.04f, 0.97f)))
    }

    @Test
    fun brokenValuesAreIgnored() {
        val lenses = CameraZoom.lenses(listOf(Lens(0, 1f, 1f, 4f), Lens(1, 0f, 1f, 4f), Lens(2, Float.NaN, 1f, 4f), Lens(3, 0.5f, 2f, 1f)))
        assertEquals(listOf(0), lenses.map { it.id })
    }

    @Test
    fun nearestStepByRatio() {
        val steps = listOf(0.5f, 1f, 2f, 5f)
        assertEquals(1f, CameraZoom.nearest(steps, 1.3f))
        assertEquals(2f, CameraZoom.nearest(steps, 1.6f))
        assertEquals(0.5f, CameraZoom.nearest(steps, 0.6f))
        assertEquals(5f, CameraZoom.nearest(steps, 9f))
        assertNull(CameraZoom.nearest(emptyList(), 1f))
    }

    @Test
    fun labels() {
        assertEquals("0,6×", CameraZoom.label(0.603f, Locale.GERMANY))
        assertEquals("0.5×", CameraZoom.label(0.5f, Locale.US))
        assertEquals("1×", CameraZoom.label(1f, Locale.GERMANY))
        assertEquals("2×", CameraZoom.label(2f, Locale.GERMANY))
        // Ein Tele mit 4,9-fachem Ausschnitt heißt wie in der Kamera-App „5×“.
        assertEquals("5×", CameraZoom.label(4.9f, Locale.GERMANY))
        assertEquals("2,5×", CameraZoom.label(2.5f, Locale.GERMANY))
    }
}
