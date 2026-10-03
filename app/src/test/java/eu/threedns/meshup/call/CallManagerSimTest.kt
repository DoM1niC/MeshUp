package eu.threedns.meshup.call

import eu.threedns.meshup.data.db.CallStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Läuft [block] mit einem simulierten Netz; am Ende darf keine Koroutine eines Geräts gescheitert sein. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun simCalls(block: suspend TestScope.(SimCallNetwork) -> Unit) = runTest {
    val sim = SimCallNetwork(StandardTestDispatcher(testScheduler))
    try {
        block(sim)
        runCurrent()
        assertTrue("Fehler in den Geräten: ${sim.errors}", sim.errors.isEmpty())
    } finally {
        sim.close()
    }
}

/** Zeit vorspulen und alles abarbeiten, was bis dahin fällig ist. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun TestScope.after(ms: Long) {
    advanceTimeBy(ms)
    runCurrent()
}

internal val ANNA = "a0".repeat(32)
internal val ANNA_B = "a1".repeat(32)
internal val BEN = "b0".repeat(32)
internal val BEN_B = "b1".repeat(32)
internal val CARL = "c0".repeat(32)
internal val DORA = "d0".repeat(32)

/**
 * Der CallManager mit der simulierten Engine, ein Gerät je Konto – so wie vor den Mehrgeräten. Was hier auf der Leitung
 * steht, muss genau das sein, was auch ältere Versionen schicken und verstehen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CallManagerSimTest {
    @Test
    fun oneToOneCallAsBefore() = simCalls { sim ->
        val carl = sim.phone("Carl", CARL)
        val ben = sim.phone("Ben", BEN)
        ben.dir.contact(CARL, "Carl")
        carl.dir.contact(BEN, "Ben")
        sim.link(carl, ben)
        runCurrent()

        assertNull(carl.calls.startCall(BEN))
        runCurrent()
        assertEquals(CallPhase.RINGING, carl.phase)
        assertEquals(CallPhase.INCOMING, ben.phase)
        assertEquals("Carl", ben.state!!.name)
        assertEquals(ben.state!!.callId, ben.platform.incoming)
        assertTrue(carl.platform.ringback)

        ben.calls.accept()
        runCurrent()
        assertEquals(CallPhase.CONNECTED, carl.phase)
        assertEquals(CallPhase.CONNECTED, ben.phase)
        assertFalse(carl.platform.ringback)
        assertEquals(setOf(BEN), carl.callPeers)

        after(10_000)
        ben.calls.hangUp()
        runCurrent()
        assertEquals(CallPhase.ENDED, carl.phase)
        assertEquals(listOf("OFFER"), sim.signals(carl, ben))
        assertEquals(listOf("RINGING", "ACCEPT", "END"), sim.signals(ben, carl))
        // Nur Signale, die ältere Versionen kennen – keine Mehrgeräte-Meldungen.
        assertTrue(sim.trace.none { "DEVICE_STATE" in it || "elsewhere" in it })
        assertEquals(CallStatus.COMPLETED, carl.dir.log.values.single().status)
        assertEquals(BEN, carl.dir.log.values.single().peerKey)
        assertEquals(CARL, ben.dir.log.values.single().peerKey)
        after(2_000)
        assertNull(carl.state)
        assertNull(ben.state)
    }

    @Test
    fun declineAndBusyAsBefore() = simCalls { sim ->
        val carl = sim.phone("Carl", CARL)
        val ben = sim.phone("Ben", BEN)
        val dora = sim.phone("Dora", DORA)
        sim.linkAll(carl, ben, dora)
        runCurrent()

        carl.calls.startCall(BEN)
        runCurrent()
        ben.calls.decline()
        runCurrent()
        assertEquals("call_end_declined", carl.state!!.endReason)
        assertEquals(CallStatus.DECLINED, ben.dir.log.values.single().status)
        assertTrue(ben.platform.missed.isEmpty())
        after(2_000)

        carl.calls.startCall(BEN)
        runCurrent()
        ben.calls.accept()
        runCurrent()
        assertNull(dora.calls.startCall(BEN))
        runCurrent()
        assertEquals("call_end_busy", dora.state!!.endReason)
        // Besetzt zählt beim Angerufenen als verpasst.
        assertEquals(listOf(DORA), ben.platform.missed)
        assertEquals(CallPhase.CONNECTED, ben.phase)
    }

    @Test
    fun missedWhenNobodyAnswersAndWakesBeforeRinging() = simCalls { sim ->
        val carl = sim.phone("Carl", CARL)
        val ben = sim.phone("Ben", BEN)
        ben.pushable = true
        runCurrent()

        // Nicht verbunden, aber weckbar: erst wecken, dann klingeln.
        assertNull(carl.calls.startCall(BEN))
        runCurrent()
        assertEquals(listOf(BEN), carl.woke)
        assertNull(ben.state)
        after(2_000)
        assertEquals(CallPhase.INCOMING, ben.phase)
        after(46_000)
        assertEquals("call_end_no_answer", carl.state?.endReason)
        assertEquals(CallStatus.MISSED, ben.dir.log.values.single().status)
        assertEquals(listOf(CARL), ben.platform.missed)

        // Weder verbunden noch weckbar: gleich eine Meldung.
        sim.unlink(carl, ben)
        ben.pushable = false
        after(2_000)
        assertEquals("call_error_no_direct_connection", carl.calls.startCall(BEN))
    }

    @Test
    fun groupCallAsBefore() = simCalls { sim ->
        val ben = sim.phone("Ben", BEN)
        val carl = sim.phone("Carl", CARL)
        val dora = sim.phone("Dora", DORA)
        listOf(ben, carl, dora).forEach { it.dir.group("g1", "Familie", listOf(BEN, CARL, DORA)) }
        sim.linkAll(ben, carl, dora)
        runCurrent()

        assertNull(ben.calls.startGroupCall("g1"))
        runCurrent()
        assertEquals(CallPhase.INCOMING, carl.phase)
        assertEquals(CallPhase.INCOMING, dora.phase)
        carl.calls.accept()
        runCurrent()
        assertEquals(CallPhase.CONNECTED, ben.phase)
        assertEquals(setOf(CARL), ben.state!!.participants.filter { it.state == PeerState.JOINED }.map { it.key }.toSet())
        dora.calls.accept()
        runCurrent()
        assertEquals(setOf(BEN, CARL), dora.state!!.participants.filter { it.state == PeerState.JOINED }.map { it.key }.toSet())
        assertEquals(setOf(BEN, DORA), carl.state!!.participants.filter { it.state == PeerState.JOINED }.map { it.key }.toSet())
        assertTrue(sim.trace.none { "DEVICE_STATE" in it })

        ben.calls.hangUp()
        carl.calls.hangUp()
        runCurrent()
        after(1_000)
        assertEquals(CallPhase.ENDED, dora.phase)
    }
}
