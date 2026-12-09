package eu.threedns.meshup.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.util.Log
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.BuildConfig
import eu.threedns.meshup.R
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.Feeds
import eu.threedns.meshup.data.IdentityStore
import eu.threedns.meshup.data.db.DB_VERSION
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.util.Strings
import eu.threedns.meshup.util.Trash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext

/**
 * Was ein Konto ausmacht, als eine Datei: Schlüssel und Pseudonyme, Einstellungen, Datenbank
 * (Chats, Kontakte, Gruppen) und die Mediendateien – als ZIP im verschlüsselten Container
 * ([BackupFormat]). Dasselbe Format für Backups und die Kontoübertragung.
 *
 * ZIP-Einträge (Archivformat 2; Format 1 = Kontoübertragung bis Oktober 2026, gleiche Einträge,
 * kleineres Manifest):
 * ```
 * manifest.json                      [Manifest], immer zuerst
 * keys/identity.key                  privater X25519-Schlüssel (32 Byte)
 * keys/pseudonyms.json               Pseudonyme mit privatem Schlüssel (hex)
 * datastore/settings.preferences_pb  Einstellungen und Profil (DataStore)
 * db/meshup.db                       Schnappschuss der Datenbank (VACUUM INTO; Android 10: Kopie samt -wal)
 * files/feed-seen, files/feed-follow-policy   kleine Zustände des Feeds ([STATE_FILES]; seit November 2026)
 * files/<Ordner>/…                   Profil- und Gruppenbilder, Hintergrund, Fotos, Sprachnachrichten,
 *                                    Dokumente und Videos (Videos auf Wunsch nicht)
 * ```
 * Der Feed (docs/feeds.md) steckt damit ganz im Backup: Beiträge, Kommentare, Reaktionen und wer wem folgt in der Datenbank,
 * Fotos, Vorschau- und Linkbilder unter files/media, Videos, GIFs und Fotos in hoher Qualität als P2P-Dateien unter files/files
 * (Videos auf Wunsch nicht – wie in Chats), Stimmen an Umfragen (feed_votes) und geplante Beiträge (feed_scheduled, ihre Kopien
 * unter files/scheduled). Die Zustandsdateien sind neue Einträge im selben Archivformat: Ältere Versionen überspringen sie.
 * Wiederherstellen geht in zwei Schritten: [stageImport] entschlüsselt in einen eigenen Ordner neben
 * den App-Daten und bereitet alles für dieses Gerät vor (Schlüssel neu im Keystore versiegelt, Pfade
 * angepasst, Fehlendes markiert). Nach dem Neustart tauscht [applyPending] die Daten aus, bevor
 * irgendetwas die Datenbank öffnet – nur durch Umbenennen im selben Dateisystem und mit Journal:
 * Bricht der Tausch mittendrin ab, führt ihn der nächste Start zu Ende.
 */
object AccountBackup {
    /** Archivformat (Inhalt des Containers). */
    const val FORMAT = 2
    internal const val DB_NAME = "meshup.db"
    private const val DATASTORE = "datastore/settings.preferences_pb"
    const val EXTENSION = BackupNames.EXTENSION

    private const val TAG = "AccountBackup"
    internal const val BUFFER = 64 * 1024

    /** Puffer zur Backup-Datei: wenige große Zugriffe – über SAF/FUSE kostet jeder einzelne. */
    internal const val IO_BUFFER = 1024 * 1024

    /**
     * Immer dabei (klein): Profilbilder, Banner, Chat-Hintergrund, geteilte Kontakte und Termine (Karten), die eigenen Sticker
     * (Favoriten, Pakete, zuletzt benutzt – data.StickerStore; je Sticker höchstens 100 KiB, animiert 500 KiB) und die Bilder
     * eigener Emoji der Netze (data.CustomEmojis, je Bild höchstens 256 KiB, nach Inhalt nur einmal).
     */
    private val PROFILE_DIRS = listOf("avatars", "banners", "wallpaper", "cards", "stickers", "emoji")

    /**
     * Mit Medien: Fotos, Sprachnachrichten, große Dateien und Videos – und die Kopien geplanter Fotos, Videos und Dateien
     * (data.ScheduledFiles), sonst stünden sie nach dem Wiederherstellen ohne ihre Dateien in der Liste.
     */
    private val MEDIA_DIRS = listOf("media", "voice", "files", "scheduled")

    /**
     * Kleine Zustände, die als einzelne Dateien direkt im App-Ordner liegen (MediaFiles.stateFile) und zum Konto gehören: bis
     * wann der Feed angesehen ist und wer mir folgen darf (data.FeedRepository). Im Archiv als `files/<Name>`; auch in der
     * Kopplungsdatei (devices.PairingArchive).
     */
    internal val STATE_FILES = listOf("feed-seen", "feed-follow-policy", "feed-settings", "feed-draft")

    /**
     * Frühere Zustandsdateien, die nur noch beim Wiederherstellen eines älteren Backups angenommen werden: „feed-scheduled“
     * (geplante Text-Beiträge) – heute die Tabelle feed_scheduled in der Datenbank, ihre Fotos und Videos unter `scheduled/`
     * ([MEDIA_DIRS]). data.FeedRepository übernimmt die Datei beim nächsten Start in die Tabelle. Nie in der Kopplungsdatei:
     * Geplantes bleibt auf dem Gerät, das es postet.
     */
    internal val LEGACY_STATE_FILES = listOf("feed-scheduled")

    internal val json = Json { ignoreUnknownKeys = true }

    @Serializable
    data class Manifest(
        val format: Int,
        val createdAt: Long,
        val publicKey: String,
        val name: String,
        /** App-Ordner beim Export – absolute Pfade in der Datenbank beginnen damit. */
        val filesDir: String,
        /** Fotos, Sprachnachrichten und Dateien dabei. */
        val media: Boolean,
        val dbVersion: Int,
        /** Videos dabei (ab Format 2). */
        val videos: Boolean = media,
        /** Klartext-Byte der Dateien (ab Format 2) – zum Prüfen des freien Speichers. */
        val bytes: Long = 0,
        val appVersion: String = "",
        /**
         * Mehrgeräte: Backup eines Zweitgeräts – ohne Kontoschlüssel (keys/identity.key fehlt), [device] = sein
         * Geräteschlüssel. Wiederherstellen lässt es sich so nicht; das Gerät wird neu gekoppelt.
         */
        val secondary: Boolean = false,
        val device: String = "",
        /** Nur im Bereitstellungsordner: „pair“ = Daten vom Hauptgerät beim Koppeln (siehe devices.PairingArchive). */
        val mode: String = "",
    )

    /** Was mitkommt: [media] = Fotos, Sprachnachrichten, Dateien; [videos] nur mit [media]. */
    data class Options(val media: Boolean = true, val videos: Boolean = true)

    /** Ungefähre Größe der Backup-Datei ([BackupSize]); [videos] ist darin enthalten. */
    data class SizeEstimate(val total: Long, val videos: Long) {
        val withoutVideos: Long get() = total - videos
    }

    @Serializable
    private data class Pseudonym(val key: String, val privateKey: String)

    // ---------------------------------------------------------------- Export

    /**
     * Ungefähre Größe der Backup-Datei bzw. Kontoübertragung in Bytes: Medien, wie sie sind, die Datenbank so,
     * wie sie sich packen lässt (Stichproben, [BackupSize]) – früher zählte sie unkomprimiert und die Schätzung
     * lag deutlich zu hoch.
     */
    fun estimateSize(context: Context, includeMedia: Boolean): Long {
        val dirs = PROFILE_DIRS + if (includeMedia) MEDIA_DIRS else emptyList()
        var bytes = 0L
        var count = 0
        var names = 0L
        for (dir in dirs) {
            val root = File(context.filesDir, dir)
            root.walkTopDown().filter { it.isFile }.forEach {
                bytes += it.length()
                count++
                names += "files/$dir/".length + it.relativeTo(root).path.length
            }
        }
        val ratio = runCatching { BackupSize.compressionRatio(BackupSize.samplesOf(context.getDatabasePath(DB_NAME))) }
            .getOrDefault(BackupSize.DEFAULT_DB_RATIO)
        // Einstellungen, Schlüssel, Pseudonyme und Manifest: wenige KB.
        val small = File(context.filesDir, DATASTORE).length() + 4096
        return BackupSize.estimate(bytes, count, names, databaseSize(context), ratio, small)
    }

    /**
     * Inhalt der Datenbank (benutzte Seiten) – etwa so groß wird der Schnappschuss, bevor er
     * gepackt wird. Datei und WAL zusammen wären zu viel: das WAL hält Seiten oft mehrfach.
     */
    private fun databaseSize(context: Context): Long {
        val dbFile = context.getDatabasePath(DB_NAME)
        if (!dbFile.exists()) return 0
        return runCatching {
            SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING).use { db ->
                fun pragma(name: String): Long = db.rawQuery("PRAGMA $name", null).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
                (pragma("page_count") - pragma("freelist_count")) * pragma("page_size")
            }
        }.getOrElse { dbFile.length() + File(dbFile.path + "-wal").length() }
    }

    /** Größe mit allen Medien und wie viel davon Videos sind. */
    suspend fun estimate(container: AppContainer): SizeEstimate = withContext(Dispatchers.IO) {
        val videos = container.db.files().videoPaths().sumOf { File(it).length() }
        SizeEstimate(estimateSize(container.app, includeMedia = true), videos)
    }

    /** Kontoübertragung: mit eigenem Passwort, ohne den gespeicherten Backup-Schlüssel. */
    suspend fun export(container: AppContainer, out: OutputStream, password: CharArray, includeMedia: Boolean, onProgress: (Float) -> Unit): Long {
        val recipient = withContext(Dispatchers.Default) { BackupFormat.recipientFor(password) }
        return export(container, out, recipient, Options(media = includeMedia, videos = includeMedia), onProgress)
    }

    /**
     * Schreibt das Konto verschlüsselt für [recipient] nach [out] und schließt [out]. Liefert die
     * Größe der Datei. Bei Fehler oder Abbruch fehlt das letzte Stück: die Datei ist als
     * unvollständig erkennbar (der Aufrufer löscht sie).
     */
    suspend fun export(
        container: AppContainer,
        out: OutputStream,
        recipient: BackupRecipient,
        options: Options,
        onProgress: (Float) -> Unit,
    ): Long = withContext(Dispatchers.IO) {
        val context = container.app
        // Eigener Ordner je Export: Backup (BackupManager) und Kontoübertragung können gleichzeitig laufen – im selben Ordner
        // löschte der eine dem anderen den Schnappschuss weg, und dessen Archiv entstünde ohne Datenbank.
        val snapshot = snapshotDir(context.cacheDir)
        try {
            val dbFiles = snapshotDatabase(context, snapshot).map { "db/${it.name}" to it }
            val pseudonyms = container.db.identities().all().mapNotNull { e ->
                runCatching { Pseudonym(e.key, container.identityStore.decrypt(e.sealedPrivateKey).toHex()) }
                    .onFailure { Log.w(TAG, "Pseudonym ${e.key.take(8)} nicht lesbar", it) }
                    .getOrNull()
            }
            val skip = if (options.media && !options.videos) container.db.files().videoPaths().toSet() else emptySet()
            val dirs = PROFILE_DIRS + if (options.media) MEDIA_DIRS else emptyList()
            val mediaFiles = dirs.flatMap { dir ->
                val root = File(context.filesDir, dir)
                root.walkTopDown().filter { it.isFile && it.absolutePath !in skip }.map { "files/$dir/" + it.relativeTo(root).path to it }.toList()
            }
            val datastore = File(context.filesDir, DATASTORE)
            val stateFiles = STATE_FILES.map { "files/$it" to File(context.filesDir, it) }.filter { it.second.isFile }
            val total = (mediaFiles + dbFiles + stateFiles).sumOf { it.second.length() } + datastore.length()
            val manifest = Manifest(
                format = FORMAT,
                createdAt = System.currentTimeMillis(),
                publicKey = container.myKey,
                name = container.settings.profile.value.name,
                filesDir = context.filesDir.absolutePath,
                media = options.media,
                dbVersion = DB_VERSION,
                videos = options.media && options.videos,
                bytes = total,
                appVersion = BuildConfig.VERSION_NAME,
                secondary = BackupKeys.secondary(container.local),
                device = BackupKeys.device(container.local),
            )
            var done = 0L
            var reported = 0L
            val count: (Int) -> Unit = { n ->
                done += n
                if (done - reported > 256 * 1024) {
                    reported = done
                    onProgress((done.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 0.99f))
                }
            }
            val writer = BackupFormat.writer(BufferedOutputStream(out, IO_BUFFER), recipient)
            ZipOutputStream(writer).use { zip ->
                zip.setLevel(Deflater.BEST_SPEED)
                zip.putEntry("manifest.json", json.encodeToString(Manifest.serializer(), manifest).toByteArray())
                // Den Kontoschlüssel hat nur das Hauptgerät; ein Zweitgerät sichert ohne ihn (Entscheidung 12).
                BackupKeys.accountKey(container.local)?.let { zip.putEntry(BackupKeys.ENTRY, it) }
                zip.putEntry("keys/pseudonyms.json", json.encodeToString(ListSerializer(Pseudonym.serializer()), pseudonyms).toByteArray())
                if (datastore.exists()) zip.putFile(DATASTORE, datastore, count)
                stateFiles.forEach { (name, file) -> zip.putFile(name, file, count) }
                // Ohne Datenbank ist das Archiv wertlos: abbrechen statt wie bei einem Medium zu überspringen.
                dbFiles.forEach { (name, file) -> zip.putFile(name, file, count, required = true) }
                // Medien sind schon komprimiert (JPEG, MP4, Opus) – nicht noch einmal packen.
                zip.setLevel(Deflater.NO_COMPRESSION)
                for ((name, file) in mediaFiles) {
                    coroutineContext.ensureActive()
                    zip.putFile(name, file, count)
                }
                zip.finish()
                // Erst jetzt ist das Backup vollständig.
                writer.finish()
            }
            onProgress(1f)
            writer.bytesWritten
        } finally {
            snapshot.deleteRecursively()
        }
    }

    /**
     * Konsistente Kopie der Datenbank im laufenden Betrieb. Ab Android 11 (SQLite ≥ 3.27) per
     * `VACUUM INTO`: eine kompakte Datei ohne WAL, Schreiber warten nicht. Android 10: unter einer
     * Schreibsperre Datei samt WAL kopieren; andere Schreiber warten so lange, Lesen geht weiter.
     */
    internal fun snapshotDatabase(context: Context, target: File): List<File> {
        val dbFile = context.getDatabasePath(DB_NAME)
        val copy = File(target, DB_NAME)
        // Mit WAL öffnen wie Room – sonst versucht Android, den Journal-Modus umzustellen.
        val db = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                db.execSQL("VACUUM INTO ?", arrayOf(copy.path))
                return listOf(copy)
            }
            runCatching { db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() } }
            db.beginTransactionNonExclusive()
            try {
                dbFile.copyTo(copy, overwrite = true)
                val wal = File(dbFile.path + "-wal")
                if (wal.exists() && wal.length() > 0) return listOf(copy, wal.copyTo(File(target, "$DB_NAME-wal"), overwrite = true))
            } finally {
                db.endTransaction()
            }
            return listOf(copy)
        } finally {
            db.close()
        }
    }

    internal fun ZipOutputStream.putEntry(name: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(name))
        write(bytes)
        closeEntry()
    }

    /**
     * Frischer Ordner unter cacheDir/backup-db für den Schnappschuss eines Exports. Reste früherer Exporte (Prozess mittendrin
     * beendet) kommen dabei weg, sobald sie älter als [SNAPSHOT_STALE_MS] sind – ein laufender Export hat seinen Schnappschuss
     * da längst geöffnet (die Datenbank steht im Archiv vor den Medien).
     */
    internal fun snapshotDir(cacheDir: File, now: Long = System.currentTimeMillis()): File {
        val root = File(cacheDir, "backup-db")
        root.listFiles()?.forEach { old ->
            val modified = old.lastModified()
            if (modified <= 0 || now - modified > SNAPSHOT_STALE_MS) old.deleteRecursively()
        }
        return File(root, java.util.UUID.randomUUID().toString()).apply { mkdirs() }
    }

    /** So alt muss ein fremder Schnappschuss-Ordner sein, bevor ein neuer Export ihn wegräumt. */
    internal const val SNAPSHOT_STALE_MS = 3600_000L

    /**
     * Eine Datei, die inzwischen gelöscht wurde (z. B. Nachricht weg), wird übersprungen – außer sie ist [required] (Datenbank):
     * Dann scheitert der Export.
     */
    internal suspend fun ZipOutputStream.putFile(name: String, file: File, count: (Int) -> Unit, required: Boolean = false) {
        val input = try {
            file.inputStream()
        } catch (e: IOException) {
            if (required) throw IOException("Backup unvollständig: $name fehlt", e)
            Log.w(TAG, "Übersprungen: $name (${e.message})")
            return
        }
        input.use {
            putNextEntry(ZipEntry(name).apply { time = file.lastModified() })
            val buf = ByteArray(BUFFER)
            var sinceCheck = 0
            while (true) {
                val n = it.read(buf)
                if (n < 0) break
                write(buf, 0, n)
                count(n)
                sinceCheck += n
                if (sinceCheck > 4 * 1024 * 1024) {
                    sinceCheck = 0
                    coroutineContext.ensureActive()
                }
            }
            closeEntry()
        }
    }

    // ---------------------------------------------------------------- Wiederherstellen

    /** Ordner fürs Wiederherstellen; neben den App-Daten, damit der Tausch nur umbenennt. */
    internal fun restoreDir(context: Context) = File(context.dataDir, "restore")

    /** Ordner der alten Kontoübertragung (bis Oktober 2026). */
    private fun legacyStaging(context: Context) = File(context.dataDir, "import_staging")

    /** Mehrgeräte: Dateien, die nur ein Zweitgerät hat (Geräteschlüssel; Liste und Einstellungen bis zum ersten Start). */
    private val PAIR_FILES = listOf(IdentityStore.DEVICE_FILE, PAIR_LIST_FILE, PAIR_SETTINGS_FILE)

    /**
     * Was beim Wiederherstellen ersetzt wird: Pfad im Bereitstellungsordner → Ziel. Was nicht bereitgestellt ist, fällt
     * weg – ein wiederhergestelltes Konto hat so nie den Geräteschlüssel eines früheren Zweitgeräts. Beim Koppeln
     * ([pair]) nur Datenbank, Bilder, Dateien der Nachrichten ([PAIR_DIRS]) und die des Zweitgeräts: Einstellungen und
     * Hintergrund bleiben, identity.bin fällt weg (das Gerät läuft danach mit device.bin).
     */
    private fun items(context: Context, pair: Boolean = false): List<Pair<String, File>> {
        val db = context.getDatabasePath(DB_NAME)
        val files = context.filesDir
        val dbFiles = listOf("", "-wal", "-shm", "-journal").map { "databases/$DB_NAME$it" to File(db.path + it) }
        val keys = (listOf(IdentityStore.IDENTITY_FILE) + PAIR_FILES).map { "files/$it" to File(files, it) }
        val state = STATE_FILES.map { "files/$it" to File(files, it) }
        if (pair) return dbFiles + keys + state + PAIR_DIRS.map { "files/$it" to File(files, it) }
        val legacy = LEGACY_STATE_FILES.map { "files/$it" to File(files, it) }
        return dbFiles + keys + state + legacy + ("files/$DATASTORE" to File(files, DATASTORE)) + (PROFILE_DIRS + MEDIA_DIRS).map { "files/$it" to File(files, it) }
    }

    /**
     * Beim Koppeln ersetzt: Profil- und Gruppenbilder, Vorschaubilder der Nachrichten, geteilte Kontakte und Termine
     * und – mit Fotos und Sprachnachrichten in voller Größe (Phase 5a) – diese samt als Original gesendeter Fotos.
     */
    private val PAIR_DIRS = listOf("avatars", "banners", "media", "cards", "voice", "files", "stickers", "emoji")

    /** Zweitgerät, bis zum ersten Start nach dem Koppeln: die neue Liste mit diesem Gerät (siehe devices.PairingArchive). */
    const val PAIR_LIST_FILE = "device_list.pending"

    /** Ebenso: Konto-Einstellungen des Hauptgeräts (data.AccountSettings als JSON). */
    const val PAIR_SETTINGS_FILE = "pair_settings.json"

    /**
     * Entschlüsselt die Datei und bereitet alles für dieses Gerät vor. Danach muss die App neu
     * starten ([applyPending] übernimmt den Rest). Liefert das Manifest des Kontos.
     * [onManifest] kommt, sobald Passwort und Manifest geprüft sind (Name, Größe für den
     * Fortschritt); [onProgress] bekommt die ausgepackten Bytes.
     */
    suspend fun stageImport(
        container: AppContainer,
        input: InputStream,
        password: CharArray,
        onManifest: (Manifest) -> Unit = {},
        onProgress: (Long) -> Unit,
    ): Manifest = stageImport(container, input, { it.decrypt(password) }, onManifest, onProgress)

    /**
     * Wie oben, entschlüsselt mit [decrypt] – beim Konto-Umzug (devices.MoveManager) mit dem privaten Geräteschlüssel dieses
     * Handys statt eines Passworts.
     */
    suspend fun stageImport(
        container: AppContainer,
        input: InputStream,
        decrypt: (BackupFormat.Sealed) -> InputStream,
        onManifest: (Manifest) -> Unit = {},
        onProgress: (Long) -> Unit,
    ): Manifest =
        withContext(Dispatchers.IO) {
            val context = container.app
            val base = restoreDir(context).apply { deleteRecursively() }
            val staged = File(base, "staged").apply { mkdirs() }
            try {
                val plain = decrypt(BackupFormat.open(BufferedInputStream(input, IO_BUFFER)))
                var manifest: Manifest? = null
                var identity: ByteArray? = null
                var pseudonyms: List<Pseudonym> = emptyList()
                var read = 0L
                ZipInputStream(plain).use { zip ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val entry = zip.nextEntry ?: break
                        val name = entry.name
                        if (entry.isDirectory) continue
                        when {
                            name == "manifest.json" -> manifest = json.decodeFromString(Manifest.serializer(), zip.readBytes().decodeToString()).also {
                                checkManifest(context, it)
                                onManifest(it)
                            }
                            name == BackupKeys.ENTRY -> identity = zip.readBytes()
                            name == "keys/pseudonyms.json" ->
                                pseudonyms = json.decodeFromString(ListSerializer(Pseudonym.serializer()), zip.readBytes().decodeToString())
                            name == DATASTORE -> zip.extract(target(staged, "files/$DATASTORE")) { read += it; onProgress(read) }
                            name == "db/$DB_NAME" || name == "db/$DB_NAME-wal" ->
                                zip.extract(target(staged, "databases/" + name.removePrefix("db/"))) { read += it; onProgress(read) }
                            name.startsWith("files/") && name.removePrefix("files/") in STATE_FILES + LEGACY_STATE_FILES ->
                                zip.extract(target(staged, name)) { read += it; onProgress(read) }
                            name.startsWith("files/") && name.removePrefix("files/").substringBefore('/') in PROFILE_DIRS + MEDIA_DIRS ->
                                zip.extract(target(staged, name)) { read += it; onProgress(read) }
                            // Unbekannte Einträge (neuere Version) überspringen.
                        }
                    }
                    // Bis zum Ende lesen: erst das letzte Stück beweist, dass nichts fehlt.
                    val buf = ByteArray(BUFFER)
                    while (plain.read(buf) >= 0) continue
                }
                val m = manifest ?: throw incomplete(R.string.data_backup_no_manifest)
                if (m.secondary && identity == null) throw incomplete(R.string.pair_backup_secondary)
                val key = identity ?: throw incomplete(R.string.data_backup_no_key)
                if (KeyPair.fromPrivate(key).publicKey.toHex() != m.publicKey) {
                    throw BackupException(BackupException.Reason.KEY_MISMATCH, Strings.get(R.string.data_backup_key_mismatch))
                }
                val db = File(staged, "databases/$DB_NAME")
                if (!db.exists()) throw incomplete(R.string.data_backup_no_database)

                // Schlüssel mit dem Keystore dieses Geräts versiegeln.
                File(staged, "files/identity.bin").apply { parentFile?.mkdirs() }.writeBytes(container.identityStore.encrypt(key))
                key.fill(0)
                prepareDatabase(context, db, m, pseudonyms.map { it.key to container.identityStore.encrypt(it.privateKey.hexToBytes()) }, File(staged, "files"))
                File(base, "manifest.json").writeText(json.encodeToString(Manifest.serializer(), m))
                // Mehrgeräte (Risiko R8): Dieses Gerät wird Hauptgerät des Kontos und signiert beim ersten Start eine neue Liste
                // über alles Bekannte hinaus – ein altes Hauptgerät erkennt daran, dass es ersetzt ist. War dieses Handy bisher
                // Zweitgerät desselben Kontos, fällt sein Geräteschlüssel dabei weg.
                val previous = container.local.takeIf { !it.isPrimary && it.accountId == m.publicKey }?.deviceId
                File(base, eu.threedns.meshup.devices.HandoverStore.REISSUE_FILE).writeText(json.encodeToString(eu.threedns.meshup.devices.HandoverStore.Reissue.serializer(), eu.threedns.meshup.devices.HandoverStore.Reissue(previous)))
                FileOutputStream(File(base, "READY")).use {
                    it.write(1)
                    it.fd.sync()
                }
                m
            } catch (e: BackupException) {
                base.deleteRecursively()
                throw localized(e)
            } catch (e: Throwable) {
                base.deleteRecursively()
                throw e
            }
        }

    /**
     * Mehrgeräte Phase 8, „Hauptgerät übernehmen“: aus einem Backup nur Manifest und privaten Kontoschlüssel lesen – sie
     * stehen ganz vorn; der Rest bleibt ungelesen (jedes Stück des Containers ist für sich geprüft). Es muss ein Backup des
     * Hauptgeräts von Konto [account] sein, der Schlüssel muss dazu passen.
     */
    suspend fun readAccountKey(input: InputStream, password: CharArray, account: String): Pair<Manifest, ByteArray> = withContext(Dispatchers.IO) {
        var manifest: Manifest? = null
        var key: ByteArray? = null
        try {
            val plain = BackupFormat.open(BufferedInputStream(input, IO_BUFFER)).decrypt(password)
            ZipInputStream(plain).use { zip ->
                while (manifest == null || key == null) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    when {
                        name == "manifest.json" -> manifest = json.decodeFromString(Manifest.serializer(), zip.readBytes().decodeToString())
                        name == BackupKeys.ENTRY -> key = zip.readBytes()
                        // Danach kommen nur noch Einstellungen, Datenbank und Dateien – ohne Schlüssel bis hier ist keiner drin.
                        name == DATASTORE || name.startsWith("db/") || name.startsWith("files/") -> break
                    }
                }
            }
        } catch (e: BackupException) {
            throw localized(e)
        }
        val m = manifest ?: throw incomplete(R.string.data_backup_no_manifest)
        if (m.format > FORMAT) throw BackupException(BackupException.Reason.NEWER_VERSION, Strings.get(R.string.data_backup_newer_version))
        if (m.publicKey != account) throw BackupException(BackupException.Reason.KEY_MISMATCH, Strings.get(R.string.handover_backup_other_account))
        val k = key?.takeIf { !m.secondary } ?: throw incomplete(R.string.handover_backup_secondary)
        if (KeyPair.fromPrivate(k).publicKey.toHex() != m.publicKey) {
            throw BackupException(BackupException.Reason.KEY_MISMATCH, Strings.get(R.string.data_backup_key_mismatch))
        }
        m to k
    }

    internal fun checkManifest(context: Context, m: Manifest) {
        if (m.format > FORMAT) throw BackupException(BackupException.Reason.NEWER_VERSION, Strings.get(R.string.data_backup_newer_version))
        if (m.dbVersion > DB_VERSION) throw BackupException(BackupException.Reason.NEWER_DATABASE, Strings.get(R.string.data_backup_newer_version_update))
        // Ausgepackt liegt alles einmal zusätzlich auf dem Gerät, bis der Tausch erledigt ist.
        val free = context.dataDir.usableSpace
        val needed = m.bytes + 32L * 1024 * 1024
        if (m.bytes > 0 && free < needed) {
            throw BackupException(BackupException.Reason.NO_SPACE, Strings.get(R.string.backup_error_no_space, Format.bytes(needed), Format.bytes(free)))
        }
    }

    private fun incomplete(text: Int) = BackupException(BackupException.Reason.INCOMPLETE, Strings.get(text))

    /** Ziel im Bereitstellungsordner – nie außerhalb (Zip-Slip). */
    internal fun target(root: File, relative: String): File {
        val parts = relative.split('/')
        if (relative.startsWith("/") || '\\' in relative || parts.any { it.isEmpty() || it == "." || it == ".." }) {
            throw BackupException(BackupException.Reason.CORRUPT, Strings.get(R.string.data_backup_invalid_entry, relative))
        }
        val file = File(root, relative)
        if (!file.canonicalPath.startsWith(root.canonicalPath + File.separator)) {
            throw BackupException(BackupException.Reason.CORRUPT, Strings.get(R.string.data_backup_invalid_entry, relative))
        }
        return file
    }

    internal fun ZipInputStream.extract(target: File, onBytes: (Int) -> Unit): Long {
        target.parentFile?.mkdirs()
        var total = 0L
        target.outputStream().use { out ->
            val buf = ByteArray(BUFFER)
            while (true) {
                val n = read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                total += n
                onBytes(n)
            }
        }
        return total
    }

    /** Spalten mit absoluten Pfaden in den App-Ordner. */
    private val PATH_COLUMNS = listOf(
        "contacts" to "avatarPath",
        "contacts" to "bannerPath",
        "conversations" to "avatarPath",
        "conversations" to "bannerPath",
        "messages" to "mediaPath",
        "messages" to "linkImagePath",
        "files" to "path",
        "stories" to "mediaPath",
        "stories" to "linkImagePath",
        // Feed: Foto bzw. Vorschaubild des Videos und Bild der Linkvorschau; weitere Fotos stehen in [PATH_LIST_COLUMNS].
        "feed_posts" to "mediaPath",
        "feed_posts" to "linkImagePath",
        // Profilbilder der Kontakte in Netzen, Vorschaubilder der Gruppen einer MeshUp-Community und Bilder von Einladungen.
        "ext_contacts" to "avatarPath",
        "community_groups" to "avatarPath",
        "community_invites" to "avatarPath",
    )

    /** Spalten mit mehreren absoluten Pfaden: weitere Fotos eines Beitrags im Feed (data.Feeds.encodeMedia, je Zeile „Pfad|Breite|Höhe“). */
    private val PATH_LIST_COLUMNS = listOf("feed_posts" to "moreMedia")

    /**
     * Anweisungen (mit ihren Werten), die alle absoluten Pfade vom App-Ordner [old] auf [new] umschreiben – je Spalte eine,
     * damit eine in älteren Backups fehlende Tabelle die übrigen nicht aufhält.
     */
    internal fun rebaseStatements(old: String, new: String): List<Pair<String, Array<Any>>> =
        PATH_COLUMNS.map { (table, column) ->
            "UPDATE $table SET $column = ? || substr($column, ?) WHERE substr($column, 1, ?) = ?" to arrayOf<Any>(new, old.length + 1, old.length, old)
        } + PATH_LIST_COLUMNS.map { (table, column) ->
            "UPDATE $table SET $column = replace($column, ?, ?) WHERE $column IS NOT NULL" to arrayOf<Any>("$old/", "$new/")
        }

    /** Weitere Fotos eines Beitrags ([stored] = feed_posts.moreMedia) ohne die, deren Datei fehlt; null = keine mehr. */
    internal fun keepMedia(stored: String, missing: (String) -> Boolean): String? =
        Feeds.encodeMedia(Feeds.decodeMedia(stored).filterNot { missing(it.path) })

    /**
     * Die bereitgestellte Datenbank für dieses Gerät herrichten: Pseudonyme neu versiegelt, Pfade
     * auf diesen App-Ordner, und was nicht im Backup steckt (ohne Medien bzw. ohne Videos), als
     * fehlend markiert statt toter Pfade. Ein mitgeliefertes WAL ist nach dem Schließen eingearbeitet.
     */
    internal fun prepareDatabase(context: Context, dbFile: File, m: Manifest, sealedPseudonyms: List<Pair<String, ByteArray>>, stagedFiles: File) {
        val sql = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            sql.beginTransaction()
            try {
                for ((key, sealed) in sealedPseudonyms) {
                    sql.execSQL("UPDATE identities SET sealedPrivateKey = ? WHERE `key` = ?", arrayOf(sealed, key))
                }
                val old = m.filesDir
                val new = context.filesDir.absolutePath
                if (old != new) {
                    // Ältere Backups kennen manche Tabellen noch nicht.
                    for ((statement, args) in rebaseStatements(old, new)) runCatching { sql.execSQL(statement, args) }
                }
                markMissing(sql, new, stagedFiles)
                sql.setTransactionSuccessful()
            } finally {
                sql.endTransaction()
            }
        } finally {
            sql.close()
        }
        // Leere Reste des Journals weg; ein nicht eingearbeitetes WAL bliebe und käme mit.
        listOf("-wal", "-shm", "-journal").map { File(dbFile.path + it) }.filter { it.exists() && (it.length() == 0L || it.name.endsWith("-shm")) }.forEach { it.delete() }
    }

    private fun markMissing(sql: SQLiteDatabase, filesDir: String, stagedFiles: File) {
        fun missing(path: String?): Boolean = path != null && path.startsWith("$filesDir/") && !File(stagedFiles, path.removePrefix("$filesDir/")).exists()
        fun ids(query: String, column: Int = 1): List<String> = runCatching {
            sql.rawQuery(query, null).use { c -> buildList { while (c.moveToNext()) if (missing(c.getString(column))) add(c.getString(0)) } }
        }.getOrDefault(emptyList())

        // Fotos, Sprachnachrichten, Vorschaubilder und Linkbilder: „nicht verfügbar“ statt toter Pfade.
        ids("SELECT id, mediaPath FROM messages WHERE mediaPath IS NOT NULL").forEach { sql.execSQL("UPDATE messages SET mediaPath = NULL WHERE id = ?", arrayOf(it)) }
        ids("SELECT id, linkImagePath FROM messages WHERE linkImagePath IS NOT NULL").forEach { sql.execSQL("UPDATE messages SET linkImagePath = NULL WHERE id = ?", arrayOf(it)) }
        ids("SELECT id, mediaPath FROM stories WHERE mediaPath IS NOT NULL").forEach { sql.execSQL("UPDATE stories SET mediaPath = NULL WHERE id = ?", arrayOf(it)) }
        ids("SELECT id, linkImagePath FROM stories WHERE linkImagePath IS NOT NULL").forEach { sql.execSQL("UPDATE stories SET linkImagePath = NULL WHERE id = ?", arrayOf(it)) }
        // Feed: Fotos, Vorschau- und Linkbilder ebenso – der Beitrag bleibt mit dem, was noch da ist.
        fun feedRows(column: String): List<Pair<Long, String>> = runCatching {
            sql.rawQuery("SELECT rowid, $column FROM feed_posts WHERE $column IS NOT NULL", null).use { c -> buildList { while (c.moveToNext()) add(c.getLong(0) to c.getString(1)) } }
        }.getOrDefault(emptyList())
        for (column in listOf("mediaPath", "linkImagePath")) {
            feedRows(column).filter { missing(it.second) }.forEach { sql.execSQL("UPDATE feed_posts SET $column = NULL WHERE rowid = ?", arrayOf<Any>(it.first)) }
        }
        for ((row, stored) in feedRows("moreMedia")) {
            val kept = keepMedia(stored) { missing(it) }
            when (kept) {
                stored -> Unit
                null -> sql.execSQL("UPDATE feed_posts SET moreMedia = NULL WHERE rowid = ?", arrayOf<Any>(row))
                else -> sql.execSQL("UPDATE feed_posts SET moreMedia = ? WHERE rowid = ?", arrayOf<Any>(kept, row))
            }
        }
        // Große Dateien und Videos: als „nicht geladen“ – wer sie noch hat, liefert sie erneut.
        ids("SELECT fileId, path FROM files").forEach {
            sql.execSQL("UPDATE files SET have = zeroblob(length(have)), haveCount = 0, complete = 0, wanted = 0, own = 0 WHERE fileId = ?", arrayOf(it))
        }
    }

    /**
     * Beim Start, bevor die Datenbank geöffnet wird: ein vorbereitetes Konto übernehmen. Liefert den
     * alten App-Ordner, wenn Pfade in den Einstellungen noch umzuschreiben sind.
     *
     * Ablauf mit Journal (Datei STATE): erst alles Bisherige nach `old/` umbenennen, dann STATE =
     * „IN“, dann die bereitgestellten Dateien an ihren Platz, zuletzt READY löschen (ab hier gilt
     * das neue Konto) und aufräumen. Jeder Schritt lässt sich nach einem Abbruch wiederholen.
     */
    fun applyPending(context: Context): String? {
        // Gelöscht wird im Hintergrund (Papierkorb): Das alte Konto samt Medien kann groß sein, das hielte den Start auf.
        Trash.moveAside(context, legacyStaging(context))
        val base = restoreDir(context)
        if (!base.exists()) return null
        val ready = File(base, "READY")
        if (!ready.exists()) {
            // Abgebrochene Bereitstellung oder fertiger Tausch: nur aufräumen.
            Trash.moveAside(context, base)
            return null
        }
        val manifest = runCatching { json.decodeFromString(Manifest.serializer(), File(base, "manifest.json").readText()) }.getOrNull()
        val staged = File(base, "staged")
        val old = File(base, "old")
        val state = File(base, "STATE")
        val items = items(context, pair = manifest?.mode == MODE_PAIR)
        try {
            if (state.takeIf { it.exists() }?.readText() != "IN") {
                for ((path, target) in items) {
                    val aside = File(old, path)
                    if (target.exists() && !aside.exists()) move(target, aside)
                }
                writeAtomically(state, "IN")
            }
            for ((path, target) in items) {
                val source = File(staged, path)
                if (!source.exists()) continue
                if (target.exists()) target.deleteRecursively()
                move(source, target)
            }
            // Das neue Gerät hat noch keine Berechtigungen (Bluetooth, WLAN, Benachrichtigungen):
            // nach dem Start den letzten Schritt der Einrichtung zeigen.
            File(context.filesDir, RESTORED_FLAG).writeText("1")
            // Postfach am Node: Kennung und Schlüssel kommen aus einem Geheimnis in den SharedPreferences (nicht im Backup). Hatte
            // dieses Gerät mit seinem bisherigen Schlüssel schon ein Postfach (etwa beim Umzug, wo die Engine vor der Einrichtung
            // läuft), gehört die Kennung am Node dem alten Schlüssel und das Einrichten scheitert („taken“). Neues Geheimnis: Der
            // Node legt ein neues Postfach an und zieht dabei das frühere desselben Kontoschlüssels hinein. Beim Koppeln bleibt
            // der Geräteschlüssel – dort nicht.
            if (manifest?.mode != MODE_PAIR) context.deleteSharedPreferences(eu.threedns.meshup.mesh.Mailbox.PREFS)
            // Mehrgeräte: Übertragungen und „ersetzt“ des bisherigen Kontos gelten nicht mehr; nach einem Backup des
            // Hauptgeräts ist eine neue Liste fällig (siehe stageImport).
            val handover = File(context.noBackupFilesDir, eu.threedns.meshup.devices.HandoverStore.DIR)
            handover.deleteRecursively()
            File(base, eu.threedns.meshup.devices.HandoverStore.REISSUE_FILE).takeIf { it.exists() }?.let { source ->
                handover.mkdirs()
                source.copyTo(File(handover, eu.threedns.meshup.devices.HandoverStore.REISSUE_FILE), overwrite = true)
            }
            ready.delete()
        } catch (e: Exception) {
            // Sollte beim bloßen Umbenennen nicht vorkommen: lieber das alte Konto zurück als ein halbes.
            Log.e(TAG, "Tausch fehlgeschlagen – altes Konto zurück", e)
            for ((path, target) in items) {
                val aside = File(old, path)
                if (!aside.exists()) continue
                runCatching {
                    if (target.exists()) target.deleteRecursively()
                    move(aside, target)
                }
            }
            Trash.moveAside(context, base)
            throw e
        }
        // Darin liegt das bisherige Konto („old“) – im Hintergrund löschen.
        Trash.moveAside(context, base)
        Log.i(TAG, "Konto wiederhergestellt: ${manifest?.publicKey?.take(16)}…")
        return manifest?.filesDir?.takeIf { it != context.filesDir.absolutePath }
    }

    /** Umbenennen; nur falls das (anderes Dateisystem) nicht geht, kopieren und löschen. */
    private fun move(source: File, target: File) {
        target.parentFile?.mkdirs()
        if (source.renameTo(target)) return
        if (!source.copyRecursively(target, overwrite = true)) throw IOException("Kopieren fehlgeschlagen: $source")
        source.deleteRecursively()
    }

    internal fun writeAtomically(file: File, text: String) {
        val tmp = File(file.path + ".tmp")
        FileOutputStream(tmp).use {
            it.write(text.toByteArray())
            it.fd.sync()
        }
        if (!tmp.renameTo(file)) throw IOException("Journal nicht geschrieben")
    }

    const val RESTORED_FLAG = "restored.flag"

    /** Manifest im Bereitstellungsordner: Daten vom Hauptgerät beim Koppeln (nur [items] dafür). */
    const val MODE_PAIR = "pair"

    /** Gerade wiederhergestellt? Dann fehlen auf diesem Gerät noch die Berechtigungen. */
    fun needsPermissions(context: Context) = File(context.filesDir, RESTORED_FLAG).exists()

    fun permissionsDone(context: Context) {
        File(context.filesDir, RESTORED_FLAG).delete()
    }

    // ---------------------------------------------------------------- Fehlertexte

    /** Gleicher Grund, verständlicher Text (für die Oberfläche). */
    fun localized(e: BackupException): BackupException {
        val text = when (e.reason) {
            BackupException.Reason.NOT_A_BACKUP -> R.string.backup_error_not_backup
            BackupException.Reason.NEWER_VERSION -> R.string.data_backup_newer_version
            BackupException.Reason.INVALID -> R.string.data_backup_invalid_file
            BackupException.Reason.WRONG_PASSWORD -> R.string.backup_error_wrong_password
            BackupException.Reason.CORRUPT -> R.string.backup_error_corrupt
            BackupException.Reason.TRUNCATED -> R.string.data_backup_truncated
            BackupException.Reason.NEWER_DATABASE -> R.string.data_backup_newer_version_update
            BackupException.Reason.KEY_MISMATCH -> R.string.data_backup_key_mismatch
            // Schon mit genauem Text erzeugt (fehlender Teil, Speicherplatz).
            BackupException.Reason.INCOMPLETE, BackupException.Reason.NO_SPACE -> return e
        }
        // Eigene Texte (z. B. Zip-Slip mit Eintragsnamen) bleiben.
        if (e.message != e.reason.name) return e
        return BackupException(e.reason, Strings.get(text), e.cause)
    }
}

/**
 * Was ein Backup über Konto und Gerät enthält (Mehrgeräte, Entscheidung 12): den privaten Kontoschlüssel nur vom Hauptgerät.
 * Ein Zweitgerät sichert ohne ihn und nennt im Manifest seinen Geräteschlüssel – auch das frühere Hauptgerät nach einer
 * Übertragung (Phase 8), das A danach nicht mehr hat.
 */
object BackupKeys {
    /** ZIP-Eintrag mit dem privaten Kontoschlüssel (32 Byte). */
    const val ENTRY = "keys/identity.key"

    fun accountKey(local: eu.threedns.meshup.data.LocalIdentity): ByteArray? = local.account?.privateKey

    fun secondary(local: eu.threedns.meshup.data.LocalIdentity): Boolean = !local.isPrimary

    fun device(local: eu.threedns.meshup.data.LocalIdentity): String = if (local.isPrimary) "" else local.deviceId
}
