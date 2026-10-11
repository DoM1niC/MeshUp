package eu.threedns.meshup.data

import android.content.Context
import android.net.Uri
import android.util.Log
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.AudioFiles
import eu.threedns.meshup.files.ClipRange
import eu.threedns.meshup.files.GifMedia
import eu.threedns.meshup.files.MediaCompressor
import eu.threedns.meshup.files.MediaSniffer
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Kopien geplanter Fotos, Videos und Dateien bis zum Senden ([ScheduledMedia]): je geplanter Nachricht ein Ordner
 * filesDir/scheduled/<ID>/ mit den Teilen und einem kleinen Vorschaubild für die Liste und den Computer ([thumbOf]). Im
 * App-Speicher statt im Cache – den darf Android vor dem Zeitpunkt leeren. Weg ist der Ordner nach dem Löschen bzw. Senden
 * (ScheduledMessages; bleibt ein Teil zum „Erneut senden“ stehen, bis zum nächsten Start); was sonst übrig bleibt (Chat
 * gelöscht, App mitten im Kopieren beendet), räumt [sweep] beim Start auf.
 */
class ScheduledFiles(private val context: Context, private val compressor: MediaCompressor) {
    /** Ein Teil vor dem Kopieren: die Quelle und was der Sendedialog dazu weiß. */
    data class Source(
        val uri: Uri,
        /** [ScheduledMedia.IMAGE], [ScheduledMedia.VIDEO] oder [ScheduledMedia.FILE]. */
        val kind: String,
        val caption: String? = null,
        val clip: ClipRange? = null,
        val name: String? = null,
        val mime: String? = null,
        val mentions: String? = null,
    )

    private val root: File get() = File(context.filesDir, DIR)

    fun dirOf(id: String) = File(root, id)

    fun fileOf(id: String, part: ScheduledMedia.Part) = File(dirOf(id), part.file)

    /** Vorschaubild für Liste und Computer – der Name ist je Nachricht eindeutig (der Computer holt Bilder unter dem Dateinamen). */
    fun thumbOf(id: String) = File(dirOf(id), "thumb-$id.jpg")

    /**
     * [sources] nach [dirOf] kopieren, dazu das Vorschaubild des ersten Teils. [onProgress] 0..1 nach Bytes. Wirft, wenn eine
     * Quelle nicht (mehr) lesbar ist oder der Platz nicht reicht – der Ordner ist dann wieder weg.
     */
    suspend fun copyIn(id: String, sources: List<Source>, onProgress: (Float) -> Unit = {}): List<ScheduledMedia.Part> = withContext(Dispatchers.IO) {
        val dir = dirOf(id)
        try {
            dir.mkdirs()
            val sizes = sources.map { compressor.sizeOf(it.uri).coerceAtLeast(0) }
            val total = sizes.sum()
            if (total > 0 && dir.usableSpace < total + FREE_RESERVE) throw IOException(Strings.get(R.string.sched_media_no_space))
            var done = 0L
            val parts = sources.mapIndexed { i, s ->
                val name = s.name ?: compressor.nameOf(s.uri) ?: s.uri.lastPathSegment
                val mime = s.mime ?: compressor.mimeOf(s.uri)
                val file = File(dir, ScheduledMedia.fileName(i, name, mime))
                val input = compressor.open(s.uri) ?: throw FileNotFoundException(s.uri.toString())
                val base = done
                val size = input.use { from ->
                    file.outputStream().use { to ->
                        val buffer = ByteArray(COPY_BUFFER)
                        var copied = 0L
                        while (true) {
                            ensureActive()
                            val n = from.read(buffer)
                            if (n < 0) break
                            to.write(buffer, 0, n)
                            copied += n
                            if (total > 0) onProgress(((base + copied).toFloat() / total).coerceIn(0f, 1f))
                        }
                        copied
                    }
                }
                done += size
                partOf(file, s, name, mime, size)
            }
            writeThumbnail(id, parts)
            parts
        } catch (e: Throwable) {
            dir.deleteRecursively()
            throw e
        }
    }

    /**
     * Fertige Dateien übernehmen (Uploads vom Computer): verschieben statt kopieren – sie liegen schon auf dem Handy. Wirft wie
     * [copyIn]; dann ist der Ordner wieder weg, die Uploads bleiben, wo sie waren.
     */
    suspend fun adopt(id: String, files: List<Pair<File, Source>>): List<ScheduledMedia.Part> = withContext(Dispatchers.IO) {
        val dir = dirOf(id)
        try {
            dir.mkdirs()
            val parts = files.mapIndexed { i, (from, s) ->
                val name = s.name ?: from.name
                val mime = s.mime
                val file = File(dir, ScheduledMedia.fileName(i, name, mime))
                if (!from.renameTo(file)) {
                    from.copyTo(file, overwrite = true)
                    from.delete()
                }
                partOf(file, s, name, mime, file.length())
            }
            writeThumbnail(id, parts)
            parts
        } catch (e: Throwable) {
            dir.deleteRecursively()
            throw e
        }
    }

    private fun partOf(file: File, s: Source, name: String?, mime: String?, size: Long) = ScheduledMedia.Part(
        file = file.name,
        kind = s.kind,
        name = name,
        mime = mime,
        size = size,
        caption = s.caption?.trim()?.ifBlank { null },
        mentions = s.mentions,
        // GIF erst am Inhalt: Der gemeldete Typ fehlt oft (Tastatur, Upload).
        gif = s.kind == ScheduledMedia.IMAGE && runCatching { file.inputStream().use { GifMedia.looksLikeGif(MediaSniffer.head(it)) } }.getOrDefault(false),
        clipStartMs = s.clip?.startMs,
        clipEndMs = s.clip?.endMs,
    )

    /** Vorschaubild des ersten Teils: Foto bzw. erstes Bild eines Videos, bei Musik das Cover; sonst keins (dann ein Symbol). */
    private fun writeThumbnail(id: String, parts: List<ScheduledMedia.Part>) {
        val first = parts.firstOrNull { it.visual } ?: parts.firstOrNull() ?: return
        val uri = Uri.fromFile(fileOf(id, first))
        val jpeg = runCatching {
            when {
                first.kind == ScheduledMedia.VIDEO -> compressor.thumbnail(uri, "video/*", THUMB_SIDE)?.first
                first.kind == ScheduledMedia.IMAGE -> compressor.thumbnail(uri, "image/*", THUMB_SIDE)?.first
                first.mime?.startsWith("image/") == true || first.mime?.startsWith("video/") == true -> compressor.thumbnail(uri, first.mime, THUMB_SIDE)?.first
                AudioFiles.isAudio(first.mime, first.name) -> compressor.probeAudio(uri)?.coverJpeg(80)
                else -> null
            }
        }.getOrNull() ?: return
        runCatching { thumbOf(id).writeBytes(jpeg) }.onFailure { Log.w(TAG, "Vorschaubild der geplanten Nachricht", it) }
    }

    fun delete(id: String) {
        if (id.isBlank() || id.contains('/') || id.startsWith(".")) return
        dirOf(id).deleteRecursively()
    }

    /** Beim Start: Ordner, zu denen es keine geplante Nachricht ([known]) mehr gibt ([orphans]). Liefert ihre Zahl. */
    suspend fun sweep(known: Set<String>, now: Long = System.currentTimeMillis()): Int = withContext(Dispatchers.IO) {
        val dirs = root.listFiles()?.filter { it.isDirectory }.orEmpty()
        val gone = orphans(dirs.map { StorageRules.Entry(it.name, it.lastModified()) }, known, now)
        gone.count { File(root, it).deleteRecursively() }.also { if (it > 0) Log.i(TAG, "$it verwaiste Kopie(n) geplanter Nachrichten gelöscht") }
    }

    companion object {
        private const val TAG = "ScheduledFiles"
        const val DIR = "scheduled"

        /** So viel soll nach dem Kopieren noch frei sein. */
        private const val FREE_RESERVE = 50L * 1024 * 1024
        private const val COPY_BUFFER = 64 * 1024
        private const val THUMB_SIDE = 320

        /** Jüngere Ordner bleiben: Sie werden womöglich gerade befüllt (die Zeile kommt erst nach dem Kopieren). */
        const val ORPHAN_MIN_AGE_MS = 3600_000L

        /** Ordner ohne geplante Nachricht, die älter als [ORPHAN_MIN_AGE_MS] sind. */
        fun orphans(dirs: List<StorageRules.Entry>, known: Set<String>, now: Long): List<String> =
            dirs.filter { it.name !in known && StorageRules.olderThan(it.modified, now, ORPHAN_MIN_AGE_MS) }.map { it.name }
    }
}
