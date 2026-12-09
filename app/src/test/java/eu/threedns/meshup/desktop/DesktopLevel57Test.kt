package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.networks.NetCommunity
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 57: Suche in den Communitys am Computer – `groupNames` (Gruppen, in denen ich nicht bin) an MeshUp-Communitys, „search“
 * mit `communities: true`. Die Seite des Computers prüft desktop/tools/mesh-community-e2e.js.
 */
class DesktopLevel57Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()

    @Test
    fun level57() {
        assertTrue(DesktopProtocol.API_LEVEL >= 57)
        assertTrue(compat.contains("communitySearch: 57"))
        assertTrue(api.contains("request.bool(\"communities\") == true"))
        assertTrue(DesktopCommunities.wantedSearch(57))
        assertFalse(DesktopCommunities.wantedSearch(56))
        assertFalse(DesktopCommunities.wantedSearch(null))
    }

    @Test
    fun groupNamesOnlyWithUnjoined() {
        val community = ConversationEntity(id = "c", type = ConversationType.COMMUNITY, title = "Lauftreff", createdAt = 1, lastActivity = 1)
        val group = NetCommunity.RemoteGroup("g2", null, "Intervalltraining", defaultSub = false, joined = false)
        val info = DesktopCommunities.MeshInfo(emptyMap(), emptySet(), emptySet(), unjoined = mapOf("c" to listOf(group)))
        val names = DesktopCommunities.meshCommunityFields(community, info).toMap()["groupNames"] as JsonArray
        assertEquals("g2", names[0].jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals("Intervalltraining", names[0].jsonObject["name"]!!.jsonPrimitive.content)
        // Ohne (ältere Computer bzw. alle beigetreten): kein Feld.
        assertNull(DesktopCommunities.meshCommunityFields(community, DesktopCommunities.MeshInfo.NONE).toMap()["groupNames"])
    }
}
