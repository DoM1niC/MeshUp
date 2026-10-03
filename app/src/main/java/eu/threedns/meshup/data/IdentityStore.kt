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
 * (D0 = A, siehe [LocalIdentity]). Ein Zweitgerät hat statt identity.bin die Datei device.bin: seinen
 * Geräteschlüssel, genauso versiegelt, und davor A als öffentlichen Schlüssel – den privaten Teil von A
 * bekommt es nie, solange es Zweitgerät ist.
 *
 * Wechselt die Rolle (Mehrgeräte Phase 8: Hauptgerät übertragen bzw. übernehmen), tauscht devices.HandoverStore beim
 * Start die Dateien über [RoleFiles] – erst die neue schreiben, dann die alte löschen. Bricht das mittendrin ab, gilt
 * device.bin (Zweitgerät) und der nächste Start räumt auf.
 */
class IdentityStore(private val context: Context) : eu.threedns.meshup.devices.RoleFiles {
    private val file = File(context.filesDir, IDENTITY_FILE)
    private val deviceFile = File(context.filesDir, DEVICE_FILE)

    /**
     * Konto und Gerät: Zweitgerät, wenn device.bin da ist (gekoppelt), sonst Hauptgerät aus identity.bin (wie bisher,
     * beim ersten Start neu erzeugt).
     */
    fun loadLocal(): LocalIdentity {
        if (deviceFile.exists()) {
            runCatching {
                val data = deviceFile.readBytes()
                require(data.size > 33 && data[0] == DEVICE_FORMAT) { "Unbekanntes Format" }
                return LocalIdentity.secondary(data.copyOfRange(1, 33), KeyPair.fromPrivate(decrypt(data.copyOfRange(33, data.size))))
            }.onFailure { Log.e(TAG, "Geräteschlüssel nicht lesbar", it) }
            deviceFile.renameTo(File(context.filesDir, "device.broken.${System.currentTimeMillis()}"))
        }
        return LocalIdentity.primary(loadOrCreate())
    }

    /** Inhalt von device.bin für ein Zweitgerät des Kontos [account]: A öffentlich, dann der versiegelte Geräteschlüssel. */
    fun sealDevice(account: ByteArray, devicePrivateKey: ByteArray): ByteArray {
        require(account.size == 32)
        return byteArrayOf(DEVICE_FORMAT) + account + encrypt(devicePrivateKey)
    }

    override fun switchToPrimary(sealedAccount: ByteArray) {
        writeAtomically(file, sealedAccount)
        if (deviceFile.exists() && !deviceFile.delete()) error("device.bin nicht gelöscht")
        Log.i(TAG, "Rolle gewechselt: Hauptgerät (identity.bin)")
    }

    override fun switchToSecondary(account: ByteArray, sealedDevice: ByteArray) {
        require(account.size == 32)
        writeAtomically(deviceFile, byteArrayOf(DEVICE_FORMAT) + account + sealedDevice)
        if (file.exists() && !file.delete()) error("identity.bin nicht gelöscht")
        Log.i(TAG, "Rolle gewechselt: Zweitgerät (device.bin), Kontoschlüssel gelöscht")
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val tmp = File(target.path + ".tmp")
        java.io.FileOutputStream(tmp).use {
            it.write(bytes)
            it.fd.sync()
        }
        if (!tmp.renameTo(target)) error("${target.name} nicht geschrieben")
    }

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
        /** Kontoschlüssel (Hauptgerät, D0 = A). */
        const val IDENTITY_FILE = "identity.bin"

        /** Geräteschlüssel und Konto eines Zweitgeräts. */
        const val DEVICE_FILE = "device.bin"
        private const val DEVICE_FORMAT: Byte = 1
        private const val TAG = "IdentityStore"
        private const val ALIAS = "meshup_identity"
        private const val FORMAT_PLAIN: Byte = 0
        private const val FORMAT_KEYSTORE: Byte = 1
    }
}

/** Kurz-ID: die ersten 8 Byte des SHA-256 des Schlüssels, für Erkennung in Funk-Werbung und Anzeige. */
fun shortIdOf(publicKey: ByteArray): String = Crypto.sha256(publicKey).copyOf(8).toHex()
