package eu.threedns.meshup.desktop

import eu.threedns.meshup.desktop.LinkPresence.Inputs
import eu.threedns.meshup.desktop.LinkPresence.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verknüpfter Computer: was Benachrichtigung und „Verknüpfte Geräte“ sagen, wann er den Vordergrunddienst
 * braucht – verbunden, kurz weg, lange weg, mit und ohne Push, nach einem Netzwechsel.
 */
class LinkPresenceTest {
    private val now = 1_800_000_000_000L
    private val push = "https://mesh-node1.3xd.eu/fcm/abc:DEF"
    private val minute = 60_000L

    /** Zuletzt vor einer Minute gehört; der Computer kennt die aktuelle Push-Adresse. */
    private val laptop = LinkedDesktop("ab", "Linux · dom1nic.3dns.intern", listOf("10.0.0.2:47475"), pairedAt = 1, lastSeen = now - minute, wake = push)

    private fun snap(i: Inputs, at: Long = now) = LinkPresence.snapshot(i, at)

    // ---------------------------------------------------------------- Anzeige

    @Test
    fun connectingFirstThenUnreachable() {
        assertEquals(State.CONNECTED, LinkPresence.state(connected = true, tryingSince = null, now = now))
        assertEquals(State.IDLE, LinkPresence.state(false, null, now))
        assertEquals(State.CONNECTING, LinkPresence.state(false, now, now))
        assertEquals(State.CONNECTING, LinkPresence.state(false, now - LinkPresence.CONNECTING_MS + 1, now))
        assertEquals(State.UNREACHABLE, LinkPresence.state(false, now - LinkPresence.CONNECTING_MS, now))
    }

    @Test
    fun connectedComputerIsShownAsConnected() {
        val s = snap(Inputs(listOf(laptop), connected = setOf("ab"), pushAddress = push))
        assertEquals(LinkPresence.Notice(State.CONNECTED, "Linux · dom1nic.3dns.intern", now - minute), s.notice)
        assertEquals(State.CONNECTED, s.statuses.getValue("ab").state)
        assertTrue(s.keepAwake)
        assertNull("verbunden: keine Frist", s.nextChange)
    }

    @Test
    fun shortlyAfterTheLossItSaysConnectingThenUnreachableWithTheLastTime() {
        // Ohne Push: Der Dienst bleibt – erst „Verbindet mit …“, nach 90 s „nicht erreichbar · zuletzt …“.
        val lost = now - 30_000
        val i = Inputs(listOf(laptop.copy(lastSeen = lost - 5_000)), trying = mapOf("ab" to lost))
        val early = snap(i)
        assertEquals(LinkPresence.Notice(State.CONNECTING, laptop.name, lost - 5_000), early.notice)
        assertEquals("Benachrichtigung neu, wenn die Frist abläuft", lost + LinkPresence.CONNECTING_MS, early.nextChange)
        val later = snap(i, lost + LinkPresence.CONNECTING_MS)
        assertEquals(LinkPresence.Notice(State.UNREACHABLE, laptop.name, lost - 5_000), later.notice)
        assertEquals(LinkPresence.Status(State.UNREACHABLE, lost - 5_000), later.statuses["ab"])
        assertTrue("ohne Push: Dienst bleibt", later.keepAwake)
        assertNull("ohne Push ändert sich nichts mehr von selbst", later.nextChange)
    }

    @Test
    fun hoursLaterWithoutPushTheNotificationIsHonest() {
        // Bildschirmfoto des Nutzers: zuletzt 14:52, jetzt 18:53, anderes WLAN, ohne Push.
        val lastSeen = now - (4 * 60 + 1) * minute
        val i = Inputs(listOf(laptop.copy(lastSeen = lastSeen, wake = null)), trying = mapOf("ab" to now - 3 * 60 * minute))
        val s = snap(i)
        assertEquals(LinkPresence.Notice(State.UNREACHABLE, laptop.name, lastSeen), s.notice)
        assertTrue(s.keepAwake)
    }

    @Test
    fun beforeTheFirstAttemptItAlsoSaysConnecting() {
        val s = snap(Inputs(listOf(laptop)))
        assertEquals(State.IDLE, s.statuses.getValue("ab").state)
        assertEquals(State.CONNECTING, s.notice?.state)
    }

    @Test
    fun networkChangeStartsAnotherConnectingPhase() {
        // Lange nicht erreichbar; nach dem Netzwechsel setzt die Brücke „seit“ neu → wieder „Verbindet mit …“.
        val stale = Inputs(listOf(laptop.copy(wake = null)), trying = mapOf("ab" to now - 30 * minute))
        assertEquals(State.UNREACHABLE, snap(stale).notice?.state)
        assertEquals(State.CONNECTING, snap(stale.copy(trying = mapOf("ab" to now))).notice?.state)
    }

    @Test
    fun heardWinsOverAnOlderStoredLastSeen() {
        // Beim Trennen ist „zuletzt gehört“ schon bekannt, gespeichert wird es einen Augenblick später.
        val s = snap(Inputs(listOf(laptop.copy(lastSeen = now - 60 * minute)), heard = mapOf("ab" to now - 2 * minute), trying = mapOf("ab" to now - 2 * minute)))
        assertEquals(now - 2 * minute, s.statuses.getValue("ab").lastSeen)
        assertEquals(now - 2 * minute, s.notice?.lastSeen)
        assertEquals("ein älteres „gehört“ setzt nichts zurück", now - 60 * minute, LinkPresence.lastSeen(laptop.copy(lastSeen = now - 60 * minute), mapOf("ab" to now - 90 * minute)))
    }

    @Test
    fun connectedComputerWinsInTheNotification() {
        val desk = laptop.copy(key = "cd", name = "Büro")
        val s = snap(Inputs(listOf(laptop.copy(wake = null), desk), connected = setOf("cd"), trying = mapOf("ab" to now - 10 * minute)))
        assertEquals(LinkPresence.Notice(State.CONNECTED, "Büro", now - minute), s.notice)
        assertEquals(State.UNREACHABLE, s.statuses.getValue("ab").state)
    }

    @Test
    fun customNameIsShown() {
        val s = snap(Inputs(listOf(laptop.copy(customName = "Mein Laptop")), connected = setOf("ab")))
        assertEquals("Mein Laptop", s.notice?.name)
    }

    // ---------------------------------------------------------------- Dienst wegen Computer ja/nein

    @Test
    fun withPushTheComputerReasonEndsAfterTheAwayPeriod() {
        val lost = now - 3 * minute
        val i = Inputs(listOf(laptop.copy(lastSeen = lost)), trying = mapOf("ab" to lost), pushAddress = push)
        val s = snap(i)
        assertTrue("kurz weg: Dienst hält noch (Netzwechsel, Laptop kurz zu)", s.keepAwake)
        assertEquals(State.UNREACHABLE, s.notice?.state)
        assertEquals("dann endet der Grund", lost + LinkKeepAwake.AWAY_MS, s.nextChange)
        val gone = snap(i, lost + LinkKeepAwake.AWAY_MS)
        assertFalse("lange weg: App schläft, der Computer weckt per Push", gone.keepAwake)
        assertNull("Dienst läuft aus anderen Gründen: nichts zum Computer", gone.notice)
        assertEquals("„Verknüpfte Geräte“ zeigt es trotzdem", State.UNREACHABLE, gone.statuses.getValue("ab").state)
        assertNull(gone.nextChange)
    }

    @Test
    fun withPushAfterHoursAwayNothingKeepsTheServiceAndTheComputerWakesUsLater() {
        val i = Inputs(listOf(laptop.copy(lastSeen = now - 4 * 60 * minute)), pushAddress = push)
        assertFalse(snap(i).keepAwake)
        assertNull(snap(i).notice)
        // Der Computer weckt, die App verbindet sofort – verbunden hält der Dienst wieder.
        assertTrue(snap(i.copy(connected = setOf("ab"))).keepAwake)
    }

    @Test
    fun withoutAnAddressTheComputerKnowsTheServiceStays() {
        val lost = now - 4 * 60 * minute
        assertTrue("ohne Push", snap(Inputs(listOf(laptop.copy(lastSeen = lost)), pushAddress = null)).keepAwake)
        assertTrue(
            "Push an, aber mit anderer Adresse verbunden (Adresse neu, älterer Computer): er könnte nicht wecken",
            snap(Inputs(listOf(laptop.copy(lastSeen = lost, wake = "https://push.example.org/alt")), pushAddress = push)).keepAwake,
        )
        assertTrue("noch nie mit Push verbunden", snap(Inputs(listOf(laptop.copy(lastSeen = lost, wake = null)), pushAddress = push)).keepAwake)
        assertFalse(LinkKeepAwake.canWake(laptop, null))
        assertFalse(LinkKeepAwake.canWake(laptop.copy(wake = null), push))
        assertTrue(LinkKeepAwake.canWake(laptop, push))
    }

    @Test
    fun switchedOffOnlyWhileConnectedAndShortlyAfter() {
        val off = Inputs(listOf(laptop.copy(lastSeen = now - minute)), keepConnected = false)
        assertTrue("eben getrennt", snap(off).keepAwake)
        assertEquals(now - minute + LinkKeepAwake.GRACE_MS, snap(off).nextChange)
        assertFalse("lange getrennt", snap(off, now - minute + LinkKeepAwake.GRACE_MS).keepAwake)
        assertFalse("ohne Push genauso", snap(off.copy(devices = listOf(laptop.copy(lastSeen = now - 10 * minute, wake = null)))).keepAwake)
        assertTrue("verbunden immer", snap(off.copy(devices = listOf(laptop.copy(lastSeen = now - 60 * minute)), connected = setOf("ab"))).keepAwake)
        assertFalse("noch nie gesehen", snap(off.copy(devices = listOf(laptop.copy(lastSeen = 0)))).keepAwake)
    }

    @Test
    fun rejectingComputersDoNotKeepAServiceRunning() {
        val other = laptop.copy(rejection = DesktopProtocol.REJECT_UNKNOWN_PHONE, rejectedAt = 5, wake = null)
        assertFalse(snap(Inputs(listOf(other))).keepAwake)
        assertNull(snap(Inputs(listOf(other))).notice)
        val s = snap(Inputs(listOf(other, laptop.copy(key = "cd", name = "Büro", wake = null))))
        assertTrue("ein zweiter, der uns nimmt, reicht", s.keepAwake)
        assertEquals("Büro", s.notice?.name)
    }

    @Test
    fun nothingLinkedNothingToDo() {
        assertEquals(LinkPresence.Snapshot.EMPTY, snap(Inputs()))
    }

    @Test
    fun withPushUnknownLastSeenDoesNotKeepTheServiceButWithoutPushItDoes() {
        assertFalse(snap(Inputs(listOf(laptop.copy(lastSeen = 0)), pushAddress = push)).keepAwake)
        assertTrue(snap(Inputs(listOf(laptop.copy(lastSeen = 0, wake = null)))).keepAwake)
    }

    @Test
    fun clockSetBackDoesNotEndTheReasonEarly() {
        // Zuletzt gehört „in der Zukunft“ (Uhr zurückgestellt): gilt als eben gehört.
        assertTrue(snap(Inputs(listOf(laptop.copy(lastSeen = now + 5 * minute)), pushAddress = push)).keepAwake)
    }
}
