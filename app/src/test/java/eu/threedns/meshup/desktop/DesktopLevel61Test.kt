package eu.threedns.meshup.desktop

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 61: Textstatus am Computer schreiben wie in der App – „storyPost“ mit `text` nimmt `textScale` (Schriftgröße relativ
 * zur automatischen). Den Editor prüft desktop/tools/story-e2e.js.
 */
class DesktopLevel61Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()

    @Test
    fun level61() {
        assertTrue(DesktopProtocol.API_LEVEL >= 61)
        assertTrue(compat.contains("storyTextScale: 61"))
        // Die Größe vom Computer geht an den Status; ohne Feld (ältere Computer) die automatische.
        assertTrue(api.contains("(request[\"textScale\"] as? JsonPrimitive)?.floatOrNull ?: 1f"))
        assertTrue(api.contains("textScale = textScale, alsoNet = alsoNet"))
    }
}
