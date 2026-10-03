package eu.threedns.meshup.audio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.util.Log
import android.util.LruCache
import eu.threedns.meshup.desktop.ChunkSource
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.files.MediaSniffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt

/** Was in den Tags einer Tondatei steht. [cover]: eingebettetes Bild, verkleinert auf höchstens [AudioTags.COVER_SIZE]. */
class AudioTags(
    val title: String?,
    val artist: String?,
    val albumArtist: String?,
    val album: String?,
    /** 0 = unbekannt. */
    val durationMs: Int,
    val cover: Bitmap?,
) {
    /** Fehlende Angaben aus LIST/INFO einer WAV-Datei ergänzen (die liest MediaMetadataRetriever nicht). */
    fun merged(info: WavInfo.Info?): AudioTags =
        if (info == null) this else AudioTags(title ?: info.title, artist ?: info.artist, albumArtist, album ?: info.album, durationMs, cover)

    /** Cover als JPEG (Vorschaubild beim Senden, Computer). */
    fun coverJpeg(quality: Int = 85): ByteArray? = cover?.let { b ->
        ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
    }

    companion object {
        /** Kantenlänge, auf die Cover verkleinert werden – reicht für Blase, Benachrichtigung und Sperrbildschirm. */
        const val COVER_SIZE = 384

        /** Tags aus einer geöffneten Quelle lesen (Datei im Speicher, Uri beim Senden). */
        fun from(r: MediaMetadataRetriever): AudioTags {
            fun meta(key: Int) = r.extractMetadata(key)
            return AudioTags(
                title = meta(MediaMetadataRetriever.METADATA_KEY_TITLE),
                artist = meta(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                albumArtist = meta(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                album = meta(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                durationMs = meta(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt() ?: 0,
                cover = runCatching { r.embeddedPicture }.getOrNull()?.let(::decodeCover),
            )
        }

        /** Eingebettetes Bild verkleinert dekodieren (große Cover nicht erst in voller Größe in den Speicher). */
        fun decodeCover(bytes: ByteArray): Bitmap? = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= COVER_SIZE) sample *= 2
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return null
            val scale = COVER_SIZE.toFloat() / max(decoded.width, decoded.height)
            if (scale >= 1f) {
                decoded
            } else {
                Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * scale).roundToInt().coerceAtLeast(1),
                    (decoded.height * scale).roundToInt().coerceAtLeast(1),
                    true,
                )
            }
        }.getOrNull()
    }
}

/**
 * Titel, Interpret, Dauer und Cover von Tondateien im Datei-Speicher ([FileTransfers]) – gelesen auf diesem Gerät aus
 * der Datei selbst, sobald sie ganz da ist: MediaMetadataRetriever über die Blöcke, die dafür einzeln entschlüsselt
 * werden (meist nur Anfang und Ende der Datei, Millisekunden). Gespeichert wird nichts – gemerkt nur im Speicher, nach
 * einem Neustart der App wird je Datei einmal neu gelesen.
 */
class AudioTagReader(private val transfers: FileTransfers) {
    private val cache = object : LruCache<String, AudioTags>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: AudioTags): Int = 1024 + (value.cover?.allocationByteCount ?: 0)
    }

    /** Ließ sich nicht lesen (kein Ton, beschädigt) – nicht immer wieder versuchen. */
    private val failed: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val running = ConcurrentHashMap<String, Deferred<AudioTags?>>()
    private val sniffed = ConcurrentHashMap<String, Boolean>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(2))
    private val _changes = MutableStateFlow(0)

    /** Zählt hoch, sobald [peek] etwas Neues gelesen hat (der Computer bekommt die Liste dann neu). */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    /** Schon gelesen? */
    fun cached(fileId: String): AudioTags? = cache.get(fileId)

    /** Tags der fertigen Datei – gemerkt oder jetzt gelesen; null, wenn sie sich nicht lesen lassen. */
    suspend fun read(fileId: String): AudioTags? {
        cache.get(fileId)?.let { return it }
        if (fileId in failed) return null
        // Faul gestartet: Laufen zwei Anfragen zugleich los, liest nur die, deren Auftrag in der Liste landet.
        val job = running.getOrPut(fileId) { scope.async(start = CoroutineStart.LAZY) { load(fileId) } }
        return try {
            job.await()
        } finally {
            running.remove(fileId, job)
        }
    }

    /** Für Listen: bekannt → sofort, sonst null und im Hintergrund lesen ([changes] meldet das Ergebnis). Nur fertige Dateien. */
    fun peek(fileId: String): AudioTags? {
        cache.get(fileId)?.let { return it }
        if (fileId !in failed && !running.containsKey(fileId)) {
            scope.launch { if (read(fileId) != null) _changes.update { it + 1 } }
        }
        return null
    }

    /**
     * Ist die fertige Datei Ton, obwohl ihr MIME nichts sagt („application/octet-stream“, keine Endung)? An den ersten
     * Bytes ([MediaSniffer]), gemerkt im Speicher.
     */
    suspend fun isAudio(fileId: String): Boolean = sniffed[fileId] ?: withContext(Dispatchers.IO) {
        // Erster Block noch nicht da: nichts merken, später noch einmal.
        val first = runCatching { transfers.readPlain(fileId, 0) }.getOrNull() ?: return@withContext false
        val audio = MediaSniffer.sniff(first.copyOf(minOf(first.size, MediaSniffer.HEAD_BYTES))) == MediaSniffer.Kind.AUDIO
        sniffed[fileId] = audio
        audio
    }

    private fun load(fileId: String): AudioTags? {
        val size = transfers.size(fileId)
        if (size <= 0) return null
        val r = MediaMetadataRetriever()
        return try {
            val chunks = transfers.chunkSize(fileId)
            r.setDataSource(ChunkSource(size, chunks) { transfers.readPlain(fileId, it) })
            val tags = AudioTags.from(r)
            // WAV: Titel und Interpret stehen in LIST/INFO.
            val wav = if (tags.title == null || tags.artist == null) {
                val source = ChunkSource(size, chunks) { transfers.readPlain(fileId, it) }
                WavInfo.read(size) { offset, length ->
                    val buffer = ByteArray(length)
                    val n = source.readAt(offset, buffer, 0, length)
                    if (n <= 0) null else buffer.copyOf(n)
                }
            } else {
                null
            }
            tags.merged(wav).also { cache.put(fileId, it) }
        } catch (e: Exception) {
            failed += fileId
            Log.w(TAG, "Tags von $fileId nicht lesbar: ${e.message}")
            null
        } finally {
            runCatching { r.release() }
        }
    }

    private companion object {
        const val TAG = "AudioTags"

        /** Höchstens so viel Speicher für gemerkte Tags samt Cover. */
        const val CACHE_BYTES = 12 * 1024 * 1024
    }
}
