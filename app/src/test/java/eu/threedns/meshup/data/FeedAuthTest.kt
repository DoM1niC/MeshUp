package eu.threedns.meshup.data

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.FeedRef
import eu.threedns.meshup.mesh.protocol.FeedSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Signaturen an Feed-Beiträgen (data.FeedAuth): Wer teilt oder weiterreicht, kann nichts fälschen. */
class FeedAuthTest {
    private val anna = KeyPair.generate()
    private val ben = KeyPair.generate()
    private val annaKey = anna.publicKey.toHex()

    private fun message(text: String? = "Hallo", images: List<ByteArray> = listOf(byteArrayOf(1, 2, 3)), author: String = annaKey, reply: FeedRef? = null) =
        FeedAuth.message(author, "p1", 1_800_000_000_000, text, images, null, reply, null)

    @Test
    fun theAuthorsSignatureHolds() {
        val auth = FeedAuth.sign(annaKey, message(), anna, null)
        assertTrue(FeedAuth.verify(annaKey, auth, message()))
        // Durch die Datenbank und zurück.
        assertTrue(FeedAuth.verify(annaKey, FeedAuth.decode(FeedAuth.encode(auth)), message()))
    }

    @Test
    fun anyChangeBreaksIt() {
        val auth = FeedAuth.sign(annaKey, message(), anna, null)
        assertFalse(FeedAuth.verify(annaKey, auth, message(text = "Hallo!")))
        assertFalse(FeedAuth.verify(annaKey, auth, message(images = listOf(byteArrayOf(1, 2, 4)))))
        assertFalse(FeedAuth.verify(annaKey, auth, message(images = emptyList())))
        assertFalse(FeedAuth.verify(annaKey, auth, message(reply = FeedRef(annaKey, "x"))))
        assertFalse(FeedAuth.verify(annaKey, auth, FeedAuth.message(annaKey, "p2", 1_800_000_000_000, "Hallo", listOf(byteArrayOf(1, 2, 3)), null, null, null)))
        assertFalse(FeedAuth.verify(annaKey, auth, FeedAuth.message(annaKey, "p1", 1_800_000_000_001, "Hallo", listOf(byteArrayOf(1, 2, 3)), null, null, null)))
    }

    @Test
    fun nobodySignsForSomeoneElse() {
        val benKey = ben.publicKey.toHex()
        // Ben signiert Annas Beitrag selbst: gilt weder als Annas noch – ohne Geräteliste – als die eines ihrer Geräte.
        val forged = FeedSignature(eu.threedns.meshup.crypto.XEdDSA.sign(ben.privateKey, message()))
        assertFalse(FeedAuth.verify(annaKey, forged, message()))
        assertFalse(FeedAuth.verify(annaKey, forged.copy(signer = ben.publicKey), message()))
        assertNull(FeedAuth.sign(annaKey, message(), ben, null))
        // Seine eigene Signatur gilt für sein Konto, nicht für ihres.
        val own = FeedAuth.sign(benKey, message(author = benKey), ben, null)
        assertTrue(FeedAuth.verify(benKey, own, message(author = benKey)))
        assertFalse(FeedAuth.verify(annaKey, own, message(author = benKey)))
    }

    @Test
    fun missingOrBrokenSignaturesFail() {
        assertFalse(FeedAuth.verify(annaKey, null, message()))
        assertFalse(FeedAuth.verify(annaKey, FeedSignature(ByteArray(10)), message()))
        assertFalse(FeedAuth.verify("kein-schluessel", FeedAuth.sign(annaKey, message(), anna, null), message()))
        assertNull(FeedAuth.decode(byteArrayOf(1, 2, 3)))
        assertEquals(null, FeedAuth.encode(null))
    }
}
