package eu.threedns.meshup.mesh

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.EnvelopeCrypto
import eu.threedns.meshup.mesh.protocol.Envelope
import eu.threedns.meshup.mesh.protocol.MailboxHint
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sammel-Ablage: Inhalt einmal verschlüsselt (Schlüssel je Nachricht), je Gerät ein kleiner Umschlag mit Schlüssel und Verweis. */
class SharedContentTest {
    private val text = Payload.Message(id = "m-1", text = "Ankündigung", sentAt = 1L, groupId = "g-1")

    @Test
    fun blobIdVectorSharedWithNode() {
        // Gleicher Vektor in meshup_node/internal/mailbox: der Node rechnet die Blob-ID genauso.
        val blob = SharedContent.seal("MeshUp-shared-vector".toByteArray(), ByteArray(32) { 1 })
        assertEquals("4c423eb9bb223bb16c9a1be8ca892d378aff007d7dc5e2d071beeabf1cf025177d8910bb", blob.data.toHex())
        assertEquals("136331057c609e3ef21db49e4a1d706e", blob.id.toHex())
    }

    @Test
    fun roundTripThroughPointer() {
        val inner = Codec.encodePayload(text)
        val blob = SharedContent.seal(inner)
        val replaces = Crypto.randomBytes(16)
        val ack = Crypto.randomBytes(32)
        val pointer = Codec.decodePayload(Codec.encodePayload(SharedContent.pointer(blob, replaces, ack))) as Payload.Shared
        assertArrayEquals(replaces, pointer.replaces)
        assertArrayEquals(ack, pointer.ack)
        val opened = SharedContent.open(pointer, blob.data)
        assertNotNull(opened)
        assertEquals(text, SharedContent.innerOf(opened!!))
    }

    @Test
    fun rejectsTamperedWrongKeyAndWrongSize() {
        val blob = SharedContent.seal(Codec.encodePayload(text))
        val pointer = SharedContent.pointer(blob, ByteArray(16), ByteArray(32))
        // Ein Byte geändert: ID passt nicht mehr (der Node kann den Blob nicht tauschen).
        val tampered = blob.data.copyOf().also { it[3] = (it[3].toInt() xor 1).toByte() }
        assertNull(SharedContent.open(pointer, tampered))
        // Ein anderer Blob mit passender ID, aber falschem Schlüssel: Authentifizierung scheitert.
        assertNull(SharedContent.open(pointer.copy(key = Crypto.randomBytes(32)), blob.data))
        assertNull(SharedContent.open(pointer.copy(size = blob.data.size + 1), blob.data))
        assertNull(SharedContent.open(pointer.copy(blob = ByteArray(16)), blob.data))
    }

    @Test
    fun neverNested() {
        val nested = SharedContent.pointer(SharedContent.seal(ByteArray(10)), ByteArray(16), ByteArray(32))
        assertNull(SharedContent.innerOf(Codec.encodePayload(nested)))
        assertNull(SharedContent.innerOf(Codec.encodePayload(Payload.MultiDevice(1, Codec.encodePayload(text)))))
        assertNull(SharedContent.innerOf(Codec.encodePayload(Payload.Own(chat = null, inner = Codec.encodePayload(text)))))
        assertNull(SharedContent.innerOf(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun smallEnvelopeStaysSmallEvenForAPhoto() {
        // Foto an 255: bisher je Gerät ein Umschlag mit dem ganzen Foto, jetzt je Gerät nur der Verweis.
        val photo = Payload.Message(id = "m-2", text = "", sentAt = 1L, groupId = "g-1", image = ByteArray(250 * 1024) { it.toByte() })
        val inner = Codec.encodePayload(photo)
        val blob = SharedContent.seal(inner)
        val pointer = Codec.encodePayload(SharedContent.pointer(blob, Crypto.randomBytes(16), Crypto.randomBytes(32)))
        val small = EnvelopeCrypto.sealedSize(pointer.size)
        val full = EnvelopeCrypto.sealedSize(inner.size)
        assertTrue("kleiner Umschlag $small B", small <= 512)
        assertTrue(blob.data.size < full)
        val before = 255L * full
        val after = blob.data.size + 255L * small
        // Upload: ~114 MB (CBOR zählt Bytes doppelt) → ~0,6 MB.
        assertTrue("vorher $before, nachher $after", after * 100 < before)
        // Der kleine Umschlag ist ein gewöhnlicher (Noise_X an das Gerät, Kopf Version 1 – ältere Weiterleitende und Nodes nehmen ihn).
        val device = KeyPair.generate()
        val env = EnvelopeCrypto.seal(KeyPair.generate(), device.publicKey, pointer, 1_000L, 3_600_000L).envelope
        assertTrue(EnvelopeCrypto.hasValidId(Envelope.decode(env.encode())))
        assertEquals(pointer.toHex(), EnvelopeCrypto.open(device, env).payload.toHex())
    }

    @Test
    fun hintsCarryTheSharedFlagOnlyFromNewVersions() {
        val hint = MailboxKeys.hint(ByteArray(32) { 1 }, "node.example:47480", ByteArray(32) { 2 }, ByteArray(32) { 3 })
        assertTrue(hint.shared)
        assertTrue(MailboxRules.cleanHints(listOf(hint)).single().shared)
        // Ältere Versionen nennen das Feld nicht: Default false, auch nach Speichern und Laden.
        val old = Codec.cbor.decodeFromByteArray(MailboxHint.serializer(), Codec.cbor.encodeToByteArray(MailboxHint.serializer(), hint.copy(shared = false)))
        assertFalse(old.shared)
        val stored = MailboxRules.decodeHints("""[{"node":"a:1","id":"${"11".repeat(16)}","label":"${"22".repeat(16)}","token":"${"33".repeat(16)}"}]""")
        assertFalse(stored.single().shared)
        assertTrue(MailboxRules.decodeHints(MailboxRules.encodeHints(MailboxRules.cleanHints(listOf(hint)))).single().shared)
        // Gleiches Label und Token wie bisher – nur das Feld kommt dazu.
        assertEquals("16d26e9bd3dd745f8fbd31bba8d67ce3", hint.label.toHex())
        assertArrayEquals("3a04e2cd2928c53eac8c84473e62ceef".hexToBytes(), hint.token)
    }

    @Test
    fun aTombstoneCountsOnlyWithTheSameAck() {
        val ack = ByteArray(32) { 1 }
        assertTrue(SharedContent.sameEnvelope(ack, ack.copyOf()))
        assertTrue("abgewiesen, ohne Quittung", SharedContent.sameEnvelope(null, ack))
        assertFalse("zu einer fremden Umschlag-ID erfunden", SharedContent.sameEnvelope(ByteArray(32) { 2 }, ack))
    }
}
