package eu.threedns.meshup.notifications

import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType

/**
 * Kopf der Benachrichtigung eines Chats – rein, damit es prüfbar bleibt.
 *
 * [title] = Gruppenname (auch bei Gruppen im Netz) bzw. Name des Gegenübers. [groupStyle] = als Gruppenunterhaltung mit
 * Absender je Nachricht. Steht nur ein Hinweis da – „Du bist der Gruppe beigetreten“, „… hat dich zur Gruppe
 * hinzugefügt“, „Beitritt abgelehnt“ (Systemnachrichten zählen nicht als ungelesen, die Benachrichtigung zeigt dann nur
 * diesen Text) –, hat er keinen Absender: Dann spricht der Chat selbst ([hintFromChat]: Schlüssel = Chat-ID, Name =
 * [title], Bild der Gruppe), als Einzelunterhaltung. Früher stand dort der Name zum Schlüssel des Chats, und den gibt es
 * als Kontakt nicht: „~1a2b3c4d“, die ersten Zeichen der Gruppen-ID.
 */
internal data class NotificationHead(val title: String, val groupStyle: Boolean, val hintFromChat: Boolean) {
    companion object {
        /** Gruppe in der Benachrichtigung: MeshUp-Gruppe oder Netz-Chat ohne Gegenüber (Gruppe bzw. Kanal im Netz). */
        fun isGroup(conv: ConversationEntity): Boolean =
            conv.type == ConversationType.GROUP || (conv.type == ConversationType.NETWORK && conv.peerKey == null)

        /**
         * [hintOnly] = keine ungelesene Nachricht, nur der Hinweistext. [peerName] = Name des Gegenübers (Kontakt bzw.
         * Kontakt im Netz) – nur für Einzelchats nötig. [groupFallback] = „Gruppe“, wenn eine Gruppe keinen Namen hat.
         */
        fun of(conv: ConversationEntity, hintOnly: Boolean, peerName: String?, groupFallback: String): NotificationHead {
            val group = isGroup(conv)
            val title = when {
                group -> conv.title?.takeIf { it.isNotBlank() } ?: groupFallback
                conv.type == ConversationType.NETWORK -> conv.title?.takeIf { it.isNotBlank() } ?: peerName.orEmpty()
                else -> peerName.orEmpty()
            }
            return NotificationHead(title, groupStyle = group && !hintOnly, hintFromChat = group && hintOnly)
        }
    }
}
