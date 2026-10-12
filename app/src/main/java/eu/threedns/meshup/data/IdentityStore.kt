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
import java.security.Security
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
 *
 * Start: Der öffentliche Schlüssel liegt zusätzlich unverschlüsselt daneben (identity.pub bzw. device.pub, mit Prüfsumme
 * über beide Teile) – ihn aus dem privaten zu berechnen kostet beim ersten Mal spürbar Zeit. Der Keystore-Schlüssel wird
 * je Prozess nur einmal geladen. Eine vorhandene, aber unlesbare Identität wird nie still ersetzt ([IdentityRules]).
 */
class IdentityStore(private val context: Context) : eu.threedns.meshup.devices.RoleFiles {
    private val file = File(context.filesDir, IDENTITY_FILE)
    private val deviceFile = File(context.filesDir, DEVICE_FILE)

    /**
     * Konto und Gerät: Zweitgerät, wenn device.bin da ist (gekoppelt), sonst Hauptgerät aus identity.bin (beim ersten Start
     * neu erzeugt). Lässt sich eine vorhandene Datei auch nach mehreren Versuchen nicht lesen, kommt
     * [IdentityUnavailableException] – keine neue Identität, auch nicht aus einem unlesbaren device.bin ein Hauptgerät.
     */
    fun loadLocal(): LocalIdentity {
        var failures = 0
        var last: Throwable? = null
        while (true) {
            val exists = deviceFile.exists() || file.exists()
            when (IdentityRules.next(exists, failures)) {
                IdentityRules.Next.FAIL -> throw IdentityUnavailableException("Eigene Identität nicht verfügbar", last)
                IdentityRules.Next.CREATE, IdentityRules.Next.READ -> {
                    val pause = IdentityRules.pauseBefore(failures)
                    if (pause > 0) Thread.sleep(pause)
                    try {
                        return if (exists) readLocal() else LocalIdentity.primary(create())
                    } catch (e: Exception) {
                        failures++
                        last = e
                        // Beim nächsten Versuch den Keystore-Schlüssel neu laden.
                        cachedKey = null
                        Log.e(TAG, "Identität ${if (exists) "nicht lesbar" else "nicht angelegt"} (Versuch $failures)", e)
                    }
                }
            }
        }
    }

    private fun readLocal(): LocalIdentity {
        if (deviceFile.exists()) {
            val data = deviceFile.readBytes()
            require(data.size > 33 && data[0] == DEVICE_FORMAT) { "Unbekanntes Format" }
            val device = keyPairOf(decrypt(data.copyOfRange(33, data.size)), DEVICE_PUB_FILE)
            return LocalIdentity.secondary(data.copyOfRange(1, 33), device)
        }
        return LocalIdentity.primary(keyPairOf(decrypt(file.readBytes()), IDENTITY_PUB_FILE))
    }

    /**
     * „Neu beginnen“ nach dauerhaft unlesbarer Identität (IdentityErrorActivity, nur auf ausdrücklichen Wunsch): die alten
     * Dateien zur Analyse beiseitelegen; der nächste Start legt eine neue Identität an.
     */
    fun setAside() {
        val now = System.currentTimeMillis()
        if (file.exists()) file.renameTo(File(context.filesDir, "identity.broken.$now"))
        if (deviceFile.exists()) deviceFile.renameTo(File(context.filesDir, "device.broken.$now"))
        Log.w(TAG, "Unlesbare Identität beiseitegelegt – neue wird angelegt")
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

    /** Erster Start: neue Identität (nur, wenn es keine Identitätsdatei gibt – siehe [loadLocal]). */
    private fun create(): KeyPair {
        val keys = KeyPair.generate()
        writeAtomically(file, encrypt(keys.privateKey))
        writePublic(keys, IDENTITY_PUB_FILE)
        Log.i(TAG, "Neue Identität ${keys.publicKey.toHex().take(16)}…")
        return keys
    }

    /**
     * Schlüsselpaar zum privaten Schlüssel: den öffentlichen aus [cacheName], wenn dessen Prüfsumme zu beiden Teilen passt,
     * sonst einmal berechnen (BouncyCastle, beim ersten Aufruf mit Tabellenaufbau) und für den nächsten Start ablegen – so
     * auch bei bestehenden Installationen und nach einem Rollenwechsel oder Wiederherstellen.
     */
    private fun keyPairOf(privateKey: ByteArray, cacheName: String): KeyPair {
        val cache = File(context.filesDir, cacheName)
        val cached = runCatching { cache.takeIf { it.length() == 64L }?.readBytes() }.getOrNull()
        if (cached != null) {
            val publicKey = cached.copyOfRange(0, 32)
            if (Crypto.constantTimeEquals(cached.copyOfRange(32, 64), publicCheck(privateKey, publicKey))) {
                return KeyPair(privateKey.copyOf(), publicKey)
            }
        }
        val keys = KeyPair.fromPrivate(privateKey)
        writePublic(keys, cacheName)
        return keys
    }

    private fun writePublic(keys: KeyPair, cacheName: String) {
        runCatching { writeAtomically(File(context.filesDir, cacheName), keys.publicKey + publicCheck(keys.privateKey, keys.publicKey)) }
            .onFailure { Log.w(TAG, "Öffentlicher Schlüssel nicht abgelegt: ${it.message}") }
    }

    /** Prüfsumme der abgelegten öffentlichen Schlüssel: verrät nichts über den privaten, passt nur zu genau diesem Paar. */
    private fun publicCheck(privateKey: ByteArray, publicKey: ByteArray): ByteArray =
        Crypto.hmacSha256(privateKey, PUBLIC_CHECK_LABEL, publicKey)

    /** Verschlüsselt Schlüsselmaterial mit dem Keystore-Schlüssel (auch für Pseudonyme). Scheitert der Keystore, kommt eine Ausnahme. */
    fun encrypt(plain: ByteArray): ByteArray {
        if (IdentityRules.storePlain(keystoreAvailable())) {
            // Bewusst: Ein Gerät ganz ohne Android Keystore (ab Android 10 praktisch keins) speichert wie seit jeher im Klartext.
            Log.w(TAG, "Kein Android Keystore – Schlüssel unverschlüsselt gespeichert")
            return byteArrayOf(FORMAT_PLAIN) + plain
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey(create = true))
        val iv = cipher.iv
        return byteArrayOf(FORMAT_KEYSTORE, iv.size.toByte()) + iv + cipher.doFinal(plain)
    }

    fun decrypt(data: ByteArray): ByteArray = when (data[0]) {
        FORMAT_PLAIN -> data.copyOfRange(1, data.size)
        FORMAT_KEYSTORE -> {
            val ivLen = data[1].toInt()
            val iv = data.copyOfRange(2, 2 + ivLen)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(create = false), GCMParameterSpec(128, iv))
            cipher.doFinal(data.copyOfRange(2 + ivLen, data.size))
        }
        else -> error("Unbekanntes Format")
    }

    private fun keystoreAvailable(): Boolean = Security.getProvider(KEYSTORE) != null

    /**
     * AES-Schlüssel aus dem Android Keystore – je Prozess einmal geladen. Fehler (der Keystore antwortet nicht) gehen an den
     * Aufrufer, statt still weiterzumachen. [create]: fehlt der Schlüssel ganz, neu anlegen – nur beim Verschlüsseln. Beim
     * Entschlüsseln hieße ein neuer Schlüssel nur, dass sich das Versiegelte nie mehr öffnen lässt; ein vorhandener, aber
     * gerade unlesbarer Eintrag wird nie überschrieben.
     */
    private fun secretKey(create: Boolean): SecretKey {
        cachedKey?.let { return it }
        synchronized(KEY_LOCK) {
            cachedKey?.let { return it }
            val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            val key = when (val existing = ks.getKey(ALIAS, null)) {
                is SecretKey -> existing
                null -> {
                    if (ks.containsAlias(ALIAS)) error("Keystore-Eintrag $ALIAS nicht lesbar")
                    if (!create) error("Keystore-Schlüssel fehlt")
                    KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
                        init(
                            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                                .setKeySize(256)
                                .build(),
                        )
                        generateKey()
                    }
                }
                else -> error("Keystore-Eintrag $ALIAS ist kein AES-Schlüssel")
            }
            cachedKey = key
            return key
        }
    }

    companion object {
        /** Kontoschlüssel (Hauptgerät, D0 = A). */
        const val IDENTITY_FILE = "identity.bin"

        /** Geräteschlüssel und Konto eines Zweitgeräts. */
        const val DEVICE_FILE = "device.bin"

        /** Öffentliche Schlüssel zu identity.bin bzw. device.bin (32 Byte) mit Prüfsumme (32 Byte). */
        private const val IDENTITY_PUB_FILE = "identity.pub"
        private const val DEVICE_PUB_FILE = "device.pub"
        private val PUBLIC_CHECK_LABEL = "MeshUp public key cache".toByteArray(Charsets.UTF_8)
        private const val DEVICE_FORMAT: Byte = 1
        private const val TAG = "IdentityStore"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "meshup_identity"
        private const val FORMAT_PLAIN: Byte = 0
        private const val FORMAT_KEYSTORE: Byte = 1

        /** Der Keystore-Schlüssel gilt für den ganzen Prozess (auch für weitere IdentityStore-Objekte). */
        @Volatile
        private var cachedKey: SecretKey? = null
        private val KEY_LOCK = Any()

        /**
         * Keystore-Schlüssel verwerfen – nur beim Zurücksetzen (devices.AccountReset), wenn alles damit Versiegelte schon
         * beiseitegelegt ist und noch nichts ihn geladen hat. Der nächste Schlüssel entsteht neu wie nach einer Installation.
         */
        fun forgetKeystoreKey() {
            if (Security.getProvider(KEYSTORE) == null) return
            synchronized(KEY_LOCK) {
                cachedKey = null
                runCatching { KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(ALIAS) }
                    .onFailure { Log.w(TAG, "Keystore-Schlüssel nicht gelöscht", it) }
            }
        }
    }
}

/** Kurz-ID: die ersten 8 Byte des SHA-256 des Schlüssels, für Erkennung in Funk-Werbung und Anzeige. */
fun shortIdOf(publicKey: ByteArray): String = Crypto.sha256(publicKey).copyOf(8).toHex()
