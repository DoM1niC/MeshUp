package eu.threedns.meshup.networks

import eu.threedns.meshup.R
import eu.threedns.meshup.call.OwnCalls
import eu.threedns.meshup.data.db.CallEntity
import eu.threedns.meshup.data.db.CallStatus
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.mesh.protocol.NetCall
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Anrufe in Netz-Chats (Bridge-Link 1.9, call.v1): Zustände der Bridge → Anrufliste, Text im Chat, Benachrichtigung – so wie
 * die App eigene Anrufe zeigt, ohne zu klingeln.
 */
class NetCallsTest {
    private val bridge = "0f755c8482a01c7614362811728c17161c11c1c6c8c8bdadd37d091410e81030"
    private val chatId = "!9BGcOc0OXeaev9XHH6v4rg:bridge.meshup.invalid"
    private val conv = NetIds.chat(bridge, chatId)
    private val ghost = NetIds.ghost(bridge, "whatsapp", "@whatsapp_lid-227100908883975:bridge.meshup.invalid")
    private val t0 = 1_791_200_000_000L

    private fun call(state: String, video: Boolean = false, group: Boolean = false, durationMs: Long = 0, elsewhere: Boolean = false) =
        NetCall("4F2A9C61E07B3D58A1C9E2F4B6D80A13", state, video, group, t0, durationMs, elsewhere)

    @Test
    fun callIdsAreStableAndNeverLookLikeMeshUpCalls() {
        val id = NetIds.call(bridge, chatId, "4F2A9C61E07B3D58A1C9E2F4B6D80A13")
        assertTrue(id.matches(Regex("xc-0f755c84-[0-9a-f]{32}")))
        assertEquals(id, NetIds.call(bridge, chatId, "4F2A9C61E07B3D58A1C9E2F4B6D80A13"))
        // Dieselbe Anruf-ID in einem anderen Chat ist ein anderer Anruf.
        assertNotEquals(id, NetIds.call(bridge, "!other:bridge.meshup.invalid", "4F2A9C61E07B3D58A1C9E2F4B6D80A13"))
        assertFalse(NetIds.isExternal(id))
        // Der Abgleich der eigenen Geräte (OwnCall) nimmt so eine ID nie an.
        assertNull(OwnCalls.entity(Payload.OwnCall(id, "a".repeat(64), false, t0, 0, CallStatus.MISSED), t0))
    }

    @Test
    fun onlyKnownStatesCount() {
        listOf(NetCalls.RINGING, NetCalls.ACCEPTED_ELSEWHERE, NetCalls.REJECTED, NetCalls.MISSED, NetCalls.ENDED, NetCalls.FAILED)
            .forEach { assertTrue(it, NetCalls.valid(call(it))) }
        assertFalse(NetCalls.valid(call("connected")))
        assertFalse(NetCalls.valid(NetCall("", NetCalls.MISSED)))
        assertFalse(NetCalls.valid(NetCall("x".repeat(129), NetCalls.MISSED)))
    }

    @Test
    fun textsLikeOwnCalls() {
        // Eingehend.
        assertEquals(NetCalls.Text(R.string.net_call_ringing_voice), NetCalls.text(call(NetCalls.RINGING), false, false))
        assertEquals(NetCalls.Text(R.string.net_call_ringing_video), NetCalls.text(call(NetCalls.RINGING, video = true), false, false))
        assertEquals(NetCalls.Text(R.string.net_call_ringing_group), NetCalls.text(call(NetCalls.RINGING, video = true), false, true))
        assertEquals(NetCalls.Text(R.string.net_call_answered_on_phone, R.string.data_call_voice), NetCalls.text(call(NetCalls.ACCEPTED_ELSEWHERE, elsewhere = true), false, false))
        assertEquals(NetCalls.Text(R.string.net_call_answered_on_phone, R.string.video_call), NetCalls.text(call(NetCalls.ENDED, video = true, durationMs = 151_000, elsewhere = true), false, false))
        assertEquals(NetCalls.Text(R.string.video_call), NetCalls.text(call(NetCalls.ENDED, video = true, durationMs = 151_000), false, false))
        assertEquals(NetCalls.Text(R.string.data_call_missed), NetCalls.text(call(NetCalls.MISSED), false, false))
        assertEquals(NetCalls.Text(R.string.video_call_missed), NetCalls.text(call(NetCalls.MISSED, video = true), false, false))
        assertEquals(NetCalls.Text(R.string.data_group_call_missed), NetCalls.text(call(NetCalls.MISSED, video = true), false, true))
        assertEquals(NetCalls.Text(R.string.net_call_declined_on_phone, R.string.data_call_voice), NetCalls.text(call(NetCalls.REJECTED, elsewhere = true), false, false))
        assertEquals(NetCalls.Text(R.string.data_call_declined_incoming), NetCalls.text(call(NetCalls.REJECTED), false, false))
        assertEquals(NetCalls.Text(R.string.data_call_failed), NetCalls.text(call(NetCalls.FAILED), false, false))
        // Eigene Anrufe (etwa am Handy gewählt).
        assertEquals(NetCalls.Text(R.string.data_call_no_answer), NetCalls.text(call(NetCalls.MISSED), true, false))
        assertEquals(NetCalls.Text(R.string.data_call_declined), NetCalls.text(call(NetCalls.REJECTED), true, false))
        assertEquals(NetCalls.Text(R.string.data_call_voice), NetCalls.text(call(NetCalls.ENDED, durationMs = 12_000), true, false))
        assertEquals(NetCalls.Text(R.string.data_group_call), NetCalls.text(call(NetCalls.RINGING, group = true), true, true))
    }

    @Test
    fun oneEntryPerCallThatNeverGoesBackToRinging() {
        val id = NetIds.call(bridge, chatId, "C1")
        val ringing = NetCalls.entity(id, call(NetCalls.RINGING), null, ghost, false, t0, conv)!!
        assertEquals(CallEntity(id, ghost, false, t0, 0, CallStatus.COMPLETED, video = false, groupId = conv), ringing)
        // Am Handy angenommen, dann beendet mit Dauer: Beginn bleibt, Dauer kommt dazu.
        val accepted = NetCalls.entity(id, call(NetCalls.ACCEPTED_ELSEWHERE, elsewhere = true), ringing, ghost, false, t0 + 7_000, conv)!!
        assertEquals(t0, accepted.startedAt)
        val ended = NetCalls.entity(id, call(NetCalls.ENDED, durationMs = 151_400, elsewhere = true), accepted, ghost, false, t0 + 9_000, conv)!!
        assertEquals(CallStatus.COMPLETED, ended.status)
        assertEquals(151, ended.durationSec)
        assertEquals(t0, ended.startedAt)
        // Ein spätes „klingelt“ ändert nichts, ein zweites „beendet“ ohne Dauer nimmt die Dauer nicht weg.
        assertNull(NetCalls.entity(id, call(NetCalls.RINGING), ended, ghost, false, t0, conv))
        assertEquals(151, NetCalls.entity(id, call(NetCalls.ENDED, elsewhere = true), ended, ghost, false, t0, conv)!!.durationSec)
        // Verpasst bzw. abgelehnt wie bei eigenen Anrufen; Video bleibt Video; unsinnige Dauer gekappt.
        assertEquals(CallStatus.MISSED, NetCalls.entity(id, call(NetCalls.MISSED, video = true), ringing, ghost, false, t0, conv)!!.status)
        assertTrue(NetCalls.entity(id, call(NetCalls.MISSED), ringing.copy(video = true), ghost, false, t0, conv)!!.video)
        assertEquals(CallStatus.DECLINED, NetCalls.status(NetCalls.REJECTED))
        assertEquals(CallStatus.FAILED, NetCalls.status(NetCalls.FAILED))
        assertEquals(24 * 3600, NetCalls.entity(id, call(NetCalls.ENDED, durationMs = 90L * 24 * 3600 * 1000), null, ghost, false, t0, conv)!!.durationSec)
    }

    @Test
    fun callsInMeshUpSayHere() {
        // Stufe 3: Die Bridge meldet Anrufe, die in MeshUp angenommen, abgelehnt bzw. von dort geführt wurden, mit here.
        val here = call(NetCalls.ENDED, durationMs = 151_000).copy(here = true)
        assertEquals(NetCalls.Text(R.string.net_call_answered_in_meshup, R.string.data_call_voice), NetCalls.text(here, false, false))
        assertEquals(NetCalls.Text(R.string.net_call_made_in_meshup, R.string.data_call_voice), NetCalls.text(here, true, false))
        assertEquals(NetCalls.Text(R.string.net_call_declined_in_meshup, R.string.data_call_voice), NetCalls.text(call(NetCalls.REJECTED).copy(here = true), false, false))
        // Eigener Anruf aus MeshUp, beim Gegenüber abgelehnt bzw. nicht angenommen: wie jeder eigene Anruf.
        assertEquals(NetCalls.Text(R.string.data_call_declined), NetCalls.text(call(NetCalls.REJECTED).copy(here = true), true, false))
        assertEquals(NetCalls.Text(R.string.data_call_no_answer), NetCalls.text(call(NetCalls.MISSED).copy(here = true), true, false))
        assertEquals(NetCalls.Text(R.string.data_call_voice), NetCalls.text(call(NetCalls.RINGING).copy(here = true), true, false))
        // Dauer und Stand wie bei jedem beendeten Anruf; verpasst benachrichtigt weiter nur über die Bridge.
        val entity = NetCalls.entity(NetIds.call(bridge, chatId, "C2"), here, null, ghost, false, t0, conv)!!
        assertEquals(151, entity.durationSec)
        assertEquals(CallStatus.COMPLETED, entity.status)
    }

    private fun dm(caps: String? = """{"call":{"audio":true,"video":false}}""", kind: String? = Networks.KIND_DM, peer: String? = ghost) = ConversationEntity(
        id = conv, type = ConversationType.NETWORK, peerKey = peer, createdAt = t0, lastActivity = t0, network = "whatsapp",
        bridgeKey = bridge, remoteChatId = chatId, netKind = kind, capabilities = caps,
    )

    @Test
    fun onlyDirectChatsWithCallCapsAndCallMediaAreCallable() {
        assertTrue(NetCalls.callable(dm(), callMedia = true))
        // Ohne call.v2 der Bridge (älteres Gateway, Anruffunktion aus): nichts ändert sich.
        assertFalse(NetCalls.callable(dm(), callMedia = false))
        // Mehrere Bridges: call.v2 heißt nur „irgendeine kann“ – ohne Fähigkeit „call“ im Chat kein Knopf, auch nicht im Einzelchat.
        assertFalse(NetCalls.callable(dm(caps = null), callMedia = true))
        assertFalse(NetCalls.callable(dm(caps = """{"reply":2}"""), callMedia = true))
        assertFalse(NetCalls.callable(dm(caps = """{"call":{"audio":false,"video":true}}"""), callMedia = true))
        // Gruppen, Status und Kanäle nicht; ein Einzelchat ohne Gegenüber auch nicht.
        assertFalse(NetCalls.callable(dm(kind = "group"), callMedia = true))
        assertFalse(NetCalls.callable(dm(kind = null), callMedia = true))
        assertFalse(NetCalls.callable(dm(peer = null), callMedia = true))
        assertFalse(NetCalls.callable(dm().copy(remoteChatId = null), callMedia = true))
        assertFalse(NetCalls.callable(dm().copy(type = ConversationType.DIRECT), callMedia = true))
        assertFalse(NetCalls.callable(null, callMedia = true))
    }

    @Test
    fun videoOnlyWithVideoCaps() {
        // Stufe 4: Videoknopf nur, wo die Bridge caps.call.video nennt – und nie ohne Sprachanruf.
        assertTrue(NetCalls.videoCallable(dm(caps = """{"call":{"audio":true,"video":true}}"""), callMedia = true))
        assertFalse(NetCalls.videoCallable(dm(), callMedia = true))
        assertFalse(NetCalls.videoCallable(dm(caps = """{"call":{"audio":true,"video":true}}"""), callMedia = false))
        assertFalse(NetCalls.videoCallable(dm(caps = """{"call":{"audio":false,"video":true}}"""), callMedia = true))
        assertFalse(NetCalls.videoCallable(dm(caps = """{"call":{"audio":true,"video":true}}""", kind = "group"), callMedia = true))
        assertTrue(NetCaps.callVideo("""{"call":{"video":2}}"""))
        assertFalse(NetCaps.callVideo("""{"call":{"video":0}}"""))
        assertFalse(NetCaps.callVideo(null))
    }

    @Test
    fun callCapsAcceptFlagsAndLevels() {
        assertTrue(NetCaps.callAudio("""{"call":{"audio":true}}"""))
        assertTrue(NetCaps.callAudio("""{"call":{"audio":2}}"""))
        assertTrue(NetCaps.callAudio("""{"call":{"audio":1.0}}"""))
        assertFalse(NetCaps.callAudio("""{"call":{"audio":0}}"""))
        assertFalse(NetCaps.callAudio("""{"call":true}"""))
        assertFalse(NetCaps.callAudio("""{}"""))
        assertFalse(NetCaps.callAudio("kaputt"))
        assertFalse(NetCaps.callAudio(null))
    }

    @Test
    fun missedCallsNotifyOnceAndOnlyWhenTheyMayWake() {
        val missed = call(NetCalls.MISSED)
        val ringing = CallEntity("x", ghost, false, t0, 0, CallStatus.COMPLETED, groupId = conv)
        assertTrue(NetCalls.notifies(null, missed, outgoing = false, quiet = false))
        assertTrue(NetCalls.notifies(ringing, missed, outgoing = false, quiet = false))
        assertFalse(NetCalls.notifies(ringing.copy(status = CallStatus.MISSED), missed, outgoing = false, quiet = false))
        assertFalse(NetCalls.notifies(ringing, missed, outgoing = true, quiet = false))
        assertFalse(NetCalls.notifies(ringing, missed, outgoing = false, quiet = true))
        assertFalse(NetCalls.notifies(ringing, call(NetCalls.RINGING), outgoing = false, quiet = false))
        assertFalse(NetCalls.notifies(ringing, call(NetCalls.REJECTED, elsewhere = true), outgoing = false, quiet = false))
    }
}
