package eu.threedns.meshup.devices

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mehrgeräte Phase 5b: Wann der Vordergrunddienst läuft (DeviceSyncService) – er startet, sobald etwas zwischen den eigenen
 * Geräten beginnt (Koppeln, Nachladen, Lückenfüller), und endet, wenn nichts mehr übrig ist.
 */
class DeviceSyncWorkTest {
    private var starts = 0
    private val work = DeviceSyncWork { starts++ }

    @Test
    fun theServiceStartsWithTheFirstTaskAndStopsWithTheLast() {
        assertFalse(work.running)
        work.begin("link", DeviceSyncWork.Kind.LINKING)
        assertEquals(1, starts)
        assertTrue(work.running)
        // Weitere Aufgaben starten ihn nicht noch einmal.
        work.begin("gaps:x", DeviceSyncWork.Kind.GAPS)
        work.begin("link", DeviceSyncWork.Kind.LINKING)
        assertEquals(1, starts)
        work.end("link")
        assertTrue(work.running)
        work.end("gaps:x")
        // Nichts mehr übrig: Der Dienst beendet sich (er beobachtet tasks).
        assertFalse(work.running)
        assertTrue(work.tasks.value.isEmpty())
        assertNull(work.headline())
        // Beginnt wieder etwas, startet er wieder.
        work.begin("add", DeviceSyncWork.Kind.ADDING)
        assertEquals(2, starts)
        // Ende doppelt oder unbekannt: nichts passiert.
        work.end("add")
        work.end("add")
        work.end("unbekannt")
        assertFalse(work.running)
    }

    @Test
    fun progressBelongsToRunningTasksAndTheHeadlineNamesTheMostImportant() {
        work.begin("gaps:x", DeviceSyncWork.Kind.GAPS)
        work.begin("fetch", DeviceSyncWork.Kind.MEDIA)
        assertEquals(DeviceSyncWork.Kind.MEDIA, work.headline()?.kind)
        work.begin("link", DeviceSyncWork.Kind.LINKING)
        work.progress("link", 512, 1024)
        assertEquals(DeviceSyncWork.Task(DeviceSyncWork.Kind.LINKING, 512, 1024), work.headline())
        // Fortschritt einer schon beendeten Aufgabe holt sie nicht zurück.
        work.end("fetch")
        work.progress("fetch", 1, 2)
        assertFalse("fetch" in work.tasks.value)
        assertEquals(2, work.tasks.value.size)
    }
}
