package eu.threedns.meshup.desktop

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Stufe 67: Abwesenheit des Gegenübers an den Einzelchats in „chats“ – Handy und Computer nennen Feld und Stufe gleich. */
class DesktopLevel67Test {
    @Test
    fun phoneAndComputerAgree() {
        assertTrue(DesktopProtocol.API_LEVEL >= 67)
        val compat = File("../desktop/src/renderer/phonecompat.js").readText()
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 67)
        val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
        assertTrue(api.contains("""obj("from" to it.from, "until" to it.until, "text" to it.text)"""))
        // Eine neue Abwesenheit ändert die Chatliste des Handys nicht – ohne diesen Anstoß käme sie erst mit der nächsten Nachricht.
        assertTrue(api.contains("observeAwayMarks()"))
        assertTrue(File("../desktop/src/renderer/index.html").readText().contains("<script src=\"away.js\"></script>"))
    }
}
