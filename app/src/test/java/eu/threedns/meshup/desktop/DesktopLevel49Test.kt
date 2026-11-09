package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.share.ChatFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 49: Schreibrechte in Netz-Chats ([DesktopWriteAccess], networks.NetWriteAccess, Bridge-Link 1.25) – „chats“ trägt an
 * Netz-Chats readOnly und den Hinweis wie in der App, an anderen Chats nichts. Die Seite des Computers prüfen
 * desktop/test/writeaccess.test.js und tools/readonly-e2e.js.
 */
class DesktopLevel49Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private val group = ChatFixtures.netGroup("g", 0, "G").conversation

    private fun fields(c: eu.threedns.meshup.data.db.ConversationEntity, network: Boolean = true) = DesktopWriteAccess.chatFields(c, network).toMap()

    @Test
    fun level49() {
        assertTrue(DesktopProtocol.API_LEVEL >= 49)
        assertEquals(49, DesktopWriteAccess.API)
        assertTrue(compat.contains("writeNotice: 49"))
        assertTrue(api.contains("*DesktopWriteAccess.chatFields(c, network),"))
    }

    @Test
    fun fieldsLikeTheApp() {
        assertEquals(mapOf("readOnly" to false, "writeNotice" to null, "sendLevel" to null, "ownLevel" to null, "threadReplies" to null), fields(group.copy(netReadOnly = false)))
        assertEquals(false, fields(group)["readOnly"])
        assertEquals(mapOf("readOnly" to true, "writeNotice" to "admins", "sendLevel" to null, "ownLevel" to null, "threadReplies" to null), fields(group.copy(netReadOnly = true, netSendRole = "admin")))
        assertEquals("moderators", fields(group.copy(netReadOnly = true, netSendRole = "moderator", netSendLevel = 50, netOwnLevel = 0))["writeNotice"])
        assertEquals(mapOf("readOnly" to true, "writeNotice" to "level", "sendLevel" to 75, "ownLevel" to 25, "threadReplies" to null), fields(group.copy(netReadOnly = true, netSendLevel = 75, netOwnLevel = 25)))
        assertEquals("denied", fields(group.copy(netReadOnly = true))["writeNotice"])
        // Ältere Bridge (readOnly null): das Handy entscheidet wie community.v1.
        assertEquals(mapOf("readOnly" to true, "writeNotice" to "admins", "sendLevel" to null, "ownLevel" to null, "threadReplies" to null), fields(group.copy(netAnnounce = true)))
        // Andere Chats: nichts.
        val mesh = group.copy(type = ConversationType.GROUP, netReadOnly = true)
        assertTrue(fields(mesh, network = false).values.all { it == null })
        assertNull(fields(group.copy(netKind = "space", netReadOnly = true))["writeNotice"])
    }
}
