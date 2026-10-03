package eu.threedns.meshup.backup

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.CryptoException
import eu.threedns.meshup.crypto.KeyPair
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.text.Normalizer

/**
 * Verschlüsselter Container für Backups und die Kontoübertragung (Dateiendung `.meshup`).
 *
 * **Schlüssel.** Argon2id macht aus dem Passwort (Unicode-NFC, UTF-8) und einem Salz 32 Byte,
 * daraus per HMAC-SHA256 ein X25519-Schlüsselpaar – den Backup-Schlüssel ([BackupRecipient] ist
 * sein öffentlicher Teil samt Salz und Kosten). Jede Datei bekommt ein frisches ephemeres
 * X25519-Paar; aus dem DH der beiden leitet HKDF-SHA256 (Salz = ephemerer ‖ Backup-Schlüssel)
 * einen Kopf- und einen Datenschlüssel nur für diese Datei ab. Zum Verschlüsseln genügt damit der
 * öffentliche Backup-Schlüssel – automatische Backups brauchen kein gespeichertes Passwort –,
 * zum Öffnen braucht es das Passwort.
 *
 * **Aufbau, Version 2** (Zahlen Big Endian):
 * ```
 * Kopf, 103 Byte
 *    0   8  "MESHUPKB"
 *    8   1  Version = 2
 *    9   1  KDF = 1 (Argon2id, Version 1.3)
 *   10   4  Speicher in KiB
 *   14   4  Durchläufe
 *   18   1  Parallelität
 *   19  16  Salz
 *   35  32  ephemerer öffentlicher X25519-Schlüssel
 *   67   4  Stückgröße S (Klartext-Byte je Stück)
 *   71  32  HMAC-SHA256(Kopfschlüssel, Byte 0–70)
 * Stücke i = 0, 1, …
 *   u32 Länge L | u8 Flag (1 = letztes Stück) | L Byte ChaCha20-Poly1305 mit dem Datenschlüssel,
 *   Nonce = 4 Nullbytes ‖ i als u64 little-endian (wie Noise), AD = Flag.
 *   Alle Stücke außer dem letzten tragen genau S Byte Klartext; das letzte 0…S Byte.
 * ```
 * ChaCha20-Poly1305 rechnet [ChunkAead] – über JCA (auf Android nativ) oder BouncyCastle, beide
 * mit denselben Bytes.
 *
 * Erkannt wird: falsches Passwort und veränderter Kopf (Kopf-MAC, noch vor dem ersten Stück),
 * veränderte, vertauschte, doppelte oder fehlende Stücke (Tag mit Zähler-Nonce), Abschneiden
 * (kein letztes Stück) und angehängte Daten (nach dem letzten Stück muss die Datei enden).
 * [Writer.finish] schreibt das letzte Stück; ein abgebrochener Export bleibt so erkennbar unvollständig.
 *
 * **Version 1** (Kontoübertragung bis Oktober 2026) bleibt lesbar: Kopf ohne MAC und ohne
 * ephemeren Schlüssel, Datenschlüssel direkt aus Argon2id (Passwort ohne NFC), Stücke zu 64 KiB.
 */
object BackupFormat {
    val MAGIC = "MESHUPKB".toByteArray(Charsets.US_ASCII)
    const val VERSION = 2
    const val KDF_ARGON2ID = 1
    const val HEADER_SIZE = 103
    const val CHUNK_SIZE = 64 * 1024
    private const val MAC_OFFSET = 71
    private const val TAG = 16
    private const val MIN_CHUNK = 1024
    private const val MAX_CHUNK = 4 * 1024 * 1024
    private const val V1_CHUNK = 64 * 1024

    private const val KEY_LABEL = "MeshUp-Backup/2 X25519"
    private val HEADER_LABEL = "MeshUp-Backup/2 header".toByteArray()
    private val DATA_LABEL = "MeshUp-Backup/2 data".toByteArray()
    private val ONE = byteArrayOf(1)

    /** Backup-Schlüssel aus dem Passwort (langsam: Argon2id). */
    fun deriveKeyPair(password: CharArray, salt: ByteArray, kdf: KdfParams): KeyPair {
        val seed = argon2id(nfcUtf8(password), salt, kdf, wipeInput = true)
        return try {
            KeyPair.fromPrivate(Crypto.derive(seed, KEY_LABEL))
        } finally {
            seed.fill(0)
        }
    }

    /**
     * Mehrgeräte: Empfänger ist ein Geräteschlüssel statt eines Passworts (Kopplung, devices.PairingArchive). Salz und
     * Kosten stehen nur der Form halber im Kopf; geöffnet wird mit [Sealed.decryptWith] und dem privaten Schlüssel.
     */
    fun recipientForKey(publicKey: ByteArray): BackupRecipient = BackupRecipient(publicKey, ByteArray(16), KdfParams.DEFAULT)

    /** Neuer Backup-Schlüssel zu einem Passwort, mit frischem Salz. */
    fun recipientFor(password: CharArray, kdf: KdfParams = KdfParams.DEFAULT, salt: ByteArray = Crypto.randomBytes(16)): BackupRecipient {
        val keys = deriveKeyPair(password, salt, kdf)
        keys.privateKey.fill(0)
        return BackupRecipient(keys.publicKey, salt, kdf)
    }

    /** Passt das Passwort zum gespeicherten Backup-Schlüssel? (Langsam: Argon2id.) */
    fun matches(password: CharArray, recipient: BackupRecipient): Boolean {
        val keys = deriveKeyPair(password, recipient.salt, recipient.kdf)
        keys.privateKey.fill(0)
        return Crypto.constantTimeEquals(keys.publicKey, recipient.publicKey)
    }

    /** Verschlüsselt alles, was in den Writer geschrieben wird, für [recipient] nach [out]. */
    fun writer(out: OutputStream, recipient: BackupRecipient, chunkSize: Int = CHUNK_SIZE): Writer = Writer(out, recipient, chunkSize)

    /**
     * Liest den Kopf (schnell). Wirft [BackupException] für fremde Dateien und neuere Versionen;
     * entschlüsselt wird erst mit [Sealed.decrypt].
     */
    fun open(input: InputStream): Sealed {
        val source = DataInputStream(input)
        val magic = ByteArray(MAGIC.size)
        try {
            source.readFully(magic)
        } catch (e: EOFException) {
            throw BackupException(BackupException.Reason.NOT_A_BACKUP)
        }
        if (!magic.contentEquals(MAGIC)) throw BackupException(BackupException.Reason.NOT_A_BACKUP)
        val version = source.readUnsignedByteOr(BackupException.Reason.TRUNCATED)
        return when (version) {
            1 -> openV1(source)
            2 -> openV2(source)
            0 -> throw BackupException(BackupException.Reason.INVALID)
            else -> throw BackupException(BackupException.Reason.NEWER_VERSION)
        }
    }

    private fun openV1(source: DataInputStream): Sealed {
        val rest = ByteArray(4 + 4 + 1 + 16)
        source.readFullyOr(rest, BackupException.Reason.TRUNCATED)
        val buf = ByteBuffer.wrap(rest)
        val kdf = KdfParams(buf.int, buf.int, buf.get().toInt() and 0xff)
        if (!kdf.isSane()) throw BackupException(BackupException.Reason.INVALID)
        val salt = ByteArray(16).also { buf.get(it) }
        return Sealed(source, 1, kdf, salt, V1_CHUNK, header = null, ephemeral = null)
    }

    private fun openV2(source: DataInputStream): Sealed {
        val header = ByteArray(HEADER_SIZE)
        System.arraycopy(MAGIC, 0, header, 0, MAGIC.size)
        header[8] = VERSION.toByte()
        source.readFullyOr(header, BackupException.Reason.TRUNCATED, offset = 9)
        val buf = ByteBuffer.wrap(header, 9, HEADER_SIZE - 9)
        // Unbekannte KDF: kommt aus einer neueren Version.
        if (buf.get().toInt() and 0xff != KDF_ARGON2ID) throw BackupException(BackupException.Reason.NEWER_VERSION)
        val kdf = KdfParams(buf.int, buf.int, buf.get().toInt() and 0xff)
        val salt = ByteArray(16).also { buf.get(it) }
        val ephemeral = ByteArray(32).also { buf.get(it) }
        val chunkSize = buf.int
        if (!kdf.isSane() || chunkSize !in MIN_CHUNK..MAX_CHUNK) throw BackupException(BackupException.Reason.INVALID)
        return Sealed(source, 2, kdf, salt, chunkSize, header, ephemeral)
    }

    /** Geöffnete Datei, Kopf gelesen; [decrypt] prüft das Passwort und liefert den Klartext. */
    class Sealed internal constructor(
        private val source: DataInputStream,
        val version: Int,
        val kdf: KdfParams,
        val salt: ByteArray,
        private val chunkSize: Int,
        private val header: ByteArray?,
        private val ephemeral: ByteArray?,
    ) {
        /**
         * Leitet den Schlüssel ab (langsam) und prüft ihn. Falsches Passwort: [BackupException]
         * mit [BackupException.Reason.WRONG_PASSWORD], bei Version 2 bevor ein Stück gelesen ist.
         */
        fun decrypt(password: CharArray): InputStream {
            if (version == 1) {
                // Version 1: Schlüssel direkt aus Argon2id, Passwort wie damals ohne Normalisierung.
                val key = argon2id(String(password).toByteArray(Charsets.UTF_8), salt, kdf, wipeInput = true)
                val cipher = ChunkCipher(key)
                key.fill(0)
                return Reader(source, cipher, chunkSize, strict = false)
            }
            val keys = deriveKeyPair(password, salt, kdf)
            return try {
                openWith(keys)
            } finally {
                keys.privateKey.fill(0)
            }
        }

        /**
         * Mehrgeräte: mit dem privaten Schlüssel des Empfängers öffnen statt mit einem Passwort – die Kopplungsdatei ist
         * an den Geräteschlüssel des neuen Geräts verschlüsselt ([recipientForKey]). Nur Version 2; ein falscher
         * Schlüssel fällt wie ein falsches Passwort am Kopf-MAC auf.
         */
        fun decryptWith(privateKey: ByteArray): InputStream {
            if (version != 2) throw BackupException(BackupException.Reason.INVALID)
            val keys = KeyPair.fromPrivate(privateKey)
            return try {
                openWith(keys)
            } finally {
                keys.privateKey.fill(0)
            }
        }

        private fun openWith(keys: KeyPair): InputStream {
            val eph = checkNotNull(ephemeral)
            val head = checkNotNull(header)
            val (headerKey, dataKey) = try {
                fileKeys(Crypto.dh(keys.privateKey, eph), eph, keys.publicKey)
            } catch (e: CryptoException) {
                throw BackupException(BackupException.Reason.INVALID, cause = e)
            }
            val expected = Crypto.hmacSha256(headerKey, head.copyOf(MAC_OFFSET))
            headerKey.fill(0)
            if (!Crypto.constantTimeEquals(expected, head.copyOfRange(MAC_OFFSET, HEADER_SIZE))) {
                dataKey.fill(0)
                throw BackupException(BackupException.Reason.WRONG_PASSWORD)
            }
            val cipher = ChunkCipher(dataKey)
            dataKey.fill(0)
            return Reader(source, cipher, chunkSize, strict = true)
        }

        /** Datei schließen, ohne zu entschlüsseln. */
        fun close() = source.close()
    }

    /** Puffert in Stücke, verschlüsselt jedes; erst [finish] schreibt das letzte Stück. */
    class Writer internal constructor(out: OutputStream, recipient: BackupRecipient, private val chunkSize: Int) : OutputStream() {
        private val sink = out
        private val buffer = ByteArray(chunkSize)
        private var size = 0
        private val cipher: ChunkCipher
        private var finished = false
        private var closed = false

        /** Geschriebene Byte der Datei (Kopf und Stücke). */
        var bytesWritten = 0L
            private set

        init {
            require(chunkSize in MIN_CHUNK..MAX_CHUNK) { "Stückgröße $chunkSize" }
            require(recipient.kdf.isSane()) { "KDF-Parameter" }
            val ephemeral = KeyPair.generate()
            val (headerKey, dataKey) = fileKeys(Crypto.dh(ephemeral.privateKey, recipient.publicKey), ephemeral.publicKey, recipient.publicKey)
            ephemeral.privateKey.fill(0)
            val header = ByteBuffer.allocate(HEADER_SIZE).apply {
                put(MAGIC)
                put(VERSION.toByte())
                put(KDF_ARGON2ID.toByte())
                putInt(recipient.kdf.memoryKib)
                putInt(recipient.kdf.iterations)
                put(recipient.kdf.parallelism.toByte())
                put(recipient.salt)
                put(ephemeral.publicKey)
                putInt(chunkSize)
            }.array()
            System.arraycopy(Crypto.hmacSha256(headerKey, header.copyOf(MAC_OFFSET)), 0, header, MAC_OFFSET, 32)
            headerKey.fill(0)
            cipher = ChunkCipher(dataKey)
            dataKey.fill(0)
            emit(header)
        }

        override fun write(b: Int) {
            check(!finished && !closed) { "Backup schon abgeschlossen" }
            if (size == chunkSize) seal(last = false)
            buffer[size++] = b.toByte()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            check(!finished && !closed) { "Backup schon abgeschlossen" }
            var o = off
            var remaining = len
            while (remaining > 0) {
                if (size == chunkSize) seal(last = false)
                val n = minOf(remaining, chunkSize - size)
                System.arraycopy(b, o, buffer, size, n)
                size += n
                o += n
                remaining -= n
            }
        }

        /** Schreibt das letzte Stück. Ohne diesen Aufruf bleibt die Datei erkennbar unvollständig. */
        fun finish() {
            check(!closed) { "Backup schon geschlossen" }
            if (finished) return
            seal(last = true)
            finished = true
            sink.flush()
        }

        /** Ein Schreibaufruf je Stück (Länge, Flag, Chiffretext) – bei SAF/FUSE zählt jeder Aufruf. */
        private fun seal(last: Boolean) {
            val flag = if (last) 1 else 0
            emit(cipher.seal(flag, buffer, size, prefix = 5) { sealedSize, out -> ByteBuffer.wrap(out).putInt(sealedSize).put(flag.toByte()) })
            size = 0
        }

        private fun emit(bytes: ByteArray) {
            sink.write(bytes)
            bytesWritten += bytes.size
        }

        /** Unvollständige Stücke werden nicht geschrieben: so bleibt die Stückgröße fest. */
        override fun flush() = sink.flush()

        /** Schließt das Ziel; ohne [finish] vorher ist die Datei abgebrochen (kein letztes Stück). */
        override fun close() {
            if (closed) return
            closed = true
            buffer.fill(0)
            sink.close()
        }
    }

    /** Liest Stück für Stück und prüft jedes. */
    private class Reader(
        private val source: DataInputStream,
        private val cipher: ChunkCipher,
        private val chunkSize: Int,
        private val strict: Boolean,
    ) : InputStream() {
        private var chunk = ByteArray(0)
        private var pos = 0
        private var finished = false
        private var index = 0L

        init {
            // Version 1 hat keinen Kopf-MAC: erst das erste Stück zeigt, ob das Passwort stimmt.
            if (!strict) next()
        }

        private fun next(): Boolean {
            if (finished) return false
            val len = source.readIntOr(BackupException.Reason.TRUNCATED)
            val maxLen = chunkSize + TAG + if (strict) 0 else 64
            if (len !in TAG..maxLen) throw BackupException(BackupException.Reason.CORRUPT)
            val flag = source.readUnsignedByteOr(BackupException.Reason.TRUNCATED)
            if (flag > 1) throw BackupException(BackupException.Reason.CORRUPT)
            // Alle außer dem letzten Stück sind voll – sonst wurde etwas herausgeschnitten.
            if (strict && flag == 0 && len != chunkSize + TAG) throw BackupException(BackupException.Reason.CORRUPT)
            val sealed = ByteArray(len)
            source.readFullyOr(sealed, BackupException.Reason.TRUNCATED)
            chunk = try {
                cipher.open(flag, sealed)
            } catch (e: CryptoException) {
                val reason = if (!strict && index == 0L) BackupException.Reason.WRONG_PASSWORD else BackupException.Reason.CORRUPT
                throw BackupException(reason, cause = e)
            }
            index++
            pos = 0
            if (flag == 1) {
                finished = true
                // Nach dem letzten Stück darf nichts mehr kommen.
                if (source.read() != -1) throw BackupException(BackupException.Reason.CORRUPT)
            }
            return true
        }

        override fun read(): Int {
            while (pos >= chunk.size) if (!next()) return -1
            return chunk[pos++].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (pos >= chunk.size) if (!next()) return -1
            val n = minOf(len, chunk.size - pos)
            System.arraycopy(chunk, pos, b, off, n)
            pos += n
            return n
        }

        override fun available(): Int = chunk.size - pos

        override fun close() = source.close()
    }

    /**
     * ChaCha20-Poly1305 ([ChunkAead]) mit Zähler-Nonce (4 Nullbytes ‖ u64 little-endian, wie
     * Noise). [key] wird kopiert; der Aufrufer kann ihn danach löschen.
     */
    private class ChunkCipher(key: ByteArray) {
        private val aead = ChunkAead.create(key)
        private val nonce = ByteArray(12)
        private var counter = 0L

        private fun nextNonce(): ByteArray {
            var c = counter
            for (i in 4 until 12) {
                nonce[i] = (c and 0xff).toByte()
                c = c ushr 8
            }
            return nonce
        }

        /**
         * Verschlüsselt [len] Byte aus [plain]. Mit [prefix] > 0 bleiben vorn so viele Byte frei,
         * die [header] (Größe des Chiffretexts, Ausgabe) füllt – so geht das Stück in einem Stück raus.
         */
        fun seal(flag: Int, plain: ByteArray, len: Int, prefix: Int = 0, header: (Int, ByteArray) -> Unit = { _, _ -> }): ByteArray {
            val sealedSize = len + TAG
            val out = ByteArray(prefix + sealedSize)
            val n = aead.seal(nextNonce(), byteArrayOf(flag.toByte()), plain, len, out, prefix)
            counter++
            check(n == sealedSize) { "Chiffretext $n statt $sealedSize Byte" }
            header(sealedSize, out)
            return out
        }

        fun open(flag: Int, sealed: ByteArray): ByteArray {
            val plain = aead.open(nextNonce(), byteArrayOf(flag.toByte()), sealed)
            counter++
            return plain
        }
    }

    /** HKDF-SHA256 (RFC 5869) mit zwei Ausgaben zu je 32 Byte: Kopf- und Datenschlüssel. */
    private fun fileKeys(shared: ByteArray, ephemeral: ByteArray, recipient: ByteArray): Pair<ByteArray, ByteArray> {
        val prk = Crypto.hmacSha256(ephemeral + recipient, shared)
        shared.fill(0)
        val keys = Crypto.hmacSha256(prk, HEADER_LABEL, ONE) to Crypto.hmacSha256(prk, DATA_LABEL, ONE)
        prk.fill(0)
        return keys
    }

    private fun argon2id(password: ByteArray, salt: ByteArray, kdf: KdfParams, wipeInput: Boolean): ByteArray {
        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt)
            .withMemoryAsKB(kdf.memoryKib)
            .withIterations(kdf.iterations)
            .withParallelism(kdf.parallelism)
            .build()
        val out = ByteArray(32)
        try {
            Argon2BytesGenerator().apply { init(params) }.generateBytes(password, out)
        } finally {
            if (wipeInput) password.fill(0)
        }
        return out
    }

    /** Gleiches Passwort, gleiche Bytes – egal, ob die Tastatur „ä“ als ein oder zwei Zeichen liefert. */
    private fun nfcUtf8(password: CharArray): ByteArray =
        Normalizer.normalize(java.nio.CharBuffer.wrap(password), Normalizer.Form.NFC).toByteArray(Charsets.UTF_8)

    private fun DataInputStream.readFullyOr(target: ByteArray, reason: BackupException.Reason, offset: Int = 0) {
        try {
            readFully(target, offset, target.size - offset)
        } catch (e: EOFException) {
            throw BackupException(reason, cause = e)
        }
    }

    private fun DataInputStream.readIntOr(reason: BackupException.Reason): Int = try {
        readInt()
    } catch (e: EOFException) {
        throw BackupException(reason, cause = e)
    }

    private fun DataInputStream.readUnsignedByteOr(reason: BackupException.Reason): Int = try {
        readUnsignedByte()
    } catch (e: EOFException) {
        throw BackupException(reason, cause = e)
    }
}

/** Kosten von Argon2id; sie stehen im Kopf und lassen sich so später erhöhen. */
data class KdfParams(val memoryKib: Int, val iterations: Int, val parallelism: Int) {
    /** Schutz vor Dateien, die das Gerät mit absurden Kosten lahmlegen wollen. */
    fun isSane(): Boolean = memoryKib in MIN_MEMORY_KIB..MAX_MEMORY_KIB && iterations in 1..MAX_ITERATIONS && parallelism in 1..MAX_PARALLELISM

    companion object {
        /** 64 MiB und 3 Durchläufe (RFC 9106, zweite Empfehlung): auf dem Handy 1–3 Sekunden. */
        val DEFAULT = KdfParams(memoryKib = 64 * 1024, iterations = 3, parallelism = 1)
        const val MIN_MEMORY_KIB = 8 * 1024
        const val MAX_MEMORY_KIB = 256 * 1024
        const val MAX_ITERATIONS = 20
        const val MAX_PARALLELISM = 8
    }
}

/**
 * Öffentlicher Teil des Backup-Schlüssels mit Salz und Kosten – genug zum Verschlüsseln, nicht
 * zum Öffnen. Das bewahrt MeshUp für automatische Backups auf, nie das Passwort selbst.
 */
class BackupRecipient(val publicKey: ByteArray, val salt: ByteArray, val kdf: KdfParams) {
    init {
        require(publicKey.size == 32 && salt.size == 16) { "Backup-Schlüssel ungültig" }
    }

    /**
     * Zum Aufbewahren, 58 Byte (Zahlen Big Endian): Version 1 | Schlüssel 32 | Salz 16 |
     * Speicher u32 | Durchläufe u32 | Parallelität u8.
     */
    fun encode(): ByteArray = ByteBuffer.allocate(ENCODED_SIZE)
        .put(ENCODED_VERSION.toByte())
        .put(publicKey)
        .put(salt)
        .putInt(kdf.memoryKib)
        .putInt(kdf.iterations)
        .put(kdf.parallelism.toByte())
        .array()

    companion object {
        const val ENCODED_SIZE = 58
        private const val ENCODED_VERSION = 1

        /** Gegenstück zu [encode]; null bei fremden oder unsinnigen Daten. */
        fun decode(bytes: ByteArray): BackupRecipient? {
            if (bytes.size != ENCODED_SIZE || bytes[0].toInt() != ENCODED_VERSION) return null
            val buf = ByteBuffer.wrap(bytes, 1, ENCODED_SIZE - 1)
            val key = ByteArray(32).also { buf.get(it) }
            val salt = ByteArray(16).also { buf.get(it) }
            val kdf = KdfParams(buf.int, buf.int, buf.get().toInt() and 0xff)
            return if (kdf.isSane()) BackupRecipient(key, salt, kdf) else null
        }
    }
}

/** Warum sich ein Backup nicht öffnen lässt; der Text kommt aus den Ressourcen. */
class BackupException(val reason: Reason, message: String? = null, cause: Throwable? = null) : IOException(message ?: reason.name, cause) {
    enum class Reason {
        /** Keine MeshUp-Backup-Datei. */
        NOT_A_BACKUP,

        /** Aus einer neueren MeshUp-Version. */
        NEWER_VERSION,

        /** Kopf mit unsinnigen Werten. */
        INVALID,
        WRONG_PASSWORD,

        /** Inhalt verändert oder beschädigt. */
        CORRUPT,

        /** Abgeschnitten, z. B. nicht ganz kopiert. */
        TRUNCATED,

        /** Archiv ohne Manifest, Schlüssel oder Datenbank. */
        INCOMPLETE,

        /** Gehört nicht zusammen (Schlüssel und Manifest). */
        KEY_MISMATCH,

        /** Datenbank aus einer neueren MeshUp-Version. */
        NEWER_DATABASE,

        /** Kein Platz zum Auspacken. */
        NO_SPACE,
    }
}
