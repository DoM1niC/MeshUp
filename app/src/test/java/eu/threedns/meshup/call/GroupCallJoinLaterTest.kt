package eu.threedns.meshup.call

import eu.threedns.meshup.data.db.CallEntity
import eu.threedns.meshup.data.db.CallStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Gruppenanruf klingelt, niemand von Anna nimmt ab („Verpasster Gruppenanruf“), der Anruf läuft aber weiter – und Anna tritt
 * über „Gruppenanruf läuft · Beitreten“ doch noch bei: hier, am Computer oder auf ihrem anderen Gerät. Dann ist er nirgends
 * mehr verpasst: Benachrichtigung weg, Anrufliste und Chat zeigen ihn als geführt, nach dem Ende mit Dauer. Umgekehrt macht
 * erneutes, unbeantwortetes Klingeln einen Anruf, in dem Anna schon war, nicht zum verpassten.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupCallJoinLaterTest {
    private fun groupOf(vararg phones: SimPhone) {
        val members = phones.map { it.account }.distinct()
        phones.forEach { it.dir.group("g1", "Familie", members) }
    }

    private fun contacts(vararg phones: SimPhone) {
        val names = mapOf(ANNA to "Anna", BEN to "Ben", CARL to "Carl")
        for (p in phones) names.filterKeys { it != p.account }.forEach { (key, name) -> p.dir.contact(key, name) }
    }

    /** Ben ruft die Gruppe an, Carl nimmt an, bei Anna klingelt es aus – der Anruf läuft weiter. */
    private suspend fun TestScope.missedButOngoing(ben: SimPhone, carl: SimPhone, vararg anna: SimPhone): String {
        assertNull(ben.calls.startGroupCall("g1"))
        runCurrent()
        anna.forEach { assertEquals(CallPhase.INCOMING, it.phase) }
        val callId = ben.state!!.callId
        carl.calls.accept()
        runCurrent()
        after(48_000)
        for (p in anna) {
            assertEquals(listOf("g1"), p.platform.missed)
            assertEquals(CallStatus.MISSED, p.dir.log.getValue(callId).status)
        }
        // Lebenszeichen des laufenden Anrufs: „Gruppenanruf läuft · Beitreten“.
        after(31_000)
        anna.forEach { assertNotNull(it.calls.ongoingGroupCalls.value["g1"]) }
        assertEquals(CallPhase.CONNECTED, ben.phase)
        return callId
    }

    @Test
    fun joiningLaterOnTheSameDeviceIsNoLongerMissed() = simCalls { sim ->
        val anna = sim.phone("Anna", ANNA)
        val ben = sim.phone("Ben", BEN)
        val carl = sim.phone("Carl", CARL)
        contacts(anna, ben, carl)
        groupOf(anna, ben, carl)
        sim.linkAll(anna, ben, carl)
        runCurrent()
        val callId = missedButOngoing(ben, carl, anna)
        val rang = anna.dir.log.getValue(callId).startedAt

        assertNull(anna.calls.joinGroupCall("g1"))
        runCurrent()
        assertEquals(CallPhase.CONNECTED, anna.phase)
        // Gleich beim Beitreten: Benachrichtigung weg, in Anrufliste und Chat nicht mehr verpasst.
        assertTrue("g1" in anna.platform.missedCancelled)
        assertEquals(CallStatus.COMPLETED, anna.dir.log.getValue(callId).status)

        after(20_000)
        anna.calls.hangUp()
        runCurrent()
        val call = anna.dir.log.getValue(callId)
        assertEquals(CallStatus.COMPLETED, call.status)
        assertTrue(call.durationSec >= 20)
        // Der Eintrag bleibt, wo er stand (Beginn des Klingelns), mit Ben als Anrufer.
        assertEquals(rang, call.startedAt)
        assertEquals(BEN, call.peerKey)
        assertEquals(listOf("g1"), anna.platform.missed)
    }

    @Test
    fun joiningLaterFromTheComputerIsNoLongerMissed() = simCalls { sim ->
        val anna = sim.phone("Anna", ANNA)
        val ben = sim.phone("Ben", BEN)
        val carl = sim.phone("Carl", CARL)
        contacts(anna, ben, carl)
        groupOf(anna, ben, carl)
        sim.linkAll(anna, ben, carl)
        runCurrent()
        val callId = missedButOngoing(ben, carl, anna)

        // „Beitreten“ am Computer: Das Handy führt den Anruf, Ton und Bild laufen am Computer.
        val computer = FakeMediaDevice("Annas Computer")
        assertNull(anna.calls.joinGroupCall("g1", device = computer))
        runCurrent()
        assertTrue("g1" in anna.platform.missedCancelled)
        assertEquals(CallStatus.COMPLETED, anna.dir.log.getValue(callId).status)
        after(15_000)
        anna.calls.hangUp()
        runCurrent()
        assertTrue(anna.dir.log.getValue(callId).durationSec >= 15)
    }

    @Test
    fun joiningLaterOnTheOtherOwnDeviceClearsTheMissedCallHere() = simCalls { sim ->
        val a = sim.phone("Anna A", ANNA)
        val b = sim.phone("Anna B", ANNA_B, account = ANNA)
        sim.list(ANNA, ANNA, ANNA_B)
        val ben = sim.phone("Ben", BEN)
        val carl = sim.phone("Carl", CARL)
        contacts(a, b, ben, carl)
        groupOf(a, b, ben, carl)
        // Abgleich der Anrufliste wie OwnSync.mirrorCall: B meldet den Anruf nach dem Ende an A.
        b.dir.onShare = { call -> OwnCalls.merge(a.dir.log[call.id], call)?.let { a.dir.log[call.id] = it } }
        sim.linkAll(a, b, ben, carl)
        runCurrent()
        val callId = missedButOngoing(ben, carl, a, b)
        val rangOnA = a.dir.log.getValue(callId).startedAt

        assertNull(b.calls.joinGroupCall("g1"))
        runCurrent()
        assertEquals(CallPhase.CONNECTED, b.phase)
        // A erfährt, dass Anna drin ist: Benachrichtigung weg, gleich nicht mehr verpasst – und kein „Beitreten“ mehr.
        assertTrue("g1" in a.platform.missedCancelled)
        assertEquals(CallStatus.COMPLETED, a.dir.log.getValue(callId).status)
        assertNull(a.calls.ongoingGroupCalls.value["g1"])

        after(20_000)
        b.calls.hangUp()
        runCurrent()
        val onB = b.dir.log.getValue(callId)
        assertEquals(CallStatus.COMPLETED, onB.status)
        assertTrue(onB.durationSec >= 20)
        // Vom Abgleich: A hat den Anruf mit Dauer, Anrufer und Beginn bleiben die eigenen.
        val onA = a.dir.log.getValue(callId)
        assertEquals(CallStatus.COMPLETED, onA.status)
        assertEquals(onB.durationSec, onA.durationSec)
        assertEquals(BEN, onA.peerKey)
        assertEquals(rangOnA, onA.startedAt)
        assertEquals(listOf("g1"), a.platform.missed)
    }

    @Test
    fun ringingAgainAfterLeavingIsNotAMissedCall() = simCalls { sim ->
        val anna = sim.phone("Anna", ANNA)
        val ben = sim.phone("Ben", BEN)
        val carl = sim.phone("Carl", CARL)
        contacts(anna, ben, carl)
        groupOf(anna, ben, carl)
        sim.linkAll(anna, ben, carl)
        runCurrent()
        assertNull(ben.calls.startGroupCall("g1"))
        runCurrent()
        val callId = ben.state!!.callId
        anna.calls.accept()
        carl.calls.accept()
        runCurrent()
        after(10_000)
        anna.calls.hangUp()
        runCurrent()
        assertTrue(anna.dir.log.getValue(callId).durationSec >= 10)

        // Carl holt Anna zurück, sie nimmt nicht ab: Der Anruf bleibt geführt, ohne „Verpasster Gruppenanruf“.
        after(5_000)
        assertNull(carl.calls.inviteToGroupCall(listOf(ANNA)))
        runCurrent()
        assertEquals(CallPhase.INCOMING, anna.phase)
        after(48_000)
        assertFalse(anna.phase == CallPhase.INCOMING)
        val call = anna.dir.log.getValue(callId)
        assertEquals(CallStatus.COMPLETED, call.status)
        assertTrue(call.durationSec >= 10)
        assertTrue(anna.platform.missed.isEmpty())
    }

    @Test
    fun theCallListNeverGetsWorse() {
        val missed = CallEntity("3f1c2a9e-1111-4000-8000-000000000002", BEN, outgoing = false, startedAt = 1_000, durationSec = 0, status = CallStatus.MISSED, groupId = "g1")
        // Später beigetreten: Das Gerät führt sich selbst als Gegenüber und den Beitritt als Beginn.
        val joined = missed.copy(peerKey = ANNA, startedAt = 5_000, durationSec = 70, status = CallStatus.COMPLETED)
        val logged = OwnCalls.logged(missed, joined)
        assertEquals(missed.copy(status = CallStatus.COMPLETED, durationSec = 70), logged)
        assertTrue(OwnCalls.noLongerMissed(missed, logged))
        // Erneut verpasst: bleibt geführt.
        assertEquals(logged, OwnCalls.logged(logged, missed.copy(startedAt = 9_000)))
        assertFalse(OwnCalls.noLongerMissed(logged, logged))
        // Abgleich vom anderen Gerät (Anrufer dort: ich) – derselbe Gruppenanruf.
        assertEquals(logged, OwnCalls.merge(missed, joined))
        // Einzelanrufe: anderes Gegenüber unter derselben ID ersetzt wie bisher, gleiches nie schlechter.
        val direct = CallEntity("3f1c2a9e-1111-4000-8000-000000000003", BEN, outgoing = false, startedAt = 1_000, durationSec = 30, status = CallStatus.COMPLETED)
        assertEquals(direct, OwnCalls.logged(direct, direct.copy(status = CallStatus.MISSED, durationSec = 0)))
        val other = direct.copy(peerKey = CARL, status = CallStatus.MISSED)
        assertEquals(other, OwnCalls.logged(direct, other))
        assertEquals(direct, OwnCalls.logged(null, direct))
        // Ausgehend nie „verpasst“ zu melden.
        assertFalse(OwnCalls.noLongerMissed(missed.copy(outgoing = true), logged))
        assertFalse(OwnCalls.noLongerMissed(null, logged))
    }

    /** Nur ein verpasster eingehender Anruf steht ungelesen am Chat – nicht mehr, sobald er doch geführt wurde. */
    @Test
    fun onlyAMissedIncomingCallIsUnread() {
        val missed = CallEntity("3f1c2a9e-1111-4000-8000-000000000009", BEN, outgoing = false, startedAt = 1_000, durationSec = 0, status = CallStatus.MISSED)
        assertTrue(OwnCalls.unread(missed))
        assertTrue(OwnCalls.unread(missed.copy(video = true)))
        assertTrue(OwnCalls.unread(missed.copy(groupId = "g1")))
        // „Keine Antwort“ beim eigenen Anruf, abgelehnt, geführt, fehlgeschlagen: gelesen.
        assertFalse(OwnCalls.unread(missed.copy(outgoing = true)))
        assertFalse(OwnCalls.unread(missed.copy(status = CallStatus.DECLINED)))
        assertFalse(OwnCalls.unread(missed.copy(status = CallStatus.COMPLETED, durationSec = 40)))
        assertFalse(OwnCalls.unread(missed.copy(status = CallStatus.FAILED)))
        // Später beigetreten bzw. auf einem anderen eigenen Gerät angenommen: der Eintrag gilt danach als gelesen.
        assertFalse(OwnCalls.unread(OwnCalls.logged(missed, missed.copy(status = CallStatus.COMPLETED, durationSec = 70))))
    }
}
