package eu.threedns.meshup.files

import eu.threedns.meshup.mesh.protocol.FileOffer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GifMediaTest {
    private fun offer(mime: String = "video/mp4", gif: Boolean = true, videoNote: Boolean = false) = FileOffer(
        fileId = ByteArray(16), name = "gif.mp4", mime = mime, size = 1000, chunkSize = 65536, key = ByteArray(32), hashes = ByteArray(32),
        gif = gif, videoNote = videoNote,
    )

    @Test
    fun gifFilesByMime() {
        assertTrue(GifMedia.isGifFile("image/gif"))
        assertTrue(GifMedia.isGifFile("IMAGE/GIF; charset=binary"))
        assertFalse(GifMedia.isGifFile("image/png"))
        assertFalse(GifMedia.isGifFile(null))
    }

    @Test
    fun gifFilesByFirstBytes() {
        assertTrue(GifMedia.looksLikeGif("GIF89a".toByteArray()))
        assertTrue(GifMedia.looksLikeGif("GIF87a…".toByteArray()))
        assertFalse(GifMedia.looksLikeGif("GIF8".toByteArray()))
        assertFalse(GifMedia.looksLikeGif(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0, 0, 0)))
    }

    @Test
    fun gifVideosOnlyWithFlagAndAsVideo() {
        assertTrue(GifMedia.acceptsVideo(offer()))
        assertFalse("ohne Kennzeichen ein normales Video", GifMedia.acceptsVideo(offer(gif = false)))
        assertFalse("kein Video", GifMedia.acceptsVideo(offer(mime = "image/jpeg")))
        assertFalse("Videonotiz geht vor", GifMedia.acceptsVideo(offer(videoNote = true)))
        assertFalse(GifMedia.acceptsVideo(offer(), voiceFile = true))
        assertFalse(GifMedia.acceptsVideo(offer(), viewOnce = true))
        assertFalse(GifMedia.acceptsVideo(null))
    }

    @Test
    fun animatedWebpAndGifLookAnimated() {
        fun webp(flags: Int) = "RIFF".toByteArray() + ByteArray(4) + "WEBPVP8X".toByteArray() + ByteArray(4) + byteArrayOf(flags.toByte()) + ByteArray(11)
        assertTrue("animiertes WebP (VP8X, Animations-Bit)", GifMedia.looksAnimated(webp(0x02)))
        assertFalse("WebP ohne Animation", GifMedia.looksAnimated(webp(0x00)))
        assertTrue(GifMedia.looksAnimated("GIF89a".toByteArray() + ByteArray(20)))
        assertFalse("JPEG", GifMedia.looksAnimated(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte()) + ByteArray(30)))
    }
}
