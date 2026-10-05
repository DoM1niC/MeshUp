package eu.threedns.meshup.call

import eu.threedns.meshup.data.ResourceTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Texte der Anrufansicht und der Leiste „zurück zum Anruf“ (CallUiText, strings_callui.xml). */
class CallUiTextTest {
    private val files = arrayOf("strings_callui.xml", "strings_main.xml", "strings_groupcall.xml", "strings_video.xml")
    private val en = ResourceTexts.english(*files)
    private val de = ResourceTexts.german(*files)

    private fun call(phase: CallPhase, connectedAt: Long? = null) =
        CallState("c1", "peer", "Dominic", null, outgoing = true, phase = phase, connectedAt = connectedAt)

    @Test
    fun durationLikeWhatsApp() {
        assertEquals("00:00", CallUiText.duration(0))
        assertEquals("00:00", CallUiText.duration(999))
        assertEquals("00:12", CallUiText.duration(12_400))
        assertEquals("01:00", CallUiText.duration(60_000))
        assertEquals("12:34", CallUiText.duration((12 * 60 + 34) * 1000L))
        assertEquals("59:59", CallUiText.duration(3_599_999))
        assertEquals("1:00:00", CallUiText.duration(3_600_000))
        assertEquals("1:02:03", CallUiText.duration((3600 + 2 * 60 + 3) * 1000L))
        assertEquals("12:00:05", CallUiText.duration((12 * 3600 + 5) * 1000L))
        // Uhr läuft dem Verbinden hinterher (andere Quelle): nie negativ.
        assertEquals("00:00", CallUiText.duration(-5_000))
    }

    @Test
    fun bannerTextPerPhase() {
        assertEquals("Es klingelt", CallUiText.bannerStatus(call(CallPhase.RINGING), 0, de))
        assertEquals("Ringing", CallUiText.bannerStatus(call(CallPhase.RINGING), 0, en))
        assertEquals("Verbinde", CallUiText.bannerStatus(call(CallPhase.CALLING), 0, de))
        assertEquals("Eingehender Anruf", CallUiText.bannerStatus(call(CallPhase.INCOMING), 0, de))
        assertEquals("Verbindet neu", CallUiText.bannerStatus(call(CallPhase.RECONNECTING, connectedAt = 0), 50_000, de))
        assertEquals("Anruf beendet", CallUiText.bannerStatus(call(CallPhase.ENDED, connectedAt = 0), 50_000, de))
        assertEquals("Call ended", CallUiText.bannerStatus(call(CallPhase.ENDED), 0, en))
        // Verbunden: die laufende Dauer, in beiden Sprachen gleich.
        val connected = call(CallPhase.CONNECTED, connectedAt = 1_000_000)
        assertEquals("00:42", CallUiText.bannerStatus(connected, 1_042_300, de))
        assertEquals("00:42", CallUiText.bannerStatus(connected, 1_042_300, en))
    }

    @Test
    fun screenStatusPerPhase() {
        assertEquals("Es klingelt …", CallUiText.status(call(CallPhase.RINGING), 0, de))
        assertEquals("Verbinde …", CallUiText.status(call(CallPhase.CALLING), 0, de))
        assertEquals("Connecting…", CallUiText.status(call(CallPhase.CALLING), 0, en))
        assertEquals("00:12", CallUiText.status(call(CallPhase.CONNECTED, connectedAt = 10_000), 22_000, de))
        assertEquals("Eingehender Sprachanruf", CallUiText.status(call(CallPhase.INCOMING), 0, de))
        assertEquals("Incoming video call", CallUiText.status(call(CallPhase.INCOMING).copy(video = true), 0, en))
        val group = call(CallPhase.INCOMING).copy(groupId = "g", inviter = "Lena")
        assertEquals("Lena is calling", CallUiText.status(group, 0, en))
        // Ein Grund fürs Ende (z. B. „Keine Antwort“) geht vor.
        assertEquals("Keine Antwort", CallUiText.status(call(CallPhase.ENDED).copy(endReason = "Keine Antwort"), 0, de))
        assertEquals("Anruf beendet", CallUiText.status(call(CallPhase.ENDED), 0, de))
    }

    @Test
    fun bannerButtons() {
        assertTrue(CallUiText.bannerCanMute(call(CallPhase.RINGING)))
        assertTrue(CallUiText.bannerCanMute(call(CallPhase.CONNECTED, 0)))
        assertTrue(CallUiText.bannerCanMute(call(CallPhase.RECONNECTING, 0)))
        // Eingehend: noch nichts zum Stummschalten; nach dem Ende auch nicht.
        assertFalse(CallUiText.bannerCanMute(call(CallPhase.INCOMING)))
        assertFalse(CallUiText.bannerCanMute(call(CallPhase.ENDED)))
        // Ton und Bild auf dem Computer: dort stummschalten.
        assertFalse(CallUiText.bannerCanMute(call(CallPhase.CONNECTED, 0).copy(device = "Laptop")))
        assertTrue(CallUiText.bannerCanHangUp(call(CallPhase.INCOMING)))
        assertTrue(CallUiText.bannerCanHangUp(call(CallPhase.CONNECTED, 0)))
        assertFalse(CallUiText.bannerCanHangUp(call(CallPhase.ENDED)))
    }

    @Test
    fun clockTicksOnFullSeconds() {
        assertEquals(1000, CallUiText.nextTickIn(null, 123_456))
        assertEquals(1000, CallUiText.nextTickIn(10_000, 10_000))
        assertEquals(700, CallUiText.nextTickIn(10_000, 12_300))
        assertEquals(1, CallUiText.nextTickIn(10_000, 12_999))
        // Uhr vor dem Verbinden (Zeitsprung): nicht negativ warten.
        assertEquals(1000, CallUiText.nextTickIn(10_000, 9_000))
    }

    /** strings_callui.xml: Englisch und Deutsch mit denselben Schlüsseln, alle mit Präfix call_ui_. */
    @Test
    fun sameKeysInBothLanguages() {
        val enKeys = keys("values")
        val deKeys = keys("values-de")
        assertEquals(enKeys, deKeys)
        enKeys.forEach { assertTrue("$it ohne Präfix call_ui_", it.startsWith("call_ui_")) }
    }

    private fun keys(folder: String): Set<String> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$folder/strings_callui.xml")).documentElement
        val nodes = root.getElementsByTagName("string")
        return (0 until nodes.length).map { (nodes.item(it) as Element).getAttribute("name") }.toSet()
    }
}
