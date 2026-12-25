package eu.threedns.meshup.networks

import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus

/**
 * Eigene Nachricht in einem Netz-Chat bearbeiten: Texte, solange das Netz es zulässt ([NetCaps.canEdit]); Bildunterschriften
 * von Fotos, Videos und Dateien nur, wenn die Bridge sie ändern kann ([NetCaps.captionEdit], Bridge-Link 1.32) – eine ältere
 * schickte dem Netz eine Textbearbeitung, die WhatsApp verwirft und die bei Signal und Matrix das Bild ersetzt. Ohne Android,
 * damit es sich testen lässt; gefragt von der App (ChatScreen), vom Computer (DesktopApi) und vor dem Senden ([Networks.edit]).
 */
object NetEdit {
    /** So lange kennt die Bridge das Medium einer Nachricht (ihr Ereignis-Cache) – danach lehnt sie mit „zu alt“ ab. */
    const val CAPTION_MAX_AGE_MS = 48 * 3600_000L

    /** [captions] = [NetCaps.captionEdit] des Netzes. */
    fun can(m: MessageEntity, caps: NetCaps, captions: Boolean, now: Long = System.currentTimeMillis()): Boolean {
        // Noch nicht bestätigt: Das Netz kennt die Nachricht noch nicht.
        if (!m.outgoing || m.deleted || m.status == MessageStatus.PENDING || !caps.canEdit(m.sentAt, now)) return false
        if (m.kind == MessageKind.TEXT) return true
        return captions && !ChatRepository.isViewOnce(m) && ChatRepository.hasEditableText(m) && !m.text.isNullOrBlank() &&
            now - m.sentAt <= CAPTION_MAX_AGE_MS
    }
}
