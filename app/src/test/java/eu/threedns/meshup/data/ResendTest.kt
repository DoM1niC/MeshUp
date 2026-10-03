package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.ui.chat.albumCandidate
import eu.threedns.meshup.ui.chat.albumMetaRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** „Erneut senden“: welche Nachrichten das rote Ausrufezeichen tragen und was mit nie vorbereiteten passiert. */
class ResendTest {
    private fun message(
        id: String = "m",
        kind: Int = MessageKind.TEXT,
        outgoing: Boolean = true,
        status: Int = MessageStatus.FAILED,
        sentAt: Long = 1_000,
        deleted: Boolean = false,
        mediaPath: String? = null,
        albumId: String? = null,
        time: Long = 1_000,
    ) = MessageEntity(
        id = id,
        conversationId = "c",
        senderKey = "k",
        outgoing = outgoing,
        kind = kind,
        text = null,
        mediaPath = mediaPath,
        timestamp = time,
        sentAt = sentAt,
        status = status,
        deleted = deleted,
        albumId = albumId,
    )

    private fun row(m: MessageEntity) = MessageRow(m, null, null, null, null, null, null, null, null)

    @Test
    fun everyFailedOwnMessageCanBeSentAgain() {
        listOf(MessageKind.TEXT, MessageKind.IMAGE, MessageKind.VOICE, MessageKind.FILE, MessageKind.LOCATION, MessageKind.POLL).forEach {
            assertTrue("Art $it", ChatRepository.isFailed(message(kind = it)))
        }
    }

    @Test
    fun noExclamationMarkForOthersDeletedNoticesOrSuccess() {
        assertFalse(ChatRepository.isFailed(message(outgoing = false)))
        assertFalse(ChatRepository.isFailed(message(deleted = true)))
        assertFalse(ChatRepository.isFailed(message(kind = MessageKind.SYSTEM)))
        assertFalse(ChatRepository.isFailed(message(kind = MessageKind.CALL)))
        listOf(MessageStatus.PENDING, MessageStatus.SENT, MessageStatus.DELIVERED, MessageStatus.READ).forEach {
            assertFalse("Status $it", ChatRepository.isFailed(message(status = it)))
        }
    }

    @Test
    fun placeholderIsRecognisedOnlyWhileNeverSealed() {
        // Vorbereiten gescheitert: nie versiegelt (sentAt = 0) – fehlgeschlagen oder im neuen Versuch (Uhr).
        assertTrue(ChatRepository.isUnsent(message(kind = MessageKind.IMAGE, sentAt = 0)))
        assertTrue(ChatRepository.isUnsent(message(kind = MessageKind.FILE, sentAt = 0, status = MessageStatus.PENDING)))
        // Abgelaufen oder zu groß beim Versiegeln: echte Nachricht mit Inhalt.
        assertFalse(ChatRepository.isUnsent(message(kind = MessageKind.IMAGE)))
        // Fremd oder gelöscht: kein Platzhalter.
        assertFalse(ChatRepository.isUnsent(message(kind = MessageKind.FILE, sentAt = 0, outgoing = false)))
        assertFalse(ChatRepository.isUnsent(message(kind = MessageKind.FILE, sentAt = 0, deleted = true)))
    }

    @Test
    fun placeholderPreviewNeverLeavesTheApp() {
        val placeholder = message(kind = MessageKind.IMAGE, sentAt = 0, mediaPath = "/x/m_thumb.jpg")
        assertFalse(ChatRepository.isForwardable(placeholder))
        assertFalse(ChatRepository.canStar(placeholder))
        assertFalse(ChatRepository.canEdit(placeholder, now = 1_000))
    }

    @Test
    fun failedAlbumPartStaysInItsAlbum() {
        val ok = row(message("a", MessageKind.IMAGE, status = MessageStatus.SENT, mediaPath = "/x/a.jpg", albumId = "al", time = 1))
        // Ohne lesbares Vorschaubild – trotzdem an seinem Platz im Raster.
        val unsent = row(message("b", MessageKind.IMAGE, sentAt = 0, albumId = "al", time = 2))
        assertTrue(albumCandidate(ok))
        assertTrue(albumCandidate(unsent))
        // Eingegangenes Foto ohne Datei gehört nicht ins Raster.
        assertFalse(albumCandidate(row(message("c", MessageKind.IMAGE, outgoing = false, status = MessageStatus.DELIVERED, albumId = "al"))))
        // Das Album zeigt den schlechtesten Stand: fehlgeschlagen.
        assertEquals(MessageStatus.FAILED, albumMetaRow(listOf(ok, unsent)).message.status)
    }
}
