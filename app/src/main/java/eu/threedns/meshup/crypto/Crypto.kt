package eu.threedns.meshup.crypto

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import java.security.SecureRandom

class CryptoException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Ein X25519-Schlüsselpaar (je 32 Byte). */
class KeyPair(val privateKey: ByteArray, val publicKey: ByteArray) {
    companion object {
        fun generate(): KeyPair = fromPrivate(X25519PrivateKeyParameters(Crypto.random).encoded)

        fun fromPrivate(privateKey: ByteArray): KeyPair {
            require(privateKey.size == 32) { "X25519-Schlüssel muss 32 Byte lang sein" }
            val params = X25519PrivateKeyParameters(privateKey, 0)
            return KeyPair(privateKey.copyOf(), params.generatePublicKey().encoded)
        }
    }
}

/**
 * Die kryptografischen Grundbausteine. Bewusst über die Lightweight-API von
 * BouncyCastle statt JCA: identisches Verhalten auf allen Android-Versionen
 * und in den JVM-Unit-Tests.
 */
object Crypto {
    val random = SecureRandom()

    fun randomBytes(size: Int): ByteArray = ByteArray(size).also { random.nextBytes(it) }

    fun sha256(vararg parts: ByteArray): ByteArray {
        val digest = SHA256Digest()
        for (p in parts) digest.update(p, 0, p.size)
        return ByteArray(32).also { digest.doFinal(it, 0) }
    }

    fun sha512(vararg parts: ByteArray): ByteArray {
        val digest = SHA512Digest()
        for (p in parts) digest.update(p, 0, p.size)
        return ByteArray(64).also { digest.doFinal(it, 0) }
    }

    fun hmacSha256(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val mac = HMac(SHA256Digest())
        mac.init(KeyParameter(key))
        for (p in parts) mac.update(p, 0, p.size)
        return ByteArray(32).also { mac.doFinal(it, 0) }
    }

    fun dh(privateKey: ByteArray, publicKey: ByteArray): ByteArray {
        if (publicKey.size != 32) throw CryptoException("Öffentlicher Schlüssel hat falsche Länge")
        val agreement = X25519Agreement()
        agreement.init(X25519PrivateKeyParameters(privateKey, 0))
        val out = ByteArray(32)
        try {
            agreement.calculateAgreement(X25519PublicKeyParameters(publicKey, 0), out, 0)
        } catch (e: IllegalStateException) {
            // BouncyCastle lehnt Punkte kleiner Ordnung (Ergebnis 0) ab.
            throw CryptoException("Ungültiger öffentlicher Schlüssel", e)
        }
        return out
    }

    fun aeadEncrypt(key: ByteArray, nonce: ByteArray, ad: ByteArray, plaintext: ByteArray): ByteArray {
        val cipher = ChaCha20Poly1305()
        cipher.init(true, AEADParameters(KeyParameter(key), 128, nonce, ad))
        val out = ByteArray(cipher.getOutputSize(plaintext.size))
        var len = cipher.processBytes(plaintext, 0, plaintext.size, out, 0)
        len += cipher.doFinal(out, len)
        return if (len == out.size) out else out.copyOf(len)
    }

    fun aeadDecrypt(key: ByteArray, nonce: ByteArray, ad: ByteArray, ciphertext: ByteArray): ByteArray {
        if (ciphertext.size < 16) throw CryptoException("Chiffretext zu kurz")
        val cipher = ChaCha20Poly1305()
        cipher.init(false, AEADParameters(KeyParameter(key), 128, nonce, ad))
        val out = ByteArray(cipher.getOutputSize(ciphertext.size))
        return try {
            var len = cipher.processBytes(ciphertext, 0, ciphertext.size, out, 0)
            len += cipher.doFinal(out, len)
            if (len == out.size) out else out.copyOf(len)
        } catch (e: InvalidCipherTextException) {
            throw CryptoException("Authentifizierung fehlgeschlagen", e)
        }
    }

    /** HKDF nach Noise-Spezifikation (Abschnitt 4.3) mit zwei Ausgaben. */
    fun hkdf2(chainingKey: ByteArray, ikm: ByteArray): Pair<ByteArray, ByteArray> {
        val temp = hmacSha256(chainingKey, ikm)
        val out1 = hmacSha256(temp, byteArrayOf(0x01))
        val out2 = hmacSha256(temp, out1, byteArrayOf(0x02))
        return out1 to out2
    }

    /** Domänengetrennte Ableitung eines 32-Byte-Werts aus einem Geheimnis. */
    fun derive(secret: ByteArray, label: String): ByteArray =
        hmacSha256(secret, label.toByteArray(Charsets.UTF_8))

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }
}

private val HEX = "0123456789abcdef".toCharArray()

fun ByteArray.toHex(): String {
    val out = CharArray(size * 2)
    for (i in indices) {
        val v = this[i].toInt() and 0xff
        out[i * 2] = HEX[v ushr 4]
        out[i * 2 + 1] = HEX[v and 0x0f]
    }
    return String(out)
}

fun String.hexToBytes(): ByteArray {
    require(length % 2 == 0) { "Hex-String mit ungerader Länge" }
    return ByteArray(length / 2) { i ->
        ((Character.digit(this[i * 2], 16) shl 4) or Character.digit(this[i * 2 + 1], 16)).toByte()
    }
}
