package eu.threedns.meshup.radio

import eu.threedns.meshup.radio.RadioChannel.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Kanalvergabe des Funkgeräts: Halbduplex, „belegt“ und eindeutige Auflösung bei gleichzeitigem Drücken. */
class RadioChannelTest {
    private var now = 1_000L
    private val clock = { now }

    private val anna = "aa".repeat(32)
    private val ben = "bb".repeat(32)
    private val carl = "cc".repeat(32)

    private fun channel(me: String) = RadioChannel(me, clock)

    @Test
    fun pressingOnAFreeChannelTakesIt() {
        val c = channel(anna)
        val r = c.talk("tx-a", startedAt = 10_000, messageId = "m1")
        assertTrue(r is Result.Taken)
        assertTrue(c.mine)
        assertEquals("m1", c.holder?.messageId)
        assertTrue(c.release("tx-a"))
        assertNull(c.holder)
        assertFalse(c.release("tx-a"))
    }

    @Test
    fun pressingWhileSomeoneTalksIsBusy() {
        val c = channel(anna)
        assertTrue(c.onTalk(ben, "tx-b", 10_000, "m2") is Result.Taken)
        val r = c.talk("tx-a", 10_500, "m1")
        assertTrue(r is Result.Busy)
        assertEquals(ben, (r as Result.Busy).holder.key)
        assertFalse(c.mine)
        // Ton des Sprechers zählt, fremder Ton nicht.
        assertTrue(c.onAudio(ben, "tx-b"))
        assertFalse(c.onAudio(carl, "tx-c"))
        assertFalse(c.onAudio(ben, "tx-alt"))
    }

    @Test
    fun simultaneousPressSameSecondSmallerKeyWins() {
        // Beide drücken in derselben Sekunde; die TALKs kreuzen sich.
        val atAnna = channel(anna)
        val atBen = channel(ben)
        atAnna.talk("tx-a", 20_100, "ma")
        atBen.talk("tx-b", 20_400, "mb")
        val r1 = atAnna.onTalk(ben, "tx-b", 20_400, "mb")
        val r2 = atBen.onTalk(anna, "tx-a", 20_100, "ma")
        assertTrue("Anna behält den Kanal", r1 is Result.Busy)
        assertTrue(atAnna.mine)
        assertTrue("Ben verliert", r2 is Result.Taken)
        assertEquals(ben, (r2 as Result.Taken).preempted?.key)
        assertEquals(anna, atBen.holder?.key)
    }

    @Test
    fun earlierSecondWinsRegardlessOfKey() {
        // Ben (größerer Schlüssel) drückte eine Sekunde früher – sein TALK kam bei Anna nur spät an.
        val atAnna = channel(anna)
        atAnna.talk("tx-a", 31_200, "ma")
        val r = atAnna.onTalk(ben, "tx-b", 30_900, "mb")
        assertTrue(r is Result.Taken)
        assertEquals(anna, (r as Result.Taken).preempted?.key)
        assertEquals(ben, atAnna.holder?.key)
    }

    @Test
    fun allListenersAgreeWhateverTheOrder() {
        // Drei drücken fast gleichzeitig; jedes Gerät sieht die TALKs in anderer Reihenfolge.
        val claims = listOf(
            Triple(carl, "tx-c", 50_050L),
            Triple(ben, "tx-b", 50_700L),
            Triple(anna, "tx-a", 51_010L),
        )
        val orders = listOf(listOf(0, 1, 2), listOf(2, 1, 0), listOf(1, 2, 0), listOf(2, 0, 1), listOf(0, 2, 1), listOf(1, 0, 2))
        val winners = orders.map { order ->
            val listener = channel("dd".repeat(32))
            order.forEach { i -> listener.onTalk(claims[i].first, claims[i].second, claims[i].third, null) }
            listener.holder?.key
        }.toSet()
        // Ben und Carl drückten in derselben Sekunde (50 s): der kleinere Schlüssel – Ben; Anna erst in Sekunde 51.
        assertEquals(setOf(ben), winners)
        // Und die Sprecher selbst kommen zum selben Ergebnis.
        for ((me, tx, at) in claims) {
            val own = channel(me)
            own.talk(tx, at, null)
            claims.filter { it.first != me }.forEach { (k, t, s) -> own.onTalk(k, t, s, null) }
            assertEquals("Sicht von ${me.take(2)}", ben, own.holder?.key)
        }
    }

    @Test
    fun sameTalkAgainOnlyRefreshes() {
        val c = channel(anna)
        assertTrue(c.onTalk(ben, "tx-b", 10_000, "m") is Result.Taken)
        assertSame(Result.Refreshed, c.onTalk(ben, "tx-b", 10_000, "m"))
        // Neuer Funkspruch desselben Absenders (END verloren): übernimmt ohne Streit.
        val r = c.onTalk(ben, "tx-b2", 15_000, "m2")
        assertTrue(r is Result.Taken)
        assertNull((r as Result.Taken).preempted)
        assertEquals("tx-b2", c.holder?.txId)
    }

    @Test
    fun endFreesOnlyTheRightTransmission() {
        val c = channel(anna)
        c.onTalk(ben, "tx-b", 10_000, null)
        assertNull(c.onEnd(ben, "tx-other"))
        assertNull(c.onEnd(carl, "tx-b"))
        assertEquals("tx-b", c.onEnd(ben, "tx-b")?.txId)
        assertNull(c.holder)
        assertTrue(c.talk("tx-a", 12_000, null) is Result.Taken)
    }

    @Test
    fun silentSpeakerExpires() {
        val c = channel(anna)
        c.onTalk(ben, "tx-b", 10_000, null)
        now += RadioChannel.SILENCE_TIMEOUT_MS - 100
        assertTrue(c.onAudio(ben, "tx-b"))
        now += RadioChannel.SILENCE_TIMEOUT_MS - 100
        assertNull(c.expire())
        now += 200
        assertEquals(ben, c.expire()?.key)
        assertNull(c.holder)
    }

    @Test
    fun endlessSpeakerExpiresAfterTheLimit() {
        val c = channel(anna)
        c.onTalk(ben, "tx-b", 10_000, null)
        repeat(((RadioChannel.MAX_TALK_MS + RadioChannel.GRACE_MS) / 1000 + 1).toInt()) {
            now += 1000
            c.onAudio(ben, "tx-b")
        }
        assertEquals(ben, c.expire()?.key)
    }

    @Test
    fun myOwnTalkDoesNotExpireHere() {
        val c = channel(anna)
        c.talk("tx-a", 10_000, null)
        now += 120_000
        assertNull(c.expire())
        assertTrue(c.mine)
    }

    @Test
    fun lostLinkFreesTheChannel() {
        val c = channel(anna)
        c.onTalk(ben, "tx-b", 10_000, null)
        assertNull(c.onLinkLost(carl))
        assertEquals(ben, c.onLinkLost(ben)?.key)
        assertNull(c.holder)
        // Die eigene Sendung beendet kein Verbindungsabriss.
        c.talk("tx-a", 20_000, null)
        assertNull(c.onLinkLost(anna))
        assertTrue(c.mine)
    }

    @Test
    fun rankIsTheSecondOfPressing() {
        val t = RadioChannel.Talker(anna, "x", startedAt = 1_999, messageId = null, since = 0, lastHeard = 0)
        assertEquals(1, t.rank)
        assertEquals(-1, t.copy(startedAt = -1).rank)
        assertTrue(RadioChannel.wins(t, t.copy(key = ben)))
        assertFalse(RadioChannel.wins(t.copy(key = ben), t))
        assertTrue(RadioChannel.wins(t.copy(key = ben, startedAt = 999), t))
    }
}
