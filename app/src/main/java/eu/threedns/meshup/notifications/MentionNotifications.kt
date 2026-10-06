package eu.threedns.meshup.notifications

import eu.threedns.meshup.data.db.MessageEntity

/**
 * Erwähnungen und Benachrichtigungen wie bei WhatsApp. Reine Logik (MentionNotificationsTest), der [Notifier] führt sie aus:
 *  - Ein stummer Chat meldet sich trotzdem, wenn ich in einer ungelesenen Nachricht gemeint bin – persönlich oder mit
 *    „@alle“ ([MessageEntity.mentionsMe], auf jedem eigenen Gerät gleich bestimmt). Die Benachrichtigung zeigt dann genau
 *    diese Nachrichten; der übrige Verlauf bleibt still.
 *  - Zeigt eine Benachrichtigung eine solche Nachricht, trägt sie das „@“-Kennzeichen.
 *  - Was sonst gilt, bleibt: Benachrichtigungen ganz aus, App-Sperre ohne Inhalt, offener Chat.
 */
object MentionNotifications {
    /** Was die Benachrichtigung eines Chats aus [unread] zeigt: alles bzw. im stummen Chat nur, wo ich gemeint bin. */
    fun shown(muted: Boolean, unread: List<MessageEntity>): List<MessageEntity> =
        if (muted) unread.filter { mentioned(it) } else unread

    /** Meldet sich der Chat überhaupt? Nicht stumm immer (die Ungelesenen entscheiden), stumm nur mit einer Erwähnung. */
    fun allowed(muted: Boolean, unread: List<MessageEntity>): Boolean = !muted || unread.any { mentioned(it) }

    /** „@“-Kennzeichen: Die Benachrichtigung zeigt eine Nachricht, in der ich gemeint bin. */
    fun marked(shown: List<MessageEntity>): Boolean = shown.any { mentioned(it) }

    private fun mentioned(m: MessageEntity): Boolean = m.mentionsMe && !m.outgoing && !m.deleted
}
