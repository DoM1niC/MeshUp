package eu.threedns.meshup.networks

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Umfrageergebnisse über die Bridge (Bridge-Link 1.21, pollresults.v1 – Telegram): Antwort des Gateways lesen (Index bzw.
 * Reihenfolge), wann nachgefragt wird (höchstens alle 30 s, „Stimmen ansehen“ und nach eigener Stimme sofort), die Anzeige
 * mit der eigenen Stimme aus MeshUp und der Speicher je Umfrage. Welches Netz es kann, sagt caps „pollResults“.
 */
class NetPollResultsTest {
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test
    fun parsesAnswersByIndex() {
        val r = NetPollResults.parse(
            json("""{"closed":true,"totalVoters":7,"answers":[{"id":"b","index":1,"voters":3,"chosen":true},{"id":"a","index":0,"voters":4},{"id":"x","index":-1,"voters":9}]}"""),
            optionCount = 3,
            at = 100,
        )!!
        assertEquals(listOf(4, 3, 0), r.counts)
        assertEquals(setOf(1), r.chosen)
        assertEquals(7, r.totalVoters)
        assertTrue(r.closed)
        assertEquals(100L, r.at)
    }

    @Test
    fun withoutAnyIndexTheOrderCountsWhenTheNumberMatches() {
        val data = json("""{"totalVoters":3,"answers":[{"id":"a","index":-1,"voters":1},{"id":"b","voters":2,"chosen":true}]}""")
        assertEquals(listOf(1, 2), NetPollResults.parse(data, 2, 1)!!.counts)
        assertEquals(setOf(1), NetPollResults.parse(data, 2, 1)!!.chosen)
        // Passt die Zahl nicht, weiß niemand, welche Antwort gemeint ist: keine Zahlen.
        assertEquals(listOf(0, 0, 0), NetPollResults.parse(data, 3, 1)!!.counts)
    }

    @Test
    fun badValuesNeverGoNegativeAndTotalCoversTheLargestAnswer() {
        val r = NetPollResults.parse(json("""{"closed":"ja","totalVoters":-4,"answers":[{"index":0,"voters":-2},{"index":1,"voters":5.9,"chosen":"true"},{"index":7,"voters":3}]}"""), 2, 1)!!
        assertEquals(listOf(0, 5), r.counts)
        assertEquals(5, r.totalVoters)
        assertFalse(r.closed)
        assertTrue(r.chosen.isEmpty())
        assertNull(NetPollResults.parse(null, 2, 1))
        assertNull(NetPollResults.parse(json("""{"answers":"keine"}"""), 2, 1))
        assertNull(NetPollResults.parse(json("""{"answers":[]}"""), 0, 1))
        assertEquals(0, NetPollResults.parse(json("""{"answers":[]}"""), 2, 1)!!.totalVoters)
    }

    @Test
    fun asksAtMostEvery30SecondsUnlessForced() {
        assertTrue(NetPollResults.due(null, 1_000, force = false))
        assertFalse(NetPollResults.due(1_000, 30_999, force = false))
        assertTrue(NetPollResults.due(1_000, 31_000, force = false))
        assertTrue(NetPollResults.due(1_000, 2_000, force = true))
        assertFalse("auch sofort höchstens einmal je Sekunde", NetPollResults.due(1_000, 1_999, force = true))
        // Uhr zurückgestellt: nicht ewig warten.
        assertTrue(NetPollResults.due(50_000, 1_000, force = false))
        assertEquals("poll_results", NetPollResults.CMD)
        assertEquals("""{"chatId":"!tg:x","eventId":"${'$'}p:x"}""", NetPollResults.args("!tg:x", "\$p:x").toString())
    }

    @Test
    fun viewUsesTheNewerOwnVote() {
        val r = NetPollResult(closed = false, totalVoters = 4, counts = listOf(3, 1, 0), chosen = setOf(0), at = 1_000)
        // Ergebnis neuer als die eigene Stimme: es gilt, wie es ist.
        assertEquals(NetPollView(listOf(3, 1, 0), 4, setOf(0), false), NetPollResults.view(r, setOf(2), 500))
        assertEquals(NetPollView(listOf(3, 1, 0), 4, setOf(0), false), NetPollResults.view(r, null, 0))
        // Gerade gewechselt (nach dem Abruf): gleich mitzählen, die alte Wahl nicht mehr.
        assertEquals(NetPollView(listOf(2, 1, 1), 4, setOf(2), false), NetPollResults.view(r, setOf(2), 2_000))
        // Zurückgezogen: eine Stimme weniger.
        assertEquals(NetPollView(listOf(2, 1, 0), 3, emptySet(), false), NetPollResults.view(r, emptySet(), 2_000))
        // Zum ersten Mal abgestimmt.
        val none = r.copy(chosen = emptySet())
        assertEquals(NetPollView(listOf(3, 2, 0), 5, setOf(1), false), NetPollResults.view(none, setOf(1), 2_000))
        // Unsinnige eigene Wahl (Index außerhalb) zählt nicht.
        assertEquals(setOf(1), NetPollResults.view(none, setOf(1, 9), 2_000).mine)
        val v = NetPollResults.view(r, null, 0)
        assertEquals(0.75f, v.fraction(0), 0.0001f)
        assertEquals(0f, v.fraction(5), 0.0001f)
        assertEquals(0f, NetPollView(listOf(0), 0, emptySet(), false).fraction(0), 0.0001f)
    }

    @Test
    fun cacheThrottlesAndKeepsTheNewest() {
        val cache = NetPollResultCache()
        assertTrue(cache.claim("p1", 1_000, force = false))
        assertFalse("gleichzeitig angezeigt: nur einmal gefragt", cache.claim("p1", 2_000, force = false))
        assertFalse(cache.claim("p1", 1_500, force = true))
        assertTrue(cache.claim("p1", 2_000, force = true))
        assertTrue(cache.claim("p2", 2_000, force = false))
        val newer = NetPollResult(false, 1, listOf(1, 0), setOf(0), at = 5)
        cache.put("p1", newer)
        cache.put("p1", newer.copy(totalVoters = 9, at = 4))
        assertEquals(newer, cache.results.value["p1"])
        // Höchstens MAX_KEPT Umfragen: die am längsten nicht gefragte fällt samt Ergebnis weg.
        for (i in 0 until NetPollResults.MAX_KEPT) cache.claim("x$i", 3_000, force = false)
        assertNull(cache.results.value["p1"])
        assertTrue(cache.claim("p1", 3_001, force = false))
    }

    @Test
    fun networkCapsSayWhichNetworkHasPollResults() {
        assertTrue(NetCaps.pollResults("""{"pollResults":true,"played":true}"""))
        assertFalse(NetCaps.pollResults("""{"played":true}"""))
        assertFalse(NetCaps.pollResults(null))
        assertEquals("pollresults.v1", Networks.POLL_RESULTS)
    }
}
