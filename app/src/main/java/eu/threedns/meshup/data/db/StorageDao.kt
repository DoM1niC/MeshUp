package eu.threedns.meshup.data.db

import androidx.room3.Dao
import androidx.room3.Embedded
import androidx.room3.Query

/**
 * Eine Nachricht für „Chat exportieren“ (export.ChatExporter): mit dem Absender, wie der Chat ihn zeigt ([senderName]), dem Namen
 * in der Gruppe allein ([memberName] – in anonym beigetretenen Gruppen zählt nur er, nie ein eigener Spitzname) und der Datei,
 * falls es eine gibt. [fileReady]: ganz geladen bzw. eigene Datei.
 */
data class ExportRow(
    @Embedded val message: MessageEntity,
    val senderName: String?,
    val memberName: String?,
    val fileName: String?,
    val fileMime: String?,
    val fileSize: Long?,
    val fileReady: Boolean?,
    /** Thread-Antwort (data.Threads): Text der Wurzel für „(im Thread „…“)“ – nicht, wenn sie gelöscht bzw. „Einmal ansehen“ ist. */
    val threadRootText: String? = null,
)

/**
 * Medien einer Nachricht für „Speicher verwalten“ (storage.StorageUsage): Pfade, Datei mit Fortschritt (die Bytes auf diesem
 * Gerät stehen so schon in der Datenbank) und was über Löschen entscheidet (eigen, Zustand, „Einmal ansehen“).
 */
data class StorageRow(
    val id: String,
    val conversationId: String,
    val kind: Int,
    val mediaPath: String?,
    val linkImagePath: String?,
    val fileId: String?,
    val timestamp: Long,
    val outgoing: Boolean,
    val forwarded: Boolean,
    val viewOnce: Boolean,
    val status: Int,
    val sentAt: Long,
    val mediaDuration: Int,
    val videoNote: Boolean,
    val fileName: String?,
    val fileMime: String?,
    val fileSize: Long?,
    val fileHave: Int?,
    val fileChunks: Int?,
    val fileComplete: Boolean?,
    val fileOwn: Boolean?,
)

/** Bild, Linkbild bzw. Video eines Status (zählen zu den Medien, löschen geht nur mit dem Status). */
data class StoryMediaRow(val mediaPath: String?, val linkImagePath: String?, val fileBytes: Long?)

/**
 * Dateien eines Beitrags im Feed für „Speicher verwalten“: Foto bzw. Vorschaubild, weitere Fotos (data.Feeds.decodeMedia),
 * Linkbild und – bei Video oder GIF – die Bytes der P2P-Datei auf diesem Gerät. [authorKey]/[replyAuthor] entscheiden, ob er
 * als fremd gilt (storage.StorageItems.feed).
 */
data class FeedMediaRow(
    val authorKey: String,
    val replyAuthor: String?,
    val mediaPath: String?,
    val linkImagePath: String?,
    val moreMedia: String?,
    val fileId: String?,
    val fileBytes: Long?,
    /** Fotos in hoher Qualität (FeedPostEntity.photoFiles): ihre P2P-Dateien; die Bytes dazu liefert [StorageDao.feedPhotoBytes]. */
    val photoFiles: String? = null,
)

/** Was eine P2P-Datei auf diesem Gerät belegt (anteilig zu den vorhandenen Blöcken). */
data class FileBytesRow(val fileId: String, val bytes: Long)

/**
 * Abfragen für „Chat exportieren“ und „Speicher verwalten“ – eigene Klasse statt weiterer Einträge in Daos.kt; das Schema bleibt
 * unverändert. Die Abfragen stehen als Konstanten da, damit StorageSqlTest sie gegen das echte Schema prüfen kann.
 */
@Dao
interface StorageDao {
    @Query(EXPORT_PAGE)
    suspend fun exportPage(conversationId: String, afterTime: Long, afterId: String, now: Long, limit: Int): List<ExportRow>

    @Query("SELECT COUNT(*) FROM messages WHERE conversationId = :conversationId")
    suspend fun messageCount(conversationId: String): Int

    /** Größe der Dateien (Videos, Dokumente, lange Sprachnachrichten), die ein Export mit Medien beilegen würde. */
    @Query(EXPORT_FILE_BYTES)
    suspend fun exportFileBytes(conversationId: String): Long

    /** Fotos, Sprachnachrichten und Karten, die ein Export mit Medien beilegen würde (Pfade; ihre Größe kommt von der Platte). */
    @Query(EXPORT_INLINE_PATHS)
    suspend fun exportInlinePaths(conversationId: String): List<String>

    @Query(STORAGE_ROWS)
    suspend fun storageRows(): List<StorageRow>

    @Query(STORAGE_ROWS_OF_CHAT)
    suspend fun storageRows(conversationId: String): List<StorageRow>

    @Query("SELECT s.mediaPath, s.linkImagePath, f.size * f.haveCount / f.chunkCount AS fileBytes FROM stories s LEFT JOIN files f ON f.fileId = s.fileId")
    suspend fun storyMedia(): List<StoryMediaRow>

    /** Beiträge im Feed, an denen Dateien hängen. */
    @Query(FEED_MEDIA)
    suspend fun feedMedia(): List<FeedMediaRow>

    /** Größe der Foto-Dateien im Feed auf diesem Gerät (zu [FeedMediaRow.photoFiles]). */
    @Query(FEED_PHOTO_BYTES)
    suspend fun feedPhotoBytes(): List<FileBytesRow>

    /**
     * Beiträge anderer mit Medien – ohne Kommentare unter Beiträgen von [me] (die gehören zu den eigenen Beiträgen). Was
     * FeedRepository.deleteForeignMedia von diesem Gerät entfernt.
     */
    @Query(FEED_FOREIGN_WITH_MEDIA)
    suspend fun foreignFeedPostsWithMedia(me: String): List<FeedPostEntity>

    // ---------------------------------------------------------------- Löschen (nur auf diesem Gerät)

    /** Fotos ohne Datei zeigen (Platzhalter im Chat) – die Dateien löscht der Aufrufer, sofern nichts anderes mehr auf sie zeigt. */
    @Query("UPDATE messages SET mediaPath = NULL WHERE kind = 1 AND deleted = 0 AND mediaPath IN (:paths)")
    suspend fun forgetPhotos(paths: List<String>): Int

    /** Lange Sprachnachricht (als Datei gekommen): Tondatei vergessen – kommt die Datei neu, wird sie wieder zur Tondatei. */
    @Query("UPDATE messages SET mediaPath = NULL WHERE kind = 3 AND fileId = :fileId AND deleted = 0")
    suspend fun forgetVoiceOfFile(fileId: String): Int

    /** Welche der Pfade [paths] noch an einer Nachricht oder einem Status hängen (höchstens 500 je Aufruf). */
    @Query(STILL_REFERENCED)
    suspend fun stillReferenced(paths: List<String>): List<String>

    /** Welche der Dateien [fileIds] an einem Status hängen – die bleiben (höchstens 500 je Aufruf). */
    @Query("SELECT DISTINCT fileId FROM stories WHERE fileId IN (:fileIds)")
    suspend fun storyFiles(fileIds: List<String>): List<String>

    /** Datei gilt als „nicht geladen“ (wie nach einem Backup ohne Videos): Wer sie noch hat, liefert sie erneut. */
    @Query("UPDATE files SET have = X'', haveCount = 0, complete = 0, wanted = 0, own = 0 WHERE fileId = :fileId")
    suspend fun resetFile(fileId: String)

    // ---------------------------------------------------------------- Profilbilder aus Netzen

    @Query("SELECT DISTINCT avatarPath FROM ext_contacts WHERE avatarPath IS NOT NULL")
    suspend fun netAvatarPaths(): List<String>

    /** Bilder, die auch außerhalb der Netz-Kontakte stehen (Kontakte, Chats) – die bleiben beim Leeren. */
    @Query(
        """
        SELECT avatarPath FROM contacts WHERE avatarPath IS NOT NULL UNION SELECT bannerPath FROM contacts WHERE bannerPath IS NOT NULL
        UNION SELECT avatarPath FROM conversations WHERE avatarPath IS NOT NULL UNION SELECT bannerPath FROM conversations WHERE bannerPath IS NOT NULL
        """,
    )
    suspend fun otherPicturePaths(): List<String>

    /** Bilder der Netz-Kontakte vergessen: Sie werden neu geholt, sobald sie zu sehen sind (Networks.ensureAvatar). */
    @Query("UPDATE ext_contacts SET avatarPath = NULL WHERE avatarPath IN (:paths)")
    suspend fun forgetNetAvatars(paths: List<String>): Int
}

/**
 * Eine Seite des Exports: älteste zuerst nach (timestamp, id), hinter [afterTime]/[afterId] (die erste mit Long.MIN_VALUE und "");
 * Abgelaufenes (selbstlöschend, noch nicht weggeräumt) bleibt draußen. Läuft über den Index (conversationId, timestamp).
 */
internal const val EXPORT_PAGE = """
    SELECT m.*,
      COALESCE(sc.alias, NULLIF(sc.name, ''), NULLIF(gm.name, ''), xc.name) AS senderName,
      NULLIF(gm.name, '') AS memberName,
      f.name AS fileName, f.mime AS fileMime, f.size AS fileSize, (f.complete = 1 OR f.own = 1) AS fileReady,
      CASE WHEN tr.deleted = 0 AND tr.viewOnce = 0 THEN tr.text END AS threadRootText
    FROM messages m
    LEFT JOIN contacts sc ON sc.`key` = m.senderKey
    LEFT JOIN group_members gm ON gm.groupId = m.conversationId AND gm.memberKey = m.senderKey
    LEFT JOIN ext_contacts xc ON xc.id = m.senderKey
    LEFT JOIN files f ON f.fileId = m.fileId
    LEFT JOIN messages tr ON tr.id = m.threadRootId AND tr.conversationId = m.conversationId
    WHERE m.conversationId = :conversationId AND m.timestamp >= :afterTime AND (m.timestamp > :afterTime OR m.id > :afterId)
      AND (+m.expiresAt = 0 OR +m.expiresAt > :now)
    ORDER BY m.timestamp, m.id
    LIMIT :limit
"""

internal const val EXPORT_FILE_BYTES = """
    SELECT COALESCE(SUM(f.size), 0) FROM messages m INNER JOIN files f ON f.fileId = m.fileId
    WHERE m.conversationId = :conversationId AND m.deleted = 0 AND m.viewOnce = 0 AND m.kind IN (3, 5) AND (f.complete = 1 OR f.own = 1)
      AND NOT (m.kind = 3 AND m.mediaPath IS NOT NULL)
"""

internal const val EXPORT_INLINE_PATHS = """
    SELECT mediaPath FROM messages
    WHERE conversationId = :conversationId AND deleted = 0 AND viewOnce = 0 AND kind IN (1, 3, 9, 10) AND mediaPath IS NOT NULL
"""

private const val STORAGE_COLUMNS = """
    SELECT m.id, m.conversationId, m.kind, m.mediaPath, m.linkImagePath, m.fileId, m.timestamp, m.outgoing, m.forwarded, m.viewOnce,
      m.status, m.sentAt, m.mediaDuration, m.videoNote,
      f.name AS fileName, f.mime AS fileMime, f.size AS fileSize, f.haveCount AS fileHave, f.chunkCount AS fileChunks,
      f.complete AS fileComplete, f.own AS fileOwn
    FROM messages m LEFT JOIN files f ON f.fileId = m.fileId
"""

/** Alle Nachrichten mit Medien auf dem Gerät (Fotos, Sprachnachrichten, Vorschau- und Linkbilder, Dateien, Karten). */
internal const val STORAGE_ROWS = STORAGE_COLUMNS + """
    WHERE m.deleted = 0 AND (m.mediaPath IS NOT NULL OR m.linkImagePath IS NOT NULL OR m.fileId IS NOT NULL)
"""

/** Wie [STORAGE_ROWS], nur ein Chat – über den Index (conversationId, timestamp). */
internal const val STORAGE_ROWS_OF_CHAT = STORAGE_COLUMNS + """
    WHERE m.conversationId = :conversationId AND m.deleted = 0
      AND (m.mediaPath IS NOT NULL OR m.linkImagePath IS NOT NULL OR m.fileId IS NOT NULL)
"""

internal const val STILL_REFERENCED = """
    SELECT mediaPath FROM messages WHERE mediaPath IN (:paths)
    UNION SELECT linkImagePath FROM messages WHERE linkImagePath IN (:paths)
    UNION SELECT mediaPath FROM stories WHERE mediaPath IN (:paths)
    UNION SELECT linkImagePath FROM stories WHERE linkImagePath IN (:paths)
    UNION SELECT mediaPath FROM feed_posts WHERE mediaPath IN (:paths)
    UNION SELECT linkImagePath FROM feed_posts WHERE linkImagePath IN (:paths)
"""

/** Welche Dateien noch an einer Nachricht, einem Status oder (als Video bzw. GIF) an einem Beitrag im Feed hängen. */
internal const val FILES_STILL_USED = """
    SELECT fileId FROM messages WHERE fileId IN (:fileIds)
    UNION SELECT fileId FROM stories WHERE fileId IN (:fileIds)
    UNION SELECT fileId FROM feed_posts WHERE fileId IN (:fileIds)
"""

private const val FEED_HAS_MEDIA =
    "(p.mediaPath IS NOT NULL OR p.linkImagePath IS NOT NULL OR p.moreMedia IS NOT NULL OR p.fileId IS NOT NULL OR p.photoFiles IS NOT NULL)"

/** Bilder als P2P-Datei im Feed (Fotos in hoher Qualität; GIFs zählen schon über feed_posts.fileId) mit dem, was hier davon liegt. */
internal const val FEED_PHOTO_BYTES = """
    SELECT fileId, size * haveCount / chunkCount AS bytes FROM files WHERE messageId LIKE 'feed:%' AND mime LIKE 'image/%' AND chunkCount > 0
"""

internal const val FEED_MEDIA = """
    SELECT p.authorKey, p.replyAuthor, p.mediaPath, p.linkImagePath, p.moreMedia, p.fileId, f.size * f.haveCount / f.chunkCount AS fileBytes,
           p.photoFiles
    FROM feed_posts p LEFT JOIN files f ON f.fileId = p.fileId
    WHERE $FEED_HAS_MEDIA
"""

internal const val FEED_FOREIGN_WITH_MEDIA = """
    SELECT p.* FROM feed_posts p
    WHERE p.authorKey != :me AND (p.replyAuthor IS NULL OR p.replyAuthor != :me) AND $FEED_HAS_MEDIA
"""
