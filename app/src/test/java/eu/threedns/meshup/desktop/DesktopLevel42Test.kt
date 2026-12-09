package eu.threedns.meshup.desktop

import eu.threedns.meshup.R
import eu.threedns.meshup.networks.NetBlock
import eu.threedns.meshup.networks.NetCaps
import eu.threedns.meshup.networks.NetSearch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Stufe 42: Kontakte im Netz blockieren und Nutzer im Netz suchen am Computer ([DesktopNetBlock], Bridge-Link 1.21) – Felder an
 * Chats, die Anfragen „netBlock“ und „netSearch“ und dass „startTarget“ nur genannte Treffer annimmt. Die Seite des Computers
 * prüft desktop/test/netblock.test.js.
 */
class DesktopLevel42Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private fun request(s: String) = Json.parseToJsonElement(s).jsonObject

    private val telegram = NetBlock.options(true, """{"block":true,"blockSpam":true,"search":true}""", dm = true, blocked = false, chat = NetCaps.parse("""{"reply":2}"""))
    private val whatsappBlocked = NetBlock.options(true, """{"block":true}""", dm = true, blocked = true, chat = NetCaps.parse("""{"reply":2}"""))
    private val fixed = NetBlock.options(true, """{"block":true}""", dm = true, blocked = true, chat = NetCaps.parse("""{"no_unblock":true}"""))

    private val eva = NetSearch.Hit("@telegram_4711:bridge.meshup.invalid", "4711", "Eva", listOf("telegram:eva"), "mxc://x/eva", false, null)

    @Test
    fun level42() {
        assertTrue(DesktopProtocol.API_LEVEL >= 42)
        assertEquals(42, DesktopNetBlock.API)
        assertEquals("netBlock", DesktopNetBlock.BLOCK)
        assertEquals("netSearch", DesktopNetBlock.SEARCH)
        // Die Antwort kommt vor dem Zeitlimit des Computers (20 s, desktop/src/shared/link.js).
        assertTrue(DesktopNetBlock.WAIT_MS < 20_000)
        assertTrue(DesktopNetBlock.SEARCH_WAIT_MS < 20_000)
        assertEquals("NET_SETTING", DesktopApi.ERROR_CODES[R.string.desktop_error_net_setting])
        // Beide Anfragen gehen an DesktopNetBlock, Chats tragen netBlocked, startTarget nimmt Treffer an.
        assertTrue(api.contains("DesktopNetBlock.BLOCK -> netBlock(request)"))
        assertTrue(api.contains("DesktopNetBlock.SEARCH -> netSearch(session, request)"))
        assertTrue(api.contains("\"netBlocked\" to (if (network && !group) c.netBlocked else null)"))
        assertTrue(api.contains("netSearches.offered(id)"))
    }

    @Test
    fun capsFieldsForTheComputer() {
        assertEquals(mapOf("block" to true, "blockSpam" to true, "noUnblock" to false), DesktopNetBlock.capsFields(telegram, NetCaps.parse("""{"reply":2}""")))
        assertEquals(mapOf("block" to true, "blockSpam" to false, "noUnblock" to true), DesktopNetBlock.capsFields(fixed, NetCaps.parse("""{"no_unblock":true}""")))
        assertEquals(mapOf("block" to false, "blockSpam" to false, "noUnblock" to false), DesktopNetBlock.capsFields(NetBlock.Options.NONE, NetCaps.DEFAULT))
    }

    @Test
    fun blockRequestsAreChecked() {
        assertEquals(DesktopNetBlock.Request(block = true, reportSpam = true), DesktopNetBlock.request(request("""{"chat":"x:1","block":true,"reportSpam":true}""")))
        assertEquals(DesktopNetBlock.Request(block = false, reportSpam = false), DesktopNetBlock.request(request("""{"chat":"x:1","block":false,"reportSpam":true}""")))
        assertNull(DesktopNetBlock.request(request("""{"chat":"x:1"}""")))
        assertNull(DesktopNetBlock.request(request("""{"chat":"x:1","block":"ja"}""")))
        assertTrue(DesktopNetBlock.allowed(telegram, DesktopNetBlock.Request(true, reportSpam = true)))
        // WhatsApp meldet nicht; freigeben geht, solange der Chat kein no_unblock meldet.
        assertFalse(DesktopNetBlock.allowed(whatsappBlocked, DesktopNetBlock.Request(true, reportSpam = true)))
        assertTrue(DesktopNetBlock.allowed(whatsappBlocked, DesktopNetBlock.Request(false, reportSpam = false)))
        assertFalse(DesktopNetBlock.allowed(fixed, DesktopNetBlock.Request(false, reportSpam = false)))
        assertFalse(DesktopNetBlock.allowed(NetBlock.Options.NONE, DesktopNetBlock.Request(true, reportSpam = false)))
    }

    @Test
    fun searchHitsLookLikeForwardTargets() {
        val t = DesktopNetBlock.target("x:abcd1234:telegram:4711", eva, "Telegram", "av1", hasChat = false)
        assertEquals(listOf("id", "title", "subtitle", "avatarId", "group", "broadcast", "netLabel", "favorite", "newChat", "bot"), t.keys.toList())
        assertEquals("Eva", t["title"]!!.jsonPrimitive.content)
        assertEquals("eva", t["subtitle"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive(true), t["newChat"])
        assertEquals(JsonPrimitive(false), t["bot"])
        assertEquals(JsonPrimitive(false), DesktopNetBlock.target("x:abcd1234:tgdm", eva, "Telegram", null, hasChat = true)["newChat"])
        val entry = netSearchEntry("telegram", "Telegram", listOf(t), loading = false, error = null)
        assertEquals(listOf("network", "label", "targets"), entry.keys.toList())
        assertEquals(JsonPrimitive(true), netSearchEntry("telegram", "Telegram", emptyList(), loading = true, error = null)["loading"])
        assertEquals(JsonPrimitive("Telegram-Bridge antwortet nicht"), netSearchEntry("telegram", "Telegram", emptyList(), false, "Telegram-Bridge antwortet nicht")["error"])
        // network der Anfrage: ID oder Name, ohne = alle.
        assertTrue(DesktopNetBlock.wanted(request("""{"query":"ev"}"""), "telegram", "Telegram"))
        assertTrue(DesktopNetBlock.wanted(request("""{"query":"ev","network":"telegram"}"""), "telegram", "Telegram"))
        assertTrue(DesktopNetBlock.wanted(request("""{"query":"ev","network":"Telegram"}"""), "telegram", "Telegram"))
        assertFalse(DesktopNetBlock.wanted(request("""{"query":"ev","network":"discord"}"""), "telegram", "Telegram"))
    }

    @Test
    fun searchesRunOnceAndStayAWhile() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var now = 1_000L
        val s = DesktopNetSearch(scope) { now }
        val calls = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        // Die Bridge braucht länger als die Wartezeit: erst „läuft noch“, beim nächsten Fragen das Ergebnis – ohne zweite Suche.
        val run: suspend () -> Result<List<NetSearch.Hit>> = {
            calls.incrementAndGet()
            gate.await()
            Result.success(listOf(eva))
        }
        assertNull(s.search("b", "telegram", "ev", 50, run))
        gate.complete(Unit)
        assertEquals(listOf(eva), s.search("b", "telegram", "ev", 1_000, run)!!.getOrThrow())
        assertEquals(1, calls.get())
        // Nach KEEP_MS fragt sie neu.
        now += DesktopNetSearch.KEEP_MS + 1
        assertNotNull(s.search("b", "telegram", "ev", 1_000, run))
        assertEquals(2, calls.get())
        // Fehlschläge gelten nur kurz.
        val failing: suspend () -> Result<List<NetSearch.Hit>> = {
            calls.incrementAndGet()
            Result.failure(IllegalStateException("Telegram-Bridge antwortet nicht"))
        }
        assertTrue(s.search("b", "telegram", "eva", 1_000, failing)!!.isFailure)
        assertTrue(s.search("b", "telegram", "eva", 1_000, failing)!!.isFailure)
        assertEquals(3, calls.get())
        now += DesktopNetSearch.FAIL_MS + 1
        s.search("b", "telegram", "eva", 1_000, failing)
        assertEquals(4, calls.get())
        scope.cancel()
    }

    @Test
    fun onlyOfferedHitsAreStartable() {
        var now = 0L
        val s = DesktopNetSearch(CoroutineScope(Dispatchers.Unconfined)) { now }
        assertNull(s.offered("x:abcd1234:telegram:4711"))
        s.offer("x:abcd1234:telegram:4711", "bridge", "telegram", eva)
        assertEquals(eva, s.offered("x:abcd1234:telegram:4711")!!.hit)
        assertEquals("telegram", s.offered("x:abcd1234:telegram:4711")!!.network)
        now += DesktopNetSearch.OFFER_MS + 1
        assertNull(s.offered("x:abcd1234:telegram:4711"))
        // Höchstens MAX_OFFERED – die ältesten fallen weg.
        repeat(DesktopNetSearch.MAX_OFFERED + 10) { s.offer("x:$it", "bridge", "telegram", eva) }
        assertNull(s.offered("x:0"))
        assertNotNull(s.offered("x:${DesktopNetSearch.MAX_OFFERED + 9}"))
    }
}
