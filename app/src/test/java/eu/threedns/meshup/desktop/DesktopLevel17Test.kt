package eu.threedns.meshup.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Stufe 17: Neuer Chat am Computer auch mit Kontakten im Netz („startTarget“). */
class DesktopLevel17Test {
    @Test
    fun startTargetCameWithLevel17() {
        assertTrue(DesktopProtocol.API_LEVEL >= 17)
        assertEquals(17, DesktopProtocol.START_TARGET_API)
        assertEquals("startTarget", DesktopProtocol.START_TARGET)
        assertTrue(DesktopProtocol.START_TARGET_API > DesktopProtocol.FORWARD_TARGETS_API)
    }

    @Test
    fun desktopApiStartsChatsLikeForwarding() {
        val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
        assertTrue(api.contains("DesktopProtocol.START_TARGET -> startTarget(request)"))
        // Derselbe Weg wie „forward“ mit `targets`: Auswahl prüfen, dann Chats anlegen bzw. finden.
        val body = api.substringAfter("private suspend fun startTarget(").substringBefore("\n    }\n")
        assertTrue(body.contains("DesktopProtocol.forwardIds("))
        assertTrue(body.contains("PickerSources.resolve("))
        assertEquals("START_FAILED", DesktopApi.ERROR_CODES[eu.threedns.meshup.R.string.desktop_error_start_failed])
    }

    @Test
    fun computerKnowsLevel17() {
        val compat = File("../desktop/src/renderer/phonecompat.js").readText()
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 17)
        assertEquals("startTarget", Regex("""const LEVEL_17 = '([^']*)';""").find(compat)!!.groupValues[1])
        assertTrue(Regex("""\bnewChatTargets: 17,""").containsMatchIn(compat))
    }
}
