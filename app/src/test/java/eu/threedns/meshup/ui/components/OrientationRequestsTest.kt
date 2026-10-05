package eu.threedns.meshup.ui.components

import android.content.pm.ActivityInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ausrichtungswünsche der Bildschirme (frei drehen, Hochformat beim Zeichnen) und der Vollbild-Knopf im Video. */
class OrientationRequestsTest {

    private val free = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    private val portrait = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    private val landscape = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

    @Test
    fun withoutRequestsTheAppRotatesFreely() {
        assertEquals(free, OrientationRequests().current())
    }

    @Test
    fun latestRequestWinsAndWithdrawingFallsBack() {
        val r = OrientationRequests()
        val editor = Any()
        val video = Any()
        assertEquals(portrait, r.set(editor, portrait))
        assertEquals(landscape, r.set(video, landscape))
        // Das Video gibt frei: wieder der Wunsch des Editors, nicht „wie vorher gemerkt“.
        assertEquals(portrait, r.set(video, null))
        assertEquals(free, r.set(editor, null))
    }

    @Test
    fun withdrawingAnOlderRequestKeepsTheNewer() {
        val r = OrientationRequests()
        val a = Any()
        val b = Any()
        r.set(a, portrait)
        r.set(b, landscape)
        assertEquals(landscape, r.set(a, null))
    }

    @Test
    fun changingARequestMakesItTheNewest() {
        val r = OrientationRequests()
        val a = Any()
        val b = Any()
        r.set(a, portrait)
        r.set(b, landscape)
        // a ändert seinen Wunsch: jetzt gilt seiner.
        val sensorPortrait = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        assertEquals(sensorPortrait, r.set(a, sensorPortrait))
        // Gleicher Wunsch erneut: bleibt, wo er ist (kein Springen bei jeder Komposition).
        val c = OrientationRequests()
        c.set(a, portrait)
        c.set(b, landscape)
        assertEquals(landscape, c.set(a, portrait))
    }

    @Test
    fun heldOrientationFromSensorAngle() {
        assertEquals(false, FullscreenRotation.heldLandscape(0))
        assertEquals(false, FullscreenRotation.heldLandscape(350))
        assertEquals(false, FullscreenRotation.heldLandscape(180))
        assertEquals(true, FullscreenRotation.heldLandscape(90))
        assertEquals(true, FullscreenRotation.heldLandscape(270))
        // Schräg oder flach (unbekannt): weder noch.
        assertNull(FullscreenRotation.heldLandscape(45))
        assertNull(FullscreenRotation.heldLandscape(-1))
    }

    @Test
    fun forcedOrientationIsReleasedOnlyWhenHeldThatWayWithAutoRotate() {
        // Quer erzwungen, Handy noch hochkant: bleibt erzwungen.
        assertFalse(FullscreenRotation.release(forcedLandscape = true, degrees = 0, autoRotate = true))
        // Quer gedreht: frei – ab jetzt folgt die App wieder dem Gerät.
        assertTrue(FullscreenRotation.release(forcedLandscape = true, degrees = 270, autoRotate = true))
        // Ohne Auto-Drehen nie freigeben, sonst spränge die App sofort zurück ins gesperrte Format.
        assertFalse(FullscreenRotation.release(forcedLandscape = true, degrees = 270, autoRotate = false))
        assertTrue(FullscreenRotation.release(forcedLandscape = false, degrees = 5, autoRotate = true))
    }

    @Test
    fun fullscreenButtonTogglesToTheOtherFormatOrWithdraws() {
        assertEquals(true, FullscreenRotation.toggle(forced = null, landscapeNow = false))
        assertEquals(false, FullscreenRotation.toggle(forced = null, landscapeNow = true))
        assertNull(FullscreenRotation.toggle(forced = true, landscapeNow = true))
        assertNull(FullscreenRotation.toggle(forced = false, landscapeNow = false))
        assertEquals(landscape, FullscreenRotation.orientationOf(true))
        assertEquals(portrait, FullscreenRotation.orientationOf(false))
        assertNull(FullscreenRotation.orientationOf(null))
    }
}
