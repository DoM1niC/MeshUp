package eu.threedns.meshup.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 37: Anrufliste löschen vom Computer aus ([DesktopCallLog], ChatRepository.deleteCalls) – Anfrage `callsDelete` mit `ids`
 * bzw. `all`, so wie der Computer sie schickt (phonecompat.js, nav.js). Nur die Seite des Handys.
 */
class DesktopLevel37Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()

    @Test
    fun level37() {
        assertTrue(DesktopProtocol.API_LEVEL >= 37)
        assertEquals(37, DesktopCallLog.DELETE_API)
        assertEquals("callsDelete", DesktopCallLog.DELETE)
        assertTrue(DesktopCallLog.DELETE_API > DesktopCallLog.API)
    }

    @Test
    fun deleteRequestReadsIdsOrAll() {
        val handler = api.substringAfter("DesktopCallLog.DELETE ->").substringBefore("obj(\"deleted\"")
        assertTrue(handler.contains("request.bool(\"all\") == true"))
        assertTrue(handler.contains("repo.clearCallLog()"))
        assertTrue(handler.contains("request.array(\"ids\")"))
        assertTrue(handler.contains("repo.deleteCalls("))
    }
}
