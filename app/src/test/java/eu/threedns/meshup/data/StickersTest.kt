package eu.threedns.meshup.data

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.StickerInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regeln für Sticker ([Stickers]): Annahme beim Empfang, Kennung, Zeilen für Chatliste und Suche, Protokoll. */
class StickersTest {
    /** Kopf eines statischen WebP (VP8X ohne Animations-Bit) mit etwas Inhalt. */
    private val staticWebp = webp(animated = false)
    private val animatedWebp = webp(animated = true)

    private fun webp(animated: Boolean): ByteArray {
        val b = ByteArray(200)
        "RIFF".toByteArray().copyInto(b, 0)
        "WEBPVP8X".toByteArray().copyInto(b, 8)
        b[20] = if (animated) 0x12 else 0x10
        for (i in 30 until b.size) b[i] = (i * 7).toByte()
        return b
    }

    private fun offer(mime: String, size: Long) = FileOffer(ByteArray(16), "sticker", mime, size, 256 * 1024, ByteArray(32), ByteArray(32))

    @Test
    fun acceptsAStickerInTheEnvelopeAndRecomputesItsId() {
        val info = Stickers.accept(StickerInfo(id = "f".repeat(64), emoji = " 😀 ", packName = "  Katzen "), staticWebp, null)
        assertNotNull(info)
        assertEquals(Stickers.idOf(staticWebp), info!!.id)
        assertEquals("😀", info.emoji)
        assertEquals("Katzen", info.packName)
        assertFalse(info.animated)
        assertFalse(info.lottie)
    }

    @Test
    fun animationComesFromTheBytesNotTheSender() {
        assertTrue(Stickers.accept(StickerInfo(animated = false), animatedWebp, null)!!.animated)
        assertFalse(Stickers.accept(StickerInfo(animated = true), staticWebp, null)!!.animated)
    }

    @Test
    fun withoutMediaOrWithForeignBytesItIsNoSticker() {
        assertNull(Stickers.accept(StickerInfo(), null, null))
        assertNull(Stickers.accept(null, staticWebp, null))
        assertNull(Stickers.accept(StickerInfo(), "kein Bild".toByteArray(), null))
        assertNull(Stickers.accept(StickerInfo(), ByteArray(Stickers.MAX_RECEIVED_IMAGE_BYTES + 1).also { staticWebp.copyInto(it) }, null))
    }

    @Test
    fun offersKeepTheIdOpenAndLottieIsRecognized() {
        val webpOffer = Stickers.accept(StickerInfo(id = "a".repeat(64)), null, offer("image/webp", 300_000))!!
        assertNull(webpOffer.id)
        val lottie = Stickers.accept(StickerInfo(emoji = "🐘"), null, offer(Stickers.MIME_LOTTIE, 80_000))!!
        assertTrue(lottie.lottie)
        assertTrue(lottie.animated)
        // Zu groß bzw. kein Bild: bleibt eine Datei.
        assertNull(Stickers.accept(StickerInfo(), null, offer(Stickers.MIME_LOTTIE, Stickers.MAX_LOTTIE_BYTES + 1L)))
        assertNull(Stickers.accept(StickerInfo(), null, offer("application/pdf", 1000)))
    }

    @Test
    fun cleanClipsTextsAndDropsBadIds() {
        val long = "x".repeat(500)
        val c = Stickers.clean(StickerInfo(id = "nicht-hex", emoji = "😀".repeat(40), packName = long, label = long))
        assertNull(c.id)
        assertTrue(c.emoji!!.length <= Stickers.MAX_EMOJI)
        assertEquals(Stickers.MAX_NAME, c.packName!!.length)
        assertEquals(Stickers.MAX_NAME, c.label!!.length)
    }

    @Test
    fun columnRoundTrip() {
        val info = StickerInfo(id = "b".repeat(64), emoji = "🎉", animated = true, packId = "p", packName = "Feiern", publisher = "Erika", label = "Konfetti")
        assertEquals(info, Stickers.decode(Stickers.encode(info)))
        assertNull(Stickers.decode("kaputt"))
        assertNull(Stickers.decode(null))
    }

    @Test
    fun labelsForListsAndNotifications() {
        assertEquals("Sticker", Stickers.label(null, "Sticker"))
        assertEquals("😀 Sticker", Stickers.label(StickerInfo(emoji = "😀😂"), "Sticker"))
        // Emojis mit Verbindern und Hautfarbe bleiben ganz.
        assertEquals("👩‍👩‍👧 Sticker", Stickers.label(StickerInfo(emoji = "👩‍👩‍👧"), "Sticker"))
        assertEquals("👍🏽", Stickers.firstEmoji("👍🏽👍"))
    }

    @Test
    fun emojiSearch() {
        assertEquals(listOf("😀", "❤️"), Stickers.emojis("😀 ❤️ 😀"))
        assertTrue(Stickers.matches("❤️😀", "❤"))
        assertTrue(Stickers.matches("😀", ""))
        assertFalse(Stickers.matches(null, "😀"))
        assertFalse(Stickers.matches("😂", "😀"))
    }

    @Test
    fun lottieIsRecognizedRoughly() {
        assertTrue(Stickers.looksLikeLottie("""{"v":"5.7.4","fr":60,"layers":[]}""".toByteArray()))
        assertFalse(Stickers.looksLikeLottie(staticWebp))
    }

    @Test
    fun withoutStickerTheMessageBytesStayTheSame() {
        val m = Payload.Message("m-1", 5, image = staticWebp, imageWidth = 512, imageHeight = 512)
        assertEquals(Codec.encodePayload(m).toList(), Codec.encodePayload(m.copy(sticker = null)).toList())
    }

    @Test
    fun stickerSurvivesTheProtocol() {
        val info = StickerInfo(id = Stickers.idOf(staticWebp), emoji = "😀", packId = "p-1", packName = "Meine", publisher = "Erika", label = "Lachen")
        val m = Payload.Message("m-2", 6, image = staticWebp, imageWidth = 512, imageHeight = 512, sticker = info)
        val decoded = Codec.decodePayload(Codec.encodePayload(m)) as Payload.Message
        assertEquals(info, decoded.sticker)
        // Ältere Versionen sehen das Foto (dasselbe Bild im gewohnten Feld).
        assertTrue(decoded.image!!.contentEquals(staticWebp))
        assertNull(decoded.text)
    }
}
