package eu.threedns.meshup.data

import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageStatus
import java.util.UUID

/**
 * Broadcast-Listen wie bei WhatsApp: Eine Nachricht geht an bis zu [MAX_RECIPIENTS] Kontakte, und
 * jeder bekommt sie einzeln als ganz gewöhnliche Direktnachricht. Die Empfänger sehen einander nicht,
 * Antworten landen im Einzelchat, am Protokoll ändert sich nichts – ältere Versionen merken nichts.
 *
 * Die Liste ist eine Unterhaltung vom Typ BROADCAST (nur auf diesem Gerät), ihre Empfänger stehen in
 * group_members. Eine Rundnachricht steht als **Original** in der Liste und wird selbst nie versandt;
 * jeder Empfänger bekommt eine **Kopie** mit eigener, zufälliger ID, die zugleich im Einzelchat mit ihm
 * steht (mit Megafon-Zeichen). Zusammen hält sie die Spalte `broadcastId`: am Original und an jeder
 * Kopie die ID des Originals – nur in der Datenbank dieses Geräts, nie im Umschlag. Für die Empfänger
 * ist die Kopie von einer einzeln geschriebenen Nachricht nicht zu unterscheiden.
 * Zustellung, Lesebestätigungen, Antworten, Bearbeiten und „Für alle löschen“ laufen über die Kopien;
 * das Original zeigt den Sammelstatus ([aggregate]), die Nachrichteninfo den Stand je Empfänger.
 * Mediendateien liegen nur einmal auf der Platte: Original und Kopien zeigen auf dieselbe Datei.
 *
 * Rein, damit sich die Regeln ohne Gerät prüfen lassen; Senden und Speichern macht [ChatRepository].
 */
object Broadcasts {
    /** Höchstens so viele Empfänger je Liste (wie bei WhatsApp). */
    const val MAX_RECIPIENTS = 256

    private val KEY = Regex("^[0-9a-f]{64}$")

    /** Ist [m] die Kopie einer eigenen Rundnachricht in ihrem Einzelchat? (Dort steht das Megafon.) */
    fun isCopy(m: MessageEntity): Boolean = m.outgoing && m.broadcastId != null && m.broadcastId != m.id

    /** ID des Originals zu einer Kopie – null bei allen anderen Nachrichten (auch beim Original selbst). */
    fun masterIdOf(m: MessageEntity): String? = m.broadcastId.takeIf { isCopy(m) }

    /** Die Kopien einer Rundnachricht nach Empfänger (= ID des Einzelchats) – etwa für Zitate. */
    fun copiesByRecipient(family: Collection<MessageEntity>): Map<String, String> =
        family.filter { isCopy(it) && !it.deleted }.associate { it.conversationId to it.id }

    /**
     * Wer eine Rundnachricht bekommt: die Empfänger der Liste in ihrer Reihenfolge, ohne Doppelte,
     * ohne einen selbst und ohne Blockierte – höchstens [MAX_RECIPIENTS].
     */
    fun targets(recipients: List<String>, blocked: Set<String>, isMine: (String) -> Boolean): List<String> =
        recipients.asSequence()
            .distinct()
            .filter { KEY.matches(it) && it !in blocked && !isMine(it) }
            .take(MAX_RECIPIENTS)
            .toList()

    /**
     * Die Kopie für [recipientKey]: gleicher Inhalt und gleiche Zeit wie das Original, eigene ID, im
     * Einzelchat (dessen ID ist der Schlüssel). [quote] = Kopie der zitierten Nachricht bei diesem
     * Empfänger, falls es sie gibt; selbstlöschend nach der Einstellung des Einzelchats
     * ([disappearingMs]). Die Mediendateien teilt sie mit dem Original – die Datei bleibt, solange
     * noch eine Nachricht auf sie zeigt.
     */
    fun copyOf(
        master: MessageEntity,
        recipientKey: String,
        disappearingMs: Long,
        quote: String?,
        id: String = UUID.randomUUID().toString(),
    ): MessageEntity = master.copy(
        id = id,
        conversationId = recipientKey,
        replyToId = quote,
        expiresAt = if (disappearingMs > 0) master.sentAt + disappearingMs else 0,
        status = MessageStatus.PENDING,
        starredAt = 0,
        viewedAt = 0,
        broadcastId = master.id,
    )

    /**
     * Sammelstatus des Originals aus den Zuständen der Kopien – wie bei WhatsApp der schwächste:
     * gelesen erst, wenn alle gelesen haben, zugestellt, wenn alle es haben. Ist eine Kopie
     * fehlgeschlagen, zeigt das Original den Fehler (erneut senden schickt nur diese noch einmal).
     * null = keine Kopien mehr; dann bleibt der bisherige Stand.
     */
    fun aggregate(statuses: Collection<Int>): Int? = when {
        statuses.isEmpty() -> null
        MessageStatus.FAILED in statuses -> MessageStatus.FAILED
        statuses.all { it == MessageStatus.READ } -> MessageStatus.READ
        statuses.all { it >= MessageStatus.DELIVERED } -> MessageStatus.DELIVERED
        statuses.all { it >= MessageStatus.SENT } -> MessageStatus.SENT
        else -> MessageStatus.PENDING
    }

    /** Name der Liste: selbst vergeben oder automatisch „3 Empfänger“ (Zahl und Wort bleiben zusammen). */
    fun title(name: String?, recipients: Int, texts: TextSource = AppTexts): String =
        name?.trim()?.takeIf { it.isNotEmpty() } ?: texts.plural(R.plurals.bc_recipients, recipients, recipients)

    /** Untertitel im Chat: die Namen der Empfänger, alphabetisch. */
    fun recipientLine(names: Collection<String>): String = names.sortedWith(String.CASE_INSENSITIVE_ORDER).joinToString(", ")
}
