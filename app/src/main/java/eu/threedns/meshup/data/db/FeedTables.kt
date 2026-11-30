package eu.threedns.meshup.data.db

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Beitrag im Feed (docs/feeds.md, data.FeedRepository) – eigene, die von Konten, denen man folgt, und Kommentare. [authorKey] =
 * Konto des Verfassers, [id] seine ID (zusammen der Schlüssel). [at] = Zeit laut Verfasser, höchstens die Empfangszeit.
 *
 * Kommentar: [replyAuthor]/[replyId] nennen den kommentierten Beitrag. [via] = Konto, das ihn weitergereicht hat (der Verfasser
 * des kommentierten Beitrags); null = direkt vom Verfasser. [authorName] = Name laut dem Weiterreichenden, falls der Verfasser
 * hier kein Kontakt ist.
 *
 * Geteilter Beitrag: [boostAuthor]/[boostId]/[boostName]/[boostAt] nennen das Original; Text, Bild und Link dieser Zeile sind
 * dann dessen Inhalt (Abbild). Herzen und Kommentare gelten dem Original.
 *
 * [moreMedia]: weitere Fotos nach [mediaPath] (data.Feeds.encodeMedia: je Zeile Pfad, Breite, Höhe).
 *
 * [likes]/[replies]: Reaktionen insgesamt und Kommentare – Stand laut Verfasser (Payload.FeedStats, [statsAt]) bzw. bei eigenen
 * selbst gezählt; [reactions] = dasselbe je Emoji (data.Feeds.encodeReactions). [liked]/[likedAt]/[myReaction]: meine eigene
 * Reaktion.
 */
@Entity(
    tableName = "feed_posts",
    primaryKeys = ["authorKey", "id"],
    indices = [Index("at"), Index("replyAuthor", "replyId"), Index("boostAuthor", "boostId")],
)
data class FeedPostEntity(
    val authorKey: String,
    val id: String,
    val authorName: String? = null,
    val at: Long,
    val receivedAt: Long,
    val text: String? = null,
    val mediaPath: String? = null,
    @ColumnInfo(defaultValue = "0") val width: Int = 0,
    @ColumnInfo(defaultValue = "0") val height: Int = 0,
    val linkUrl: String? = null,
    val linkTitle: String? = null,
    val linkDescription: String? = null,
    val linkImagePath: String? = null,
    val replyAuthor: String? = null,
    val replyId: String? = null,
    val boostAuthor: String? = null,
    val boostId: String? = null,
    val boostName: String? = null,
    @ColumnInfo(defaultValue = "0") val boostAt: Long = 0,
    val via: String? = null,
    @ColumnInfo(defaultValue = "0") val likes: Int = 0,
    @ColumnInfo(defaultValue = "0") val replies: Int = 0,
    @ColumnInfo(defaultValue = "0") val statsAt: Long = 0,
    @ColumnInfo(defaultValue = "0") val liked: Boolean = false,
    @ColumnInfo(defaultValue = "0") val likedAt: Long = 0,
    val moreMedia: String? = null,
    val reactions: String? = null,
    val myReaction: String? = null,
    /** Video (seit DB 57): P2P-Datei (FileEntity), [mediaPath] ist dann ihr Vorschaubild, [durationMs] die Länge. */
    val fileId: String? = null,
    @ColumnInfo(defaultValue = "0") val durationMs: Int = 0,
    /** Antwort auf diesen Kommentar unter demselben Beitrag (seit DB 57, Payload.FeedPost.quote). */
    val quoteAuthor: String? = null,
    val quoteId: String? = null,
    /**
     * Signatur des Verfassers (data.FeedAuth.encode) und seine Uhr beim Posten, unverändert – beides braucht, wer
     * den Beitrag teilt. Bei einem geteilten Abbild gehören [sentAt] und [auth] zum Original.
     */
    @ColumnInfo(defaultValue = "0") val sentAt: Long = 0,
    val auth: ByteArray? = null,
    /** Zuletzt bearbeitet (seit DB 57, Uhr des Verfassers; 0 = nie) – die spätere Änderung gewinnt. */
    @ColumnInfo(defaultValue = "0") val editedAt: Long = 0,
    /** Erwähnte Konten in [text] (seit DB 57, Payload.FeedPost.mentions, util.Mentions.encode als JSON); null = keine. */
    val mentions: String? = null,
    /** Hashtags im [text] (seit DB 57, data.Feeds.encodeTags: „ a b “) – für den Filter der Zeitleiste; null = keine. */
    val tags: String? = null,
    /** Geteilter Beitrag mit eigenem Kommentar des Teilenden („Zitat“): sein Text; [text] bleibt der des Originals. */
    val comment: String? = null,
    /**
     * Umfrage (seit DB 58, Payload.FeedPost.poll): [pollOptions] = die Antworten, je Zeile eine (data.Feeds.encodeOptions; null =
     * keine Umfrage), [pollEndsAt] = Ende nach der Uhr des Verfassers (0 = ohne). [pollCounts] = Stimmen je Antwort – Stand laut
     * Verfasser bzw. bei eigenen selbst gezählt (data.Feeds.encodeCounts). [myVote]/[votedAt]: meine eigene Stimme als Maske,
     * ein Bit je gewählter Antwort (data.Feeds.maskOf; alles ≤ 0 = keine – seit DB 59, davor die Nummer der Antwort).
     * Seit DB 59: [pollMulti] = Mehrfachauswahl, [pollVoters] = wie viele Konten abgestimmt haben (Basis der Anteile bei
     * Mehrfachauswahl), [pollClosedAt] = vom Verfasser vorzeitig beendet (0 = nicht; Payload.FeedPollEnd).
     */
    val pollOptions: String? = null,
    @ColumnInfo(defaultValue = "0") val pollEndsAt: Long = 0,
    val pollCounts: String? = null,
    @ColumnInfo(defaultValue = "-1") val myVote: Int = 0,
    @ColumnInfo(defaultValue = "0") val votedAt: Long = 0,
    @ColumnInfo(defaultValue = "0") val pollMulti: Boolean = false,
    @ColumnInfo(defaultValue = "0") val pollVoters: Int = 0,
    @ColumnInfo(defaultValue = "0") val pollClosedAt: Long = 0,
    /**
     * „Fotos in hoher Qualität“ (seit DB 58, Payload.FeedPost.photos): je Foto die P2P-Datei (FileEntity, Hex) in der
     * Reihenfolge [mediaPath], [moreMedia] – je Zeile eine (data.Feeds.encodeFiles). Die Fotos unter [mediaPath]/[moreMedia]
     * sind dann die Vorschauen aus dem Umschlag. null = die Fotos im Umschlag sind alles.
     */
    val photoFiles: String? = null,
) {
    /** Der Beitrag, dem Herzen und Kommentare gelten: bei einem geteilten das Original. */
    val targetAuthor: String get() = boostAuthor ?: authorKey
    val targetId: String get() = boostId ?: id
    val isReply: Boolean get() = replyId != null
    val isBoost: Boolean get() = boostId != null
}

/** Wem ein eigener Beitrag gefällt (nur beim Verfasser): die letzte Änderung nach [at] (Uhr von [likerKey]) gewinnt. */
@Entity(tableName = "feed_likes", primaryKeys = ["postId", "likerKey"])
data class FeedLikeEntity(
    val postId: String,
    val likerKey: String,
    val liked: Boolean,
    val at: Long,
    val emoji: String,
)

/**
 * Stimme in der Umfrage an einem eigenen Beitrag (nur beim Verfasser, seit DB 58): [choice] = die gewählten Antworten als
 * Maske (data.Feeds.maskOf; seit DB 59, davor die Nummer der Antwort), 0 = zurückgenommen; die letzte Änderung nach [at]
 * (Uhr von [voterKey]) gewinnt.
 */
@Entity(tableName = "feed_votes", primaryKeys = ["postId", "voterKey"])
data class FeedVoteEntity(
    val postId: String,
    val voterKey: String,
    val choice: Int,
    val at: Long,
)

/**
 * Geplanter eigener Beitrag (seit DB 58, data.FeedSchedule): zum Zeitpunkt [sendAt] postet ihn derselbe Wecker wie geplante
 * Nachrichten (data.ScheduledMessages). [text] darf leer sein (nur Medien); [content] = Fotos bzw. Video und Umfrage als JSON
 * (data.FeedSchedule.Content), die Dateien liegen als Kopie unter filesDir/scheduled/<ID>/ (data.ScheduledFiles).
 */
@Entity(tableName = "feed_scheduled")
data class FeedScheduledEntity(
    @PrimaryKey val id: String,
    val sendAt: Long,
    val createdAt: Long,
    val text: String,
    val content: String? = null,
    /**
     * Wie oft das Posten schon begonnen hat. Die Zeile bleibt, bis der Beitrag gepostet ist; nach
     * data.FeedSchedule.MAX_ATTEMPTS Versuchen (Fehler oder Prozess mittendrin beendet) bleibt er als „nicht gepostet“ in der
     * Liste stehen, statt bei jedem Start erneut zu beginnen.
     */
    @ColumnInfo(defaultValue = "0") val attempts: Int = 0,
)

/** Reaktionen mit [emoji] an einem eigenen Beitrag (FeedDao.reactionCounts). */
data class FeedEmojiCount(val emoji: String, val count: Int)

object FeedFollowState {
    const val NONE = 0
    /** Angefragt – die Antwort (Payload.FeedFollowed) steht noch aus. */
    const val REQUESTED = 1
    const val FOLLOWING = 2
}

/**
 * Folgen im Feed je Konto [key]: [following] (siehe [FeedFollowState]) = ich folge ihm, [follower] = er folgt mir. [followingAt]
 * und [followerAt] sind die Uhren der letzten Änderung (die spätere gewinnt).
 */
@Entity(tableName = "feed_people")
data class FeedPersonEntity(
    @PrimaryKey val key: String,
    @ColumnInfo(defaultValue = "0") val following: Int = FeedFollowState.NONE,
    @ColumnInfo(defaultValue = "0") val followingAt: Long = 0,
    @ColumnInfo(defaultValue = "0") val follower: Boolean = false,
    @ColumnInfo(defaultValue = "0") val followerAt: Long = 0,
    /** Seine Beiträge sind in meiner Zeitleiste ausgeblendet (seit DB 57) – nur hier, er erfährt es nicht; ich folge ihm weiter. */
    @ColumnInfo(defaultValue = "0") val muted: Boolean = false,
    /** Offene Folge-Anfrage von ihm (Uhr der Anfrage; 0 = keine) – bei „Jede Anfrage bestätigen“, bis ich annehme oder ablehne. */
    @ColumnInfo(defaultValue = "0") val requestAt: Long = 0,
)

@Dao
interface FeedDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(post: FeedPostEntity): Long

    @Upsert
    suspend fun upsert(post: FeedPostEntity)

    @Query("SELECT * FROM feed_posts WHERE authorKey = :author AND id = :id")
    suspend fun get(author: String, id: String): FeedPostEntity?

    @Query("SELECT * FROM feed_posts WHERE authorKey = :author AND id = :id")
    fun observe(author: String, id: String): Flow<FeedPostEntity?>

    /** Ein Abbild des Beitrags (jemand hat ihn geteilt), falls das Original hier nicht liegt. */
    @Query("SELECT * FROM feed_posts WHERE boostAuthor = :author AND boostId = :id ORDER BY at LIMIT 1")
    suspend fun anyBoostOf(author: String, id: String): FeedPostEntity?

    /** Die Zeitleiste: Beiträge und geteilte Beiträge, keine Kommentare – neueste zuerst. */
    @Query(
        "SELECT * FROM feed_posts WHERE replyId IS NULL " +
            "AND authorKey NOT IN (SELECT `key` FROM feed_people WHERE muted = 1) " +
            "AND (boostAuthor IS NULL OR boostAuthor NOT IN (SELECT `key` FROM feed_people WHERE muted = 1)) " +
            "ORDER BY at DESC, id LIMIT :limit",
    )
    fun observeTimeline(limit: Int): Flow<List<FeedPostEntity>>

    @Query("SELECT * FROM feed_posts WHERE authorKey = :author AND replyId IS NULL ORDER BY at DESC, id LIMIT :limit")
    fun observeByAuthor(author: String, limit: Int): Flow<List<FeedPostEntity>>

    /** Kommentare zu einem Beitrag, älteste zuerst. */
    @Query("SELECT * FROM feed_posts WHERE replyAuthor = :author AND replyId = :id ORDER BY at, id")
    fun observeReplies(author: String, id: String): Flow<List<FeedPostEntity>>

    @Query("SELECT COUNT(*) FROM feed_posts WHERE replyAuthor = :author AND replyId = :id")
    suspend fun countReplies(author: String, id: String): Int

    @Query("SELECT * FROM feed_posts WHERE replyAuthor = :author AND replyId = :id")
    suspend fun replies(author: String, id: String): List<FeedPostEntity>

    /** Die neuesten eigenen Beiträge (ohne Kommentare) zum Nachliefern an neue Follower. */
    @Query("SELECT * FROM feed_posts WHERE authorKey = :author AND replyId IS NULL ORDER BY at DESC LIMIT :limit")
    suspend fun latestByAuthor(author: String, limit: Int): List<FeedPostEntity>

    @Query("SELECT * FROM feed_posts WHERE authorKey = :author")
    suspend fun allByAuthor(author: String): List<FeedPostEntity>

    /** Was [via] weitergereicht hat (Kommentare unter seinen Beiträgen) mit diesen IDs. */
    @Query("SELECT * FROM feed_posts WHERE via = :via AND id IN (:ids)")
    suspend fun relayedBy(via: String, ids: List<String>): List<FeedPostEntity>

    /** Text nach dem Bearbeiten samt neuer Signatur; nur, wenn die Änderung neuer ist als die bisherige. */
    @Query(
        "UPDATE feed_posts SET text = :text, auth = :auth, editedAt = :at, mentions = :mentions, tags = :tags " +
            "WHERE authorKey = :author AND id = :id AND editedAt < :at",
    )
    suspend fun setText(author: String, id: String, text: String?, auth: ByteArray?, at: Long, mentions: String?, tags: String?): Int

    /** Die Zeitleiste, gefiltert: [tag] = Muster ‘% tag %’ für einen Hashtag bzw. null; [text] = Suchmuster im Text bzw. null. */
    @Query(
        "SELECT * FROM feed_posts WHERE replyId IS NULL " +
            "AND authorKey NOT IN (SELECT `key` FROM feed_people WHERE muted = 1) " +
            "AND (boostAuthor IS NULL OR boostAuthor NOT IN (SELECT `key` FROM feed_people WHERE muted = 1)) " +
            "AND (:tag IS NULL OR tags LIKE :tag) AND (:text IS NULL OR text LIKE :text ESCAPE '\\') " +
            "ORDER BY at DESC, id LIMIT :limit",
    )
    fun observeFiltered(tag: String?, text: String?, limit: Int): Flow<List<FeedPostEntity>>

    /** Beiträge mit „#“ im Text, deren Hashtags noch nicht eingetragen sind (aus einem älteren Stand). */
    @Query("SELECT * FROM feed_posts WHERE tags IS NULL AND text LIKE '%#%' LIMIT 500")
    suspend fun untagged(): List<FeedPostEntity>

    @Query("UPDATE feed_posts SET tags = :tags WHERE authorKey = :author AND id = :id")
    suspend fun setTags(author: String, id: String, tags: String?)

    /** Texte der neuesten Beiträge mit Hashtags – für die Chips über der Zeitleiste. */
    @Query("SELECT text FROM feed_posts WHERE replyId IS NULL AND tags IS NOT NULL ORDER BY at DESC LIMIT 300")
    fun observeTaggedTexts(): Flow<List<String>>

    /** Der geteilte Beitrag hinter [url] wurde bearbeitet: Die Karten im Chat zeigen den neuen Text (nicht die gelöschter). */
    @Query("UPDATE messages SET linkDescription = :text WHERE linkUrl = :url AND linkTitle IS NOT NULL AND linkTitle != ''")
    suspend fun updateShared(url: String, text: String?)

    /** Alle Kommentare eines Kontos unter Beiträgen von [me] – etwa beim Blockieren. */
    @Query("SELECT * FROM feed_posts WHERE authorKey = :author AND replyAuthor = :me")
    suspend fun commentsBy(author: String, me: String): List<FeedPostEntity>

    /** Kommentare mit diesen IDs unter Beiträgen von [author] – von wem auch immer (der Verfasser des Beitrags darf sie entfernen). */
    @Query("SELECT * FROM feed_posts WHERE replyAuthor = :author AND id IN (:ids)")
    suspend fun commentsUnder(author: String, ids: List<String>): List<FeedPostEntity>

    /** Vorschaubilder der Chat-Nachrichten, mit denen der Beitrag hinter [url] geteilt wurde (data.Feeds.shareUrl). */
    @Query("SELECT linkImagePath FROM messages WHERE linkUrl = :url AND linkImagePath IS NOT NULL")
    suspend fun sharedImages(url: String): List<String>

    /** Der geteilte Beitrag ist gelöscht: Die Karten im Chat verlieren ihren Inhalt (leerer Titel = „nicht mehr verfügbar“). */
    @Query("UPDATE messages SET linkTitle = '', linkDescription = NULL, linkImagePath = NULL WHERE linkUrl = :url")
    suspend fun clearShared(url: String)

    @Query("DELETE FROM feed_posts WHERE authorKey = :author AND id = :id")
    suspend fun delete(author: String, id: String)

    @Query("UPDATE feed_posts SET likes = :likes, replies = :replies, reactions = :reactions, statsAt = :at WHERE authorKey = :author AND id = :id")
    suspend fun setStats(author: String, id: String, likes: Int, replies: Int, reactions: String?, at: Long)

    /** Zahlen des Originals auch an seinen geteilten Abbildern. */
    @Query(
        "UPDATE feed_posts SET likes = :likes, replies = :replies, reactions = :reactions, statsAt = :at " +
            "WHERE boostAuthor = :author AND boostId = :id AND statsAt < :at",
    )
    suspend fun setBoostStats(author: String, id: String, likes: Int, replies: Int, reactions: String?, at: Long)

    /** Meine Reaktion ([reaction] null = keine) am Beitrag selbst und an allen Abbildern, mit denen er hier geteilt wurde. */
    @Query(
        "UPDATE feed_posts SET liked = :liked, myReaction = :reaction, likedAt = :at WHERE likedAt < :at AND " +
            "((authorKey = :author AND id = :id AND boostId IS NULL) OR (boostAuthor = :author AND boostId = :id))",
    )
    suspend fun setLiked(author: String, id: String, liked: Boolean, reaction: String?, at: Long)

    /** Sofort sichtbar, bis der Stand des Verfassers kommt: Reaktionen am Beitrag und seinen Abbildern. */
    @Query(
        "UPDATE feed_posts SET likes = :likes, reactions = :reactions WHERE " +
            "(authorKey = :author AND id = :id AND boostId IS NULL) OR (boostAuthor = :author AND boostId = :id)",
    )
    suspend fun showReactions(author: String, id: String, likes: Int, reactions: String?)

    @Query(
        "UPDATE feed_posts SET replies = MAX(0, replies + :delta) WHERE " +
            "(authorKey = :author AND id = :id AND boostId IS NULL) OR (boostAuthor = :author AND boostId = :id)",
    )
    suspend fun bumpReplies(author: String, id: String, delta: Int)

    /** Stand der Umfrage am Beitrag selbst (laut Verfasser bzw. selbst gezählt). */
    @Query("UPDATE feed_posts SET pollCounts = :counts, pollVoters = :voters WHERE authorKey = :author AND id = :id AND pollOptions IS NOT NULL")
    suspend fun setPollCounts(author: String, id: String, counts: String?, voters: Int)

    /** Stand der Umfrage des Originals auch an seinen geteilten Abbildern – wie [setBoostStats] nur ein neuerer als [at]. */
    @Query("UPDATE feed_posts SET pollCounts = :counts, pollVoters = :voters WHERE boostAuthor = :author AND boostId = :id AND pollOptions IS NOT NULL AND statsAt < :at")
    suspend fun setBoostPollCounts(author: String, id: String, counts: String?, voters: Int, at: Long)

    /** Meine Stimme ([option] = Maske, 0 = keine) am Beitrag selbst und an allen Abbildern, mit denen er hier geteilt wurde. */
    @Query(
        "UPDATE feed_posts SET myVote = :option, votedAt = :at WHERE votedAt < :at AND pollOptions IS NOT NULL AND " +
            "((authorKey = :author AND id = :id AND boostId IS NULL) OR (boostAuthor = :author AND boostId = :id))",
    )
    suspend fun setVote(author: String, id: String, option: Int, at: Long)

    /** Sofort sichtbar, bis der Stand des Verfassers kommt: Stimmen am Beitrag und seinen Abbildern. */
    @Query(
        "UPDATE feed_posts SET pollCounts = :counts, pollVoters = :voters WHERE pollOptions IS NOT NULL AND " +
            "((authorKey = :author AND id = :id AND boostId IS NULL) OR (boostAuthor = :author AND boostId = :id))",
    )
    suspend fun showPollCounts(author: String, id: String, counts: String?, voters: Int)

    /**
     * Umfrage vorzeitig beendet ([at] > 0): am Beitrag selbst und an allen Abbildern, mit denen er hier geteilt wurde – nur
     * einmal (das erste Ende bleibt). Liefert, wie viele Zeilen es betraf.
     */
    @Query(
        "UPDATE feed_posts SET pollClosedAt = :at WHERE pollOptions IS NOT NULL AND pollClosedAt = 0 AND " +
            "((authorKey = :author AND id = :id AND boostId IS NULL) OR (boostAuthor = :author AND boostId = :id))",
    )
    suspend fun closePoll(author: String, id: String, at: Long): Int

    /** Wie viele Beiträge (auch geteilte Abbilder) die Foto-Datei zeigen; [pattern] = ‘%<fileId>%’ (FeedPostEntity.photoFiles). */
    @Query("SELECT COUNT(*) FROM feed_posts WHERE photoFiles LIKE :pattern")
    suspend fun countByPhoto(pattern: String): Int

    /** Wie viele Beiträge (auch geteilte Abbilder) das Video [fileId] zeigen – erst mit dem letzten geht die Datei. */
    @Query("SELECT COUNT(*) FROM feed_posts WHERE fileId = :fileId")
    suspend fun countByFile(fileId: String): Int

    /** Fremde Beiträge (keine Kommentare unter eigenen), die vor [before] ankamen – zum Aufräumen. */
    @Query("SELECT * FROM feed_posts WHERE authorKey != :me AND (replyAuthor IS NULL OR replyAuthor != :me) AND receivedAt < :before LIMIT 500")
    suspend fun oldForeign(me: String, before: Long): List<FeedPostEntity>

    /**
     * Name und Profilbild eines Verfassers, der hier kein Kontakt ist (aus einem geteilten Beitrag bzw. weitergereichten
     * Kommentar) – nur, solange sein eigenes Profil nie ankam (profileVersion 0) und nichts eingetragen ist.
     */
    @Query("UPDATE contacts SET avatarPath = :path, avatarHash = :hash WHERE `key` = :key AND avatarPath IS NULL AND profileVersion = 0 AND saved = 0")
    suspend fun setStrangerAvatar(key: String, path: String, hash: String): Int

    @Query("UPDATE contacts SET name = :name WHERE `key` = :key AND name = '' AND profileVersion = 0 AND saved = 0")
    suspend fun setStrangerName(key: String, name: String)

    /** Alles, was [via] weitergereicht hat. */
    @Query("SELECT * FROM feed_posts WHERE via = :via")
    suspend fun allVia(via: String): List<FeedPostEntity>

    @Query(
        "SELECT COUNT(*) FROM feed_posts WHERE replyId IS NULL AND authorKey != :me AND receivedAt > :since " +
            "AND authorKey NOT IN (SELECT `key` FROM feed_people WHERE muted = 1)",
    )
    fun observeNewSince(me: String, since: Long): Flow<Int>

    // Herzen an eigenen Beiträgen

    @Query("SELECT * FROM feed_likes WHERE postId = :postId AND likerKey = :liker")
    suspend fun like(postId: String, liker: String): FeedLikeEntity?

    @Upsert
    suspend fun upsertLike(like: FeedLikeEntity)

    @Query("SELECT COUNT(*) FROM feed_likes WHERE postId = :postId AND liked = 1")
    suspend fun countLikes(postId: String): Int

    @Query("SELECT emoji, COUNT(*) AS count FROM feed_likes WHERE postId = :postId AND liked = 1 GROUP BY emoji ORDER BY count DESC, emoji")
    suspend fun reactionCounts(postId: String): List<FeedEmojiCount>

    /** Wer auf meinen Beitrag reagiert hat, neueste zuerst. */
    @Query("SELECT * FROM feed_likes WHERE postId = :postId AND liked = 1 ORDER BY at DESC")
    fun observeLikers(postId: String): Flow<List<FeedLikeEntity>>

    @Query("DELETE FROM feed_likes WHERE postId = :postId")
    suspend fun deleteLikes(postId: String)

    // Stimmen an Umfragen eigener Beiträge

    @Query("SELECT * FROM feed_votes WHERE postId = :postId AND voterKey = :voter")
    suspend fun vote(postId: String, voter: String): FeedVoteEntity?

    @Upsert
    suspend fun upsertVote(vote: FeedVoteEntity)

    /** Die geltenden Stimmen (Masken) an meinem Beitrag – ohne zurückgenommene. */
    @Query("SELECT choice FROM feed_votes WHERE postId = :postId AND choice > 0")
    suspend fun votes(postId: String): List<Int>

    /** Wer an meinem Beitrag wie abgestimmt hat, die neueste Stimme zuerst – nur der Verfasser hat diese Zeilen. */
    @Query("SELECT * FROM feed_votes WHERE postId = :postId AND choice > 0 ORDER BY at DESC")
    fun observeVotes(postId: String): Flow<List<FeedVoteEntity>>

    @Query("DELETE FROM feed_votes WHERE postId = :postId")
    suspend fun deleteVotes(postId: String)

    // Geplante eigene Beiträge

    @Upsert
    suspend fun upsertScheduled(post: FeedScheduledEntity)

    @Query("SELECT * FROM feed_scheduled WHERE id = :id")
    suspend fun scheduled(id: String): FeedScheduledEntity?

    /** Geplante Beiträge, der nächste zuerst. */
    @Query("SELECT * FROM feed_scheduled ORDER BY sendAt, id")
    fun observeScheduled(): Flow<List<FeedScheduledEntity>>

    /** Fällige, die noch von selbst gepostet werden dürfen (weniger als [maxAttempts] Versuche). */
    @Query("SELECT * FROM feed_scheduled WHERE sendAt <= :now AND attempts < :maxAttempts ORDER BY sendAt, id")
    suspend fun dueScheduled(now: Long, maxAttempts: Int): List<FeedScheduledEntity>

    /** Zeitpunkt des nächsten (für den Wecker), ohne die, die gerade rausgehen ([busy]) oder aufgegeben sind; null = keiner. */
    @Query("SELECT MIN(sendAt) FROM feed_scheduled WHERE id NOT IN (:busy) AND attempts < :maxAttempts")
    suspend fun nextScheduled(busy: List<String>, maxAttempts: Int): Long?

    /** Versuch merken, bevor gepostet wird; 0 = die Zeile gibt es nicht mehr. */
    /**
     * Geplanten Beitrag an Ort und Stelle ändern (data.FeedRepository.updateScheduled): Zeitpunkt, Text und Inhalt; die
     * Versuche zählen neu. Liefert 0, wenn es ihn nicht mehr gibt (inzwischen gepostet bzw. gelöscht).
     */
    @Query("UPDATE feed_scheduled SET sendAt = :sendAt, text = :text, content = :content, attempts = 0 WHERE id = :id")
    suspend fun updateScheduled(id: String, sendAt: Long, text: String, content: String?): Int

    @Query("UPDATE feed_scheduled SET attempts = :attempts WHERE id = :id")
    suspend fun setScheduledAttempts(id: String, attempts: Int): Int

    /** Ohne Änderung schreiben, damit [observeScheduled] sich meldet (ein Beitrag, der gerade gepostet wurde, taucht wieder auf). */
    @Query("UPDATE feed_scheduled SET attempts = attempts WHERE id = :id")
    suspend fun touchScheduled(id: String)

    /** Liefert 1, wenn er noch da war. */
    @Query("DELETE FROM feed_scheduled WHERE id = :id")
    suspend fun deleteScheduled(id: String): Int

    @Query("SELECT id FROM feed_scheduled")
    suspend fun scheduledIds(): List<String>

    // Folgen

    @Query("SELECT * FROM feed_people WHERE `key` = :key")
    suspend fun person(key: String): FeedPersonEntity?

    @Query("SELECT * FROM feed_people")
    fun observePeople(): Flow<List<FeedPersonEntity>>

    @Upsert
    suspend fun upsertPerson(person: FeedPersonEntity)

    @Query("SELECT `key` FROM feed_people WHERE follower = 1")
    suspend fun followers(): List<String>

    /**
     * Gespeicherte, nicht blockierte Kontakte, über deren Feed noch nie entschieden wurde (weder gefolgt noch entfolgt) –
     * für „Kontakten automatisch folgen“. Ohne Bridges (Kontakte nur der Kopplung wegen) und ohne Konten, deren Version
     * bekanntermaßen noch keinen Feed kennt ([feeds] = Hello.FEATURE_FEEDS; 0 = noch nichts von ihm gehört).
     */
    @Query(
        "SELECT c.`key` FROM contacts c LEFT JOIN feed_people p ON p.`key` = c.`key` " +
            "WHERE c.saved = 1 AND c.blocked = 0 AND (c.features = 0 OR (c.features & :feeds) != 0) " +
            "AND c.`key` NOT IN (SELECT `key` FROM bridges) AND (p.`key` IS NULL OR (p.following = 0 AND p.followingAt = 0))",
    )
    fun observeUnfollowedContacts(feeds: Int): Flow<List<String>>
}
