package eu.threedns.meshup.desktop

import eu.threedns.meshup.R
import eu.threedns.meshup.data.ViewOnce
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 48: „Einmal ansehen“ vom Computer senden ([DesktopViewOnce]) – viewOnce an „sendMedia“/„scheduleMedia“ nur für genau
 * ein Foto bzw. Video, im Netz-Chat nur, was Bridge und Netz annehmen; netCaps der Netz-Chats mit viewOnce/viewOnceKinds. Die
 * Seite des Computers prüfen desktop/test/netcaps.test.js, phonesim-stories.test.js und tools/viewonce-e2e.js.
 */
class DesktopLevel48Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private val all = ViewOnce.Kind.entries.toSet()

    @Test
    fun level48() {
        assertTrue(DesktopProtocol.API_LEVEL >= 48)
        assertEquals(48, DesktopViewOnce.API)
        assertTrue(compat.contains("viewOnceSend: 48"))
        assertEquals("VIEW_ONCE", DesktopApi.ERROR_CODES[R.string.desktop_error_view_once])
        // sendMedia und scheduleMedia lesen viewOnce, netCaps tragen es.
        assertEquals(2, Regex("""viewOnceOf\(request, chat, """).findAll(api).count())
        assertTrue(api.contains("DesktopViewOnce.capsFields(networks.viewOnceKinds("))
        assertTrue(api.contains("viewOnce = viewOnce)"))
    }

    @Test
    fun choiceLikeTheApp() {
        val off = DesktopViewOnce.Choice.OFF
        val on = DesktopViewOnce.Choice.ON
        val no = DesktopViewOnce.Choice.REFUSED
        // Nicht gewünscht: wie bisher, gleich was sonst ankommt.
        assertEquals(off, DesktopViewOnce.choice(false, listOf("image", "video"), emptySet()))
        // MeshUp-Chat (null): ein Foto bzw. Video.
        assertEquals(on, DesktopViewOnce.choice(true, listOf("image"), null))
        assertEquals(on, DesktopViewOnce.choice(true, listOf("video"), null))
        assertEquals(no, DesktopViewOnce.choice(true, listOf("file"), null))
        assertEquals(no, DesktopViewOnce.choice(true, listOf("image", "image"), null))
        assertEquals(no, DesktopViewOnce.choice(true, emptyList(), null))
        // Netz-Chat: nur, was Bridge und Netz annehmen.
        assertEquals(on, DesktopViewOnce.choice(true, listOf("video"), setOf(ViewOnce.Kind.PHOTO, ViewOnce.Kind.VIDEO)))
        assertEquals(no, DesktopViewOnce.choice(true, listOf("video"), setOf(ViewOnce.Kind.PHOTO)))
        assertEquals(no, DesktopViewOnce.choice(true, listOf("image"), emptySet()))
    }

    @Test
    fun capsFields() {
        val none = DesktopViewOnce.capsFields(emptySet())
        assertEquals(JsonPrimitive(false), none["viewOnce"])
        assertNull("ohne Arten keine Liste", none["viewOnceKinds"])
        val some = DesktopViewOnce.capsFields(setOf(ViewOnce.Kind.VIDEO, ViewOnce.Kind.PHOTO))
        assertEquals(JsonPrimitive(true), some["viewOnce"])
        assertEquals(JsonArray(listOf(JsonPrimitive("image"), JsonPrimitive("video"))), some["viewOnceKinds"])
        assertEquals(JsonArray(listOf("image", "video", "voice").map(::JsonPrimitive)), DesktopViewOnce.capsFields(all)["viewOnceKinds"])
        assertFalse(DesktopViewOnce.capsFields(all).isEmpty())
    }
}
