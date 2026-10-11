package eu.threedns.meshup.call

import eu.threedns.meshup.audio.AudioRoute
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.mesh.RealtimeHandler
import eu.threedns.meshup.mesh.protocol.CallSignal
import eu.threedns.meshup.mesh.protocol.NetCallRef
import eu.threedns.meshup.networks.NetIds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val NET_BRIDGE = "e0".repeat(32)
private const val NET_CHAT = "!9BGcOc0OXeaev9XHH6v4rg:bridge.meshup.invalid"
private val NET_CONV = NetIds.chat(NET_BRIDGE, NET_CHAT)
private val NET_GHOST = NetIds.ghost(NET_BRIDGE, "whatsapp", "@whatsapp_lid-1:bridge.meshup.invalid")

/**
 * Gegenseite ohne CallManager: schreibt mit, was ankommt, und antwortet auf Zuruf – wie eine ältere Version ohne `upgrade`
 * bzw. wie die Bridge (meshcall), die den Wechsel zu Video nach demselben Vertrag spricht.
 */
private class RawPeer(private val sim: SimCallNetwork, val phone: SimPhone) : RealtimeHandler {
    val signals = mutableListOf<CallSignal>()

    override fun onCallSignal(peerKey: String, signal: CallSignal) {
        signals += signal
    }

    override fun onCallAudio(peerKey: String, data: ByteArray) = Unit
    override fun onCallVideo(peerKey: String, data: ByteArray) = Unit
    override fun onPeerLinkChanged(peerKey: String, connected: Boolean) = Unit

    fun send(to: SimPhone, signal: CallSignal) = sim.send(phone, to.device, signal)

    fun described(): List<String> = signals.map { SimCallNetwork.describe(it) }
}

/**
 * Im laufenden Sprachanruf zu Video wechseln (CallSignal.VIDEO_REQUEST/ACCEPT/DECLINE, CallSignal.upgrade, [CallUpgrade]):
 * mit echten CallManagern im simulierten Netz – Anfrage, Annahme, Ablehnung, Ablauf, Zurückziehen, gleichzeitige Anfragen,
 * Gegenüber ohne `upgrade`, Anrufe über eine Bridge und Gruppenanrufe.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VideoSwitchTest {
    /** Carl ruft Ben an, Ben nimmt an – ein laufender Sprachanruf zwischen zwei aktuellen Versionen. */
    private fun TestScope.voiceCall(sim: SimCallNetwork): Pair<SimPhone, SimPhone> {
        val carl = sim.phone("Carl", CARL)
        val ben = sim.phone("Ben", BEN)
        ben.dir.contact(CARL, "Carl")
        carl.dir.contact(BEN, "Ben")
        sim.link(carl, ben)
        runCurrent()
        assertNull(carl.calls.startCall(BEN))
        runCurrent()
        ben.calls.accept()
        runCurrent()
        assertEquals(CallPhase.CONNECTED, carl.phase)
        assertEquals(CallPhase.CONNECTED, ben.phase)
        return carl to ben
    }

    private fun SimCallNetwork.signalsOf(from: SimPhone, type: Int) = sent.filter { it.first == from.device && it.third.type == type }.map { it.third }

    @Test
    fun offerAndAcceptSayUpgradeAndTheVideoButtonAppears() = simCalls { sim ->
        val (carl, ben) = voiceCall(sim)
        assertTrue(sim.signalsOf(carl, CallSignal.OFFER).single().upgrade)
        assertTrue(sim.signalsOf(ben, CallSignal.ACCEPT).single().upgrade)
        assertTrue(carl.state!!.peerUpgrade)
        assertTrue(ben.state!!.peerUpgrade)
        assertEquals(VideoSwitch.REQUEST, carl.calls.videoSwitch())
        assertEquals(VideoSwitch.REQUEST, ben.calls.videoSwitch())
    }

    @Test
    fun requestAndAcceptSwitchBothSidesToVideo() = simCalls { sim ->
        val (carl, ben) = voiceCall(sim)
        assertEquals(AudioRoute.EARPIECE, carl.state!!.route)
        assertTrue(carl.calls.requestVideo())
        runCurrent()
        // Ich frage: meine Kamera läuft als Vorschau, der Anruf ist noch ein Sprachanruf.
        carl.state!!.let {
            assertEquals(VideoRequest.SENT, it.videoRequest)
            assertTrue(it.cameraOn)
            assertFalse(it.video)
            assertEquals("call_video_switch_waiting[Ben]", CallUpgrade.notice(it, NameTexts))
        }
        assertEquals(VideoSwitch.WAITING, carl.calls.videoSwitch())
        assertEquals(VideoRequest.RECEIVED, ben.state!!.videoRequest)
        assertEquals(VideoSwitch.ANSWER, ben.calls.videoSwitch())
        // Auffällig: Anklopf-Ton und Vibrieren beim Angefragten.
        assertEquals(1, ben.platform.videoAlerts)
        assertEquals(0, carl.platform.videoAlerts)
        // Im Sprachanruf meldet niemand eine Kamera.
        assertTrue(sim.trace.none { "VIDEO_ON" in it || "VIDEO_OFF" in it })

        ben.calls.answerVideoRequest(accept = true)
        runCurrent()
        for (p in listOf(carl, ben)) {
            val s = p.state!!
            assertTrue(p.name, s.video)
            assertTrue(p.name, s.cameraOn)
            assertTrue(p.name, s.remoteCameraOn)
            assertNull(p.name, s.videoRequest)
            assertEquals(p.name, VideoSwitch.NONE, p.calls.videoSwitch())
            // Wie bei Videoanrufen: Lautsprecher (ohne Headset).
            assertEquals(p.name, AudioRoute.SPEAKER, s.route)
        }
        assertEquals(listOf("OFFER", "VIDEO_REQUEST", "KEYFRAME"), sim.signals(carl, ben).filter { it != "VIDEO_OFF" })
        assertEquals(listOf("RINGING", "ACCEPT", "VIDEO_ACCEPT", "KEYFRAME"), sim.signals(ben, carl).filter { it != "VIDEO_OFF" })

        // In Anrufliste und Chat steht danach ein Videoanruf.
        after(5_000)
        carl.calls.hangUp()
        runCurrent()
        assertTrue(carl.dir.log.values.single().video)
        assertTrue(ben.dir.log.values.single().video)
    }

    @Test
    fun declinedStaysVoiceWithAShortNotice() = simCalls { sim ->
        val (carl, ben) = voiceCall(sim)
        carl.calls.requestVideo()
        runCurrent()
        ben.calls.answerVideoRequest(accept = false)
        runCurrent()
        assertEquals(listOf("VIDEO_DECLINE declined"), sim.signals(ben, carl).filter { it.startsWith("VIDEO") })
        carl.state!!.let {
            assertFalse(it.video)
            assertFalse(it.cameraOn)
            assertNull(it.videoRequest)
            assertEquals("call_video_switch_declined", it.videoNotice)
            assertEquals("call_video_switch_declined", CallUpgrade.notice(it, NameTexts))
        }
        // Anrufbildschirm nicht zu sehen: auch als Toast.
        assertEquals(listOf("call_video_switch_declined"), carl.platform.toasts)
        assertNull(ben.state!!.videoRequest)
        assertFalse(ben.state!!.video)
        // Der Hinweis verschwindet von selbst; danach kann man erneut fragen.
        after(CallUpgrade.NOTICE_MS)
        assertNull(carl.state!!.videoNotice)
        assertEquals(VideoSwitch.REQUEST, carl.calls.videoSwitch())
        after(10_000)
        carl.calls.hangUp()
        runCurrent()
        assertFalse(carl.dir.log.values.single().video)
    }

    @Test
    fun requestExpiresAfterThirtySeconds() = simCalls { sim ->
        val (carl, ben) = voiceCall(sim)
        carl.calls.requestVideo()
        runCurrent()
        after(CallUpgrade.REQUEST_TIMEOUT_MS - 1_000)
        assertEquals(VideoRequest.SENT, carl.state!!.videoRequest)
        assertEquals(VideoRequest.RECEIVED, ben.state!!.videoRequest)
        after(1_000)
        assertEquals(listOf("VIDEO_REQUEST", "VIDEO_DECLINE expired"), sim.signals(carl, ben).filter { it.startsWith("VIDEO") })
        assertNull(carl.state!!.videoRequest)
        assertFalse(carl.state!!.cameraOn)
        assertEquals("call_video_switch_expired", carl.state!!.videoNotice)
        // Beim Angefragten verschwindet die Anfrage.
        assertNull(ben.state!!.videoRequest)
        assertFalse(ben.state!!.video)
        assertEquals(CallPhase.CONNECTED, ben.phase)
    }

    @Test
    fun withdrawnRequestDisappearsOnTheOtherSide() = simCalls { sim ->
        val (carl, ben) = voiceCall(sim)
        carl.calls.requestVideo()
        runCurrent()
        // Kamera aus, solange ich frage = zurückziehen.
        carl.calls.setCameraOn(false)
        runCurrent()
        assertEquals("VIDEO_DECLINE withdrawn", sim.signals(carl, ben).last())
        assertNull(carl.state!!.videoRequest)
        assertNull(carl.state!!.videoNotice)
        assertNull(ben.state!!.videoRequest)
        assertFalse(ben.state!!.video)
        // Antworten geht danach nicht mehr.
        ben.calls.answerVideoRequest(accept = true)
        runCurrent()
        assertFalse(ben.state!!.video)
        assertFalse(carl.state!!.video)
    }

    @Test
    fun crossingWithdrawAndAcceptEndsAsVideoOnBothSides() = simCalls { sim ->
        val (carl, ben) = voiceCall(sim)
        carl.calls.requestVideo()
        runCurrent()
        // Ben nimmt an, während Carl zurückzieht – beides ist unterwegs.
        ben.calls.answerVideoRequest(accept = true)
        carl.calls.cancelVideoRequest()
        runCurrent()
        // Das ACCEPT gilt: Carl wechselt (ohne eigene Kamera, er wollte nicht mehr), Ben bestätigt sein ACCEPT noch einmal.
        assertTrue(carl.state!!.video)
        assertFalse(carl.state!!.cameraOn)
        assertTrue(ben.state!!.video)
        assertTrue(ben.state!!.cameraOn)
        assertEquals(2, sim.signals(ben, carl).count { it == "VIDEO_ACCEPT" })
    }

    @Test
    fun simultaneousRequestsCountAsAcceptance() = simCalls { sim ->
        val (carl, ben) = voiceCall(sim)
        assertTrue(carl.calls.requestVideo())
        assertTrue(ben.calls.requestVideo())
        runCurrent()
        for (p in listOf(carl, ben)) {
            assertTrue(p.name, p.state!!.video)
            assertTrue(p.name, p.state!!.cameraOn)
            assertNull(p.name, p.state!!.videoRequest)
        }
        assertEquals(1, sim.signals(carl, ben).count { it == "VIDEO_ACCEPT" })
        assertEquals(1, sim.signals(ben, carl).count { it == "VIDEO_ACCEPT" })
        // Nichts läuft mehr ab.
        after(CallUpgrade.REQUEST_TIMEOUT_MS + CallUpgrade.RECEIVED_SLACK_MS)
        assertTrue(sim.trace.none { "VIDEO_DECLINE" in it })
        assertTrue(carl.state!!.video)
    }

    @Test
    fun requestAgainWhenTheLinkComesBack() = simCalls { sim ->
        val (carl, ben) = voiceCall(sim)
        sim.unlink(carl, ben)
        runCurrent()
        // Ohne Verbindung geht die Anfrage nicht hinaus – und gilt dann auch nicht.
        assertFalse(carl.calls.requestVideo())
        assertNull(carl.state!!.videoRequest)
        sim.link(carl, ben)
        runCurrent()
        assertTrue(carl.calls.requestVideo())
        runCurrent()
        // Neue Verbindung (Netzwechsel): Die offene Anfrage geht noch einmal hinaus, drüben bleibt es eine.
        sim.unlink(carl, ben)
        runCurrent()
        sim.link(carl, ben)
        runCurrent()
        assertEquals(2, sim.signals(carl, ben).count { it == "VIDEO_REQUEST" })
        assertEquals(VideoRequest.RECEIVED, ben.state!!.videoRequest)
        ben.calls.answerVideoRequest(accept = true)
        runCurrent()
        assertTrue(carl.state!!.video)
    }

    @Test
    fun peerWithoutUpgradeGetsNoRequest() = simCalls { sim ->
        val carl = sim.phone("Carl", CARL)
        val old = sim.phone("Alt", DORA)
        val peer = RawPeer(sim, old)
        old.handler = peer
        sim.link(carl, old)
        runCurrent()
        assertNull(carl.calls.startCall(DORA))
        runCurrent()
        val callId = carl.state!!.callId
        // Eine ältere Version nimmt ohne upgrade an.
        peer.send(carl, CallSignal(callId, CallSignal.RINGING))
        peer.send(carl, CallSignal(callId, CallSignal.ACCEPT))
        runCurrent()
        assertEquals(CallPhase.CONNECTED, carl.phase)
        assertFalse(carl.state!!.peerUpgrade)
        assertEquals(VideoSwitch.OLD_PEER, carl.calls.videoSwitch())
        assertEquals("call_video_switch_old_peer", CallUpgrade.hint(carl.state, VideoSwitch.OLD_PEER, NameTexts))
        assertFalse(carl.calls.requestVideo())
        runCurrent()
        assertEquals(listOf("OFFER"), peer.described())
        assertNull(carl.state!!.videoRequest)
    }

    @Test
    fun incomingRequestDisappearsEvenIfTheExpiryIsLost() = simCalls { sim ->
        val ben = sim.phone("Ben", BEN)
        val other = sim.phone("Alt", DORA)
        val peer = RawPeer(sim, other)
        other.handler = peer
        sim.link(ben, other)
        runCurrent()
        peer.send(ben, CallSignal("c-raw", CallSignal.OFFER, upgrade = true))
        runCurrent()
        assertTrue(ben.state!!.peerUpgrade)
        // Eine Anfrage vor dem Verbinden zählt nicht …
        peer.send(ben, CallSignal("c-raw", CallSignal.VIDEO_REQUEST))
        runCurrent()
        assertNull(ben.state!!.videoRequest)
        ben.calls.accept()
        runCurrent()
        // … danach schon – hier ohne Antwort und ohne „abgelaufen“ der Gegenseite.
        peer.send(ben, CallSignal("c-raw", CallSignal.VIDEO_REQUEST))
        runCurrent()
        assertEquals(VideoRequest.RECEIVED, ben.state!!.videoRequest)
        // Doppelt: bleibt eine Anfrage.
        peer.send(ben, CallSignal("c-raw", CallSignal.VIDEO_REQUEST))
        runCurrent()
        after(CallUpgrade.REQUEST_TIMEOUT_MS + CallUpgrade.RECEIVED_SLACK_MS)
        assertNull(ben.state!!.videoRequest)
        assertFalse(ben.state!!.video)
        // Ein ACCEPT, um das hier niemand gebeten hat, ändert nichts.
        peer.send(ben, CallSignal("c-raw", CallSignal.VIDEO_ACCEPT))
        runCurrent()
        assertFalse(ben.state!!.video)
        // Fragt die Gegenseite, obwohl schon Video läuft (ACCEPT verloren), bestätigt es das noch einmal.
        peer.send(ben, CallSignal("c-raw", CallSignal.VIDEO_REQUEST))
        runCurrent()
        ben.calls.answerVideoRequest(accept = true)
        runCurrent()
        assertTrue(ben.state!!.video)
        peer.send(ben, CallSignal("c-raw", CallSignal.VIDEO_REQUEST))
        runCurrent()
        assertEquals(2, peer.described().count { it == "VIDEO_ACCEPT" })
    }

    @Test
    fun acceptWithoutCameraPermissionContinuesWithoutOwnPicture() = simCalls { sim ->
        val (carl, ben) = voiceCall(sim)
        carl.calls.requestVideo()
        runCurrent()
        ben.calls.answerVideoRequest(accept = true, camera = false)
        runCurrent()
        assertTrue(ben.state!!.video)
        assertFalse(ben.state!!.cameraOn)
        assertTrue(carl.state!!.video)
        assertTrue(carl.state!!.cameraOn)
    }

    // ---------------------------------------------------------------- über eine Bridge

    private fun TestScope.netCall(sim: SimCallNetwork, caps: String, bridgeUpgrade: Boolean): Pair<SimPhone, RawPeer> {
        val anna = sim.phone("Anna", ANNA)
        val b = sim.phone("Bridge", NET_BRIDGE)
        val bridge = RawPeer(sim, b)
        b.handler = bridge
        anna.bridges += NET_BRIDGE
        anna.callBridges += NET_BRIDGE
        val conv = ConversationEntity(
            id = NET_CONV, type = ConversationType.NETWORK, peerKey = NET_GHOST, title = "Jürgen", createdAt = 1, lastActivity = 1,
            network = "whatsapp", bridgeKey = NET_BRIDGE, remoteChatId = NET_CHAT, netKind = "dm", capabilities = caps,
        )
        anna.dir.conversations[NET_CONV] = conv
        anna.dir.netChats[NET_BRIDGE to NET_CHAT] = NetChatInfo(conv, "Jürgen", null)
        sim.link(anna, b)
        runCurrent()
        assertNull(anna.calls.startNetCall(conv))
        runCurrent()
        val offer = bridge.signals.single()
        assertTrue(offer.upgrade)
        bridge.send(anna, CallSignal(offer.callId, CallSignal.ACCEPT, net = NetCallRef(NET_CHAT, callId = "WA1"), upgrade = bridgeUpgrade))
        runCurrent()
        assertEquals(CallPhase.CONNECTED, anna.phase)
        return anna to bridge
    }

    @Test
    fun netCallSwitchesToVideoOnlyWhereTheChatAndTheBridgeCan() = simCalls { sim ->
        val (anna, bridge) = netCall(sim, VIDEO_CAPS_JSON, bridgeUpgrade = true)
        assertEquals(VideoSwitch.REQUEST, anna.calls.videoSwitch())
        assertTrue(anna.calls.requestVideo())
        runCurrent()
        val request = bridge.signals.last()
        assertEquals(CallSignal.VIDEO_REQUEST, request.type)
        // Wie jedes Signal eines Netz-Anrufs mit dem Netz-Chat (das Gateway wählt danach die Bridge).
        assertEquals(NET_CHAT, request.net?.chatId)
        bridge.send(anna, CallSignal(request.callId, CallSignal.VIDEO_ACCEPT, net = NetCallRef(NET_CHAT, callId = "WA1")))
        runCurrent()
        assertTrue(anna.state!!.video)
        assertEquals(CallSignal.KEYFRAME, bridge.signals.last().type)
        assertEquals(NET_CHAT, bridge.signals.last().net?.chatId)
        // Netz-Anrufe trägt nur die Bridge in die Anrufliste ein.
        anna.calls.hangUp()
        runCurrent()
        assertTrue(anna.dir.log.isEmpty())
    }

    @Test
    fun netCallWithoutVideoCapsOrUpgradeHasNoSwitch() = simCalls { sim ->
        val (anna, bridge) = netCall(sim, CALL_CAPS_JSON, bridgeUpgrade = true)
        assertEquals(VideoSwitch.NET_NO_VIDEO, anna.calls.videoSwitch())
        assertEquals("call_video_switch_net[WhatsApp]", CallUpgrade.hint(anna.state, VideoSwitch.NET_NO_VIDEO, NameTexts))
        assertFalse(anna.calls.requestVideo())
        runCurrent()
        assertTrue(bridge.signals.none { it.type == CallSignal.VIDEO_REQUEST })
        anna.calls.hangUp()
        after(2_000)

        // Chat mit Video, aber der Anruf im Netz kann es nicht (kein upgrade im ACCEPT der Bridge).
        val sim2 = SimCallNetwork(sim.dispatcher)
        try {
            val (anna2, _) = netCall(sim2, VIDEO_CAPS_JSON, bridgeUpgrade = false)
            assertEquals(VideoSwitch.NET_NO_VIDEO, anna2.calls.videoSwitch())
        } finally {
            sim2.close()
        }
    }

    @Test
    fun incomingNetRequestCanBeAccepted() = simCalls { sim ->
        val (anna, bridge) = netCall(sim, VIDEO_CAPS_JSON, bridgeUpgrade = true)
        val callId = anna.state!!.callId
        bridge.send(anna, CallSignal(callId, CallSignal.VIDEO_REQUEST, net = NetCallRef(NET_CHAT, callId = "WA1")))
        runCurrent()
        assertEquals(VideoRequest.RECEIVED, anna.state!!.videoRequest)
        anna.calls.answerVideoRequest(accept = true)
        runCurrent()
        assertTrue(anna.state!!.video)
        val accept = bridge.signals.first { it.type == CallSignal.VIDEO_ACCEPT }
        assertEquals(NET_CHAT, accept.net?.chatId)
    }

    @Test
    fun whatsAppDeclinesExpiresAndWithdraws() = simCalls { sim ->
        val (anna, bridge) = netCall(sim, VIDEO_CAPS_JSON, bridgeUpgrade = true)
        val callId = anna.state!!.callId
        val ref = NetCallRef(NET_CHAT, callId = "WA1")
        // Meine Anfrage: WhatsApp lehnt ab (0) …
        anna.calls.requestVideo()
        runCurrent()
        bridge.send(anna, CallSignal(callId, CallSignal.VIDEO_DECLINE, CallSignal.UPGRADE_DECLINED, net = ref))
        runCurrent()
        assertNull(anna.state!!.videoRequest)
        assertEquals("call_video_switch_declined", anna.state!!.videoNotice)
        // … bzw. gibt drüben nach wenigen Sekunden ohne Antwort auf (2) – nicht erst nach unseren 30 s.
        after(CallUpgrade.NOTICE_MS)
        anna.calls.requestVideo()
        runCurrent()
        after(5_000)
        bridge.send(anna, CallSignal(callId, CallSignal.VIDEO_DECLINE, CallSignal.UPGRADE_EXPIRED, net = ref))
        runCurrent()
        assertNull(anna.state!!.videoRequest)
        assertEquals("call_video_switch_expired", anna.state!!.videoNotice)
        assertFalse(anna.state!!.video)

        // Anfrage aus WhatsApp, das Handy zieht sie zurück (1) bzw. sie läuft dort ab (2): Die Karte verschwindet.
        for (reason in listOf(CallSignal.UPGRADE_WITHDRAWN, CallSignal.UPGRADE_EXPIRED)) {
            bridge.send(anna, CallSignal(callId, CallSignal.VIDEO_REQUEST, net = ref))
            runCurrent()
            assertEquals(VideoRequest.RECEIVED, anna.state!!.videoRequest)
            bridge.send(anna, CallSignal(callId, CallSignal.VIDEO_DECLINE, reason, net = ref))
            runCurrent()
            assertNull(anna.state!!.videoRequest)
            assertFalse(anna.state!!.video)
        }
        assertEquals(2, anna.platform.videoAlerts)
        // Nichts davon ging als eigene Ablehnung zurück.
        assertTrue(bridge.signals.none { it.type == CallSignal.VIDEO_DECLINE && it.reason == CallSignal.UPGRADE_DECLINED })
    }

    // ---------------------------------------------------------------- Gruppen

    @Test
    fun cameraInAGroupVoiceCallMakesItAGroupVideoCall() = simCalls { sim ->
        val ben = sim.phone("Ben", BEN)
        val carl = sim.phone("Carl", CARL)
        val dora = sim.phone("Dora", DORA)
        listOf(ben, carl, dora).forEach { it.dir.group("g1", "Familie", listOf(BEN, CARL, DORA)) }
        sim.linkAll(ben, carl, dora)
        runCurrent()
        assertNull(ben.calls.startGroupCall("g1"))
        runCurrent()
        carl.calls.accept()
        dora.calls.accept()
        runCurrent()
        for (p in listOf(ben, carl, dora)) {
            assertTrue(p.name, p.state!!.participants.filter { it.state == PeerState.JOINED }.all { it.upgrade })
            assertEquals(p.name, VideoSwitch.CAMERA, p.calls.videoSwitch())
        }

        assertTrue(carl.calls.requestVideo())
        runCurrent()
        // Ohne Rückfrage: Alle sind jetzt im Gruppen-Videoanruf, die Kamera nur bei Carl an.
        for (p in listOf(ben, carl, dora)) assertTrue(p.name, p.state!!.video)
        assertTrue(carl.state!!.cameraOn)
        assertFalse(ben.state!!.cameraOn)
        assertFalse(dora.state!!.cameraOn)
        assertTrue(sim.sent.any { it.first == CARL && it.third.type == CallSignal.PRESENT && it.third.video })
        assertTrue(sim.trace.none { "VIDEO_REQUEST" in it })
        // Einladen zählt jetzt mit der Höchstzahl der Gruppen-Videoanrufe.
        after(5_000)
        ben.calls.hangUp()
        carl.calls.hangUp()
        dora.calls.hangUp()
        runCurrent()
        assertTrue(carl.dir.log.values.single().video)
        assertTrue(ben.dir.log.values.single().video)
    }

    @Test
    fun tooManyForAGroupVideoCall() = simCalls { sim ->
        val keys = listOf(BEN, CARL, DORA, ANNA, ANNA_B)
        val phones = keys.mapIndexed { i, k -> sim.phone("P$i", k) }
        phones.forEach { it.dir.group("g1", "Alle", keys) }
        sim.linkAll(*phones.toTypedArray())
        runCurrent()
        assertNull(phones[0].calls.startGroupCall("g1"))
        runCurrent()
        phones.drop(1).forEach { it.calls.accept() }
        runCurrent()
        assertEquals(VideoSwitch.GROUP_TOO_MANY, phones[0].calls.videoSwitch())
        assertEquals("call_video_switch_group_too_many[4]", CallUpgrade.hint(phones[0].state, VideoSwitch.GROUP_TOO_MANY, NameTexts))
        assertFalse(phones[0].calls.requestVideo())
        runCurrent()
        assertTrue(phones.all { it.state?.video == false })
    }
}

/** Ressourcen-Name statt Text, mit Argumenten in eckigen Klammern – Tests vergleichen mit „call_video_switch_net[WhatsApp]“. */
internal object NameTexts : eu.threedns.meshup.data.TextSource {
    override fun get(id: Int, vararg args: Any): String = FakeCallPlatform.nameOf(id) + if (args.isEmpty()) "" else args.joinToString(",", "[", "]")
    override fun plural(id: Int, count: Int, vararg args: Any): String = get(id, *args)
}

private const val CALL_CAPS_JSON = """{"call":{"audio":true,"video":false}}"""
private const val VIDEO_CAPS_JSON = """{"call":{"audio":true,"video":true}}"""
