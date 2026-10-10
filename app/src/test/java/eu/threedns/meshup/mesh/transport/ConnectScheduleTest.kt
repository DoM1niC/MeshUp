package eu.threedns.meshup.mesh.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Anwählen nach Fristen und ruhende Bluetooth-Suche. */
class ConnectScheduleTest {
    private val schedule = ConnectSchedule(baseBackoffMs = 5_000, maxBackoffMs = 120_000, yieldMs = 6_000)

    @Test
    fun backoffDoublesUpToTheLimit() {
        assertEquals(5_000L, schedule.backoff(0))
        assertEquals(10_000L, schedule.backoff(1))
        assertEquals(80_000L, schedule.backoff(4))
        assertEquals(120_000L, schedule.backoff(5))
        assertEquals(120_000L, schedule.backoff(50))
    }

    @Test
    fun newDeviceIsDueAtOnceUnlessTheOtherSideDialsFirst() {
        val now = 1_000_000L
        // Nie versucht: sofort fällig (wie bisher mit lastAttempt = 0).
        assertTrue(schedule.dueAt(lastAttempt = 0, failures = 0, firstSeen = now, initiateFirst = true) <= now)
        // Die größere Kurz-ID wartet ab dem Finden.
        assertEquals(now + 6_000, schedule.dueAt(lastAttempt = 0, failures = 0, firstSeen = now, initiateFirst = false))
        // Nach einem Fehlschlag: Wartezeit ab dem letzten Versuch.
        assertEquals(now + 10_000, schedule.dueAt(lastAttempt = now, failures = 1, firstSeen = now - 60_000, initiateFirst = true))
        // Anruf: kürzere Wartezeit.
        assertEquals(now + 6_000, schedule.dueAt(lastAttempt = now, failures = 5, firstSeen = 0, initiateFirst = true, backoff = 6_000))
    }

    @Test
    fun scanRunsInForegroundAndWhileSomethingIsUnlinked() {
        val pause = ScanPause(intervalMs = 120_000, lookMs = 15_000)
        assertTrue(pause.scan(0, lowPower = false, found = 2, allLinked = true))
        assertTrue(pause.scan(1_000, lowPower = true, found = 2, allLinked = false))
        // Noch nichts gefunden: weitersuchen.
        assertTrue(pause.scan(2_000, lowPower = true, found = 0, allLinked = true))
    }

    @Test
    fun scanRestsWhileAllFoundDevicesAreLinkedAndLooksNowAndThen() {
        val pause = ScanPause(intervalMs = 120_000, lookMs = 15_000)
        assertTrue(pause.scan(0, lowPower = true, found = 1, allLinked = false))
        // Alle verbunden: Suche ruht bis zum nächsten Nachsehen.
        assertFalse(pause.scan(10_000, lowPower = true, found = 1, allLinked = true))
        assertEquals(120_000L, pause.nextChange(10_000))
        assertFalse(pause.scan(119_000, lowPower = true, found = 1, allLinked = true))
        // Kurz nachsehen …
        assertTrue(pause.scan(120_000, lowPower = true, found = 1, allLinked = true))
        assertEquals(135_000L, pause.nextChange(120_000))
        assertTrue(pause.scan(130_000, lowPower = true, found = 1, allLinked = true))
        // … und wieder ruhen.
        assertFalse(pause.scan(135_000, lowPower = true, found = 1, allLinked = true))
        assertEquals(240_000L, pause.nextChange(135_000))
        // App geöffnet: sofort wieder suchen, danach eine volle Pause bis zum Nachsehen.
        assertTrue(pause.scan(150_000, lowPower = false, found = 1, allLinked = true))
        assertFalse(pause.scan(151_000, lowPower = true, found = 1, allLinked = true))
        assertEquals(270_000L, pause.nextChange(151_000))
    }
}
