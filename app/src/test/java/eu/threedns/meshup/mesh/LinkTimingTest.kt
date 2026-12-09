package eu.threedns.meshup.mesh

import eu.threedns.meshup.mesh.LinkTiming.Action
import eu.threedns.meshup.mesh.LinkTiming.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lebenszeichen nur bei Stille, nur von einer Seite, Nachfrage statt Trennen nach dem Tiefschlaf. */
class LinkTimingTest {
    private val remote = LinkTiming.REMOTE
    private val nearby = LinkTiming.NEARBY
    private val t0 = 1_000_000L

    @Test
    fun profilesFollowTheTransport() {
        assertEquals(remote, LinkTiming.profile(TransportKind.RELAY))
        assertEquals(remote, LinkTiming.profile(TransportKind.DIRECT))
        assertEquals(nearby, LinkTiming.profile(TransportKind.LAN))
        assertEquals(nearby, LinkTiming.profile(TransportKind.BLUETOOTH))
        // Über den Mesh-Node etwa jede Minute (NAT im Mobilnetz), der Node trennt erst nach 180 s ohne Daten.
        assertEquals(60_000L, remote.pingAfterMs)
        assertTrue(remote.deadAfterMs < 180_000L)
    }

    @Test
    fun busyLinkNeedsNoPing() {
        // Eben etwas gesendet und empfangen: nichts zu tun.
        val s = State(lastReceived = t0, lastSent = t0, lastPing = 0)
        assertEquals(Action.NONE, LinkTiming.check(t0 + 59_000, s, remote, pinger = true))
        assertEquals(t0 + 60_000, LinkTiming.nextCheck(s, remote, pinger = true))
    }

    @Test
    fun onlyTheConnectingSidePingsInSilence() {
        val s = State(lastReceived = t0, lastSent = t0, lastPing = 0)
        assertEquals(Action.PING, LinkTiming.check(t0 + 60_000, s, remote, pinger = true))
        // Die andere Seite antwortet nur – erst als Rückfall nach der anderthalbfachen Zeit.
        assertEquals(Action.NONE, LinkTiming.check(t0 + 60_000, s, remote, pinger = false))
        assertEquals(Action.PING, LinkTiming.check(t0 + 90_000, s, remote, pinger = false))
        assertEquals(t0 + 90_000, LinkTiming.nextCheck(s, remote, pinger = false))
    }

    @Test
    fun steadyStateIsOnePingAndOnePongPerPeriod() {
        // Verbindende Seite: PING bei 60 s, PONG kommt gleich zurück – der nächste erst wieder 60 s danach.
        val afterPong = State(lastReceived = t0 + 60_100, lastSent = t0 + 60_000, lastPing = t0 + 60_000)
        assertEquals(Action.NONE, LinkTiming.check(t0 + 119_000, afterPong, remote, pinger = true))
        assertEquals(t0 + 120_000, LinkTiming.nextCheck(afterPong, remote, pinger = true))
        // Antwortende Seite: hat das PING bekommen und das PONG gesendet – sie pingt nie selbst.
        val responder = State(lastReceived = t0 + 60_050, lastSent = t0 + 60_060, lastPing = 0)
        assertEquals(Action.NONE, LinkTiming.check(t0 + 119_000, responder, remote, pinger = false))
    }

    @Test
    fun receivingOnlyStillAsksForASignOfLife() {
        // Wir senden ständig (Datei), die Gegenseite schweigt: nach 60 s Stille in ihrer Richtung nachfragen.
        val s = State(lastReceived = t0, lastSent = t0 + 59_000, lastPing = 0)
        assertEquals(Action.PING, LinkTiming.check(t0 + 60_000, s, remote, pinger = true))
    }

    @Test
    fun atMostOnePingPerPeriodEvenIfItIsStuck() {
        // PING ist in der Schlange, aber die Leitung hängt (lastSent bleibt alt): kein Dauerfeuer.
        val s = State(lastReceived = t0, lastSent = t0, lastPing = t0 + 60_000)
        assertEquals(Action.NONE, LinkTiming.check(t0 + 61_000, s, remote, pinger = true))
        assertEquals(t0 + 120_000, LinkTiming.nextCheck(s, remote, pinger = true))
    }

    @Test
    fun longSilenceProbesBeforeClosing() {
        // Nach dem Tiefschlaf ist viel Zeit vergangen: erst nachfragen, nicht gleich trennen.
        val s = State(lastReceived = t0, lastSent = t0, lastPing = 0)
        assertEquals(Action.PROBE, LinkTiming.check(t0 + 10 * 60_000, s, remote, pinger = true))
        assertEquals(Action.PROBE, LinkTiming.check(t0 + 10 * 60_000, s, nearby, pinger = false))
        val probing = s.copy(probeAt = t0 + 10 * 60_000)
        assertEquals(Action.NONE, LinkTiming.check(t0 + 10 * 60_000 + 4_000, probing, remote, pinger = true))
        assertEquals(t0 + 10 * 60_000 + LinkTiming.REPLY_MS, LinkTiming.nextCheck(probing, remote, pinger = true))
        // Keine Antwort binnen der Frist: tot.
        assertEquals(Action.CLOSE, LinkTiming.check(t0 + 10 * 60_000 + LinkTiming.REPLY_MS, probing, remote, pinger = true))
        // Antwort (auch Daten aus dem Puffer) kam: weiter wie gewohnt (die Nachfrage war zugleich das letzte PING).
        val answered = probing.copy(lastReceived = t0 + 10 * 60_000 + 300, lastSent = t0 + 10 * 60_000, lastPing = t0 + 10 * 60_000)
        assertEquals(Action.NONE, LinkTiming.check(t0 + 10 * 60_000 + 6_000, answered, remote, pinger = true))
    }

    @Test
    fun callUsesTheShorterDeadline() {
        val s = State(lastReceived = t0, lastSent = t0 + 69_000, lastPing = t0 + 69_000)
        assertEquals(Action.PROBE, LinkTiming.check(t0 + 70_000, s, remote, pinger = true, deadAfterMs = LinkTiming.CALL_DEAD_MS))
        assertEquals(Action.NONE, LinkTiming.check(t0 + 70_000, s, remote, pinger = true))
    }

    @Test
    fun doneSyncMarksRoundTripForTheirOwner() {
        val owner = "ab".repeat(32)
        val a = "01".repeat(32)
        val b = "02".repeat(32)
        val text = DoneSyncMarks.encode(owner, mapOf(a to 1_000L, b to 2_000L))
        assertEquals(mapOf(a to 1_000L, b to 2_000L), DoneSyncMarks.decode(owner, text))
        // Datei eines anderen Geräts (Konto gewechselt): gilt nicht.
        assertEquals(emptyMap<String, Long>(), DoneSyncMarks.decode("cd".repeat(32), text))
        // Kaputte Zeilen fallen weg, der Rest bleibt.
        val broken = text + "kaputt\n" + "03".repeat(32) + " x\n" + "XY".repeat(32) + " 5\n"
        assertEquals(mapOf(a to 1_000L, b to 2_000L), DoneSyncMarks.decode(owner, broken))
        assertEquals(emptyMap<String, Long>(), DoneSyncMarks.decode(owner, ""))
    }

    @Test
    fun doneSyncMarksKeepTheMostRecentPeers() {
        val owner = "ab".repeat(32)
        val many = (0 until DoneSyncMarks.MAX_PEERS + 10).associate { i -> i.toString(16).padStart(64, '0') to (i + 1L) }
        val kept = DoneSyncMarks.decode(owner, DoneSyncMarks.encode(owner, many))
        assertEquals(DoneSyncMarks.MAX_PEERS, kept.size)
        // Die ältesten (kleinste Zeit) fallen heraus.
        assertTrue(0.toString(16).padStart(64, '0') !in kept)
        assertTrue((DoneSyncMarks.MAX_PEERS + 9).toString(16).padStart(64, '0') in kept)
    }

    @Test
    fun aLargeFrameOnItsWayOutPostponesTheClose() {
        // Nie ein Stück gesendet: nichts schiebt auf.
        assertEquals(false, LinkTiming.writing(t0, lastChunkSent = 0))
        // Eben ging ein Stück hinaus: Das PING wartet noch dahinter.
        assertEquals(true, LinkTiming.writing(t0 + 1_000, lastChunkSent = t0))
        // Das Schreiben stockt seit der Antwortfrist (Sendepuffer voll, Gegenseite tot): nicht länger warten.
        assertEquals(false, LinkTiming.writing(t0 + LinkTiming.REPLY_MS, lastChunkSent = t0))
    }

    @Test
    fun inboundHandshakesAreLimitedInTotalAndPerAddress() {
        val gate = HandshakeGate(max = 3, maxPerHost = 2)
        assertTrue(gate.enter("10.0.0.1"))
        assertTrue(gate.enter("10.0.0.1"))
        assertEquals("dritte von derselben Adresse", false, gate.enter("10.0.0.1"))
        // Ohne Adresse (Bluetooth, Tunnel über den Mesh-Node) zählt nur die Gesamtzahl.
        assertTrue(gate.enter(null))
        assertEquals("insgesamt voll", false, gate.enter("10.0.0.2"))
        assertEquals(false, gate.enter(null))
        // Ein abgewiesener Versuch belegt nichts: Nach einem Ende ist genau ein Platz frei.
        gate.leave("10.0.0.1")
        assertTrue(gate.enter("10.0.0.2"))
        assertEquals(false, gate.enter("10.0.0.1"))
        gate.leave(null)
        assertTrue(gate.enter("10.0.0.1"))
    }
}
