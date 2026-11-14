package eu.threedns.meshup.cards

import android.util.LruCache
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.files.FileTransfers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/** Gelesene Karte: Kontakte bzw. ein Termin, dazu der Text, wie er ankam. */
class ParsedCard(val kind: Int, val data: String, val contacts: List<ContactCard> = emptyList(), val event: CalendarEvent? = null) {
    /** Namen je Zeile bzw. der Titel – wie im Text einer Karten-Nachricht (Vorschau, Suche). */
    val summary: String get() = event?.let(Cards::eventSummary) ?: Cards.contactSummary(contacts)
}

/**
 * Liest Karten für die Anzeige – aus einer Karten-Nachricht (vCard bzw. ICS in mediaPath) oder aus einer .vcf- bzw.
 * .ics-Datei, die vollständig auf dem Gerät liegt (auch von älteren Versionen und anderen Apps). Ein kleiner
 * Speicher-Cache, damit beim Scrollen nichts flackert.
 */
object CardReader {
    private val cache = LruCache<String, ParsedCard>(128)

    fun peekMessage(path: String): ParsedCard? = cache.get(path)

    fun peekFile(fileId: String): ParsedCard? = cache.get(fileKey(fileId))

    private fun fileKey(fileId: String) = "file:$fileId"

    /** Karte einer Nachricht; null, wenn die Datei fehlt oder nicht taugt. */
    suspend fun message(path: String, kind: Int): ParsedCard? = withContext(Dispatchers.IO) {
        cache.get(path)?.let { return@withContext it }
        val text = runCatching { File(path).readText(Charsets.UTF_8) }.getOrNull() ?: return@withContext null
        parse(text, kind)?.also { cache.put(path, it) }
    }

    /**
     * .vcf- bzw. .ics-Datei als Karte – nur vollständig vorhandene bis [Cards.MAX_FILE_BYTES]; ein Kalender mit mehreren
     * Terminen bleibt eine Datei (null).
     */
    suspend fun file(transfers: FileTransfers, fileId: String, name: String, mime: String, size: Long): ParsedCard? = withContext(Dispatchers.IO) {
        val kind = Cards.kindOfFile(name, mime) ?: return@withContext null
        if (!Cards.isCardFile(name, mime, size)) return@withContext null
        cache.get(fileKey(fileId))?.let { return@withContext it }
        val bytes = runCatching { ByteArrayOutputStream().also { transfers.export(fileId, it) }.toByteArray() }.getOrNull() ?: return@withContext null
        val text = ContentLines.decode(bytes)
        if (Cards.kindOfText(text) != kind) return@withContext null
        parse(text, kind)?.also { cache.put(fileKey(fileId), it) }
    }

    /** Fremder Text: Was sich nicht lesen lässt, ist keine Karte (null) – nie eine Ausnahme, sie beendete die Anzeige des Chats. */
    fun parse(text: String, kind: Int): ParsedCard? = runCatching {
        when (kind) {
            MessageKind.CONTACT -> VCard.parse(text).takeIf { it.isNotEmpty() }?.let { ParsedCard(kind, text, contacts = it) }
            MessageKind.EVENT -> ICal.parse(text, CardPhotos::windowsZone).singleOrNull()?.let { ParsedCard(kind, text, event = it) }
            else -> null
        }
    }.getOrNull()
}
