package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.ChatListEntity
import eu.threedns.meshup.data.db.ChatListMemberEntity
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 45: eigene Listen der Chatliste am Computer ([DesktopChatLists], data.ChatLists) – `lists` an den Chats, Anfragen
 * „chatLists“, „chatListSet“, „chatListDelete“, „chatListAdd“ und das Ereignis „chatLists“, so wie der Computer sie schickt
 * (phonecompat.js, chatlists.js). Die Seite des Computers prüft desktop/test/chatlist.test.js.
 */
class DesktopLevel45Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val a = "0b8a9c1e-1111-4222-8333-944445555666"
    private val b = "1b8a9c1e-1111-4222-8333-944445555666"
    private val carl = "c".repeat(64)
    private val locked = "e".repeat(64)

    @Test
    fun level45() {
        assertTrue(DesktopProtocol.API_LEVEL >= 45)
        assertEquals(45, DesktopChatLists.API)
        assertEquals(listOf("chatLists", "chatListSet", "chatListDelete", "chatListAdd"), listOf(DesktopChatLists.REQUEST, DesktopChatLists.SET, DesktopChatLists.DELETE, DesktopChatLists.ADD))
        assertEquals("chatLists", DesktopChatLists.EVENT)
        for (r in listOf("REQUEST ->", "SET ->", "DELETE ->", "ADD ->")) assertTrue(r, api.contains("DesktopChatLists.$r"))
        assertTrue("lists an den Chats", api.contains("\"lists\" to row.lists()"))
        assertEquals("LIST_NOT_FOUND", DesktopApi.ERROR_CODES[eu.threedns.meshup.R.string.desktop_error_list_not_found])
        assertFalse(DesktopChatLists.eventWanted(44))
        assertFalse(DesktopChatLists.eventWanted(null))
        assertTrue(DesktopChatLists.eventWanted(45))
        val compat = File("../desktop/src/renderer/phonecompat.js").readText()
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 45)
        assertTrue(compat.contains("chatLists: 45"))
        assertTrue(compat.contains("const LEVEL_45 = 'chatLists chatListSet chatListDelete chatListAdd'"))
    }

    @Test
    fun listsWithoutLockedChatsAndDeletedLists() {
        val lists = listOf(
            ChatListEntity(a, "Familie", "👪", "pink", 1, 1),
            ChatListEntity(b, "Weg", null, "blue", 2, 2, deleted = true),
        )
        val members = listOf(ChatListMemberEntity(a, carl, 1), ChatListMemberEntity(a, locked, 1), ChatListMemberEntity(b, carl, 1))
        val json = DesktopChatLists.json(lists, members, visible = setOf(carl))
        assertEquals(1, json.size)
        val l = json[0].jsonObject
        assertEquals(listOf("id", "name", "emoji", "color", "chats"), l.keys.toList())
        assertEquals(JsonPrimitive("👪"), l["emoji"])
        assertEquals(JsonArray(listOf(JsonPrimitive(carl))), l["chats"])
        val plain = DesktopChatLists.json(listOf(ChatListEntity(a, "A", null, "blue", 1, 1)), emptyList(), emptySet())
        assertEquals(JsonNull, plain[0].jsonObject["emoji"])
        assertTrue(plain[0].jsonObject["chats"]!!.jsonArray.isEmpty())
    }

    @Test
    fun requestsAsTheComputerSendsThem() {
        val create = DesktopChatLists.wish(obj("t" to "chatListSet", "name" to "Arbeit", "emoji" to null, "color" to "teal", "chats" to JsonArray(listOf(JsonPrimitive(carl)))))!!
        assertNull(create.id)
        assertEquals(listOf(carl), create.chats)
        assertEquals("teal", create.color)
        val rename = DesktopChatLists.wish(obj("t" to "chatListSet", "id" to 7, "list" to a, "name" to "Büro"))!!
        assertEquals(a, rename.id)
        assertNull("ohne chats: unverändert", rename.chats)
        assertNull("ohne Name unbrauchbar", DesktopChatLists.wish(obj("t" to "chatListSet", "list" to a)))
        // `id` ist die Kennung der Anfrage, nie die Liste.
        assertNull(DesktopChatLists.wish(obj("t" to "chatListSet", "id" to 9, "name" to "Neu"))!!.id)
        assertEquals("list", DesktopChatLists.FIELD)
        assertEquals(Triple(a, carl, false), DesktopChatLists.add(obj("id" to 3, "list" to a, "chat" to carl, "on" to false)))
        assertEquals(Triple(a, carl, true), DesktopChatLists.add(obj("list" to a, "chat" to carl)))
        assertNull(DesktopChatLists.add(obj("list" to a)))
        assertNull(DesktopChatLists.add(obj("id" to a, "chat" to carl)))
    }
}
