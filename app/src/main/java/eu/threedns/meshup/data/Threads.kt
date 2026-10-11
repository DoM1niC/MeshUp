package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind

/**
 * Welcher Teil eines Chats gemeint ist (Threads wie Matrix m.thread, siehe [Threads]): der ganze Chat, die Haupt-Timeline oder
 * ein Thread. Lesen, Suchen und Springen gelten je Teil – den Chat öffnen liest nur die Haupt-Timeline, einen Thread öffnen nur
 * ihn; „Als gelesen markieren“ aus der Chatliste, der Benachrichtigung bzw. vom Computer ohne Thread den ganzen Chat.
 */
sealed interface Timeline {
    /** Alle Nachrichten des Chats, auch die in Threads. */
    data object All : Timeline

    /** Die Haupt-Timeline: ohne Thread-Antworten (die Wurzeln stehen darin). */
    data object Main : Timeline

    /** Ein Thread: seine Antworten und die Wurzel [root] oben. */
    data class Thread(val root: String) : Timeline

    companion object {
        /** Haupt-Timeline ([root] null) bzw. der Thread mit dieser Wurzel. */
        fun of(root: String?): Timeline = if (root == null) Main else Thread(root)
    }
}

/**
 * Threads wie Element (Matrix m.thread), damit die Bridge sie verlustfrei zwischen MeshUp und Matrix (und anderen Netzen mit
 * Threads) übersetzen kann (Vertrag „Threads“, docs/funktionen.md):
 *
 *  - Ein Thread hängt an einer **Wurzel**, einer gewöhnlichen Nachricht der Haupt-Timeline; sie trägt kein Thread-Feld. Jede
 *    Antwort darin trägt die ID der Wurzel (Payload.Message.thread, MessageEntity.threadRootId) – immer die Wurzel, nie eine
 *    Zwischen-Nachricht. Keine verschachtelten Threads: „Im Thread antworten“ auf eine Nachricht in einem Thread landet in
 *    dessen Thread ([rootFor]).
 *  - replyTo einer Thread-Nachricht ist entweder eine echte Antwort im Thread (Zitat, replyFallback = false) oder nur der
 *    Rückfall für Geräte ohne Threads: die jüngste ältere Nachricht des Threads bzw. die Wurzel, replyFallback = true ([link]).
 *    Ältere MeshUp-Versionen und Netze ohne Threads zeigen Thread-Nachrichten so als gewöhnliche Antworten – nichts geht verloren.
 *  - Bearbeiten, Löschen, Reaktionen, Anpinnen, Markieren und Lesebestätigungen zielen wie sonst auf Nachrichten-IDs;
 *    Weitergeleitetes verliert seinen Thread. Keine Threads in Broadcast-Listen und an Status-Antworten.
 *
 * Ohne Android, damit es sich testen lässt.
 */
object Threads {
    /** Längste angenommene ID einer Wurzel (Nachrichten-IDs, Ereignis-IDs der Netze); längere gelten als keine. */
    const val MAX_ID = 255

    /** Ergebnis von [link]: Wurzel, Antwortziel und ob dieses nur der Rückfall ist. */
    data class Link(val root: String, val replyTo: String, val fallback: Boolean)

    /**
     * Thread-Angaben einer neuen Nachricht im Thread [root]: [explicit] = echte Antwort im Thread (Zitat); sonst der Rückfall auf
     * die jüngste ältere Nachricht des Threads [latest] bzw. – bei der ersten Antwort – auf die Wurzel.
     */
    fun link(root: String, explicit: String?, latest: String?): Link =
        if (explicit != null) Link(root, explicit, fallback = false) else Link(root, latest ?: root, fallback = true)

    /** Wurzel des Threads, in dem eine Antwort auf [m] landet: deren Thread bzw. ein neuer mit [m] als Wurzel (nie verschachtelt). */
    fun rootFor(m: MessageEntity): String = m.threadRootId ?: m.id

    /**
     * Lässt sich auf [m] im Thread antworten bzw. sein Thread öffnen? Nicht an Hinweisen, Anrufen, Gelöschtem, nie Gesendetem
     * und an Antworten auf einen Status (die gehören zum Status, nicht in einen Thread). Ob der Chat Threads kann: [allowedIn].
     */
    fun canThread(m: MessageEntity): Boolean =
        m.threadRootId != null || (
            !m.deleted && m.kind != MessageKind.SYSTEM && m.kind != MessageKind.CALL && !ChatRepository.isUnsent(m) &&
                (m.storyId == null || m.kind == MessageKind.STORY)
            )

    /**
     * Gibt es Threads in [conv]? MeshUp-Chats (Einzelchat, Gruppe) ja, Broadcast-Listen nie; Netz-Chats nur, wenn das Netz
     * laut Fähigkeiten Threads kann ([netThread] = caps.thread ≥ 1, networks.NetCaps.thread).
     */
    fun allowedIn(conv: ConversationEntity?, netThread: Boolean): Boolean = when (conv?.type) {
        ConversationType.DIRECT, ConversationType.GROUP -> true
        ConversationType.NETWORK -> netThread && conv.netKind != "channel"
        else -> false
    }

    /**
     * Thread einer eingehenden Nachricht [messageId] aus dem Feld [thread]: nur eine brauchbare ID, nie die Nachricht selbst und
     * nie an einer Antwort auf einen Status ([story]). null = Haupt-Timeline.
     */
    fun incoming(thread: String?, messageId: String, story: Boolean): String? =
        thread?.takeIf { !story && it.isNotBlank() && it.length <= MAX_ID && it != messageId && it.none { c -> c.isISOControl() } }

    /**
     * Wurzel nach dem Abbilden auf die lokale Nachricht [known] (falls hier): Steht diese selbst in einem Thread (ältere bzw.
     * fremde Gegenstellen), zählt deren Wurzel – keine verschachtelten Threads.
     */
    fun normalize(root: String, known: MessageEntity?): String = known?.threadRootId ?: known?.id ?: root

    /** Rückfall gilt nur mit Antwortziel und Thread. */
    fun fallback(flag: Boolean, replyTo: String?, thread: String?): Boolean = flag && replyTo != null && thread != null
}
