package eu.threedns.meshup.ui.stories

import android.net.Uri
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.ui.nav.StoryQueueItem
import java.io.File

/**
 * „Als Status posten“ im Chat (⋮ bei ausgewählten Nachrichten): Fotos und Videos aus dem Chat kommen in den Status-Editor
 * wie welche aus der Galerie – mit Bildunterschrift, Zeichnen und Zuschnitt. Mehrere ausgewählte werden je ein eigener
 * Status, nacheinander bearbeitet (ui.nav.StoryEditor, queue). Was dem Status dann passiert, regelt der Editor; die
 * Nachricht bleibt, wie sie ist.
 */
object StoryFromChat {
    enum class Media { IMAGE, VIDEO }

    /**
     * Foto bzw. Video der Nachricht [m], das als Status taugt ([file] = Stand ihrer Datei); null = keins: gelöscht,
     * „Einmal ansehen“, noch nicht auf dem Handy, oder eine Datei, die weder Bild noch Video ist.
     */
    fun mediaOf(m: MessageEntity, file: FileStatus?): Media? {
        if (m.deleted || ChatRepository.isViewOnce(m)) return null
        return when (m.kind) {
            MessageKind.IMAGE -> Media.IMAGE.takeIf { m.mediaPath != null }
            MessageKind.FILE -> {
                val f = file?.takeIf { it.fileId == m.fileId && (it.complete || it.own) } ?: return null
                val mime = f.mime.lowercase()
                when {
                    mime.startsWith("video/") -> Media.VIDEO
                    mime.startsWith("image/") && !mime.startsWith("image/svg") -> Media.IMAGE
                    else -> null
                }
            }
            else -> null
        }
    }

    /** Eintrag für den Editor: das Foto der Nachricht bzw. eine entschlüsselte Kopie der Datei (wie beim Öffnen). */
    suspend fun item(m: MessageEntity, media: Media, transfers: FileTransfers): StoryQueueItem {
        val file = when (m.kind) {
            MessageKind.IMAGE -> File(requireNotNull(m.mediaPath))
            else -> transfers.decryptedCopy(requireNotNull(m.fileId))
        }
        return StoryQueueItem(Uri.fromFile(file).toString(), media == Media.VIDEO)
    }
}
