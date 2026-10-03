package eu.threedns.meshup.crypto

import org.bouncycastle.math.ec.rfc8032.Ed25519
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import kotlin.random.Random

/**
 * XEdDSA: Signatur mit dem X25519-Identitätsschlüssel, geprüft wie Ed25519 (BouncyCastle).
 *
 * Signieren ist eigener Code (Risiko R1 im Mehrgeräte-Design: ein Fehler machte Gerätelisten fälschbar).
 * Deshalb doppelt abgesichert: gegen RFC 8032 (Testvektor 1) und gegen BouncyCastles unabhängige
 * Ed25519-Implementierung – deren Schlüssel, Signaturen und Prüfung –, dazu feste Vektoren, die jede
 * Änderung an der Arithmetik sofort zeigen, und die Kanten (Schlüssel kleiner Ordnung, nicht kanonische
 * Skalare, Vorzeichenbit in der Signatur).
 */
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
    fun everySingleBitFlipIsDetected() {
        val keys = x25519FromSeed(RFC_SEED)
        val message = "MeshUp-devices/1".toByteArray()
        val signature = XEdDSA.sign(keys.privateKey, message, ByteArray(64) { it.toByte() })
        for (bit in 0 until 512) {
            val broken = signature.copyOf().also { it[bit / 8] = (it[bit / 8].toInt() xor (1 shl (bit % 8))).toByte() }
            assertFalse("Bit $bit", XEdDSA.verify(keys.publicKey, message, broken))
        }
        for (bit in 0 until message.size * 8) {
            val broken = message.copyOf().also { it[bit / 8] = (it[bit / 8].toInt() xor (1 shl (bit % 8))).toByte() }
            assertFalse("Nachricht Bit $bit", XEdDSA.verify(keys.publicKey, broken, signature))
        }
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

    // ---------------------------------------------------------------- RFC 8032 und BouncyCastle

    @Test
    fun edwardsKeyMatchesRfc8032() {
        // Zwei unabhängige Wege zum selben Punkt: BouncyCastle rechnet aus dem Seed den Ed25519-Schlüssel
        // (Edwards-Form), X25519 aus der ersten Hälfte von SHA-512(Seed) den Montgomery-Punkt.
        val generated = ByteArray(32).also { Ed25519.generatePublicKey(RFC_SEED, 0, it, 0) }
        assertArrayEquals(RFC_PUBLIC, generated)
        // Vorzeichenbit des RFC-Schlüssels ist 0, also genau unser Edwards-Schlüssel.
        assertArrayEquals(RFC_PUBLIC, XEdDSA.edwardsKey(x25519FromSeed(RFC_SEED).publicKey))
    }

    @Test
    fun crossCheckAgainstBouncyCastleEd25519() {
        var negative = 0
        repeat(64) { i ->
            val seed = Random(100 + i).nextBytes(32)
            val ed = ByteArray(32).also { Ed25519.generatePublicKey(seed, 0, it, 0) }
            val signBit = ed[31].toInt() and 0x80 != 0
            if (signBit) negative++
            val positive = ed.copyOf().also { it[31] = (it[31].toInt() and 0x7f).toByte() }
            val keys = x25519FromSeed(seed)
            // Umrechnung Montgomery → Edwards stimmt mit BouncyCastles Skalarmultiplikation überein.
            assertArrayEquals("Schlüssel $i", positive, XEdDSA.edwardsKey(keys.publicKey))

            // Unsere Signatur besteht BouncyCastles Prüfung (mit Vorzeichenbit 1 rechnet XEdDSA mit −a).
            val message = Random(i).nextBytes(i * 7)
            val signature = XEdDSA.sign(keys.privateKey, message, Random(200 + i).nextBytes(64))
            assertTrue("Signatur $i", Ed25519.verify(signature, 0, positive, 0, message, 0, message.size))
            assertTrue(XEdDSA.verify(keys.publicKey, message, signature))
            if (signBit) assertFalse(Ed25519.verify(signature, 0, ed, 0, message, 0, message.size))

            // Umgekehrt: Eine echte Ed25519-Signatur von BouncyCastle (Vorzeichenbit 0) nimmt XEdDSA.verify an.
            if (!signBit) {
                val foreign = ByteArray(64).also { Ed25519.sign(seed, 0, message, 0, message.size, it, 0) }
                assertTrue("Ed25519-Signatur $i", XEdDSA.verify(keys.publicKey, message, foreign))
            }
        }
        // Beide Fälle kamen vor (mit diesen festen Seeds sicher).
        assertTrue("Vorzeichenbit 1: $negative von 64", negative in 8..56)
    }

    @Test
    fun fixedVectors() {
        // Festgehalten mit dieser Implementierung und von BouncyCastle gegengeprüft: Jede Änderung an der
        // Arithmetik, am Hash-Präfix oder an der Kodierung fällt hier auf.
        val random = ByteArray(64) { it.toByte() }
        val message = "MeshUp-devices/1".toByteArray() + byteArrayOf(0, 1, 2, 3, 4)

        val rfc = x25519FromSeed(RFC_SEED)
        assertEquals(RFC_X25519_PUBLIC, rfc.publicKey.toHex())
        val signature = XEdDSA.sign(rfc.privateKey, message, random)
        assertEquals(VECTOR_SIGN_BIT_0, signature.toHex())
        assertTrue(Ed25519.verify(signature, 0, RFC_PUBLIC, 0, message, 0, message.size))

        // Ein Schlüssel, dessen Edwards-Punkt Vorzeichenbit 1 hat: hier signiert XEdDSA mit −a.
        val negative = x25519FromSeed(NEGATIVE_SEED.hexToBytes())
        val ed = ByteArray(32).also { Ed25519.generatePublicKey(NEGATIVE_SEED.hexToBytes(), 0, it, 0) }
        assertTrue(ed[31].toInt() and 0x80 != 0)
        val negativeSignature = XEdDSA.sign(negative.privateKey, message, random)
        assertEquals(VECTOR_SIGN_BIT_1, negativeSignature.toHex())
        assertTrue(XEdDSA.verify(negative.publicKey, message, negativeSignature))

        // Leere Nachricht.
        assertEquals(VECTOR_EMPTY, XEdDSA.sign(rfc.privateKey, ByteArray(0), random).toHex())
    }

    @Test
    fun emptyAndLargeMessages() {
        val keys = KeyPair.generate()
        val empty = XEdDSA.sign(keys.privateKey, ByteArray(0))
        assertTrue(XEdDSA.verify(keys.publicKey, ByteArray(0), empty))
        assertFalse(XEdDSA.verify(keys.publicKey, byteArrayOf(0), empty))
        val large = Random(3).nextBytes(256 * 1024)
        val signature = XEdDSA.sign(keys.privateKey, large)
        assertTrue(XEdDSA.verify(keys.publicKey, large, signature))
    }

    // ---------------------------------------------------------------- Kanten

    @Test
    fun nonCanonicalScalarIsRejected() {
        // S + q ist modulo q dieselbe Zahl – angenommen würde sie Signaturen formbar machen.
        val keys = KeyPair.generate()
        val message = byteArrayOf(4, 2)
        val signature = XEdDSA.sign(keys.privateKey, message)
        val s = BigInteger(1, signature.copyOfRange(32, 64).reversedArray())
        val shifted = s.add(Q)
        val malleable = signature.copyOf(32) + littleEndian(shifted)
        assertFalse(XEdDSA.verify(keys.publicKey, message, malleable))
    }

    @Test
    fun signBitInSignatureIsRejected() {
        // Ältere Signal-Signaturen trugen das Vorzeichen des Schlüssels im obersten Bit von S – XEdDSA nicht.
        val keys = KeyPair.generate()
        val message = byteArrayOf(1)
        val signature = XEdDSA.sign(keys.privateKey, message)
        assertEquals(0, signature[63].toInt() and 0x80)
        val flagged = signature.copyOf().also { it[63] = (it[63].toInt() or 0x80).toByte() }
        assertFalse(XEdDSA.verify(keys.publicKey, message, flagged))
    }

    @Test
    fun smallOrderKeysAreRejected() {
        for (hex in SMALL_ORDER) {
            val key = hex.hexToBytes()
            // Wirklich kleine Ordnung: X25519 ergibt 0, BouncyCastle lehnt ab.
            assertTrue(hex, runCatching { Crypto.dh(KeyPair.generate().privateKey, key) }.isFailure)
            // Zu solchen Schlüsseln passt sonst fast jede Signatur, z. B. R = neutraler Punkt, S = 0.
            repeat(16) { i ->
                val message = byteArrayOf(i.toByte())
                assertFalse("$hex / $i", XEdDSA.verify(key, message, IDENTITY + ByteArray(32)))
                assertFalse("$hex / $i", XEdDSA.verify(key, message, ORDER_TWO + ByteArray(32)))
            }
        }
        // Die beiden Punkte der Ordnung 8 als Zahl (wie in libsodium aufgeführt).
        assertEquals(SMALL_ORDER[2], littleEndian(BigInteger("325606250916557431795983626356110631294008115727848805560023387167927233504")).toHex())
        assertEquals(SMALL_ORDER[3], littleEndian(BigInteger("39382357235489614581723060781553021112529911719440698176882885853963445705823")).toHex())
    }

    @Test
    fun randomGarbageNeverVerifies() {
        val keys = KeyPair.generate()
        val random = Random(11)
        repeat(200) {
            assertFalse(XEdDSA.verify(keys.publicKey, byteArrayOf(1, 2), random.nextBytes(64)))
            assertFalse(XEdDSA.verify(random.nextBytes(32), byteArrayOf(1, 2), random.nextBytes(64)))
        }
    }

    private fun x25519FromSeed(seed: ByteArray) = KeyPair.fromPrivate(Crypto.sha512(seed).copyOf(32))

    private fun littleEndian(v: BigInteger): ByteArray {
        val big = v.toByteArray()
        return ByteArray(32) { i -> if (i < big.size) big[big.size - 1 - i] else 0 }
    }

    private companion object {
        /** RFC 8032, 7.1 TEST 1: geheimer Schlüssel (Seed) und öffentlicher Schlüssel. */
        val RFC_SEED = "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60".hexToBytes()
        val RFC_PUBLIC = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a".hexToBytes()

        val Q: BigInteger = BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))

        /** Kodierung des neutralen Punkts (0, 1) und des Punkts der Ordnung 2 (0, −1). */
        val IDENTITY = ByteArray(32).also { it[0] = 1 }
        val ORDER_TWO = ByteArray(32) { 0xFF.toByte() }.also { it[0] = 0xEC.toByte(); it[31] = 0x7F }

        /** Montgomery-u kleiner Ordnung: 0, 1, die beiden Punkte der Ordnung 8, p + 1 (nicht kanonisch = 1). */
        val SMALL_ORDER = listOf(
            "0000000000000000000000000000000000000000000000000000000000000000",
            "0100000000000000000000000000000000000000000000000000000000000000",
            "e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800",
            "5f9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f1157",
            "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
        )

        /** X25519-Schlüssel zum RFC-Seed (erste Hälfte von SHA-512(Seed)). */
        const val RFC_X25519_PUBLIC = "d85e07ec22b0ad881537c2f44d662d1a143cf830c57aca4305d85c7a90f6b62e"

        /** Seed, dessen Ed25519-Schlüssel Vorzeichenbit 1 hat. */
        const val NEGATIVE_SEED = "d48df75a95c8f004c912737903d3941c2a3a58fae34103a7c1eabbf88a45b83b"

        const val VECTOR_SIGN_BIT_0 =
            "5811b5fb6dd743e3bc793de056e79691844aea7e2d782cf88907c6565cd9d00f6a72ec0d9028e1ce613e026ddd67e19301ec8bab902ad4efbbf90a7b5aa71203"
        const val VECTOR_SIGN_BIT_1 =
            "cfd95ffef8a6b9ed70f2cbcaec6961f3534373021fdb9a152f7cbde05c34b143554fb01cdd27ad9ce1ea72a025fee53c3453782c9dbbb029ea6d8104e7106a05"
        const val VECTOR_EMPTY =
            "f16d04f9c4bae670f405d46f4d4238c3e31e46daf8d02f2d4cb4bd793b9d35a28c46a107f5003f27f4e3c04d6997e133df472f07ff163c82b166407b54b36d01"
    }
}
