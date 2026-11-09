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
 * Stufe 53: Lücken bei Listen und Communitys – „chatListOrder“ ([DesktopChatLists]), Community löschen, Mitglieder entfernen,
 * Bilder nicht beigetretener Gruppen ([DesktopCommunities]). Die Seite des Computers prüfen die Tests in desktop/test und die E2E
 * lists-e2e.js, community-e2e.js, mesh-community-e2e.js.
 */
class DesktopLevel53Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private fun request(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test
    fun level53() {
        assertTrue(DesktopProtocol.API_LEVEL >= 53)
        assertEquals(53, DesktopChatLists.ORDER_API)
        assertEquals(53, DesktopCommunities.API_GAPS)
        listOf("chatListOrder: 53", "communityDissolve: 53", "communityRemove: 53", "communityGroupAvatars: 53").forEach { assertTrue(it, compat.contains(it)) }
        assertTrue(api.contains("DesktopChatLists.ORDER ->"))
        assertTrue(api.contains("DesktopCommunities.DISSOLVE ->"))
        assertTrue(api.contains("DesktopCommunities.REMOVE_MEMBER ->"))
    }

    @Test
    fun orderRequest() {
        val a = "0b8a9c1e-1111-4222-8333-944445555666"
        val b = "1b8a9c1e-1111-4222-8333-944445555666"
        assertEquals(listOf(b, a), DesktopChatLists.order(request("""{"lists":["$b","$a"]}""")))
        assertEquals(emptyList<String>(), DesktopChatLists.order(request("""{"lists":[]}""")))
        assertNull(DesktopChatLists.order(request("""{"lists":["keine-uuid"]}""")))
        assertNull(DesktopChatLists.order(request("""{"list":"$a"}""")))
    }

    @Test
    fun newCommunityActionsOnlyForNewComputers() {
        listOf("dissolve", "dismiss", "removeInfo", "removeMember").forEach { assertEquals(it, DesktopCommunities.action(request("""{"action":"$it"}"""))) }
        assertTrue(DesktopCommunities.membersAction(DesktopCommunities.REMOVE_MEMBER))
        assertFalse(DesktopCommunities.wantedGaps(52))
        assertTrue(DesktopCommunities.wantedGaps(53))
    }

    @Test
    fun dissolvedCommunityInChats() {
        val c = ConversationEntity(id = "c0ffee00-0000-8000-8000-000000000001", type = ConversationType.COMMUNITY, createdAt = 0, lastActivity = 0, title = "Verein")
        val info = DesktopCommunities.MeshInfo(emptyMap(), emptySet(), adminOf = setOf(c.id))
        val alive = DesktopCommunities.meshCommunityFields(c, info).toMap()
        assertNull(alive["dissolved"])
        assertEquals(true, alive["selfAdmin"])
        val gone = DesktopCommunities.meshCommunityFields(c.copy(active = false), info).toMap()
        assertEquals(true, gone["dissolved"])
        assertEquals("aufgelöst: niemand verwaltet mehr", false, gone["selfAdmin"])
    }
}
