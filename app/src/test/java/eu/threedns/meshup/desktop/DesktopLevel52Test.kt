package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.networks.NetGroupInvites
import eu.threedns.meshup.share.ChatFixtures
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 52: WhatsApp-Erweiterungen aus Bridge-Link 1.28 am Computer ([DesktopNetInvites]) – Einladung als Karte (`netInvite`),
 * „joinInvite“, netCaps `joinInvite`/`inviteLinks`, Einmal-Ansicht nur am Handy (`viewOnceElsewhere`) und `threadReplies` an
 * Netz-Chats. Die Seite des Computers prüfen desktop/test/netinvite.test.js und tools/netinvite-e2e.js.
 */
class DesktopLevel52Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private val invite = NetGroupInvites.Invite(jid = "1@g.us", code = "c", expiresAt = 2_000, name = "Wandergruppe", inviter = "a@lid", caption = "Hallo")

    private fun msg(outgoing: Boolean = false, netInvite: String? = NetGroupInvites.encode(invite), elsewhere: Boolean = false, deleted: Boolean = false) = MessageEntity(
        id = "\$m", conversationId = "c", senderKey = "x:1:whatsapp:@a", outgoing = outgoing, kind = MessageKind.TEXT, text = "Einladung",
        mediaPath = "/bild.jpg", timestamp = 1, sentAt = 1, netInvite = netInvite, netViewOnceElsewhere = elsewhere, deleted = deleted,
    )

    @Test
    fun level52() {
        assertTrue(DesktopProtocol.API_LEVEL >= 52)
        assertEquals(52, DesktopNetInvites.API)
        assertTrue(compat.contains("netInvites: 52"))
        assertTrue(api.contains("DesktopNetInvites.JOIN -> joinInvite(request)"))
        assertTrue(api.contains("*DesktopNetInvites.messageFields(m, now),"))
    }

    @Test
    fun inviteFields() {
        val f = DesktopNetInvites.messageFields(msg(), now = 1_000).toMap()
        val inv = f["netInvite"] as JsonObject
        assertEquals("Wandergruppe", inv["name"]!!.jsonPrimitive.content)
        assertEquals("Hallo", inv["caption"]!!.jsonPrimitive.content)
        assertEquals(2_000L, inv["expiresAt"]!!.jsonPrimitive.content.toLong())
        assertEquals(JsonPrimitive(true), inv["joinable"])
        assertEquals(JsonPrimitive(false), inv["expired"])
        assertEquals(JsonPrimitive(true), inv["image"])
        assertNull(f["viewOnceElsewhere"])
        // Abgelaufen bzw. eigene: nicht beitretbar.
        assertEquals(JsonPrimitive(false), (DesktopNetInvites.messageFields(msg(), now = 3_000).toMap()["netInvite"] as JsonObject)["joinable"])
        assertEquals(JsonPrimitive(false), (DesktopNetInvites.messageFields(msg(outgoing = true), now = 1_000).toMap()["netInvite"] as JsonObject)["joinable"])
        // Gelöscht bzw. ohne Einladung: nichts.
        assertNull(DesktopNetInvites.messageFields(msg(deleted = true), now = 1).toMap()["netInvite"])
        assertNull(DesktopNetInvites.messageFields(msg(netInvite = null), now = 1).toMap()["netInvite"])
    }

    @Test
    fun viewOnceElsewhereAndCaps() {
        assertEquals(true, DesktopNetInvites.messageFields(msg(netInvite = null, elsewhere = true), now = 1).toMap()["viewOnceElsewhere"])
        assertNull(DesktopNetInvites.messageFields(msg(netInvite = null, elsewhere = true, deleted = true), now = 1).toMap()["viewOnceElsewhere"])
        assertEquals(mapOf("joinInvite" to JsonPrimitive(false)), DesktopNetInvites.capsFields(false, listOf("https://chat.whatsapp.com/")))
        val caps = DesktopNetInvites.capsFields(true, listOf("https://chat.whatsapp.com/"))
        assertEquals(JsonArray(listOf(JsonPrimitive("https://chat.whatsapp.com/"))), caps["inviteLinks"])
        assertEquals(setOf("joinInvite"), DesktopNetInvites.capsFields(true, emptyList()).keys)
        assertEquals("!x", DesktopNetInvites.result("!x")["chat"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive(true), DesktopNetInvites.result(null)["pending"])
    }

    @Test
    fun threadRepliesAtTheChat() {
        val group = ChatFixtures.netGroup("g", 0, "G").conversation
        val cag = group.copy(netReadOnly = true, netSendRole = "admin", netThreadReplies = true)
        assertEquals(true, DesktopWriteAccess.chatFields(cag, true).toMap()["threadReplies"])
        assertNull(DesktopWriteAccess.chatFields(cag.copy(netThreadReplies = false), true).toMap()["threadReplies"])
        assertNull(DesktopWriteAccess.chatFields(group.copy(netReadOnly = false, netThreadReplies = true), true).toMap()["threadReplies"])
    }
}
