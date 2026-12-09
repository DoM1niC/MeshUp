package eu.threedns.meshup.call

import eu.threedns.meshup.data.db.CallEntity
import eu.threedns.meshup.data.db.CallStatus
import eu.threedns.meshup.mesh.protocol.Payload

/**
 * Anrufliste auf allen eigenen Geräten (Mehrgeräte Phase 6): Das Gerät, das einen Anruf geführt hat, meldet ihn nach dem
 * Ende an die anderen ([Payload.OwnCall] im Abgleich). Wer ihn noch nicht hat, übernimmt ihn (ausgehend: zum Zurückrufen
 * von jedem Gerät); wer ihn hat, ersetzt ihn nur durch den aussagekräftigeren Stand – angenommen schlägt abgelehnt
 * schlägt verpasst schlägt fehlgeschlagen, bei angenommen zählt die längere Dauer. So wird aus „auf anderem Gerät
 * angenommen“ (angenommen, 0 s) der echte Anruf mit Dauer, und nichts wird je schlechter – nach demselben Maß trägt auch
 * jedes Gerät seine eigenen Anrufe ein ([logged]).
 */
object OwnCalls {
    /** Längster Anruf, den der Abgleich annimmt. */
    private const val MAX_DURATION_SEC = 24 * 3600
    private val CALL_ID = Regex("[0-9a-fA-F-]{8,64}")
    private val KEY = Regex("[0-9a-f]{64}")

    fun payload(call: CallEntity) = Payload.OwnCall(
        id = call.id,
        peer = call.peerKey,
        outgoing = call.outgoing,
        startedAt = call.startedAt,
        durationSec = call.durationSec,
        status = call.status,
        video = call.video,
        groupId = call.groupId,
    )

    /** Eintrag aus dem Abgleich; null, wenn er nicht taugt. Der Beginn liegt nie in der Zukunft. */
    fun entity(p: Payload.OwnCall, now: Long): CallEntity? {
        if (!CALL_ID.matches(p.id) || !KEY.matches(p.peer)) return null
        if (p.status !in CallStatus.COMPLETED..CallStatus.FAILED) return null
        if (p.groupId != null && p.groupId.length > 128) return null
        return CallEntity(
            id = p.id,
            peerKey = p.peer,
            outgoing = p.outgoing,
            startedAt = p.startedAt.coerceIn(1, now),
            durationSec = p.durationSec.coerceIn(0, MAX_DURATION_SEC),
            status = p.status,
            video = p.video,
            groupId = p.groupId,
        )
    }

    /**
     * Was nach dem Abgleich von [incoming] in der Anrufliste steht; null = nichts ändern. Der Beginn bleibt der eigene,
     * damit der Eintrag in der Liste nicht springt. Bei Gruppenanrufen zählt nur die Gruppe: Ein Gerät, das einem Gruppenanruf
     * erst nach dem Klingeln beitrat („Gruppenanruf läuft · Beitreten“), führt sich selbst als Gegenüber – der Anrufer im
     * eigenen Eintrag bleibt.
     */
    fun merge(local: CallEntity?, incoming: CallEntity): CallEntity? {
        if (local == null) return incoming
        if (!sameCall(local, incoming)) return null
        val better = rank(incoming.status) > rank(local.status) ||
            (incoming.status == CallStatus.COMPLETED && local.status == CallStatus.COMPLETED && incoming.durationSec > local.durationSec)
        if (!better) return null
        return incoming.copy(
            startedAt = local.startedAt,
            video = local.video || incoming.video,
            peerKey = if (local.groupId != null) local.peerKey else incoming.peerKey,
        )
    }

    /**
     * Was in der Anrufliste steht, wenn dieses Gerät Anruf [call] (noch einmal) einträgt – nach demselben Maß wie [merge],
     * nichts wird schlechter: Tritt man einem Gruppenanruf nach dem Klingeln noch bei, wird aus „verpasst“ der Anruf mit
     * Dauer (Beginn und Anrufer bleiben); klingelt derselbe Anruf später noch einmal und man verpasst es, bleibt er geführt.
     * Ein anderer Anruf unter derselben ID ersetzt den Eintrag wie bisher.
     */
    fun logged(local: CallEntity?, call: CallEntity): CallEntity =
        merge(local, call) ?: local?.takeIf { sameCall(it, call) } ?: call

    /**
     * Zählt der Eintrag des Anrufs im Chat als ungelesen? Nur ein verpasster eingehender – er soll wie eine ungelesene
     * Nachricht am Chat stehen, bis jemand den Chat öffnet. Geführte, abgelehnte (das war eine Entscheidung) und eigene
     * Anrufe nie.
     */
    fun unread(call: CallEntity): Boolean = !call.outgoing && call.status == CallStatus.MISSED

    /**
     * Stand vorher [before] als verpasst in der Liste und jetzt nicht mehr ([after], etwa auf einem anderen eigenen Gerät
     * beigetreten)? Dann muss „Verpasster Anruf“ weg.
     */
    fun noLongerMissed(before: CallEntity?, after: CallEntity): Boolean =
        before != null && !before.outgoing && before.status == CallStatus.MISSED && after.status != CallStatus.MISSED

    /**
     * Aus der Anrufliste gelöscht (ChatRepository.deleteCalls)? Einzeln (seit [own]) bzw. mit der ganzen Liste, die bis zum
     * Anruf mit Beginn [all] reichte – dann bringt ihn nichts zurück. Später begonnene (auch ein Anruf, der beim Leeren noch
     * lief) kommen wie sonst in die Liste.
     */
    fun deleted(own: Long?, all: Long?, startedAt: Long): Boolean = own != null || (all != null && startedAt <= all)

    /** Derselbe Anruf: dieselbe Gruppe bzw. – einzeln – dasselbe Gegenüber. */
    private fun sameCall(a: CallEntity, b: CallEntity) = a.groupId == b.groupId && (a.groupId != null || a.peerKey == b.peerKey)

    private fun rank(status: Int) = when (status) {
        CallStatus.COMPLETED -> 3
        CallStatus.DECLINED -> 2
        CallStatus.MISSED -> 1
        else -> 0
    }
}
