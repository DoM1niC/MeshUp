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
 * Stufe 55: Netz-Chips in der Reihenfolge der Filter-Chips ([DesktopChatLists], devices.ChatFilterOrder) – `filters` nennt sie
 * mit `@net:<Netz>`, „chatFilterOrder“ und „chatFilterHide“ nehmen sie an. Die Seite des Computers prüfen
 * desktop/test/chatlist.test.js und die E2E tools/lists-e2e.js (Stufe 54 und 55).
 */
class DesktopLevel55Test {
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private fun request(s: String) = Json.parseToJsonElement(s).jsonObject
    private val family = "0b8a9c1e-1111-4222-8333-944445555666"

    @Test
    fun level55() {
        assertTrue(DesktopProtocol.API_LEVEL >= 55)
        assertEquals(55, DesktopChatLists.NETS_API)
        assertTrue(compat.contains("chatNetFilters: 55"))
        assertEquals(DesktopProtocol.API_LEVEL, Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt())
    }

    @Test
    fun filtersNameNetworksInOrderAndHidden() {
        val json = DesktopChatLists.filtersJson(
            listOf("@net:whatsapp", ChatFilterOrder.UNREAD, family, ChatFilterOrder.GROUPS, "@net:signal"),
            setOf("@net:signal", ChatFilterOrder.GROUPS, "@net:matrix", family),
        )
        assertEquals(listOf("@net:whatsapp", "@unread", family, "@groups", "@net:signal"), (json["order"] as JsonArray).map { it.jsonPrimitive.content })
        // Eingebaute in fester Reihenfolge, dann Netze nach Namen; Listen nie.
        assertEquals(listOf("@groups", "@net:matrix", "@net:signal"), (json["hidden"] as JsonArray).map { it.jsonPrimitive.content })
    }

    @Test
    fun orderAndHideTakeNetworks() {
        assertEquals(
            listOf("@net:signal", family, "@unread"),
            DesktopChatLists.filterOrder(request("""{"order":["@net:signal","$family","@unread"]}""")),
        )
        assertNull(DesktopChatLists.filterOrder(request("""{"order":["@net:Signal"]}""")))
        assertNull(DesktopChatLists.filterOrder(request("""{"order":["@net:"]}""")))
        assertEquals("@net:whatsapp" to true, DesktopChatLists.filterHide(request("""{"filter":"@net:whatsapp","hidden":true}""")))
        assertEquals("@net:whatsapp" to false, DesktopChatLists.filterHide(request("""{"filter":"@net:whatsapp","hidden":false}""")))
        assertNull(DesktopChatLists.filterHide(request("""{"filter":"@net:what sapp","hidden":true}""")))
        // Eigene Listen löscht man weiterhin – ausblenden geht nur bei eingebauten und Netzen.
        assertNull(DesktopChatLists.filterHide(request("""{"filter":"$family","hidden":true}""")))
        // Viele Netze passen in die Reihenfolge, Unsinnig-Langes nicht.
        val many = (0 until ChatFilterOrder.MAX_NETWORKS).joinToString(",") { "\"@net:n$it\"" }
        assertEquals(ChatFilterOrder.MAX_NETWORKS, DesktopChatLists.filterOrder(request("""{"order":[$many]}"""))!!.size)
        val tooMany = (0 until 2000).joinToString(",") { "\"@net:n$it\"" }
        assertNull(DesktopChatLists.filterOrder(request("""{"order":[$tooMany]}""")))
    }
}
