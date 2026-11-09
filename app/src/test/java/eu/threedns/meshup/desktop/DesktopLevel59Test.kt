package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 59: Moderatoren in MeshUp-Gruppen am Computer (docs/gruppen-moderatoren.md) – „group“ moderator, Felder in „chatInfo“
 * und „chats“. Das Menü des Computers prüft desktop/tools/mesh-community-e2e.js.
 */
class DesktopLevel59Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()

    @Test
    fun level59() {
        assertTrue(DesktopProtocol.API_LEVEL >= 59)
        assertTrue(compat.contains("groupModerators: 59"))
        assertTrue(api.contains("\"moderator\" -> repo.setModerator(chat, keyOf(request), request.bool(\"moderator\") == true)"))
        assertTrue(api.contains("\"canModerators\" to"))
    }

    @Test
    fun announceGroupsTellWhoMayWrite() {
        val g = ConversationEntity(id = "g", type = ConversationType.GROUP, title = "Ankündigungen", createdAt = 1, lastActivity = 1, announce = true)
        val info = DesktopCommunities.MeshInfo.NONE
        fun fields(admin: Boolean, moderator: Boolean, moderators: Boolean) = DesktopCommunities.meshGroupFields(g, info, admin, moderator, moderators).toMap()
        assertEquals(true, fields(admin = false, moderator = false, moderators = false)["readOnly"])
        assertEquals("admins", fields(admin = false, moderator = false, moderators = false)["writeNotice"])
        assertEquals("moderators", fields(admin = false, moderator = false, moderators = true)["writeNotice"])
        // Moderatoren und Admins schreiben dort.
        assertEquals(false, fields(admin = false, moderator = true, moderators = true)["readOnly"])
        assertNull(fields(admin = false, moderator = true, moderators = true)["writeNotice"])
        assertEquals(false, fields(admin = true, moderator = false, moderators = true)["readOnly"])
        // Ohne „Nur Admins senden“: kein Hinweis.
        val open = DesktopCommunities.meshGroupFields(g.copy(announce = false), info, admin = false, moderator = false, moderators = true).toMap()
        assertNull(open["readOnly"])
    }
}
