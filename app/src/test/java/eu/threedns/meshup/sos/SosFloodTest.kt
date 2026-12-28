package eu.threedns.meshup.sos

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.SosBeacon
import eu.threedns.meshup.sos.SosFlood.Reason
import eu.threedns.meshup.sos.SosFlood.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Flutung von Notrufen: Duplikate, Hop-Grenze, Ratenbegrenzung, Signatur, Zeitfenster, Nachreichen. */
class SosFloodTest {
    private var now = 1_800_000_000_000L
    private val anna = KeyPair.generate()
    private val ben = KeyPair.generate()
    private val me = KeyPair.generate().publicKey.toHex()

    private fun flood(key: String = me) = SosFlood(key, clock = { now })

    private fun beacon(
        who: KeyPair = anna,
        id: ByteArray = ID,
        seq: Int = 0,
        hops: Int = 0,
        maxHops: Int = SosBeacon.DEFAULT_MAX_HOPS,
        ended: Boolean = false,
        lat: Double? = 47.3769,
        lon: Double? = 8.5417,
        startedAt: Long = now - 60_000,
        sentAt: Long = now,
        text: String? = "Bein gebrochen",
    ) = SosBeacon(
        id = id,
        key = who.publicKey,
        name = "Anna",
        startedAt = startedAt,
        seq = seq,
        sentAt = sentAt,
        lat = lat,
        lon = lon,
        accuracy = 12f,
        locatedAt = sentAt,
        text = text,
        ended = ended,
        maxHops = maxHops,
    ).signed(who.privateKey).copy(hops = hops)

    private fun accepted(r: Result): Result.Accepted {
        assertTrue("erwartet angenommen, war $r", r is Result.Accepted)
        return r as Result.Accepted
    }

    private fun dropped(r: Result): Reason {
        assertTrue("erwartet verworfen, war $r", r is Result.Dropped)
        return (r as Result.Dropped).reason
    }

    @Test
    fun validBeaconIsAcceptedAndForwardedWithOneMoreHop() {
        val f = flood()
        val r = accepted(f.receive("peer1", beacon().encode()))
        assertTrue(r.first)
        assertEquals("Bein gebrochen", r.beacon.text)
        val forward = SosBeacon.decode(assertNotNullBytes(r.forward))!!
        assertEquals(1, forward.hops)
        // Die Signatur deckt hops nicht ab: Der weitergereichte Notruf bleibt gültig.
        assertTrue(forward.verify())
    }

    @Test
    fun duplicatesAndOlderStatesAreDropped() {
        val f = flood()
        accepted(f.receive("peer1", beacon(seq = 3).encode()))
        assertEquals(Reason.DUPLICATE, dropped(f.receive("peer2", beacon(seq = 3, hops = 2).encode())))
        assertEquals(Reason.OUTDATED, dropped(f.receive("peer2", beacon(seq = 1).encode())))
        val update = accepted(f.receive("peer2", beacon(seq = 4).encode()))
        assertFalse(update.first)
    }

    @Test
    fun nothingAfterTheEnd() {
        val f = flood()
        accepted(f.receive("p", beacon(seq = 0).encode()))
        val end = accepted(f.receive("p", beacon(seq = 1, ended = true).encode()))
        assertNotNull(end.forward)
        assertEquals(Reason.OUTDATED, dropped(f.receive("p", beacon(seq = 2).encode())))
    }

    @Test
    fun hopLimitStopsForwarding() {
        val f = flood()
        val last = accepted(f.receive("p", beacon(hops = 3, maxHops = 3).encode()))
        assertNull("Hop-Grenze erreicht: anzeigen, aber nicht weiter", last.forward)
        // Mehr als das Höchstmaß nimmt niemand an, egal was der Absender verlangt.
        assertEquals(Reason.MALFORMED, dropped(flood().receive("p", beacon(maxHops = SosBeacon.MAX_HOPS + 1).encode())))
    }

    @Test
    fun tamperedOrForgedBeaconsAreRejected() {
        val f = flood()
        // Unterwegs verändert: anderer Standort, alte Signatur.
        val moved = beacon().copy(lat = 48.0)
        assertEquals(Reason.BAD_SIGNATURE, dropped(f.receive("p", moved.encode())))
        // Mit fremdem Schlüssel signiert, aber Annas Schlüssel eingetragen.
        val forged = beacon(who = ben).copy(key = anna.publicKey)
        assertEquals(Reason.BAD_SIGNATURE, dropped(f.receive("p", forged.encode())))
        // Ohne Signatur.
        assertEquals(Reason.MALFORMED, dropped(f.receive("p", beacon().copy(sig = ByteArray(0)).encode())))
        // Danach kommt der echte Notruf trotzdem an.
        accepted(f.receive("p", beacon().encode()))
    }

    @Test
    fun nobodyCanEndOrUpdateSomeoneElsesAlert() {
        val f = flood()
        accepted(f.receive("p", beacon(seq = 0).encode()))
        // Ben benutzt Annas Notruf-ID, um ihn mit eigenem (gültigem) Schlüssel zu „beenden“.
        val hijack = beacon(who = ben, seq = 9, ended = true)
        assertEquals(Reason.CONFLICT, dropped(f.receive("p", hijack.encode())))
        accepted(f.receive("p", beacon(seq = 1).encode()))
    }

    @Test
    fun linkRateLimitAppliesBeforeDecoding() {
        val f = flood()
        repeat(SosFlood.LINK_BURST) { assertEquals(Reason.MALFORMED, dropped(f.receive("spammer", byteArrayOf(1, 2, 3)))) }
        assertEquals(Reason.RATE_LINK, dropped(f.receive("spammer", beacon().encode())))
        // Andere Verbindungen sind nicht betroffen.
        accepted(f.receive("friend", beacon().encode()))
        // Nach einer Weile füllt sich der Eimer wieder.
        now += SosFlood.LINK_REFILL_MS * 2
        assertEquals(Reason.DUPLICATE, dropped(f.receive("spammer", beacon().encode())))
    }

    @Test
    fun senderRateLimit() {
        val f = flood()
        // Höchstens drei laufende Notrufe je Schlüssel.
        repeat(SosFlood.MAX_IDS_PER_KEY) { accepted(f.receive("p$it", beacon(id = Crypto.randomBytes(16)).encode())) }
        assertEquals(Reason.RATE_SENDER, dropped(f.receive("px", beacon(id = Crypto.randomBytes(16)).encode())))

        // Höchstens sechs Stände pro Minute – das Ende kommt immer durch.
        val g = flood()
        repeat(SosFlood.MAX_PER_KEY_PER_MINUTE) { accepted(g.receive("p$it", beacon(seq = it).encode())) }
        assertEquals(Reason.RATE_SENDER, dropped(g.receive("p9", beacon(seq = 50).encode())))
        accepted(g.receive("p9", beacon(seq = 51, ended = true).encode()))
        now += 61_000
        assertEquals(Reason.OUTDATED, dropped(g.receive("p9", beacon(seq = 52).encode())))
    }

    @Test
    fun forgeriesDoNotUseUpTheVictimsBudget() {
        val f = flood()
        // Viele gefälschte „Notrufe von Anna“ (falsche Signatur) über verschiedene Verbindungen …
        repeat(30) { i ->
            val fake = beacon(who = ben, id = Crypto.randomBytes(16)).copy(key = anna.publicKey)
            assertEquals(Reason.BAD_SIGNATURE, dropped(f.receive("evil$i", fake.encode())))
        }
        // … blockieren Annas echten Notruf nicht.
        accepted(f.receive("p", beacon().encode()))
    }

    @Test
    fun timeWindow() {
        val f = flood()
        assertEquals(Reason.EXPIRED, dropped(f.receive("p", beacon(startedAt = now - SosFlood.MAX_AGE_MS - 1, sentAt = now).encode())))
        assertEquals(Reason.EXPIRED, dropped(f.receive("p", beacon(sentAt = now - SosFlood.MAX_STALE_MS - 1, startedAt = now - SosFlood.MAX_STALE_MS - 2).encode())))
        assertEquals(Reason.EXPIRED, dropped(f.receive("p", beacon(sentAt = now + SosFlood.MAX_SKEW_MS + 1, startedAt = now).encode())))
        accepted(f.receive("p", beacon(sentAt = now + 60_000, startedAt = now).encode()))
    }

    @Test
    fun ownKeyIsNeverAcceptedFromOutside() {
        val mine = KeyPair.generate()
        val f = flood(mine.publicKey.toHex())
        assertEquals(Reason.OWN, dropped(f.receive("p", beacon(who = mine).encode())))
    }

    @Test
    fun updatesAreForwardedAtMostEveryTwentySeconds() {
        val f = flood()
        assertNotNull(accepted(f.receive("p", beacon(seq = 0).encode())).forward)
        now += 5_000
        val quick = accepted(f.receive("p", beacon(seq = 1, sentAt = now).encode()))
        assertNull("angezeigt, aber nicht gleich wieder weitergereicht", quick.forward)
        now += SosFlood.FORWARD_INTERVAL_MS
        assertNotNull(accepted(f.receive("p", beacon(seq = 2, sentAt = now).encode())).forward)
        now += 1_000
        assertNotNull("das Ende geht immer weiter", accepted(f.receive("p", beacon(seq = 3, sentAt = now, ended = true).encode())).forward)
    }

    @Test
    fun newLinksGetRunningAlerts() {
        val f = flood()
        accepted(f.receive("p", beacon(seq = 2).encode()))
        val other = Crypto.randomBytes(16)
        accepted(f.receive("p", beacon(who = ben, id = other, hops = 6, maxHops = 6).encode()))
        val replay = f.replay().map { SosBeacon.decode(it)!! }
        assertEquals("der an der Hop-Grenze fehlt", 1, replay.size)
        assertEquals(2, replay.single().seq)
        assertEquals(1, replay.single().hops)
        // Eigene Notrufe (originate) gehen mit hops 0 an neue Verbindungen.
        val mine = KeyPair.generate()
        val g = SosFlood(mine.publicKey.toHex(), clock = { now })
        g.originate(beacon(who = mine))
        assertEquals(0, SosBeacon.decode(g.replay().single())!!.hops)
        // Nach einer halben Stunde ohne neuen Stand nicht mehr.
        now += SosFlood.REPLAY_ACTIVE_MS + 1
        assertTrue(f.replay().isEmpty())
    }

    /** Mehrere Geräte im Mesh: jedes mit eigener Flutung, Frames gehen an alle Nachbarn außer dem Absender. */
    private class Mesh(edges: List<Pair<Int, Int>>, val size: Int, clock: () -> Long) {
        val keys = List(size) { KeyPair.generate().publicKey.toHex() }
        val floods = List(size) { SosFlood(keys[it], clock = clock) }
        val neighbours = List(size) { i -> edges.filter { it.first == i || it.second == i }.map { if (it.first == i) it.second else it.first } }
        val shown = HashMap<Int, Int>()
        var frames = 0

        fun send(from: Int, bytes: ByteArray, except: Int? = null) {
            val queue = ArrayDeque<Triple<Int, Int, ByteArray>>()
            neighbours[from].filter { it != except }.forEach { queue += Triple(from, it, bytes) }
            while (queue.isNotEmpty()) {
                val (src, dst, data) = queue.removeFirst()
                frames++
                val r = floods[dst].receive(keys[src], data)
                if (r is Result.Accepted) {
                    shown[dst] = (shown[dst] ?: 0) + 1
                    r.forward?.let { fwd -> neighbours[dst].filter { it != src }.forEach { queue += Triple(dst, it, fwd) } }
                }
            }
        }
    }

    @Test
    fun floodInALineStopsAtTheHopLimit() {
        // 0 – 1 – 2 – 3 – 4 – 5 – 6: Gerät 0 ruft mit maxHops = 3.
        val mesh = Mesh((0 until 6).map { it to it + 1 }, 7) { now }
        mesh.send(0, beacon(maxHops = 3).encode())
        // Weitergereicht wird dreimal: 1 bekommt ihn direkt, 2, 3 und 4 über Weiterleitungen; 5 und 6 nicht.
        assertEquals(setOf(1, 2, 3, 4), mesh.shown.keys)
    }

    @Test
    fun floodInAMeshWithLoopsShowsEachAlertOnceEverywhere() {
        // Vollständig vermascht (jeder mit jedem) plus Ringe: viele Wege, Schleifen.
        val n = 8
        val edges = (0 until n).flatMap { a -> (a + 1 until n).map { b -> a to b } }
        val mesh = Mesh(edges, n) { now }
        mesh.send(0, beacon().encode())
        assertEquals((1 until n).toSet(), mesh.shown.keys)
        assertTrue("jedes Gerät zeigt ihn genau einmal", mesh.shown.values.all { it == 1 })
        // Jedes Gerät reicht höchstens einmal an alle Nachbarn weiter: Frames begrenzt.
        assertTrue("Frames: ${mesh.frames}", mesh.frames <= n * (n - 1))
        // Ein Update erreicht wieder alle, das alte bleibt verworfen.
        now += SosFlood.FORWARD_INTERVAL_MS
        mesh.send(0, beacon(seq = 1, sentAt = now).encode())
        assertTrue(mesh.shown.values.all { it == 2 })
    }

    @Test
    fun forgetsDevicesThatPassedByLongAgo() {
        val flood = flood()
        repeat(2_000) {
            flood.receive("peer$it", ByteArray(0))
            now += SosFlood.LINK_REFILL_MS
        }
        assertTrue("gemerkt: ${flood.linkCount}", flood.linkCount <= SosFlood.MAX_ENTRIES + 1)
        // Wer gerade drosselt, bleibt gedrosselt – das Aufräumen schenkt niemandem einen vollen Eimer.
        repeat(SosFlood.LINK_BURST) { flood.receive("laut", ByteArray(0)) }
        repeat(SosFlood.MAX_ENTRIES + 10) { flood.receive("neu$it", ByteArray(0)) }
        assertEquals(Reason.RATE_LINK, dropped(flood.receive("laut", beacon().encode())))
    }

    private fun assertNotNullBytes(b: ByteArray?): ByteArray {
        assertNotNull(b)
        return b!!
    }

    private companion object {
        val ID = ByteArray(16) { (it * 7).toByte() }
    }
}
