package eu.threedns.meshup.networks

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Nutzer im Netz suchen (Bridge-Link 1.21, search.v1, Vertrag link-1.21 §2): wann die App sucht, wie der Befehl aussieht, was
 * sie aus der Antwort nimmt und dass Treffer, die schon als Kontakt darüber stehen, nicht doppelt erscheinen.
 */
class NetSearchTest {

    private fun data(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test
    fun onlyWithTheFeatureAndTheCapOfTheNetwork() {
        val features = listOf("cmd.v1", "search.v1")
        assertTrue(NetSearch.available(features, """{"search":true,"block":true}"""))
        // WhatsApp: Die Bridge setzt search nicht (nur die Kontaktliste).
        assertFalse(NetSearch.available(features, """{"block":true,"contacts":true}"""))
        assertFalse(NetSearch.available(features, null))
        assertFalse(NetSearch.available(listOf("cmd.v1"), """{"search":true}"""))
        assertTrue(NetCaps.search("""{"search":true}"""))
        assertFalse(NetCaps.search("""{"search":false}"""))
    }

    @Test
    fun atLeastTwoCharacters() {
        assertNull(NetSearch.clean(null))
        assertNull(NetSearch.clean(""))
        assertNull(NetSearch.clean("  e  "))
        assertEquals("ev", NetSearch.clean(" ev "))
        assertEquals("Eva Maier", NetSearch.clean("Eva Maier"))
        assertEquals(NetSearch.MAX_QUERY, NetSearch.clean("x".repeat(500))!!.length)
        assertEquals(400L, NetSearch.DEBOUNCE_MS)
        assertEquals("""{"network":"telegram","query":"ev"}""", NetSearch.args("telegram", "ev").toString())
        assertEquals("search_users", NetSearch.CMD)
    }

    @Test
    fun hitsFromTheAnswer() {
        val hits = NetSearch.parse(
            data(
                """
                {"results":[
                  {"ghostId":"@telegram_4711:bridge.meshup.invalid","remoteId":"4711","name":"Eva","identifiers":["telegram:eva"],
                   "avatar":"mxc://bridge.meshup.invalid/eva","chatId":"!tgdm:bridge.meshup.invalid"},
                  {"ghostId":"@telegram_4712:bridge.meshup.invalid","remoteId":"4712","name":"","identifiers":["telegram:finnbot"],"isBot":true},
                  {"ghostId":"@telegram_4711:bridge.meshup.invalid","name":"Eva doppelt"},
                  {"ghostId":"@whatsapp_lid-1:bridge.meshup.invalid","name":"falsches Netz"},
                  {"ghostId":"@telegram_:bridge.meshup.invalid","name":"kaputt"},
                  {"ghostId":"@telegram_9:example.org","name":"fremder Server"},
                  {"ghostId":"@telegram_4713:bridge.meshup.invalid"},
                  {"name":"ohne ID"},
                  "kein Objekt"
                ]}
                """.trimIndent(),
            ),
            "telegram",
        )
        assertEquals(listOf("Eva", "telegram:finnbot"), hits.map { it.name })
        val eva = hits[0]
        assertEquals("@telegram_4711:bridge.meshup.invalid", eva.ghostId)
        assertEquals("4711", eva.remoteId)
        assertEquals("mxc://bridge.meshup.invalid/eva", eva.avatar)
        assertEquals("!tgdm:bridge.meshup.invalid", eva.chatId)
        assertFalse(eva.isBot)
        assertTrue(hits[1].isBot)
        assertNull(hits[1].chatId)
        assertNull(hits[1].avatar)
        // Ohne results bzw. ohne Antwort: nichts.
        assertEquals(emptyList<NetSearch.Hit>(), NetSearch.parse(data("""{"contacts":[]}"""), "telegram"))
        assertEquals(emptyList<NetSearch.Hit>(), NetSearch.parse(null, "telegram"))
    }

    @Test
    fun atMostFiftyHits() {
        val many = (1..80).joinToString(",") { """{"ghostId":"@discord_$it:bridge.meshup.invalid","name":"Nutzer $it"}""" }
        val hits = NetSearch.parse(data("""{"results":[$many]}"""), "discord")
        assertEquals(NetSearch.MAX_RESULTS, hits.size)
        assertEquals("Nutzer 1", hits.first().name)
    }

    @Test
    fun withoutContactsAlreadyListed() {
        val hits = NetSearch.parse(
            data("""{"results":[{"ghostId":"@telegram_1:bridge.meshup.invalid","name":"Anna"},{"ghostId":"@telegram_2:bridge.meshup.invalid","name":"Anton"}]}"""),
            "telegram",
        )
        assertEquals(listOf("Anton"), NetSearch.withoutKnown(hits, setOf("@telegram_1:bridge.meshup.invalid")).map { it.name })
        assertEquals(2, NetSearch.withoutKnown(hits, emptySet()).size)
    }

    @Test
    fun lineUnderTheName() {
        fun hit(vararg ids: String) = NetSearch.Hit("@telegram_1:bridge.meshup.invalid", null, "X", ids.toList(), null, false, null)
        assertEquals("+491701234567", NetSearch.line(hit("tel:+491701234567", "telegram:eva")))
        assertEquals("eva", NetSearch.line(hit("telegram:eva")))
        assertEquals("@carl:example.org", NetSearch.line(hit("matrix:u/carl:example.org")))
        assertEquals("eva@example.org", NetSearch.line(hit("mailto:eva@example.org")))
        assertEquals("plain", NetSearch.line(hit("plain")))
        assertNull(NetSearch.line(hit()))
    }
}
