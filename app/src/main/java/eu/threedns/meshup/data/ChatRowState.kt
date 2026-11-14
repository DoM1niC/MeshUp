package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.ConversationEntity

/**
 * Diese Zeile mit dem Zustand, den nur dieses Gerät bzw. der Nutzer an einem Chat ändert, aus [current] (der Zeile, wie sie
 * jetzt in der Datenbank steht): letzte Nachricht und Aktivität, Zähler der Ungelesenen, angeheftet, stumm, Entwurf samt
 * Erwähnungen, Selbstlöschen, Favorit, gesperrt, archiviert. Dafür gibt es eigene Updates je Spalte (ConversationDao.setLast,
 * incrementUnread, clearUnread, setDraft, setLocked …).
 *
 * Wer eine früher gelesene Zeile verändert als Ganzes zurückschreibt (Gruppenstand übernehmen, Gruppenbild ändern, Gruppe
 * verlassen – dazwischen liegen Signaturprüfung, Bilder, Versiegeln), setzte sonst zurück, was inzwischen geschah: Der Zähler
 * spränge wieder hoch, ein Entwurf oder eine eben gesetzte Sperre wäre weg. In derselben Schreibtransaktion lesen und schreiben.
 * [current] null = die Zeile gibt es (noch) nicht – dann bleibt diese, wie sie ist.
 */
internal fun ConversationEntity.withLocalStateOf(current: ConversationEntity?): ConversationEntity =
    if (current == null) {
        this
    } else {
        copy(
            lastActivity = current.lastActivity,
            lastMessageId = current.lastMessageId,
            unreadCount = current.unreadCount,
            pinned = current.pinned,
            muted = current.muted,
            draft = current.draft,
            draftMentions = current.draftMentions,
            disappearingMs = current.disappearingMs,
            favorite = current.favorite,
            locked = current.locked,
            archived = current.archived,
        )
    }
