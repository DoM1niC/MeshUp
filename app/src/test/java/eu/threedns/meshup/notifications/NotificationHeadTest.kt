package eu.threedns.meshup.notifications

import eu.threedns.meshup.share.ChatFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Benachrichtigung eines Chats: Titel und wer spricht. Der Hinweis „Du bist der Gruppe beigetreten“ stand früher unter
 * „~1a2b3c4d“ (Name zum Schlüssel der Gruppe, den es als Kontakt nicht gibt) – jetzt unter dem Gruppennamen.
 */
class NotificationHeadTest {
    private val fx = ChatFixtures
    private val groupId = "1a2b3c4d5e6f7a8b9c0d1e2f3a4b5c6d"

    @Test
    fun joinHintInGroupSpeaksAsTheGroup() {
        val conv = fx.group(groupId, 1, "Wandergruppe").conversation
        val head = NotificationHead.of(conv, hintOnly = true, peerName = null, groupFallback = "Gruppe")
        assertEquals("Wandergruppe", head.title)
        assertTrue("Hinweis kommt vom Chat selbst", head.hintFromChat)
        // Als Einzelunterhaltung: Android zeigt dann den Namen der Gruppe als Titel und den Hinweis darunter.
        assertFalse(head.groupStyle)
        assertFalse(head.title.startsWith("~"))
    }

    @Test
    fun messagesInGroupKeepTheGroupConversation() {
        val conv = fx.group(groupId, 1, "Wandergruppe").conversation
        val head = NotificationHead.of(conv, hintOnly = false, peerName = null, groupFallback = "Gruppe")
        assertEquals(NotificationHead("Wandergruppe", groupStyle = true, hintFromChat = false), head)
    }

    @Test
    fun groupWithoutNameIsCalledGroupNotItsId() {
        for (title in listOf("", "  ")) {
            val conv = fx.group(groupId, 1, title).conversation
            val head = NotificationHead.of(conv, hintOnly = true, peerName = null, groupFallback = "Gruppe")
            assertEquals("Gruppe", head.title)
            assertTrue(head.hintFromChat)
        }
        val untitled = fx.group(groupId, 1, "x").conversation.copy(title = null)
        assertEquals("Gruppe", NotificationHead.of(untitled, hintOnly = true, peerName = null, groupFallback = "Gruppe").title)
    }

    @Test
    fun networkGroupLikeAGroup() {
        val conv = fx.netGroup("wandern", 1, "Wandergruppe WA").conversation
        assertTrue(NotificationHead.isGroup(conv))
        val head = NotificationHead.of(conv, hintOnly = true, peerName = null, groupFallback = "Gruppe")
        assertEquals(NotificationHead("Wandergruppe WA", groupStyle = false, hintFromChat = true), head)
    }

    @Test
    fun directChatHintStaysWithTheContact() {
        // „Anna hat dich hinzugefügt“: spricht wie bisher das Gegenüber (mit seinem Bild), Titel = sein Name.
        val conv = fx.direct('a', 1, "Anna").conversation
        val head = NotificationHead.of(conv, hintOnly = true, peerName = "Anna", groupFallback = "Gruppe")
        assertEquals(NotificationHead("Anna", groupStyle = false, hintFromChat = false), head)
        assertFalse(NotificationHead.isGroup(conv))
    }

    @Test
    fun networkDirectChatPrefersTheChatName() {
        val conv = fx.netDm("anna", fx.ghost("1"), 1, "Anna WA").conversation
        assertEquals("Anna WA", NotificationHead.of(conv, hintOnly = false, peerName = "Anna (Bridge)", groupFallback = "Gruppe").title)
        val unnamed = conv.copy(title = " ")
        assertEquals("Anna (Bridge)", NotificationHead.of(unnamed, hintOnly = false, peerName = "Anna (Bridge)", groupFallback = "Gruppe").title)
    }
}
