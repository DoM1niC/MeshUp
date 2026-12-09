package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Neues Medium per Bearbeitung (Bridge-Link 1.22, editmedia.v1): Payload.Edit trägt image bzw. file und hideEdited, ohne sie
 * bleibt sie bytegleich; was aus der Nachricht wird (Art, Vorschau, Maße) – etwa bei der HD-Fassung eines WhatsApp-Fotos.
 */
class NetMediaEditTest {
    private val jpeg = byteArrayOf(-1, -40, -1, -32, 1, 2, 3, -1, -39)

    private fun offer(mime: String = "image/jpeg", thumbnail: ByteArray? = null, gif: Boolean = false) =
        FileOffer(ByteArray(16) { 1 }, "image.jpg", mime, 1_843_276, 65536, ByteArray(32) { 2 }, ByteArray(0), thumbnail, 4000, 3000, if (mime.startsWith("video/")) 21_300 else 0, gif = gif)

    private fun msg(kind: Int, mediaPath: String? = "/files/media/m-1-aa.jpg") =
        MessageEntity(id = "\$photo", conversationId = "c", senderKey = "x:w:1", outgoing = false, kind = kind, text = "👌👌👌", mediaPath = mediaPath, timestamp = 1, sentAt = 1)

    @Test
    fun editCarriesTheMediaThroughTheCodec() {
        val plain = Payload.Edit("\$photo", "👌👌👌", 5)
        assertArrayEquals("ohne Medium bytegleich wie bisher", Codec.encodePayload(plain), Codec.encodePayload(plain.copy(image = null, imageWidth = 0, imageHeight = 0, file = null, hideEdited = false)))
        assertFalse(plain.hasMedia)
        val hd = Codec.decodePayload(Codec.encodePayload(plain.copy(image = jpeg, imageWidth = 1600, imageHeight = 1200, hideEdited = true))) as Payload.Edit
        assertArrayEquals(jpeg, hd.image)
        assertEquals(1600 to 1200, hd.imageWidth to hd.imageHeight)
        assertTrue(hd.hideEdited && hd.hasMedia)
        val big = Codec.decodePayload(Codec.encodePayload(plain.copy(text = "", file = offer()))) as Payload.Edit
        assertEquals(1_843_276L, big.file!!.size)
        assertFalse(big.hideEdited)
    }

    @Test
    fun hdPhotoReplacesThePhoto() {
        // Klein genug für die Nachricht: das Foto selbst.
        val small = NetMediaEdit.plan(msg(MessageKind.IMAGE), Payload.Edit("\$photo", "", 5, image = jpeg, imageWidth = 1600, imageHeight = 1200, hideEdited = true), thumbnailOk = false)!!
        assertEquals(NetMediaEdit.Plan(MessageKind.IMAGE, NetMediaEdit.Preview.IMAGE, 1600, 1200, 0, gif = false), small)
        // Als Angebot: Das normale Foto bleibt die Vorschau, solange die HD-Fassung lädt (das Vorschaubild des Netzes ist winzig).
        val big = NetMediaEdit.plan(msg(MessageKind.IMAGE), Payload.Edit("\$photo", "", 5, file = offer(thumbnail = jpeg)), thumbnailOk = true)!!
        assertEquals(NetMediaEdit.Plan(MessageKind.FILE, NetMediaEdit.Preview.KEEP, 4000, 3000, 0, gif = false), big)
    }

    @Test
    fun brokenOfferGetsTheNewOne() {
        // Wie im Fehlerbild: Die normale Fassung kam als Angebot, das sich nicht mehr laden lässt – die HD-Fassung ersetzt es.
        val plan = NetMediaEdit.plan(msg(MessageKind.FILE, "/files/media/m-1-aa_thumb.jpg"), Payload.Edit("\$photo", "", 5, file = offer(thumbnail = jpeg)), thumbnailOk = true)!!
        assertEquals(MessageKind.FILE to NetMediaEdit.Preview.THUMBNAIL, plan.kind to plan.preview)
        // Ohne neues Vorschaubild bleibt das alte.
        assertEquals(NetMediaEdit.Preview.KEEP, NetMediaEdit.plan(msg(MessageKind.FILE, "/t.jpg"), Payload.Edit("\$photo", "", 5, file = offer()), thumbnailOk = false)!!.preview)
        assertEquals(NetMediaEdit.Preview.NONE, NetMediaEdit.plan(msg(MessageKind.FILE, null), Payload.Edit("\$photo", "", 5, file = offer("application/pdf")), thumbnailOk = false)!!.preview)
        // HD-Video als GIF (WhatsApp schickt GIFs als MP4).
        val gif = NetMediaEdit.plan(msg(MessageKind.FILE, null), Payload.Edit("\$v", "", 5, file = offer("video/mp4", gif = true)), thumbnailOk = false)!!
        assertTrue(gif.gif)
        assertEquals(21_300, gif.durationMs)
    }

    @Test
    fun placeholderBecomesAPhoto() {
        val plan = NetMediaEdit.plan(msg(MessageKind.TEXT, null), Payload.Edit("\$photo", "Schau mal", 5, image = jpeg, imageWidth = 1280, imageHeight = 960, hideEdited = true), thumbnailOk = false)!!
        assertEquals(MessageKind.IMAGE, plan.kind)
        // Ein Angebot an einen Platzhalter ohne Vorschaubild: kein Foto zum Behalten – keine Vorschau.
        assertEquals(NetMediaEdit.Preview.NONE, NetMediaEdit.plan(msg(MessageKind.TEXT, null), Payload.Edit("\$photo", "", 5, file = offer()), thumbnailOk = false)!!.preview)
    }

    @Test
    fun onlyTextPhotoAndFile() {
        val e = Payload.Edit("\$photo", "", 5, image = jpeg, imageWidth = 1, imageHeight = 1)
        for (kind in listOf(MessageKind.VOICE, MessageKind.LOCATION, MessageKind.POLL, MessageKind.SYSTEM, MessageKind.CALL)) {
            assertNull("Art $kind", NetMediaEdit.plan(msg(kind), e, thumbnailOk = false))
        }
        assertNull("Sticker", NetMediaEdit.plan(msg(MessageKind.IMAGE).copy(sticker = "{}"), e, thumbnailOk = false))
        assertNull("Einmal-Ansicht", NetMediaEdit.plan(msg(MessageKind.IMAGE).copy(viewOnce = true), e, thumbnailOk = false))
        assertNull("Videonotiz", NetMediaEdit.plan(msg(MessageKind.FILE).copy(videoNote = true), e, thumbnailOk = false))
        assertNull("gelöscht", NetMediaEdit.plan(msg(MessageKind.IMAGE).copy(deleted = true), e, thumbnailOk = false))
        assertNull("ohne Medium", NetMediaEdit.plan(msg(MessageKind.IMAGE), Payload.Edit("\$photo", "neu", 5, hideEdited = true), thumbnailOk = false))
        assertNull("leeres Foto", NetMediaEdit.plan(msg(MessageKind.IMAGE), Payload.Edit("\$photo", "", 5, image = ByteArray(0)), thumbnailOk = false))
    }
}
