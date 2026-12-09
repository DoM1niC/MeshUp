package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.ScheduledMedia
import eu.threedns.meshup.data.db.ScheduledMessageEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Stufe 30: Fotos, Videos und Dateien planen am Computer („scheduleMedia“) – wie „Senden planen“ im Sendedialog der App. */
class DesktopLevel30Test {
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val sendview = File("../desktop/src/renderer/sendview.js").readText()

    @Test
    fun level30OnBothSides() {
        assertTrue(DesktopProtocol.API_LEVEL >= 30)
        assertEquals(30, DesktopScheduledMedia.API)
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 30)
        assertTrue(compat.contains("scheduleMedia: 30,"))
        assertTrue(compat.contains("const LEVEL_30 = 'scheduleMedia';"))
        assertTrue(api.contains("DesktopScheduledMedia.REQUEST -> scheduleMedia(request)"))
        // Ältere Handys: kein Menü am Senden-Knopf des Sendedialogs.
        assertTrue(sendview.contains("canUse('scheduleMedia')"))
    }

    @Test
    fun scheduledMediaInTheList() {
        val media = ScheduledMedia(
            parts = listOf(
                ScheduledMedia.Part("0.jpg", ScheduledMedia.IMAGE, "IMG.jpg", "image/jpeg", 10, "Hallo"),
                ScheduledMedia.Part("1.mp4", ScheduledMedia.VIDEO, "VID.mp4", "video/mp4", 20),
            ),
        )
        val s = ScheduledMessageEntity("s1", "c1", "", "r1", 5_000, 1_000, null, ScheduledMedia.encode(media))
        val json = DesktopScheduledMedia.entry(s, "thumb-s1.jpg")
        // Ältere Computer sehen wenigstens die erste Bildunterschrift.
        assertEquals("Hallo", json["text"]!!.jsonPrimitive.content)
        assertEquals(5_000L, json["at"]!!.jsonPrimitive.content.toLong())
        val m = json["media"]!!.jsonObject
        assertEquals("thumb-s1.jpg", m["thumbId"]!!.jsonPrimitive.content)
        assertEquals(listOf("image", "video"), m["parts"]!!.jsonArray.map { it.jsonObject["kind"]!!.jsonPrimitive.content })
        assertEquals(JsonNull, m["parts"]!!.jsonArray[1].jsonObject["caption"])
        // Text wie bisher – ohne „media“.
        val text = DesktopScheduledMedia.entry(ScheduledMessageEntity("s2", "c1", "Hi", null, 5_000, 1_000), null)
        assertEquals("Hi", text["text"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, text["media"])
    }

    @Test
    fun captionsWhenEditing() {
        fun req(body: String) = Json.parseToJsonElement(body) as JsonObject
        assertEquals(listOf("a", null, ""), DesktopScheduledMedia.captions(req("""{"captions":["a",null,""]}""")))
        assertNull(DesktopScheduledMedia.captions(req("""{"text":"x"}""")))
        // Keine Zeichenkette: bleibt.
        assertEquals(listOf<String?>(null), DesktopScheduledMedia.captions(req("""{"captions":[3]}""")))
        assertEquals(JsonArray(emptyList()), req("""{"captions":[]}""")["captions"])
    }

    @Test
    fun whileSendingNothingIsEditedOrDeleted() {
        // Geplante Medien stehen beim Senden noch in der Datenbank (ScheduledMessages.inFlight): Die Liste kommt gefiltert …
        assertTrue(api.contains("val scheduled = scheduler.observe(chat).first()"))
        assertFalse(api.contains("db.scheduled()"))
        // … und Ändern bzw. Löschen sagen es, statt „Zeitpunkt ungültig“ bzw. still nichts zu tun.
        val edit = api.substringAfter("\"scheduledEdit\" -> {").substringBefore("\"scheduledDelete\" -> {")
        assertTrue(edit.contains("if (scheduler.isSending(scheduled)) fail(R.string.desktop_error_not_allowed)"))
        val delete = api.substringAfter("\"scheduledDelete\" -> {").substringBefore("\"scheduledSend\" -> {")
        assertTrue(delete.indexOf("scheduler.isSending(scheduled)") in 0 until delete.indexOf("scheduler.delete(scheduled)"))
        // „Jetzt senden“ an einer, die schon rausgeht, ist kein Fehler.
        val send = api.substringAfter("\"scheduledSend\" -> {").substringBefore("\"read\" -> {")
        assertTrue(send.contains("!scheduler.sendNow(scheduled) && !scheduler.isSending(scheduled)"))
    }
}
