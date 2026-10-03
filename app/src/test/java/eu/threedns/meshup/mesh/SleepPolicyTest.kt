package eu.threedns.meshup.mesh

import eu.threedns.meshup.mesh.SleepPolicy.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Schlafen oder Vordergrunddienst – alle Fälle samt Hysterese. */
class SleepPolicyTest {
    private val now = 10_000_000L

    /** Push-Modus im Hintergrund, Internet und Node seit einer Minute stabil: Ausgangslage zum Schlafen. */
    private val idle = SleepPolicy.State(
        foreground = false,
        runInBackground = true,
        pushMode = true,
        now = now,
        awakeUntil = 0,
        online = true,
        nodeNeeded = true,
        nodeConnected = true,
        reachableSince = now - 60_000,
    )

    private fun reason(s: SleepPolicy.State) = SleepPolicy.reason(s)

    @Test
    fun sleepsWhenNothingRunsAndPushCanReachUs() {
        assertEquals(Reason.NONE, reason(idle))
    }

    @Test
    fun foregroundAlwaysRuns() {
        assertEquals(Reason.FOREGROUND, reason(idle.copy(foreground = true)))
        assertEquals(Reason.FOREGROUND, reason(idle.copy(foreground = true, online = false)))
    }

    @Test
    fun withoutPushTheServiceRunsPermanently() {
        assertEquals(Reason.ALWAYS_ON, reason(idle.copy(pushMode = false)))
        assertEquals(Reason.ALWAYS_ON, reason(idle.copy(pushMode = false, online = false)))
    }

    @Test
    fun withoutBackgroundTheNetworkDoesNotMatter() {
        val noBackground = idle.copy(pushMode = false, runInBackground = false)
        assertEquals(Reason.NONE, reason(noBackground))
        assertEquals("offline trotzdem schlafen – der Nutzer will keinen Hintergrund", Reason.NONE, reason(noBackground.copy(online = false, reachableSince = null)))
        assertEquals("verknüpfter Computer hält wach", Reason.DESKTOP, reason(noBackground.copy(desktop = true)))
        assertEquals(Reason.CALL, reason(noBackground.copy(call = true)))
    }

    @Test
    fun graceAfterClosingOrWakeUp() {
        assertEquals(Reason.GRACE, reason(idle.copy(awakeUntil = now + 1)))
        assertEquals(Reason.NONE, reason(idle.copy(awakeUntil = now)))
    }

    @Test
    fun runningThingsKeepTheServiceAlive() {
        assertEquals(Reason.CALL, reason(idle.copy(call = true)))
        assertEquals(Reason.RADIO, reason(idle.copy(radio = true)))
        assertEquals(Reason.SOS, reason(idle.copy(sos = true)))
        assertEquals(Reason.LIVE_LOCATION, reason(idle.copy(liveLocation = true)))
        assertEquals(Reason.TRANSFER, reason(idle.copy(transfers = true)))
        assertEquals(Reason.WOKEN_CONTACTS, reason(idle.copy(wokenContacts = true)))
        assertEquals(Reason.DESKTOP, reason(idle.copy(desktop = true)))
    }

    @Test
    fun offlineKeepsTheServiceRunning() {
        val offline = idle.copy(online = false, reachableSince = null)
        assertEquals(Reason.OFFLINE, reason(offline))
        assertTrue(SleepPolicy.unreachable(reason(offline)))
        // Ohne Internet weckt auch ntfy nicht – es gilt für jeden Push-Modus, nicht nur für FCM.
        assertEquals(Reason.OFFLINE, reason(offline.copy(nodeConnected = false)))
    }

    @Test
    fun meshNodeUnreachableKeepsTheServiceRunning() {
        val noNode = idle.copy(nodeConnected = false, reachableSince = null)
        assertEquals(Reason.NODE_UNREACHABLE, reason(noNode))
        assertTrue(SleepPolicy.unreachable(reason(noNode)))
        // Mesh-Nodes abgeschaltet: Es gibt keinen, der fehlen könnte.
        assertEquals(Reason.NONE, reason(noNode.copy(nodeNeeded = false, reachableSince = now - SleepPolicy.STABLE_MS)))
    }

    @Test
    fun sleepsOnlyAfterStableConnection() {
        val back = idle.copy(reachableSince = now - SleepPolicy.STABLE_MS + 1)
        assertEquals(Reason.SETTLING, reason(back))
        assertFalse(SleepPolicy.unreachable(Reason.SETTLING))
        assertEquals(Reason.NONE, reason(back.copy(now = now + 1)))
        assertEquals(Reason.SETTLING, reason(idle.copy(reachableSince = null)))
    }

    @Test
    fun hysteresisRestartsOnEveryInterruption() {
        val r = SleepPolicy.Reachability()
        r.update(true, 1_000)
        r.update(true, 20_000)
        assertEquals("bleibt beim ersten Zeitpunkt", 1_000L, r.since)
        r.update(false, 30_000) // Netzwechsel, Funkloch
        assertNull(r.since)
        r.update(true, 31_000)
        assertEquals(31_000L, r.since)
        val state = idle.copy(now = 31_000 + 30_000, reachableSince = r.since)
        assertEquals("30 s nach der Rückkehr noch nicht", Reason.SETTLING, reason(state))
        assertEquals(Reason.NONE, reason(state.copy(now = 31_000 + SleepPolicy.STABLE_MS)))
    }

    @Test
    fun flappingNetworkNeverSleeps() {
        val r = SleepPolicy.Reachability()
        var t = 0L
        repeat(10) {
            r.update(true, t)
            t += 20_000
            assertEquals(Reason.SETTLING, reason(idle.copy(now = t, reachableSince = r.since)))
            r.update(false, t)
            t += 1_000
        }
    }

    @Test
    fun wakesWhileAsleepWhenInternetIsGone() {
        assertTrue(SleepPolicy.wakeForOffline(asleep = true, foreground = false, pushMode = true, online = false))
        assertFalse("online: weiter schlafen", SleepPolicy.wakeForOffline(asleep = true, foreground = false, pushMode = true, online = true))
        assertFalse("läuft schon", SleepPolicy.wakeForOffline(asleep = false, foreground = false, pushMode = true, online = false))
        assertFalse("App offen", SleepPolicy.wakeForOffline(asleep = true, foreground = true, pushMode = true, online = false))
        assertFalse("ohne Push kein Schlaf", SleepPolicy.wakeForOffline(asleep = true, foreground = false, pushMode = false, online = false))
    }
}
