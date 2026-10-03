package eu.threedns.meshup.devices

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.BuildConfig
import eu.threedns.meshup.backup.AccountBackup
import eu.threedns.meshup.backup.AccountBackup.extract
import eu.threedns.meshup.backup.AccountBackup.putEntry
import eu.threedns.meshup.backup.AccountBackup.putFile
import eu.threedns.meshup.backup.BackupException
import eu.threedns.meshup.backup.BackupFormat
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.data.AccountSettings
import eu.threedns.meshup.data.db.DB_VERSION
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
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
 * files/media/…              Vorschaubilder: Fotos verkleinert (…_preview.jpg), Video- und Linkbilder wie sie sind
 * ```
 * Medien in voller Größe (Fotos, Sprachnachrichten, Videos, Dateien) kommen nicht mit – das neue Gerät zeigt sie als
 * nicht verfügbar; holen kann es sie später per P2P (Phase 5).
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

    /** Verzeichnisse, die ganz mitkommen. */
    private val IMAGE_DIRS = listOf("avatars", "banners")

    /**
     * Bereinigung des Schnappschusses vor dem Senden. Was nur zu diesem Gerät gehört oder sich nicht übertragen lässt,
     * bleibt hier: Pseudonyme und ihre anonymen Gruppen, Umschläge und Quittungsgeheimnisse (an die Schlüssel dieses
     * Geräts gebunden), geplante Nachrichten (Wecker hier – sonst gingen sie doppelt raus), Notrufe, Status (24 Stunden;
     * Phase 4 gleicht sie ab), Entwürfe und Sterne. Eigene Live-Standorte teilt weiter dieses Gerät.
     * `?` ist die aktuelle Zeit.
     */
    val CLEANUP: List<String> = listOf(
        "DELETE FROM messages WHERE conversationId IN (SELECT id FROM conversations WHERE selfKey IS NOT NULL)",
        "DELETE FROM group_members WHERE groupId IN (SELECT id FROM conversations WHERE selfKey IS NOT NULL)",
        "DELETE FROM group_bans WHERE groupId IN (SELECT id FROM conversations WHERE selfKey IS NOT NULL)",
        "DELETE FROM pins WHERE conversationId IN (SELECT id FROM conversations WHERE selfKey IS NOT NULL)",
        "DELETE FROM conversations WHERE selfKey IS NOT NULL",
        "DELETE FROM identities",
        "DELETE FROM envelopes",
        "DELETE FROM tombstones",
        "DELETE FROM scheduled_messages",
        "DELETE FROM sos_responses",
        "DELETE FROM sos_alerts",
        "DELETE FROM story_views",
        "DELETE FROM stories",
        "UPDATE conversations SET draft = NULL",
        "UPDATE messages SET starredAt = 0",
        "UPDATE messages SET liveUntil = ? WHERE outgoing = 1 AND liveUntil > ?",
        // „Einmal ansehen“ ließe sich sonst auf jedem Gerät einmal öffnen.
        "UPDATE messages SET mediaPath = NULL WHERE viewOnce = 1",
        "DELETE FROM reactions WHERE messageId NOT IN (SELECT id FROM messages)",
        "DELETE FROM polls WHERE messageId NOT IN (SELECT id FROM messages)",
        "DELETE FROM poll_votes WHERE messageId NOT IN (SELECT id FROM messages)",
        "DELETE FROM receipts WHERE messageId NOT IN (SELECT id FROM messages)",
        "DELETE FROM receipt_envelopes WHERE messageId NOT IN (SELECT id FROM messages)",
        "DELETE FROM files WHERE messageId IS NOT NULL AND messageId NOT IN (SELECT id FROM messages)",
    )

    /** Was zum Konto gehört, aber nicht in der Datenbank steht: Einstellungen und die Namen der eigenen Geräte. */
    @Serializable
    class PendingSettings(
        val account: AccountSettings,
        /** App-Ordner des Hauptgeräts – Bildpfade in [account] beginnen damit. */
        val filesDir: String,
        /** Geräteschlüssel → Name (lokal am Hauptgerät vergeben bzw. beim Koppeln gemeldet). */
        val names: Map<String, String> = emptyMap(),
    )

    /** Welche Datei eines Nachrichtenbilds wie mitkommt. */
    enum class MediaCopy { AS_IS, PREVIEW, SKIP }

    /**
     * Fotos werden verkleinert, Vorschaubilder von Videos und Dateien sowie Linkbilder kommen wie sie sind, alles andere
     * (Sprachnachrichten, Dateien in voller Größe) bleibt hier. [relative] = Pfad unterhalb des App-Ordners.
     */
    fun mediaCopy(relative: String, kind: Int?): MediaCopy = when {
        !relative.startsWith("media/") || relative.count { it == '/' } != 1 -> MediaCopy.SKIP
        relative.endsWith("_thumb.jpg") || relative.endsWith("_link.jpg") || relative.endsWith(PREVIEW_SUFFIX) -> MediaCopy.AS_IS
        kind == MessageKind.IMAGE -> MediaCopy.PREVIEW
        else -> MediaCopy.SKIP
    }

    /** Name der Vorschau zu einem Foto – am Namen erkennt Phase 5 später, was noch in voller Größe fehlt. */
    fun previewName(relative: String): String = relative.removeSuffix(".jpg") + PREVIEW_SUFFIX

    const val PREVIEW_SUFFIX = "_preview.jpg"

    // ---------------------------------------------------------------- Hauptgerät

    /**
     * Baut die Kopplungsdatei für Gerät [device] (öffentlicher Schlüssel) nach [target]. [names] = Namen der eigenen
     * Geräte. Liefert die Größe. Bei Fehler oder Abbruch bleibt nichts liegen.
     */
    suspend fun export(container: AppContainer, device: ByteArray, target: File, names: Map<String, String>): Long = withContext(Dispatchers.IO) {
        val context = container.app
        val work = File(context.cacheDir, "pair-export").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            AccountBackup.snapshotDatabase(context, work)
            val media = cleanSnapshot(context, File(work, AccountBackup.DB_NAME), File(work, "media"))
            // Nach dem Bereinigen (VACUUM) – ein WAL der Kopie (Android 10) ist dann meist eingearbeitet.
            val dbFiles = listOf(AccountBackup.DB_NAME, "${AccountBackup.DB_NAME}-wal").map { File(work, it) }
                .filter { it.isFile && it.length() > 0 }.map { "db/${it.name}" to it }
            val images = IMAGE_DIRS.flatMap { dir ->
                val root = File(context.filesDir, dir)
                root.walkTopDown().filter { it.isFile }.map { "files/$dir/" + it.relativeTo(root).path to it }.toList()
            }
            val files = images + media
            val pending = PendingSettings(container.settings.accountSettings(), context.filesDir.absolutePath, names)
            val manifest = AccountBackup.Manifest(
                format = AccountBackup.FORMAT,
                createdAt = System.currentTimeMillis(),
                publicKey = container.myKey,
                name = container.settings.profile.value.name,
                filesDir = context.filesDir.absolutePath,
                media = false,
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
     * Schreibt die Einträge verschlüsselt an [device] nach [out] und schließt [out]. Ohne Kontoschlüssel: Einträge
     * unter keys/ gibt es hier nicht.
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
                require(!name.startsWith("keys/")) { "Schlüssel gehören nicht in die Kopplungsdatei" }
                // Bilder sind schon komprimiert, die Datenbank nicht.
                zip.setLevel(if (name.startsWith("db/")) Deflater.BEST_SPEED else Deflater.NO_COMPRESSION)
                zip.putFile(name, file) {}
            }
            zip.finish()
            writer.finish()
        }
    }

    /**
     * Bereinigt den Schnappschuss ([CLEANUP]) und sammelt die Bilder der verbliebenen Nachrichten: Fotos als Vorschau
     * nach [previews] (der Schnappschuss zeigt dann auf …_preview.jpg), Video- und Linkbilder wie sie sind.
     */
    private fun cleanSnapshot(context: Context, db: File, previews: File): List<Pair<String, File>> {
        val filesDir = context.filesDir.absolutePath
        val out = LinkedHashMap<String, File>()
        val sql = SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            val now = System.currentTimeMillis()
            sql.beginTransaction()
            try {
                for (statement in CLEANUP) {
                    if (statement.contains('?')) sql.execSQL(statement, arrayOf<Any>(now, now)) else sql.execSQL(statement)
                }
                val rows = sql.rawQuery(
                    "SELECT mediaPath, kind FROM messages WHERE mediaPath IS NOT NULL UNION ALL SELECT linkImagePath, NULL FROM messages WHERE linkImagePath IS NOT NULL",
                    null,
                ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to (if (c.isNull(1)) null else c.getInt(1))) } }
                for ((path, kind) in rows.distinctBy { it.first }) {
                    if (!path.startsWith("$filesDir/")) continue
                    val relative = path.removePrefix("$filesDir/")
                    val source = File(path)
                    if (!source.isFile) continue
                    when (mediaCopy(relative, kind)) {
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

    /** Verkleinertes JPEG (längere Seite höchstens [PREVIEW_SIDE]). false = kein lesbares Bild. */
    private fun preview(source: File, target: File): Boolean = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, bounds)
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) return false
        var sample = 1
        while (longest / (sample * 2) >= PREVIEW_SIDE) sample *= 2
        val decoded = BitmapFactory.decodeFile(source.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return false
        val scale = PREVIEW_SIDE.toFloat() / maxOf(decoded.width, decoded.height)
        val bitmap = if (scale < 1f) Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt().coerceAtLeast(1), (decoded.height * scale).toInt().coerceAtLeast(1), true) else decoded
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
                        name.startsWith("files/") && name.removePrefix("files/").substringBefore('/') in IMAGE_DIRS + "media" ->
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
            }.onFailure { Log.e(TAG, "Einstellungen vom Koppeln nicht übernommen", it) }
            settingsFile.delete()
        }
    }
}
