package eu.threedns.meshup.desktop

import eu.threedns.meshup.call.CallPhase
import eu.threedns.meshup.call.CallState
import eu.threedns.meshup.call.NetCallInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Stufe 25: WhatsApp-Anrufe am Computer – canCall an Netz-Chats und in der Anrufliste, Netz im Ereignis „call“. */
class DesktopLevel25Test {
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()

    private fun call(net: NetCallInfo?) = CallState(
        callId = "c1",
        peerKey = "x:ac8bed5d:wa-gerda",
        name = "Oma Gerda",
        avatarPath = null,
        outgoing = true,
        phase = CallPhase.CALLING,
        net = net,
    )

    private val wa = NetCallInfo(bridgeKey = "b".repeat(64), remoteChatId = "!abc:bridge.meshup.invalid", network = "whatsapp", label = "WhatsApp")

    @Test
    fun level25OnBothSides() {
        assertEquals(25, DesktopProtocol.API_LEVEL)
        assertEquals(DesktopProtocol.API_LEVEL, DesktopNetCalls.API)
        assertEquals("25", Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1])
        assertTrue(compat.contains("netCalls: 25,"))
    }

    @Test
    fun olderComputersDoNotSeeNetCalls() {
        // MeshUp-Anrufe sieht jeder Computer, Anrufe über eine Bridge erst ab Stufe 25 (ältere zeigten „Ende-zu-Ende“).
        assertTrue(DesktopNetCalls.shown(null, call(null)))
        assertTrue(DesktopNetCalls.shown(3, call(null)))
        assertFalse(DesktopNetCalls.shown(24, call(wa)))
        assertFalse(DesktopNetCalls.shown(null, call(wa)))
        assertTrue(DesktopNetCalls.shown(25, call(wa)))
        assertTrue(DesktopNetCalls.shown(null, null))
    }

    @Test
    fun callEventNamesTheNetwork() {
        assertEquals(listOf("network" to "whatsapp", "netLabel" to "WhatsApp"), DesktopNetCalls.callFields(call(wa)).toList())
        assertEquals(listOf("network" to null, "netLabel" to null), DesktopNetCalls.callFields(call(null)).toList())
    }

    @Test
    fun canCallOnlyAtNetworkChats() {
        assertNull(DesktopNetCalls.canCallField(network = false, callable = true))
        assertEquals(true, DesktopNetCalls.canCallField(network = true, callable = true))
        assertEquals(false, DesktopNetCalls.canCallField(network = true, callable = false))
        // In der Chatliste, der Netz-Info und der Anrufliste.
        assertEquals(2, Regex(""""canCall" to DesktopNetCalls\.canCallField""").findAll(api).count())
        assertTrue(api.contains("canCall = if (shown.network && !shown.group) chat in callable else null"))
    }
}
