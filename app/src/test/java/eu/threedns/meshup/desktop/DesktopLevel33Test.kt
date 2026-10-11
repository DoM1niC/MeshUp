package eu.threedns.meshup.desktop

import eu.threedns.meshup.call.CallPhase
import eu.threedns.meshup.call.CallState
import eu.threedns.meshup.call.FakeMediaDevice
import eu.threedns.meshup.call.NameTexts
import eu.threedns.meshup.call.VideoRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Stufe 33: im laufenden Sprachanruf zu Video wechseln am Computer – Felder im Ereignis „call“ und zwei Anfragen. */
class DesktopLevel33Test {
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val callsKt = File("src/main/java/eu/threedns/meshup/desktop/DesktopCalls.kt").readText()
    private val callJs = File("../desktop/src/renderer/call.js").readText()

    private fun call(request: VideoRequest? = null, video: Boolean = false, peerUpgrade: Boolean = true, notice: String? = null) = CallState(
        callId = "c1", peerKey = "p", name = "Ben", avatarPath = null, outgoing = true, phase = CallPhase.CONNECTED, connectedAt = 0,
        video = video, peerUpgrade = peerUpgrade, videoRequest = request, videoNotice = notice,
    )

    private fun fields(s: CallState) = DesktopVideoSwitch.callFields(s, NameTexts).toMap()

    @Test
    fun level33OnBothSides() {
        assertTrue(DesktopProtocol.API_LEVEL >= 33)
        assertEquals(33, DesktopVideoSwitch.API)
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 33)
        assertTrue(compat.contains("videoSwitch: 33,"))
        assertTrue(compat.contains("const LEVEL_33 = 'callVideoRequest callVideoAnswer';"))
        assertTrue(api.contains("\"${DesktopVideoSwitch.REQUEST}\", \"${DesktopVideoSwitch.ANSWER}\" ->"))
        assertTrue(callsKt.contains("\"${DesktopVideoSwitch.REQUEST}\" ->") && callsKt.contains("\"${DesktopVideoSwitch.ANSWER}\" ->"))
        // Ältere Handys: kein Knopf.
        assertTrue(callJs.contains("canUse('videoSwitch')"))
    }

    @Test
    fun callEventFields() {
        assertEquals(mapOf("canVideo" to true, "videoHint" to null, "videoRequest" to null, "videoNotice" to null), fields(call()))
        assertEquals("sent", fields(call(VideoRequest.SENT))["videoRequest"])
        assertEquals(false, fields(call(VideoRequest.SENT))["canVideo"])
        assertEquals("received", fields(call(VideoRequest.RECEIVED))["videoRequest"])
        // Gesperrt mit Grund – fertig übersetzt vom Handy.
        assertEquals(false, fields(call(peerUpgrade = false))["canVideo"])
        assertEquals("call_video_switch_old_peer", fields(call(peerUpgrade = false))["videoHint"])
        assertEquals("call_video_switch_old_peer", DesktopVideoSwitch.hint(call(peerUpgrade = false), NameTexts))
        // Schon Video: nichts mehr offen.
        assertEquals(mapOf("canVideo" to false, "videoHint" to null, "videoRequest" to null, "videoNotice" to null), fields(call(VideoRequest.SENT, video = true)))
        assertEquals("abgelehnt", fields(call(notice = "abgelehnt"))["videoNotice"])
    }

    @Test
    fun onlyWhereTheCallRuns() {
        val pc = FakeMediaDevice("PC")
        val other = FakeMediaDevice("Laptop")
        assertTrue(DesktopVideoSwitch.here(pc, pc))
        assertFalse(DesktopVideoSwitch.here(pc, other))
        assertFalse(DesktopVideoSwitch.here(null, pc))
        assertFalse(DesktopVideoSwitch.here(null, null))
    }
}
