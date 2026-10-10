package eu.threedns.meshup.desktop

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Stufe 28: Teil-Updates statt ganzer Listen ([DesktopDiff]); dazu „open“ mit read: false und „media“ mit preview. */
class DesktopLevel28Test {
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()

    private fun chat(id: String, unread: Int = 0, typing: Boolean = false) = obj("id" to id, "unread" to unread, "typing" to typing)
    private fun msg(id: String, time: Long, status: Int = 3) = obj("id" to id, "time" to time, "status" to status)

    @Test
    fun level28OnBothSides() {
        assertEquals(28, DesktopProtocol.API_LEVEL)
        assertEquals(DesktopProtocol.API_LEVEL, DesktopDiff.API)
        assertEquals("28", Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1])
        assertTrue(compat.contains("partialEvents: 28,"))
        assertTrue(DesktopDiff.wanted(28))
        assertFalse(DesktopDiff.wanted(27))
        assertFalse(DesktopDiff.wanted(null))
        // Ohne neue Stufe: read: false an „open“, preview an „media“.
        assertTrue(api.contains("read = request.bool(\"read\") != false"))
        assertTrue(api.contains("request.int(\"preview\")?.let { previewMedia(m, it) }"))
    }

    @Test
    fun chatsOnlyChangedWithOrder() {
        val before = DesktopDiff.byId(listOf(chat("a"), chat("b"), chat("c")))
        // Tippen in b: nur b, Reihenfolge unverändert.
        val typing = DesktopDiff.of(before, listOf(chat("a"), chat("b", typing = true), chat("c")))!!
        assertEquals(listOf("b"), typing.changed.map { DesktopDiff.idOf(it) })
        assertEquals(listOf("a", "b", "c"), typing.order)
        assertFalse(typing.reordered)
        val event = DesktopDiff.chatsEvent(typing, JsonArray(emptyList()), unchanged = false)!!
        assertEquals(true, event["partial"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(1, event["chats"]!!.jsonArray.size)
        assertEquals(listOf("a", "b", "c"), event["order"]!!.jsonArray.map { it.jsonPrimitive.content })
        // Neue Nachricht in c: c rückt nach oben.
        val moved = DesktopDiff.of(before, listOf(chat("c", unread = 1), chat("a"), chat("b")))!!
        assertEquals(listOf("c"), moved.changed.map { DesktopDiff.idOf(it) })
        assertTrue(moved.reordered)
        // Chat gelöscht: steht nicht mehr in order.
        val gone = DesktopDiff.of(before, listOf(chat("a"), chat("c")))!!
        assertEquals(listOf("b"), gone.removed)
        assertEquals(listOf("a", "c"), gone.order)
        // Nichts geändert: kein Ereignis.
        val same = DesktopDiff.of(before, listOf(chat("a"), chat("b"), chat("c")))!!
        assertTrue(same.isEmpty)
        assertNull(DesktopDiff.chatsEvent(same, JsonArray(emptyList()), unchanged = true))
    }

    @Test
    fun chatsFullForFirstEventAndOlderComputers() {
        val full = JsonArray(listOf(chat("a")))
        // Ohne Ausgangsstand bzw. ältere Computer: die ganze Liste – außer sie ist genau dieselbe wie zuletzt.
        assertNull(DesktopDiff.of(null, full))
        val first = DesktopDiff.chatsEvent(null, full, unchanged = false)!!
        assertEquals(full, first["chats"])
        assertNull(first["partial"])
        assertNull(DesktopDiff.chatsEvent(null, full, unchanged = true))
    }

    @Test
    fun messagesChangedAndRemovedWithinWindow() {
        val before = DesktopDiff.byId(listOf(msg("m1", 10), msg("m2", 20, status = 1), msg("m3", 30)))
        // Haken an m2.
        val tick = DesktopDiff.ofMessages(before, listOf(msg("m1", 10), msg("m2", 20, status = 3), msg("m3", 30)))!!
        assertEquals(listOf("m2"), tick.changed.map { DesktopDiff.idOf(it) })
        assertTrue(tick.removed.isEmpty())
        // Neue Nachricht m4, m1 rutscht aus dem Fenster der neuesten: nicht „entfernt“.
        val newer = DesktopDiff.ofMessages(before, listOf(msg("m2", 20, status = 1), msg("m3", 30), msg("m4", 40)))!!
        assertEquals(listOf("m4"), newer.changed.map { DesktopDiff.idOf(it) })
        assertTrue(newer.removed.isEmpty())
        // m3 für mich gelöscht: innerhalb des Fensters – entfernt.
        val deleted = DesktopDiff.ofMessages(before, listOf(msg("m1", 10), msg("m2", 20, status = 1)))!!
        assertEquals(listOf("m3"), deleted.removed)
        assertTrue(deleted.changed.isEmpty())
        assertEquals(JsonPrimitive("m3"), JsonArray(deleted.removed.map(::JsonPrimitive)).first())
        val obj = DesktopDiff.byId(listOf(msg("x", 1))).values.first()
        assertEquals("x", obj.jsonObject["id"]!!.jsonPrimitive.content)
    }
}
