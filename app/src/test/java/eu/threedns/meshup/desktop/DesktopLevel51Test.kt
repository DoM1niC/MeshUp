package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.CommunityInviteEntity
import eu.threedns.meshup.data.db.CommunityInviteState
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 51: Einladungen zu Communitys am Computer ([DesktopCommunityInvites], data.CommunityInvites) – Ereignis
 * „communityInvites“, „community“ invites, inviteAnswer und inviteRevoke. Die Seite des Computers prüfen
 * desktop/test/communities.test.js und tools/mesh-community-e2e.js.
 */
class DesktopLevel51Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val bridge = File("src/main/java/eu/threedns/meshup/desktop/DesktopBridge.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()

    private fun row(id: String, state: Int = CommunityInviteState.OPEN, network: String? = null, avatar: String? = null) = CommunityInviteEntity(
        id = id, communityId = "c-$id", outgoing = false, peerKey = if (network == null) "ab".repeat(32) else "", peerName = "Anna",
        name = "Sportverein", description = "Verein", avatarPath = avatar, members = 12, network = network, state = state,
        sentAt = 1, until = 0, updatedAt = 1,
    )

    @Test
    fun level51() {
        assertTrue(DesktopProtocol.API_LEVEL >= 51)
        assertEquals(51, DesktopCommunityInvites.API)
        assertTrue(compat.contains("communityInvites: 51"))
        assertTrue(api.contains("communityInvites(session, request)?.let { return it }"))
        assertTrue(bridge.contains("DesktopCommunityInvites.eventWanted(remoteApi)) launch { api.pushCommunityInvites(this@DesktopSession) }"))
        assertTrue(!DesktopCommunityInvites.eventWanted(50) && DesktopCommunityInvites.eventWanted(51) && !DesktopCommunityInvites.eventWanted(null))
    }

    @Test
    fun actionsAndAnswers() {
        fun req(action: String) = buildJsonObject { put("action", action) }
        assertEquals("inviteAnswer", DesktopCommunityInvites.action(req("inviteAnswer")))
        assertEquals("inviteRevoke", DesktopCommunityInvites.action(req("inviteRevoke")))
        assertEquals("invites", DesktopCommunityInvites.action(req("invites")))
        // „invite“ (Community-Link, Stufe 47) gehört nicht hierher.
        assertNull(DesktopCommunityInvites.action(req("invite")))
        assertEquals(true, DesktopCommunityInvites.accept(buildJsonObject { put("accept", true) }))
        assertEquals(false, DesktopCommunityInvites.accept(buildJsonObject { put("accept", false) }))
        assertNull(DesktopCommunityInvites.accept(buildJsonObject { put("accept", "true") }))
        assertNull(DesktopCommunityInvites.accept(JsonObject(emptyMap())))
    }

    @Test
    fun jsonLikeTheTab() {
        val list = DesktopCommunityInvites.json(
            listOf(row("a", avatar = "/x.jpg"), row("b", state = CommunityInviteState.ACCEPTED, network = "matrix")),
            nameOf = { it.peerName },
            avatarId = { path -> path?.let { "av1" } },
        )
        val a = list[0].jsonObject
        assertEquals("a", a["id"]!!.jsonPrimitive.content)
        assertEquals("c-a", a["community"]!!.jsonPrimitive.content)
        assertEquals("open", a["state"]!!.jsonPrimitive.content)
        assertEquals("av1", a["avatarId"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive(12), a["members"])
        assertEquals(JsonNull, a["network"])
        assertEquals("Anna", a["fromName"]!!.jsonPrimitive.content)
        val b = list[1].jsonObject
        assertEquals("accepted", b["state"]!!.jsonPrimitive.content)
        assertEquals("matrix", b["network"]!!.jsonPrimitive.content)
        // Ohne Einladenden laut Bridge: from fehlt (null).
        assertEquals(JsonNull, b["from"])
        assertEquals(JsonNull, b["avatarId"])
    }
}
