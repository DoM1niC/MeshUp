package eu.threedns.meshup.call

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Im laufenden Gruppenanruf einladen: wer aufgelegt bzw. abgelehnt hat, erneut anrufen, und Mitglieder, die beim Start nicht
 * dabei waren – von jedem Teilnehmer aus, nicht nur vom Anrufer. Dazu: Wer selbst auflegt, sieht die Anrufansicht gleich
 * schließen; legt die Gegenseite auf, bleibt „Anruf beendet“ kurz stehen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupCallInviteTest {
    private fun joined(p: SimPhone) = p.state!!.participants.filter { it.state == PeerState.JOINED }.map { it.key }.toSet()

    @Test
    fun someoneWhoHungUpCanBeCalledAgainByAnotherParticipant() = simCalls { sim ->
        val ben = sim.phone("Ben", BEN)
        val carl = sim.phone("Carl", CARL)
        val dora = sim.phone("Dora", DORA)
        listOf(ben, carl, dora).forEach { it.dir.group("g1", "Familie", listOf(BEN, CARL, DORA)) }
        sim.linkAll(ben, carl, dora)
        runCurrent()
        assertNull(ben.calls.startGroupCall("g1"))
        runCurrent()
        carl.calls.accept()
        dora.calls.accept()
        runCurrent()
        assertEquals(setOf(BEN, CARL), joined(dora))

        dora.calls.hangUp()
        after(1_000)
        assertNull(dora.state)
        assertEquals(PeerState.LEFT, carl.state!!.participants.first { it.key == DORA }.state)

        // Carl hat den Anruf nicht gestartet – er ruft Dora trotzdem erneut an, und bei ihr klingelt es wieder.
        assertNull(carl.calls.inviteToGroupCall(listOf(DORA)))
        runCurrent()
        assertEquals(CallPhase.INCOMING, dora.phase)
        dora.calls.accept()
        runCurrent()
        assertEquals(setOf(BEN, CARL), joined(dora))
        assertEquals(setOf(CARL, DORA), joined(ben))
    }

    @Test
    fun aMemberLeftOutAtTheStartCanBeInvitedLater() = simCalls { sim ->
        val ben = sim.phone("Ben", BEN)
        val carl = sim.phone("Carl", CARL)
        val dora = sim.phone("Dora", DORA)
        listOf(ben, carl, dora).forEach { it.dir.group("g1", "Familie", listOf(BEN, CARL, DORA)) }
        sim.linkAll(ben, carl, dora)
        runCurrent()
        assertNull(ben.calls.startGroupCall("g1", members = listOf(CARL)))
        runCurrent()
        assertNull(dora.state)
        carl.calls.accept()
        runCurrent()

        assertNull(ben.calls.inviteToGroupCall(listOf(DORA)))
        runCurrent()
        assertEquals(CallPhase.INCOMING, dora.phase)
        dora.calls.accept()
        runCurrent()
        assertEquals(setOf(BEN, CARL), joined(dora))
        // Wer schon drin ist bzw. angerufen wird, wird nicht noch einmal eingeladen.
        assertNull(ben.calls.inviteToGroupCall(listOf(CARL, DORA)))
        runCurrent()
        assertEquals(CallPhase.CONNECTED, carl.phase)
        assertEquals(CallPhase.CONNECTED, dora.phase)
    }

    @Test
    fun someoneWhoDeclinedRingsAgainWhenCalledAgain() = simCalls { sim ->
        val ben = sim.phone("Ben", BEN)
        val carl = sim.phone("Carl", CARL)
        val dora = sim.phone("Dora", DORA)
        listOf(ben, carl, dora).forEach { it.dir.group("g1", "Familie", listOf(BEN, CARL, DORA)) }
        sim.linkAll(ben, carl, dora)
        runCurrent()
        assertNull(ben.calls.startGroupCall("g1"))
        runCurrent()
        carl.calls.accept()
        dora.calls.decline()
        after(2_000)
        assertNull(dora.state)
        assertEquals(PeerState.DECLINED, ben.state!!.participants.first { it.key == DORA }.state)

        assertNull(ben.calls.inviteToGroupCall(listOf(DORA)))
        runCurrent()
        assertEquals(CallPhase.INCOMING, dora.phase)
        assertEquals(PeerState.RINGING, ben.state!!.participants.first { it.key == DORA }.state)
    }

    @Test
    fun hangingUpYourselfClosesRightAwayTheOtherSideSeesTheReason() = simCalls { sim ->
        val ben = sim.phone("Ben", BEN)
        val carl = sim.phone("Carl", CARL)
        sim.linkAll(ben, carl)
        runCurrent()
        assertNull(ben.calls.startCall(CARL))
        runCurrent()
        carl.calls.accept()
        runCurrent()
        assertEquals(CallPhase.CONNECTED, ben.phase)

        ben.calls.hangUp()
        runCurrent()
        assertEquals(CallPhase.ENDED, carl.phase)
        after(300)
        // Ben hat aufgelegt: seine Ansicht ist zu; bei Carl steht noch, warum der Anruf endete.
        assertNull(ben.state)
        assertNotNull(carl.state)
        after(1_500)
        assertNull(carl.state)
    }
}
