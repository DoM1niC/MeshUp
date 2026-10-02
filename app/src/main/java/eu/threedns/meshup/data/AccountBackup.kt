package eu.threedns.meshup.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.R
import eu.threedns.meshup.crypto.CipherState
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Konto übertragen: alles, was dieses Gerät ausmacht – Schlüssel, Pseudonyme, Datenbank
 * (Chats, Kontakte, Gruppen), Einstellungen und auf Wunsch Fotos, Videos und Dateien – als eine
 * passwortgeschützte Datei.
 *
 * Format: `MESHUPKB` | Version | Argon2id-Parameter und Salz | danach ZIP-Daten in Stücken zu
 * 64 KiB, jedes als `u32-Länge | Flag | Chiffretext` mit ChaCha20-Poly1305 (Zähler-Nonce,
 * AD = Flag, 1 = letztes Stück). Ein abgeschnittenes oder verändertes Backup fällt auf.
 *
 * Wiederherstellen geschieht in zwei Schritten: Die Datei wird entschlüsselt und für dieses
 * Gerät vorbereitet (Schlüssel neu im Keystore versiegelt, Pfade angepasst), danach startet die
 * App neu und [applyPending] tauscht die Dateien aus, bevor irgendetwas die Datenbank öffnet.
 */
object AccountBackup {
    private val MAGIC = "MESHUPKB".toByteArray()
    private const val VERSION = 1
    private const val CHUNK = 64 * 1024
    private const val MAX_CHUNK = CHUNK + 64
    private const val ARGON_MEMORY_KIB = 64 * 1024
    private const val ARGON_ITERATIONS = 3
    private const val ARGON_PARALLELISM = 1
    private const val DB_NAME = "meshup.db"
    private const val DATASTORE = "datastore/settings.preferences_pb"
    const val EXTENSION = "meshup"
    const val MIN_PASSWORD = 8

    /** Immer dabei (klein): Profilbilder und Banner. */
    private val PROFILE_DIRS = listOf("avatars", "banners", "wallpaper")

    /** Nur mit „Medien mitnehmen“: Fotos, Sprachnachrichten, große Dateien und Videos. */
    private val MEDIA_DIRS = listOf("media", "voice", "files")

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    data class Manifest(
        val format: Int,
        val createdAt: Long,
        val publicKey: String,
        val name: String,
        val filesDir: String,
        val media: Boolean,
        val dbVersion: Int,
    )

    @Serializable
    private data class Pseudonym(val key: String, val privateKey: String)

    class WrongPasswordException : IOException(Strings.get(R.string.data_backup_wrong_password))

    // ---------------------------------------------------------------- Export

    /** Ungefähre Größe des Backups in Bytes (vor Kompression). */
    fun estimateSize(context: Context, includeMedia: Boolean): Long {
        val dirs = PROFILE_DIRS + if (includeMedia) MEDIA_DIRS else emptyList()
        val db = context.getDatabasePath(DB_NAME)
        return dirs.sumOf { File(context.filesDir, it).walkTopDown().filter { f -> f.isFile }.sumOf { f -> f.length() } } +
            db.length() + File(db.path + "-wal").length()
    }

    suspend fun export(
        container: AppContainer,
        out: OutputStream,
        password: CharArray,
        includeMedia: Boolean,
        onProgress: (Float) -> Unit,
    ): Long = withContext(Dispatchers.IO) {
        val context = container.app
        val snapshot = File(context.cacheDir, "backup-db").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            snapshotDatabase(context, snapshot)
            val pseudonyms = container.db.identities().all().mapNotNull { e ->
                runCatching { Pseudonym(e.key, container.identityStore.decrypt(e.sealedPrivateKey).toHex()) }.getOrNull()
            }
            val profile = container.settings.profile.value
            val manifest = Manifest(
                format = VERSION,
                createdAt = System.currentTimeMillis(),
                publicKey = container.myKey,
                name = profile.name,
                filesDir = context.filesDir.absolutePath,
                media = includeMedia,
                dbVersion = eu.threedns.meshup.data.db.DB_VERSION,
            )
            val dirs = PROFILE_DIRS + if (includeMedia) MEDIA_DIRS else emptyList()
            val mediaFiles = dirs.flatMap { dir ->
                val root = File(context.filesDir, dir)
                root.walkTopDown().filter { it.isFile }.map { "files/$dir/" + it.relativeTo(root).path to it }.toList()
            }
            val dbFiles = snapshot.listFiles().orEmpty().map { "db/${it.name}" to it }
            val datastore = File(context.filesDir, DATASTORE)
            val total = (mediaFiles + dbFiles).sumOf { it.second.length() } + datastore.length() + 1
            var done = 0L

            val counting = CountingOutputStream(EncryptingOutputStream(out, password)) { written ->
                done = written
                onProgress((done.toFloat() / total).coerceIn(0f, 0.99f))
            }
            ZipOutputStream(counting).use { zip ->
                zip.setLevel(Deflater.BEST_SPEED)
                zip.putEntry("manifest.json", json.encodeToString(Manifest.serializer(), manifest).toByteArray())
                zip.putEntry("keys/identity.key", container.identity.privateKey)
                zip.putEntry("keys/pseudonyms.json", json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Pseudonym.serializer()), pseudonyms).toByteArray())
                if (datastore.exists()) zip.putFile(DATASTORE, datastore)
                dbFiles.forEach { (name, file) -> zip.putFile(name, file) }
                // Medien sind schon komprimiert (JPEG, MP4, Opus) – nicht noch einmal packen.
                zip.setLevel(Deflater.NO_COMPRESSION)
                mediaFiles.forEach { (name, file) -> zip.putFile(name, file) }
            }
            onProgress(1f)
            done
        } finally {
            snapshot.deleteRecursively()
        }
    }

    /**
     * Konsistente Kopie der Datenbank im laufenden Betrieb: unter einer Schreibsperre die Datei
     * samt WAL kopieren. Andere Schreiber warten so lange; Lesen geht weiter.
     */
    private fun snapshotDatabase(context: Context, target: File) {
        val dbFile = context.getDatabasePath(DB_NAME)
        val db = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            runCatching { db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() } }
            db.beginTransactionNonExclusive()
            try {
                dbFile.copyTo(File(target, DB_NAME), overwrite = true)
                val wal = File(dbFile.path + "-wal")
                if (wal.exists() && wal.length() > 0) wal.copyTo(File(target, "$DB_NAME-wal"), overwrite = true)
            } finally {
                db.endTransaction()
            }
        } finally {
            db.close()
        }
    }

    private fun ZipOutputStream.putEntry(name: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(name))
        write(bytes)
        closeEntry()
    }

    private fun ZipOutputStream.putFile(name: String, file: File) {
        putNextEntry(ZipEntry(name).apply { time = file.lastModified() })
        file.inputStream().use { it.copyTo(this, 64 * 1024) }
        closeEntry()
    }

    // ---------------------------------------------------------------- Wiederherstellen

    private fun staging(context: Context) = File(context.filesDir.parentFile, "import_staging")

    /**
     * Entschlüsselt die Datei und bereitet alles für dieses Gerät vor. Danach muss die App neu
     * starten ([applyPending] übernimmt den Rest). Liefert das Manifest des Kontos.
     */
    suspend fun stageImport(container: AppContainer, input: InputStream, password: CharArray, onProgress: (Long) -> Unit): Manifest =
        withContext(Dispatchers.IO) {
            val context = container.app
            val dir = staging(context).apply {
                deleteRecursively()
                mkdirs()
            }
            try {
                var manifest: Manifest? = null
                var identity: ByteArray? = null
                var pseudonyms: List<Pseudonym> = emptyList()
                var read = 0L
                ZipInputStream(DecryptingInputStream(input, password)).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        val name = entry.name
                        // Keine Pfade außerhalb des Zielordners (Zip-Slip).
                        if (name.contains("..") || name.startsWith("/")) throw IOException(Strings.get(R.string.data_backup_invalid_entry, name))
                        when {
                            name == "manifest.json" -> manifest = json.decodeFromString(Manifest.serializer(), zip.readBytes().decodeToString())
                            name == "keys/identity.key" -> identity = zip.readBytes()
                            name == "keys/pseudonyms.json" ->
                                pseudonyms = json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(Pseudonym.serializer()), zip.readBytes().decodeToString())
                            name == DATASTORE || name.startsWith("db/") || name.startsWith("files/") -> {
                                val target = File(dir, name)
                                target.parentFile?.mkdirs()
                                target.outputStream().use { out ->
                                    val buf = ByteArray(64 * 1024)
                                    while (true) {
                                        val n = zip.read(buf)
                                        if (n < 0) break
                                        out.write(buf, 0, n)
                                        read += n
                                        onProgress(read)
                                    }
                                }
                            }
                        }
                    }
                }
                val m = manifest ?: throw IOException(Strings.get(R.string.data_backup_no_manifest))
                val key = identity ?: throw IOException(Strings.get(R.string.data_backup_no_key))
                if (m.format > VERSION) throw IOException(Strings.get(R.string.data_backup_newer_version))
                if (m.dbVersion > eu.threedns.meshup.data.db.DB_VERSION) throw IOException(Strings.get(R.string.data_backup_newer_version_update))
                if (KeyPair.fromPrivate(key).publicKey.toHex() != m.publicKey) throw IOException(Strings.get(R.string.data_backup_key_mismatch))
                val db = File(dir, "db/$DB_NAME")
                if (!db.exists()) throw IOException(Strings.get(R.string.data_backup_no_database))

                // Schlüssel mit dem Keystore dieses Geräts versiegeln.
                File(dir, "identity.bin").writeBytes(container.identityStore.encrypt(key))
                val sql = SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READWRITE)
                try {
                    for (p in pseudonyms) {
                        sql.execSQL("UPDATE identities SET sealedPrivateKey = ? WHERE `key` = ?", arrayOf(container.identityStore.encrypt(p.privateKey.hexToBytes()), p.key))
                    }
                    // Absolute Pfade auf diesen App-Ordner umschreiben (z. B. anderes Benutzerprofil).
                    val old = m.filesDir
                    val new = context.filesDir.absolutePath
                    if (old != new) {
                        for ((table, column) in PATH_COLUMNS) {
                            sql.execSQL("UPDATE $table SET $column = REPLACE($column, ?, ?) WHERE $column LIKE ?", arrayOf(old, new, "$old%"))
                        }
                    }
                    if (!m.media) {
                        // Ohne Medien zeigen die Nachrichten „nicht verfügbar“ statt toter Pfade.
                        sql.execSQL("UPDATE messages SET mediaPath = NULL, linkImagePath = NULL WHERE mediaPath IS NOT NULL OR linkImagePath IS NOT NULL")
                    }
                } finally {
                    sql.close()
                }
                File(dir, "READY").writeText(m.filesDir)
                m
            } catch (e: Exception) {
                dir.deleteRecursively()
                throw e
            }
        }

    private val PATH_COLUMNS = listOf(
        "contacts" to "avatarPath",
        "contacts" to "bannerPath",
        "conversations" to "avatarPath",
        "conversations" to "bannerPath",
        "messages" to "mediaPath",
        "messages" to "linkImagePath",
    )

    /**
     * Beim Start, bevor die Datenbank geöffnet wird: ein vorbereitetes Konto übernehmen.
     * Liefert den alten App-Ordner, wenn Pfade in den Einstellungen noch umzuschreiben sind.
     */
    fun applyPending(context: Context): String? {
        val dir = staging(context)
        val ready = File(dir, "READY")
        if (!ready.exists()) {
            if (dir.exists()) dir.deleteRecursively()
            return null
        }
        val oldFilesDir = ready.readText()
        val dbFile = context.getDatabasePath(DB_NAME)
        dbFile.parentFile?.mkdirs()
        listOf("", "-wal", "-shm", "-journal").forEach { File(dbFile.path + it).delete() }
        File(dir, "db").listFiles().orEmpty().forEach { it.copyTo(File(dbFile.parentFile, it.name), overwrite = true) }
        File(dir, DATASTORE).takeIf { it.exists() }?.let {
            val target = File(context.filesDir, DATASTORE)
            target.parentFile?.mkdirs()
            it.copyTo(target, overwrite = true)
        }
        File(dir, "identity.bin").copyTo(File(context.filesDir, "identity.bin"), overwrite = true)
        for (name in PROFILE_DIRS + MEDIA_DIRS) {
            val target = File(context.filesDir, name)
            target.deleteRecursively()
            val staged = File(dir, "files/$name")
            if (staged.exists() && !staged.renameTo(target)) staged.copyRecursively(target, overwrite = true)
        }
        dir.deleteRecursively()
        // Das neue Gerät hat noch keine Berechtigungen (Bluetooth, WLAN, Benachrichtigungen):
        // nach dem Start den letzten Schritt der Einrichtung zeigen.
        File(context.filesDir, RESTORED_FLAG).writeText("1")
        return oldFilesDir.takeIf { it != context.filesDir.absolutePath }
    }

    const val RESTORED_FLAG = "restored.flag"

    /** Gerade wiederhergestellt? Dann fehlen auf diesem Gerät noch die Berechtigungen. */
    fun needsPermissions(context: Context) = File(context.filesDir, RESTORED_FLAG).exists()

    fun permissionsDone(context: Context) {
        File(context.filesDir, RESTORED_FLAG).delete()
    }

    // ---------------------------------------------------------------- Verschlüsselung

    private fun deriveKey(password: CharArray, salt: ByteArray, memory: Int, iterations: Int, parallelism: Int): ByteArray {
        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withSalt(salt)
            .withMemoryAsKB(memory)
            .withIterations(iterations)
            .withParallelism(parallelism)
            .build()
        val out = ByteArray(32)
        Argon2BytesGenerator().apply { init(params) }.generateBytes(password, out)
        return out
    }

    /** Puffert in Stücke zu 64 KiB und verschlüsselt jedes; close() schreibt das letzte. */
    private class EncryptingOutputStream(out: OutputStream, password: CharArray) : OutputStream() {
        private val sink = DataOutputStream(out)
        private val buffer = ByteArray(CHUNK)
        private var size = 0
        private val cipher: CipherState
        private var closed = false

        init {
            val salt = Crypto.randomBytes(16)
            cipher = CipherState(deriveKey(password, salt, ARGON_MEMORY_KIB, ARGON_ITERATIONS, ARGON_PARALLELISM))
            sink.write(MAGIC)
            sink.writeByte(VERSION)
            sink.writeInt(ARGON_MEMORY_KIB)
            sink.writeInt(ARGON_ITERATIONS)
            sink.writeByte(ARGON_PARALLELISM)
            sink.write(salt)
        }

        override fun write(b: Int) {
            if (size == CHUNK) flushChunk(last = false)
            buffer[size++] = b.toByte()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var remaining = len
            while (remaining > 0) {
                if (size == CHUNK) flushChunk(last = false)
                val n = minOf(remaining, CHUNK - size)
                System.arraycopy(b, o, buffer, size, n)
                size += n
                o += n
                remaining -= n
            }
        }

        private fun flushChunk(last: Boolean) {
            val flag = if (last) 1 else 0
            val sealed = cipher.encryptWithAd(byteArrayOf(flag.toByte()), buffer.copyOf(size))
            sink.writeInt(sealed.size)
            sink.writeByte(flag)
            sink.write(sealed)
            size = 0
        }

        override fun flush() = sink.flush()

        override fun close() {
            if (closed) return
            closed = true
            flushChunk(last = true)
            sink.flush()
            sink.close()
        }
    }

    private class DecryptingInputStream(input: InputStream, password: CharArray) : InputStream() {
        private val source = DataInputStream(input)
        private val cipher: CipherState
        private var chunk = ByteArray(0)
        private var pos = 0
        private var finished = false

        init {
            val magic = ByteArray(MAGIC.size)
            runCatching { source.readFully(magic) }.onFailure { throw WrongPasswordException() }
            if (!magic.contentEquals(MAGIC)) throw IOException(Strings.get(R.string.data_backup_not_account_file))
            val version = source.readUnsignedByte()
            if (version > VERSION) throw IOException(Strings.get(R.string.data_backup_newer_version))
            val memory = source.readInt()
            val iterations = source.readInt()
            val parallelism = source.readUnsignedByte()
            if (memory !in 8 * 1024..1024 * 1024 || iterations !in 1..20 || parallelism !in 1..8) throw IOException(Strings.get(R.string.data_backup_invalid_file))
            val salt = ByteArray(16).also { source.readFully(it) }
            cipher = CipherState(deriveKey(password, salt, memory, iterations, parallelism))
            if (!next()) throw IOException(Strings.get(R.string.data_backup_incomplete))
        }

        /** Nächstes Stück lesen; false am Ende. */
        private fun next(): Boolean {
            if (finished) return false
            val len = try {
                source.readInt()
            } catch (e: java.io.EOFException) {
                throw IOException(Strings.get(R.string.data_backup_truncated))
            }
            if (len !in 16..MAX_CHUNK) throw IOException(Strings.get(R.string.data_backup_invalid_file))
            val flag = source.readUnsignedByte()
            val sealed = ByteArray(len).also { source.readFully(it) }
            chunk = try {
                cipher.decryptWithAd(byteArrayOf(flag.toByte()), sealed)
            } catch (e: Exception) {
                throw WrongPasswordException()
            }
            pos = 0
            if (flag == 1) finished = true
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

        override fun close() = source.close()
    }

    private class CountingOutputStream(private val out: OutputStream, private val onCount: (Long) -> Unit) : OutputStream() {
        private var count = 0L
        private var reported = 0L

        override fun write(b: Int) {
            out.write(b)
            add(1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            add(len.toLong())
        }

        private fun add(n: Long) {
            count += n
            if (count - reported > 256 * 1024) {
                reported = count
                onCount(count)
            }
        }

        override fun flush() = out.flush()
        override fun close() = out.close()
    }
}
