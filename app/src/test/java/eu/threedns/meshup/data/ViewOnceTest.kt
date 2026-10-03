package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.mesh.protocol.AlbumInfo
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.ViewOnceMedia
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** „Einmal ansehen“: Form auf dem Draht, was Empfänger daraus machen und was damit nicht geht. */
class ViewOnceTest {
    private val photo = byteArrayOf(1, 2, 3)
    private val voice = byteArrayOf(4, 5)
    private val offer = FileOffer(
        fileId = ByteArray(16),
        name = "Video.mp4",
        mime = "video/mp4",
        size = 1000,
        chunkSize = 256,
        key = ByteArray(32),
        hashes = ByteArray(32),
        thumbnail = byteArrayOf(9, 9),
        width = 1280,
        height = 720,
        durationMs = 4000,
    )

    private fun message(kind: Int, viewOnce: Boolean = true, outgoing: Boolean = false, text: String? = null) = MessageEntity(
        id = "m",
        conversationId = "c",
        senderKey = "k",
        outgoing = outgoing,
        kind = kind,
        text = text,
        timestamp = 1,
        sentAt = 1,
        viewOnce = viewOnce,
    )

    @Test
    fun photoGoesIntoItsOwnFieldWithANoticeForOlderVersions() {
        val plain = Payload.Message(
            id = "m1",
            sentAt = 5,
            text = "Bildunterschrift",
            image = photo,
            imageWidth = 640,
            imageHeight = 480,
            link = LinkPreviewInfo("https://3dns.eu"),
            album = AlbumInfo("a", 0),
            forwarded = true,
            replyTo = "r1",
            expiresInMs = 1000,
        )
        val wire = ViewOnce.wrap(plain, ViewOnce.Kind.PHOTO, ResourceTexts.GERMAN)
        // Ältere Versionen sehen nur den Hinweis – kein Foto, keine Bildunterschrift.
        assertEquals("📷 Foto zum einmaligen Ansehen – zum Öffnen MeshUp aktualisieren.", wire.text)
        assertNull(wire.image)
        assertNull(wire.link)
        assertNull(wire.album)
        assertFalse(wire.forwarded)
        // Antwort und Nachrichtendauer bleiben.
        assertEquals("r1", wire.replyTo)
        assertEquals(1000L, wire.expiresInMs)
        assertArrayEquals(photo, wire.viewOnce!!.image)
        assertEquals(640, wire.viewOnce!!.width)

        val received = ViewOnce.unwrap(wire)!!
        assertArrayEquals(photo, received.image)
        assertEquals(640, received.imageWidth)
        assertEquals(480, received.imageHeight)
        assertNull("Hinweis für ältere Versionen fällt weg", received.text)
        assertNull(received.viewOnce)
        assertEquals("r1", received.replyTo)
    }

    @Test
    fun voiceAndVideoAreUnwrappedWithoutWaveformOrThumbnail() {
        val voiceWire = ViewOnce.wrap(Payload.Message(id = "v", sentAt = 1, audio = voice, audioDurationMs = 3000, waveform = byteArrayOf(7)), ViewOnce.Kind.VOICE, ResourceTexts.ENGLISH)
        assertEquals("🎤 View once voice message – update MeshUp to open it.", voiceWire.text)
        assertNull(voiceWire.audio)
        assertNull(voiceWire.waveform)
        val voiceIn = ViewOnce.unwrap(voiceWire)!!
        assertArrayEquals(voice, voiceIn.audio)
        assertEquals(3000, voiceIn.audioDurationMs)
        assertNull(voiceIn.waveform)

        val videoWire = ViewOnce.wrap(Payload.Message(id = "f", sentAt = 1, file = offer), ViewOnce.Kind.VIDEO, ResourceTexts.ENGLISH)
        assertNull(videoWire.file)
        assertNull("Kein Vorschaubild auf dem Draht", videoWire.viewOnce!!.file!!.thumbnail)
        val videoIn = ViewOnce.unwrap(videoWire)!!
        assertEquals("Video.mp4", videoIn.file!!.name)
        assertNull(videoIn.file!!.thumbnail)
        assertEquals(4000, videoIn.file!!.durationMs)
    }

    @Test
    fun normalMessagesStayAsTheyAreAndBrokenOnesAreDropped() {
        val normal = Payload.Message(id = "n", sentAt = 1, text = "Hallo")
        assertSame(normal, ViewOnce.unwrap(normal))
        assertNull(ViewOnce.unwrap(Payload.Message(id = "e", sentAt = 1, viewOnce = ViewOnceMedia())))
        assertNull(ViewOnce.unwrap(Payload.Message(id = "t", sentAt = 1, viewOnce = ViewOnceMedia(image = photo, audio = voice))))
    }

    @Test
    fun kindOfAMessage() {
        assertEquals(ViewOnce.Kind.PHOTO, ViewOnce.kindOf(message(MessageKind.IMAGE)))
        assertEquals(ViewOnce.Kind.VOICE, ViewOnce.kindOf(message(MessageKind.VOICE)))
        assertEquals(ViewOnce.Kind.VIDEO, ViewOnce.kindOf(message(MessageKind.FILE)))
        assertNull(ViewOnce.kindOf(message(MessageKind.IMAGE, viewOnce = false)))
    }

    @Test
    fun viewOnceNeverLeavesTheApp() {
        val incoming = message(MessageKind.IMAGE)
        val own = message(MessageKind.IMAGE, outgoing = true)
        assertTrue(ChatRepository.isViewOnce(incoming))
        assertFalse(ChatRepository.isForwardable(incoming))
        assertFalse(ChatRepository.canStar(incoming))
        assertFalse(ChatRepository.canEdit(own, now = 2))
        assertFalse(Pins.canPin(incoming))
        // Gegenprobe: dasselbe Foto ohne „Einmal ansehen“.
        val normal = message(MessageKind.IMAGE, viewOnce = false)
        assertFalse(ChatRepository.isViewOnce(normal))
        assertTrue(ChatRepository.isForwardable(normal))
        assertTrue(ChatRepository.canStar(normal))
        assertTrue(Pins.canPin(normal))
    }
}
