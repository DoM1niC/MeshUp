package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType

/**
 * Wer in einer Netz-Gruppe bis wohin gelesen hat – wie bei Element die kleinen Profilbilder an der Nachricht, bis zu der
 * jemand gelesen hat, und „Gelesen von N Personen“ beim Antippen. Ohne Android, damit es sich testen lässt.
 *
 * Nur in Netzen, in denen jede Lesebestätigung für alle im Raum sichtbar ist (Matrix: m.read). Bei WhatsApp und Signal geht
 * eine Bestätigung nur an den Absender; dort steht sie wie bisher in der Nachrichteninfo der eigenen Nachrichten
 * ([NetReceipts]). Gemerkt wird je Mitglied nur der neueste Stand (net_read_marks), aus net.receipt der Bridge.
 */
object NetReadMarks {
    /** Netze, deren Lesebestätigungen alle im Raum sehen. */
    private val SHARED = setOf("matrix")

    /** Zeigt [conv] die Lesestände der Mitglieder? Netz-Gruppen (ohne Gegenüber, kein Status) in einem Netz aus [SHARED]. */
    fun shown(conv: ConversationEntity?): Boolean =
        conv != null && conv.type == ConversationType.NETWORK && conv.peerKey == null && conv.netKind != NetStories.KIND_STATUS && conv.network in SHARED

    /**
     * Rückt eine Bestätigung bis zur Nachricht von [time] den Stand vor, der bis [current] reicht (null = noch keiner)? Nur
     * nach vorn: Eine Bestätigung zu einer älteren Nachricht (verspätet, aus einem Thread) setzt ihn nicht zurück. Dieselbe
     * Nachricht noch einmal behält die erste Lesezeit.
     */
    fun advances(current: Long?, time: Long): Boolean = current == null || time > current

    /** Höchstens so viele Profilbilder stehen an einer Nachricht, dahinter „+N“. */
    const val MAX_FACES = 4

    /** Wie viele Leser hinter den Profilbildern als „+N“ stehen (0 = keiner). */
    fun overflow(count: Int): Int = (count - MAX_FACES).coerceAtLeast(0)
}
