package eu.threedns.meshup.desktop

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Stufe 34: Gesperrte Chats gibt es am Computer nicht; die Chatliste trägt den Hinweis `lockedHint` ([DesktopChatLocks]). */
class DesktopLevel34Test {
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private val app = File("../desktop/src/renderer/app.js").readText()
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()

    private fun obj(vararg pairs: Pair<String, Any?>) = JsonObject(
        pairs.associate { (k, v) ->
            k to when (v) {
                null -> JsonNull
                is String -> JsonPrimitive(v)
                is List<*> -> JsonArray(v.map { JsonPrimitive(it as String) })
                else -> error(v)
            }
        },
    )

    @Test
    fun level34OnBothSides() {
        assertTrue(DesktopProtocol.API_LEVEL >= 34)
        assertEquals(34, DesktopChatLocks.API)
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 34)
        assertTrue(compat.contains("lockedChats: 34,"))
        // Älteres Handy: kein Hinweis, der offene Chat bleibt.
        assertTrue(app.contains("canUse('lockedChats')"))
        assertTrue(app.contains("onChats(chats.chats, chats.lockedHint)"))
        assertTrue(app.contains("onChats(chats, m.lockedHint)"))
    }

    @Test
    fun theChatListNeverCarriesLockedChats() {
        val chats = api.substringAfter("private suspend fun chatsJson(").substringBefore("private suspend fun netCapsJson(")
        assertTrue(chats.contains("val rows = all.filter { !it.conversation.locked }"))
        // Jede Anfrage läuft durch die Sperre, bevor sie etwas tut.
        val handle = api.substringAfter("suspend fun handle(").substringBefore("private suspend fun dispatch(")
        assertTrue(handle.contains("DesktopChatLocks.touches(request, locked)"))
        assertTrue(handle.contains("fail(R.string.desktop_error_chat_not_found)"))
        assertTrue(handle.contains("fail(R.string.desktop_error_phone_only)"))
    }

    @Test
    fun requestsNamingALockedChatAreRefused() = runBlocking {
        val locked = setOf("geheim")
        val noMessage: suspend (String) -> String? = { null }
        assertTrue(DesktopChatLocks.touches(obj("t" to "open", "chat" to "geheim"), locked, noMessage))
        assertFalse(DesktopChatLocks.touches(obj("t" to "open", "chat" to "offen"), locked, noMessage))
        // Weiterleiten und Teilen nennen Listen.
        assertTrue(DesktopChatLocks.touches(obj("t" to "forward", "message" to "m1", "chats" to listOf("offen", "geheim")), locked) { "offen" })
        assertTrue(DesktopChatLocks.touches(obj("t" to "storyShare", "targets" to listOf("geheim")), locked, noMessage))
        // Eine Nachricht im gesperrten Chat (Medien, Reaktion, Stern …).
        assertTrue(DesktopChatLocks.touches(obj("t" to "media", "message" to "m2"), locked) { if (it == "m2") "geheim" else null })
        assertFalse(DesktopChatLocks.touches(obj("t" to "media", "message" to "m3"), locked) { "offen" })
        // Ohne gesperrte Chats wird gar nicht nachgeschlagen.
        assertFalse(DesktopChatLocks.touches(obj("t" to "media", "message" to "m2"), emptySet()) { error("nicht nachschlagen") })
    }

    @Test
    fun messageListsNamingALockedChatAreRefused() = runBlocking {
        val locked = setOf("geheim")
        val chatOf: suspend (String) -> String? = { if (it == "m2") "geheim" else if (it == "m1") "offen" else null }
        // „star“, „delete“ und „forward“ nennen ihre Nachrichten als Liste – eine im gesperrten Chat genügt.
        assertTrue(DesktopChatLocks.touches(obj("t" to "forward", "messages" to listOf("m1", "m2"), "chats" to listOf("offen")), locked, chatOf))
        assertTrue(DesktopChatLocks.touches(obj("t" to "star", "messages" to listOf("m2")), locked, chatOf))
        assertTrue(DesktopChatLocks.touches(obj("t" to "delete", "messages" to listOf("m2")), locked, chatOf))
        assertFalse(DesktopChatLocks.touches(obj("t" to "delete", "messages" to listOf("m1", "weg")), locked, chatOf))
        assertEquals(listOf("m0", "m1", "m2"), DesktopChatLocks.messageIds(obj("message" to "m0", "messages" to listOf("m1", "m2", "m1"))))
        // Keine Liste bzw. keine Zeichenketten: nichts zu prüfen, kein Absturz.
        assertEquals(emptyList<String>(), DesktopChatLocks.messageIds(obj("messages" to "m2")))
        // „stickerCreate“ sendet den neuen Sticker gleich in `send`.
        assertTrue(DesktopChatLocks.touches(obj("t" to "stickerCreate", "send" to "geheim"), locked, chatOf))
        assertFalse(DesktopChatLocks.touches(obj("t" to "stickerCreate", "send" to "offen"), locked, chatOf))
    }

    @Test
    fun commonGroupsLeaveOutLockedOnes() {
        val info = api.substringAfter("private suspend fun contactInfo(").substringBefore("private suspend fun netChatInfo(")
        assertTrue(info.contains("repo.commonGroups(key).first().filter { !it.locked }"))
    }

    @Test
    fun answersLeadingToALockedChatAreRefused() {
        val locked = setOf("geheim")
        val started = obj("chat" to "geheim")
        assertNull(DesktopChatLocks.response("startChat", started, locked))
        assertNull(DesktopChatLocks.response("storyChat", started, locked))
        // Info zu einem Gruppenmitglied: nur ohne Link zum Chat.
        val info = DesktopChatLocks.response("memberInfo", obj("chat" to "geheim", "name" to "Anna"), locked)!!
        assertEquals(JsonNull, info["chat"])
        assertEquals(JsonPrimitive("Anna"), info["name"])
        val open = obj("chat" to "offen")
        assertEquals(open, DesktopChatLocks.response("startChat", open, locked))
        assertEquals(obj("x" to "y"), DesktopChatLocks.response("profile", obj("x" to "y"), locked))
    }

    @Test
    fun theHintRidesOnTheChatList() {
        val body = DesktopChatLocks.withHint(obj("t" to "event", "e" to "chats"), true)
        assertEquals(true, DesktopChatLocks.hintOf(body))
        assertEquals(false, DesktopChatLocks.hintOf(DesktopChatLocks.withHint(obj("chats" to emptyList<String>()), false)))
        assertNull(DesktopChatLocks.hintOf(obj("chats" to emptyList<String>())))
        val push = api.substringAfter("suspend fun pushChats(").substringBefore("suspend fun pushNetLogins(")
        // Nur der Hinweis geändert (ausgeblendet am Handy): trotzdem ein Ereignis.
        assertTrue(push.contains("if (hint != lastHint)"))
        assertTrue(push.contains("DesktopChatLocks.withHint(it, hint)"))
    }
}
