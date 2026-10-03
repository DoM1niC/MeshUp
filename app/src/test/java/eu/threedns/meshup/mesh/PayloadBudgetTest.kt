package eu.threedns.meshup.mesh

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.MediaFiles
import eu.threedns.meshup.mesh.protocol.AlbumInfo
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.EnvelopeCrypto
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.PayloadBudget
import eu.threedns.meshup.mesh.protocol.ProtocolException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Fotos müssen samt Kodierung in einen Umschlag passen – sonst hieß es beim Album „Nachricht zu groß“. */
class PayloadBudgetTest {
    private val alice = KeyPair.generate()
    private val bob = KeyPair.generate()

    /** Komprimierte Bilddaten sind praktisch zufällig verteilt. */
    private fun jpegLike(size: Int) = Random(size).nextBytes(size)

    private fun photo(bytes: ByteArray, text: String? = null) = Payload.Message(
        id = "3f1c2a9e-0000-4000-8000-000000000001",
        sentAt = 1_790_000_000_000,
        groupId = "3f1c2a9e-0000-4000-8000-0000000000ff",
        text = text,
        image = bytes,
        imageWidth = 2560,
        imageHeight = 1920,
        replyTo = "3f1c2a9e-0000-4000-8000-000000000002",
        expiresInMs = 7 * 24 * 3600_000L,
        album = AlbumInfo("3f1c2a9e-0000-4000-8000-0000000000aa", 99),
    )

    private fun seal(payload: Payload) = EnvelopeCrypto.seal(alice, bob.publicKey, Codec.encodePayload(payload), 0, 1000)

    @Test
    fun sealedSizeMatchesRealEnvelopes() {
        for (n in listOf(0, 1, 123, 124, 125, 251, 252, 5_000, 300_000)) {
            assertEquals("Inhalt $n Byte", EnvelopeCrypto.seal(alice, bob.publicKey, ByteArray(n), 0, 1000).envelope.size, EnvelopeCrypto.sealedSize(n))
        }
    }

    @Test
    fun imageBytesCostAlmostTwiceTheirSize() {
        // Darum scheiterten Fotos in „Hoch“ (früher bis 700 KB): kodiert ~1,27 MB statt höchstens 768 KB.
        val raw = 700 * 1024
        val encoded = Codec.encodePayload(photo(jpegLike(raw))).size
        assertTrue("kodiert $encoded Byte", encoded > raw * 1.75)
        assertFalse(PayloadBudget.fits(photo(jpegLike(raw))))
        assertTrue(runCatching { seal(photo(jpegLike(raw))) }.exceptionOrNull() is ProtocolException)
    }

    @Test
    fun whatFitsCanAlwaysBeSealed() {
        // Größtes Bild, das noch passt: Es lässt sich versiegeln, eins mit 2 KB mehr passt nicht mehr.
        var lo = 0
        var hi = 768 * 1024
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (PayloadBudget.fits(photo(jpegLike(mid)))) lo = mid else hi = mid - 1
        }
        seal(photo(jpegLike(lo)))
        assertFalse(PayloadBudget.fits(photo(jpegLike(lo + 2048))))
        // Gut 420 KB Bilddaten passen in einen Umschlag mit 768 KB.
        assertTrue("größtes Bild $lo Byte", lo in 400 * 1024..440 * 1024)
    }

    @Test
    fun qualityLimitsFitEvenWithTheLongestCaption() {
        // Längste Bildunterschrift aus dreibytigen Zeichen (24 KB): Niedrig, Mittel und Hoch passen trotzdem.
        val caption = "語".repeat(ChatRepository.MAX_TEXT)
        for (limit in listOf(MediaFiles.MAX_IMAGE_LOW_BYTES, MediaFiles.MAX_IMAGE_BYTES, MediaFiles.MAX_IMAGE_HIGH_BYTES)) {
            assertTrue("$limit Byte", PayloadBudget.fits(photo(jpegLike(limit), caption)))
        }
        // Die frühere Grenze für „Hoch“ passte nie; dann verkleinert encodeForMessage weiter.
        assertFalse(PayloadBudget.fits(photo(jpegLike(700 * 1024))))
    }

    @Test
    fun imageStepsShrinkUntilTheSmallestSide() {
        for ((side, start) in listOf(2560 to 90, 1600 to 82, 1280 to 72)) {
            val steps = MediaFiles.imageSteps(side, start).toList()
            assertEquals(side to start, steps.first())
            // Erst die Qualität, dann die Größe – nie größer, Qualität nie unter 50, am Ende die kleinste Seite.
            steps.zipWithNext().forEach { (a, b) -> assertTrue("$a → $b", b.first < a.first || (b.first == a.first && b.second < a.second)) }
            assertTrue(steps.all { it.second in 50..start })
            assertEquals(MediaFiles.MIN_IMAGE_SIDE, steps.last().first)
            assertTrue("${steps.size} Stufen", steps.size < 60)
        }
        // Wie bisher: „Hoch“ senkt zuerst die Qualität bis 58, dann 2048 px mit 80.
        assertEquals(listOf(2560 to 90, 2560 to 82, 2560 to 74, 2560 to 66, 2560 to 58, 2048 to 80), MediaFiles.imageSteps(2560, 90).take(6).toList())
    }
}
