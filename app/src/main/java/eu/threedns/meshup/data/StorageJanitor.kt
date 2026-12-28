package eu.threedns.meshup.data

import android.content.Context
import android.util.Log
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.files.FileTransfers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Regeln des Aufräumers ([StorageJanitor]) und der seltenen Wartung – rein, damit sie sich prüfen lassen. Lieber eine Datei
 * zu viel behalten als eine, die noch gebraucht wird.
 */
object StorageRules {
    /** Verwaiste Dateien erst ab diesem Alter: Was gerade gespeichert, vorbereitet oder gesendet wird, ist jünger. */
    const val ORPHAN_MIN_AGE_MS = 7 * 24 * 3600_000L

    /** Bis zu so vielen verwaisten Dateien je Ordner auch dann, wenn es mehr als die Hälfte ist (siehe [plausible]). */
    const val ORPHAN_SURE_COUNT = 50

    /** Höchstens so viele Dateien je Lauf – der Rest beim nächsten. */
    const val MAX_DELETES = 2000

    const val DAY_MS = 24 * 3600_000L

    /** Eine Datei im Ordner mit Zeit der letzten Änderung (0 = unbekannt). */
    data class Entry(val name: String, val modified: Long)

    /** Älter als [ageMs]? Unbekannte Zeit (0) bzw. eine aus der Zukunft gilt nie als alt. */
    fun olderThan(modified: Long, now: Long, ageMs: Long): Boolean = modified > 0 && modified <= now && now - modified > ageMs

    /** Datei-ID einer Blockdatei (FileTransfers: 16 Byte als Hex). */
    fun isFileId(id: String): Boolean = id.length == 32 && id.all { it in '0'..'9' || it in 'a'..'f' }

    /**
     * Verwaiste Dateien eines Ordners: auf keine zeigt eine Zeile ([referenced], verglichen nach dem Dateinamen – die Namen sind
     * eindeutig, und ein anders geschriebener Pfad zum selben Ordner zählt so trotzdem), älter als [minAgeMs], keine halb
     * geschriebenen (.tmp).
     */
    fun orphans(entries: List<Entry>, referenced: Set<String>, now: Long, minAgeMs: Long = ORPHAN_MIN_AGE_MS): List<String> =
        entries.filter { e -> e.name !in referenced && !e.name.endsWith(".tmp") && olderThan(e.modified, now, minAgeMs) }.map { it.name }

    /**
     * Sicherheitsnetz: Sähe mehr als die Hälfte eines Ordners verwaist aus (und mehr als [ORPHAN_SURE_COUNT] Dateien), stimmt
     * eher etwas mit den Verweisen nicht (etwa eine Datenbank, die gerade ersetzt wird) – dann lieber nichts löschen.
     */
    fun plausible(orphans: Int, total: Int): Boolean = orphans <= ORPHAN_SURE_COUNT || orphans * 2 <= total

    /** Ist eine seltene Aufgabe fällig – nie gelaufen, [intervalMs] her oder die Uhr ging zurück? */
    fun due(last: Long, now: Long, intervalMs: Long): Boolean = last <= 0 || now < last || now - last >= intervalMs

    /**
     * Bitfeld einer Übertragung in die Datenbank schreiben ([FileTransfers])? Fertig gleich; sonst frühestens nach [minMs], dann
     * bei 5 % Fortschritt seit dem letzten Mal bzw. spätestens nach [maxMs].
     */
    fun flushDue(elapsedMs: Long, progressed: Int, chunkCount: Int, complete: Boolean, minMs: Long, maxMs: Long): Boolean =
        complete || (elapsedMs >= minMs && (progressed.toLong() * 20 >= chunkCount || elapsedMs >= maxMs))
}

/**
 * Räumt verwaiste Dateien auf – sehr vorsichtig, einmal am Tag im Hintergrund (AppContainer): Fotos, Sprachnachrichten,
 * Vorschau-, Link- und Kartenbilder unter filesDir, auf die keine Nachricht, kein Status und kein Beitrag im Feed mehr zeigt, Bilder eigener Emoji der
 * Netze (filesDir/emoji, data.CustomEmojis), auf die keine Nachricht und keine Reaktion mehr zeigt, Blockdateien ohne
 * Eintrag und entschlüsselte Kopien im Cache, die einen Tag nicht benutzt wurden. Nur Dateien, die älter als eine Woche sind
 * ([StorageRules.ORPHAN_MIN_AGE_MS]); was gerade übertragen wird, bleibt ohnehin (FileTransfers.orphanBlockFiles). Profilbilder,
 * Banner und Hintergründe fasst er nicht an (deren Pfade stehen auch außerhalb der Datenbank).
 */
class StorageJanitor(
    private val context: Context,
    private val db: AppDatabase,
    private val transfers: () -> FileTransfers,
) {
    /** Ein Lauf; liefert die Zahl gelöschter Dateien. */
    suspend fun sweep(now: Long = System.currentTimeMillis()): Int = withContext(Dispatchers.IO) {
        var deleted = 0
        // Verweise vorher und direkt vor dem Löschen: Was dazwischen einen Verweis bekam, bleibt.
        val referenced = referencedNames()
        val candidates = MEDIA_DIRS.associateWith { dir -> candidatesIn(File(context.filesDir, dir), referenced, now) }
        if (candidates.values.any { it.isNotEmpty() }) {
            val again = referencedNames()
            for ((dir, names) in candidates) {
                for (name in names.filter { it !in again }.take(StorageRules.MAX_DELETES - deleted)) {
                    if (File(File(context.filesDir, dir), name).delete()) deleted++
                }
            }
        }
        // Bilder eigener Emoji der Netze: nach Inhalt benannt, mehrere Nachrichten und Reaktionen teilen sich eins.
        val emojiDir = File(context.filesDir, CustomEmojis.DIR)
        val emojis = candidatesIn(emojiDir, referencedEmojis(), now)
        if (emojis.isNotEmpty()) {
            val again = referencedEmojis()
            for (name in emojis.filter { it !in again }.take((StorageRules.MAX_DELETES - deleted).coerceAtLeast(0))) {
                if (File(emojiDir, name).delete()) deleted++
            }
        }
        // Texte zu Sprachnachrichten, deren Tondatei es nicht mehr gibt.
        val voices = File(context.filesDir, "voice")
        File(context.filesDir, MediaFiles.TRANSCRIPT_DIR).listFiles()
            ?.filterNot { File(voices, it.name.removeSuffix(MediaFiles.TRANSCRIPT_SUFFIX)).exists() }
            ?.forEach { if (it.delete()) deleted++ }
        // Blockdateien ohne Eintrag (abgebrochene Vorbereitungen, Reste gelöschter Dateien).
        val known = db.files().allIds().toHashSet()
        transfers().orphanBlockFiles(known, now, StorageRules.ORPHAN_MIN_AGE_MS).take(StorageRules.MAX_DELETES).forEach { if (it.delete()) deleted++ }
        deleted += transfers().cleanOpenCopies(now)
        if (deleted > 0) Log.i(TAG, "$deleted verwaiste Datei(en) gelöscht")
        deleted
    }

    private suspend fun referencedNames(): Set<String> {
        val names = db.messages().referencedMediaPaths().mapTo(HashSet()) { File(it).name }
        // Weitere Fotos eines Beitrags im Feed stehen zu mehreren in einer Spalte.
        db.messages().referencedMediaLists().forEach { list -> Feeds.decodeMedia(list).mapTo(names) { File(it.path).name } }
        return names
    }

    private suspend fun referencedEmojis(): Set<String> = CustomEmojis.referencedFiles(db.messages().referencedCustomEmojis())

    private fun candidatesIn(dir: File, referenced: Set<String>, now: Long): List<String> {
        val entries = dir.listFiles()?.filter { it.isFile }?.map { StorageRules.Entry(it.name, it.lastModified()) }.orEmpty()
        val orphans = StorageRules.orphans(entries, referenced, now)
        if (!StorageRules.plausible(orphans.size, entries.size)) {
            Log.w(TAG, "${dir.name}: ${orphans.size} von ${entries.size} Dateien ohne Verweis – lasse sie zur Sicherheit liegen")
            return emptyList()
        }
        return orphans
    }

    private companion object {
        const val TAG = "StorageJanitor"

        /** Ordner von MediaFiles, deren Dateien nur Nachrichten, Status und Beiträgen im Feed gehören. */
        val MEDIA_DIRS = listOf("media", "voice", "cards")
    }
}
