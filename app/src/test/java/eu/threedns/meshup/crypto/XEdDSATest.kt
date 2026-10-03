package eu.threedns.meshup.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** XEdDSA: Signatur mit dem X25519-Identitätsschlüssel, geprüft wie Ed25519 (BouncyCastle). */
class XEdDSATest {

    @Test
    fun signaturesVerifyWithTheX25519PublicKey() {
        val random = Random(7)
        repeat(40) { i ->
            val keys = KeyPair.generate()
            val message = random.nextBytes(i * 13)
            val signature = XEdDSA.sign(keys.privateKey, message)
            assertEquals(XEdDSA.SIGNATURE_SIZE, signature.size)
            assertTrue("Schlüssel $i", XEdDSA.verify(keys.publicKey, message, signature))
        }
    }

    @Test
    fun unclampedPrivateKeysSignLikeX25519() {
        // KeyPair.fromPrivate nimmt beliebige 32 Byte; X25519 klemmt intern – XEdDSA muss dasselbe tun.
        repeat(10) {
            val raw = Crypto.randomBytes(32).also { it[0] = (it[0].toInt() or 7).toByte(); it[31] = (it[31].toInt() or 0x80).toByte() }
            val keys = KeyPair.fromPrivate(raw)
            val signature = XEdDSA.sign(keys.privateKey, byteArrayOf(1, 2, 3))
            assertTrue(XEdDSA.verify(keys.publicKey, byteArrayOf(1, 2, 3), signature))
        }
    }

    @Test
    fun tamperingIsDetected() {
        val keys = KeyPair.generate()
        val other = KeyPair.generate()
        val message = "Notruf 47.37, 8.54".toByteArray()
        val signature = XEdDSA.sign(keys.privateKey, message)
        assertFalse(XEdDSA.verify(other.publicKey, message, signature))
        assertFalse(XEdDSA.verify(keys.publicKey, "Notruf 47.38, 8.54".toByteArray(), signature))
        for (i in signature.indices step 7) {
            val broken = signature.copyOf().also { it[i] = (it[i].toInt() xor 0x10).toByte() }
            assertFalse("Byte $i", XEdDSA.verify(keys.publicKey, message, broken))
        }
        assertFalse(XEdDSA.verify(keys.publicKey, message, signature.copyOf(63)))
    }

    @Test
    fun sameRandomGivesSameSignature() {
        val keys = KeyPair.generate()
        val z = Crypto.randomBytes(64)
        val a = XEdDSA.sign(keys.privateKey, byteArrayOf(9), z)
        val b = XEdDSA.sign(keys.privateKey, byteArrayOf(9), z)
        assertArrayEquals(a, b)
        // Frischer Zufall: andere Signatur, beide gültig.
        val c = XEdDSA.sign(keys.privateKey, byteArrayOf(9))
        assertFalse(a.contentEquals(c))
        assertTrue(XEdDSA.verify(keys.publicKey, byteArrayOf(9), c))
    }

    @Test
    fun nonCanonicalPublicKeysAreRejected() {
        // u = p (2^255 − 19) ist nicht kanonisch; u = −1 hat keinen Edwards-Punkt.
        val p = ByteArray(32) { 0xFF.toByte() }.also { it[0] = 0xED.toByte(); it[31] = 0x7F }
        assertNull(XEdDSA.edwardsKey(p))
        val minusOne = ByteArray(32) { 0xFF.toByte() }.also { it[0] = 0xEC.toByte(); it[31] = 0x7F }
        assertNull(XEdDSA.edwardsKey(minusOne))
        assertFalse(XEdDSA.verify(p, byteArrayOf(1), ByteArray(64)))
    }
}
