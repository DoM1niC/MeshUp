package eu.threedns.meshup.call

import eu.threedns.meshup.data.ResourceTexts
import eu.threedns.meshup.mesh.TransportKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Was „Video“ im laufenden Sprachanruf gerade bedeutet ([CallUpgrade]) – ohne Netz, nur aus dem Anrufstand. */
class CallUpgradeTest {
    private fun call(
        phase: CallPhase = CallPhase.CONNECTED,
        video: Boolean = false,
        peerUpgrade: Boolean = true,
        request: VideoRequest? = null,
        transport: TransportKind? = TransportKind.LAN,
        net: NetCallInfo? = null,
    ) = CallState(
        "c1", "peer", "Ben", null, outgoing = true, phase = phase, connectedAt = 0, video = video, transport = transport, net = net,
        peerUpgrade = peerUpgrade, videoRequest = request,
    )

    private fun group(vararg participants: CallParticipant) =
        CallState("g-call", "me", "Familie", null, outgoing = true, phase = CallPhase.CONNECTED, connectedAt = 0, groupId = "g1", participants = participants.toList())

    private fun p(key: String, state: PeerState = PeerState.JOINED, upgrade: Boolean = true) = CallParticipant(key, key, null, state, upgrade = upgrade)

    private val wa = NetCallInfo("b".repeat(64), "!a:b", "whatsapp", "WhatsApp", video = true)

    @Test
    fun oneToOne() {
        assertEquals(VideoSwitch.NONE, CallUpgrade.option(null))
        assertEquals(VideoSwitch.REQUEST, CallUpgrade.option(call()))
        // Schon Video, es klingelt noch hier, vorbei: kein Knopf.
        assertEquals(VideoSwitch.NONE, CallUpgrade.option(call(video = true)))
        assertEquals(VideoSwitch.NONE, CallUpgrade.option(call(phase = CallPhase.INCOMING)))
        assertEquals(VideoSwitch.NONE, CallUpgrade.option(call(phase = CallPhase.ENDED)))
        // Erst im Gespräch.
        assertEquals(VideoSwitch.NOT_CONNECTED, CallUpgrade.option(call(phase = CallPhase.RINGING)))
        assertEquals(VideoSwitch.NOT_CONNECTED, CallUpgrade.option(call(phase = CallPhase.RECONNECTING)))
        // Gegenüber ohne upgrade (ältere Version): gesperrt.
        assertEquals(VideoSwitch.OLD_PEER, CallUpgrade.option(call(peerUpgrade = false)))
        assertEquals(VideoSwitch.BLUETOOTH, CallUpgrade.option(call(transport = TransportKind.BLUETOOTH)))
        // Offene Anfragen gehen vor.
        assertEquals(VideoSwitch.WAITING, CallUpgrade.option(call(request = VideoRequest.SENT, phase = CallPhase.RECONNECTING)))
        assertEquals(VideoSwitch.ANSWER, CallUpgrade.option(call(request = VideoRequest.RECEIVED)))
        assertTrue(CallUpgrade.available(VideoSwitch.REQUEST))
        assertTrue(CallUpgrade.available(VideoSwitch.CAMERA))
        assertFalse(CallUpgrade.available(VideoSwitch.WAITING))
        assertFalse(CallUpgrade.available(VideoSwitch.OLD_PEER))
    }

    @Test
    fun netCallsNeedTheChatAndTheBridge() {
        assertEquals(VideoSwitch.REQUEST, CallUpgrade.option(call(net = wa)))
        assertEquals(VideoSwitch.NET_NO_VIDEO, CallUpgrade.option(call(net = wa.copy(video = false))))
        assertEquals(VideoSwitch.NET_NO_VIDEO, CallUpgrade.option(call(net = wa, peerUpgrade = false)))
    }

    @Test
    fun groups() {
        assertEquals(VideoSwitch.CAMERA, CallUpgrade.option(group(p("a"), p("b"), p("c", PeerState.RINGING, upgrade = false))))
        // Wer im Anruf ist, muss es verstehen.
        assertEquals(VideoSwitch.GROUP_OLD_PEER, CallUpgrade.option(group(p("a"), p("b", upgrade = false))))
        assertEquals(VideoSwitch.GROUP_OLD_PEER, CallUpgrade.option(group(p("a"), p("b", PeerState.CONNECTING, upgrade = false))))
        // Höchstens MAX_GROUP_VIDEO mit mir – auch wer noch klingelt, zählt; wer gegangen ist, nicht.
        assertEquals(VideoSwitch.GROUP_TOO_MANY, CallUpgrade.option(group(p("a"), p("b"), p("c"), p("d", PeerState.INVITED))))
        assertEquals(VideoSwitch.CAMERA, CallUpgrade.option(group(p("a"), p("b"), p("c"), p("d", PeerState.LEFT, upgrade = false))))
        assertEquals(VideoSwitch.NONE, CallUpgrade.option(group(p("a")).copy(video = true)))
        assertEquals(VideoSwitch.NOT_CONNECTED, CallUpgrade.option(group(p("a")).copy(phase = CallPhase.RECONNECTING)))
    }

    @Test
    fun hintsInBothLanguages() {
        val files = arrayOf("strings_videoswitch.xml", "strings_video.xml")
        val de = ResourceTexts.german(*files)
        val en = ResourceTexts.english(*files)
        assertEquals("WhatsApp bietet in diesem Anruf kein Video an", CallUpgrade.hint(call(net = wa), VideoSwitch.NET_NO_VIDEO, de))
        assertEquals("WhatsApp doesn't offer video in this call", CallUpgrade.hint(call(net = wa), VideoSwitch.NET_NO_VIDEO, en))
        assertEquals("Gruppen-Videoanrufe gehen mit höchstens 4 Personen", CallUpgrade.hint(group(), VideoSwitch.GROUP_TOO_MANY, de))
        assertEquals("Kein Video über Bluetooth – nur Ton", CallUpgrade.hint(call(), VideoSwitch.BLUETOOTH, de))
        assertNull(CallUpgrade.hint(call(), VideoSwitch.REQUEST, de))
        assertNull(CallUpgrade.hint(call(), VideoSwitch.ANSWER, de))
        for (o in VideoSwitch.entries.filter { it.ordinal >= VideoSwitch.NOT_CONNECTED.ordinal }) {
            assertTrue(o.name, !CallUpgrade.hint(call(net = wa), o, de).isNullOrBlank())
        }
        // Während meiner Anfrage „Warte auf …“, danach der kurze Hinweis.
        assertEquals("Warte auf Ben …", CallUpgrade.notice(call(request = VideoRequest.SENT), de))
        assertEquals("Waiting for Ben…", CallUpgrade.notice(call(request = VideoRequest.SENT), en))
        assertNull(CallUpgrade.notice(call(), de))
        assertEquals("x", CallUpgrade.notice(call().copy(videoNotice = "x"), de))
    }

    @Test
    fun bannerShowsTheRequest() {
        val files = arrayOf("strings_callui.xml", "strings_videoswitch.xml")
        val de = ResourceTexts.german(*files)
        val s = call(request = VideoRequest.RECEIVED)
        assertTrue(CallUiText.bannerVideoRequest(s))
        assertEquals("möchte zu Video wechseln", CallUiText.bannerStatus(s, 0, de))
        assertFalse(CallUiText.bannerVideoRequest(call(request = VideoRequest.SENT)))
        assertFalse(CallUiText.bannerVideoRequest(s.copy(phase = CallPhase.ENDED)))
        assertEquals("00:05", CallUiText.bannerStatus(call(), 5_000, de))
    }

    /** strings_videoswitch.xml: Englisch und Deutsch mit denselben Schlüsseln und Platzhaltern. */
    @Test
    fun sameKeysAndPlaceholders() {
        val en = load("values")
        val de = load("values-de")
        assertEquals(en.keys, de.keys)
        en.keys.forEach { assertTrue("$it ohne Präfix call_video_switch_", it.startsWith("call_video_switch_")) }
        val placeholder = Regex("""%(\d+\$)?[a-z]""")
        en.forEach { (name, text) ->
            assertEquals(name, placeholder.findAll(text).map { it.value }.toList(), placeholder.findAll(de.getValue(name)).map { it.value }.toList())
        }
    }

    private fun load(folder: String): Map<String, String> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$folder/strings_videoswitch.xml")).documentElement
        val nodes = root.getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as Element }.associate { it.getAttribute("name") to it.textContent.trim() }
    }
}
