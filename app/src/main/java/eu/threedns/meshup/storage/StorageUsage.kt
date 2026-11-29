package eu.threedns.meshup.storage

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Process
import android.os.StatFs
import android.os.storage.StorageManager
import android.util.Log
import eu.threedns.meshup.data.FeedRepository
import eu.threedns.meshup.data.Feeds
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.files.FileTransfers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File

/** Speicher des Geräts und von MeshUp für den Balken oben in „Speicher verwalten“. */
data class DeviceSpace(val total: Long, val free: Long, val app: Long, val media: Long) {
    val bar: List<Float> get() = StorageItems.bar(total, free, app, media)
}

/**
 * „Speicher verwalten“ wie bei WhatsApp: was die Medien je Chat belegen, „Größer als 5 MB“, Weitergeleitetes, und Löschen nur
 * auf diesem Gerät. Gezählt wird im Hintergrund ([refresh]) aus der Datenbank – P2P-Dateien mit ihrer Größe von dort, Fotos,
 * Sprachnachrichten und Vorschaubilder über gemerkte Dateigrößen ([SizeIndex]; gemessen wird nur, was neu ist). Das Ergebnis
 * ([report]) bleibt gespeichert und steht beim nächsten Öffnen sofort da.
 *
 * Löschen ([delete]) lässt die Nachrichten stehen – wie die App fehlende Dateien heute schon zeigt: Ein Foto wird zum Platzhalter
 * (wie nach einem Backup ohne die Datei), eine Datei bzw. ein Video gilt wieder als „nicht geladen“ und lädt auf Antippen neu von
 * Geräten, die sie noch haben (P2P, wie nach einem Backup ohne Videos). Nie gelöscht: „Einmal ansehen“, Vorschauen vom Koppeln
 * eines Zweitgeräts, eigene Dateien, die noch nicht zugestellt sind, Dateien eines Status, geplante Nachrichten (eigene Kopien
 * unter filesDir/scheduled) und alles, worauf außer den gewählten Nachrichten noch etwas zeigt.
 *
 * Der Feed ist ein eigener Posten (StorageReport.feed): Fotos, Vorschau- und Linkbilder, Videos und GIFs der Beiträge.
 * [deleteFeedMedia] entfernt die Beiträge anderer mit Medien von diesem Gerät; eigene bleiben.
 */
class StorageUsage(
    private val context: Context,
    private val db: AppDatabase,
    private val transfers: () -> FileTransfers,
    private val scope: CoroutineScope,
    val caches: StorageCaches,
    private val feeds: () -> FeedRepository,
) {
    private val dir = File(context.noBackupFilesDir, "storage")
    private val sizes = SizeIndex(File(dir, "sizes.bin"))
    private val reportFile = File(dir, "report.json")
    private val json = Json { ignoreUnknownKeys = true }

    /** Zählung und Löschen nacheinander – beide benutzen [sizes]. */
    private val lock = Mutex()

    private val _report = MutableStateFlow<StorageReport?>(null)
    val report: StateFlow<StorageReport?> = _report.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    @Volatile private var scanJob: Job? = null

    /** Gespeichertes Ergebnis laden (falls noch nicht da) und neu zählen. */
    fun refresh() {
        if (scanJob?.isActive == true) return
        scanJob = scope.launch(Dispatchers.IO) {
            _scanning.value = true
            try {
                if (_report.value == null) _report.value = runCatching { json.decodeFromString(StorageReport.serializer(), reportFile.readText()) }.getOrNull()
                val report = lock.withLock { scan() }
                _report.value = report
                runCatching {
                    dir.mkdirs()
                    val tmp = File(reportFile.path + ".tmp")
                    tmp.writeText(json.encodeToString(StorageReport.serializer(), report))
                    check(tmp.renameTo(reportFile))
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "Zählung fehlgeschlagen", e)
            } finally {
                _scanning.value = false
            }
        }
    }

    private suspend fun scan(): StorageReport {
        val started = System.currentTimeMillis()
        val rows = db.storage().storageRows()
        val items = rows.map { StorageItems.of(it, sizes::size) }
        val stories = db.storage().storyMedia()
        val storyBytes = stories.sumOf { s ->
            (s.mediaPath?.let(sizes::size) ?: 0) + (s.linkImagePath?.let(sizes::size) ?: 0) + (s.fileBytes ?: 0)
        }
        val referenced = HashSet<String>()
        rows.forEach { r ->
            r.mediaPath?.let(referenced::add)
            r.linkImagePath?.let(referenced::add)
        }
        stories.forEach { s ->
            s.mediaPath?.let(referenced::add)
            s.linkImagePath?.let(referenced::add)
        }
        val feedRows = db.storage().feedMedia()
        val feed = StorageItems.feed(feedRows, feeds().myKey, feedPhotoBytes(), sizes::size)
        feedRows.forEach { referenced += Feeds.mediaPaths(it.mediaPath, it.moreMedia, it.linkImagePath) }
        sizes.retain(referenced)
        sizes.save()
        val report = StorageItems.summarize(items, System.currentTimeMillis(), storyBytes, feed)
        Log.i(TAG, "Gezählt: ${rows.size} Nachrichten mit Medien, ${report.chats.size} Chats in ${System.currentTimeMillis() - started} ms")
        return report
    }

    /** Kacheln für [filter] (ein Chat bzw. alle Chats), mit Größe. */
    suspend fun items(filter: StorageFilter): List<StorageItem> = withContext(Dispatchers.IO) {
        lock.withLock {
            val rows = when (filter) {
                is StorageFilter.Chat -> db.storage().storageRows(filter.conversationId)
                else -> db.storage().storageRows()
            }
            val items = StorageItems.select(rows.map { StorageItems.of(it, sizes::size) }, filter)
            sizes.save()
            items
        }
    }

    /** Speicher des Geräts und von MeshUp; [media] aus der letzten Zählung. */
    suspend fun device(media: Long): DeviceSpace = withContext(Dispatchers.IO) {
        val stat = runCatching { StatFs(context.filesDir.path) }.getOrNull()
        val total = stat?.totalBytes ?: 0
        val free = stat?.availableBytes ?: 0
        DeviceSpace(total, free, appBytes() ?: media, media)
    }

    /** Alles von MeshUp (App, Daten, Cache) laut System – die eigene App braucht dafür keine Berechtigung. */
    private fun appBytes(): Long? = runCatching {
        val manager = context.getSystemService(StorageStatsManager::class.java) ?: return null
        val stats = manager.queryStatsForUid(StorageManager.UUID_DEFAULT, Process.myUid())
        stats.appBytes + stats.dataBytes + stats.cacheBytes
    }.onFailure { Log.w(TAG, "Speicher der App nicht abfragbar", it) }.getOrNull()

    /**
     * Medien von [items] auf diesem Gerät löschen (die Nachrichten bleiben, siehe oben). Liefert die freigegebenen Bytes; danach
     * wird neu gezählt.
     */
    suspend fun delete(items: List<StorageItem>): Long = withContext(Dispatchers.IO) {
        val chosen = items.filter { it.deletable }
        var freed = 0L
        lock.withLock {
            val dao = db.storage()
            // Fotos: in allen Nachrichten, die dieselbe Datei zeigen (Kopien einer Rundnachricht), zum Platzhalter.
            val photos = chosen.filter { it.type == MediaType.PHOTO && it.fileId == null }.mapNotNull { it.path }.distinct()
            photos.chunked(MAX_SQL_IDS).forEach { chunk ->
                dao.forgetPhotos(chunk)
                freed += deleteUnreferenced(chunk)
            }
            // Dateien und lange Sprachnachrichten: Blöcke weg, „nicht geladen“ – außer sie gehören (auch) zu einem Status.
            val files = chosen.mapNotNull { it.fileId }.distinct()
            val storyFiles = files.chunked(MAX_SQL_IDS).flatMap { dao.storyFiles(it) }.toSet()
            for (fileId in files) {
                if (fileId in storyFiles) continue
                val voices = chosen.filter { it.fileId == fileId && it.type == MediaType.VOICE }.mapNotNull { it.path }.distinct()
                if (voices.isNotEmpty()) {
                    dao.forgetVoiceOfFile(fileId)
                    freed += deleteUnreferenced(voices)
                }
                freed += runCatching { transfers().discardLocal(fileId) }.onFailure { Log.w(TAG, "Datei $fileId nicht gelöscht", it) }.getOrDefault(0L)
            }
            sizes.save()
        }
        Log.i(TAG, "${chosen.size} Medien gelöscht, $freed Bytes frei")
        refresh()
        freed
    }

    /**
     * Feed: die Beiträge anderer, an denen Medien hängen, samt Fotos, Linkbildern, Videos und GIFs von diesem Gerät entfernen
     * (FeedRepository.deleteForeignMedia) – eigene Beiträge und die Kommentare darunter bleiben. Liefert die freigegebenen
     * Bytes; danach wird neu gezählt.
     */
    /** Was von den Foto-Dateien des Feeds (Fotos in hoher Qualität) hier liegt, je Datei-ID. */
    private suspend fun feedPhotoBytes(): Map<String, Long> = db.storage().feedPhotoBytes().associate { it.fileId to it.bytes }

    suspend fun deleteFeedMedia(): Long = withContext(Dispatchers.IO) {
        val freed = lock.withLock {
            val me = feeds().myKey
            val before = StorageItems.feed(db.storage().feedMedia(), me, feedPhotoBytes(), sizes::size).bytes
            val posts = feeds().deleteForeignMedia()
            val after = StorageItems.feed(db.storage().feedMedia(), me, feedPhotoBytes(), sizes::size).bytes
            sizes.save()
            Log.i(TAG, "Feed: $posts Beiträge anderer mit Medien gelöscht, ${before - after} Bytes frei")
            (before - after).coerceAtLeast(0)
        }
        refresh()
        freed
    }

    /**
     * Löscht die Dateien unter [paths], auf die nichts mehr zeigt (keine Nachricht, kein Status) – nur in den Medienordnern.
     *
     * Gespeicherte Sticker hängen nicht daran: data.StickerStore hält eigene Kopien unter filesDir/stickers.
     */
    private suspend fun deleteUnreferenced(paths: List<String>): Long {
        val still = db.storage().stillReferenced(paths).toHashSet()
        val roots = MEDIA_DIRS.map { File(context.filesDir, it).canonicalPath + File.separator }
        var freed = 0L
        val gone = ArrayList<String>()
        for (path in paths) {
            if (path in still) continue
            val file = File(path)
            if (roots.none { file.canonicalPath.startsWith(it) }) continue
            val length = file.length()
            if (file.delete()) {
                freed += length
                gone += path
            }
        }
        sizes.forget(gone)
        return freed
    }

    private companion object {
        const val TAG = "StorageUsage"
        const val MAX_SQL_IDS = 500

        /** Ordner von MediaFiles, aus denen „Speicher verwalten“ löschen darf (Fotos, Tondateien langer Sprachnachrichten). */
        val MEDIA_DIRS = listOf("media", "voice")
    }
}
