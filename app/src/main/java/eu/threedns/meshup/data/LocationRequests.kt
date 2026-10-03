package eu.threedns.meshup.data

import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.RequestState

/**
 * Bitte um den Live-Standort, wie man es von Messengern kennt: Im Einzelchat fragt man an („Du hast um den
 * Live-Standort gebeten“), das Gegenüber sieht „Anna möchte deinen Live-Standort sehen“ und teilt seinen Live-Standort
 * (Dauer wie aus dem Anhänge-Blatt) oder lehnt ab. Wer nichts tut, lässt die Anfrage nach [TTL_MS] ablaufen. Je Chat
 * gibt es höchstens eine offene eigene Anfrage; eine neue des Gegenübers löst seine alte ab.
 *
 * Draht: eine Textnachricht mit [eu.threedns.meshup.mesh.protocol.LocationRequestInfo] – ältere Versionen überlesen
 * das Feld und zeigen nur den Text ([fallbackText], in der Sprache des Absenders). Geteilt wird mit einem gewöhnlichen
 * Live-Standort, der auf die Anfrage verweist ([eu.threedns.meshup.mesh.protocol.LocationInfo.requestId]); abgelehnt
 * mit [eu.threedns.meshup.mesh.protocol.Payload.LocationRequestAnswer]. Jeder Live-Standort des Gegenübers erledigt
 * eine offene Anfrage – auch der einer älteren Version, die nur den Text gesehen und von Hand geteilt hat.
 *
 * Gruppen bewusst nicht: Dort bräuchte jede Anfrage einen Stand je Mitglied (wer teilt, wer lehnt ab), und der
 * Live-Standort ginge an die ganze Gruppe statt an den, der gefragt hat. Kommt doch eine Anfrage in einer Gruppe an,
 * bleibt sie eine Textnachricht – wie bei älteren Versionen.
 */
object LocationRequests {
    /** So lange gilt eine Anfrage (beim Empfänger ab Empfang). */
    const val TTL_MS = 24 * 3600_000L

    /** Dauer beim Teilen – dieselbe Auswahl wie beim Live-Standort aus dem Anhänge-Blatt. */
    val DURATIONS = listOf(15 * 60_000L, 3600_000L, 8 * 3600_000L)

    /** Vorgewählt bzw. aus der Benachrichtigung (wie im Dialog „Live-Standort teilen“). */
    const val DEFAULT_DURATION = 3600_000L

    /** Was die Blase zeigt. */
    enum class Shown { OPEN, SHARED, DECLINED, EXPIRED }

    fun shown(state: Int, until: Long, now: Long): Shown = when (state) {
        RequestState.SHARED -> Shown.SHARED
        RequestState.DECLINED -> Shown.DECLINED
        RequestState.OPEN -> if (until > now) Shown.OPEN else Shown.EXPIRED
        else -> Shown.EXPIRED
    }

    fun shown(m: MessageEntity, now: Long): Shown = shown(m.requestState, m.requestUntil, now)

    /** Kann man auf diese Anfrage antworten (Teilen, Ablehnen)? Nur eingehende, offene, nicht gelöschte. */
    fun canAnswer(m: MessageEntity, now: Long): Boolean =
        m.kind == MessageKind.LOCATION_REQUEST && !m.outgoing && !m.deleted && shown(m, now) == Shown.OPEN

    /**
     * Eine Antwort ([eu.threedns.meshup.mesh.protocol.Payload.LocationRequestAnswer]) auf die eigene Anfrage [m]
     * annehmen? Nur vom Gefragten: [sender] ist das Konto des Absenders (nicht sein Gerät) und damit die ID seines
     * Einzelchats. Auch, wenn die Anfrage hier schon abgelaufen ist.
     */
    fun acceptsAnswer(m: MessageEntity, sender: String): Boolean =
        m.kind == MessageKind.LOCATION_REQUEST && m.outgoing && !m.deleted && m.conversationId == sender

    /** Ob man hier anfragen kann – und wenn nicht, warum. */
    enum class Check { OK, NOT_DIRECT, BLOCKED, ALREADY_OPEN, ALREADY_SHARING }

    /**
     * [type] des Chats, Kontakt [blocked], eigene Anfrage noch offen ([openRequest]), das Gegenüber teilt seinen
     * Live-Standort schon mit mir ([peerSharing]).
     */
    fun check(type: Int, blocked: Boolean, openRequest: Boolean, peerSharing: Boolean): Check = when {
        type != ConversationType.DIRECT -> Check.NOT_DIRECT
        blocked -> Check.BLOCKED
        openRequest -> Check.ALREADY_OPEN
        peerSharing -> Check.ALREADY_SHARING
        else -> Check.OK
    }

    /**
     * Ende einer eingehenden Anfrage in der eigenen Uhr: die Restlaufzeit laut Absender ([until] − [sentAt], höchstens
     * [TTL_MS]) ab Empfang – wie beim Live-Standort, damit falsch gehende Uhren nicht stören. Kommt sie spät an,
     * gilt sie hier etwas länger; eine Antwort danach erkennt der Anfragende trotzdem (Verweis auf die Anfrage).
     */
    fun localUntil(until: Long, sentAt: Long, now: Long): Long = now + (until - sentAt).coerceIn(0, TTL_MS)

    /** Dauer, die man beim Teilen wählen kann? */
    fun validDuration(ms: Long): Boolean = ms in DURATIONS

    /** Text für ältere Versionen, die Anfragen nicht kennen – in der Sprache des Absenders. */
    fun fallbackText(texts: TextSource = AppTexts): String = texts.get(R.string.locreq_fallback)

    /** Eine Zeile Vorschau (Chatliste, Benachrichtigung, Zitat): „📍 bittet um deinen Live-Standort“ bzw. „📍 Live-Standort angefragt“. */
    fun preview(outgoing: Boolean, texts: TextSource = AppTexts): String =
        texts.get(if (outgoing) R.string.locreq_preview_out else R.string.locreq_preview_in)
}
