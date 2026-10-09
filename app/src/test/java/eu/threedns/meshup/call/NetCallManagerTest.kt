package eu.threedns.meshup.call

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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val BRIDGE = "e0".repeat(32)
private const val CHAT_ID = "!9BGcOc0OXeaev9XHH6v4rg:bridge.meshup.invalid"
private const val GHOST_ID = "@whatsapp_lid-227100908883975:bridge.meshup.invalid"
private const val WA_CALL = "2B6C9E0F4A1D3C5E7F9A1B3D5F7E9C0A"
private const val LOGIN = "4935017672414"
private const val IN_CALL = "6f1c0d2a-5b7e-4c1d-9a3f-0e2d4c6b8a10"
private val CONV = NetIds.chat(BRIDGE, CHAT_ID)
private val GHOST = NetIds.ghost(BRIDGE, "whatsapp", GHOST_ID)
private const val CALL_CAPS = """{"call":{"audio":true,"video":false}}"""
private const val VIDEO_CAPS = """{"call":{"audio":true,"video":true}}"""

/**
 * Die Bridge im Test: ein Gerät im simulierten Netz, das statt eines CallManagers mitschreibt, was ankommt, und auf Zuruf
 * antwortet – so wie meshup-bridge pkg/meshcall (Session) es täte.
 */
private class FakeBridge(private val sim: SimCallNetwork, val phone: SimPhone) : RealtimeHandler {
    val signals = mutableListOf<CallSignal>()
    val audioFrom = mutableListOf<String>()

    override fun onCallSignal(peerKey: String, signal: CallSignal) {
        signals += signal
    }

    override fun onCallAudio(peerKey: String, data: ByteArray) {
        audioFrom += peerKey
    }

    override fun onCallVideo(peerKey: String, data: ByteArray) = Unit
    override fun onPeerLinkChanged(peerKey: String, connected: Boolean) = Unit

    fun send(to: SimPhone, signal: CallSignal) = sim.send(phone, to.device, signal)

    /** Signale kurz beschrieben, wie im Protokoll der Simulation („OFFER [net]“). */
    fun described(): List<String> = signals.map { SimCallNetwork.describe(it) }

    fun ref(callId: String? = WA_CALL, error: String? = null, where: String? = null) = NetCallRef(CHAT_ID, callId = callId, error = error, where = where)

    /** So bietet die Bridge einen Anruf aus WhatsApp an (Entwurf §4.1, Schritt 5). */
    fun offer(callId: String = IN_CALL, video: Boolean = false) = CallSignal(
        callId, CallSignal.OFFER, video = video,
        net = NetCallRef(CHAT_ID, callId = WA_CALL, login = LOGIN, sender = GHOST_ID, name = "Jürgen 👋", network = "whatsapp"),
    )
}

private class NetSetup(val anna: SimPhone, val bridge: FakeBridge, val conv: ConversationEntity)

/** Anna mit gekoppelter Bridge B (call.v2 nach [callMedia]) und dem WhatsApp-Einzelchat mit Jürgen ([caps] des Chats). */
@OptIn(ExperimentalCoroutinesApi::class)
private fun TestScope.netSetup(sim: SimCallNetwork, callMedia: Boolean = true, caps: String? = CALL_CAPS, linked: Boolean = true): NetSetup {
    val anna = sim.phone("Anna", ANNA)
    val b = sim.phone("Bridge", BRIDGE)
    val bridge = FakeBridge(sim, b)
    b.handler = bridge
    anna.bridges += BRIDGE
    if (callMedia) anna.callBridges += BRIDGE
    anna.dir.contact(BRIDGE, "WhatsApp-Bridge")
    val conv = ConversationEntity(
        id = CONV, type = ConversationType.NETWORK, peerKey = GHOST, title = "Jürgen", createdAt = 1, lastActivity = 1, network = "whatsapp",
        bridgeKey = BRIDGE, remoteChatId = CHAT_ID, netKind = "dm", capabilities = caps, netLogin = LOGIN,
    )
    anna.dir.conversations[CONV] = conv
    anna.dir.netChats[BRIDGE to CHAT_ID] = NetChatInfo(conv, "Jürgen", "/net/juergen.jpg")
    if (linked) sim.link(anna, b)
    runCurrent()
    return NetSetup(anna, bridge, conv)
}

/** Netz-Anrufe schreiben nie selbst in Anrufliste, Abgleich oder „verpasst“ – das macht die Bridge (NetEvent call). */
private fun assertNothingLogged(p: SimPhone) {
    assertTrue("Anrufliste: ${p.dir.log}", p.dir.log.isEmpty())
    assertTrue("Abgleich: ${p.dir.shared}", p.dir.shared.isEmpty())
    assertTrue("verpasst: ${p.platform.missed}", p.platform.missed.isEmpty())
}

/** Jedes Signal an die Bridge trägt den Netz-Chat – sonst könnte das Gateway mit mehreren Bridges nicht routen. */
private fun assertAllWithNet(bridge: FakeBridge) {
    assertTrue(bridge.signals.isNotEmpty())
    for (s in bridge.signals) assertEquals("${SimCallNetwork.describe(s)} ohne Netz-Chat", CHAT_ID, s.net?.chatId)
}

/**
 * Sprachanrufe mit WhatsApp-Kontakten über die eigene Bridge (Stufe 3 „Bridge in der Mitte“, Entwurf §4.1–§4.4): Für den
 * CallManager ist B das Gerät der Gegenseite, das Gegenüber ein Kontakt im Netz.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NetCallManagerTest {
    // ---------------------------------------------------------------- ausgehend

    @Test
    fun outgoingCallRingsConnectsAndSendsAudioOnlyToTheBridge() = simCalls { sim ->
        val (anna, bridge, conv) = netSetup(sim).let { Triple(it.anna, it.bridge, it.conv) }
        val pc = FakeMediaDevice("PC")

        assertNull(anna.calls.startNetCall(conv, pc))
        runCurrent()
        val offer = bridge.signals.single()
        assertEquals(CallSignal.OFFER, offer.type)
        assertFalse(offer.video)
        assertEquals(NetCallRef(CHAT_ID, login = LOGIN, network = "whatsapp"), offer.net)
        val s = anna.state!!
        assertEquals(CallPhase.CALLING, s.phase)
        assertEquals(GHOST, s.peerKey)
        assertEquals(CONV, s.conversationId)
        assertEquals(BRIDGE, s.net?.bridgeKey)
        assertEquals("WhatsApp", s.net?.label)
        assertEquals("Jürgen", s.name)
        assertEquals("/net/juergen.jpg", s.avatarPath)
        assertEquals(setOf(BRIDGE), anna.callPeers)
        // Zurückgerufen: der Hinweis auf den verpassten Anruf am Netz-Chat geht weg.
        assertTrue(CONV in anna.platform.missedCancelled)

        bridge.send(anna, CallSignal(offer.callId, CallSignal.RINGING, net = bridge.ref()))
        runCurrent()
        assertEquals(CallPhase.RINGING, anna.phase)
        bridge.send(anna, CallSignal(offer.callId, CallSignal.ACCEPT, net = bridge.ref()))
        runCurrent()
        assertEquals(CallPhase.CONNECTED, anna.phase)

        // Ton: von B an den Computer (als das Gegenüber), vom Computer nur an B.
        sim.sendAudio(bridge.phone, ANNA, ByteArray(165))
        assertEquals(listOf(GHOST), pc.audioFrom)
        anna.calls.deviceAudio(pc, ByteArray(165))
        assertEquals(listOf(ANNA to BRIDGE), sim.audio.filter { it.first == ANNA })

        after(30_000)
        anna.calls.hangUp()
        runCurrent()
        assertEquals(listOf("OFFER [net]", "END [net]"), bridge.described())
        assertAllWithNet(bridge)
        assertEquals(CallPhase.ENDED, anna.phase)
        assertNothingLogged(anna)
        after(2_000)
        assertNull(anna.state)
    }

    @Test
    fun rejectionsFromTheNetworkSayWhy() = simCalls { sim ->
        val (anna, bridge, conv) = netSetup(sim).let { Triple(it.anna, it.bridge, it.conv) }

        anna.calls.startNetCall(conv)
        runCurrent()
        bridge.send(anna, CallSignal(bridge.signals.last().callId, CallSignal.REJECT, CallSignal.REASON_NET_FAILED, net = bridge.ref(callId = null, error = NetCallRef.ERROR_PRIVACY)))
        runCurrent()
        assertEquals("net_call_failed_detail", anna.state?.endReason)
        after(2_000)

        anna.calls.startNetCall(conv)
        runCurrent()
        bridge.send(anna, CallSignal(bridge.signals.last().callId, CallSignal.REJECT, CallSignal.REASON_NET_FAILED, net = bridge.ref(callId = null)))
        runCurrent()
        assertEquals("net_call_failed", anna.state?.endReason)
        after(2_000)

        // Ersatz-Ablehnung des Gateways (keine Bridge mit Anrufen erreichbar): ohne net.
        anna.calls.startNetCall(conv)
        runCurrent()
        bridge.send(anna, CallSignal(bridge.signals.last().callId, CallSignal.REJECT, CallSignal.REASON_NET_UNAVAILABLE))
        runCurrent()
        assertEquals("net_call_unavailable", anna.state?.endReason)
        after(2_000)

        // Abgelehnt bzw. besetzt bei WhatsApp: wie bei MeshUp-Anrufen.
        anna.calls.startNetCall(conv)
        runCurrent()
        bridge.send(anna, CallSignal(bridge.signals.last().callId, CallSignal.REJECT, CallSignal.REASON_BUSY, net = bridge.ref()))
        runCurrent()
        assertEquals("call_end_busy", anna.state?.endReason)
        after(2_000)
        assertNothingLogged(anna)
    }

    @Test
    fun noAnswerFromTheNetworkAndFromTheAppTimer() = simCalls { sim ->
        val (anna, bridge, conv) = netSetup(sim).let { Triple(it.anna, it.bridge, it.conv) }

        anna.calls.startNetCall(conv)
        runCurrent()
        val id = bridge.signals.last().callId
        bridge.send(anna, CallSignal(id, CallSignal.RINGING, net = bridge.ref()))
        runCurrent()
        bridge.send(anna, CallSignal(id, CallSignal.END, CallSignal.REASON_NO_ANSWER, net = bridge.ref()))
        runCurrent()
        assertEquals("call_end_no_answer", anna.state?.endReason)
        assertFalse(anna.platform.ringback)
        after(2_000)

        // Die Bridge meldet nichts: Nach 45 s legt die App auf (END an B, mit Netz-Chat).
        anna.calls.startNetCall(conv)
        runCurrent()
        bridge.send(anna, CallSignal(bridge.signals.last().callId, CallSignal.RINGING, net = bridge.ref()))
        after(46_000)
        assertEquals("call_end_no_answer", anna.state?.endReason)
        assertEquals("END [net]", bridge.described().last())
        assertNothingLogged(anna)
    }

    @Test
    fun bridgeIsConnectedFirstOrTheCallFailsClearly() = simCalls { sim ->
        val setup = netSetup(sim, linked = false)
        val (anna, bridge, conv) = Triple(setup.anna, setup.bridge, setup.conv)

        // Keine Verbindung zu B, und sie kommt nicht: klare Meldung nach der Frist.
        assertNull(anna.calls.startNetCall(conv))
        runCurrent()
        assertEquals(listOf(BRIDGE), anna.linkRequests)
        assertEquals(setOf(BRIDGE), anna.callPeers)
        assertTrue(bridge.signals.isEmpty())
        after(CallManager.NET_LINK_TIMEOUT_MS)
        assertEquals("net_call_bridge_unreachable", anna.state?.endReason)
        assertNothingLogged(anna)
        after(2_000)

        // Die Verbindung kommt auf die Anfrage hin: dann geht das OFFER raus.
        anna.onRequestLink = { sim.link(anna, bridge.phone) }
        assertNull(anna.calls.startNetCall(conv))
        runCurrent()
        assertEquals(listOf("OFFER [net]"), bridge.described())
        assertEquals(CallPhase.CALLING, anna.phase)
        after(CallManager.NET_LINK_TIMEOUT_MS)
        assertEquals(CallPhase.CALLING, anna.phase)
    }

    @Test
    fun onlyCallableChatsCanBeCalled() = simCalls { sim ->
        val setup = netSetup(sim, callMedia = false)
        val anna = setup.anna
        // Bridge ohne call.v2 (älteres Gateway, Anrufe aus): nichts geht raus.
        assertEquals("net_call_not_callable", anna.calls.startNetCall(setup.conv))
        anna.callBridges += BRIDGE
        // Chat ohne Fähigkeit „call“ (Gateway mit mehreren Bridges), Gruppe, keine gekoppelte Bridge.
        assertEquals("net_call_not_callable", anna.calls.startNetCall(setup.conv.copy(capabilities = null)))
        assertEquals("net_call_not_callable", anna.calls.startNetCall(setup.conv.copy(netKind = "group", peerKey = null)))
        anna.bridges -= BRIDGE
        assertEquals("net_call_not_callable", anna.calls.startNetCall(setup.conv))
        anna.bridges += BRIDGE
        // Über die ID (Anrufliste, Benachrichtigung): nur Netz-Chats.
        assertEquals("net_call_not_callable", anna.calls.startNetCall("unbekannt"))
        // Die Bridge selbst ist kein Gesprächspartner.
        assertEquals("net_call_error_bridge_contact", anna.calls.startCall(BRIDGE))
        runCurrent()
        assertNull(anna.state)
        assertTrue(setup.bridge.signals.isEmpty())
        // Mit allem: es geht – auch über die ID.
        assertNull(anna.calls.startNetCall(CONV))
        runCurrent()
        assertEquals(listOf("OFFER [net]"), setup.bridge.described())
    }

    // ---------------------------------------------------------------- eingehend

    @Test
    fun incomingCallRingsAsWhatsAppCallAndIsAnswered() = simCalls { sim ->
        val (anna, bridge) = netSetup(sim).let { it.anna to it.bridge }

        bridge.send(anna, bridge.offer())
        runCurrent()
        val s = anna.state!!
        assertEquals(CallPhase.INCOMING, s.phase)
        assertEquals(GHOST, s.peerKey)
        assertEquals(CONV, s.conversationId)
        assertEquals("Jürgen", s.name)
        assertEquals("/net/juergen.jpg", s.avatarPath)
        assertEquals(LOGIN, s.net?.login)
        assertEquals(IN_CALL, anna.platform.incoming)
        assertEquals("Jürgen", anna.platform.incomingName)
        assertEquals("net_call_incoming", anna.platform.incomingText)

        anna.calls.accept()
        runCurrent()
        assertEquals(CallPhase.CONNECTED, anna.phase)
        assertEquals(setOf(BRIDGE), anna.callPeers)
        assertNull(anna.platform.incoming)

        after(20_000)
        bridge.send(anna, CallSignal(IN_CALL, CallSignal.END, net = bridge.ref()))
        runCurrent()
        assertEquals(CallPhase.ENDED, anna.phase)
        assertEquals(listOf("RINGING [net]", "ACCEPT [net]"), bridge.described())
        assertAllWithNet(bridge)
        assertNothingLogged(anna)
    }

    @Test
    fun unknownChatRingsWithTheNameFromTheOffer() = simCalls { sim ->
        val setup = netSetup(sim)
        setup.anna.dir.netChats.clear()
        setup.bridge.send(setup.anna, setup.bridge.offer())
        runCurrent()
        val s = setup.anna.state!!
        assertEquals("Jürgen 👋", s.name)
        assertEquals(GHOST, s.peerKey)
        assertEquals(CONV, s.conversationId)
    }

    @Test
    fun declineRejectsTheCallInTheNetwork() = simCalls { sim ->
        val (anna, bridge) = netSetup(sim).let { it.anna to it.bridge }

        bridge.send(anna, bridge.offer())
        runCurrent()
        anna.calls.decline()
        runCurrent()
        // „Ablehnen“ lehnt überall ab (Entscheidung 11): REJECT mit DECLINED – die Bridge lehnt den WhatsApp-Anruf ab.
        val reject = bridge.signals.last()
        assertEquals(CallSignal.REJECT, reject.type)
        assertEquals(CallSignal.REASON_DECLINED, reject.reason)
        assertEquals(CHAT_ID, reject.net?.chatId)
        assertEquals("call_end_declined", anna.state?.endReason)
        assertNothingLogged(anna)
        // Bietet die Bridge ihn danach noch einmal an (neue Verbindung), bleibt es bei der Ablehnung – mit Netz-Chat.
        after(2_000)
        bridge.send(anna, bridge.offer())
        runCurrent()
        assertNull(anna.state)
        assertEquals("REJECT [net]", bridge.described().last())
    }

    @Test
    fun answeredOrDeclinedOnThePhone() = simCalls { sim ->
        val (anna, bridge) = netSetup(sim).let { it.anna to it.bridge }

        bridge.send(anna, bridge.offer())
        runCurrent()
        bridge.send(anna, CallSignal(IN_CALL, CallSignal.END, CallSignal.REASON_ELSEWHERE, net = bridge.ref(where = NetCallRef.WHERE_PHONE)))
        runCurrent()
        assertEquals("net_call_end_answered_on_phone", anna.state?.endReason)
        assertNull(anna.platform.incoming)
        after(2_000)

        // Auf einem anderen MeshUp-Gerät angenommen: wie bei Mehrgeräte-Anrufen.
        bridge.send(anna, bridge.offer("call-2"))
        runCurrent()
        bridge.send(anna, CallSignal("call-2", CallSignal.END, CallSignal.REASON_ELSEWHERE, net = bridge.ref(where = NetCallRef.WHERE_MESHUP)))
        runCurrent()
        assertEquals("call_end_answered_elsewhere", anna.state?.endReason)
        after(2_000)

        bridge.send(anna, bridge.offer("call-3"))
        runCurrent()
        bridge.send(anna, CallSignal("call-3", CallSignal.END, CallSignal.REASON_DECLINED_ELSEWHERE, net = bridge.ref(where = NetCallRef.WHERE_PHONE)))
        runCurrent()
        assertEquals("net_call_end_declined_on_phone", anna.state?.endReason)
        assertNothingLogged(anna)
    }

    @Test
    fun callerHangsUpOrNobodyAnswersWithoutOwnLogEntry() = simCalls { sim ->
        val (anna, bridge) = netSetup(sim).let { it.anna to it.bridge }

        bridge.send(anna, bridge.offer())
        runCurrent()
        bridge.send(anna, CallSignal(IN_CALL, CallSignal.END, net = bridge.ref()))
        runCurrent()
        assertEquals(CallPhase.ENDED, anna.phase)
        assertNull(anna.platform.incoming)
        after(2_000)

        // Niemand nimmt ab: nach 47 s still vorbei – „verpasst“ meldet die Bridge (NetEvent missed), nicht der CallManager.
        bridge.send(anna, bridge.offer("call-2"))
        runCurrent()
        after(46_000)
        assertEquals(CallPhase.INCOMING, anna.phase)
        after(1_100)
        assertEquals(CallPhase.ENDED, anna.phase)
        assertEquals("call_end_missed", anna.state?.endReason)
        assertNull(anna.platform.incoming)
        assertNothingLogged(anna)
    }

    @Test
    fun duplicateOfferIsANoOp() = simCalls { sim ->
        val (anna, bridge) = netSetup(sim).let { it.anna to it.bridge }

        bridge.send(anna, bridge.offer())
        bridge.send(anna, bridge.offer())
        runCurrent()
        bridge.send(anna, bridge.offer())
        runCurrent()
        assertEquals(CallPhase.INCOMING, anna.phase)
        assertEquals(listOf("RINGING [net]"), bridge.described())
    }

    @Test
    fun videoOffersRingAsVideoCalls() = simCalls { sim ->
        // Stufe 4: Ein Videoangebot schickt nur eine Bridge mit Video (calls.video) – es klingelt als Videoanruf.
        val (anna, bridge) = netSetup(sim, caps = VIDEO_CAPS).let { it.anna to it.bridge }
        bridge.send(anna, bridge.offer(video = true))
        runCurrent()
        assertEquals(CallPhase.INCOMING, anna.phase)
        val s = anna.state!!
        assertTrue(s.video)
        assertTrue(s.cameraOn)
        assertTrue(s.remoteCameraOn)
        assertEquals("net_call_incoming_video", anna.platform.incomingText)
        // Annehmen: ACCEPT mit video an die Bridge (sonst nähme WhatsApp nur mit Ton an).
        anna.calls.accept()
        runCurrent()
        assertEquals(CallPhase.CONNECTED, anna.phase)
        assertTrue(bridge.signals.last { it.type == CallSignal.ACCEPT }.video)
        assertAllWithNet(bridge)
    }

    @Test
    fun outgoingVideoOnlyWhereTheBridgeOffersIt() = simCalls { sim ->
        // Chat ohne caps.call.video: Der Videoknopf fehlt; kommt trotzdem ein Videoanruf, geht er als Sprachanruf raus.
        val voiceOnly = netSetup(sim)
        assertNull(voiceOnly.anna.calls.startNetCall(voiceOnly.conv, video = true))
        runCurrent()
        assertFalse(voiceOnly.bridge.signals.single().video)
        assertFalse(voiceOnly.anna.state!!.video)
        voiceOnly.anna.calls.hangUp()
        runCurrent()
    }

    @Test
    fun outgoingVideoCallAnsweredWithoutVideoContinuesAsVoice() = simCalls { sim ->
        val (anna, bridge, conv) = netSetup(sim, caps = VIDEO_CAPS).let { Triple(it.anna, it.bridge, it.conv) }
        assertNull(anna.calls.startNetCall(conv, video = true))
        runCurrent()
        val offer = bridge.signals.single()
        assertTrue(offer.video)
        assertTrue(anna.state!!.video)
        assertTrue(anna.state!!.cameraOn)
        // Das Gegenüber nimmt in WhatsApp nur mit Ton an: ACCEPT ohne video.
        bridge.send(anna, CallSignal(offer.callId, CallSignal.ACCEPT, net = bridge.ref()))
        runCurrent()
        assertEquals(CallPhase.CONNECTED, anna.phase)
        assertFalse(anna.state!!.video)
        assertFalse(anna.state!!.cameraOn)
        assertEquals(listOf("net_video_accepted_voice"), anna.platform.toasts)
    }

    @Test
    fun offersThatMustNotRing() = simCalls { sim ->
        val setup = netSetup(sim, callMedia = false)
        val (anna, bridge) = setup.anna to setup.bridge

        // Bridge ohne call.v2: kein Klingeln, auch mit Bit 64 – „besetzt“ nimmt nur dieses Gerät heraus (das Handy klingelt weiter).
        bridge.send(anna, bridge.offer())
        runCurrent()
        assertNull(anna.state)
        assertNull(anna.platform.incoming)
        assertEquals(CallSignal.REJECT, bridge.signals.last().type)
        assertEquals(CallSignal.REASON_BUSY, bridge.signals.last().reason)
        assertEquals(CHAT_ID, bridge.signals.last().net?.chatId)

        // OFFER der Bridge ohne Netz-Chat: kein „Anruf der WhatsApp-Bridge“.
        anna.callBridges += BRIDGE
        bridge.send(anna, CallSignal("plain", CallSignal.OFFER))
        runCurrent()
        assertNull(anna.state)
        assertEquals("REJECT", bridge.described().last())

        // Netz-Chat von jemandem, der keine gekoppelte Bridge ist.
        val ben = sim.phone("Ben", BEN)
        sim.link(anna, ben)
        runCurrent()
        sim.send(ben, ANNA, bridge.offer("fake"))
        runCurrent()
        assertNull(anna.state)
        assertEquals(listOf("REJECT busy [net]"), sim.signals(anna, ben))

        // Gruppenanruf des Netzes: in Stufe 3 nicht hier.
        bridge.send(anna, bridge.offer("group").let { it.copy(net = it.net!!.copy(group = true)) })
        runCurrent()
        assertNull(anna.state)
        assertNothingLogged(anna)
    }

    @Test
    fun busyWithoutMissedEntryOrChatWithTheBridge() = simCalls { sim ->
        val setup = netSetup(sim)
        val (anna, bridge) = setup.anna to setup.bridge
        val ben = sim.phone("Ben", BEN)
        anna.dir.contact(BEN, "Ben")
        sim.link(anna, ben)
        runCurrent()
        assertNull(anna.calls.startCall(BEN))
        runCurrent()
        ben.calls.accept()
        runCurrent()
        assertEquals(CallPhase.CONNECTED, anna.phase)

        bridge.send(anna, bridge.offer())
        runCurrent()
        assertEquals(listOf("REJECT busy [net]"), bridge.described())
        assertEquals(BEN, anna.state?.peerKey)
        // Kein „verpasst“, kein Eintrag beim Bridge-Kontakt – die Bridge meldet den verpassten WhatsApp-Anruf selbst.
        assertTrue(anna.platform.missed.isEmpty())
        assertTrue(anna.dir.log.values.none { it.peerKey == BRIDGE || it.id == IN_CALL })
    }

    // ---------------------------------------------------------------- Abbrüche

    @Test
    fun resumeAfterTheLinkToTheBridgeBreaks() = simCalls { sim ->
        val (anna, bridge, conv) = netSetup(sim).let { Triple(it.anna, it.bridge, it.conv) }

        anna.calls.startNetCall(conv)
        runCurrent()
        val id = bridge.signals.last().callId
        // Vor dem Klingeln abgerissen: neu verbunden kommt das OFFER noch einmal (mit Netz-Chat).
        sim.unlink(anna, bridge.phone)
        runCurrent()
        sim.link(anna, bridge.phone)
        runCurrent()
        assertEquals(listOf("OFFER [net]", "OFFER [net]"), bridge.described())
        bridge.send(anna, CallSignal(id, CallSignal.RINGING, net = bridge.ref()))
        runCurrent()
        // Es klingelt: neu verbunden ein RESUME (wartet).
        sim.unlink(anna, bridge.phone)
        runCurrent()
        sim.link(anna, bridge.phone)
        runCurrent()
        assertEquals("RESUME [net]", bridge.described().last())
        assertEquals(CallSignal.STATE_WAITING, bridge.signals.last().reason)
        // Das ACCEPT ging verloren – die Bridge meldet per RESUME, dass das Gespräch läuft.
        bridge.send(anna, CallSignal(id, CallSignal.RESUME, CallSignal.STATE_CONNECTED, net = bridge.ref()))
        runCurrent()
        assertEquals(CallPhase.CONNECTED, anna.phase)

        // Im Gespräch abgerissen: RECONNECTING, neu verbunden RESUME (verbunden), weiter im Gespräch.
        sim.unlink(anna, bridge.phone)
        runCurrent()
        assertEquals(CallPhase.RECONNECTING, anna.phase)
        after(5_000)
        sim.link(anna, bridge.phone)
        runCurrent()
        assertEquals(CallPhase.CONNECTED, anna.phase)
        assertEquals("RESUME [net]", bridge.described().last())
        assertEquals(CallSignal.STATE_CONNECTED, bridge.signals.last().reason)
        assertAllWithNet(bridge)

        // Bricht die Bridge danach ab und kommt noch ein spätes RESUME, antwortet die App mit END – auch das mit Netz-Chat.
        bridge.send(anna, CallSignal(id, CallSignal.END, CallSignal.REASON_NET_FAILED, net = bridge.ref(error = NetCallRef.ERROR_MEDIA)))
        runCurrent()
        assertEquals("net_call_failed_detail", anna.state?.endReason)
        bridge.send(anna, CallSignal(id, CallSignal.RESUME, CallSignal.STATE_CONNECTED, net = bridge.ref()))
        runCurrent()
        assertEquals("END [net]", bridge.described().last())
        assertNothingLogged(anna)
    }

    @Test
    fun incomingCallSurvivesAReconnectToo() = simCalls { sim ->
        val (anna, bridge) = netSetup(sim).let { it.anna to it.bridge }

        bridge.send(anna, bridge.offer())
        runCurrent()
        anna.calls.accept()
        runCurrent()
        sim.unlink(anna, bridge.phone)
        runCurrent()
        assertEquals(CallPhase.RECONNECTING, anna.phase)
        sim.link(anna, bridge.phone)
        runCurrent()
        assertEquals(CallPhase.CONNECTED, anna.phase)
        val resume = bridge.signals.last()
        assertEquals(CallSignal.RESUME, resume.type)
        assertEquals(CallSignal.STATE_CONNECTED, resume.reason)
        assertNotNull(resume.net)
        // Ohne Rückkehr der Verbindung endet er nach der Nachfrist – ohne eigenen Eintrag.
        sim.unlink(anna, bridge.phone)
        after(46_000)
        assertEquals(CallPhase.ENDED, anna.phase)
        assertNothingLogged(anna)
    }
}
