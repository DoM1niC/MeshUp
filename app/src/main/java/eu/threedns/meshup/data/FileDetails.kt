package eu.threedns.meshup.data

import eu.threedns.meshup.audio.AudioFiles
import eu.threedns.meshup.audio.AudioTagReader
import eu.threedns.meshup.cards.CardReader
import eu.threedns.meshup.cards.Cards
import eu.threedns.meshup.cards.ParsedCard
import eu.threedns.meshup.files.FileTransfers

/**
 * Was das Gerät für die Zeile einer Datei-Nachricht ([FilePreview]) aus der Datei selbst liest: Titel und Interpret von
 * Musik ([AudioTagReader]), Namen bzw. Titel einer .vcf- bzw. .ics-Datei, die als Karte taugt ([CardReader]). Nur fertige
 * (bzw. eigene) Dateien; gemerkt wird im Speicher der Leser.
 */
class FileDetails(private val tags: AudioTagReader, private val transfers: () -> FileTransfers) {
    /** Gemerkt oder jetzt gelesen; null, wenn es nichts zu lesen gibt oder die Datei noch nicht ganz da ist ([ready]). */
    suspend fun read(fileId: String?, name: String?, mime: String?, size: Long, ready: Boolean): FilePreview.Details? {
        if (fileId == null || !ready || !FilePreview.readsFile(name, mime, size)) return null
        if (Cards.isCardFile(name, mime, size)) return CardReader.file(transfers(), fileId, name.orEmpty(), mime.orEmpty(), size)?.let(::details)
        return tags.read(fileId)?.let(::details)
    }

    /** Ohne zu warten: nur, was schon gelesen ist. */
    fun peek(fileId: String?, name: String?, mime: String?, size: Long): FilePreview.Details? {
        if (fileId == null || !FilePreview.readsFile(name, mime, size)) return null
        if (Cards.isCardFile(name, mime, size)) return CardReader.peekFile(fileId)?.let(::details)
        return tags.cached(fileId)?.let(::details)
    }

    private fun details(t: eu.threedns.meshup.audio.AudioTags) = FilePreview.Details(t.title, AudioFiles.artist(t.artist, t.albumArtist))

    private fun details(card: ParsedCard) = FilePreview.Details(cardKind = card.kind, cardText = card.summary)
}
