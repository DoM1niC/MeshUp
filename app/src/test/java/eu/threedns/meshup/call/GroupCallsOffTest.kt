package eu.threedns.meshup.call

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Gruppenanrufe aus (Format 3 des Gruppenstands, ConversationEntity.callsOff – in Ankündigungsgruppen standardmäßig): niemand
 * startet einen, neue klingeln nicht (etwa von einer älteren Version), ein laufender Anruf, in dem man ist, bleibt.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupCallsOffTest {
    private fun SimPhone.callsOff(groupId: String, off: Boolean = true) {
        dir.conversations[groupId] = dir.conversations.getValue(groupId).copy(callsOff = off)
    }

    @Test
    fun nobodyStartsAGroupCallWhenCallsAreOff() = simCalls { sim ->
        val ben = sim.phone("Ben", BEN)
        val carl = sim.phone("Carl", CARL)
        listOf(ben, carl).forEach { it.dir.group("g1", "Ankündigungen", listOf(BEN, CARL)) }
        ben.callsOff("g1")
        sim.linkAll(ben, carl)
        runCurrent()
        assertEquals("group_calls_off_hint", ben.calls.startGroupCall("g1"))
        runCurrent()
        assertNull(ben.state)
        assertNull(carl.state)
    }

    @Test
    fun aNewGroupCallDoesNotRingWhereCallsAreOff() = simCalls { sim ->
        // Ben hat (wie eine ältere Version) Anrufe noch an; bei Carl sind sie aus, bei Dora an.
        val ben = sim.phone("Ben", BEN)
        val carl = sim.phone("Carl", CARL)
        val dora = sim.phone("Dora", DORA)
        listOf(ben, carl, dora).forEach { it.dir.group("g1", "Familie", listOf(BEN, CARL, DORA)) }
        carl.callsOff("g1")
        sim.linkAll(ben, carl, dora)
        runCurrent()
        assertNull(ben.calls.startGroupCall("g1"))
        runCurrent()
        assertEquals(CallPhase.INCOMING, dora.phase)
        // Bei Carl: kein Klingeln, kein verpasster Anruf, kein „Gruppenanruf läuft“.
        assertNull(carl.state)
        assertNull(carl.platform.incoming)
        assertNull(carl.calls.ongoingGroupCalls.value["g1"])
        after(120_000)
        assertTrue(carl.platform.missed.isEmpty())
        assertTrue(carl.dir.log.values.none { it.groupId == "g1" })
    }

    @Test
    fun aCallYouAreInContinuesWhenCallsAreSwitchedOff() = simCalls { sim ->
        val ben = sim.phone("Ben", BEN)
        val carl = sim.phone("Carl", CARL)
        val dora = sim.phone("Dora", DORA)
        listOf(ben, carl, dora).forEach { it.dir.group("g1", "Familie", listOf(BEN, CARL, DORA)) }
        sim.linkAll(ben, carl, dora)
        runCurrent()
        assertNull(ben.calls.startGroupCall("g1", members = listOf(CARL)))
        runCurrent()
        carl.calls.accept()
        runCurrent()
        assertEquals(CallPhase.CONNECTED, carl.phase)
        // Ein Admin schaltet Gruppenanrufe aus – der laufende Anruf bleibt, auch wer schon drin ist, hört die anderen weiter.
        listOf(ben, carl, dora).forEach { it.callsOff("g1") }
        after(5_000)
        assertEquals(CallPhase.CONNECTED, ben.phase)
        assertEquals(CallPhase.CONNECTED, carl.phase)
        assertEquals(PeerState.JOINED, ben.state!!.participants.first { it.key == CARL }.state)
        // Nachträglich einladen klingelt bei Dora nicht mehr (Gruppenanrufe aus).
        ben.calls.inviteToGroupCall(listOf(DORA))
        runCurrent()
        assertNull(dora.state)
    }
}
