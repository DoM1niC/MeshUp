package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 46: Communitys am Computer ([DesktopCommunities], community.v1) – Spaces in „chats“ nur für neue Computer, Felder an
 * Netz-Chats, die Anfrage „community“ und ihre Teile. Die Seite des Computers prüfen desktop/test/communities.test.js und
 * desktop/tools/community-e2e.js.
 */
class DesktopLevel46Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private fun request(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test
    fun level46() {
        assertTrue(DesktopProtocol.API_LEVEL >= 46)
        assertEquals(46, DesktopCommunities.API)
        assertEquals("community", DesktopCommunities.REQUEST)
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 46)
        assertTrue(compat.contains("communities: 46"))
        assertTrue(api.contains("DesktopCommunities.REQUEST -> community(session, request)"))
        assertTrue(api.contains("*DesktopCommunities.chatFields(c, network)"))
        assertTrue(api.contains("DesktopCommunities.wanted(session.remoteApiLevel)"))
        // Die Bridge braucht bis 60 s – die Antwort kommt vor dem Zeitlimit des Computers (20 s), sonst mit pending.
        assertTrue(DesktopCommunities.WAIT_MS < 20_000)
        assertTrue(api.contains("communityWait("))
    }

    @Test
    fun spacesOnlyForNewComputers() {
        assertFalse(DesktopCommunities.wanted(null))
        assertFalse(DesktopCommunities.wanted(45))
        assertTrue(DesktopCommunities.wanted(46))
        val space = ConversationEntity(id = "x:bbbbbbbb:s", type = ConversationType.NETWORK, createdAt = 0, lastActivity = 0, netKind = "space", title = "Verein")
        val row = DesktopCommunities.spaceRow(space)
        assertEquals(space, row.conversation)
        assertNull(row.lastKind)
    }

    @Test
    fun chatFields() {
        val g = ConversationEntity(
            id = "x:bbbbbbbb:g", type = ConversationType.NETWORK, createdAt = 0, lastActivity = 0, netKind = "group", parentId = "x:bbbbbbbb:s",
            netAnnounce = true, netLocked = true, netSelfAdmin = true, netTopic = "Infos",
        )
        val f = DesktopCommunities.chatFields(g, network = true).toMap()
        assertEquals("x:bbbbbbbb:s", f["parent"])
        assertEquals(true, f["announce"])
        assertEquals(true, f["locked"])
        assertEquals(false, f["defaultSub"])
        assertEquals(true, f["selfAdmin"])
        assertEquals("Infos", f["topic"])
        assertEquals(true, DesktopCommunities.chatFields(g.copy(netDefaultSub = true), true).toMap()["defaultSub"])
        // MeshUp-Chats: alles leer.
        assertTrue(DesktopCommunities.chatFields(g.copy(type = ConversationType.GROUP), network = false).all { it.second == null })
    }

    @Test
    fun requests() {
        assertEquals("create", DesktopCommunities.action(request("""{"t":"community","action":"create"}""")))
        assertEquals("createGroup", DesktopCommunities.action(request("""{"action":"createGroup"}""")))
        assertNull(DesktopCommunities.action(request("""{"action":"löschen"}""")))
        assertNull(DesktopCommunities.action(request("""{}""")))
        assertEquals(true, DesktopCommunities.flag(request("""{"announce":true}"""), "announce"))
        assertEquals(false, DesktopCommunities.flag(request("""{"locked":false}"""), "locked"))
        assertNull(DesktopCommunities.flag(request("""{"locked":"ja"}"""), "locked"))
        assertNull(DesktopCommunities.flag(request("""{}"""), "announce"))
        assertEquals(listOf("x:b:whatsapp:1", "x:b:whatsapp:2"), DesktopCommunities.members(request("""{"members":["x:b:whatsapp:1","x:b:whatsapp:2","x:b:whatsapp:1","kaputt"]}""")))
        assertEquals(emptyList<String>(), DesktopCommunities.members(request("""{}""")))
        assertNull(DesktopCommunities.members(request("""{"members":"x"}""")))
    }
}
