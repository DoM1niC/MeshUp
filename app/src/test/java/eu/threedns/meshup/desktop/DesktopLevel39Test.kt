package eu.threedns.meshup.desktop

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 39: geteilte Sticker-Pakete am Computer ([DesktopStickers]) – `stickerPack` an Paketnachrichten mit den vereinbarten
 * Feldern, „stickerPackAdd“ und Vorschaubilder über „media“ mit `pack`. Die Seite des Computers prüft desktop/test/stickerpacks.test.js.
 */
class DesktopLevel39Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()

    @Test
    fun level39() {
        assertTrue(DesktopProtocol.API_LEVEL >= 39)
        assertEquals(39, DesktopStickers.PACK_API)
        assertEquals("stickerPackAdd", DesktopStickers.PACK_ADD)
    }

    @Test
    fun packJsonHasTheAgreedKeys() {
        val json = DesktopStickers.packJson("Katzen", 12, null, 4, added = false, ready = true)
        assertEquals(listOf("name", "count", "publisher", "previews", "added", "ready"), json.keys.toList())
        assertEquals(JsonPrimitive("Katzen"), json["name"])
        assertEquals(JsonPrimitive(12), json["count"])
        assertEquals(JsonNull, json["publisher"])
        assertEquals(JsonPrimitive(4), json["previews"])
        assertEquals(JsonPrimitive(false), json["added"])
        assertEquals(JsonPrimitive(true), json["ready"])
    }

    @Test
    fun requestsAreWired() {
        assertTrue(api.contains("DesktopStickers.PACK_ADD -> stickerPackAdd(request)"))
        assertTrue(api.contains("request.int(\"pack\") != null && m.kind == MessageKind.STICKER_PACK"))
        assertTrue(api.contains("\"stickerPack\" to it"))
    }
}
