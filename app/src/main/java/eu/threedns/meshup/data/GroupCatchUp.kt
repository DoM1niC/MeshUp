package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus

/**
 * Nachreichen an neue Gruppenmitglieder (ChatRepository.catchUpNewMembers): Wer eine Gruppennachricht schreibt, schickt
 * sie an die Mitglieder, die er kennt. Kam der Gruppenstand mit einem neuen Mitglied hier erst später an – etwa weil dieses
 * Gerät beim Beitritt offline war oder der Stand über einen Umweg kam –, gingen die eigenen Nachrichten dazwischen nur an
 * die alte Liste: Dem Neuen fehlten genau die ersten Nachrichten nach seinem Beitritt. Mit dem Stand werden sie ihm
 * nachgereicht – nur was seit der Änderung beim Admin geschrieben wurde (nichts aus der Zeit davor), höchstens
 * [MAX_MESSAGES] und aus den letzten [WINDOW_MS]. Reine Logik (GroupCatchUpTest).
 */
object GroupCatchUp {
    /** Weiter zurück wird nicht nachgereicht, auch wenn der Gruppenstand so lange unterwegs war. */
    const val WINDOW_MS = 24 * 3600_000L

    const val MAX_MESSAGES = 50

    /** Ab wann (eigene Uhr): ab der Version des Gruppenstands (Uhr des Admins), höchstens [WINDOW_MS] zurück. */
    fun since(version: Long, now: Long): Long = maxOf(version, now - WINDOW_MS)

    /**
     * Taugt [m] zum Nachreichen? Eigene, gesendete Nachrichten – keine Hinweise, Anrufe, gelöschten, nicht gesendeten oder
     * fehlgeschlagenen (die gehen mit „Erneut senden“ ohnehin an alle heutigen Mitglieder).
     */
    fun eligible(m: MessageEntity): Boolean =
        m.outgoing && !m.deleted && m.sentAt > 0L && m.status != MessageStatus.FAILED &&
            m.kind != MessageKind.SYSTEM && m.kind != MessageKind.CALL

    /** An wen von [newMembers]: nur, wer sie noch nicht hat ([haveIt] = Empfänger mit Zustellstand). */
    fun targets(newMembers: Collection<String>, haveIt: Set<String>): List<String> = newMembers.filter { it !in haveIt }.distinct()
}
