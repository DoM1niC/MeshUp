package eu.threedns.meshup.ui.camera

import eu.threedns.meshup.ui.camera.CameraModes.Gesture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regeln der eigenen Kamera: Modi je Ort, Wechsel per Wischen, Blitz und Licht, Zeit, Zoom und Gesten. */
class CameraModesTest {
    @Test
    fun `Modi im Chat wie bei WhatsApp, ohne Videos nur Foto`() {
        assertEquals(listOf(CameraMode.VIDEO, CameraMode.PHOTO, CameraMode.VIDEO_NOTE), CameraModes.forChat(videos = true, videoNotes = true))
        assertEquals(listOf(CameraMode.VIDEO, CameraMode.PHOTO), CameraModes.forChat(videos = true, videoNotes = false))
        // Als Pseudonym bzw. in einem Netz ohne Videos: nur Foto, auch keine Videonotiz.
        assertEquals(listOf(CameraMode.PHOTO), CameraModes.forChat(videos = false, videoNotes = true))
        assertEquals(listOf(CameraMode.VIDEO, CameraMode.PHOTO), CameraModes.STATUS)
    }

    @Test
    fun `Startmodus nur, wenn es ihn gibt`() {
        val all = CameraModes.forChat(videos = true, videoNotes = true)
        assertEquals(CameraMode.VIDEO_NOTE, CameraModes.initial(all, CameraMode.VIDEO_NOTE))
        assertEquals(CameraMode.PHOTO, CameraModes.initial(CameraModes.STATUS, CameraMode.VIDEO_NOTE))
        assertEquals(CameraMode.VIDEO, CameraModes.initial(listOf(CameraMode.VIDEO), CameraMode.PHOTO))
    }

    @Test
    fun `Wischen geht zum Nachbarn und bleibt am Rand`() {
        val all = CameraModes.forChat(videos = true, videoNotes = true)
        assertEquals(CameraMode.VIDEO_NOTE, CameraModes.step(all, CameraMode.PHOTO, 1))
        assertEquals(CameraMode.VIDEO, CameraModes.step(all, CameraMode.PHOTO, -1))
        assertEquals(CameraMode.VIDEO_NOTE, CameraModes.step(all, CameraMode.VIDEO_NOTE, 1))
        assertEquals(CameraMode.VIDEO, CameraModes.step(all, CameraMode.VIDEO, -1))
        // Nicht in der Reihe: bleibt.
        assertEquals(CameraMode.VIDEO_NOTE, CameraModes.step(CameraModes.STATUS, CameraMode.VIDEO_NOTE, -1))
    }

    @Test
    fun `Videonotiz vorn, sonst hinten`() {
        assertTrue(CameraModes.startsFront(CameraMode.VIDEO_NOTE))
        assertFalse(CameraModes.startsFront(CameraMode.PHOTO))
        assertFalse(CameraModes.startsFront(CameraMode.VIDEO))
    }

    @Test
    fun `Blitz reihum aus, an, automatisch`() {
        assertEquals(PhotoFlash.ON, CameraModes.next(PhotoFlash.OFF))
        assertEquals(PhotoFlash.AUTO, CameraModes.next(PhotoFlash.ON))
        assertEquals(PhotoFlash.OFF, CameraModes.next(PhotoFlash.AUTO))
    }

    @Test
    fun `Frontkamera leuchtet mit dem Bildschirm, hinten nur mit LED`() {
        for (m in CameraMode.entries) {
            assertEquals(LightControl.SCREEN, CameraModes.lightControl(m, front = true, hasFlash = false))
            assertEquals(LightControl.SCREEN, CameraModes.lightControl(m, front = true, hasFlash = true))
            assertEquals(LightControl.NONE, CameraModes.lightControl(m, front = false, hasFlash = false))
        }
        assertEquals(LightControl.FLASH, CameraModes.lightControl(CameraMode.PHOTO, front = false, hasFlash = true))
        assertEquals(LightControl.TORCH, CameraModes.lightControl(CameraMode.VIDEO, front = false, hasFlash = true))
        assertEquals(LightControl.TORCH, CameraModes.lightControl(CameraMode.VIDEO_NOTE, front = false, hasFlash = true))
    }

    @Test
    fun `Zeit in der Pille`() {
        assertEquals("00:00", CameraModes.clock(0))
        assertEquals("00:05", CameraModes.clock(5_999))
        assertEquals("01:00", CameraModes.clock(60_000))
        assertEquals("1:02:03", CameraModes.clock(3_723_000))
        assertEquals("00:00", CameraModes.clock(-10))
    }

    @Test
    fun `Zoom in den Grenzen der Kamera`() {
        assertEquals(2f, CameraModes.zoom(1f, 2f, 1f, 8f), 0f)
        assertEquals(8f, CameraModes.zoom(4f, 3f, 1f, 8f), 0f)
        assertEquals(0.6f, CameraModes.zoom(1f, 0.5f, 0.6f, 8f), 0.0001f)
        assertEquals("ungültiger Faktor", 2f, CameraModes.zoom(2f, Float.NaN, 1f, 8f), 0f)
        assertEquals("Kamera ohne Zoom", 1f, CameraModes.zoom(1f, 2f, 1f, 1f), 0f)
    }

    @Test
    fun `Antippen, Wischen oder nichts`() {
        assertEquals(Gesture.TAP, CameraModes.gesture(3f, -2f, slop = 8f, swipe = 120f))
        assertEquals("nach links zum nächsten Modus", Gesture.SWIPE_NEXT, CameraModes.gesture(-200f, 20f, 8f, 120f))
        assertEquals(Gesture.SWIPE_PREVIOUS, CameraModes.gesture(160f, -30f, 8f, 120f))
        assertEquals("zu kurz", Gesture.NONE, CameraModes.gesture(-60f, 0f, 8f, 120f))
        assertEquals("eher senkrecht", Gesture.NONE, CameraModes.gesture(-150f, 140f, 8f, 120f))
    }

    @Test
    fun `Drehung der Aufnahme aus der Haltung`() {
        assertEquals(0, CameraModes.rotationOf(0))
        assertEquals(0, CameraModes.rotationOf(350))
        assertEquals("quer, links herum", 3, CameraModes.rotationOf(90))
        assertEquals(2, CameraModes.rotationOf(180))
        assertEquals(1, CameraModes.rotationOf(270))
        assertNull("unbekannt (flach)", CameraModes.rotationOf(-1))
    }
}
