package eu.threedns.meshup.call

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Anmeldung der Anrufe bei Android (Telecom): wann angemeldet, aktiv und abgemeldet wird, und was geschieht, wenn Android den
 * Anruf hält (anderes Gespräch angenommen), fortsetzt, auflegt oder annimmt – samt HOLD/UNHOLD an die Gegenseite.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SystemCallTest {
    private fun contacts(vararg phones: SimPhone) {
        val names = mapOf(ANNA to "Anna", BEN to "Ben", CARL to "Carl")
        for (p in phones) names.filterKeys { it != p.account }.forEach { (key, name) -> p.dir.contact(key, name) }
    }

    /** Carl ruft Ben an, Ben nimmt an (Ton bei Ben auf [bensComputer], falls angegeben). */
    private fun TestScope.connected(sim: SimCallNetwork, bensComputer: CallMediaDevice? = null): Pair<SimPhone, SimPhone> {
        val carl = sim.phone("Carl", CARL)
        val ben = sim.phone("Ben", BEN)
        contacts(carl, ben)
        sim.link(carl, ben)
        runCurrent()
        assertNull(carl.calls.startCall(BEN))
        runCurrent()
        ben.calls.accept(bensComputer)
        runCurrent()
        assertEquals(CallPhase.CONNECTED, carl.phase)
        assertEquals(CallPhase.CONNECTED, ben.phase)
        return carl to ben
    }

    @Test
    fun registeredActiveAndEnded() = simCalls { sim ->
        val (carl, ben) = connected(sim)
        assertEquals(listOf("start Ben out", "active"), carl.platform.system)
        assertEquals(listOf("start Carl in", "active"), ben.platform.system)
        ben.calls.hangUp()
        runCurrent()
        assertEquals("end", carl.platform.system.last())
        assertEquals("end", ben.platform.system.last())
    }

    @Test
    fun unansweredIncomingEndsAsMissed() = simCalls { sim ->
        val carl = sim.phone("Carl", CARL)
        val ben = sim.phone("Ben", BEN)
        contacts(carl, ben)
        sim.link(carl, ben)
        runCurrent()
        assertNull(carl.calls.startCall(BEN, video = true))
        runCurrent()
        assertEquals(listOf("start Carl in video"), ben.platform.system)
        carl.calls.hangUp()
        runCurrent()
        assertEquals(listOf("start Carl in video", "end missed"), ben.platform.system)
        assertEquals(listOf("start Ben out video", "end"), carl.platform.system)
    }

    @Test
    fun androidHoldsAndResumes() = simCalls { sim ->
        val pc = FakeMediaDevice("PC")
        val (carl, ben) = connected(sim, bensComputer = pc)
        val audio = ByteArray(2 + Adpcm.HEADER + 80)

        // Ben nimmt ein Telefonat an, Android hält den MeshUp-Anruf: Carl ist in der Warteschleife.
        ben.platform.systemHold(true)
        runCurrent()
        assertTrue(ben.state!!.held)
        assertTrue(carl.state!!.remoteHeld)
        assertEquals("HOLD", sim.signals(ben, carl).last())
        // Kein Ton in beide Richtungen, solange gehalten.
        val before = sim.audio.size
        ben.calls.deviceAudio(pc, audio.copyOf())
        assertEquals(before, sim.audio.size)
        sim.sendAudio(carl, BEN, audio.copyOf())
        assertTrue(pc.audioFrom.isEmpty())
        assertEquals("call_ui_held", CallUiText.status(ben.state!!, 0, NameTexts))
        assertEquals("call_ui_held_remote", CallUiText.status(carl.state!!, 0, NameTexts))

        // „Fortsetzen“, aber das Telefonat lässt sich nicht halten: bleibt gehalten, mit Hinweis.
        ben.platform.resumeAllowed = false
        ben.calls.resume()
        runCurrent()
        assertTrue(ben.state!!.held)
        assertEquals("call_ui_resume_failed", ben.platform.toasts.last())

        // Jetzt geht es: wieder Ton, Carl erfährt es.
        ben.platform.resumeAllowed = true
        ben.calls.resume()
        runCurrent()
        assertFalse(ben.state!!.held)
        assertFalse(carl.state!!.remoteHeld)
        assertEquals("UNHOLD", sim.signals(ben, carl).last())
        ben.calls.deviceAudio(pc, audio.copyOf())
        assertEquals(before + 2, sim.audio.size)
        sim.sendAudio(carl, BEN, audio.copyOf())
        assertEquals(listOf(CARL), pc.audioFrom)

        // Android setzt selbst fort (das Telefonat ist vorbei): ebenso.
        ben.platform.systemHold(true)
        runCurrent()
        ben.platform.systemHold(false)
        runCurrent()
        assertFalse(ben.state!!.held)
        assertFalse(carl.state!!.remoteHeld)
        assertEquals(listOf("HOLD", "UNHOLD"), sim.signals(ben, carl).takeLast(2))
    }

    @Test
    fun holdSurvivesANewConnection() = simCalls { sim ->
        val (carl, ben) = connected(sim)
        ben.platform.systemHold(true)
        runCurrent()
        assertTrue(carl.state!!.remoteHeld)

        // Neue Verbindung: RESUME setzt zurück, gleich danach kommt HOLD wieder.
        sim.unlink(carl, ben)
        runCurrent()
        sim.link(carl, ben)
        runCurrent()
        assertTrue(carl.state!!.remoteHeld)

        // Fortgesetzt, während die Verbindung weg war: Das UNHOLD ging verloren, das RESUME danach klärt es.
        sim.unlink(carl, ben)
        runCurrent()
        ben.platform.systemHold(false)
        runCurrent()
        assertTrue(carl.state!!.remoteHeld)
        sim.link(carl, ben)
        runCurrent()
        assertFalse(carl.state!!.remoteHeld)
        assertEquals(CallPhase.CONNECTED, carl.phase)
    }

    @Test
    fun androidHangsUpAndAnswers() = simCalls { sim ->
        val (carl, ben) = connected(sim)
        // „Beenden und annehmen“ beim Anklopfen: Android legt den MeshUp-Anruf auf.
        ben.platform.systemEvents!!.onSystemDisconnect(ben.platform.systemCallId!!)
        runCurrent()
        assertEquals(CallPhase.ENDED, carl.phase)
        assertEquals("END", sim.signals(ben, carl).last())
        after(5_000)
        assertNull(ben.state)

        // Angenommen über das Headset; abgelehnt über die Uhr.
        assertNull(carl.calls.startCall(BEN))
        runCurrent()
        ben.platform.systemEvents!!.onSystemAnswer(ben.platform.systemCallId!!)
        runCurrent()
        assertEquals(CallPhase.CONNECTED, carl.phase)
        carl.calls.hangUp()
        runCurrent()
        after(5_000)
        assertNull(carl.calls.startCall(BEN))
        runCurrent()
        ben.platform.systemEvents!!.onSystemDisconnect(ben.platform.systemCallId!!)
        runCurrent()
        assertEquals("REJECT", sim.signals(ben, carl).last())
        assertEquals(CallPhase.ENDED, carl.phase)
    }

    @Test
    fun androidMutesAndUnmutes() = simCalls { sim ->
        val (_, ben) = connected(sim)
        // Stummgeschaltet im Auto bzw. an der Uhr – und wieder an.
        ben.platform.systemMute(true)
        assertTrue(ben.state!!.muted)
        ben.platform.systemMute(false)
        assertFalse(ben.state!!.muted)
        // In MeshUp stummgeschaltet: bleibt es, bis Android etwas anderes meldet.
        ben.calls.setMuted(true)
        ben.platform.systemMute(true)
        assertTrue(ben.state!!.muted)
    }

    @Test
    fun staleEventsOfAnEarlierCallAreIgnored() = simCalls { sim ->
        val (carl, ben) = connected(sim)
        val old = ben.platform.systemCallId!!
        ben.calls.hangUp()
        runCurrent()
        after(5_000)
        assertNull(carl.calls.startCall(BEN))
        runCurrent()
        ben.calls.accept()
        runCurrent()
        ben.platform.systemEvents!!.onSystemHold(old, true)
        ben.platform.systemEvents!!.onSystemMute(old, true)
        ben.platform.systemEvents!!.onSystemDisconnect(old)
        runCurrent()
        assertFalse(ben.state!!.held)
        assertFalse(ben.state!!.muted)
        assertEquals(CallPhase.CONNECTED, ben.phase)
    }

    @Test
    fun groupParticipantsSeeWhoIsHolding() = simCalls { sim ->
        val anna = sim.phone("Anna", ANNA)
        val ben = sim.phone("Ben", BEN)
        val carl = sim.phone("Carl", CARL)
        contacts(anna, ben, carl)
        listOf(anna, ben, carl).forEach { it.dir.group("g1", "Familie", listOf(ANNA, BEN, CARL)) }
        sim.linkAll(anna, ben, carl)
        runCurrent()
        assertNull(ben.calls.startGroupCall("g1"))
        runCurrent()
        assertEquals(listOf("start Familie in"), anna.platform.system)
        anna.calls.accept()
        carl.calls.accept()
        runCurrent()
        assertEquals("active", anna.platform.system.last())

        fun heldAt(p: SimPhone) = p.state!!.participants.filter { it.held }.map { it.key }
        anna.platform.systemHold(true)
        runCurrent()
        assertEquals(listOf(ANNA), heldAt(ben))
        assertEquals(listOf(ANNA), heldAt(carl))

        // Wer dann neu dazukommt bzw. die Verbindung neu aufbaut, erfährt es auch.
        sim.unlink(anna, carl)
        runCurrent()
        sim.link(anna, carl)
        runCurrent()
        assertEquals(listOf(ANNA), heldAt(carl))

        anna.platform.systemHold(false)
        runCurrent()
        assertTrue(heldAt(ben).isEmpty())
        assertTrue(heldAt(carl).isEmpty())
    }
}

