package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.mesh.protocol.AlbumInfo
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Alben in Netz-Chats (Bridge-Link 1.8, album.v1): was als Album gilt, wo spät oder in anderer Reihenfolge eintreffende Teile
 * landen, und dass die Zahlen der Teile und Videos ältere Versionen nicht stören.
 */
class NetAlbumTest {
    private fun part(id: String, index: Int, time: Long) = MessageEntity(
        id = id,
        conversationId = "x:c",
        senderKey = "x:anna",
        outgoing = false,
        kind = MessageKind.IMAGE,
        timestamp = time,
        sentAt = time,
        status = MessageStatus.DELIVERED,
        albumId = "5f0c2a9e7d4b41e3a8c6b0d2e9f17a35",
        albumIndex = index,
    )

    @Test
    fun albumIdsAndPositionsLikeMeshUpChats() {
        assertTrue(Networks.albumOk(AlbumInfo("5f0c2a9e7d4b41e3a8c6b0d2e9f17a35", 0)))
        assertTrue(Networks.albumOk(AlbumInfo("8f6e2c1a-4b3d-4e5f-9a8b-7c6d5e4f3a2b", 99, 100, 3)))
        assertFalse(Networks.albumOk(AlbumInfo("\$evt:bridge.meshup.invalid", 0)))
        assertFalse(Networks.albumOk(AlbumInfo("", 0)))
        assertFalse(Networks.albumOk(AlbumInfo("a", 100)))
        assertFalse(Networks.albumOk(AlbumInfo("a", -1)))
        assertFalse(Networks.albumOk(null))
    }

    @Test
    fun laterPartsJoinTheAlbumAtTheirPosition() {
        // Der erste Teil, der ankommt, nimmt die Zeit des Netzes.
        assertEquals(5_000L, Networks.albumTimestamp(null, 2, 5_000L))
        // Teil 0 kommt nach Teil 2 (WhatsApp lädt einzeln): vor ihm, auch wenn das Netz eine spätere Zeit nennt.
        val first = part("p2", 2, 5_000L)
        assertEquals(4_998L, Networks.albumTimestamp(first, 0, 9_000L))
        // Teil 3 kommt Minuten später: direkt dahinter, nicht ans Ende des Chats.
        assertEquals(5_001L, Networks.albumTimestamp(first, 3, 300_000L))
        // Bezug auf einen schon eingereihten Teil ergibt dieselbe Zeit wie über den ersten.
        assertEquals(Networks.albumTimestamp(first, 1, 0), Networks.albumTimestamp(part("p0", 0, 4_998L), 1, 0))
    }

    @Test
    fun countsTravelButOlderVersionsStillRead() {
        val msg = Payload.Message("m-1", 1, image = byteArrayOf(1, 2), album = AlbumInfo("a-1", 0, 3, 1))
        val back = Codec.decodePayload(Codec.encodePayload(msg)) as Payload.Message
        assertEquals(AlbumInfo("a-1", 0, 3, 1), back.album)
        // Ohne Zahlen steht nur id und index im CBOR – wie bisher, ältere Versionen sehen keinen Unterschied.
        val old = Payload.Message("m-2", 1, image = byteArrayOf(1, 2), album = AlbumInfo("a-1", 1))
        val bytes = Codec.encodePayload(old)
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("count"))
        assertEquals(AlbumInfo("a-1", 1, 0, 0), (Codec.decodePayload(bytes) as Payload.Message).album)
    }
}
