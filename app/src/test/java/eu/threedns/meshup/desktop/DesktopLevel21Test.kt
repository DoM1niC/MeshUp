package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.MentionPerson
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.util.Mentions
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Stufe 21: Erwähnungen in Gruppen am Computer – an Nachrichten, in der Chatliste, beim Senden und in „chatInfo“. */
class DesktopLevel21Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()

    @Test
    fun mentionsCameWithLevel21() {
        assertTrue(DesktopProtocol.API_LEVEL >= 21)
        assertEquals(21, DesktopMentions.API)
        assertEquals("mentionChat", DesktopMentions.CHAT)
        assertEquals(DesktopProtocol.API_LEVEL, DesktopProtocol.hello("Handy", null, "1.0", null).int("api"))
    }

    @Test
    fun messagesCarryOnlyKnownMentions() {
        val anna = "b".repeat(64)
        val pseudonym = "c".repeat(64)
        val text = "@Anna, @Fuchs und @alle – @Weg"
        val encoded = Mentions.encode(
            listOf(Mention(anna, 0, 5), Mention(pseudonym, 7, 6), Mention(Mention.ALL, 18, 5), Mention("e".repeat(64), 26, 4)),
        )
        val people = mapOf(
            anna to MentionPerson(anna, "Anna", known = "Mama"),
            pseudonym to MentionPerson(pseudonym, "Fuchs", openable = false),
        )
        val json = DesktopMentions.json(text, encoded, people) { it == Mention.ALL }!!
        // Wer gegangen ist (unbekannt), bleibt Text.
        assertEquals(3, json.size)
        val a = json[0].jsonObject
        assertEquals(listOf(anna, "0", "5"), listOf(a.s("id"), a.s("start"), a.s("length")))
        assertEquals("Mama", a.s("name"))
        assertEquals(true, a.getValue("open").jsonPrimitive.boolean)
        assertEquals(false, a.getValue("me").jsonPrimitive.boolean)
        val p = json[1].jsonObject
        assertNull("Pseudonym: kein anderer Name", p["name"]?.takeIf { it is JsonPrimitive && it.isString })
        assertEquals(false, p.getValue("open").jsonPrimitive.boolean)
        val all = json[2].jsonObject
        assertEquals(true, all.getValue("me").jsonPrimitive.boolean)
        assertEquals(false, all.getValue("open").jsonPrimitive.boolean)
        assertNull(DesktopMentions.json(text, null, people) { false })
        // Eigene Nachricht: Darin bin ich nie gemeint, auch nicht mit „@alle“.
        val own = DesktopMentions.json(text, encoded, people, outgoing = true) { it == Mention.ALL }!!
        assertTrue(own.none { it.jsonObject.getValue("me").jsonPrimitive.boolean })
    }

    @Test
    fun sendTakesMentionsFromTheComputer() {
        val request = JsonObject(
            mapOf(
                "mentions" to kotlinx.serialization.json.JsonArray(
                    listOf(
                        JsonObject(mapOf("id" to JsonPrimitive("k"), "start" to JsonPrimitive(0), "length" to JsonPrimitive(5))),
                        JsonObject(mapOf("id" to JsonPrimitive(""), "start" to JsonPrimitive(0), "length" to JsonPrimitive(5))),
                        JsonObject(mapOf("id" to JsonPrimitive("x"), "start" to JsonPrimitive("a"), "length" to JsonPrimitive(5))),
                        JsonPrimitive("kaputt"),
                    ),
                ),
            ),
        )
        assertEquals(listOf(Mention("k", 0, 5)), DesktopMentions.parse(request))
        assertEquals(emptyList<Mention>(), DesktopMentions.parse(JsonObject(emptyMap())))
        // „send“, „edit“ und „schedule“ geben sie weiter; „mentionChat“ ist angebunden.
        assertTrue(api.contains("repo.sendText(chatOf(request), text, request.str(\"replyTo\"), mentions = DesktopMentions.parse(request))"))
        assertTrue(api.contains("repo.editMessage(messageOf(request), request.str(\"text\").orEmpty(), DesktopMentions.parse(request))"))
        assertTrue(api.contains("scheduler.schedule(chatOf(request), text, request.str(\"replyTo\"), at, DesktopMentions.parse(request))"))
        assertTrue(api.contains("DesktopMentions.CHAT -> mentionChat(request)"))
        val body = api.substringAfter("private suspend fun mentionChat(").substringBefore("\n    }\n")
        assertTrue("nur erwähnbare Mitglieder, nie anonyme oder ich", body.contains("it.openable && !it.me"))
        assertTrue(body.contains("withTimeoutOrNull(DesktopStories.CHAT_TIMEOUT_MS)"))
        assertTrue(body.indexOf("catch (e: kotlinx.coroutines.CancellationException)") in 0 until body.indexOf("catch (e: Exception)"))
    }

    @Test
    fun computerKnowsLevel21() {
        val compat = File("../desktop/src/renderer/phonecompat.js").readText()
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 21)
        assertEquals("mentionChat", Regex("""const LEVEL_21 = '([^']*)';""").find(compat)!!.groupValues[1])
        assertTrue(Regex("""\bmentions: 21,""").containsMatchIn(compat))
        val sim = File("../desktop/tools/phone-sim.js").readText()
        assertTrue(sim.contains("case 'mentionChat':"))
    }

    private fun JsonObject.s(key: String) = getValue(key).jsonPrimitive.content
}
