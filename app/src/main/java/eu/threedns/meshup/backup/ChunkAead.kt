package eu.threedns.meshup.backup

import eu.threedns.meshup.crypto.CryptoException
import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * ChaCha20-Poly1305 (RFC 8439) für die Stücke eines Backups, in zwei gleichwertigen Umsetzungen:
 * über JCA – auf Android Conscrypt (BoringSSL, nativ), in den JVM-Tests SunJCE – und über die
 * Lightweight-API von BouncyCastle wie im Rest von MeshUp. Beide liefern dieselben Bytes, JCA ist
 * auf dem Handy aber ein Vielfaches schneller: Auf dem Emulator schaffte BouncyCastle rund
 * 27 MB/s, das bremste große Backups (Zeitlimit des System-Jobs). Genommen wird JCA nur, wenn ein
 * Selbsttest gegen BouncyCastle dieselbe Ausgabe ergibt – sonst BouncyCastle.
 */
internal abstract class ChunkAead {
    /** Schreibt Chiffretext und Tag ([len] + [TAG] Byte) nach [out] ab [offset]; liefert die Länge. */
    abstract fun seal(nonce: ByteArray, ad: ByteArray, plain: ByteArray, len: Int, out: ByteArray, offset: Int): Int

    /** Prüft den Tag und entschlüsselt; [CryptoException], wenn er nicht passt. */
    abstract fun open(nonce: ByteArray, ad: ByteArray, sealed: ByteArray): ByteArray

    companion object {
        const val TAG = 16

        /** Namen bei Conscrypt (Android) bzw. SunJCE (JVM). */
        private val JCA_NAMES = listOf("ChaCha20/Poly1305/NoPadding", "ChaCha20-Poly1305")

        /** JCA-Umsetzung, die den Selbsttest besteht; null = BouncyCastle. */
        private val jcaName: String? by lazy { JCA_NAMES.firstOrNull { selfTest(it) } }

        /** Läuft die schnelle JCA-Umsetzung? */
        val usesJca: Boolean get() = jcaName != null

        /** Für [key] (32 Byte, wird kopiert); [preferJca] = false erzwingt BouncyCastle. */
        fun create(key: ByteArray, preferJca: Boolean = true): ChunkAead {
            val name = if (preferJca) jcaName else null
            return if (name != null) Jca(key, name) else BouncyCastle(key)
        }

        /** Verschlüsselt und entschlüsselt mit beiden Umsetzungen; nur bei gleichen Bytes gilt JCA. */
        private fun selfTest(name: String): Boolean = runCatching {
            val key = ByteArray(32) { (it * 7 + 1).toByte() }
            val nonce = ByteArray(12).also { it[4] = 42 }
            val ad = byteArrayOf(1)
            val plain = ByteArray(1000) { (it * 31).toByte() }
            val viaJca = ByteArray(plain.size + TAG)
            val viaBc = ByteArray(plain.size + TAG)
            val jca = Jca(key, name)
            jca.seal(nonce, ad, plain, plain.size, viaJca, 0)
            BouncyCastle(key).seal(nonce, ad, plain, plain.size, viaBc, 0)
            viaJca.contentEquals(viaBc) && jca.open(nonce, ad, viaBc).contentEquals(plain)
        }.getOrDefault(false)
    }

    private class Jca(key: ByteArray, name: String) : ChunkAead() {
        private val cipher = Cipher.getInstance(name)
        private val key = SecretKeySpec(key, "ChaCha20")

        override fun seal(nonce: ByteArray, ad: ByteArray, plain: ByteArray, len: Int, out: ByteArray, offset: Int): Int {
            cipher.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(nonce))
            cipher.updateAAD(ad)
            return cipher.doFinal(plain, 0, len, out, offset)
        }

        override fun open(nonce: ByteArray, ad: ByteArray, sealed: ByteArray): ByteArray = try {
            cipher.init(Cipher.DECRYPT_MODE, key, IvParameterSpec(nonce))
            cipher.updateAAD(ad)
            cipher.doFinal(sealed)
        } catch (e: GeneralSecurityException) {
            throw CryptoException("Authentifizierung fehlgeschlagen", e)
        }
    }

    private class BouncyCastle(key: ByteArray) : ChunkAead() {
        private val aead = ChaCha20Poly1305()
        private val key = KeyParameter(key)

        override fun seal(nonce: ByteArray, ad: ByteArray, plain: ByteArray, len: Int, out: ByteArray, offset: Int): Int {
            aead.init(true, AEADParameters(key, TAG * 8, nonce, ad))
            val n = aead.processBytes(plain, 0, len, out, offset)
            return n + aead.doFinal(out, offset + n)
        }

        override fun open(nonce: ByteArray, ad: ByteArray, sealed: ByteArray): ByteArray {
            aead.init(false, AEADParameters(key, TAG * 8, nonce, ad))
            val out = ByteArray(aead.getOutputSize(sealed.size))
            val n = try {
                val written = aead.processBytes(sealed, 0, sealed.size, out, 0)
                written + aead.doFinal(out, written)
            } catch (e: InvalidCipherTextException) {
                throw CryptoException("Authentifizierung fehlgeschlagen", e)
            }
            return if (n == out.size) out else out.copyOf(n)
        }
    }
}
