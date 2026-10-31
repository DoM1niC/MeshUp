package eu.threedns.meshup.desktop

import eu.threedns.meshup.networks.NetPollResult
import eu.threedns.meshup.networks.NetPollResults
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 43: Umfrageergebnisse über die Bridge am Computer ([DesktopNetPolls], Bridge-Link 1.21 pollresults.v1) – Umfrage-JSON
 * mit `netResults` und `results` {closed, totalVoters, answers [{index, voters, chosen}]}, die bekannten Felder (voters,
 * count, mine, recent) schon aus dem Ergebnis, „votes“ mit `count` ohne Wählende und die Anfrage „pollResults“. Die Seite des
 * Computers prüft desktop/test/netpolls.test.js.
 */
class DesktopLevel43Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val result = NetPollResult(closed = true, totalVoters = 5, counts = listOf(3, 0, 2), chosen = setOf(2), at = 1234)
    private val poll = obj(
        "multiple" to false,
        "voters" to 0,
        "endsAt" to null,
        "closedAt" to null,
        "canClose" to false,
        "options" to JsonArray(
            listOf("Pizza", "Pasta", "Beides").map { obj("text" to it, "count" to 0, "mine" to false, "recent" to JsonArray(listOf(obj("key" to "k")))) },
        ),
    )

    @Test
    fun level43() {
        assertTrue(DesktopProtocol.API_LEVEL >= 43)
        assertEquals(43, DesktopNetPolls.API)
        assertEquals("pollResults", DesktopNetPolls.REQUEST)
        assertTrue("Anfrage in DesktopApi beantwortet", api.contains("DesktopNetPolls.REQUEST -> netPollResults("))
        val compat = File("../desktop/src/renderer/phonecompat.js").readText()
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 43)
        assertTrue(compat.contains("netPollResults: 43"))
    }

    @Test
    fun resultsHaveTheAgreedKeys() {
        val json = DesktopNetPolls.results(result)
        assertEquals(listOf("closed", "totalVoters", "answers"), json.keys.toList())
        // Ohne Zeitpunkt: Ein neuer Abruf mit gleichen Zahlen ändert die Nachricht nicht.
        assertEquals(json, DesktopNetPolls.results(result.copy(at = 99_999)))
        assertEquals(JsonPrimitive(true), json["closed"])
        assertEquals(JsonPrimitive(5), json["totalVoters"])
        val answers = json["answers"]!!.jsonArray
        assertEquals(listOf("index", "voters", "chosen"), answers[0].jsonObject.keys.toList())
        assertEquals(listOf(3, 0, 2), answers.map { (it.jsonObject["voters"] as JsonPrimitive).content.toInt() })
        assertEquals(listOf(false, false, true), answers.map { (it.jsonObject["chosen"] as JsonPrimitive).content.toBoolean() })
    }

    @Test
    fun bubbleTakesTheNumbersFromTheResult() {
        val shown = DesktopNetPolls.bubble(poll, result, NetPollResults.view(result, null, 0))
        assertEquals(JsonPrimitive(true), shown["netResults"])
        assertEquals(JsonPrimitive(5), shown["voters"])
        val options = shown["options"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("3", "0", "2"), options.map { (it["count"] as JsonPrimitive).content })
        assertEquals(listOf("false", "false", "true"), options.map { (it["mine"] as JsonPrimitive).content })
        assertTrue("anonym: keine Profilbilder", options.all { it["recent"]!!.jsonArray.isEmpty() })
        assertEquals(JsonPrimitive("Pizza"), options[0]["text"])
        assertEquals(DesktopNetPolls.results(result), shown["results"])
        // Noch ohne Ergebnis: nur das Kennzeichen, die Stimmen wie bisher.
        val waiting = DesktopNetPolls.bubble(poll, null, null)
        assertEquals(JsonPrimitive(true), waiting["netResults"])
        assertEquals(null, waiting["results"])
        assertEquals(poll["options"], waiting["options"])
    }

    @Test
    fun detailsHaveCountsWithoutVoters() {
        val votes = obj(
            "question" to "Pizza oder Pasta?",
            "multiple" to false,
            "options" to JsonArray(listOf(obj("text" to "Pizza", "voters" to JsonArray(listOf(obj("key" to "k")))), obj("text" to "Pasta", "voters" to JsonArray(emptyList())))),
        )
        val r = result.copy(counts = listOf(4, 1), chosen = emptySet())
        val d = DesktopNetPolls.details(votes, r, NetPollResults.view(r, null, 0))
        val options = d["options"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("4", "1"), options.map { (it["count"] as JsonPrimitive).content })
        assertTrue(options.all { it["voters"]!!.jsonArray.isEmpty() })
        assertEquals(JsonPrimitive(true), d["netResults"])
        assertEquals(DesktopNetPolls.results(r), d["results"])
        assertEquals(JsonNull, DesktopNetPolls.details(votes, null, null)["results"])
    }
}
