package eu.threedns.meshup.data

import eu.threedns.meshup.audio.AudioFiles
import eu.threedns.meshup.audio.AudioTagReader

/**
 * Was das Gerät für die Zeile einer Datei-Nachricht ([FilePreview]) aus der Datei selbst liest: Titel und Interpret von
 * Musik ([AudioTagReader]). Nur fertige (bzw. eigene) Dateien; gemerkt wird im Speicher des Lesers.
 */
class FileDetails(private val tags: AudioTagReader) {
    /** Gemerkt oder jetzt gelesen; null, wenn es nichts zu lesen gibt oder die Datei noch nicht ganz da ist ([ready]). */
    suspend fun read(fileId: String?, name: String?, mime: String?, ready: Boolean): FilePreview.Details? {
        if (fileId == null || !ready || !FilePreview.readsFile(name, mime)) return null
        return tags.read(fileId)?.let(::details)
    }

    /** Ohne zu warten: nur, was schon gelesen ist. */
    fun peek(fileId: String?, name: String?, mime: String?): FilePreview.Details? {
        if (fileId == null || !FilePreview.readsFile(name, mime)) return null
        return tags.cached(fileId)?.let(::details)
    }

    private fun details(t: eu.threedns.meshup.audio.AudioTags) = FilePreview.Details(t.title, AudioFiles.artist(t.artist, t.albumArtist))
}
