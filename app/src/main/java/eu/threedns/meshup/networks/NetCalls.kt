package eu.threedns.meshup.networks

import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.CallEntity
import eu.threedns.meshup.data.db.CallStatus
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.mesh.protocol.NetCall

/**
 * Anrufe in Netz-Chats (Bridge-Link 1.9, call.v1) – Stufe 2 „sichtbar“, ohne Android, damit es sich testen lässt.
 *
 * Die Bridge meldet jeden Zustand eines Anrufs als eigenes Ereignis ([NetCall], gleiche Anruf-ID): es klingelt am Handy,
 * dort angenommen bzw. abgelehnt, verpasst, beendet mit Dauer. Die App führt sie zu einem Eintrag zusammen, so wie sie
 * eigene Anrufe zeigt: in der Anrufliste ([CallEntity] mit [CallEntity.groupId] = der Netz-Chat – auch bei Einzelchats –
 * und [CallEntity.peerKey] = das Gegenüber bzw. im Gruppenanruf der Anrufer) und im Chat (Eintrag „call-“ + ID wie bei
 * MeshUp-Anrufen). Ein verpasster eingehender Anruf benachrichtigt wie ein verpasster MeshUp-Anruf.
 *
 * Stufe 3 (Bridge-Link 1.15, call.v2): Sprachanrufe in Einzelchats führt die App selbst – die Bridge ist dabei die
 * Gegenstelle (call.CallManager.startNetCall, CallSignal.net). Den Verlauf meldet trotzdem nur die Bridge, mit [NetCall.here]
 * für Anrufe, die in MeshUp angenommen, abgelehnt bzw. von dort geführt wurden; der CallManager schreibt selbst nichts.
 * Ob ein Chat anrufbar ist, sagt [callable].
 */
object NetCalls {
    /**
     * Kann man den Netz-Chat [conv] aus MeshUp anrufen? Nur Einzelchats mit einem Kontakt im Netz, deren Bridge Anrufe führt
     * ([callMedia] = NetHello „call.v2“) und deren Fähigkeiten einen Sprachanruf nennen ([NetCaps.callAudio]) – ohne diese
     * Angabe nicht, auch nicht mit call.v2 (das Gateway nennt es, sobald irgendeine Bridge Anrufe kann).
     */
    fun callable(conv: ConversationEntity?, callMedia: Boolean): Boolean =
        callMedia && conv != null && conv.type == ConversationType.NETWORK && conv.netKind == Networks.KIND_DM &&
            !conv.bridgeKey.isNullOrEmpty() && !conv.remoteChatId.isNullOrEmpty() && NetIds.isExternal(conv.peerKey) &&
            NetCaps.callAudio(conv.capabilities)

    /** Auch als Videoanruf (Stufe 4): anrufbar ([callable]) und die Bridge nennt caps.call.video. */
    fun videoCallable(conv: ConversationEntity?, callMedia: Boolean): Boolean =
        callable(conv, callMedia) && NetCaps.callVideo(conv?.capabilities)

    const val RINGING = "ringing"
    const val ACCEPTED_ELSEWHERE = "accepted_elsewhere"
    const val REJECTED = "rejected"
    const val MISSED = "missed"
    const val ENDED = "ended"
    const val FAILED = "failed"

    private val STATES = setOf(RINGING, ACCEPTED_ELSEWHERE, REJECTED, MISSED, ENDED, FAILED)
    private const val MAX_ID = 128

    /** Längstes Gespräch, das als Dauer taugt (wie call.OwnCalls). */
    private const val MAX_DURATION_SEC = 24 * 3600

    /** Taugt der Anruf? Unbekannte Zustände (spätere Versionen der Bridge) überliest die App. */
    fun valid(c: NetCall): Boolean = c.id.isNotEmpty() && c.id.length <= MAX_ID && c.state in STATES

    /** Stand in der Anrufliste: Klingeln und „am Handy angenommen“ zählen wie ein angenommener Anruf ohne Dauer. */
    fun status(state: String): Int = when (state) {
        MISSED -> CallStatus.MISSED
        REJECTED -> CallStatus.DECLINED
        FAILED -> CallStatus.FAILED
        else -> CallStatus.COMPLETED
    }

    /** Text des Eintrags: [res], bei „%1$s · am Handy …“ mit der Art des Anrufs [kind] (Sprach-, Video-, Gruppenanruf). */
    data class Text(val res: Int, val kind: Int? = null)

    /** Text eines Zustands – eigene Anrufe ([outgoing]) und Gruppenanrufe ([group]) wie bei MeshUp-Anrufen. */
    fun text(c: NetCall, outgoing: Boolean, group: Boolean): Text {
        val kind = when {
            group -> R.string.data_group_call
            c.video -> R.string.video_call
            else -> R.string.data_call_voice
        }
        return when (c.state) {
            RINGING -> when {
                outgoing -> Text(kind)
                group -> Text(R.string.net_call_ringing_group)
                c.video -> Text(R.string.net_call_ringing_video)
                else -> Text(R.string.net_call_ringing_voice)
            }
            ACCEPTED_ELSEWHERE -> Text(R.string.net_call_answered_on_phone, kind)
            ENDED -> when {
                // Stufe 3: in MeshUp angenommen bzw. von MeshUp aus geführt (die Dauer steht daneben).
                c.here -> Text(if (outgoing) R.string.net_call_made_in_meshup else R.string.net_call_answered_in_meshup, kind)
                !outgoing && c.elsewhere -> Text(R.string.net_call_answered_on_phone, kind)
                else -> Text(kind)
            }
            REJECTED -> when {
                outgoing -> Text(R.string.data_call_declined)
                c.here -> Text(R.string.net_call_declined_in_meshup, kind)
                c.elsewhere -> Text(R.string.net_call_declined_on_phone, kind)
                group -> Text(R.string.data_group_call_declined)
                c.video -> Text(R.string.video_call_declined)
                else -> Text(R.string.data_call_declined_incoming)
            }
            MISSED -> when {
                outgoing -> Text(R.string.data_call_no_answer)
                group -> Text(R.string.data_group_call_missed)
                c.video -> Text(R.string.video_call_missed)
                else -> Text(R.string.data_call_missed)
            }
            else -> Text(R.string.data_call_failed)
        }
    }

    /**
     * Was nach dem Ereignis [c] in der Anrufliste steht; null = nichts ändern (ein spätes „klingelt“ macht einen bekannten
     * Anruf nie wieder zu einem klingelnden). Beginn, Video und eine schon bekannte Dauer bleiben.
     */
    fun entity(
        id: String,
        c: NetCall,
        local: CallEntity?,
        peerKey: String,
        outgoing: Boolean,
        startedAt: Long,
        chatId: String,
    ): CallEntity? {
        if (local != null && c.state == RINGING) return null
        val duration = if (c.state == ENDED) (c.durationMs / 1000).coerceIn(0, MAX_DURATION_SEC.toLong()).toInt() else 0
        return CallEntity(
            id = id,
            peerKey = peerKey,
            outgoing = outgoing,
            startedAt = local?.startedAt ?: startedAt,
            durationSec = if (c.state == ENDED) maxOf(duration, local?.durationSec ?: 0) else duration,
            status = status(c.state),
            video = c.video || local?.video == true,
            groupId = chatId,
        )
    }

    /** Benachrichtigen wie bei einem verpassten MeshUp-Anruf – einmal je Anruf, nie für eigene oder stille. */
    fun notifies(local: CallEntity?, c: NetCall, outgoing: Boolean, quiet: Boolean): Boolean =
        c.state == MISSED && !outgoing && !quiet && local?.status != CallStatus.MISSED
}
