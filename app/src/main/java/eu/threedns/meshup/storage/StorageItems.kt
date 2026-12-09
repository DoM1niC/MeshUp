package eu.threedns.meshup.storage

import eu.threedns.meshup.R
import eu.threedns.meshup.data.Feeds
import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.data.db.FeedMediaRow
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.data.db.StorageRow
import eu.threedns.meshup.devices.PairingArchive
import eu.threedns.meshup.ui.components.Format
import kotlinx.serialization.Serializable

/** Art eines Mediums in „Speicher verwalten“ (Symbol der Kachel). */
enum class MediaType { PHOTO, VIDEO, AUDIO, VOICE, DOCUMENT }

/** Sortierung der Kacheln. */
enum class StorageSort { NEWEST, OLDEST, LARGEST }

/**
 * Ein Medium einer Nachricht in „Speicher verwalten“. [bytes] gibt Löschen frei (das Foto bzw. die Blöcke der Datei, bei langen
 * Sprachnachrichten samt Tondatei); [extras] bleiben (Vorschau- und Linkbild, Kontakt- bzw. Termindatei, kurze Sprachnachricht)
 * und zählen nur zur Größe des Chats. [key] erkennt dasselbe Medium in mehreren Nachrichten (Kopien einer Rundnachricht,
 * weitergeleitete Dateien) – Summen über alle Chats zählen es einmal. [type] null = nur Beiwerk, keine Kachel.
 */
data class StorageItem(
    val messageId: String,
    val conversationId: String,
    val type: MediaType?,
    val timestamp: Long,
    val bytes: Long,
    val key: String?,
    val extras: List<Pair<String, Long>> = emptyList(),
    /** Datei, die Löschen entfernt: das Foto bzw. die Tondatei einer langen Sprachnachricht. */
    val path: String? = null,
    val fileId: String? = null,
    /** Bild für die Kachel: das Foto selbst bzw. das Vorschaubild einer Datei. */
    val thumbPath: String? = null,
    val name: String? = null,
    val mime: String? = null,
    val durationMs: Int = 0,
    val forwarded: Boolean = false,
    val deletable: Boolean = false,
) {
    val extraBytes: Long get() = extras.sumOf { it.second }

    /** Steht als Kachel da (lässt sich löschen und gibt etwas frei). */
    val listed: Boolean get() = type != null && deletable && bytes > 0
}

/** Mehrere Medien: Zahl und Größe. */
@Serializable
data class StorageGroup(val items: Int = 0, val bytes: Long = 0)

/** Ein Chat in der Liste nach Größe: alle seine Medien samt Beiwerk, [items] = Kacheln. */
@Serializable
data class ChatUsage(val conversationId: String, val bytes: Long, val items: Int)

/**
 * Der Feed in „Speicher verwalten“: [bytes] = Fotos, Vorschau- und Linkbilder, Videos und GIFs aller Beiträge auf diesem Gerät;
 * [foreignBytes] davon geben [foreignPosts] Beiträge anderer frei, wenn man sie hier löscht (FeedRepository.deleteForeignMedia).
 */
@Serializable
data class FeedUsage(val bytes: Long = 0, val foreignBytes: Long = 0, val foreignPosts: Int = 0)

/**
 * Ergebnis einer Zählung (storage.StorageUsage) – gemerkt, damit „Speicher verwalten“ sofort etwas zeigt, während im Hintergrund
 * neu gezählt wird. [mediaBytes] = alle Medien der Chats, Status und des Feeds, jedes einmal.
 */
@Serializable
data class StorageReport(
    val scannedAt: Long,
    val chats: List<ChatUsage> = emptyList(),
    val large: StorageGroup = StorageGroup(),
    val forwarded: StorageGroup = StorageGroup(),
    val mediaBytes: Long = 0,
    val storyBytes: Long = 0,
    val feed: FeedUsage = FeedUsage(),
)

/** Auswahl der Kacheln: ein Chat, alles über 5 MB oder Weitergeleitetes (als Text für die Navigation). */
sealed interface StorageFilter {
    data class Chat(val conversationId: String) : StorageFilter

    data object Large : StorageFilter

    data object Forwarded : StorageFilter

    fun encode(): String = when (this) {
        is Chat -> "chat:$conversationId"
        Large -> "large"
        Forwarded -> "forwarded"
    }

    companion object {
        fun decode(text: String): StorageFilter = when {
            text == "large" -> Large
            text == "forwarded" -> Forwarded
            else -> Chat(text.removePrefix("chat:"))
        }
    }
}

/**
 * Regeln von „Speicher verwalten“ – rein, ohne Android (StorageItemsTest): was ein Medium ist, was sich löschen lässt, Summen,
 * Sortierung und der Balken. Lieber etwas stehen lassen als etwas löschen, das noch gebraucht wird.
 */
object StorageItems {
    /** „Größer als 5 MB“. */
    const val LARGE_BYTES = 5L * 1024 * 1024

    const val GB = 1024L * 1024 * 1024

    /**
     * Medium einer Zeile; [size] liefert die Größe einer Datei unter filesDir (0, wenn sie fehlt). Löschen lässt sich nur, was
     * neu zu laden ist oder als Platzhalter bleiben darf: Fotos (nicht die Vorschauen vom Koppeln eines Zweitgeräts – die lädt
     * es später in voller Größe nach), Dateien und lange Sprachnachrichten – nie „Einmal ansehen“ und keine eigene Datei, die
     * noch nicht zugestellt ist (die Empfänger holen sie sonst nirgends).
     */
    fun of(row: StorageRow, size: (String) -> Long): StorageItem {
        val extras = ArrayList<Pair<String, Long>>(2)
        row.linkImagePath?.let { extras += it to size(it) }
        val stored = fileBytes(row)
        val ownPending = row.fileOwn == true && row.outgoing && row.status != MessageStatus.DELIVERED && row.status != MessageStatus.READ
        val base = StorageItem(
            messageId = row.id,
            conversationId = row.conversationId,
            type = null,
            timestamp = row.timestamp,
            bytes = 0,
            key = null,
            forwarded = row.forwarded,
        )
        return when (row.kind) {
            MessageKind.IMAGE -> {
                val path = row.mediaPath
                val preview = path?.endsWith(PairingArchive.PREVIEW_SUFFIX) == true
                base.copy(
                    type = MediaType.PHOTO,
                    bytes = path?.let(size) ?: 0,
                    key = path?.let { "p:$it" },
                    extras = extras,
                    path = path,
                    thumbPath = path,
                    deletable = path != null && !row.viewOnce && !preview,
                )
            }
            MessageKind.VOICE -> if (row.fileId == null) {
                // Kurze Sprachnachricht steckt im Umschlag – ohne sie bliebe nur eine stumme Blase.
                base.copy(extras = extras + listOfNotNull(row.mediaPath?.let { it to size(it) }), durationMs = row.mediaDuration)
            } else {
                val voice = row.mediaPath?.let { it to size(it) }
                base.copy(
                    type = MediaType.VOICE,
                    bytes = stored + (voice?.second ?: 0),
                    key = "f:${row.fileId}",
                    extras = extras,
                    path = row.mediaPath,
                    fileId = row.fileId,
                    name = row.fileName,
                    mime = row.fileMime,
                    durationMs = row.mediaDuration,
                    deletable = !row.viewOnce && !ownPending && stored > 0,
                )
            }
            MessageKind.FILE -> {
                // Vorschaubild der Datei bleibt (die Blase zeigt es weiter, mit „Laden“).
                row.mediaPath?.let { extras += it to size(it) }
                base.copy(
                    type = row.fileId?.let { typeOf(row.fileMime, row.videoNote) },
                    bytes = stored,
                    key = row.fileId?.let { "f:$it" },
                    extras = extras,
                    fileId = row.fileId,
                    thumbPath = row.mediaPath,
                    name = row.fileName,
                    mime = row.fileMime,
                    durationMs = row.mediaDuration,
                    deletable = row.fileId != null && !row.viewOnce && !ownPending && stored > 0,
                )
            }
            else -> {
                // Kontakte und Termine (die Datei ist der Inhalt), Linkbilder an Texten: nur Beiwerk.
                row.mediaPath?.let { extras += it to size(it) }
                base.copy(extras = extras)
            }
        }
    }

    /** Bytes einer P2P-Datei auf diesem Gerät, wie die Datenbank sie kennt (Größe anteilig zu den vorhandenen Blöcken). */
    fun fileBytes(row: StorageRow): Long {
        val size = row.fileSize ?: return 0
        val chunks = row.fileChunks ?: return 0
        if (chunks <= 0) return 0
        if (row.fileComplete == true || row.fileOwn == true) return size
        return size * (row.fileHave ?: 0).coerceIn(0, chunks) / chunks
    }

    fun typeOf(mime: String?, videoNote: Boolean = false): MediaType = when {
        videoNote || mime?.startsWith("video/") == true -> MediaType.VIDEO
        mime?.startsWith("image/") == true -> MediaType.PHOTO
        mime?.startsWith("audio/") == true -> MediaType.AUDIO
        else -> MediaType.DOCUMENT
    }

    /** Chats nach Größe (größte zuerst), „Größer als 5 MB“, Weitergeleitetes und alle Medien zusammen – jedes Medium einmal. */
    fun summarize(items: List<StorageItem>, scannedAt: Long, storyBytes: Long = 0, feed: FeedUsage = FeedUsage()): StorageReport {
        val chats = items.groupBy { it.conversationId }.map { (id, list) ->
            ChatUsage(id, distinctBytes(list), list.count { it.listed })
        }.filter { it.bytes > 0 }.sortedWith(compareByDescending<ChatUsage> { it.bytes }.thenBy { it.conversationId })
        val listed = items.filter { it.listed }
        return StorageReport(
            scannedAt = scannedAt,
            chats = chats,
            large = group(listed.filter { it.bytes > LARGE_BYTES }),
            forwarded = group(listed.filter { it.forwarded }),
            mediaBytes = distinctBytes(items) + storyBytes + feed.bytes,
            storyBytes = storyBytes,
            feed = feed,
        )
    }

    /** Fremd im Sinn von „Speicher verwalten“: nicht von [me] und kein Kommentar unter einem Beitrag von [me]. */
    fun foreignFeedPost(authorKey: String, replyAuthor: String?, me: String): Boolean = authorKey != me && replyAuthor != me

    /**
     * Was der Feed belegt ([rows] = Beiträge mit Dateien, [size] wie bei [of]): jede Datei einmal – ein geteiltes Video nutzt
     * dieselbe P2P-Datei wie das Original, ebenso geteilte Fotos in hoher Qualität ([photoBytes] je Datei-ID). Frei wird beim Löschen der Beiträge anderer nur, woran kein eigener Beitrag (auch kein
     * eigenes Abbild und kein Kommentar unter einem eigenen Beitrag) hängt.
     */
    fun feed(rows: List<FeedMediaRow>, me: String, photoBytes: Map<String, Long> = emptyMap(), size: (String) -> Long): FeedUsage {
        val keptFiles = rows.filterNot { foreignFeedPost(it.authorKey, it.replyAuthor, me) }
            .flatMap { listOfNotNull(it.fileId) + Feeds.decodeFiles(it.photoFiles) }.toHashSet()
        val seen = HashSet<String>()
        var total = 0L
        var foreign = 0L
        var posts = 0
        for (row in rows) {
            val isForeign = foreignFeedPost(row.authorKey, row.replyAuthor, me)
            if (isForeign) posts++
            for (path in Feeds.mediaPaths(row.mediaPath, row.moreMedia, row.linkImagePath)) {
                if (!seen.add("p:$path")) continue
                val bytes = size(path)
                total += bytes
                if (isForeign) foreign += bytes
            }
            // Fotos in hoher Qualität ([photoBytes] = was von ihren P2P-Dateien hier liegt).
            for (photo in Feeds.decodeFiles(row.photoFiles)) {
                if (!seen.add("f:$photo")) continue
                val bytes = (photoBytes[photo] ?: 0).coerceAtLeast(0)
                total += bytes
                if (photo !in keptFiles) foreign += bytes
            }
            val fileId = row.fileId ?: continue
            if (!seen.add("f:$fileId")) continue
            val bytes = (row.fileBytes ?: 0).coerceAtLeast(0)
            total += bytes
            if (fileId !in keptFiles) foreign += bytes
        }
        return FeedUsage(total, foreign, posts)
    }

    /** Was [filter] zeigt (nur Kacheln). */
    fun select(items: List<StorageItem>, filter: StorageFilter): List<StorageItem> = items.filter { item ->
        item.listed && when (filter) {
            is StorageFilter.Chat -> item.conversationId == filter.conversationId
            StorageFilter.Large -> item.bytes > LARGE_BYTES
            StorageFilter.Forwarded -> item.forwarded
        }
    }

    fun sort(items: List<StorageItem>, sort: StorageSort): List<StorageItem> = when (sort) {
        StorageSort.NEWEST -> items.sortedWith(compareByDescending<StorageItem> { it.timestamp }.thenBy { it.messageId })
        StorageSort.OLDEST -> items.sortedWith(compareBy<StorageItem> { it.timestamp }.thenBy { it.messageId })
        StorageSort.LARGEST -> items.sortedWith(compareByDescending<StorageItem> { it.bytes }.thenByDescending { it.timestamp }.thenBy { it.messageId })
    }

    /** Was Löschen von [items] freigibt – dieselbe Datei in mehreren Nachrichten einmal. */
    fun freed(items: List<StorageItem>): Long = items.filter { it.deletable }.distinctBy { it.key ?: it.messageId }.sumOf { it.bytes }

    private fun group(items: List<StorageItem>): StorageGroup {
        val distinct = items.distinctBy { it.key ?: it.messageId }
        return StorageGroup(items.size, distinct.sumOf { it.bytes })
    }

    /** Medien und Beiwerk zusammen, jede Datei einmal. */
    private fun distinctBytes(items: List<StorageItem>): Long {
        val seen = HashSet<String>()
        var total = 0L
        for (item in items) {
            if (item.bytes > 0 && (item.key == null || seen.add(item.key))) total += item.bytes
            for ((path, bytes) in item.extras) if (seen.add("p:$path")) total += bytes
        }
        return total
    }

    // ---------------------------------------------------------------- Balken

    /**
     * Der Speicher des Geräts in vier Teilen (Anteile 0..1, zusammen 1): MeshUp-Medien, übriges MeshUp, andere Apps und System,
     * frei. [app] = alles von MeshUp (mindestens die Medien), [total]/[free] = Gerät.
     */
    fun bar(total: Long, free: Long, app: Long, media: Long): List<Float> {
        if (total <= 0) return listOf(0f, 0f, 0f, 1f)
        val f = free.coerceIn(0, total)
        val used = total - f
        val m = media.coerceIn(0, used)
        val a = app.coerceIn(m, used)
        val parts = listOf(m, a - m, used - a, f)
        return parts.map { it.toFloat() / total }
    }

    /** Größe für die Anzeige: ab 1 GB in GB, sonst wie überall in der App. */
    fun size(bytes: Long, texts: TextSource): String =
        if (bytes >= GB) texts.get(R.string.storage_size_gb, bytes.toDouble() / GB) else Format.bytes(bytes.coerceAtLeast(0), texts)
}
