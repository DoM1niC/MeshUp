package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.ConversationType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Menü zum Chat in der Chatliste am Computer (Stufe 15): Regeln je Art Chat, und Handy und Computer sind sich einig. */
class DesktopChatActionsTest {
    @Test
    fun markUnreadForAllChatsButBroadcastLists() {
        assertTrue(DesktopChatActions.canMarkUnread(ConversationType.DIRECT))
        assertTrue(DesktopChatActions.canMarkUnread(ConversationType.GROUP))
        assertTrue("Netz-Chats auch – dort zusätzlich im Netz", DesktopChatActions.canMarkUnread(ConversationType.NETWORK))
        assertFalse("In Broadcast-Listen kommt nichts herein", DesktopChatActions.canMarkUnread(ConversationType.BROADCAST))
    }

    @Test
    fun archiveOnlyInOtherNetworks() {
        // MeshUp selbst kennt kein Archiv – nur den Stand bei WhatsApp & Co. (conversations.netArchived).
        assertTrue(DesktopChatActions.canArchive(ConversationType.NETWORK))
        assertFalse(DesktopChatActions.canArchive(ConversationType.DIRECT))
        assertFalse(DesktopChatActions.canArchive(ConversationType.GROUP))
        assertFalse(DesktopChatActions.canArchive(ConversationType.BROADCAST))
    }

    @Test
    fun newRequestsCameWithLevel15() {
        assertEquals(15, DesktopChatActions.API)
        assertTrue(DesktopProtocol.API_LEVEL >= DesktopChatActions.API)
        assertEquals(listOf("chatUnread", "netArchive"), DesktopChatActions.REQUESTS)
    }

    @Test
    fun desktopApiAnswersTheNewRequests() {
        val source = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
        assertTrue(source.contains("DesktopChatActions.UNREAD -> "))
        assertTrue(source.contains("DesktopChatActions.NET_ARCHIVE -> "))
        // Netz-Chats tragen den Stand im Netz in der Chatliste (für „Archivieren“ bzw. „Aus dem Archiv holen“).
        assertTrue(source.contains("\"netArchived\" to "))
    }

    @Test
    fun computerKnowsTheSameLevelAndRequests() {
        // desktop/src/renderer/phonecompat.js: Stufe des Computers und welche Anfrage welche Stufe braucht.
        val compat = File("../desktop/src/renderer/phonecompat.js").readText()
        val level = Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt()
        assertEquals(DesktopProtocol.API_LEVEL, level)
        val requests = Regex("""const LEVEL_15 = '([^']*)';""").find(compat)!!.groupValues[1].split(' ').filter { it.isNotEmpty() }
        assertEquals(DesktopChatActions.REQUESTS.toSet(), requests.toSet())
    }
}
