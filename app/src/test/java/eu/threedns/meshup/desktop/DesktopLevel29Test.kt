package eu.threedns.meshup.desktop

import eu.threedns.meshup.mesh.protocol.Mention
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Stufe 29: Erwähnungen in Bildunterschriften – `mentions` an den Teilen von „sendMedia“ ([DesktopMentions.caption]). */
class DesktopLevel29Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()

    private fun span(id: String, start: Int, length: Int) = obj("id" to id, "start" to start, "length" to length)

    @Test
    fun level29OnBothSides() {
        assertTrue(DesktopProtocol.API_LEVEL >= 29)
        assertEquals(29, DesktopMentions.CAPTION_API)
        assertEquals(DesktopProtocol.API_LEVEL, DesktopProtocol.hello("Handy", null, "1.0", null).int("api"))
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 29)
        assertTrue(Regex("""\bcaptionMentions: 29,""").containsMatchIn(compat))
    }

    @Test
    fun captionTakesMentionsShiftedByTrimming() {
        val anna = "b".repeat(64)
        // Leerraum außen fällt weg – die Bereiche rücken mit; Ungültiges fällt weg.
        val item = obj(
            "caption" to "  @Anna schau 😀 @alle ",
            "mentions" to JsonArray(listOf(span(anna, 2, 5), span(Mention.ALL, 17, 5), span("x", 3, 2), span("", 2, 5))),
        )
        val (text, mentions) = DesktopMentions.caption(item)
        assertEquals("@Anna schau 😀 @alle", text)
        assertEquals(listOf(Mention(anna, 0, 5), Mention(Mention.ALL, 15, 5)), mentions)
        // Ohne Erwähnungen (ältere Computer) bzw. ohne Bildunterschrift.
        assertEquals("Hallo" to emptyList<Mention>(), DesktopMentions.caption(obj("caption" to " Hallo ")))
        val (none, noMentions) = DesktopMentions.caption(obj("caption" to "  ", "mentions" to JsonArray(listOf(span(anna, 0, 2)))))
        assertNull(none)
        assertEquals(emptyList<Mention>(), noMentions)
        assertEquals(null to emptyList<Mention>(), DesktopMentions.caption(obj()))
    }

    @Test
    fun sendMediaPassesThemToEverySendPath() {
        val body = api.substringAfter("private suspend fun sendMedia(").substringBefore("\n    /** Fortschritt an die Computer")
        assertTrue(body.contains("val (caption, mentions) = DesktopMentions.caption(item)"))
        // Video, Foto, Datei und der Platzhalter eines abgebrochenen Teils.
        // Stufe 36: dahinter noch der Thread (DesktopLevel36Test).
        assertTrue(body.contains("clip = item.clip, mentions = item.mentions, thread = thread"))
        assertTrue(body.contains("messageId = messageId, mentions = item.mentions, thread = thread"))
        assertTrue(body.contains("mentions = item.mentions, thread = thread, onProgress = onProgress"))
        assertTrue(body.contains("item.name, item.mime, item.clip, item.mentions,"))
    }
}
