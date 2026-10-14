package eu.threedns.meshup.desktop

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import eu.threedns.meshup.R
import eu.threedns.meshup.call.CallManager
import eu.threedns.meshup.call.CallMediaDevice
import eu.threedns.meshup.call.CallPhase
import eu.threedns.meshup.call.CallState
import eu.threedns.meshup.call.PeerState
import eu.threedns.meshup.call.VideoRequest
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.ConversationType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Anrufe am Computer. Der Anruf selbst läuft im [CallManager] des Handys (Signalisierung, Verbindungen);
 * der Computer klingelt mit, kann annehmen, selbst anrufen und Ton und Bild übernehmen. Dann gehen die
 * Pakete der Teilnehmer an ihn (`ca`/`cv`-Ereignisse) und seine (`ca`/`cv`-Nachrichten) an die Teilnehmer.
 */
internal class DesktopCalls(
    private val context: Context,
    private val calls: CallManager,
    private val repo: ChatRepository,
    private val scope: CoroutineScope,
) {
    private val devices = ConcurrentHashMap<DesktopApi.Session, Device>()

    /** Ein Computer als Endgerät; schreibt der Reihe nach, ohne den Netzwerk-Thread aufzuhalten. */
    private inner class Device(private val session: DesktopApi.Session) : CallMediaDevice {
        override val name: String get() = session.deviceName
        private val out = Channel<JsonObject>(OUT_CAPACITY, BufferOverflow.DROP_OLDEST)
        private val writer = scope.launch(Dispatchers.IO) {
            for (m in out) runCatching { session.send(m) }.onFailure { Log.d(TAG, "Senden an ${session.deviceName}: ${it.message}") }
        }

        override fun audio(from: String, packet: ByteArray) {
            out.trySend(obj("t" to "event", "e" to "ca", "k" to from, "d" to b64(packet)))
        }

        override fun video(from: String, packet: ByteArray) {
            out.trySend(obj("t" to "event", "e" to "cv", "k" to from, "d" to b64(packet)))
        }

        override fun keyframe() {
            out.trySend(obj("t" to "event", "e" to "callKeyframe"))
        }

        override fun slow() {
            out.trySend(obj("t" to "event", "e" to "callSlow"))
        }

        override fun videoDropped() {
            out.trySend(obj("t" to "event", "e" to "callVideoDrop"))
        }

        fun close() {
            out.close()
            writer.cancel()
        }
    }

    private fun device(session: DesktopApi.Session): Device = devices.getOrPut(session) { Device(session) }

    /** Verbindung zum Computer weg: Lief der Anruf dort, geht er auf dem Handy weiter. */
    fun sessionClosed(session: DesktopApi.Session) {
        val d = devices.remove(session) ?: return
        scope.launch(Dispatchers.Main) {
            calls.deviceGone(d)
            d.close()
        }
    }

    // ---------------------------------------------------------------- Anfragen

    suspend fun handle(session: DesktopApi.Session, request: JsonObject): JsonObject = withContext(Dispatchers.Main) {
        when (request.str("t")) {
            "callStart" -> start(session, request)
            "callAccept" -> {
                if (calls.state.value?.phase != CallPhase.INCOMING) fail(R.string.desktop_error_call_gone)
                calls.accept(device(session), request.bool("camera"))
            }
            "callDecline" -> calls.decline()
            "callHangUp" -> calls.hangUp()
            "callJoin" -> {
                val chat = request.str("chat") ?: fail(R.string.desktop_error_chat_not_found)
                calls.joinGroupCall(chat, device(session))?.let { throw IllegalStateException(it) }
            }
            "callTake" -> {
                val s = calls.state.value ?: fail(R.string.desktop_error_call_gone)
                if (s.phase == CallPhase.INCOMING) calls.accept(device(session)) else calls.moveMedia(device(session))
            }
            "callTransfer" -> {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    fail(R.string.desktop_error_call_mic)
                }
                calls.moveMedia(null)
            }
            "callMute" -> calls.setMuted(request.bool("muted") == true)
            // Gehalten (anderes Gespräch am Handy): fortsetzen – geht es nicht, sagt es das Handy.
            "callResume" -> calls.resume()
            "callCamera" -> devices[session]?.let { calls.setDeviceCamera(it, request.bool("on") == true, request.bool("screen") == true) }
            "callSignal" -> devices[session]?.let { calls.deviceSignal(it, request.int("type") ?: 0, request.str("to")) }
            // Wechsel zu Video (Stufe 32, DesktopVideoSwitch): nur, wo Ton und Bild gerade laufen.
            "callVideoRequest" -> {
                if (!DesktopVideoSwitch.here(calls.mediaDevice, devices[session])) fail(R.string.call_video_switch_not_here)
                if (request.bool("cancel") == true) {
                    calls.cancelVideoRequest()
                } else if (!calls.requestVideo()) {
                    throw IllegalStateException(DesktopVideoSwitch.hint(calls.state.value) ?: eu.threedns.meshup.util.Strings.get(R.string.call_ui_video_unavailable))
                }
            }
            "callVideoAnswer" -> {
                if (!DesktopVideoSwitch.here(calls.mediaDevice, devices[session])) fail(R.string.call_video_switch_not_here)
                calls.answerVideoRequest(request.bool("accept") == true)
            }
            else -> fail(R.string.desktop_error_unknown_request)
        }
        obj()
    }

    private suspend fun start(session: DesktopApi.Session, request: JsonObject) {
        val chat = request.str("chat") ?: fail(R.string.desktop_error_chat_not_found)
        val conv = repo.getConversation(chat) ?: fail(R.string.desktop_error_chat_not_found)
        val error = if (conv.type == ConversationType.GROUP) {
            val members = request.array("members").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.takeIf { it.isNotEmpty() }
            calls.startGroupCall(conv.id, members, device(session), video = request.bool("video") == true)
        } else if (conv.type == ConversationType.NETWORK) {
            // Netz-Chat (WhatsApp …): über die Bridge; Video nur, wo sie es für den Chat anbietet (canVideo, Stufe 4).
            calls.startNetCall(conv, device(session), video = request.bool("video") == true)
        } else {
            val peer = conv.peerKey ?: fail(R.string.desktop_error_chat_not_found)
            calls.startCall(peer, request.bool("video") == true, device(session))
        }
        if (error != null) throw IllegalStateException(error)
    }

    /** Ton- und Videopakete vom Computer (ohne Antwort, im Lese-Thread der Verbindung). */
    fun media(session: DesktopApi.Session, message: JsonObject) {
        val d = devices[session] ?: return
        when (message.str("t")) {
            "ca" -> message.str("d")?.let { unb64(it) }?.let { calls.deviceAudio(d, it) }
            "cv" -> {
                val fragments = message.array("f").mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(::unb64) }
                if (fragments.isNotEmpty()) calls.deviceVideo(d, fragments)
            }
        }
    }

    // ---------------------------------------------------------------- Zustand

    /** Schickt dem Computer jeden neuen Anrufzustand (Ereignis `call`, null = kein Anruf). */
    suspend fun push(session: DesktopApi.Session) {
        calls.state
            // Anrufe über eine Bridge sieht ein Computer erst ab Stufe 25 (DesktopNetCalls.shown).
            .map { s -> s?.takeIf { DesktopNetCalls.shown(session.remoteApiLevel, it) }?.let { json(session, it) } }
            .distinctUntilChanged()
            .collect { session.send(obj("t" to "event", "e" to "call", "call" to it)) }
    }

    private fun json(session: DesktopApi.Session, s: CallState): JsonObject {
        val here = s.device != null && calls.mediaDevice === devices[session]
        val profile = when {
            // Während ich frage, ob wir zu Video wechseln, läuft am Computer schon die Vorschau – mit dem Profil des Anrufs.
            !s.video && s.videoRequest != VideoRequest.SENT -> null
            s.group -> calls.groupProfile(s.participants.filter { it.state == PeerState.JOINED }.map { calls.transportTo(it.key) }.ifEmpty { listOf(s.transport) })
            else -> calls.oneToOneProfile(s)
        }
        return obj(
            "id" to s.callId,
            "phase" to s.phase.name.lowercase(),
            "outgoing" to s.outgoing,
            "video" to s.video,
            "group" to s.group,
            "chat" to s.conversationId,
            "name" to s.name,
            // Anruf über eine Bridge: Netz („whatsapp“) und sein Name – der Computer zeigt „über WhatsApp“ statt „Ende-zu-Ende“.
            *DesktopNetCalls.callFields(s),
            "avatar" to s.avatarPath?.let(session::register),
            "peerKey" to (if (s.group) null else s.peerKey),
            "caller" to s.inviter,
            "participants" to JsonArray(
                s.participants.map { p ->
                    obj(
                        "key" to p.key,
                        "name" to p.name,
                        "avatar" to p.avatarPath?.let(session::register),
                        "state" to stateName(p.state),
                        "camera" to p.camera,
                        "held" to p.held,
                    )
                },
            ),
            "elapsed" to s.connectedAt?.let { System.currentTimeMillis() - it },
            "muted" to s.muted,
            "device" to (if (s.device != null) "desktop" else "phone"),
            "here" to here,
            "cameraOn" to s.cameraOn,
            "screenSharing" to s.screenSharing,
            "remoteCamera" to s.remoteCameraOn,
            "remotePaused" to s.remotePaused,
            // Halten (ältere Computer überlesen es): Android hält den Anruf am Handy bzw. das Gegenüber hält.
            "held" to s.held,
            "remoteHeld" to s.remoteHeld,
            "transport" to s.transport?.label,
            // Wechsel zu Video (Stufe 32): ältere Computer überlesen die Felder.
            *DesktopVideoSwitch.callFields(s),
            "profile" to profile?.let {
                obj("width" to it.width, "height" to it.height, "fps" to it.fps, "bitrate" to it.bitrate, "maxPacket" to it.maxPacket)
            },
            "endReason" to s.endReason,
        )
    }

    private fun stateName(state: PeerState): String = when (state) {
        PeerState.INVITED -> "invited"
        PeerState.RINGING -> "ringing"
        PeerState.CONNECTING -> "connecting"
        PeerState.JOINED -> "joined"
        PeerState.RECONNECTING -> "reconnecting"
        PeerState.DECLINED -> "declined"
        PeerState.BUSY -> "busy"
        PeerState.NO_ANSWER -> "noanswer"
        PeerState.UNREACHABLE -> "unreachable"
        PeerState.LEFT -> "left"
    }

    /** Für die Chatliste: läuft in dieser Gruppe ein (Video-)Anruf, dem man beitreten kann? */
    fun groupCallJson(groupId: String): JsonObject? {
        val ongoing = calls.ongoingGroupCalls.value[groupId] ?: return null
        if (calls.state.value?.callId == ongoing.callId) return null
        return obj("id" to ongoing.callId, "count" to ongoing.participants.size, "video" to ongoing.video)
    }

    private fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun unb64(text: String): ByteArray? = runCatching { Base64.decode(text, Base64.DEFAULT) }.getOrNull()

    private fun fail(id: Int): Nothing = throw IllegalStateException(eu.threedns.meshup.util.Strings.get(id))

    companion object {
        private const val TAG = "DesktopCalls"

        /** Etwa 5 s Ton eines Teilnehmers; hängt die Verbindung länger, ist Altes ohnehin wertlos. */
        private const val OUT_CAPACITY = 256
    }
}
