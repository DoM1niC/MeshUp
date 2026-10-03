package eu.threedns.meshup.call

import eu.threedns.meshup.data.db.CallStatus
import eu.threedns.meshup.mesh.protocol.Hello
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mehrgeräte Phase 6 mit der simulierten Engine: Anna hat ein Hauptgerät (A, D0 = Konto) und ein Zweitgerät (B); Carl,
 * Ben und Dora sind Gegenüber. Auf allen läuft der echte CallManager.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MultiDeviceCallTest {
    /** Fähigkeiten einer Version mit Mehrgeräten, aber noch ohne Mehrgeräte-Anrufe (Phase 3). */
    private val phase3 = Hello.FEATURE_DEVICE_LISTS or Hello.FEATURE_MULTI_DEVICE or Hello.FEATURE_DEVICE_SYNC

    private class Anna(val a: SimPhone, val b: SimPhone)

    private fun SimCallNetwork.anna(bFeatures: Int = Hello.FEATURES): Anna {
        val a = phone("Anna A", ANNA)
        val b = phone("Anna B", ANNA_B, account = ANNA, features = bFeatures)
        list(ANNA, ANNA, ANNA_B)
        return Anna(a, b)
    }

    private fun contacts(vararg phones: SimPhone) {
        val names = mapOf(ANNA to "Anna", BEN to "Ben", CARL to "Carl", DORA to "Dora")
        for (p in phones) names.filterKeys { it != p.account }.forEach { (key, name) -> p.dir.contact(key, name) }
    }

    private val audio = ByteArray(16)

    // ---------------------------------------------------------------- 1:1 eingehend

    @Test
    fun ringsOnEveryDeviceAndTheFirstAcceptWins() = simCalls { sim ->
        val anna = sim.anna()
        val carl = sim.phone("Carl", CARL)
        contacts(anna.a, anna.b, carl)
        sim.linkAll(anna.a, anna.b, carl)
        runCurrent()

        val carlsComputer = FakeMediaDevice("Carls Computer")
        assertNull(carl.calls.startCall(ANNA, device = carlsComputer))
        runCurrent()
        // Es klingelt auf beiden Geräten, beide zeigen Carl.
        assertEquals(CallPhase.INCOMING, anna.a.phase)
        assertEquals(CallPhase.INCOMING, anna.b.phase)
        assertEquals("Carl", anna.b.state!!.name)
        assertEquals(CARL, anna.b.state!!.peerKey)
        assertNotNull(anna.a.platform.incoming)
        assertNotNull(anna.b.platform.incoming)
        assertEquals(CallPhase.RINGING, carl.phase)
        assertEquals(setOf(ANNA, ANNA_B), carl.callPeers)

        // B nimmt an – am Computer (Computer-Annehmen mit mehreren eigenen Handys).
        val annasComputer = FakeMediaDevice("Annas Computer")
        anna.b.calls.accept(annasComputer)
        runCurrent()
        assertEquals(CallPhase.CONNECTED, anna.b.phase)
        assertEquals(CallPhase.CONNECTED, carl.phase)
        assertEquals(ANNA, carl.state!!.peerKey)
        assertEquals(setOf(ANNA_B), carl.callPeers)
        // A verstummt sofort – ohne „verpasst“.
        assertEquals(CallPhase.ENDED, anna.a.phase)
        assertEquals("call_end_answered_elsewhere", anna.a.state!!.endReason)
        assertNull(anna.a.platform.incoming)
        assertTrue(anna.a.platform.missed.isEmpty())
        assertEquals(listOf("OFFER", "END elsewhere"), sim.signals(carl, anna.a))
        assertEquals(CallStatus.COMPLETED, anna.a.dir.log.values.single().status)

        // Ton nur zwischen Carl und B; beim Computer kommt er unter dem Konto an.
        carl.calls.deviceAudio(carlsComputer, audio.copyOf())
        anna.b.calls.deviceAudio(annasComputer, audio.copyOf())
        assertEquals(listOf(CARL to ANNA_B, ANNA_B to CARL), sim.audio)
        assertEquals(listOf(CARL), annasComputer.audioFrom)
        assertEquals(listOf(ANNA), carlsComputer.audioFrom)

        after(30_000)
        carl.calls.hangUp()
        runCurrent()
        assertEquals(CallPhase.ENDED, anna.b.phase)
        val call = anna.b.dir.log.values.single()
        assertEquals(CallStatus.COMPLETED, call.status)
        assertEquals(CARL, call.peerKey)
        assertTrue(call.durationSec >= 30)
        // B meldet den Anruf mit Dauer an die anderen eigenen Geräte; A ersetzt damit „auf anderem Gerät angenommen“.
        assertEquals(call, anna.b.dir.shared.single())
        assertEquals(call.copy(startedAt = anna.a.dir.log.values.single().startedAt), OwnCalls.merge(anna.a.dir.log.values.single(), call))
    }

    @Test
    fun bothAcceptAtOnceTheCallerPicksTheFirst() = simCalls { sim ->
        val anna = sim.anna()
        val carl = sim.phone("Carl", CARL)
        contacts(anna.a, anna.b, carl)
        sim.linkAll(anna.a, anna.b, carl)
        runCurrent()
        carl.calls.startCall(ANNA)
        runCurrent()

        // Beide nehmen an, bevor irgendein Signal angekommen ist.
        anna.a.calls.accept()
        anna.b.calls.accept()
        runCurrent()
        assertEquals(CallPhase.CONNECTED, carl.phase)
        assertEquals(setOf(ANNA), carl.callPeers)
        assertEquals(CallPhase.CONNECTED, anna.a.phase)
        assertEquals(CallPhase.ENDED, anna.b.phase)
        assertEquals("call_end_answered_elsewhere", anna.b.state!!.endReason)
        // B hört es zweimal: gleich beim Annehmen von A und noch einmal auf sein eigenes ACCEPT hin.
        assertEquals(listOf("OFFER", "END elsewhere"), sim.signals(carl, anna.b).distinct())
        assertTrue(anna.b.platform.missed.isEmpty())
    }

    @Test
    fun declineOnOneDeviceEndsTheCallEverywhere() = simCalls { sim ->
        val anna = sim.anna()
        val carl = sim.phone("Carl", CARL)
        contacts(anna.a, anna.b, carl)
        sim.linkAll(anna.a, anna.b, carl)
        runCurrent()
        carl.calls.startCall(ANNA)
        runCurrent()

        anna.a.calls.decline()
        runCurrent()
        assertEquals("call_end_declined", carl.state!!.endReason)
        assertEquals(CallPhase.ENDED, anna.b.phase)
        assertEquals("call_end_declined_elsewhere", anna.b.state!!.endReason)
        assertNull(anna.b.platform.incoming)
        assertTrue(anna.b.platform.missed.isEmpty())
        assertEquals(CallStatus.DECLINED, anna.b.dir.log.values.single().status)
        assertEquals(listOf("OFFER", "END declined-elsewhere"), sim.signals(carl, anna.b))
    }

    @Test
    fun declineReachesTheOtherDeviceAlsoWithoutTheCaller() = simCalls { sim ->
        // Carl erreicht B, die Verbindung bricht aber, bevor das END kommt: A sagt es B direkt.
        val anna = sim.anna()
        val carl = sim.phone("Carl", CARL)
        contacts(anna.a, anna.b, carl)
        sim.linkAll(anna.a, anna.b, carl)
        runCurrent()
        carl.calls.startCall(ANNA)
        runCurrent()
        sim.unlink(carl, anna.b)
        runCurrent()

        anna.a.calls.decline()
        runCurrent()
        assertEquals("call_end_declined_elsewhere", anna.b.state!!.endReason)
        assertEquals(listOf("DEVICE_STATE declined"), sim.signals(anna.a, anna.b))
    }

    @Test
    fun theWholeAccountIsBusyWhileOneDeviceIsOnACall() = simCalls { sim ->
        val anna = sim.anna()
        val carl = sim.phone("Carl", CARL)
        val ben = sim.phone("Ben", BEN)
        contacts(anna.a, anna.b, carl, ben)
        sim.linkAll(anna.a, anna.b, carl, ben)
        runCurrent()

        ben.calls.startCall(ANNA)
        runCurrent()
        anna.a.calls.accept()
        runCurrent()
        assertEquals(CallPhase.CONNECTED, ben.phase)
        assertEquals(listOf("DEVICE_STATE busy"), sim.signals(anna.a, anna.b))
        after(2_000)
        assertNull(anna.b.state)

        // Carl ruft an: B ist frei, aber A telefoniert – besetzt, B klingelt nicht.
        assertNull(carl.calls.startCall(ANNA))
        runCurrent()
        assertEquals("call_end_busy", carl.state!!.endReason)
        assertNull(anna.b.state)
        assertNull(anna.b.platform.incoming)
        assertEquals(listOf("REJECT busy"), sim.signals(anna.b, carl))
        assertEquals(CallPhase.CONNECTED, anna.a.phase)
        // Der Anruf zählt auf beiden Geräten als verpasst.
        assertEquals(listOf(CARL), anna.b.platform.missed)
        assertEquals(listOf(CARL), anna.a.platform.missed)

        // Selbst anrufen geht auf B auch nicht, solange A telefoniert.
        after(2_000)
        assertEquals("call_error_other_device", anna.b.calls.startCall(DORA))

        // A legt auf: Das Konto ist wieder frei.
        anna.a.calls.hangUp()
        runCurrent()
        assertEquals("DEVICE_STATE idle", sim.signals(anna.a, anna.b).last())
        after(2_000)
        assertNull(carl.calls.startCall(ANNA))
        runCurrent()
        assertEquals(CallPhase.INCOMING, anna.b.phase)
    }

    @Test
    fun aBusyDeviceTheOthersDontKnowAboutMakesTheCallerEndEverywhere() = simCalls { sim ->
        // A und B sind nicht verbunden (B weiß nichts von A's Anruf): A sagt Carl „besetzt“, Carl lässt B verstummen.
        val anna = sim.anna()
        val carl = sim.phone("Carl", CARL)
        val ben = sim.phone("Ben", BEN)
        contacts(anna.a, anna.b, carl, ben)
        sim.link(anna.a, ben)
        sim.link(anna.a, carl)
        sim.link(anna.b, carl)
        runCurrent()
        ben.calls.startCall(ANNA)
        runCurrent()
        anna.a.calls.accept()
        runCurrent()

        carl.calls.startCall(ANNA)
        runCurrent()
        assertEquals("call_end_busy", carl.state!!.endReason)
        assertEquals(listOf("OFFER", "END busy"), sim.signals(carl, anna.b))
        assertEquals(CallPhase.ENDED, anna.b.phase)
        assertEquals("call_end_busy_elsewhere", anna.b.state!!.endReason)
    }

    @Test
    fun aSleepingDeviceIsWokenAndRingsToo() = simCalls { sim ->
        val anna = sim.anna()
        val carl = sim.phone("Carl", CARL)
        contacts(anna.a, anna.b, carl)
        anna.b.pushable = true
        sim.link(anna.a, carl)
        runCurrent()

        assertNull(carl.calls.startCall(ANNA))
        runCurrent()
        assertEquals(CallPhase.INCOMING, anna.a.phase)
        assertEquals(listOf(ANNA_B), carl.woke)
        assertNull(anna.b.state)
        // Geweckt und verbunden: Jetzt klingelt es auch dort.
        after(2_000)
        assertEquals(CallPhase.INCOMING, anna.b.phase)
        assertEquals(setOf(ANNA, ANNA_B), carl.callPeers)

        anna.a.calls.accept()
        runCurrent()
        assertEquals("call_end_answered_elsewhere", anna.b.state!!.endReason)
    }

    @Test
    fun onlyTheSleepingSecondaryIsReachableAtFirst() = simCalls { sim ->
        // Nur B ist weckbar (A schläft ohne Push): Der Anruf beginnt erst, wenn B verbunden ist.
        val anna = sim.anna()
        val carl = sim.phone("Carl", CARL)
        contacts(anna.a, anna.b, carl)
        carl.knownFeatures[ANNA] = Hello.FEATURES
        anna.b.pushable = true
        runCurrent()
        assertNull(carl.calls.startCall(ANNA))
        runCurrent()
        assertEquals(CallPhase.CALLING, carl.phase)
        after(2_000)
        assertEquals(CallPhase.INCOMING, anna.b.phase)
        anna.b.calls.accept()
        runCurrent()
        assertEquals(CallPhase.CONNECTED, carl.phase)
    }

    @Test
    fun hangingUpBeforeAnyoneAnswersIsMissedOnAllDevices() = simCalls { sim ->
        val anna = sim.anna()
        val carl = sim.phone("Carl", CARL)
        contacts(anna.a, anna.b, carl)
        sim.linkAll(anna.a, anna.b, carl)
        runCurrent()
        carl.calls.startCall(ANNA)
        runCurrent()
        carl.calls.hangUp()
        runCurrent()
        for (p in listOf(anna.a, anna.b)) {
            assertEquals(CallPhase.ENDED, p.phase)
            assertEquals(listOf(CARL), p.platform.missed)
            assertEquals(CallStatus.MISSED, p.dir.log.values.single().status)
        }
        assertEquals(CallStatus.MISSED, carl.dir.log.values.single().status)
    }

    @Test
    fun oneDeviceDroppingOutKeepsTheOthersRinging() = simCalls { sim ->
        val anna = sim.anna()
        val carl = sim.phone("Carl", CARL)
        contacts(anna.a, anna.b, carl)
        sim.linkAll(anna.a, anna.b, carl)
        runCurrent()
        carl.calls.startCall(ANNA)
        runCurrent()
        // B verliert die Verbindung zu Carl: A klingelt weiter, der Anruf bleibt.
        sim.unlink(carl, anna.b)
        after(46_000)
        assertEquals("call_end_no_answer", carl.state!!.endReason)
        assertEquals(listOf("OFFER", "END"), sim.signals(carl, anna.a))
    }

    // ---------------------------------------------------------------- 1:1 ausgehend

    @Test
    fun theDialingDeviceLeadsAndTheOthersLearnForTheCallList() = simCalls { sim ->
        val anna = sim.anna()
        val carl = sim.phone("Carl", CARL)
        contacts(anna.a, anna.b, carl)
        anna.b.dir.onShare = { call -> OwnCalls.merge(anna.a.dir.log[call.id], call)?.let { anna.a.dir.log[call.id] = it } }
        sim.linkAll(anna.a, anna.b, carl)
        runCurrent()

        assertNull(anna.b.calls.startCall(CARL))
        runCurrent()
        // Carl sieht Anna, nicht ein unbekanntes Gerät.
        assertEquals(CallPhase.INCOMING, carl.phase)
        assertEquals(ANNA, carl.state!!.peerKey)
        assertEquals("Anna", carl.state!!.name)
        // A weiß: Das Konto telefoniert.
        assertEquals(listOf("DEVICE_STATE busy"), sim.signals(anna.b, anna.a))
        assertEquals("call_error_other_device", anna.a.calls.startCall(BEN))

        carl.calls.accept()
        runCurrent()
        assertEquals(CallPhase.CONNECTED, anna.b.phase)
        after(20_000)
        carl.calls.hangUp()
        runCurrent()

        val onA = anna.a.dir.log.values.single()
        assertTrue(onA.outgoing)
        assertEquals(CARL, onA.peerKey)
        assertEquals(CallStatus.COMPLETED, onA.status)
        assertTrue(onA.durationSec >= 20)
        assertEquals(ANNA, carl.dir.log.values.single().peerKey)
        // Rückruf von A an Carl: klingelt bei Carl wie gewohnt.
        after(2_000)
        assertNull(anna.a.calls.startCall(onA.peerKey))
        runCurrent()
        assertEquals(CallPhase.INCOMING, carl.phase)
        assertEquals(ANNA, carl.state!!.peerKey)
    }

    @Test
    fun callingAMultiDeviceAccountBackRingsAllItsDevices() = simCalls { sim ->
        // Carl hat zwei Geräte, Anna auch: Jeder Anruf geht an alle Geräte des anderen Kontos.
        val anna = sim.anna()
        val carl = sim.phone("Carl", CARL)
        val carlB = sim.phone("Carl B", "c1".repeat(32), account = CARL)
        sim.list(CARL, CARL, "c1".repeat(32))
        contacts(anna.a, anna.b, carl, carlB)
        sim.linkAll(anna.a, anna.b, carl, carlB)
        runCurrent()
        assertNull(anna.b.calls.startCall(CARL))
        runCurrent()
        assertEquals(CallPhase.INCOMING, carl.phase)
        assertEquals(CallPhase.INCOMING, carlB.phase)
        assertEquals(ANNA, carlB.state!!.peerKey)
        carlB.calls.accept()
        runCurrent()
        assertEquals(CallPhase.CONNECTED, anna.b.phase)
        assertEquals("call_end_answered_elsewhere", carl.state!!.endReason)
        assertEquals(setOf("c1".repeat(32)), anna.b.callPeers)
    }

    // ---------------------------------------------------------------- Gruppenanrufe

    private fun groupOf(sim: SimCallNetwork, vararg phones: SimPhone) {
        val members = phones.map { it.account }.distinct()
        phones.forEach { it.dir.group("g1", "Familie", members) }
    }

    @Test
    fun groupCallOneDevicePerAccount() = simCalls { sim ->
        val anna = sim.anna()
        val ben = sim.phone("Ben", BEN)
        val carl = sim.phone("Carl", CARL)
        contacts(anna.a, anna.b, ben, carl)
        groupOf(sim, ben, anna.a, anna.b, carl)
        sim.linkAll(ben, anna.a, anna.b, carl)
        runCurrent()

        val bensComputer = FakeMediaDevice("Bens Computer")
        assertNull(ben.calls.startGroupCall("g1", device = bensComputer, video = true))
        runCurrent()
        assertEquals(CallPhase.INCOMING, anna.a.phase)
        assertEquals(CallPhase.INCOMING, anna.b.phase)
        assertEquals(CallPhase.INCOMING, carl.phase)
        assertTrue(anna.b.state!!.video)

        anna.b.calls.accept()
        runCurrent()
        // A verstummt: Für Anna ist B im Anruf.
        assertEquals(CallPhase.ENDED, anna.a.phase)
        assertEquals("call_end_joined_elsewhere", anna.a.state!!.endReason)
        assertTrue(anna.a.platform.missed.isEmpty())
        carl.calls.accept()
        runCurrent()

        // Teilnehmer sind Konten – Anna einmal, egal über welches Gerät.
        fun joined(p: SimPhone) = p.state!!.participants.filter { it.state == PeerState.JOINED }.map { it.key }.toSet()
        assertEquals(setOf(ANNA, CARL), joined(ben))
        assertEquals(setOf(ANNA, BEN), joined(carl))
        assertEquals(setOf(BEN, CARL), joined(anna.b))
        assertEquals(3, ben.state!!.participants.size + 1)
        // Ton geht an B, nicht an A.
        ben.calls.deviceAudio(bensComputer, audio.copyOf())
        assertEquals(setOf(BEN to ANNA_B, BEN to CARL), sim.audio.toSet())
        assertEquals(setOf(ANNA_B, CARL), ben.callPeers)

        // B legt auf: Anna ist draußen, Ben und Carl telefonieren weiter.
        anna.b.calls.hangUp()
        runCurrent()
        assertEquals(PeerState.LEFT, ben.state!!.participants.first { it.key == ANNA }.state)
        assertEquals(CallPhase.CONNECTED, carl.phase)
    }

    @Test
    fun groupCallTwoOwnDevicesJoiningAtOnceOneLeaves() = simCalls { sim ->
        val anna = sim.anna()
        val ben = sim.phone("Ben", BEN)
        contacts(anna.a, anna.b, ben)
        groupOf(sim, ben, anna.a, anna.b)
        sim.linkAll(ben, anna.a, anna.b)
        runCurrent()
        ben.calls.startGroupCall("g1")
        runCurrent()

        anna.a.calls.accept()
        anna.b.calls.accept()
        runCurrent()
        // Das Gerät mit dem größeren Schlüssel geht (B), A bleibt.
        assertEquals(CallPhase.CONNECTED, anna.a.phase)
        assertEquals(CallPhase.ENDED, anna.b.phase)
        assertEquals("call_end_joined_elsewhere", anna.b.state!!.endReason)
        assertEquals(PeerState.JOINED, ben.state!!.participants.single { it.key == ANNA }.state)
        assertEquals(setOf(ANNA), ben.callPeers)
        after(5_000)
        assertEquals(CallPhase.CONNECTED, ben.phase)
    }

    @Test
    fun groupDeclineOnOneDeviceSilencesTheOthers() = simCalls { sim ->
        val anna = sim.anna()
        val ben = sim.phone("Ben", BEN)
        val carl = sim.phone("Carl", CARL)
        contacts(anna.a, anna.b, ben, carl)
        groupOf(sim, ben, anna.a, anna.b, carl)
        sim.linkAll(ben, anna.a, anna.b, carl)
        runCurrent()
        ben.calls.startGroupCall("g1")
        runCurrent()
        anna.b.calls.decline()
        runCurrent()
        assertEquals(CallPhase.ENDED, anna.a.phase)
        assertEquals("call_end_declined_elsewhere", anna.a.state!!.endReason)
        assertEquals(PeerState.DECLINED, ben.state!!.participants.single { it.key == ANNA }.state)
        assertEquals(CallPhase.INCOMING, carl.phase)
    }

    @Test
    fun noJoinBannerWhileAnOwnDeviceIsInTheGroupCall() = simCalls { sim ->
        val anna = sim.anna()
        val ben = sim.phone("Ben", BEN)
        val carl = sim.phone("Carl", CARL)
        contacts(anna.a, anna.b, ben, carl)
        groupOf(sim, ben, anna.a, anna.b, carl)
        sim.linkAll(ben, anna.a, anna.b, carl)
        runCurrent()
        ben.calls.startGroupCall("g1", members = listOf(ANNA))
        runCurrent()
        anna.b.calls.accept()
        runCurrent()
        after(31_000)
        // Carl sieht den laufenden Anruf, Annas Hauptgerät nicht (sie ist schon drin) – und beitreten geht dort nicht.
        assertNotNull(carl.calls.ongoingGroupCalls.value["g1"])
        assertNull(anna.a.calls.ongoingGroupCalls.value["g1"])
        assertEquals("call_error_other_device", anna.a.calls.startGroupCall("g1"))
    }

    // ---------------------------------------------------------------- Ältere Gegenüber

    @Test
    fun aSecondaryCannotCallAnOlderPeerButThePrimaryCan() = simCalls { sim ->
        val anna = sim.anna()
        val carl = sim.phone("Carl", CARL, features = phase3)
        contacts(anna.a, anna.b, carl)
        sim.linkAll(anna.a, anna.b, carl)
        runCurrent()
        // Für Carl wäre B ein Unbekannter: klarer Hinweis, nichts auf der Leitung.
        assertEquals("call_error_older_peer", anna.b.calls.startCall(CARL))
        assertTrue(sim.signals(anna.b, carl).isEmpty())
        assertNull(anna.b.state)
        // Vom Hauptgerät geht es wie immer.
        assertNull(anna.a.calls.startCall(CARL))
        runCurrent()
        assertEquals(CallPhase.INCOMING, carl.phase)
    }

    @Test
    fun aSecondaryAlsoNeedsToKnowThePeerBeforeCalling() = simCalls { sim ->
        // Fähigkeiten unbekannt (Carl nicht verbunden, nichts gespeichert): lieber der Hinweis als ein Anruf als Unbekannter.
        val anna = sim.anna()
        val carl = sim.phone("Carl", CARL)
        carl.pushable = true
        contacts(anna.a, anna.b, carl)
        runCurrent()
        assertEquals("call_error_older_peer", anna.b.calls.startCall(CARL))
        // Gespeichert (vom letzten Hello): Wecken und anrufen.
        anna.b.knownFeatures[CARL] = Hello.FEATURES
        assertNull(anna.b.calls.startCall(CARL))
        runCurrent()
        assertEquals(listOf(CARL), anna.b.woke)
    }

    @Test
    fun olderSecondaryDevicesOfTheCalleeDontRing() = simCalls { sim ->
        val anna = sim.anna(bFeatures = phase3)
        val carl = sim.phone("Carl", CARL)
        contacts(anna.a, anna.b, carl)
        sim.linkAll(anna.a, anna.b, carl)
        runCurrent()
        carl.calls.startCall(ANNA)
        runCurrent()
        assertEquals(CallPhase.INCOMING, anna.a.phase)
        assertNull(anna.b.state)
        assertTrue(sim.signals(carl, anna.b).isEmpty())
    }

    @Test
    fun anOlderCallerReachesOnlyThePrimaryAndGetsBusyForTheAccount() = simCalls { sim ->
        // Carl kennt keine Gerätelisten (Version vor den Mehrgeräten): Er ruft das Konto, also A.
        val anna = sim.anna()
        val carl = sim.phone("Carl", CARL, features = 0).apply { knowsLists = false }
        val ben = sim.phone("Ben", BEN)
        contacts(anna.a, anna.b, carl, ben)
        sim.linkAll(anna.a, anna.b, carl, ben)
        runCurrent()

        carl.calls.startCall(ANNA)
        runCurrent()
        assertEquals(CallPhase.INCOMING, anna.a.phase)
        assertNull(anna.b.state)
        anna.a.calls.accept()
        runCurrent()
        assertEquals(CallPhase.CONNECTED, carl.phase)
        assertEquals(listOf("RINGING", "ACCEPT"), sim.signals(anna.a, carl))
        carl.calls.hangUp()
        runCurrent()
        after(2_000)

        // B telefoniert mit Ben – Carl (älter) ruft das Konto: A sagt „besetzt“, obwohl es selbst frei ist.
        anna.b.calls.startCall(BEN)
        runCurrent()
        ben.calls.accept()
        runCurrent()
        assertNull(carl.calls.startCall(ANNA))
        runCurrent()
        assertEquals("call_end_busy", carl.state!!.endReason)
        assertNull(anna.a.platform.incoming)
        assertEquals(listOf("REJECT busy"), sim.signals(anna.a, carl).takeLast(1))
    }

    @Test
    fun groupCallsWithAnOlderMemberStayOnThePrimaries() = simCalls { sim ->
        val anna = sim.anna()
        val ben = sim.phone("Ben", BEN)
        val dora = sim.phone("Dora", DORA, features = phase3)
        contacts(anna.a, anna.b, ben, dora)
        groupOf(sim, ben, anna.a, anna.b, dora)
        sim.linkAll(ben, anna.a, anna.b, dora)
        runCurrent()

        // Ben lädt ein: Dora ist älter, also nur Hauptgeräte – wie bisher.
        ben.calls.startGroupCall("g1")
        runCurrent()
        assertEquals(CallPhase.INCOMING, anna.a.phase)
        assertNull(anna.b.state)
        assertTrue(sim.signals(ben, anna.b).isEmpty())
        ben.calls.hangUp()
        runCurrent()
        after(2_000)

        // Anna B selbst: Dora kennt B nicht – Gruppenanrufe mit ihr nur vom Hauptgerät.
        assertEquals("call_error_group_older_peer", anna.b.calls.startGroupCall("g1"))
        // Ohne Dora geht es.
        assertNull(anna.b.calls.startGroupCall("g1", members = listOf(BEN)))
        runCurrent()
        assertEquals(CallPhase.INCOMING, ben.phase)
        assertEquals(ANNA, ben.state!!.peerKey)
    }

    // ---------------------------------------------------------------- Ein Gerät je Konto

    @Test
    fun singleDeviceAccountsSeeNothingNew() = simCalls { sim ->
        val ben = sim.phone("Ben", BEN)
        val carl = sim.phone("Carl", CARL)
        contacts(ben, carl)
        sim.list(BEN, BEN)
        sim.list(CARL, CARL)
        sim.link(ben, carl)
        runCurrent()
        carl.calls.startCall(BEN)
        runCurrent()
        ben.calls.accept()
        runCurrent()
        carl.calls.hangUp()
        runCurrent()
        assertEquals(listOf("OFFER", "END"), sim.signals(carl, ben))
        assertEquals(listOf("RINGING", "ACCEPT"), sim.signals(ben, carl))
        assertFalse(sim.trace.any { "DEVICE_STATE" in it })
    }
}
