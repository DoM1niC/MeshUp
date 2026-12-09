package eu.threedns.meshup.desktop

import eu.threedns.meshup.devices.ChatFilterOrder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 54: alle Filter-Chips sortierbar wie bei WhatsApp ([DesktopChatLists], devices.ChatFilterOrder) – `filters` an „chatLists“
 * und am Ereignis, „chatFilterOrder“ und „chatFilterHide“. Die Seite des Computers prüfen desktop/test/chatlist.test.js und die
 * E2E tools/lists-e2e.js (Stufe 53 und 54).
 */
class DesktopLevel54Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private fun request(s: String) = Json.parseToJsonElement(s).jsonObject
    private val family = "0b8a9c1e-1111-4222-8333-944445555666"

    @Test
    fun level54() {
        assertTrue(DesktopProtocol.API_LEVEL >= 54)
        assertEquals(54, DesktopChatLists.FILTERS_API)
        listOf("chatFilters: 54", "chatFilterOrder chatFilterHide").forEach { assertTrue(it, compat.contains(it)) }
        assertTrue(api.contains("DesktopChatLists.FILTER_ORDER ->"))
        assertTrue(api.contains("DesktopChatLists.FILTER_HIDE ->"))
        // Antwort und Ereignis tragen `filters`.
        assertTrue(api.contains("\"filters\" to chatFiltersJson()"))
        assertTrue(api.contains("\"filters\" to f"))
    }

    @Test
    fun filtersForTheComputer() {
        val json = DesktopChatLists.filtersJson(
            listOf(family, ChatFilterOrder.UNREAD, ChatFilterOrder.FAVORITES, ChatFilterOrder.GROUPS),
            setOf(ChatFilterOrder.GROUPS, ChatFilterOrder.UNREAD, family),
        )
        assertEquals(listOf(family, "@unread", "@favorites", "@groups"), (json["order"] as JsonArray).map { it.jsonPrimitive.content })
        // Nur eingebaute, in ihrer festen Reihenfolge.
        assertEquals(listOf("@unread", "@groups"), (json["hidden"] as JsonArray).map { it.jsonPrimitive.content })
    }

    @Test
    fun orderAndHideRequests() {
        assertEquals(listOf(family, "@unread", "@groups"), DesktopChatLists.filterOrder(request("""{"order":["$family","@unread","@groups"]}""")))
        assertEquals(emptyList<String>(), DesktopChatLists.filterOrder(request("""{"order":[]}""")))
        assertNull(DesktopChatLists.filterOrder(request("""{"order":["@archiv"]}""")))
        assertNull(DesktopChatLists.filterOrder(request("""{"order":["list:$family"]}""")))
        assertNull(DesktopChatLists.filterOrder(request("""{"lists":["$family"]}""")))
        assertEquals("@groups" to true, DesktopChatLists.filterHide(request("""{"filter":"@groups","hidden":true}""")))
        assertEquals("@unread" to false, DesktopChatLists.filterHide(request("""{"filter":"@unread","hidden":false}""")))
        // Eigene Listen löscht man – ausblenden geht nur bei eingebauten.
        assertNull(DesktopChatLists.filterHide(request("""{"filter":"$family","hidden":true}""")))
        assertNull(DesktopChatLists.filterHide(request("""{"filter":"@groups"}""")))
        // Stufe 53 bleibt: „chatListOrder“ nimmt weiter nur IDs von Listen.
        assertNull(DesktopChatLists.order(request("""{"lists":["@unread"]}""")))
    }
}
