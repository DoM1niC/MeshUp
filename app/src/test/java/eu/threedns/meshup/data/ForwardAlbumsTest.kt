package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.mesh.protocol.AlbumInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Weiterleiten: Alben bleiben Alben (ForwardAlbums). */
class ForwardAlbumsTest {
    private fun msg(id: String, kind: Int = MessageKind.IMAGE, album: String? = null, sender: String = "x:wa", sticker: String? = null) =
        MessageEntity(id = id, conversationId = "c", senderKey = sender, outgoing = false, kind = kind, timestamp = 0, sentAt = 0, albumId = album, sticker = sticker)

    private fun plan(vararg source: MessageEntity, videos: Set<String> = emptySet()): List<AlbumInfo?> {
        var n = 0
        return ForwardAlbums.plan(source.toList(), { it.id in videos }) { "neu${++n}" }
    }

    @Test
    fun `ganzes Album aus WhatsApp geht als ein neues Album weiter`() {
        val albums = plan(msg("1", album = "a"), msg("2", album = "a"), msg("3", MessageKind.FILE, album = "a"), videos = setOf("3"))
        assertEquals(listOf(AlbumInfo("neu1", 0, 3, 1), AlbumInfo("neu1", 1, 3, 1), AlbumInfo("neu1", 2, 3, 1)), albums)
    }

    @Test
    fun `einzelner Teil, Sticker und Text gehen ohne Album`() {
        assertEquals(listOf(null), plan(msg("1", album = "a")))
        assertEquals(listOf(null, null, null), plan(msg("1", album = "a"), msg("2", album = "a", sticker = "{}"), msg("3", MessageKind.TEXT)))
    }

    @Test
    fun `zwei Alben und eine Nachricht dazwischen`() {
        val albums = plan(msg("1", album = "a"), msg("2", album = "a"), msg("t", MessageKind.TEXT), msg("3", album = "b"), msg("4", album = "b"))
        assertEquals(listOf(0, 1), albums.take(2).map { it!!.index })
        assertEquals(null, albums[2])
        assertEquals(listOf(0, 1), albums.drop(3).map { it!!.index })
        assertNotEquals(albums[0]!!.id, albums[3]!!.id)
        // Gleiche Album-ID, anderer Absender: zwei Alben.
        val split = plan(msg("1", album = "a"), msg("2", album = "a"), msg("3", album = "a", sender = "x:other"))
        assertEquals(listOf(2, 2), split.take(2).map { it!!.count })
        assertEquals(null, split[2])
    }
}
