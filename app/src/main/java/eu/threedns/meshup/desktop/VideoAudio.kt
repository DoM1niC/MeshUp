package eu.threedns.meshup.desktop

import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.util.Log
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.files.FileTransfers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Ob ein Video Ton hat (`file.audio` im Nachrichten-JSON) – damit der Computer kurze Videos ohne Ton
 * gleich wie GIFs zeigt und nicht erst beim ersten Abspielen. Gelesen wird mit
 * MediaMetadataRetriever (METADATA_KEY_HAS_AUDIO) aus der fertigen Datei, Block für Block aus
 * FileTransfers entschlüsselt – für eigene wie empfangene Videos. Gemerkt wird nur im Speicher: keine
 * Datenbankänderung, nach einem Neustart der App wird je Video einmal neu gelesen. Solange die Datei
 * nicht ganz auf dem Handy ist, bleibt es unbekannt (null) – dann erkennt es der Computer beim Abspielen.
 */
internal class VideoAudio(private val transfers: FileTransfers, private val scope: CoroutineScope) {
    private val known = ConcurrentHashMap<String, Boolean>()
    private val tried = ConcurrentHashMap.newKeySet<String>()
    private val probes = Dispatchers.IO.limitedParallelism(2)
    private val _changes = MutableStateFlow(0)

    /** Zählt hoch, sobald ein Ergebnis neu ist – der offene Chat schickt seine Liste dann neu. */
    val changes: StateFlow<Int> = _changes

    /** true/false, wenn bekannt; sonst null – fertige Videos werden dann im Hintergrund gelesen (einmal). */
    fun of(file: FileStatus): Boolean? {
        if (!file.mime.startsWith("video/")) return null
        known[file.fileId]?.let { return it }
        if (file.complete && tried.add(file.fileId)) {
            scope.launch(probes) {
                probe(file.fileId)?.let {
                    known[file.fileId] = it
                    _changes.update { n -> n + 1 }
                }
            }
        }
        return null
    }

    private fun probe(fileId: String): Boolean? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ChunkSource(transfers.size(fileId), transfers.chunkSize(fileId)) { transfers.readPlain(fileId, it) })
            // Ohne erkannte Bildspur lieber „unbekannt“ als fälschlich „ohne Ton“.
            if (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") return null
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
        } finally {
            r.release()
        }
    }.onFailure { Log.w(TAG, "Video $fileId nicht lesbar", it) }.getOrNull()

    private companion object {
        const val TAG = "VideoAudio"
    }
}

/**
 * Eine in Blöcke geteilte Datei für MediaMetadataRetriever: [read] liefert Block i (Klartext, alle
 * gleich groß außer dem letzten); der zuletzt gelesene bleibt im Speicher.
 */
internal class ChunkSource(private val total: Long, private val chunkSize: Int, private val read: (Int) -> ByteArray?) : MediaDataSource() {
    private var index = -1
    private var chunk: ByteArray? = null

    override fun getSize(): Long = total

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (length <= 0) return 0
        if (position < 0 || position >= total) return -1
        var done = 0
        while (done < length && position + done < total) {
            val at = position + done
            val i = (at / chunkSize).toInt()
            if (i != index) {
                chunk = read(i) ?: throw IOException("Block $i fehlt")
                index = i
            }
            val data = chunk!!
            val within = (at - i.toLong() * chunkSize).toInt()
            val n = minOf(length - done, data.size - within)
            if (n <= 0) break
            System.arraycopy(data, within, buffer, offset + done, n)
            done += n
        }
        return if (done > 0) done else -1
    }

    @Synchronized
    override fun close() {
        chunk = null
        index = -1
    }
}
