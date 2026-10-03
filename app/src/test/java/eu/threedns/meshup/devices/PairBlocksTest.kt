package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.Crypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Prüfsummen je Block und Angebot (Phase 5a): Blockgröße, wie viel von einem Teilstand taugt, Prüfung der Angaben aus
 * OFFER, Größe der Nachrichten und Angebote eines Hauptgeräts mit Phase 2 (ohne Fortsetzen).
 */
class PairBlocksTest {
    private fun reader(bytes: ByteArray): (Long, ByteArray, Int) -> Int = { offset, buffer, count ->
        val n = minOf(count.toLong(), bytes.size - offset).toInt()
        if (n <= 0) -1 else n.also { System.arraycopy(bytes, offset.toInt(), buffer, 0, it) }
    }

    @Test
    fun blocksAreAtLeastOneMebibyteAndAtMost512() {
        assertEquals(PairProtocol.MIN_BLOCK, PairProtocol.blockSize(10_000))
        assertEquals(PairProtocol.MIN_BLOCK, PairProtocol.blockSize(512L * PairProtocol.MIN_BLOCK))
        val big = PairProtocol.MAX_SIZE
        val size = PairProtocol.blockSize(big)
        assertEquals(0, size % PairProtocol.DATA_CHUNK)
        assertTrue(PairBlocks.blockCount(big, size) <= PairProtocol.MAX_BLOCKS)
        assertTrue(PairBlocks.blockCount(513L * PairProtocol.MIN_BLOCK, PairProtocol.blockSize(513L * PairProtocol.MIN_BLOCK)) <= PairProtocol.MAX_BLOCKS)
    }

    @Test
    fun onlyCompleteMatchingBlocksCount() {
        val block = PairProtocol.MIN_BLOCK
        val data = Crypto.randomBytes(2 * block + 1234)
        val blocks = PairBlocks.of(data.size.toLong(), read = reader(data))
        assertEquals(3, blocks.count)
        assertEquals(data.size.toLong(), blocks.verifiedPrefix(data.size.toLong(), reader(data)))
        // Abgeschnitten mitten im zweiten Block: nur der erste taugt.
        val cut = data.copyOf(block + block / 2)
        assertEquals(block.toLong(), blocks.verifiedPrefix(cut.size.toLong(), reader(cut)))
        // Ein falsches Byte im zweiten Block: ab dessen Anfang neu.
        val broken = data.copyOf().also { it[block + 77] = (it[block + 77] + 1).toByte() }
        assertEquals(block.toLong(), blocks.verifiedPrefix(broken.size.toLong(), reader(broken)))
        // Nichts da, oder schon der erste falsch: von vorn.
        assertEquals(0L, blocks.verifiedPrefix(0, reader(ByteArray(0))))
        val first = data.copyOf().also { it[3] = (it[3] + 1).toByte() }
        assertEquals(0L, blocks.verifiedPrefix(first.size.toLong(), reader(first)))
        // Ohne den kurzen letzten Block ist es noch nicht fertig.
        val almost = data.copyOf(2 * block + 1000)
        assertEquals(2L * block, blocks.verifiedPrefix(almost.size.toLong(), reader(almost)))
    }

    @Test
    fun offerDetailsMustFitTogether() {
        val size = 3L * PairProtocol.MIN_BLOCK
        val hashes = ByteArray(3 * PairBlocks.HASH)
        assertNotNull(PairBlocks.parse(size, PairProtocol.MIN_BLOCK, hashes))
        assertNull(PairBlocks.parse(size, PairProtocol.MIN_BLOCK, hashes.copyOf(2 * PairBlocks.HASH)))
        assertNull(PairBlocks.parse(size, 1024, ByteArray(3 * 1024 * PairBlocks.HASH)))
        assertNull(PairBlocks.parse(size, PairProtocol.MIN_BLOCK, null))
        assertNull(PairBlocks.parse(0, PairProtocol.MIN_BLOCK, ByteArray(0)))
        // Mehr als 512 Blöcke: zu groß für OFFER.
        val many = 600L * PairProtocol.DATA_CHUNK
        assertNull(PairBlocks.parse(many, PairProtocol.DATA_CHUNK, ByteArray(600 * PairBlocks.HASH)))
    }

    @Test
    fun anOfferWithAllHashesFitsInOneMessage() {
        val m = PairMessage(
            PairProtocol.Type.OFFER,
            size = PairProtocol.MAX_SIZE,
            sid = Crypto.randomBytes(PairProtocol.SNAPSHOT_SIZE),
            at = System.currentTimeMillis(),
            block = PairProtocol.blockSize(PairProtocol.MAX_SIZE),
            hashes = Crypto.randomBytes(PairProtocol.MAX_BLOCKS * PairBlocks.HASH),
            media = PairContent.FULL.wire,
        )
        val decoded = PairProtocol.decode(PairProtocol.encode(m))
        assertNotNull(decoded)
        val offer = PairOffer.of(decoded!!)!!
        assertTrue(offer.resumable)
        assertEquals(PairContent.FULL, offer.content)
        assertEquals(PairProtocol.MAX_BLOCKS, offer.blocks!!.count)
    }

    @Test
    fun anOfferFromPhaseTwoWorksWithoutResuming() {
        // Hauptgerät mit Phase 2: nur die Größe – kein Schnappschuss, keine Prüfsummen, nur Vorschaubilder.
        val old = PairProtocol.decode(PairProtocol.encode(PairMessage(PairProtocol.Type.OFFER, size = 14_000)))!!
        val offer = PairOffer.of(old)!!
        assertFalse(offer.resumable)
        assertNull(offer.blocks)
        assertNull(offer.snapshot)
        assertEquals(PairContent.PREVIEWS, offer.content)
        // Falsche Prüfsummen lehnt das neue Gerät ab, statt ungeprüft zu empfangen.
        assertNull(PairOffer.of(PairMessage(PairProtocol.Type.OFFER, size = 14_000, block = PairProtocol.MIN_BLOCK, hashes = ByteArray(5))))
        assertNull(PairOffer.of(PairMessage(PairProtocol.Type.OFFER, size = 0)))
    }

    @Test
    fun onlyInterruptionsAreResumable() {
        for (r in listOf(PairProtocol.Reason.DISCONNECTED, PairProtocol.Reason.TIMEOUT, PairProtocol.Reason.RELAY_ONLY, PairProtocol.Reason.PAUSED)) {
            assertTrue("$r", PairProtocol.Reason.resumable(r))
        }
        for (r in listOf(PairProtocol.Reason.CANCELLED, PairProtocol.Reason.DECLINED, PairProtocol.Reason.FAILED, PairProtocol.Reason.REVOKED, PairProtocol.Reason.NO_SPACE)) {
            assertFalse("$r", PairProtocol.Reason.resumable(r))
        }
    }
}
