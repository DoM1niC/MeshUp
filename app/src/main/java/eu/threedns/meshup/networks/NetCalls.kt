package eu.threedns.meshup.networks

import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.CallEntity
import eu.threedns.meshup.data.db.CallStatus
import eu.threedns.meshup.mesh.protocol.NetCall

/**
 * Anrufe in Netz-Chats (Bridge-Link 1.9, call.v1) – Stufe 2 „sichtbar“, ohne Android, damit es sich testen lässt.
 *
 * Die Bridge meldet jeden Zustand eines Anrufs als eigenes Ereignis ([NetCall], gleiche Anruf-ID): es klingelt am Handy,
 * dort angenommen bzw. abgelehnt, verpasst, beendet mit Dauer. Die App führt sie zu einem Eintrag zusammen, so wie sie
 * eigene Anrufe zeigt: in der Anrufliste ([CallEntity] mit [CallEntity.groupId] = der Netz-Chat – auch bei Einzelchats –
 * und [CallEntity.peerKey] = das Gegenüber bzw. im Gruppenanruf der Anrufer) und im Chat (Eintrag „call-“ + ID wie bei
 * MeshUp-Anrufen). Ein verpasster eingehender Anruf benachrichtigt wie ein verpasster MeshUp-Anruf. Die App klingelt nicht
 * und ruft nicht zurück – annehmen geht erst mit Stufe 3, bis dahin öffnet ein Eintrag den Chat.
 */
object NetCalls {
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
            ENDED -> if (!outgoing && c.elsewhere) Text(R.string.net_call_answered_on_phone, kind) else Text(kind)
            REJECTED -> when {
                outgoing -> Text(R.string.data_call_declined)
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
