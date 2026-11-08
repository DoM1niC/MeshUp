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
 * Stufe 47: MeshUp-Communitys am Computer ([DesktopCommunities], data.MeshCommunities) – Communitys und ihre Felder in „chats“
 * nur für neue Computer, MeshUp-Zweig der Anfrage „community“ (invite, inviteReset, leave). Die Seite des Computers prüfen
 * desktop/test/communities.test.js und desktop/tools/mesh-community-e2e.js.
 */
class DesktopLevel47Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private fun request(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test
    fun level47() {
        assertTrue(DesktopProtocol.API_LEVEL >= 47)
        assertEquals(47, DesktopCommunities.API_MESH)
        assertTrue(compat.contains("meshCommunities: 47"))
        assertTrue(api.contains("meshCommunity(session, request)?.let { return it }"))
        assertTrue(api.contains("DesktopCommunities.wantedMesh(session.remoteApiLevel)"))
        assertTrue(api.contains("\"communityCmds\""))
    }

    @Test
    fun onlyForNewComputers() {
        assertFalse(DesktopCommunities.wantedMesh(null))
        assertFalse(DesktopCommunities.wantedMesh(46))
        assertTrue(DesktopCommunities.wantedMesh(47))
    }

    @Test
    fun newActions() {
        listOf("invite", "inviteReset", "leave").forEach { assertEquals(it, DesktopCommunities.action(request("""{"action":"$it"}"""))) }
        assertNull(DesktopCommunities.action(request("""{"action":"delete"}""")))
    }

    @Test
    fun communityAndGroupFields() {
        val c = ConversationEntity(id = "c0ffee00-0000-8000-8000-000000000001", type = ConversationType.COMMUNITY, createdAt = 0, lastActivity = 0, title = "Verein", description = "Infos")
        val info = DesktopCommunities.MeshInfo(
            communityOf = mapOf("a0000000-0000-8000-8000-000000000001" to c.id, "a0000000-0000-8000-8000-000000000002" to c.id),
            announcements = setOf("a0000000-0000-8000-8000-000000000001"),
            adminOf = setOf(c.id),
        )
        val cf = DesktopCommunities.meshCommunityFields(c, info).toMap()
        assertEquals(true, cf["community"])
        assertEquals(true, cf["selfAdmin"])
        assertEquals("Infos", cf["topic"])
        val ann = ConversationEntity(id = "a0000000-0000-8000-8000-000000000001", type = ConversationType.GROUP, createdAt = 0, lastActivity = 0, parentId = c.id, announce = true)
        val af = DesktopCommunities.meshGroupFields(ann, info, admin = false).toMap()
        assertEquals(c.id, af["parent"])
        assertEquals(true, af["announce"])
        assertEquals(true, af["defaultSub"])
        assertEquals(false, af["selfAdmin"])
        // Eine Gruppe, die eine Community nur behauptet (die Community nennt sie nicht): ohne parent.
        val stray = ConversationEntity(id = "a0000000-0000-8000-8000-000000000009", type = ConversationType.GROUP, createdAt = 0, lastActivity = 0, parentId = c.id)
        assertNull(DesktopCommunities.meshGroupFields(stray, info, admin = true).toMap()["parent"])
        assertEquals(false, DesktopCommunities.meshGroupFields(stray, info, admin = true).toMap()["defaultSub"])
    }
}
