@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.mesh

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.MediaBytesSerializer
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.cbor.Cbor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** So sah ein Video auf dem Draht vor den Videonotizen aus (gleiche Namen, ohne „videoNote“). */
@Serializable
private sealed class PreNotePayload {
    @Serializable
    @SerialName("msg")
    data class Message(
        val id: String,
        val sentAt: Long,
        val text: String? = null,
        val replyTo: String? = null,
        val file: PreNoteOffer? = null,
    ) : PreNotePayload()
}

@Serializable
private data class PreNoteOffer(
    val fileId: ByteArray,
    val name: String,
    val mime: String,
    val size: Long,
    val chunkSize: Int,
    val key: ByteArray,
    @ByteString @Serializable(with = MediaBytesSerializer::class) val hashes: ByteArray,
    @ByteString @Serializable(with = MediaBytesSerializer::class) val thumbnail: ByteArray? = null,
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Int = 0,
)

/**
 * Videonotizen auf dem Draht: das Kennzeichen am Datei-Angebot ([FileOffer.videoNote]) übersteht die Rundreise, ältere
 * Versionen überlesen es (und zeigen ein gewöhnliches Video), und ohne Kennzeichen bleibt die Nachricht Byte für Byte wie
 * bisher.
 */
class VideoNoteProtocolTest {
    /** Wie Codec in älteren Versionen: unbekannte Felder überlesen. */
    private val oldCbor = Cbor { ignoreUnknownKeys = true }

    private val thumb = ByteArray(700) { (it * 7).toByte() }
    private val hashes = ByteArray(64) { it.toByte() }

    private fun message(videoNote: Boolean) = Payload.Message(
        id = "3f1c2a9e-0000-4000-8000-0000000000aa",
        sentAt = 1_790_000_000_000,
        replyTo = "3f1c2a9e-0000-4000-8000-000000000001",
        file = FileOffer(ByteArray(16) { 1 }, "PTV_20261006_120000.mp4", "video/mp4", 512_000, 262_144, ByteArray(32) { 2 }, hashes, thumb, 480, 480, 5_200, videoNote = videoNote),
    )

    @Test
    fun withAndWithoutTheMarkRoundTrip() {
        val note = Codec.decodePayload(Codec.encodePayload(message(videoNote = true))) as Payload.Message
        assertTrue(note.file!!.videoNote)
        assertEquals(480, note.file.width)
        assertEquals(480, note.file.height)
        assertEquals(5_200, note.file.durationMs)
        assertArrayEquals(thumb, note.file.thumbnail)
        val video = Codec.decodePayload(Codec.encodePayload(message(videoNote = false))) as Payload.Message
        assertFalse(video.file!!.videoNote)
    }

    @Test
    fun olderVersionsSeeAnOrdinaryVideo() {
        val old = oldCbor.decodeFromByteArray(PreNotePayload.serializer(), Codec.encodePayload(message(videoNote = true))) as PreNotePayload.Message
        val offer = old.file!!
        assertEquals("video/mp4", offer.mime)
        assertEquals(480, offer.width)
        assertEquals(5_200, offer.durationMs)
        assertArrayEquals(thumb, offer.thumbnail)
        assertEquals("3f1c2a9e-0000-4000-8000-000000000001", old.replyTo)
    }

    @Test
    fun withoutTheMarkTheBytesStayAsBefore() {
        val m = message(videoNote = false)
        val f = m.file!!
        val before = oldCbor.encodeToByteArray(
            PreNotePayload.serializer(),
            PreNotePayload.Message(
                m.id,
                m.sentAt,
                replyTo = m.replyTo,
                file = PreNoteOffer(f.fileId, f.name, f.mime, f.size, f.chunkSize, f.key, f.hashes, f.thumbnail, f.width, f.height, f.durationMs),
            ),
        )
        assertArrayEquals(before, Codec.encodePayload(m))
        // Mit Kennzeichen kommt genau das eine Feld dazu.
        assertTrue(Codec.encodePayload(message(videoNote = true)).size > before.size)
    }
}
