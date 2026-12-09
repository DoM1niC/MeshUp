package eu.threedns.meshup.devices

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.util.Log
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.BuildConfig
import eu.threedns.meshup.backup.AccountBackup
import eu.threedns.meshup.backup.AccountBackup.extract
import eu.threedns.meshup.backup.AccountBackup.putEntry
import eu.threedns.meshup.backup.AccountBackup.putFile
import eu.threedns.meshup.backup.BackupException
import eu.threedns.meshup.backup.BackupFormat
import eu.threedns.meshup.backup.BackupSize
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.AccountSettings
import eu.threedns.meshup.data.Feeds
import eu.threedns.meshup.data.db.DB_VERSION
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.files.OrientedImages
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext

/**
 * Kopplungsdatei (Mehrgeräte Phase 2): Was das Hauptgerät einem neuen Gerät mitgibt – Profil und Konto-Einstellungen,
 * Kontakte samt Alias und Blockierungen, Gruppen und den Verlauf mit Vorschaubildern. Dieselbe Technik wie Backups
 * (AccountBackup, Containerformat 2), aber an den Geräteschlüssel des neuen Geräts verschlüsselt
 * ([BackupFormat.recipientForKey]) und **ohne Kontoschlüssel und Pseudonyme**: Den privaten Kontoschlüssel hat nur das
 * Hauptgerät; anonyme Gruppen bleiben vorerst auf dem Gerät, das beigetreten ist (Entscheidung 3).
 *
 * ZIP-Einträge:
 * ```
 * manifest.json              AccountBackup.Manifest, mode = „pair“, publicKey = Konto, filesDir des Hauptgeräts
 * account/settings.json      PendingSettings: data.AccountSettings, Namen der eigenen Geräte
 * db/meshup.db               Schnappschuss der Datenbank, bereinigt ([CLEANUP])
 * files/avatars/…            Profil- und Gruppenbilder
 * files/banners/…
 * files/media/…              Vorschaubilder: Fotos verkleinert (…_preview.jpg), Video- und Linkbilder wie sie sind;
 *                            mit „voller Größe“ die Fotos selbst
 * files/cards/…              geteilte Kontakte und Termine (vCard, iCalendar) – klein, gehören zum Verlauf
 * files/stickers/…           eigene Sticker (Favoriten, Pakete, zuletzt benutzt); Sticker im Verlauf und Paketdateien geteilter
 *                            Sticker-Pakete liegen wie sie sind in media/
 * files/voice/…              nur mit „voller Größe“: Sprachnachrichten
 * files/files/…              nur mit „voller Größe“: als Original gesendete Fotos (P2P-Datei, verschlüsselte Blöcke)
 * files/feed-seen, files/feed-follow-policy   kleine Zustände des Feeds (AccountBackup.STATE_FILES)
 * ```
 * Der Feed (docs/feeds.md) kommt mit dem Schnappschuss: wem ich folge, wer mir folgt, Ausgeblendete, alle eigenen Beiträge samt
 * Kommentaren und Reaktionen und die neuesten [FEED_TIMELINE_LIMIT] Beiträge anderer ([feedCleanup]). Seine Fotos, Vorschau- und
 * Linkbilder kommen immer wie sie sind ([FEED_KIND]) – nicht als Vorschau: Die Signatur eines Beitrags gilt für genau diese
 * Bytes (data.FeedAuth), und Nachladen in voller Größe gibt es nur für Nachrichten. Videos bleiben wie in Chats hier.
 * Was mitkommt, wählt der Nutzer am Hauptgerät ([PairContent], Phase 5a). Videos und andere Dateien kommen nie mit:
 * Das neue Gerät zeigt sie wie jede noch nicht geladene P2P-Datei und lädt sie bei Bedarf von einem direkt verbundenen
 * Gerät, das sie hat (dem Hauptgerät oder dem Absender) – Manifest und Schlüssel stehen im Schnappschuss. Fotos nur als
 * Vorschau erkennt man am Namen ([PREVIEW_SUFFIX]), Sprachnachrichten ohne Datei an `mediaPath IS NULL`.
 *
 * Auf dem neuen Gerät: [stage] entschlüsselt in den Bereitstellungsordner der Wiederherstellung und bereitet die
 * Datenbank vor (Pfade, Fehlendes), [finalize] legt Geräteschlüssel (device.bin) und neue Liste dazu und gibt frei
 * (READY). Nach dem Neustart tauscht AccountBackup.applyPending die Daten aus (Modus „pair“: Einstellungen, Hintergrund
 * und Medien dieses Geräts bleiben, identity.bin fällt weg), [applyPending] übernimmt Liste und Einstellungen.
 */
object PairingArchive {
    private const val TAG = "PairingArchive"
    private const val MANIFEST = "manifest.json"
    private const val SETTINGS = "account/settings.json"

    /** Längere Seite der Foto-Vorschau in Pixeln. */
    private const val PREVIEW_SIDE = 480
    private const val PREVIEW_QUALITY = 70

    /**
     * Verzeichnisse, die ganz mitkommen – auch die eigenen Sticker (Favoriten, Pakete; data.StickerStore) und die Bilder eigener
     * Emoji der Netze (data.CustomEmojis: klein, nach Inhalt benannt; ohne sie stünde in den Netz-Chats nur „:name:“).
     */
    private val IMAGE_DIRS = listOf("avatars", "banners", "stickers", "emoji")

    /** Art „Sticker“ für [mediaCopy]: klein und durchsichtig – wie er ist, nie als JPEG-Vorschau (Hintergrund würde schwarz). */
    const val STICKER_KIND = -1

    /** Art „Datei eines Beitrags im Feed“ für [mediaCopy]: Foto, Vorschau- oder Linkbild – immer wie es ist. */
    const val FEED_KIND = -2

    /** So viele Beiträge anderer (die neuesten der Zeitleiste, ohne Kommentare) kommen beim Koppeln mit; eigene alle. */
    const val FEED_TIMELINE_LIMIT = 100

    /**
     * Feed im Schnappschuss begrenzen (vor [CLEANUP], das danach die Dateien nicht mehr gezeigter Videos vergisst): Von den
     * Beiträgen anderer bleiben die neuesten [limit] der Zeitleiste; von ihren Kommentaren die unter eigenen Beiträgen und die,
     * deren Beitrag (oder ein geteiltes Abbild davon) noch da ist. Alles von [me] bleibt – Beiträge, Kommentare, Geteiltes –
     * samt Reaktionen (feed_likes) und feed_people. Anweisungen mit ihren Werten.
     */
    fun feedCleanup(me: String, limit: Int = FEED_TIMELINE_LIMIT): List<Pair<String, Array<Any>>> = listOf(
        "DELETE FROM feed_posts WHERE authorKey != ? AND replyId IS NULL AND rowid NOT IN " +
            "(SELECT rowid FROM feed_posts WHERE authorKey != ? AND replyId IS NULL ORDER BY at DESC, id LIMIT ${limit.coerceAtLeast(0)})" to arrayOf<Any>(me, me),
        "DELETE FROM feed_posts WHERE replyId IS NOT NULL AND authorKey != ? AND replyAuthor != ? " +
            "AND NOT EXISTS (SELECT 1 FROM feed_posts p WHERE p.authorKey = feed_posts.replyAuthor AND p.id = feed_posts.replyId) " +
            "AND NOT EXISTS (SELECT 1 FROM feed_posts b WHERE b.boostAuthor = feed_posts.replyAuthor AND b.boostId = feed_posts.replyId)" to arrayOf<Any>(me, me),
    )

    /** Was vom Feed in die Größenschätzung zählt ([estimate]): Dateien der Beiträge, die [feedCleanup] etwa übrig lässt. `?` = Konto. */
    internal fun feedEstimateQuery(limit: Int = FEED_TIMELINE_LIMIT): String =
        "SELECT mediaPath, moreMedia, linkImagePath FROM feed_posts WHERE authorKey = ?1 OR replyId IS NOT NULL OR rowid IN " +
            "(SELECT rowid FROM feed_posts WHERE authorKey != ?1 AND replyId IS NULL ORDER BY at DESC, id LIMIT ${limit.coerceAtLeast(0)})"

    /**
     * Bedingung für `files`: Die Datei gehört zu einem Beitrag im Feed – sein Video bzw. GIF (feed_posts.fileId) oder eins
     * seiner Fotos in hoher Qualität (feed_posts.photoFiles, je Zeile eine Datei-ID).
     */
    internal const val FEED_FILE = "(fileId IN (SELECT fileId FROM feed_posts WHERE fileId IS NOT NULL) OR " +
        "EXISTS (SELECT 1 FROM feed_posts WHERE photoFiles IS NOT NULL AND instr(photoFiles, files.fileId) > 0))"

    /** Dateien, die zu einer P2P-Datei im Verlauf oder im Feed gehören (Bedingung für `files`). */
    private const val FILE_IN_USE = "(messageId IN (SELECT id FROM messages) OR $FEED_FILE)"

    /** Verzeichnisse mit Dateien von Nachrichten – was davon mitkommt, entscheidet [mediaCopy]. */
    private val MEDIA_DIRS = listOf("media", "cards", "voice", "files")

    /**
     * Bereinigung des Schnappschusses vor dem Senden. Was nur zu diesem Gerät gehört oder sich nicht übertragen lässt,
     * bleibt hier: Pseudonyme und ihre anonymen Gruppen (samt Zustellschlüsseln; sie gehen später nur über eine direkte
     * Verbindung an die eigenen Geräte, Phase 7), Umschläge und Quittungsgeheimnisse (an die Schlüssel dieses
     * Geräts gebunden), geplante Nachrichten (Wecker hier – sonst gingen sie doppelt raus), Notrufe, Status (24 Stunden;
     * neue gleichen sich ab Phase 4 ab), Entwürfe und Sterne. Eigene Live-Standorte teilt weiter dieses Gerät. Abgleich-Zustand
     * noch fehlender Nachrichten (own_pending) gehört zu diesem Gerät; die logischen Uhren (own_clocks) kommen mit – das neue
     * Gerät hat ja genau diesen Stand. `?` ist die aktuelle Zeit.
     */
    val CLEANUP: List<String> = listOf(
        "DELETE FROM messages WHERE conversationId IN (SELECT id FROM conversations WHERE selfKey IS NOT NULL)",
        "DELETE FROM group_members WHERE groupId IN (SELECT id FROM conversations WHERE selfKey IS NOT NULL)",
        "DELETE FROM group_bans WHERE groupId IN (SELECT id FROM conversations WHERE selfKey IS NOT NULL)",
        "DELETE FROM group_trust WHERE groupId IN (SELECT id FROM conversations WHERE selfKey IS NOT NULL)",
        "DELETE FROM pins WHERE conversationId IN (SELECT id FROM conversations WHERE selfKey IS NOT NULL)",
        "DELETE FROM conversations WHERE selfKey IS NOT NULL",
        "DELETE FROM identities",
        "DELETE FROM pseudonym_devices",
        "DELETE FROM envelopes",
        "DELETE FROM tombstones",
        "DELETE FROM scheduled_messages",
        // Geplante Feed-Beiträge bleiben wie geplante Nachrichten auf dem Gerät, das sie postet – sonst gingen sie doppelt raus.
        "DELETE FROM feed_scheduled",
        "DELETE FROM sos_responses",
        "DELETE FROM sos_alerts",
        "DELETE FROM story_views",
        "DELETE FROM story_net_links",
        "DELETE FROM stories",
        "DELETE FROM own_pending",
        // Hintergrund je Chat gehört wie der aus den Einstellungen zum Gerät (data.ChatWallpapers); die Sperre kommt mit.
        "DELETE FROM chat_wallpapers",
        "UPDATE conversations SET draft = NULL",
        "UPDATE messages SET starredAt = 0",
        "UPDATE messages SET liveUntil = ? WHERE outgoing = 1 AND liveUntil > ?",
        // „Einmal ansehen“ ließe sich sonst auf jedem Gerät einmal öffnen – auch nicht als P2P-Datei nachladen.
        "DELETE FROM files WHERE messageId IN (SELECT id FROM messages WHERE viewOnce = 1)",
        "UPDATE messages SET mediaPath = NULL, fileId = NULL WHERE viewOnce = 1",
        "DELETE FROM reactions WHERE messageId NOT IN (SELECT id FROM messages)",
        "DELETE FROM polls WHERE messageId NOT IN (SELECT id FROM messages)",
        "DELETE FROM poll_votes WHERE messageId NOT IN (SELECT id FROM messages)",
        "DELETE FROM receipts WHERE messageId NOT IN (SELECT id FROM messages)",
        "DELETE FROM receipt_envelopes WHERE messageId NOT IN (SELECT id FROM messages)",
        // Videos, GIFs und Fotos in hoher Qualität der Beiträge im Feed hängen nicht an einer Nachricht (messageId „feed:…“): ihr
        // Manifest bleibt, damit das neue Gerät sie per P2P laden kann.
        "DELETE FROM files WHERE messageId IS NOT NULL AND messageId NOT IN (SELECT id FROM messages) AND NOT $FEED_FILE",
        // Feed: „Angefragt“ gilt auf einem Zweitgerät wie beim Abgleich als „folge ich“ (FeedRepository.receiveOwnFollow) – die
        // Bestätigung des Kontos könnte unterwegs sein und ging dann nur an die Geräte von vorher.
        "UPDATE feed_people SET following = 2 WHERE following = 1",
    )

    /** Was zum Konto gehört, aber nicht in der Datenbank steht: Einstellungen und die Namen der eigenen Geräte. */
    @Serializable
    class PendingSettings(
        val account: AccountSettings,
        /** App-Ordner des Hauptgeräts – Bildpfade in [account] beginnen damit. */
        val filesDir: String,
        /** Geräteschlüssel → Name (lokal am Hauptgerät vergeben bzw. beim Koppeln gemeldet). */
        val names: Map<String, String> = emptyMap(),
        /**
         * Phase 5b: Zeitpunkt des Schnappschusses (OFFER.at, Uhr des Hauptgeräts) – das neue Gerät merkt ihn sich dauerhaft;
         * was danach am Hauptgerät geschah, kommt nach. 0 = Hauptgerät vor Phase 5b.
         */
        val snapshotAt: Long = 0,
    )

    /** Welche Datei einer Nachricht wie mitkommt. */
    enum class MediaCopy { AS_IS, PREVIEW, SKIP }

    /**
     * Was mit einer Datei einer Nachricht geschieht ([relative] = Pfad unterhalb des App-Ordners, [kind] = MessageKind,
     * [mime] = Typ einer P2P-Datei aus files/): Vorschaubilder von Videos und Dateien, Linkbilder sowie geteilte Kontakte
     * und Termine kommen immer wie sie sind, Fotos als Vorschau. Mit [PairContent.FULL] kommen Fotos – auch als Original
     * gesendete – und
     * Sprachnachrichten in voller Größe. Videos und andere Dateien bleiben hier (das neue Gerät lädt sie per P2P).
     */
    fun mediaCopy(relative: String, kind: Int?, content: PairContent = PairContent.PREVIEWS, mime: String? = null): MediaCopy {
        if (relative.count { it == '/' } != 1) return MediaCopy.SKIP
        val full = content == PairContent.FULL
        return when (relative.substringBefore('/')) {
            "media" -> when {
                relative.endsWith("_thumb.jpg") || relative.endsWith("_link.jpg") || relative.endsWith(PREVIEW_SUFFIX) -> MediaCopy.AS_IS
                kind == STICKER_KIND || kind == FEED_KIND -> MediaCopy.AS_IS
                // Paketdatei eines geteilten Sticker-Pakets: ohne sie gäbe es nichts hinzuzufügen.
                kind == MessageKind.STICKER_PACK -> MediaCopy.AS_IS
                kind == MessageKind.IMAGE -> if (full) MediaCopy.AS_IS else MediaCopy.PREVIEW
                else -> MediaCopy.SKIP
            }
            // Geteilte Kontakte und Termine: klein und Teil des Verlaufs – immer.
            "cards" -> MediaCopy.AS_IS
            "voice" -> if (full && kind == MessageKind.VOICE) MediaCopy.AS_IS else MediaCopy.SKIP
            "files" -> if (full && mime?.startsWith("image/") == true) MediaCopy.AS_IS else MediaCopy.SKIP
            else -> MediaCopy.SKIP
        }
    }

    /** Eine Datei einer Nachricht für die Größenschätzung: wie bei [mediaCopy], dazu die Größe in Byte. */
    data class SizeItem(val relative: String, val kind: Int?, val bytes: Long, val mime: String? = null)

    /** Schätzung einer Vorschau (480 px, JPEG 70) – höchstens so groß wie das Foto selbst. */
    const val PREVIEW_ESTIMATE = 40L * 1024

    /**
     * Ungefähre Größe der Kopplungsdatei je Auswahl: [items] = Dateien der Nachrichten, [profileBytes]/[profileFiles] =
     * Profil- und Gruppenbilder, [dbBytes] = Inhalt der Datenbank ohne Umschläge, [dbRatio] = wie gut sie sich packt.
     */
    fun sizes(items: List<SizeItem>, profileBytes: Long, profileFiles: Int, dbBytes: Long, dbRatio: Double): PairSizes {
        fun total(content: PairContent): Long {
            var bytes = profileBytes
            var count = profileFiles
            var names = profileFiles * 40L
            for (item in items) {
                val copied = when (mediaCopy(item.relative, item.kind, content, item.mime)) {
                    MediaCopy.AS_IS -> item.bytes
                    MediaCopy.PREVIEW -> minOf(item.bytes, PREVIEW_ESTIMATE)
                    MediaCopy.SKIP -> continue
                }
                bytes += copied
                count++
                names += "files/".length + item.relative.length
            }
            return BackupSize.estimate(bytes, count, names, dbBytes, dbRatio, SETTINGS_ESTIMATE)
        }
        return PairSizes(total(PairContent.PREVIEWS), total(PairContent.FULL))
    }

    /** Manifest und Konto-Einstellungen. */
    private const val SETTINGS_ESTIMATE = 8L * 1024

    /** Name der Vorschau zu einem Foto – am Namen erkennt Phase 5 später, was noch in voller Größe fehlt. */
    fun previewName(relative: String): String = relative.removeSuffix(".jpg") + PREVIEW_SUFFIX

    const val PREVIEW_SUFFIX = "_preview.jpg"

    // ---------------------------------------------------------------- Hauptgerät

    /**
     * Ungefähre Größe der Kopplungsdatei je Auswahl ([PairContent]) – aus der laufenden Datenbank, ohne etwas zu bauen.
     * Wie beim Bereinigen ([CLEANUP]) zählen anonyme Gruppen, Umschläge und „Einmal ansehen“ nicht.
     */
    suspend fun estimate(container: AppContainer): PairSizes = withContext(Dispatchers.IO) {
        val context = container.app
        val filesDir = context.filesDir.absolutePath
        val dbFile = context.getDatabasePath(AccountBackup.DB_NAME)
        val own = "conversationId NOT IN (SELECT id FROM conversations WHERE selfKey IS NOT NULL) AND viewOnce = 0"
        // Mit WAL öffnen wie Room – sonst versucht Android, den Journal-Modus umzustellen.
        val (paths, dbBytes) = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING).use { sql ->
            fun long(query: String): Long = sql.rawQuery(query, null).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
            val rows = sql.rawQuery(
                "SELECT mediaPath, kind, NULL FROM messages WHERE mediaPath IS NOT NULL AND $own " +
                    "UNION ALL SELECT linkImagePath, NULL, NULL FROM messages WHERE linkImagePath IS NOT NULL AND $own " +
                    "UNION ALL SELECT path, NULL, mime FROM files WHERE complete = 1 AND mime LIKE 'image/%' AND " +
                    "(messageId IN (SELECT id FROM messages WHERE $own) OR $FEED_FILE)",
                null,
            ).use { c -> buildList { while (c.moveToNext()) add(Triple(c.getString(0), if (c.isNull(1)) null else c.getInt(1), c.getString(2))) } } +
                sql.rawQuery(feedEstimateQuery(), arrayOf(container.myKey)).use { c -> feedFiles(c) }
            // Umschläge (auch die für andere weitergeleiteten) bleiben hier – oft der Großteil der Datenbank.
            val used = (long("PRAGMA page_count") - long("PRAGMA freelist_count")) * long("PRAGMA page_size")
            rows to (used - long("SELECT COALESCE(SUM(size), 0) FROM envelopes")).coerceAtLeast(64L * 1024)
        }
        val items = paths.distinctBy { it.first }.mapNotNull { (path, kind, mime) ->
            if (!path.startsWith("$filesDir/")) return@mapNotNull null
            val file = File(path)
            if (!file.isFile) null else SizeItem(path.removePrefix("$filesDir/"), kind, file.length(), mime)
        }
        val profile = IMAGE_DIRS.flatMap { dir -> File(context.filesDir, dir).walkTopDown().filter { it.isFile }.toList() }
        val ratio = runCatching { BackupSize.compressionRatio(BackupSize.samplesOf(dbFile)) }.getOrDefault(BackupSize.DEFAULT_DB_RATIO)
        sizes(items, profile.sumOf { it.length() }, profile.size, dbBytes, ratio)
    }

    /**
     * Baut die Kopplungsdatei für Gerät [device] (öffentlicher Schlüssel) mit [content] nach [target]. [names] = Namen der
     * eigenen Geräte, [snapshotAt] = Zeitpunkt des Schnappschusses (OFFER.at). Liefert die Größe. Bei Fehler oder Abbruch
     * bleibt nichts liegen.
     */
    suspend fun export(
        container: AppContainer,
        device: ByteArray,
        target: File,
        names: Map<String, String>,
        content: PairContent = PairContent.PREVIEWS,
        snapshotAt: Long = System.currentTimeMillis(),
    ): Long = withContext(Dispatchers.IO) {
        val context = container.app
        val work = File(context.cacheDir, "pair-export").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            AccountBackup.snapshotDatabase(context, work)
            val media = cleanSnapshot(context, File(work, AccountBackup.DB_NAME), File(work, "media"), content, container.myKey)
            // Nach dem Bereinigen (VACUUM) – ein WAL der Kopie (Android 10) ist dann meist eingearbeitet.
            val dbFiles = listOf(AccountBackup.DB_NAME, "${AccountBackup.DB_NAME}-wal").map { File(work, it) }
                .filter { it.isFile && it.length() > 0 }.map { "db/${it.name}" to it }
            val images = IMAGE_DIRS.flatMap { dir ->
                val root = File(context.filesDir, dir)
                root.walkTopDown().filter { it.isFile }.map { "files/$dir/" + it.relativeTo(root).path to it }.toList()
            }
            val state = AccountBackup.STATE_FILES.map { "files/$it" to File(context.filesDir, it) }.filter { it.second.isFile }
            val files = state + images + media
            val pending = PendingSettings(container.settings.accountSettings(), context.filesDir.absolutePath, names, snapshotAt)
            val manifest = AccountBackup.Manifest(
                format = AccountBackup.FORMAT,
                createdAt = System.currentTimeMillis(),
                publicKey = container.myKey,
                name = container.settings.profile.value.name,
                filesDir = context.filesDir.absolutePath,
                media = content == PairContent.FULL,
                dbVersion = DB_VERSION,
                videos = false,
                bytes = (files + dbFiles).sumOf { it.second.length() },
                appVersion = BuildConfig.VERSION_NAME,
                mode = AccountBackup.MODE_PAIR,
            )
            target.parentFile?.mkdirs()
            write(FileOutputStream(target), device, manifest, pending, dbFiles + files)
            target.length()
        } catch (e: Throwable) {
            target.delete()
            throw e
        } finally {
            work.deleteRecursively()
        }
    }

    /**
     * Was außer Manifest und Konto-Einstellungen in die Kopplungsdatei darf: die Datenbank und Dateien unter den
     * bekannten Ordnern. Nie Schlüssel (keys/, identity.bin, device.bin) oder Einstellungen dieses Geräts.
     */
    fun allowedEntry(name: String): Boolean {
        if (name == "db/${AccountBackup.DB_NAME}" || name == "db/${AccountBackup.DB_NAME}-wal") return true
        if (name.startsWith("files/") && name.removePrefix("files/") in AccountBackup.STATE_FILES) return true
        val parts = name.split('/')
        return parts.size >= 3 && parts[0] == "files" && parts[1] in IMAGE_DIRS + MEDIA_DIRS && parts.none { it.isEmpty() || it == "." || it == ".." }
    }

    /**
     * Schreibt die Einträge verschlüsselt an [device] nach [out] und schließt [out]. Ohne Kontoschlüssel: Was nicht
     * [allowedEntry] ist (etwa keys/), lehnt es ab.
     */
    suspend fun write(out: OutputStream, device: ByteArray, manifest: AccountBackup.Manifest, pending: PendingSettings, files: List<Pair<String, File>>) {
        val json = AccountBackup.json
        val writer = BackupFormat.writer(BufferedOutputStream(out, AccountBackup.IO_BUFFER), BackupFormat.recipientForKey(device))
        ZipOutputStream(writer).use { zip ->
            zip.setLevel(Deflater.BEST_SPEED)
            zip.putEntry(MANIFEST, json.encodeToString(AccountBackup.Manifest.serializer(), manifest).toByteArray())
            zip.putEntry(SETTINGS, json.encodeToString(PendingSettings.serializer(), pending).toByteArray())
            for ((name, file) in files) {
                coroutineContext.ensureActive()
                require(allowedEntry(name)) { "$name gehört nicht in die Kopplungsdatei (Schlüssel bleiben auf dem Hauptgerät)" }
                // Bilder sind schon komprimiert, die Datenbank nicht.
                zip.setLevel(if (name.startsWith("db/")) Deflater.BEST_SPEED else Deflater.NO_COMPRESSION)
                zip.putFile(name, file, {})
            }
            zip.finish()
            writer.finish()
        }
    }

    /**
     * Bereinigt den Schnappschuss ([CLEANUP]) und sammelt die Dateien der verbliebenen Nachrichten nach [mediaCopy]:
     * Fotos als Vorschau nach [previews] (der Schnappschuss zeigt dann auf …_preview.jpg), Video- und Linkbilder wie
     * sie sind; mit [PairContent.FULL] Fotos und Sprachnachrichten selbst.
     */
    private fun cleanSnapshot(context: Context, db: File, previews: File, content: PairContent, me: String): List<Pair<String, File>> {
        val filesDir = context.filesDir.absolutePath
        val out = LinkedHashMap<String, File>()
        val sql = SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            val now = System.currentTimeMillis()
            sql.beginTransaction()
            try {
                for ((statement, args) in feedCleanup(me)) sql.execSQL(statement, args)
                for (statement in CLEANUP) {
                    if (statement.contains('?')) sql.execSQL(statement, arrayOf<Any>(now, now)) else sql.execSQL(statement)
                }
                val rows = sql.rawQuery(
                    "SELECT mediaPath, CASE WHEN sticker IS NOT NULL THEN $STICKER_KIND ELSE kind END, NULL FROM messages WHERE mediaPath IS NOT NULL " +
                        "UNION ALL SELECT linkImagePath, NULL, NULL FROM messages WHERE linkImagePath IS NOT NULL " +
                        "UNION ALL SELECT path, NULL, mime FROM files WHERE complete = 1 AND $FILE_IN_USE",
                    null,
                ).use { c -> buildList { while (c.moveToNext()) add(Triple(c.getString(0), if (c.isNull(1)) null else c.getInt(1), c.getString(2))) } } +
                    sql.rawQuery("SELECT mediaPath, moreMedia, linkImagePath FROM feed_posts", null).use { c -> feedFiles(c) }
                for ((path, kind, mime) in rows.distinctBy { it.first }) {
                    if (!path.startsWith("$filesDir/")) continue
                    val relative = path.removePrefix("$filesDir/")
                    val source = File(path)
                    if (!source.isFile) continue
                    when (mediaCopy(relative, kind, content, mime)) {
                        MediaCopy.AS_IS -> out["files/$relative"] = source
                        MediaCopy.PREVIEW -> {
                            val name = previewName(relative)
                            val file = File(previews, name.removePrefix("media/"))
                            if (preview(source, file)) {
                                out["files/$name"] = file
                                sql.execSQL("UPDATE messages SET mediaPath = ? WHERE mediaPath = ?", arrayOf("$filesDir/$name", path))
                            }
                        }
                        MediaCopy.SKIP -> Unit
                    }
                }
                sql.setTransactionSuccessful()
            } finally {
                sql.endTransaction()
            }
            // Gelöschtes (Umschläge, Status …) nicht mitschicken.
            sql.execSQL("VACUUM")
        } finally {
            sql.close()
        }
        return out.toList()
    }

    /** Dateien der Beiträge im Feed aus Zeilen (mediaPath, moreMedia, linkImagePath) – als [FEED_KIND] für [mediaCopy]. */
    private fun feedFiles(c: android.database.Cursor): List<Triple<String, Int?, String?>> = buildList {
        while (c.moveToNext()) Feeds.mediaPaths(c.getString(0), c.getString(1), c.getString(2)).forEach { add(Triple(it, FEED_KIND, null)) }
    }

    /** Verkleinertes JPEG (längere Seite höchstens [PREVIEW_SIDE]), richtig gedreht. false = kein lesbares Bild. */
    private fun preview(source: File, target: File): Boolean = runCatching {
        val bitmap = OrientedImages.decode(source, PREVIEW_SIDE) ?: return false
        target.parentFile?.mkdirs()
        target.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, PREVIEW_QUALITY, it) }
        true
    }.onFailure { Log.w(TAG, "Vorschau für ${source.name} nicht erzeugt", it) }.getOrDefault(false)

    // ---------------------------------------------------------------- Neues Gerät

    /**
     * Entschlüsselt die empfangene Datei [archive] mit dem Geräteschlüssel und bereitet alles vor (noch ohne Freigabe).
     * [account] = Konto aus der Kopplung – die Datei muss dazu passen. null = gut, sonst PairProtocol.Reason.
     */
    suspend fun stage(container: AppContainer, archive: File, account: String): Int? = withContext(Dispatchers.IO) {
        val context = container.app
        val base = AccountBackup.restoreDir(context).apply { deleteRecursively() }
        val staged = File(base, "staged").apply { mkdirs() }
        try {
            val plain = BackupFormat.open(BufferedInputStream(archive.inputStream(), AccountBackup.IO_BUFFER)).decryptWith(container.local.device.privateKey)
            var manifest: AccountBackup.Manifest? = null
            var pending: PendingSettings? = null
            val json = AccountBackup.json
            ZipInputStream(plain).use { zip ->
                while (true) {
                    coroutineContext.ensureActive()
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    if (entry.isDirectory) continue
                    when {
                        name == MANIFEST -> manifest = json.decodeFromString(AccountBackup.Manifest.serializer(), zip.readBytes().decodeToString()).also {
                            if (it.mode != AccountBackup.MODE_PAIR || it.publicKey != account) throw BackupException(BackupException.Reason.INVALID)
                            AccountBackup.checkManifest(context, it)
                        }
                        name == SETTINGS -> pending = json.decodeFromString(PendingSettings.serializer(), zip.readBytes().decodeToString())
                        name == "db/${AccountBackup.DB_NAME}" || name == "db/${AccountBackup.DB_NAME}-wal" ->
                            zip.extract(AccountBackup.target(staged, "databases/" + name.removePrefix("db/"))) {}
                        name.startsWith("files/") && name.removePrefix("files/") in AccountBackup.STATE_FILES ->
                            zip.extract(AccountBackup.target(staged, name)) {}
                        name.startsWith("files/") && name.removePrefix("files/").substringBefore('/') in IMAGE_DIRS + MEDIA_DIRS ->
                            zip.extract(AccountBackup.target(staged, name)) {}
                        // Alles andere (auch Schlüssel – die gehören nie hierher) bleibt liegen.
                    }
                }
                val buf = ByteArray(AccountBackup.BUFFER)
                while (plain.read(buf) >= 0) continue
            }
            val m = manifest ?: throw BackupException(BackupException.Reason.INCOMPLETE)
            val settings = pending ?: throw BackupException(BackupException.Reason.INCOMPLETE)
            val db = File(staged, "databases/${AccountBackup.DB_NAME}")
            if (!db.exists()) throw BackupException(BackupException.Reason.INCOMPLETE)
            AccountBackup.prepareDatabase(context, db, m, emptyList(), File(staged, "files"))
            File(staged, "files/${AccountBackup.PAIR_SETTINGS_FILE}").apply { parentFile?.mkdirs() }
                .writeText(json.encodeToString(PendingSettings.serializer(), settings))
            File(base, MANIFEST).writeText(json.encodeToString(AccountBackup.Manifest.serializer(), m))
            null
        } catch (e: BackupException) {
            Log.w(TAG, "Kopplungsdatei nicht übernommen: ${e.reason}", e)
            base.deleteRecursively()
            when (e.reason) {
                BackupException.Reason.NEWER_VERSION, BackupException.Reason.NEWER_DATABASE -> PairProtocol.Reason.NEWER_VERSION
                BackupException.Reason.NO_SPACE -> PairProtocol.Reason.NO_SPACE
                else -> PairProtocol.Reason.FAILED
            }
        } catch (e: Exception) {
            Log.w(TAG, "Kopplungsdatei nicht übernommen", e)
            base.deleteRecursively()
            PairProtocol.Reason.FAILED
        }
    }

    /**
     * Gibt die bereitgestellten Daten frei: Geräteschlüssel als device.bin (Zweitgerät von [list]s Konto), die neue Liste
     * für den ersten Start, dann READY – ab hier übernimmt der nächste Start das Konto.
     */
    suspend fun finalize(container: AppContainer, list: VerifiedDeviceList): Int? = withContext(Dispatchers.IO) {
        val base = AccountBackup.restoreDir(container.app)
        val staged = File(base, "staged")
        if (!File(base, MANIFEST).exists() || !staged.isDirectory) return@withContext PairProtocol.Reason.FAILED
        runCatching {
            File(staged, "files/${eu.threedns.meshup.data.IdentityStore.DEVICE_FILE}").writeBytes(
                container.identityStore.sealDevice(list.account.hexToBytes(), container.local.device.privateKey),
            )
            File(staged, "files/${AccountBackup.PAIR_LIST_FILE}").writeBytes(DeviceListCodec.encode(list.signed))
            FileOutputStream(File(base, "READY")).use {
                it.write(1)
                it.fd.sync()
            }
        }.fold(onSuccess = { null }, onFailure = {
            Log.e(TAG, "Freigabe fehlgeschlagen", it)
            base.deleteRecursively()
            PairProtocol.Reason.FAILED
        })
    }

    // ---------------------------------------------------------------- Nachladen (Phase 5a)

    /** Eintrag der Nachlade-Datei: welche Nachricht ([id], [kind]) welche Datei ([entry]) bekommt. */
    @Serializable
    data class MediaEntry(val id: String, val kind: Int, val entry: String)

    private const val MEDIA_INDEX = "media.json"

    /**
     * Foto oder Sprachnachricht in voller Größe – [relative] = Pfad unterhalb des App-Ordners auf dem Gerät mit den
     * Dateien. null für alles andere (Vorschauen, Video- und Linkbilder, Dateien).
     */
    fun fullMediaEntry(id: String, kind: Int, relative: String): MediaEntry? {
        if (relative.count { it == '/' } != 1) return null
        val ok = when (kind) {
            MessageKind.IMAGE -> relative.startsWith("media/") && !relative.endsWith(PREVIEW_SUFFIX) && !relative.endsWith("_thumb.jpg") && !relative.endsWith("_link.jpg")
            MessageKind.VOICE -> relative.startsWith("voice/")
            else -> false
        }
        return if (ok) MediaEntry(id, kind, "files/$relative") else null
    }

    /**
     * Gerät mit den Dateien: Nachlade-Datei für Gerät [device] mit den Fotos und Sprachnachrichten in voller Größe zu
     * [ids] nach [target]. Liefert die Zahl der Einträge; 0 = nichts davon da (dann gibt es keine Datei).
     */
    suspend fun exportMedia(container: AppContainer, device: ByteArray, target: File, ids: List<String>): Int = withContext(Dispatchers.IO) {
        val filesDir = container.app.filesDir.absolutePath
        val entries = container.db.messages().fullMedia(ids).mapNotNull { m ->
            val path = m.mediaPath?.takeIf { it.startsWith("$filesDir/") } ?: return@mapNotNull null
            val file = File(path).takeIf { it.isFile } ?: return@mapNotNull null
            fullMediaEntry(m.id, m.kind, path.removePrefix("$filesDir/"))?.let { it to file }
        }
        target.delete()
        if (entries.isEmpty()) return@withContext 0
        target.parentFile?.mkdirs()
        try {
            writeMedia(FileOutputStream(target), device, entries)
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
        entries.size
    }

    /** Schreibt die Nachlade-Datei verschlüsselt an [device] nach [out] und schließt [out]. */
    suspend fun writeMedia(out: OutputStream, device: ByteArray, entries: List<Pair<MediaEntry, File>>) {
        val writer = BackupFormat.writer(BufferedOutputStream(out, AccountBackup.IO_BUFFER), BackupFormat.recipientForKey(device))
        ZipOutputStream(writer).use { zip ->
            zip.setLevel(Deflater.BEST_SPEED)
            zip.putEntry(MEDIA_INDEX, AccountBackup.json.encodeToString(ListSerializer(MediaEntry.serializer()), entries.map { it.first }).toByteArray())
            // Fotos und Sprachnachrichten sind schon komprimiert.
            zip.setLevel(Deflater.NO_COMPRESSION)
            for ((entry, file) in entries) {
                coroutineContext.ensureActive()
                require(allowedEntry(entry.entry)) { "${entry.entry} gehört nicht in die Nachlade-Datei" }
                zip.putFile(entry.entry, file, {})
            }
            zip.finish()
            writer.finish()
        }
    }

    /**
     * Nachlade-Datei mit [privateKey] öffnen und nach [dir] auspacken – nur Fotos und Sprachnachrichten, nie außerhalb.
     * Liefert die Einträge, deren Datei da ist.
     */
    fun readMedia(input: InputStream, privateKey: ByteArray, dir: File): List<Pair<MediaEntry, File>> {
        val plain = BackupFormat.open(BufferedInputStream(input, AccountBackup.IO_BUFFER)).decryptWith(privateKey)
        var index: List<MediaEntry> = emptyList()
        val files = HashMap<String, File>()
        ZipInputStream(plain).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val name = entry.name
                when {
                    name == MEDIA_INDEX -> index = AccountBackup.json.decodeFromString(ListSerializer(MediaEntry.serializer()), zip.readBytes().decodeToString())
                    allowedEntry(name) && (name.startsWith("files/media/") || name.startsWith("files/voice/")) -> {
                        val target = AccountBackup.target(dir, name)
                        zip.extract(target) {}
                        files[name] = target
                    }
                }
            }
            // Bis zum Ende lesen: erst das letzte Stück beweist, dass nichts fehlt.
            val buf = ByteArray(AccountBackup.BUFFER)
            while (plain.read(buf) >= 0) continue
        }
        return index.mapNotNull { e -> files[e.entry]?.let { e to it } }
    }

    /**
     * Neues Gerät: Nachlade-Datei [archive] übernehmen – Fotos ersetzen ihre Vorschau vom Koppeln, Sprachnachrichten
     * bekommen ihre Tondatei. Liefert, wie viele Nachrichten etwas bekamen.
     */
    suspend fun applyMedia(container: AppContainer, archive: File): Int = withContext(Dispatchers.IO) {
        val context = container.app
        val filesDir = context.filesDir.absolutePath
        val work = File(context.cacheDir, "media-fetch").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val entries = archive.inputStream().use { readMedia(it, container.local.device.privateKey, work) }
            val messages = container.db.messages()
            var applied = 0
            for ((entry, source) in entries) {
                val dir = if (entry.kind == MessageKind.VOICE) "voice" else "media"
                val name = entry.id.filter { it.isLetterOrDigit() || it == '-' }.take(80)
                val target = File(context.filesDir, "$dir/$name-${Crypto.randomBytes(6).toHex()}.${source.extension.ifBlank { "bin" }}")
                target.parentFile?.mkdirs()
                if (!source.renameTo(target)) source.copyTo(target, overwrite = true)
                val before = messages.get(entry.id)?.mediaPath
                val updated = when (entry.kind) {
                    MessageKind.IMAGE -> messages.replacePreview(entry.id, target.absolutePath, PREVIEW_SUFFIX)
                    MessageKind.VOICE -> messages.setVoicePath(entry.id, target.absolutePath)
                    else -> 0
                }
                if (updated == 0) {
                    target.delete()
                    continue
                }
                applied++
                // Die Vorschau vom Koppeln braucht es nicht mehr.
                before?.takeIf { it.endsWith(PREVIEW_SUFFIX) && it.startsWith("$filesDir/") }?.let { File(it).delete() }
            }
            applied
        } finally {
            work.deleteRecursively()
        }
    }

    /** Abgebrochen: Bereitgestelltes wegräumen (nur, solange es nicht freigegeben ist). */
    fun discard(context: Context) {
        val base = AccountBackup.restoreDir(context)
        if (!File(base, "READY").exists()) base.deleteRecursively()
    }

    /**
     * Erster Start nach dem Koppeln (vor der Oberfläche): die neue Liste mit diesem Gerät übernehmen, dann Konto-
     * Einstellungen und Gerätenamen. Danach sind die Hilfsdateien weg.
     */
    suspend fun applyPending(container: AppContainer, notes: OwnDeviceNotes) {
        val files = container.app.filesDir
        val listFile = File(files, AccountBackup.PAIR_LIST_FILE)
        if (listFile.exists()) {
            val signed = DeviceListCodec.decode(listFile.readBytes())
            if (signed == null || !container.deviceLists.adoptOwn(signed)) Log.e(TAG, "Liste vom Koppeln nicht übernommen")
            listFile.delete()
        }
        val settingsFile = File(files, AccountBackup.PAIR_SETTINGS_FILE)
        if (settingsFile.exists()) {
            runCatching {
                val pending = AccountBackup.json.decodeFromString(PendingSettings.serializer(), settingsFile.readText())
                val old = pending.filesDir
                val new = files.absolutePath
                container.settings.applyAccountSettings(pending.account) { path -> path?.let { if (old != new && it.startsWith("$old/")) new + it.removePrefix(old) else it } }
                notes.merge(pending.names)
                // Phase 5b: Zeitpunkt des Schnappschusses dauerhaft merken – was danach am Hauptgerät geschah, kommt nach.
                container.deviceLists.primaryDevice()?.takeIf { it != container.local.deviceId }?.let { primary ->
                    notes.setPaired(primary, pending.snapshotAt, System.currentTimeMillis())
                    Log.i(TAG, "Gekoppelt mit Schnappschuss vom ${pending.snapshotAt} – Späteres kommt vom Hauptgerät nach")
                }
            }.onFailure { Log.e(TAG, "Einstellungen vom Koppeln nicht übernommen", it) }
            settingsFile.delete()
        }
    }
}
