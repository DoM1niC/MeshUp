package eu.threedns.meshup.ui.stories

import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.ui.stories.StoryFromChat.Media
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StoryFromChatTest {
    private fun message(kind: Int, media: String? = null, fileId: String? = null, deleted: Boolean = false, viewOnce: Boolean = false) =
        MessageEntity(
            id = "m1",
            conversationId = "c1",
            senderKey = "k",
            outgoing = false,
            kind = kind,
            mediaPath = media,
            fileId = fileId,
            timestamp = 1,
            sentAt = 1,
            deleted = deleted,
            viewOnce = viewOnce,
        )

    private fun file(id: String, mime: String, complete: Boolean = true, own: Boolean = false) =
        FileStatus(id, "a", mime, 10, 2, if (complete) 2 else 1, complete, wanted = true, own = own)

    @Test
    fun photosAndVideosOnThePhone() {
        assertEquals(Media.IMAGE, StoryFromChat.mediaOf(message(MessageKind.IMAGE, media = "/data/m.jpg"), null))
        assertEquals(Media.VIDEO, StoryFromChat.mediaOf(message(MessageKind.FILE, fileId = "f1"), file("f1", "video/mp4")))
        // Foto als Datei (Qualität „Original“) und eigene Dateien, auch bevor der Stand „complete“ meldet.
        assertEquals(Media.IMAGE, StoryFromChat.mediaOf(message(MessageKind.FILE, fileId = "f1"), file("f1", "image/png")))
        assertEquals(Media.VIDEO, StoryFromChat.mediaOf(message(MessageKind.FILE, fileId = "f1"), file("f1", "VIDEO/MP4", complete = false, own = true)))
    }

    @Test
    fun nothingElse() {
        // Foto noch nicht geladen, Datei unvollständig bzw. unbekannt, kein Bild oder Video.
        assertNull(StoryFromChat.mediaOf(message(MessageKind.IMAGE), null))
        assertNull(StoryFromChat.mediaOf(message(MessageKind.FILE, fileId = "f1"), file("f1", "video/mp4", complete = false)))
        assertNull(StoryFromChat.mediaOf(message(MessageKind.FILE, fileId = "f1"), null))
        assertNull(StoryFromChat.mediaOf(message(MessageKind.FILE, fileId = "f1"), file("f2", "video/mp4")))
        assertNull(StoryFromChat.mediaOf(message(MessageKind.FILE, fileId = "f1"), file("f1", "application/pdf")))
        assertNull(StoryFromChat.mediaOf(message(MessageKind.FILE, fileId = "f1"), file("f1", "image/svg+xml")))
        assertNull(StoryFromChat.mediaOf(message(MessageKind.VOICE, media = "/data/v.ogg"), null))
        // Gelöscht bzw. „Einmal ansehen“: nie.
        assertNull(StoryFromChat.mediaOf(message(MessageKind.IMAGE, media = "/data/m.jpg", deleted = true), null))
        assertNull(StoryFromChat.mediaOf(message(MessageKind.IMAGE, media = "/data/m.jpg", viewOnce = true), null))
    }
}
