package eu.threedns.meshup.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Die eigene Identität ist ein X25519-Schlüsselpaar. Der private Schlüssel liegt
 * AES-GCM-verschlüsselt im App-Speicher; der AES-Schlüssel selbst verlässt den
 * Android Keystore nie.
 *
 * identity.bin hält den Kontoschlüssel A. Auf dem Hauptgerät ist er zugleich der Geräteschlüssel
 * (D0 = A, siehe [LocalIdentity]); Zweitgeräte bekommen später eine eigene Datei für ihren
 * Geräteschlüssel und kennen von A nur den öffentlichen Teil.
 */
class IdentityStore(private val context: Context) {
    private val file = File(context.filesDir, "identity.bin")

    fun loadOrCreate(): KeyPair {
        if (file.exists()) {
            runCatching { return KeyPair.fromPrivate(decrypt(file.readBytes())) }
                .onFailure { Log.e(TAG, "Identität nicht lesbar", it) }
            // Nicht stillschweigend eine neue Identität erzeugen: alle Kontakte
            // hingen sonst am alten Schlüssel. Die defekte Datei bleibt zur Analyse liegen.
            file.renameTo(File(context.filesDir, "identity.broken.${System.currentTimeMillis()}"))
        }
        val keys = KeyPair.generate()
        val tmp = File(context.filesDir, "identity.bin.tmp")
        tmp.writeBytes(encrypt(keys.privateKey))
        tmp.renameTo(file)
        Log.i(TAG, "Neue Identität ${keys.publicKey.toHex().take(16)}…")
        return keys
    }

    private fun secretKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }.onFailure { Log.w(TAG, "Android Keystore nicht verfügbar", it) }.getOrNull()

    /** Verschlüsselt Schlüsselmaterial mit dem Keystore-Schlüssel (auch für Pseudonyme). */
    fun encrypt(plain: ByteArray): ByteArray {
        val key = secretKey() ?: return byteArrayOf(FORMAT_PLAIN) + plain
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        return byteArrayOf(FORMAT_KEYSTORE, iv.size.toByte()) + iv + cipher.doFinal(plain)
    }

    fun decrypt(data: ByteArray): ByteArray = when (data[0]) {
        FORMAT_PLAIN -> data.copyOfRange(1, data.size)
        FORMAT_KEYSTORE -> {
            val ivLen = data[1].toInt()
            val iv = data.copyOfRange(2, 2 + ivLen)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey() ?: error("Keystore-Schlüssel fehlt"), GCMParameterSpec(128, iv))
            cipher.doFinal(data.copyOfRange(2 + ivLen, data.size))
        }
        else -> error("Unbekanntes Format")
    }

    companion object {
        private const val TAG = "IdentityStore"
        private const val ALIAS = "meshup_identity"
        private const val FORMAT_PLAIN: Byte = 0
        private const val FORMAT_KEYSTORE: Byte = 1
    }
}

/** Kurz-ID: die ersten 8 Byte des SHA-256 des Schlüssels, für Erkennung in Funk-Werbung und Anzeige. */
fun shortIdOf(publicKey: ByteArray): String = Crypto.sha256(publicKey).copyOf(8).toHex()
