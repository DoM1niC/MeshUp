package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 56: Gruppenanrufe ein/aus in MeshUp-Gruppen (Format 3 des Gruppenstands) – `callsOff` an „chats“, `calls`/`canCalls` in
 * groupSettings, „community“ settings mit `calls`. Die Seite des Computers prüft desktop/tools/mesh-community-e2e.js.
 */
class DesktopLevel56Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private fun request(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test
    fun level56() {
        assertTrue(DesktopProtocol.API_LEVEL >= 56)
        assertTrue(compat.contains("groupCalls: 56"))
        assertTrue(api.contains("\"calls\" to !conv.callsOff, \"canCalls\" to true"))
        assertTrue(api.contains("repo.setGroupCalls(target.id, it)"))
    }

    @Test
    fun groupFieldsCarryCallsOff() {
        val info = DesktopCommunities.MeshInfo(emptyMap(), emptySet(), emptySet())
        val group = ConversationEntity(id = "g", type = ConversationType.GROUP, createdAt = 1, lastActivity = 1)
        assertEquals(false, DesktopCommunities.meshGroupFields(group, info, admin = true).toMap()["callsOff"])
        assertEquals(true, DesktopCommunities.meshGroupFields(group.copy(callsOff = true), info, admin = false).toMap()["callsOff"])
    }

    @Test
    fun settingsFlagForCalls() {
        assertEquals(false, DesktopCommunities.flag(request("""{"action":"settings","chat":"g","calls":false}"""), "calls"))
        assertEquals(true, DesktopCommunities.flag(request("""{"action":"settings","chat":"g","calls":true}"""), "calls"))
        assertNull(DesktopCommunities.flag(request("""{"action":"settings","chat":"g","announce":true}"""), "calls"))
        // Zeichenketten zählen nicht.
        assertNull(DesktopCommunities.flag(request("""{"action":"settings","chat":"g","calls":"false"}"""), "calls"))
    }
}
