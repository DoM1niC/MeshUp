package eu.threedns.meshup.data.db

import androidx.room3.Dao
import androidx.room3.Embedded
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

/** Chat [id] und ein Zeitpunkt [at] (etwa die letzte eigene Nachricht, MessageDao.lastOwnPerChat). */
data class ChatTime(val id: String, val at: Long)

data class ChatListRow(
    @Embedded val conversation: ConversationEntity,
    val lastText: String?,
    val lastKind: Int?,
    val lastOutgoing: Boolean?,
    val lastStatus: Int?,
    val lastDeleted: Boolean?,
    val lastSenderKey: String?,
    val lastSenderName: String?,
    val peerName: String?,
    val peerAlias: String?,
    val peerAvatar: String?,
    val peerSaved: Boolean?,
    val lastFileName: String?,
    val lastFileMime: String?,
    /**
     * Datei der letzten Nachricht, ob sie ganz da ist (bzw. eigene) und ihre Größe – Musik zeigt dann Titel und Interpret,
     * eine .vcf den Namen des Kontakts.
     */
    val lastFileId: String? = null,
    val lastFileReady: Boolean? = null,
    val lastFileSize: Long? = null,
    /** Letzte Nachricht ist „Einmal ansehen“. */
    val lastViewOnce: Boolean? = null,
    /** Letzte Nachricht ist ein Funkspruch (Sprachnachricht vom Funkgerät). */
    val lastRadio: Boolean? = null,
    /** Letzte Nachricht ist eine Videonotiz. */
    val lastVideoNote: Boolean? = null,
    /** Letzte Nachricht ist ein Sticker (MessageEntity.sticker, JSON) – „😀 Sticker“ statt „Foto“. */
    val lastSticker: String? = null,
    /** Gruppen und Broadcast-Listen: Zahl der Mitglieder bzw. Empfänger (für „3 Empfänger“). */
    val memberCount: Int = 0,
    /** Ungelesene Nachricht, in der ich erwähnt bin (persönlich oder „@alle“) – „@“ in der Chatliste wie bei WhatsApp. */
    val unreadMention: Boolean = false,
    /** Letzte Nachricht steht in einem Thread: die Wurzel (data.Threads) – der Computer öffnet dann den Thread. */
    val lastThread: String? = null,
    /** Eigene Listen, in denen der Chat steht (IDs, durch Komma getrennt; data.ChatLists) – null = in keiner. */
    val listIds: String? = null,
    /** Ankündigungsgruppe ohne eigenes Bild: das ihrer Community ([COMMUNITY_AVATAR]); sonst null. */
    val communityAvatar: String? = null,
) {
    /** Die IDs aus [listIds]. */
    fun lists(): List<String> = listIds?.split(',')?.filter { it.isNotEmpty() }.orEmpty()

    /** Bild der Gruppe – eine Ankündigungsgruppe ohne eigenes zeigt das ihrer Community. */
    fun groupAvatar(): String? = conversation.avatarPath ?: communityAvatar
}

/** Chat für App-Shortcuts und Direct Share ([ConversationDao.observeShortcutRows]) – ohne letzte Nachricht. */
data class ShortcutRow(
    @Embedded val conversation: ConversationEntity,
    /** Name laut Profil bzw. (Netz-Einzelchat) laut Bridge. */
    val peerName: String?,
    val peerAlias: String?,
    val peerAvatar: String?,
    /** Gegenüber blockiert. */
    val peerBlocked: Boolean = false,
    /** Ankündigungsgruppe ohne eigenes Bild: das ihrer Community ([COMMUNITY_AVATAR]); sonst null. */
    val communityAvatar: String? = null,
) {
    /** Bild der Gruppe – eine Ankündigungsgruppe ohne eigenes zeigt das ihrer Community. */
    fun groupAvatar(): String? = conversation.avatarPath ?: communityAvatar
}

@androidx.compose.runtime.Immutable
data class MessageRow(
    @Embedded val message: MessageEntity,
    val senderName: String?,
    val replyText: String?,
    val replyKind: Int?,
    val replySenderKey: String?,
    val replyOutgoing: Boolean?,
    val replyDeleted: Boolean?,
    val replyMediaPath: String?,
    val replySenderName: String?,
    /** Zitierte Nachricht ist „Einmal ansehen“ – dann ohne Vorschaubild. */
    val replyViewOnce: Boolean? = null,
    /** Zitierte Datei-Nachricht: ihre Datei – für „🎵 Titel – Interpret“ bzw. „📎 Name“ im Zitat. */
    val replyFileId: String? = null,
    /** Zitierte Nachricht ist eine Videonotiz – „Videonotiz“ mit rundem Vorschaubild statt des Dateinamens. */
    val replyVideoNote: Boolean? = null,
    /** Zitierte Nachricht ist ein Sticker (MessageEntity.sticker) – „Sticker“ statt „Foto“. */
    val replySticker: String? = null,
)

/**
 * Zusammenfassung eines Threads (data.Threads, wie Matrix m.thread) aus [MessageDao.threadSummaries]: Wurzel [root], Zahl der
 * Antworten, die letzte Antwort (Zeit, Absender, Art und Text für die Vorschau), ungelesene Antworten und ob ich darin geschrieben
 * habe ([ownReplies] > 0). Dazu die Wurzel selbst, soweit sie hier liegt ([rootKind] null = unbekannt, älter als der Verlauf).
 */
@androidx.compose.runtime.Immutable
data class ThreadSummaryRow(
    val root: String,
    val count: Int,
    val lastAt: Long,
    val lastId: String,
    val lastSenderKey: String,
    val lastOutgoing: Boolean,
    val lastKind: Int,
    val lastText: String?,
    val lastDeleted: Boolean,
    val lastSticker: String?,
    val lastViewOnce: Boolean,
    val lastVideoNote: Boolean,
    val lastRadio: Boolean,
    val lastFileName: String?,
    val lastFileMime: String?,
    val lastSenderName: String?,
    val unread: Int,
    val ownReplies: Int,
    val rootSenderKey: String?,
    val rootOutgoing: Boolean?,
    val rootKind: Int?,
    val rootText: String?,
    val rootDeleted: Boolean?,
    val rootSticker: String?,
    val rootViewOnce: Boolean?,
    val rootVideoNote: Boolean?,
    val rootTimestamp: Long?,
    val rootFileName: String?,
    val rootFileMime: String?,
    val rootSenderName: String?,
) {
    /** „Meine Threads“: ich habe darin geschrieben oder bin der Autor der Wurzel. */
    val mine: Boolean get() = ownReplies > 0 || rootOutgoing == true
}

/** Standort für die Karte: Nachricht mit Namen und Profilbild des Absenders. */
data class MapLocationRow(
    @Embedded val message: MessageEntity,
    val senderName: String?,
    val senderAvatar: String?,
)

data class RelayStats(val count: Int, val bytes: Long)

/** Foto oder Video für die Lightbox; bei Videos der Typ aus der Dateitabelle. */
data class ViewerMediaRow(
    @Embedded val message: MessageEntity,
    val fileMime: String?,
)

/** Markierte Nachricht für die Übersicht: mit Absender, Chat und (bei Dateien) Name und Typ. */
@androidx.compose.runtime.Immutable
data class StarredRow(
    @Embedded val message: MessageEntity,
    val senderName: String?,
    val senderAvatar: String?,
    val chatType: Int,
    val chatTitle: String?,
    val chatAvatar: String?,
    val peerName: String?,
    val peerAlias: String?,
    val fileName: String?,
    val fileMime: String?,
    /** Broadcast-Listen: Zahl der Empfänger (für den automatischen Namen). */
    val chatMembers: Int = 0,
)

/** Reiter von „Medien, Links und Doks“ ([MessageDao.galleryPage]) – wie in der App (ui.chat.MediaGalleryScreen). */
object GalleryTab {
    /** Fotos sowie Dateien mit Bild- oder Video-Typ. */
    const val MEDIA = 0

    /** Übrige Dateien. */
    const val DOCS = 1

    /** Nachrichten mit Linkvorschau (auch Fotos mit Link in der Bildunterschrift – die stehen dann in beiden Reitern). */
    const val LINKS = 2
}

/** Einträge je Reiter von „Medien, Links und Doks“; [total] = alle zusammen (eine Nachricht kann in zwei Reitern stehen). */
data class GalleryCounts(val media: Int, val docs: Int, val links: Int, val total: Int)

/** Angepinnte Nachricht für die Leiste oben im Chat: mit Absender und (bei Dateien) Name und Typ. */
@androidx.compose.runtime.Immutable
data class PinnedRow(
    @Embedded val message: MessageEntity,
    val pinnedAt: Long,
    val pinUntil: Long,
    val pinnedBy: String,
    val senderName: String?,
    val fileName: String?,
    val fileMime: String?,
)

@Dao
interface ContactDao {
    /** Wann Kontakte ihre Abwesenheit geändert haben (data.Away) – nur als Anstoß, dass sich etwas getan hat. */
    @Query("SELECT awayAt FROM contacts WHERE awayAt > 0 ORDER BY `key`")
    fun observeAwayMarks(): Flow<List<Long>>

    @Query("SELECT * FROM contacts WHERE `key` = :key")
    suspend fun get(key: String): ContactEntity?

    @Query("SELECT * FROM contacts WHERE `key` = :key")
    fun observe(key: String): Flow<ContactEntity?>

    @Query("SELECT * FROM contacts WHERE saved = 1 ORDER BY COALESCE(alias, name) COLLATE NOCASE")
    fun observeSaved(): Flow<List<ContactEntity>>

    @Query("SELECT * FROM contacts WHERE saved = 1 AND blocked = 0")
    suspend fun savedUnblocked(): List<ContactEntity>

    @Query("SELECT * FROM contacts")
    fun observeAll(): Flow<List<ContactEntity>>

    /** Schlüssel blockierter Kontakte (Konten) – ihre Geräte weist die Engine ab. */
    @Query("SELECT `key` FROM contacts WHERE blocked = 1")
    fun observeBlockedKeys(): Flow<List<String>>

    @Query("SELECT * FROM contacts WHERE `key` IN (:keys)")
    suspend fun getMany(keys: List<String>): List<ContactEntity>

    @Query("UPDATE contacts SET pushEndpoint = :endpoint WHERE `key` = :key")
    suspend fun setPushEndpoint(key: String, endpoint: String?)

    /** Mehrgeräte: bekannte Fähigkeiten eines Kontos (siehe [ContactEntity.features]). */
    @Query("UPDATE contacts SET features = :features WHERE `key` = :key")
    suspend fun setFeatures(key: String, features: Int)

    /**
     * Weckbare Geräte (zum Wecken per Push), je Geräteschlüssel: die Hauptgeräte bekannter, nicht blockierter Kontakte
     * (D0 = Konto, Adresse aus ihrem Profil) und – Mehrgeräte – einzelne Geräte, solange sie in der geprüften Liste ihres
     * Kontos stehen (Zweitgeräte der Kontakte, die eigenen Geräte). Ohne Mehrgeräte genau die Kontakte wie bisher.
     */
    @Query(
        """
        SELECT `key`, pushEndpoint FROM contacts WHERE pushEndpoint IS NOT NULL AND blocked = 0
        UNION ALL
        SELECT p.deviceKey AS `key`, p.endpoint AS pushEndpoint FROM push_endpoints p
            INNER JOIN devices d ON d.deviceKey = p.deviceKey AND d.accountKey = p.accountKey
            WHERE p.accountKey NOT IN (SELECT `key` FROM contacts WHERE blocked = 1)
        """,
    )
    fun observePushEndpoints(): Flow<List<PushTarget>>

    /** Für Mesh-Nodes: gespeicherte Kontakte und Einzelchats, ohne Blockierte. */
    @Query(
        """
        SELECT `key` FROM contacts WHERE saved = 1 AND blocked = 0
        UNION
        SELECT peerKey FROM conversations WHERE type = 0 AND peerKey IS NOT NULL
            AND peerKey NOT IN (SELECT `key` FROM contacts WHERE blocked = 1)
        """,
    )
    fun observeRelayWatch(): Flow<List<String>>

    @Query("SELECT * FROM contacts WHERE `key` IN (:keys)")
    fun observeMany(keys: List<String>): Flow<List<ContactEntity>>

    @Upsert
    suspend fun upsert(contact: ContactEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(contact: ContactEntity): Long

    /**
     * „Zuletzt online“ – nur, wenn es sich um mindestens [minStep] ms ändert (bzw. auf 0 = „teilt ihn nicht“ oder von 0 aus):
     * Jede Online-Meldung schriebe sonst die Zeile neu, und mit ihr liefen Chatliste und alle Kontakt-Flows neu.
     */
    @Query(
        "UPDATE contacts SET lastSeen = :time WHERE `key` = :key AND lastSeen != :time " +
            "AND (:time = 0 OR lastSeen = 0 OR ABS(lastSeen - :time) >= :minStep)",
    )
    suspend fun touch(key: String, time: Long, minStep: Long = 0)

    /**
     * „Zuletzt online“ aus einem Hinweis im Postfach (data.SeenNotes) – nur nach vorn und um mindestens [minStep] ms. Auch von 0
     * aus (noch nie direkt bekommen): Wer es nicht teilt, schickt keinen Hinweis, und wer es nicht mehr teilt, einmal 0.
     */
    @Query("UPDATE contacts SET lastSeen = :time WHERE `key` = :key AND blocked = 0 AND :time - lastSeen >= :minStep")
    suspend fun raiseLastSeen(key: String, time: Long, minStep: Long)

    /**
     * Für „zuletzt online“ im Postfach (data.SeenNotes): gespeicherte Kontakte und Gegenüber der Einzelchats mit Aktivität seit
     * [since] – wer zuletzt geschrieben hat, zuerst; gespeicherte ohne Chat zuletzt.
     */
    @Query(
        """
        SELECT k FROM (
            SELECT peerKey AS k, lastActivity AS at FROM conversations WHERE type = 0 AND peerKey IS NOT NULL AND lastActivity >= :since
            UNION ALL
            SELECT ct.`key` AS k, COALESCE((SELECT MAX(cv.lastActivity) FROM conversations cv WHERE cv.type = 0 AND cv.peerKey = ct.`key`), 0) AS at
                FROM contacts ct WHERE ct.saved = 1 AND ct.blocked = 0
        ) GROUP BY k ORDER BY MAX(at) DESC LIMIT :limit
        """,
    )
    suspend fun seenNoteTargets(since: Long, limit: Int): List<String>

    @Query("UPDATE contacts SET profileSentVersion = :version WHERE `key` = :key")
    suspend fun setProfileSent(key: String, version: Long)

    @Query("DELETE FROM contacts WHERE `key` = :key")
    suspend fun delete(key: String)
}

/**
 * Chats, die die Chatliste zeigt (Alias c): alle außer Netz-Chats, deren Bridge nicht (mehr) gekoppelt ist, sowie Status und
 * Spaces aus dem Netz – und außer MeshUp-Communitys (type 4, nur im Reiter „Communitys“).
 */
private const val LISTED_CHAT =
    "c.type NOT IN (3, 4) OR (c.type = 3 AND c.bridgeKey IN (SELECT `key` FROM bridges WHERE pairedAt > 0) AND (c.netKind IS NULL OR c.netKind NOT IN ('status', 'space')))"

/**
 * Bild der Community für ihre Ankündigungsgruppe (Alias c), solange die Gruppe kein eigenes hat – wie bei WhatsApp, wo die
 * Ankündigungen das Community-Bild tragen. Netz: defaultSub bzw. Fähigkeiten „…+cag“ (networks.NetCommunity.isAnnouncement),
 * Community = der Space [ConversationEntity.parentId]; MeshUp: Eintrag als Ankündigungsgruppe in community_groups. Sonst null.
 */
internal const val COMMUNITY_AVATAR =
    "(SELECT pc.avatarPath FROM conversations pc WHERE c.avatarPath IS NULL AND pc.id = c.parentId AND (" +
        "(c.type = 3 AND (c.netDefaultSub = 1 OR c.capabilities LIKE '%+cag\"%')) OR " +
        "(c.type = 1 AND EXISTS (SELECT 1 FROM community_groups cg WHERE cg.groupId = c.id AND cg.communityId = c.parentId AND cg.announcement = 1))))"

/** Abfrage der Chatliste ([ConversationDao.observeList], [ConversationDao.list]). */
internal const val CHAT_LIST =
    """
        SELECT c.*,
          m.text AS lastText, m.kind AS lastKind, m.outgoing AS lastOutgoing, m.status AS lastStatus,
          m.deleted AS lastDeleted, m.senderKey AS lastSenderKey,
          COALESCE(sc.alias, NULLIF(sc.name, ''), NULLIF(gm.name, ''), xs.name) AS lastSenderName,
          COALESCE(NULLIF(p.name, ''), xp.name) AS peerName, p.alias AS peerAlias, COALESCE(p.avatarPath, xp.avatarPath) AS peerAvatar, p.saved AS peerSaved,
          f.name AS lastFileName, f.mime AS lastFileMime, f.fileId AS lastFileId, (f.complete OR f.own) AS lastFileReady, f.size AS lastFileSize,
          m.viewOnce AS lastViewOnce, m.radio AS lastRadio, m.videoNote AS lastVideoNote, m.sticker AS lastSticker, m.threadRootId AS lastThread,
          (SELECT COUNT(*) FROM group_members bm WHERE bm.groupId = c.id) AS memberCount,
          EXISTS (SELECT 1 FROM messages um WHERE um.conversationId = c.id AND um.mentionsMe = 1 AND um.read = 0 AND um.outgoing = 0 AND um.deleted = 0) AS unreadMention,
          (SELECT group_concat(lm.listId) FROM chat_list_members lm JOIN chat_lists cl ON cl.id = lm.listId WHERE lm.conversationId = c.id AND cl.deleted = 0) AS listIds,
          """ + COMMUNITY_AVATAR + """ AS communityAvatar
        FROM conversations c
        LEFT JOIN messages m ON m.id = c.lastMessageId
        LEFT JOIN files f ON f.fileId = m.fileId
        LEFT JOIN contacts sc ON sc.`key` = m.senderKey
        LEFT JOIN group_members gm ON gm.groupId = c.id AND gm.memberKey = m.senderKey
        LEFT JOIN ext_contacts xs ON xs.id = m.senderKey
        LEFT JOIN contacts p ON p.`key` = c.peerKey
        LEFT JOIN ext_contacts xp ON xp.id = c.peerKey
        WHERE """ + LISTED_CHAT + """
        ORDER BY c.pinned DESC, c.lastActivity DESC
        """

@Dao
interface ConversationDao {
    @Query(CHAT_LIST)
    fun observeList(): Flow<List<ChatListRow>>

    /** Chats, deren Community bzw. Space [parentId] ist (MeshUp-Communitys: Gruppen und Ankündigungsgruppe). */
    @Query("SELECT * FROM conversations WHERE parentId = :parentId")
    suspend fun childrenOf(parentId: String): List<ConversationEntity>

    /** Ankündigungsgruppe [id] ohne eigenes Bild: das Bild ihrer Community ([COMMUNITY_AVATAR]); sonst null. */
    @Query("SELECT " + COMMUNITY_AVATAR + " FROM conversations c WHERE c.id = :id")
    suspend fun communityAvatar(id: String): String?

    /** Wie [communityAvatar], beobachtet – für den Kopf des Chats. */
    @Query("SELECT " + COMMUNITY_AVATAR + " FROM conversations c WHERE c.id = :id")
    fun observeCommunityAvatar(id: String): Flow<String?>

    /** Wie [observeList], einmal – für die geteilte, gedrosselte Chatliste (data.ChatListSource), die selbst beobachtet. */
    @Query(CHAT_LIST)
    suspend fun list(): List<ChatListRow>

    /**
     * Chats der Chatliste ohne letzte Nachricht, Dateien und Zähler – für App-Shortcuts und Direct Share (share.ShortcutPicks):
     * mit Name, Bild und Sperre des Gegenübers. Liest messages nicht, läuft also nicht bei jeder Nachricht neu wie [observeList].
     */
    @Query(
        """
        SELECT c.*, COALESCE(NULLIF(p.name, ''), xp.name) AS peerName, p.alias AS peerAlias,
          COALESCE(p.avatarPath, xp.avatarPath) AS peerAvatar, COALESCE(p.blocked, 0) AS peerBlocked,
          """ + COMMUNITY_AVATAR + """ AS communityAvatar
        FROM conversations c
        LEFT JOIN contacts p ON p.`key` = c.peerKey
        LEFT JOIN ext_contacts xp ON xp.id = c.peerKey
        WHERE """ + LISTED_CHAT,
    )
    fun observeShortcutRows(): Flow<List<ShortcutRow>>

    /**
     * Welche der Chats [ids] die Chatliste ([observeList]) zeigt und nicht gesperrt sind (data.ChatLocks) – für den Computer
     * (Anrufliste, Medien eines Chats), der gesperrte Chats nicht kennt.
     */
    @Query("SELECT c.id FROM conversations c WHERE c.id IN (:ids) AND c.locked = 0 AND (" + LISTED_CHAT + ")")
    suspend fun listedIds(ids: List<String>): List<String>

    @Query("SELECT * FROM conversations WHERE id = :id")
    suspend fun get(id: String): ConversationEntity?

    /** Mehrgeräte Phase 7: die anonyme Gruppe mit Pseudonym [key] als eigener Identität. */
    @Query("SELECT * FROM conversations WHERE selfKey = :key LIMIT 1")
    suspend fun getBySelfKey(key: String): ConversationEntity?

    @Query("SELECT * FROM conversations WHERE id = :id")
    fun observe(id: String): Flow<ConversationEntity?>

    /**
     * Alle ungelesenen Nachrichten in nicht stummgeschalteten Chats (Benachrichtigung ohne Inhalt), ohne gelöschte. CROSS JOIN:
     * je Chat über den Index (conversationId, read, timestamp) nur seine ungelesenen – sonst liefe es durch alle Nachrichten.
     */
    @Query(
        """
        SELECT COUNT(*) FROM conversations c CROSS JOIN messages m ON m.conversationId = c.id AND m.read = 0
        WHERE c.muted = 0 AND m.outgoing = 0 AND m.deleted = 0 AND m.kind != 2
        """,
    )
    suspend fun unreadTotal(): Int

    /**
     * Ungelesene, nicht gesperrte und nicht archivierte Chats (Zahl am Reiter „Chats“) – gesperrte zählen nur am Eintrag
     * „Gesperrte Chats“, der nichts verrät, solange sie ausgeblendet sind; archivierte am Eintrag „Archiviert“.
     */
    @Query("SELECT COUNT(*) FROM conversations WHERE unreadCount > 0 AND locked = 0 AND archived = 0")
    fun observeUnreadChats(): Flow<Int>

    /**
     * Wie [unreadTotal], nur in gesperrten Chats – für die gemeinsame Benachrichtigung ohne Absender und Inhalt
     * (notifications.LockedNotifications).
     */
    @Query(
        """
        SELECT COUNT(*) FROM conversations c CROSS JOIN messages m ON m.conversationId = c.id AND m.read = 0
        WHERE c.locked = 1 AND c.muted = 0 AND m.outgoing = 0 AND m.deleted = 0 AND m.kind != 2
        """,
    )
    suspend fun unreadLockedTotal(): Int

    @Upsert
    suspend fun upsert(conversation: ConversationEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(conversation: ConversationEntity): Long

    @Query("UPDATE conversations SET lastMessageId = :messageId, lastActivity = MAX(lastActivity, :time) WHERE id = :id")
    suspend fun setLast(id: String, messageId: String?, time: Long)

    @Query("UPDATE conversations SET unreadCount = unreadCount + 1 WHERE id = :id")
    suspend fun incrementUnread(id: String)

    @Query("UPDATE conversations SET unreadCount = 0 WHERE id = :id")
    suspend fun clearUnread(id: String)

    /** Zahl der Ungelesenen neu aus den Nachrichten (Mehrgeräte: auf einem anderen eigenen Gerät gelesen). */
    @Query("UPDATE conversations SET unreadCount = (SELECT COUNT(*) FROM messages WHERE conversationId = :id AND outgoing = 0 AND read = 0) WHERE id = :id")
    suspend fun recountUnread(id: String)

    /** Als ungelesen markieren (Menü der Chatliste am Computer, App): mindestens 1, bis der Chat gelesen wird. */
    @Query("UPDATE conversations SET unreadCount = 1 WHERE id = :id AND unreadCount = 0")
    suspend fun markUnread(id: String)

    @Query("UPDATE conversations SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: String, pinned: Boolean)

    @Query("UPDATE conversations SET muted = :muted WHERE id = :id")
    suspend fun setMuted(id: String, muted: Boolean)

    @Query("UPDATE conversations SET draft = :draft, draftMentions = :mentions WHERE id = :id")
    suspend fun setDraft(id: String, draft: String?, mentions: String? = null)

    @Query("UPDATE conversations SET disappearingMs = :ms WHERE id = :id")
    suspend fun setDisappearing(id: String, ms: Long)

    @Query("UPDATE conversations SET favorite = :favorite WHERE id = :id")
    suspend fun setFavorite(id: String, favorite: Boolean)

    // ---------------------------------------------------------------- Chats sperren (data.ChatLocks)

    @Query("UPDATE conversations SET locked = :locked WHERE id = :id")
    suspend fun setLocked(id: String, locked: Boolean)

    @Query("UPDATE conversations SET archived = :archived WHERE id = :id")
    suspend fun setArchived(id: String, archived: Boolean)

    /**
     * Ist dieser Chat gesperrt? null = es gibt ihn (noch) nicht. Wer einen Chat zeigt oder aus der App hinausgibt (Export,
     * Teilen, Computer), fragt hier – und lässt ihn vorher entsperren (data.ChatLocks.isLocked).
     */
    @Query("SELECT locked FROM conversations WHERE id = :id")
    suspend fun isLocked(id: String): Boolean?

    /** Wie [isLocked] als Flow – für die Sperre vor dem Chat (ui.chatlock.ChatLockGate). */
    @Query("SELECT locked FROM conversations WHERE id = :id")
    fun observeLocked(id: String): Flow<Boolean?>

    /** IDs aller gesperrten Chats. */
    @Query("SELECT id FROM conversations WHERE locked = 1")
    suspend fun lockedIds(): List<String>

    @Query("SELECT id FROM conversations WHERE locked = 1")
    fun observeLockedIds(): Flow<List<String>>

    /** Gruppen, in denen [key] Mitglied ist (für „Gemeinsame Gruppen"). */
    @Query("SELECT c.* FROM conversations c INNER JOIN group_members m ON m.groupId = c.id WHERE m.memberKey = :key AND c.type = 1 AND c.active = 1 ORDER BY c.lastActivity DESC")
    fun observeGroupsOf(key: String): Flow<List<ConversationEntity>>

    /** Gruppen, in denen man selbst (Hauptidentität) Admin ist. */
    @Query("SELECT c.* FROM conversations c INNER JOIN group_members m ON m.groupId = c.id WHERE m.memberKey = :me AND m.admin = 1 AND c.type = 1 AND c.active = 1 AND c.selfKey IS NULL ORDER BY c.title")
    fun observeAdminGroups(me: String): Flow<List<ConversationEntity>>

    /** Wie [observeAdminGroups], einmal (MeshUp-Communitys: „Vorhandene Gruppe hinzufügen“). */
    @Query("SELECT c.* FROM conversations c INNER JOIN group_members m ON m.groupId = c.id WHERE m.memberKey = :me AND m.admin = 1 AND c.type = 1 AND c.active = 1 AND c.selfKey IS NULL ORDER BY c.title")
    suspend fun adminGroups(me: String): List<ConversationEntity>

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface GroupDao {
    @Query("SELECT * FROM group_members WHERE groupId = :groupId ORDER BY admin DESC, name COLLATE NOCASE")
    fun observeMembers(groupId: String): Flow<List<GroupMemberEntity>>

    @Query("SELECT * FROM group_members WHERE groupId = :groupId")
    suspend fun members(groupId: String): List<GroupMemberEntity>

    /** Gruppen, in denen [me] Moderator ist (Format 4, kein Admin) – für „chats“ am Computer (Stufe 59). */
    @Query("SELECT groupId FROM group_members WHERE memberKey = :me AND moderator = 1 AND admin = 0")
    suspend fun moderatorGroups(me: String): List<String>

    /** Gruppen mit mindestens einem Moderator (Hinweis „Nur Admins und Moderatoren …“ am Computer). */
    @Query("SELECT DISTINCT groupId FROM group_members WHERE moderator = 1 AND admin = 0")
    suspend fun groupsWithModerators(): List<String>

    /** Mitglieder aller Gruppen, in denen man mit der Hauptidentität noch ist – für die eigene Geräteliste (Mehrgeräte). */
    @Query(
        "SELECT DISTINCT memberKey FROM group_members WHERE anonymous = 0 AND groupId IN " +
            "(SELECT id FROM conversations WHERE type = 1 AND active = 1 AND selfKey IS NULL)",
    )
    suspend fun activeMemberKeys(): List<String>

    /** Anonyme Mitglieder (Pseudonyme) aller Gruppen – Umschläge an sie bietet das Inventar überall an (mesh.InventoryRules). */
    @Query("SELECT DISTINCT memberKey FROM group_members WHERE anonymous = 1")
    suspend fun anonymousMemberKeys(): List<String>

    @Upsert
    suspend fun upsertAll(members: List<GroupMemberEntity>)

    @Query("DELETE FROM group_members WHERE groupId = :groupId")
    suspend fun deleteAll(groupId: String)

    @Query("DELETE FROM group_members WHERE groupId = :groupId AND memberKey = :memberKey")
    suspend fun delete(groupId: String, memberKey: String)

    @Query("SELECT * FROM group_bans WHERE groupId = :groupId ORDER BY bannedAt DESC")
    fun observeBans(groupId: String): Flow<List<GroupBanEntity>>

    @Query("SELECT * FROM group_bans WHERE groupId = :groupId")
    suspend fun bans(groupId: String): List<GroupBanEntity>

    @Upsert
    suspend fun upsertBans(bans: List<GroupBanEntity>)

    @Query("DELETE FROM group_bans WHERE groupId = :groupId")
    suspend fun deleteBans(groupId: String)

    @Query("DELETE FROM group_bans WHERE groupId = :groupId AND memberKey = :memberKey")
    suspend fun deleteBan(groupId: String, memberKey: String)

    /** Vertrauensdaten der Gruppe (groups.GroupTrust) – null, solange keine gespeichert sind. */
    /** Gruppen mit Vertrauensdaten (für die Rückfrage offener Aufnahmen, IncomingHandler.reaskAdmissions). */
    @Query("SELECT groupId FROM group_trust")
    suspend fun trustIds(): List<String>

    @Query("SELECT * FROM group_trust WHERE groupId = :groupId")
    suspend fun trust(groupId: String): GroupTrustEntity?

    @Upsert
    suspend fun upsertTrust(trust: GroupTrustEntity)

    @Query("DELETE FROM group_trust WHERE groupId = :groupId")
    suspend fun deleteTrust(groupId: String)
}

@Dao
interface IdentityDao {
    @Query("SELECT * FROM identities")
    suspend fun all(): List<IdentityEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(identity: IdentityEntity)

    @Query("DELETE FROM identities WHERE `key` = :key")
    suspend fun delete(key: String)
}

/**
 * Text einer Nachricht (Alias m) passt zur Suche: wie getippt ([pattern]) oder ohne Markierungszeichen der Formatierung
 * ([plain] gegen den Text ohne *, _, ~ und `). Die vier REPLACE kosten je Zeile mehr als der ganze Vergleich; [loose] (dieselben
 * Zeichen wie [plain], durch „%“ getrennt – ChatRepository.looseLikePattern) wählt vorher aus: Steht der Suchtext im Text ohne
 * Markierungen, kommen seine Zeichen im Text in dieser Reihenfolge vor. Das Ergebnis ist dasselbe wie ohne Vorauswahl.
 */
internal const val TEXT_MATCH =
    "(m.text LIKE :pattern ESCAPE '\\' OR (m.text LIKE :loose ESCAPE '\\' " +
        "AND REPLACE(REPLACE(REPLACE(REPLACE(m.text, '*', ''), '_', ''), '~', ''), '`', '') LIKE :plain ESCAPE '\\'))"

/** Nachrichten mit Absender und Zitat wie im Chat ([MessageRow]); dahinter folgt „WHERE …“ (Alias m). */
internal const val MESSAGE_ROWS =
    """
        SELECT m.*,
          COALESCE(sc.alias, NULLIF(sc.name, ''), NULLIF(gm.name, ''), xc.name) AS senderName,
          r.text AS replyText, r.kind AS replyKind, r.senderKey AS replySenderKey, r.outgoing AS replyOutgoing,
          r.deleted AS replyDeleted, r.mediaPath AS replyMediaPath,
          COALESCE(rc.alias, NULLIF(rc.name, ''), NULLIF(rgm.name, ''), rxc.name) AS replySenderName, r.viewOnce AS replyViewOnce,
          r.fileId AS replyFileId, r.videoNote AS replyVideoNote, r.sticker AS replySticker
        FROM messages m
        LEFT JOIN contacts sc ON sc.`key` = m.senderKey
        LEFT JOIN group_members gm ON gm.groupId = m.conversationId AND gm.memberKey = m.senderKey
        LEFT JOIN messages r ON r.id = m.replyToId
        LEFT JOIN contacts rc ON rc.`key` = r.senderKey
        LEFT JOIN group_members rgm ON rgm.groupId = m.conversationId AND rgm.memberKey = r.senderKey
        LEFT JOIN ext_contacts xc ON xc.id = m.senderKey
        LEFT JOIN ext_contacts rxc ON rxc.id = r.senderKey
    """

/**
 * Zusammenfassungen der Threads eines Chats ([ThreadSummaryRow]), neueste Aktivität zuerst – je Wurzel gruppiert über den Index
 * (conversationId, threadRootId, timestamp). Die Spalten der letzten Antwort stammen aus der Zeile mit MAX(timestamp): Steht in
 * einer Abfrage genau ein MAX, nimmt SQLite die übrigen Spalten aus dessen Zeile (darum zählen SUMs, kein zweites MAX). Dazu
 * Absender, Datei und die Wurzel, soweit sie in diesem Chat liegt.
 */
internal const val THREAD_SUMMARIES =
    """
        SELECT g.root, g.count, g.lastAt, g.lastId, g.lastSenderKey, g.lastOutgoing, g.lastKind, g.lastText, g.lastDeleted,
          g.lastSticker, g.lastViewOnce, g.lastVideoNote, g.lastRadio, f.name AS lastFileName, f.mime AS lastFileMime,
          COALESCE(sc.alias, NULLIF(sc.name, ''), NULLIF(gm.name, ''), xc.name) AS lastSenderName,
          g.unread, g.ownReplies,
          r.senderKey AS rootSenderKey, r.outgoing AS rootOutgoing, r.kind AS rootKind, r.text AS rootText, r.deleted AS rootDeleted,
          r.sticker AS rootSticker, r.viewOnce AS rootViewOnce, r.videoNote AS rootVideoNote, r.timestamp AS rootTimestamp,
          rf.name AS rootFileName, rf.mime AS rootFileMime,
          COALESCE(rc.alias, NULLIF(rc.name, ''), NULLIF(rgm.name, ''), rxc.name) AS rootSenderName
        FROM (
          SELECT t.threadRootId AS root, COUNT(*) AS count, MAX(t.timestamp) AS lastAt, t.id AS lastId, t.senderKey AS lastSenderKey,
            t.outgoing AS lastOutgoing, t.kind AS lastKind, t.text AS lastText, t.deleted AS lastDeleted, t.sticker AS lastSticker,
            t.viewOnce AS lastViewOnce, t.videoNote AS lastVideoNote, t.radio AS lastRadio, t.fileId AS lastFileId,
            SUM(t.outgoing = 0 AND t.read = 0) AS unread, SUM(t.outgoing) AS ownReplies
          FROM messages t
          WHERE t.conversationId = :conversationId AND t.threadRootId IS NOT NULL
          GROUP BY t.threadRootId
        ) g
        LEFT JOIN messages r ON r.id = g.root AND r.conversationId = :conversationId
        LEFT JOIN files f ON f.fileId = g.lastFileId
        LEFT JOIN files rf ON rf.fileId = r.fileId
        LEFT JOIN contacts sc ON sc.`key` = g.lastSenderKey
        LEFT JOIN group_members gm ON gm.groupId = :conversationId AND gm.memberKey = g.lastSenderKey
        LEFT JOIN ext_contacts xc ON xc.id = g.lastSenderKey
        LEFT JOIN contacts rc ON rc.`key` = r.senderKey
        LEFT JOIN group_members rgm ON rgm.groupId = :conversationId AND rgm.memberKey = r.senderKey
        LEFT JOIN ext_contacts rxc ON rxc.id = r.senderKey
        ORDER BY g.lastAt DESC
    """

/** Letzte eigene Nachricht je Chat seit :since ([MessageDao.recentOwnPerChat]); 0 = keine. */
internal const val RECENT_OWN = """
        SELECT c.id AS id, COALESCE((
          SELECT m.timestamp FROM messages m
          WHERE m.conversationId = c.id AND m.timestamp >= :since AND m.outgoing = 1 AND m.kind != 2
          ORDER BY m.timestamp DESC LIMIT 1
        ), 0) AS at
        FROM conversations c WHERE c.lastActivity >= :since
    """

@Dao
interface MessageDao {
    /**
     * Je Chat die Zeit der letzten eigenen Nachricht (auch eigener Anrufe) – „Zuletzt kontaktiert“ beim Teilen und
     * Weiterleiten (share.ChatTargets). Hinweise des Systems zählen nicht.
     */
    @Query("SELECT conversationId AS id, MAX(timestamp) AS at FROM messages WHERE outgoing = 1 AND kind != 2 GROUP BY conversationId")
    suspend fun lastOwnPerChat(): List<ChatTime>

    /**
     * Wie [lastOwnPerChat], aber nur für Chats mit einer eigenen Nachricht seit [since] und ohne Lauf durch alle Nachrichten: je
     * Chat über den Index (conversationId, timestamp) rückwärts bis zur ersten eigenen. Für die Teilen-Vorschläge
     * (share.ConversationShortcuts), die bei jeder Änderung der Chats neu rechnen. at = 0: seit [since] nichts geschrieben.
     */
    @Query(RECENT_OWN)
    suspend fun recentOwnPerChat(since: Long): List<ChatTime>

    /** Alle Nachrichten eines Chats, neueste zuerst – auch Thread-Antworten (Computer vor Stufe 36; sonst [observeMain]). */
    @Query(MESSAGE_ROWS + "WHERE m.conversationId = :conversationId ORDER BY m.timestamp DESC LIMIT :limit")
    fun observeConversation(conversationId: String, limit: Int): Flow<List<MessageRow>>

    /** Haupt-Timeline eines Chats ohne Thread-Antworten (data.Threads), neueste zuerst – über den Index der Threads. */
    @Query(MESSAGE_ROWS + "WHERE m.conversationId = :conversationId AND m.threadRootId IS NULL ORDER BY m.timestamp DESC LIMIT :limit")
    fun observeMain(conversationId: String, limit: Int): Flow<List<MessageRow>>

    /** Antworten im Thread [root] (ohne die Wurzel selbst), neueste zuerst. */
    @Query(MESSAGE_ROWS + "WHERE m.conversationId = :conversationId AND m.threadRootId = :root ORDER BY m.timestamp DESC LIMIT :limit")
    fun observeThread(conversationId: String, root: String, limit: Int): Flow<List<MessageRow>>

    /** Zusammenfassungen aller Threads eines Chats ([THREAD_SUMMARIES]). */
    @Query(THREAD_SUMMARIES)
    fun observeThreadSummaries(conversationId: String): Flow<List<ThreadSummaryRow>>

    @Query(THREAD_SUMMARIES)
    suspend fun threadSummaries(conversationId: String): List<ThreadSummaryRow>

    /**
     * Jüngste Nachricht im Thread [root] – das Rückfall-Zitat einer neuen Thread-Nachricht für Geräte ohne Threads (data.Threads).
     * Ohne Hinweise und nie vorbereitete eigene; mit [confirmedOnly] (Netz-Chats) nur eigene, die das Netz schon kennt.
     */
    @Query(
        "SELECT id FROM messages WHERE conversationId = :conversationId AND threadRootId = :root AND kind != 2 " +
            "AND (outgoing = 0 OR (sentAt > 0 AND (:confirmedOnly = 0 OR status IN (1, 2, 3)))) ORDER BY timestamp DESC LIMIT 1",
    )
    suspend fun latestInThread(conversationId: String, root: String, confirmedOnly: Boolean): String?

    /** Wie viele Nachrichten der Haupt-Timeline sind neuer als [id]? (Position, neueste zuerst) */
    @Query(
        "SELECT COUNT(*) FROM messages WHERE conversationId = :conversationId AND threadRootId IS NULL " +
            "AND timestamp > (SELECT timestamp FROM messages WHERE id = :id)",
    )
    suspend fun newerThanInMain(conversationId: String, id: String): Int

    /** Wie viele Antworten im Thread [root] sind neuer als [id]? */
    @Query(
        "SELECT COUNT(*) FROM messages WHERE conversationId = :conversationId AND threadRootId = :root " +
            "AND timestamp > (SELECT timestamp FROM messages WHERE id = :id)",
    )
    suspend fun newerThanInThread(conversationId: String, root: String, id: String): Int

    /** Ungelesene eingegangene der Haupt-Timeline – den Chat öffnen liest nur sie (data.Threads). */
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND outgoing = 0 AND read = 0 AND threadRootId IS NULL")
    suspend fun unreadInMain(conversationId: String): List<MessageEntity>

    /** Ungelesene eingegangene im Thread [root] samt der Wurzel (sie steht oben im Thread). */
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND outgoing = 0 AND read = 0 AND (threadRootId = :root OR id = :root)")
    suspend fun unreadInThread(conversationId: String, root: String): List<MessageEntity>

    /** Zahl der Ungelesenen der Haupt-Timeline (Trenner „N ungelesene“ beim Öffnen). */
    @Query("SELECT COUNT(*) FROM messages WHERE conversationId = :conversationId AND outgoing = 0 AND read = 0 AND threadRootId IS NULL")
    suspend fun unreadCountInMain(conversationId: String): Int

    /** Zahl der ungelesenen Antworten im Thread [root]. */
    @Query("SELECT COUNT(*) FROM messages WHERE conversationId = :conversationId AND outgoing = 0 AND read = 0 AND threadRootId = :root")
    suspend fun unreadCountInThread(conversationId: String, root: String): Int

    /** Älteste ungelesene der Haupt-Timeline ohne Hinweise (Trenner). */
    @Query(
        "SELECT id FROM messages WHERE conversationId = :conversationId AND outgoing = 0 AND read = 0 AND kind != 2 AND threadRootId IS NULL " +
            "ORDER BY timestamp LIMIT 1",
    )
    suspend fun oldestUnreadInMainId(conversationId: String): String?

    /** Älteste ungelesene Antwort im Thread [root] (Trenner in der Thread-Ansicht). */
    @Query(
        "SELECT id FROM messages WHERE conversationId = :conversationId AND outgoing = 0 AND read = 0 AND kind != 2 AND threadRootId = :root " +
            "ORDER BY timestamp LIMIT 1",
    )
    suspend fun oldestUnreadInThreadId(conversationId: String, root: String): String?

    @Query("UPDATE messages SET read = 1 WHERE conversationId = :conversationId AND outgoing = 0 AND read = 0 AND threadRootId IS NULL")
    suspend fun markReadInMain(conversationId: String)

    @Query("UPDATE messages SET read = 1 WHERE conversationId = :conversationId AND outgoing = 0 AND read = 0 AND (threadRootId = :root OR id = :root)")
    suspend fun markReadInThread(conversationId: String, root: String)

    /** Textsuche in der Haupt-Timeline eines Chats (wie [search]). */
    @Query(
        "SELECT m.id FROM messages m WHERE m.conversationId = :conversationId AND m.threadRootId IS NULL AND m.deleted = 0 AND (" +
            TEXT_MATCH + " OR m.linkTitle LIKE :pattern ESCAPE '\\') ORDER BY m.timestamp DESC LIMIT 500",
    )
    suspend fun searchInMain(conversationId: String, pattern: String, plain: String, loose: String): List<String>

    /** Textsuche im Thread [root] samt Wurzel (wie [search]). */
    @Query(
        "SELECT m.id FROM messages m WHERE m.conversationId = :conversationId AND (m.threadRootId = :root OR m.id = :root) AND m.deleted = 0 " +
            "AND (" + TEXT_MATCH + " OR m.linkTitle LIKE :pattern ESCAPE '\\') ORDER BY m.timestamp DESC LIMIT 500",
    )
    suspend fun searchInThread(conversationId: String, root: String, pattern: String, plain: String, loose: String): List<String>

    /** Eine Nachricht mit denselben Angaben wie im Chat (Absender, Zitat) – für die Nachrichteninfo und die Wurzel eines Threads. */
    @Query(MESSAGE_ROWS + "WHERE m.id = :id")
    fun observeRow(id: String): Flow<MessageRow?>

    @Query(MESSAGE_ROWS + "WHERE m.id = :id")
    suspend fun row(id: String): MessageRow?

    @Query("SELECT * FROM messages WHERE id = :id")
    suspend fun get(id: String): MessageEntity?

    @Query("SELECT * FROM messages WHERE id IN (:ids)")
    suspend fun getMany(ids: List<String>): List<MessageEntity>

    /** Original und Kopien einer Rundnachricht (alle tragen die ID des Originals als broadcastId). */
    @Query("SELECT * FROM messages WHERE broadcastId = :masterId")
    suspend fun broadcastFamily(masterId: String): List<MessageEntity>

    /** Rundnachrichten, zu denen Nachrichten dieses Chats gehören (Originale oder Kopien). */
    @Query("SELECT DISTINCT broadcastId FROM messages WHERE conversationId = :conversationId AND broadcastId IS NOT NULL")
    suspend fun broadcastIds(conversationId: String): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(message: MessageEntity): Long

    /** Anrufeintrag nachträglich ändern, etwa „verpasst“ → „Gruppenanruf“ nach spätem Beitreten. */
    @Query("UPDATE messages SET text = :text, mediaDuration = :duration WHERE id = :id")
    suspend fun updateCall(id: String, text: String, duration: Int)

    /** Anrufeintrag gilt als gelesen (der Anruf ist nicht mehr verpasst); liefert, ob er vorher ungelesen war. */
    @Query("UPDATE messages SET read = 1 WHERE id = :id AND read = 0")
    suspend fun setCallRead(id: String): Int

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND outgoing = 0 AND read = 0")
    suspend fun unread(conversationId: String): List<MessageEntity>

    /** Zahl der ungelesenen eingegangenen Nachrichten eines Chats (über den Index, ohne die Zeilen zu laden). */
    @Query("SELECT COUNT(*) FROM messages WHERE conversationId = :conversationId AND outgoing = 0 AND read = 0")
    suspend fun unreadCount(conversationId: String): Int

    /** Gibt es im Chat noch Ungelesenes? */
    @Query("SELECT EXISTS (SELECT 1 FROM messages WHERE conversationId = :conversationId AND outgoing = 0 AND read = 0)")
    suspend fun hasUnread(conversationId: String): Boolean

    /** Älteste ungelesene eingegangene Nachricht ohne Hinweise – über ihr steht der Trenner „N ungelesene“. */
    @Query("SELECT id FROM messages WHERE conversationId = :conversationId AND outgoing = 0 AND read = 0 AND kind != 2 ORDER BY timestamp LIMIT 1")
    suspend fun oldestUnreadId(conversationId: String): String?

    /** Neueste ungelesene für die Benachrichtigung – gelöschte zeigt sie nicht. */
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND outgoing = 0 AND read = 0 AND deleted = 0 AND kind != 2 ORDER BY timestamp DESC LIMIT :limit")
    suspend fun unreadForNotification(conversationId: String, limit: Int): List<MessageEntity>

    /** Letzte Nachrichten beider Seiten (Demo-Daten). */
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND kind NOT IN (2, 4) AND deleted = 0 ORDER BY timestamp DESC LIMIT :limit")
    suspend fun latestForNotification(conversationId: String, limit: Int): List<MessageEntity>

    /**
     * Neue Textnachrichten, Bilder mit Bildunterschrift und Sprachnachrichten (auch eigene) dieser Chats ab [since], neueste zuerst –
     * darauf achtet der KI-Assistent (integrations.Assistant).
     */
    @Query(
        "SELECT * FROM messages WHERE conversationId IN (:conversationIds) AND (kind IN (0, 1) AND text IS NOT NULL OR kind = 3) AND deleted = 0 " +
            "AND timestamp >= :since ORDER BY timestamp DESC LIMIT :limit",
    )
    fun observeNewWords(conversationIds: List<String>, since: Long, limit: Int): Flow<List<MessageEntity>>

    /** Texte, Bilder und Sprachnachrichten eines Chats bzw. Threads [root] (null = Haupt-Timeline) bis [until], neueste zuerst – Verlauf für den KI-Assistenten. */
    @Query(
        "SELECT * FROM messages WHERE conversationId = :conversationId AND kind IN (0, 1, 3) AND deleted = 0 AND viewOnce = 0 AND timestamp <= :until " +
            "AND (threadRootId IS :root OR id = :root) ORDER BY timestamp DESC LIMIT :limit",
    )
    suspend fun contentUpTo(conversationId: String, until: Long, root: String?, limit: Int): List<MessageEntity>

    /**
     * Alles nach der Nachricht [afterId] (von [at]) im selben Chat bzw. Thread [root]. Bei gleicher Zeit zählt, was danach abgelegt wurde:
     * WhatsApp kennt nur ganze Sekunden, sonst hielten sich zwei Nachrichten gegenseitig für überholt.
     */
    @Query(
        "SELECT * FROM messages WHERE conversationId = :conversationId AND deleted = 0 " +
            "AND (timestamp > :at OR (timestamp = :at AND rowid > (SELECT o.rowid FROM messages o WHERE o.id = :afterId))) " +
            "AND threadRootId IS :root ORDER BY timestamp, rowid LIMIT 200",
    )
    suspend fun since(conversationId: String, at: Long, root: String?, afterId: String): List<MessageEntity>

    /** Eigene Nachrichten eines Chats ab [since] (lokale Zeit), älteste zuerst – zum Nachreichen an neue Gruppenmitglieder. */
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND outgoing = 1 AND deleted = 0 AND kind NOT IN (2, 4) AND timestamp >= :since ORDER BY timestamp LIMIT :limit")
    suspend fun outgoingSince(conversationId: String, since: Long, limit: Int): List<MessageEntity>

    @Query("UPDATE messages SET read = 1 WHERE conversationId = :conversationId AND outgoing = 0 AND read = 0")
    suspend fun markRead(conversationId: String)

    /** Mehrgeräte Phase 4: Nachrichten eines Chats bis einschließlich [cutoff] (lokale Zeit) – Leeren auf einem anderen eigenen Gerät. */
    @Query("SELECT id FROM messages WHERE conversationId = :conversationId AND timestamp <= :cutoff")
    suspend fun idsUpTo(conversationId: String, cutoff: Long): List<String>

    /** Neueste Nachricht eines Chats, die auch die anderen eigenen Geräte haben (keine Hinweise, die jedes Gerät selbst schreibt). */
    @Query("SELECT id FROM messages WHERE conversationId = :conversationId AND kind != 2 ORDER BY timestamp DESC LIMIT 1")
    suspend fun latestSharedId(conversationId: String): String?

    /** Mehrgeräte: diese eingegangenen Nachrichten wurden auf einem anderen eigenen Gerät gelesen. Liefert die Anzahl. */
    @Query("UPDATE messages SET read = 1 WHERE conversationId = :conversationId AND id IN (:ids) AND outgoing = 0 AND read = 0")
    suspend fun markReadIds(conversationId: String, ids: List<String>): Int

    @Query("UPDATE messages SET status = :status WHERE id = :id")
    suspend fun setStatus(id: String, status: Int)

    /** Eigene Nachrichten, deren Versand die App nicht zu Ende brachte ([InterruptedSql]). */
    @Query(InterruptedSql.IDS)
    suspend fun interruptedSends(since: Long, before: Long): List<String>

    /** Mehrgeräte Phase 7: Kopie einer Rundnachricht ihrem Original [broadcastId] zuordnen (von einem anderen eigenen Gerät). */
    @Query("UPDATE messages SET broadcastId = :broadcastId WHERE id = :id")
    suspend fun setBroadcastId(id: String, broadcastId: String)

    @Query("UPDATE messages SET played = 1 WHERE id = :id")
    suspend fun markPlayed(id: String)

    /** Aus der Tondatei nachgerechnete Wellenform einer Sprachnachricht (siehe VoiceWaveforms). */
    @Query("UPDATE messages SET waveform = :waveform WHERE id = :id AND deleted = 0")
    suspend fun setWaveform(id: String, waveform: ByteArray)

    /**
     * „Gelöscht“ zeigen und alles leeren, was vom Inhalt übrig bliebe: Text, Foto bzw. Sprachnachricht, Datei, Linkvorschau,
     * Standort und Erwähnungen (die Dateien löscht der Aufrufer). Höchstens 500 IDs je Aufruf.
     */
    @Query(
        """
        UPDATE messages SET deleted = 1, text = NULL, mediaPath = NULL, waveform = NULL, fileId = NULL, starredAt = 0,
          linkUrl = NULL, linkTitle = NULL, linkDescription = NULL, linkImagePath = NULL, latitude = NULL, longitude = NULL,
          mentions = NULL, mentionsMe = 0, emojis = NULL
        WHERE id IN (:ids)
        """,
    )
    suspend fun markDeleted(ids: List<String>)

    @Query("UPDATE messages SET starredAt = :at WHERE id IN (:ids)")
    suspend fun setStarred(ids: List<String>, at: Long)

    /** Markierte Nachrichten aller Chats ([conversationId] null, ohne gesperrte) oder eines Chats, neueste zuerst. */
    @Query(
        """
        SELECT m.*,
          COALESCE(sc.alias, NULLIF(sc.name, ''), NULLIF(gm.name, ''), xc.name) AS senderName,
          COALESCE(sc.avatarPath, xc.avatarPath) AS senderAvatar,
          c.type AS chatType, c.title AS chatTitle, c.avatarPath AS chatAvatar, p.name AS peerName, p.alias AS peerAlias,
          f.name AS fileName, f.mime AS fileMime,
          (SELECT COUNT(*) FROM group_members bm WHERE bm.groupId = m.conversationId) AS chatMembers
        FROM messages m
        INNER JOIN conversations c ON c.id = m.conversationId
        LEFT JOIN contacts sc ON sc.`key` = m.senderKey
        LEFT JOIN group_members gm ON gm.groupId = m.conversationId AND gm.memberKey = m.senderKey
        LEFT JOIN ext_contacts xc ON xc.id = m.senderKey
        LEFT JOIN contacts p ON p.`key` = c.peerKey
        LEFT JOIN files f ON f.fileId = m.fileId
        WHERE m.starredAt > 0 AND m.deleted = 0 AND (:conversationId IS NULL OR m.conversationId = :conversationId)
          AND (:conversationId IS NOT NULL OR c.locked = 0)
        ORDER BY m.timestamp DESC
        """,
    )
    fun observeStarred(conversationId: String?): Flow<List<StarredRow>>

    @Query("SELECT COUNT(*) FROM messages WHERE conversationId = :conversationId AND starredAt > 0 AND deleted = 0")
    fun observeStarredCount(conversationId: String): Flow<Int>

    /** Neuer Text samt Erwähnungen und eigenen Emoji eines Netzes (data.CustomEmojis) – die bisherigen gelten nicht mehr. */
    @Query(
        "UPDATE messages SET text = :text, editedAt = :editedAt, mentions = :mentions, mentionsMe = :mentionsMe, emojis = :emojis " +
            "WHERE id = :id AND deleted = 0",
    )
    suspend fun editText(id: String, text: String, editedAt: Long, mentions: String? = null, mentionsMe: Boolean = false, emojis: String? = null)

    @Query("UPDATE messages SET linkUrl = NULL, linkTitle = NULL, linkDescription = NULL, linkImagePath = NULL WHERE id = :id")
    suspend fun clearLink(id: String)

    /**
     * Neues Medium einer Nachricht aus einem Netz-Chat (Payload.Edit mit Medium, Bridge-Link 1.22 editmedia.v1): Art, Foto bzw.
     * Vorschau, Maße, Dauer, Datei-Angebot und GIF – nur, solange sie nicht gelöscht ist. Liefert die Anzahl geänderter Zeilen.
     */
    @Query(
        "UPDATE messages SET kind = :kind, mediaPath = :mediaPath, mediaWidth = :width, mediaHeight = :height, mediaDuration = :duration, " +
            "fileId = :fileId, gif = :gif WHERE id = :id AND deleted = 0",
    )
    suspend fun replaceMedia(id: String, kind: Int, mediaPath: String?, width: Int, height: Int, duration: Int, fileId: String?, gif: Boolean): Int

    @Query("UPDATE messages SET linkUrl = :url, linkTitle = :title, linkDescription = :description, linkImagePath = :imagePath WHERE id = :id")
    suspend fun setLink(id: String, url: String, title: String?, description: String?, imagePath: String?)

    @Query("DELETE FROM messages WHERE id IN (:ids)")
    suspend fun delete(ids: List<String>)

    /** Fotos, Sprachnachrichten, Vorschau- und Linkbilder eines Chats (zum Löschen beim Leeren). */
    @Query(
        """
        SELECT mediaPath FROM messages WHERE conversationId = :conversationId AND mediaPath IS NOT NULL
        UNION SELECT linkImagePath FROM messages WHERE conversationId = :conversationId AND linkImagePath IS NOT NULL
        """,
    )
    suspend fun mediaPaths(conversationId: String): List<String>

    /** Dateien, an denen Nachrichten dieser Rundnachrichten noch hängen (Original und Kopien teilen sie). */
    @Query(
        """
        SELECT mediaPath FROM messages WHERE broadcastId IN (:masterIds) AND mediaPath IS NOT NULL
        UNION SELECT linkImagePath FROM messages WHERE broadcastId IN (:masterIds) AND linkImagePath IS NOT NULL
        """,
    )
    suspend fun broadcastMedia(masterIds: List<String>): List<String>

    @Query("SELECT fileId FROM messages WHERE conversationId = :conversationId AND fileId IS NOT NULL")
    suspend fun fileIds(conversationId: String): List<String>

    /**
     * Lange Sprachnachrichten (als Datei gekommen), deren Tondatei noch fehlt – alle (beim Start). „fileId >= ''“ heißt dasselbe
     * wie IS NOT NULL (IDs sind nie leer), läuft aber über den Index auf fileId statt durch alle Nachrichten.
     */
    @Query("SELECT * FROM messages WHERE kind = 3 AND fileId >= '' AND mediaPath IS NULL AND deleted = 0")
    suspend fun voicesAwaitingAudio(): List<MessageEntity>

    /** Wie [voicesAwaitingAudio], nur die zu [fileId] – über den Index auf fileId (bei jeder fertigen Übertragung). */
    @Query("SELECT * FROM messages WHERE kind = 3 AND fileId = :fileId AND mediaPath IS NULL AND deleted = 0")
    suspend fun voicesAwaitingAudioFor(fileId: String): List<MessageEntity>

    /** Tondatei einer langen Sprachnachricht eintragen – nur, solange es sie noch gibt. */
    @Query("UPDATE messages SET mediaPath = :path WHERE id = :id AND mediaPath IS NULL AND deleted = 0")
    suspend fun setVoicePath(id: String, path: String): Int

    /**
     * Mehrgeräte (Phase 5a): Fotos, die vom Koppeln nur als Vorschau da sind ([previewSuffix]), und Sprachnachrichten ohne
     * Tondatei – zum Nachladen in voller Größe von einem eigenen Gerät. Neueste zuerst. „+fileId“: nicht über den Index auf
     * fileId (fast alle Nachrichten haben keine Datei – über ihn wäre es langsamer als der Lauf durch die Tabelle).
     */
    @Query(
        """
        SELECT id FROM messages WHERE deleted = 0 AND viewOnce = 0 AND +fileId IS NULL
        AND ((kind = 1 AND substr(mediaPath, -length(:previewSuffix)) = :previewSuffix) OR (kind = 3 AND mediaPath IS NULL))
        ORDER BY timestamp DESC
        """,
    )
    suspend fun missingFullMedia(previewSuffix: String): List<String>

    /**
     * Mehrgeräte Phase 5b, Lückenfüller: Nachrichten, gesendet (laut Absender) zwischen [from] und [to] – ohne Hinweise und
     * Anrufe (schreibt jedes Gerät selbst), ohne anonyme Gruppen und Broadcast-Listen (bleiben je Gerät), ohne Abgelaufenes.
     * „+m.expiresAt“: nicht über den Index auf expiresAt (fast alle 0 – über ihn wäre es langsamer).
     */
    @Query(
        """
        SELECT m.id, m.conversationId, m.sentAt, m.outgoing, m.kind, m.deleted, m.editedAt, m.read, m.played, m.viewOnce, m.viewedAt, m.status
        FROM messages m INNER JOIN conversations c ON c.id = m.conversationId
        WHERE m.sentAt BETWEEN :from AND :to AND m.kind NOT IN (2, 4) AND c.selfKey IS NULL AND c.type IN (0, 1)
          AND (+m.expiresAt = 0 OR +m.expiresAt > :now)
        """,
    )
    suspend fun gapRows(from: Long, to: Long, now: Long): List<GapRow>

    /** Mehrgeräte (Phase 5a): Fotos und Sprachnachrichten zu [ids], wie sie hier liegen – für ein eigenes Gerät, das nachlädt. */
    @Query(
        """
        SELECT id, kind, mediaPath FROM messages WHERE id IN (:ids) AND deleted = 0 AND viewOnce = 0 AND kind IN (1, 3)
        AND mediaPath IS NOT NULL AND conversationId NOT IN (SELECT id FROM conversations WHERE selfKey IS NOT NULL)
        """,
    )
    suspend fun fullMedia(ids: List<String>): List<MessageMedia>

    /** Mehrgeräte (Phase 5a): Foto in voller Größe statt der Vorschau vom Koppeln – nur, solange noch die Vorschau dasteht. */
    @Query("UPDATE messages SET mediaPath = :path WHERE id = :id AND kind = 1 AND deleted = 0 AND substr(mediaPath, -length(:previewSuffix)) = :previewSuffix")
    suspend fun replacePreview(id: String, path: String, previewSuffix: String): Int

    /** Sprachnachricht, die nachträglich als Datei verschickt wird (zu lang für einen Umschlag). */
    @Query("UPDATE messages SET fileId = :fileId WHERE id = :id")
    suspend fun setFileId(id: String, fileId: String)

    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    suspend fun deleteConversation(conversationId: String)

    @Query("SELECT id FROM messages WHERE conversationId = :conversationId ORDER BY timestamp DESC LIMIT 1")
    suspend fun latestId(conversationId: String): String?

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND kind = 1 AND deleted = 0 AND viewOnce = 0 AND sticker IS NULL AND mediaPath IS NOT NULL ORDER BY timestamp DESC")
    fun observeMedia(conversationId: String): Flow<List<MessageEntity>>

    /** Fotos, Videos und Dokumente eines Chats (für „Medien, Links und Doks"); nie „Einmal ansehen“. */
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND deleted = 0 AND viewOnce = 0 AND sticker IS NULL AND (kind = 1 OR kind = 5 OR linkUrl IS NOT NULL) ORDER BY timestamp DESC")
    fun observeMediaLinksDocs(conversationId: String): Flow<List<MessageEntity>>

    /**
     * „Medien, Links und Doks“ eines Chats seitenweise, für den Computer (Funktionsstufe 16, desktop.DesktopGallery): dieselbe
     * Auswahl wie [observeMediaLinksDocs], je Reiter [tab] ([GalleryTab]) aufgeteilt wie in der App (ui.chat.MediaGalleryScreen):
     * Medien = Fotos und Dateien mit Bild- bzw. Video-Typ, Doks = die übrigen Dateien, Links = mit Linkvorschau. Neueste zuerst
     * nach (timestamp, id); die Seite beginnt hinter [beforeTime]/[beforeId] – die erste mit Long.MAX_VALUE und "". Mit
     * Absender und Zitat wie im Chat ([observeConversation]); läuft über den Index (conversationId, timestamp).
     */
    @Query(
        """
        SELECT m.*,
          COALESCE(sc.alias, NULLIF(sc.name, ''), NULLIF(gm.name, ''), xc.name) AS senderName,
          r.text AS replyText, r.kind AS replyKind, r.senderKey AS replySenderKey, r.outgoing AS replyOutgoing,
          r.deleted AS replyDeleted, r.mediaPath AS replyMediaPath,
          COALESCE(rc.alias, NULLIF(rc.name, ''), NULLIF(rgm.name, ''), rxc.name) AS replySenderName, r.viewOnce AS replyViewOnce,
          r.fileId AS replyFileId, r.videoNote AS replyVideoNote, r.sticker AS replySticker
        FROM messages m
        LEFT JOIN files f ON f.fileId = m.fileId
        LEFT JOIN contacts sc ON sc.`key` = m.senderKey
        LEFT JOIN group_members gm ON gm.groupId = m.conversationId AND gm.memberKey = m.senderKey
        LEFT JOIN messages r ON r.id = m.replyToId
        LEFT JOIN contacts rc ON rc.`key` = r.senderKey
        LEFT JOIN group_members rgm ON rgm.groupId = m.conversationId AND rgm.memberKey = r.senderKey
        LEFT JOIN ext_contacts xc ON xc.id = m.senderKey
        LEFT JOIN ext_contacts rxc ON rxc.id = r.senderKey
        WHERE m.conversationId = :conversationId AND m.deleted = 0 AND m.viewOnce = 0 AND m.sticker IS NULL
          AND CASE :tab
            WHEN 0 THEN m.kind = 1 OR (m.kind = 5 AND (f.mime GLOB 'image/*' OR f.mime GLOB 'video/*'))
            WHEN 1 THEN m.kind = 5 AND NOT COALESCE(f.mime GLOB 'image/*' OR f.mime GLOB 'video/*', 0)
            ELSE m.linkUrl IS NOT NULL
          END
          AND m.timestamp <= :beforeTime AND (m.timestamp < :beforeTime OR m.id < :beforeId)
        ORDER BY m.timestamp DESC, m.id DESC
        LIMIT :limit
        """,
    )
    suspend fun galleryPage(conversationId: String, tab: Int, beforeTime: Long, beforeId: String, limit: Int): List<MessageRow>

    /** Wie viele Einträge die Reiter von [galleryPage] haben, dazu alle zusammen (die Zahl neben „Medien, Links und Doks“). */
    @Query(
        """
        SELECT
          COALESCE(SUM(m.kind = 1 OR (m.kind = 5 AND (f.mime GLOB 'image/*' OR f.mime GLOB 'video/*'))), 0) AS media,
          COALESCE(SUM(m.kind = 5 AND NOT COALESCE(f.mime GLOB 'image/*' OR f.mime GLOB 'video/*', 0)), 0) AS docs,
          COALESCE(SUM(m.linkUrl IS NOT NULL), 0) AS links,
          COUNT(*) AS total
        FROM messages m
        LEFT JOIN files f ON f.fileId = m.fileId
        WHERE m.conversationId = :conversationId AND m.deleted = 0 AND m.viewOnce = 0 AND m.sticker IS NULL
          AND (m.kind = 1 OR m.kind = 5 OR m.linkUrl IS NOT NULL)
        """,
    )
    suspend fun galleryCounts(conversationId: String): GalleryCounts

    /** Zahl neben „Medien, Links und Doks“ (wie [GalleryCounts.total]) – ohne die Nachrichten zu laden. */
    @Query("SELECT COUNT(*) FROM messages WHERE conversationId = :conversationId AND deleted = 0 AND viewOnce = 0 AND sticker IS NULL AND (kind = 1 OR kind = 5 OR linkUrl IS NOT NULL)")
    fun observeGalleryTotal(conversationId: String): Flow<Int>

    /**
     * Vorschauleiste von „Medien, Links und Doks“ (Kontaktinfo): die neuesten [limit] Fotos und Dateien mit Vorschaubild aus
     * derselben Auswahl wie [observeMediaLinksDocs] – statt alle zu laden.
     */
    @Query(
        "SELECT * FROM messages WHERE conversationId = :conversationId AND deleted = 0 AND viewOnce = 0 AND sticker IS NULL " +
            "AND (kind = 1 OR (kind = 5 AND mediaPath IS NOT NULL)) ORDER BY timestamp DESC LIMIT :limit",
    )
    fun observeMediaStrip(conversationId: String, limit: Int): Flow<List<MessageEntity>>

    /**
     * Dateien unter filesDir, auf die Nachrichten, Status und Beiträge im Feed zeigen (Fotos, Sprachnachrichten, Vorschau- und
     * Linkbilder, Karten) – für den Aufräumer verwaister Dateien (data.StorageJanitor). Weitere Fotos: [referencedMediaLists].
     */
    @Query(MediaReferencesSql.PATHS)
    suspend fun referencedMediaPaths(): List<String>

    /** Weitere Fotos der Beiträge im Feed (data.Feeds.encodeMedia, mehrere Pfade je Zeile) – ebenfalls für den Aufräumer. */
    @Query(MediaReferencesSql.LISTS)
    suspend fun referencedMediaLists(): List<String>

    /**
     * Eigene Emoji der Netze, auf die Nachrichten und Reaktionen zeigen (messages.emojis als JSON, reactions.emojiImage) – für den
     * Aufräumer (data.StorageJanitor, Ordner emoji); die Dateinamen liest data.CustomEmojis aus dem JSON.
     */
    @Query("SELECT emojis FROM messages WHERE emojis IS NOT NULL UNION SELECT emojiImage FROM reactions WHERE emojiImage IS NOT NULL")
    suspend fun referencedCustomEmojis(): List<String>

    /** „Einmal ansehen“ geöffnet (eingehend: von mir, ausgehend: von allen); nur beim ersten Mal. */
    @Query("UPDATE messages SET viewedAt = :at WHERE id = :id AND viewOnce = 1 AND viewedAt = 0")
    suspend fun markViewed(id: String, at: Long): Int

    /** Medium einer „Einmal ansehen“-Nachricht vergessen (die Dateien löscht der Aufrufer). */
    @Query("UPDATE messages SET mediaPath = NULL, waveform = NULL, fileId = NULL WHERE id = :id AND viewOnce = 1")
    suspend fun clearViewOnceMedia(id: String)

    /** Eingehende „Einmal ansehen“, die geöffnet wurden, deren Medium aber noch da ist (App beim Ansehen beendet). */
    @Query("SELECT * FROM messages WHERE viewOnce = 1 AND outgoing = 0 AND viewedAt > 0 AND (mediaPath IS NOT NULL OR fileId IS NOT NULL)")
    suspend fun openedViewOnceWithMedia(): List<MessageEntity>

    /** Eigene „Einmal ansehen“ vor [before], deren Medium noch da ist (zum Zustellen nicht mehr nötig). */
    @Query("SELECT * FROM messages WHERE viewOnce = 1 AND outgoing = 1 AND timestamp < :before AND (mediaPath IS NOT NULL OR fileId IS NOT NULL)")
    suspend fun staleOwnViewOnce(before: Long): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE id = :id")
    fun observe(id: String): Flow<MessageEntity?>

    /**
     * Alle Fotos und Videos eines Chats in zeitlicher Reihenfolge – zum Durchwischen in der Lightbox. Auch Fotos in
     * Originalqualität (Datei mit Bild-MIME): Fehlten sie, ging die Lightbox beim Antippen auf Seite 0 auf und zeigte
     * ein ganz anderes Medium. Regeln siehe ui.chat.LightboxRules.shows.
     */
    @Query(
        """
        SELECT m.*, f.mime AS fileMime FROM messages m LEFT JOIN files f ON f.fileId = m.fileId
        WHERE m.conversationId = :conversationId AND m.deleted = 0 AND m.viewOnce = 0 AND m.sticker IS NULL
          AND ((m.kind = 1 AND m.mediaPath IS NOT NULL) OR (m.kind = 5 AND (f.mime LIKE 'video/%' OR f.mime LIKE 'image/%')))
        ORDER BY m.timestamp ASC
        """,
    )
    fun observeViewerMedia(conversationId: String): Flow<List<ViewerMediaRow>>

    /** Ein schon vorhandener Teil eines Albums – für die Reihenfolge der übrigen beim Empfänger. */
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND albumId = :albumId AND senderKey = :senderKey LIMIT 1")
    suspend fun albumMember(conversationId: String, albumId: String, senderKey: String): MessageEntity?

    @Query("UPDATE messages SET latitude = :lat, longitude = :lon, accuracy = :accuracy, locationUpdatedAt = :at, liveUntil = :liveUntil WHERE id = :id")
    suspend fun updateLocation(id: String, lat: Double, lon: Double, accuracy: Float, at: Long, liveUntil: Long)

    /** Eigene Live-Standorte, die noch laufen. */
    /** Eigene laufende Live-Standorte, die dieses Gerät teilt (nicht die eines anderen eigenen Geräts, siehe liveDevice). */
    @Query("SELECT * FROM messages WHERE outgoing = 1 AND kind = 6 AND deleted = 0 AND liveUntil > :now AND liveDevice IS NULL ORDER BY timestamp DESC")
    suspend fun ownLive(now: Long): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE outgoing = 1 AND kind = 6 AND deleted = 0 AND liveUntil > 0 ORDER BY timestamp DESC")
    fun observeOwnLive(): Flow<List<MessageEntity>>

    /**
     * Live-Standorte aus allen Chats, die nach [since] noch liefen: eigene und solche, die andere
     * mit mir geteilt haben. Ohne gelöschte, ohne blockierte Absender, ohne Gruppen, die man
     * verlassen hat, und ohne gesperrte Chats (data.ChatLocks). Neueste Position zuerst.
     */
    @Query(
        """
        SELECT m.*, COALESCE(sc.alias, NULLIF(sc.name, ''), gm.name) AS senderName, sc.avatarPath AS senderAvatar
        FROM messages m
        JOIN conversations c ON c.id = m.conversationId
        LEFT JOIN contacts sc ON sc.`key` = m.senderKey
        LEFT JOIN group_members gm ON gm.groupId = m.conversationId AND gm.memberKey = m.senderKey
        WHERE m.kind = 6 AND m.deleted = 0 AND m.liveUntil > :since
          AND m.latitude IS NOT NULL AND m.longitude IS NOT NULL
          AND (m.outgoing = 1 OR COALESCE(sc.blocked, 0) = 0)
          AND (c.type = 0 OR c.active = 1) AND c.locked = 0
        ORDER BY m.locationUpdatedAt DESC
        """,
    )
    fun observeLiveMap(since: Long): Flow<List<MapLocationRow>>

    /** Eine Standort-Nachricht mit Namen und Profilbild des Absenders. */
    @Query(
        """
        SELECT m.*, COALESCE(sc.alias, NULLIF(sc.name, ''), gm.name) AS senderName, sc.avatarPath AS senderAvatar
        FROM messages m
        LEFT JOIN contacts sc ON sc.`key` = m.senderKey
        LEFT JOIN group_members gm ON gm.groupId = m.conversationId AND gm.memberKey = m.senderKey
        WHERE m.id = :id AND m.kind = 6 AND m.deleted = 0
        """,
    )
    fun observeMapLocation(id: String): Flow<MapLocationRow?>

    // Bitte um den Live-Standort (kind = 8, siehe data.LocationRequests).

    /** Eigene offene Anfrage in diesem Chat – höchstens eine. */
    @Query(
        "SELECT * FROM messages WHERE conversationId = :conversationId AND kind = 8 AND outgoing = 1 AND deleted = 0 " +
            "AND requestState = 0 AND requestUntil > :now ORDER BY timestamp DESC LIMIT 1",
    )
    suspend fun openOutgoingRequest(conversationId: String, now: Long): MessageEntity?

    /** Eigene laufende Live-Standorte in diesem Chat (teile ich schon?). */
    @Query("SELECT COUNT(*) FROM messages WHERE conversationId = :conversationId AND outgoing = 1 AND kind = 6 AND deleted = 0 AND liveUntil > :now")
    suspend fun ownLiveIn(conversationId: String, now: Long): Int

    /** Laufende Live-Standorte von [senderKey] in diesem Chat (teilt er schon mit mir?). */
    @Query("SELECT COUNT(*) FROM messages WHERE conversationId = :conversationId AND senderKey = :senderKey AND outgoing = 0 AND kind = 6 AND deleted = 0 AND liveUntil > :now")
    suspend fun liveFrom(conversationId: String, senderKey: String, now: Long): Int

    /** Anfrage beantworten – nur, solange sie offen ist; liefert 1, wenn es geklappt hat. */
    @Query("UPDATE messages SET requestState = :state WHERE id = :id AND kind = 8 AND requestState = 0")
    suspend fun answerRequest(id: String, state: Int): Int

    /** Eine neuere Anfrage desselben Kontakts löst die offenen ab ([RequestState.REPLACED]). */
    @Query("UPDATE messages SET requestState = 3 WHERE conversationId = :conversationId AND kind = 8 AND outgoing = 0 AND requestState = 0 AND id != :exceptId")
    suspend fun replaceIncomingRequests(conversationId: String, exceptId: String)

    /**
     * Ein Live-Standort des Gegenübers ist da: eigene offene Anfragen in diesem Chat gelten als geteilt – die mit
     * [requestId] (er antwortet ausdrücklich darauf) auch, wenn sie hier schon abgelaufen ist.
     */
    @Query(
        "UPDATE messages SET requestState = 1 WHERE conversationId = :conversationId AND kind = 8 AND outgoing = 1 AND deleted = 0 " +
            "AND requestState = 0 AND (requestUntil > :now OR id = :requestId)",
    )
    suspend fun markOutgoingRequestsShared(conversationId: String, now: Long, requestId: String?): Int

    @Query("SELECT id FROM messages WHERE expiresAt > 0 AND expiresAt <= :now")
    suspend fun expiredIds(now: Long): List<String>

    /**
     * Textsuche in einem Chat, neueste zuerst. [pattern] ist ein LIKE-Muster mit Backslash als Escape, [plain] dasselbe ohne
     * Markierungszeichen der Formatierung – verglichen mit dem Text ohne sie (*fett* _kursiv_ ~durch~ `code`), [loose] die
     * Vorauswahl dafür (siehe [TEXT_MATCH]).
     */
    @Query(
        "SELECT m.id FROM messages m WHERE m.conversationId = :conversationId AND m.deleted = 0 AND (" + TEXT_MATCH + " " +
            "OR m.linkTitle LIKE :pattern ESCAPE '\\') ORDER BY m.timestamp DESC LIMIT 500",
    )
    suspend fun search(conversationId: String, pattern: String, plain: String, loose: String): List<String>

    /** Wie viele Nachrichten sind neuer als [id]? (Position in der Liste, neueste zuerst) */
    @Query("SELECT COUNT(*) FROM messages WHERE conversationId = :conversationId AND timestamp > (SELECT timestamp FROM messages WHERE id = :id)")
    suspend fun newerThan(conversationId: String, id: String): Int

    /** Suche in allen Chats außer den gesperrten (data.ChatLocks) – höchstens 100 Treffer, neueste zuerst. */
    @Query(
        """
        SELECT m.id, m.conversationId, m.text, m.kind, m.timestamp, m.outgoing, c.title, c.type, p.name AS peerName, p.alias AS peerAlias,
          (SELECT COUNT(*) FROM group_members bm WHERE bm.groupId = m.conversationId) AS memberCount, m.threadRootId AS thread
        FROM messages m
        INNER JOIN conversations c ON c.id = m.conversationId
        LEFT JOIN contacts p ON p.`key` = c.peerKey
        WHERE m.deleted = 0 AND c.locked = 0 AND """ + TEXT_MATCH + """
        ORDER BY m.timestamp DESC LIMIT 100
        """,
    )
    suspend fun searchAll(pattern: String, plain: String, loose: String): List<SearchHit>

    /**
     * Wie [searchAll], nur in Chats einer Community (Ankündigungen und Gruppen – Netz-Space bzw. MeshUp-Community als
     * parentId) – „Nachrichten in Communitys“ im Reiter Communitys.
     */
    @Query(
        """
        SELECT m.id, m.conversationId, m.text, m.kind, m.timestamp, m.outgoing, c.title, c.type, p.name AS peerName, p.alias AS peerAlias,
          (SELECT COUNT(*) FROM group_members bm WHERE bm.groupId = m.conversationId) AS memberCount, m.threadRootId AS thread
        FROM messages m
        INNER JOIN conversations c ON c.id = m.conversationId
        LEFT JOIN contacts p ON p.`key` = c.peerKey
        WHERE m.deleted = 0 AND c.locked = 0 AND c.parentId IS NOT NULL
          AND EXISTS (SELECT 1 FROM conversations pc WHERE pc.id = c.parentId AND (pc.type = 4 OR pc.netKind = 'space'))
          AND """ + TEXT_MATCH + """
        ORDER BY m.timestamp DESC LIMIT 100
        """,
    )
    suspend fun searchCommunities(pattern: String, plain: String, loose: String): List<SearchHit>

    /**
     * Fertige bzw. eigene .vcf- und .ics-Dateien (nach Endung bzw. Typ grob vorgewählt, bis [maxBytes]) – für die Suche
     * nach den Namen bzw. dem Titel darin (data.CardFileSearch); [conversationId] null = alle Chats außer den gesperrten. Neueste zuerst.
     */
    @Query(
        """
        SELECT m.id, m.conversationId, m.text, m.kind, m.timestamp, m.outgoing, c.title, c.type, p.name AS peerName, p.alias AS peerAlias,
          (SELECT COUNT(*) FROM group_members bm WHERE bm.groupId = m.conversationId) AS memberCount, m.threadRootId AS thread,
          f.fileId AS fileId, f.name AS fileName, f.mime AS fileMime, f.size AS fileSize
        FROM messages m
        INNER JOIN files f ON f.fileId = m.fileId
        INNER JOIN conversations c ON c.id = m.conversationId
        LEFT JOIN contacts p ON p.`key` = c.peerKey
        WHERE m.deleted = 0 AND m.kind = 5 AND m.viewOnce = 0 AND (f.complete = 1 OR f.own = 1) AND f.size BETWEEN 1 AND :maxBytes
          AND (:conversationId IS NULL OR m.conversationId = :conversationId) AND (:conversationId IS NOT NULL OR c.locked = 0)
          AND (LOWER(f.name) LIKE '%.vcf' OR LOWER(f.name) LIKE '%.vcard' OR LOWER(f.name) LIKE '%.ics' OR LOWER(f.name) LIKE '%.ical'
            OR LOWER(f.name) LIKE '%.icalendar' OR LOWER(f.mime) LIKE '%vcard%' OR LOWER(f.mime) LIKE '%calendar%'
            OR LOWER(f.mime) LIKE '%ics%' OR LOWER(f.mime) LIKE 'text/directory%')
        ORDER BY m.timestamp DESC LIMIT 200
        """,
    )
    suspend fun cardFiles(conversationId: String?, maxBytes: Long): List<CardFileRow>
}

@Dao
interface ReactionDao {
    @Upsert
    suspend fun upsert(reaction: ReactionEntity)

    @Query("SELECT * FROM reactions WHERE messageId = :messageId AND reactorKey = :reactorKey")
    suspend fun get(messageId: String, reactorKey: String): ReactionEntity?

    /** Mehrgeräte Phase 5b: alle Reaktionen auf eine Nachricht (Lückenfüller). */
    @Query("SELECT * FROM reactions WHERE messageId = :messageId")
    suspend fun forMessage(messageId: String): List<ReactionEntity>

    @Query("DELETE FROM reactions WHERE messageId = :messageId AND reactorKey = :reactorKey")
    suspend fun delete(messageId: String, reactorKey: String)

    @Query("DELETE FROM reactions WHERE messageId IN (:ids)")
    suspend fun deleteForMessages(ids: List<String>)

    /** Stand einer Ankündigung (data.Tallies): alle Reaktionen außer der eigenen [keep] weg – der Stand ersetzt sie. */
    @Query("DELETE FROM reactions WHERE messageId = :messageId AND reactorKey != :keep")
    suspend fun deleteOthers(messageId: String, keep: String)

    @Upsert
    suspend fun upsertAll(reactions: List<ReactionEntity>)

    /** Zeit des zuletzt angenommenen Stands (Platzhalter „#t:…“, data.Tallies); null = keiner. */
    @Query("SELECT MAX(at) FROM reactions WHERE messageId = :messageId AND reactorKey LIKE '#t:%'")
    suspend fun tallyAt(messageId: String): Long?

    @Query("DELETE FROM reactions WHERE messageId IN (SELECT id FROM messages WHERE conversationId = :conversationId)")
    suspend fun deleteForConversation(conversationId: String)

    /**
     * Reaktionen auf Nachrichten des Chats ab [since] (Zeit der Nachricht) – der offene Chat nimmt die älteste geladene: So
     * läuft es über den Index (conversationId, timestamp) nur durch das geladene Fenster statt durch den ganzen Verlauf.
     */
    @Query(
        "SELECT r.* FROM reactions r INNER JOIN messages m ON m.id = r.messageId " +
            "WHERE m.conversationId = :conversationId AND m.timestamp >= :since ORDER BY r.at",
    )
    fun observeForConversation(conversationId: String, since: Long = Long.MIN_VALUE): Flow<List<ReactionEntity>>
}

@Dao
interface StoryDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(story: StoryEntity): Long

    @Query("SELECT * FROM stories WHERE id = :id")
    suspend fun get(id: String): StoryEntity?

    @Query("SELECT * FROM stories ORDER BY createdAt")
    fun observeAll(): Flow<List<StoryEntity>>

    /**
     * Status zu [ids] – unter der ID oder als „ID~Absender8“ (nach einer Kollision beim Empfang, data.SharedStories.resolve):
     * für die Zitate und geteilten Status im offenen Chat statt aller Status.
     */
    @Query("SELECT * FROM stories WHERE id IN (:ids) OR (instr(id, '~') > 0 AND substr(id, 1, instr(id, '~') - 1) IN (:ids))")
    fun observeByIds(ids: List<String>): Flow<List<StoryEntity>>

    @Query("UPDATE stories SET viewed = 1 WHERE id = :id")
    suspend fun markViewed(id: String)

    @Query("SELECT * FROM stories WHERE expiresAt <= :now")
    suspend fun expired(now: Long): List<StoryEntity>

    @Query("DELETE FROM stories WHERE id IN (:ids)")
    suspend fun delete(ids: List<String>)

    @Query("SELECT * FROM stories WHERE authorKey = :authorKey")
    suspend fun byAuthor(authorKey: String): List<StoryEntity>

    /** Mehrgeräte Phase 5b: alle laufenden Status (eigene und von Kontakten), älteste zuerst. */
    @Query("SELECT * FROM stories WHERE expiresAt > :now ORDER BY createdAt")
    suspend fun active(now: Long): List<StoryEntity>

    @Upsert
    suspend fun upsertView(view: StoryViewEntity)

    @Query("SELECT * FROM story_views WHERE storyId = :storyId AND viewerKey = :viewerKey")
    suspend fun view(storyId: String, viewerKey: String): StoryViewEntity?

    @Query("SELECT v.* FROM story_views v INNER JOIN stories s ON s.id = v.storyId WHERE s.authorKey = :authorKey ORDER BY v.viewedAt DESC")
    fun observeViewsOf(authorKey: String): Flow<List<StoryViewEntity>>

    /** Status, die [viewerKey] gefallen – mit dem eigenen Schlüssel: die eigenen Likes fremder Status. */
    @Query("SELECT storyId FROM story_views WHERE viewerKey = :viewerKey AND liked = 1")
    fun observeLikedBy(viewerKey: String): Flow<List<String>>

    @Query("DELETE FROM story_views WHERE storyId IN (:ids)")
    suspend fun deleteViews(ids: List<String>)

    // --- Status im Netz einer Bridge (P6) ---

    /**
     * Status über die Ereignis-ID der Bridge (fremder aus dem Netz oder eigener, der auch dorthin ging – über jede seiner
     * Nummern, siehe [StoryNetLinkEntity]).
     */
    @Query("SELECT * FROM stories WHERE netEventId = :eventId OR id IN (SELECT storyId FROM story_net_links WHERE netEventId = :eventId) LIMIT 1")
    suspend fun byNetEvent(eventId: String): StoryEntity?

    @Query("SELECT * FROM stories WHERE netEventId IN (:eventIds) OR id IN (SELECT storyId FROM story_net_links WHERE netEventId IN (:eventIds))")
    suspend fun byNetEvents(eventIds: List<String>): List<StoryEntity>

    @Upsert
    suspend fun upsertNetLink(link: StoryNetLinkEntity)

    /** Wohin ein eigener Status im Netz ging: je Status-Chat (eigene Nummer) eine Zeile. */
    @Query("SELECT * FROM story_net_links WHERE storyId = :storyId ORDER BY netChatId")
    suspend fun netLinks(storyId: String): List<StoryNetLinkEntity>

    @Query("SELECT * FROM story_net_links WHERE txn = :txn LIMIT 1")
    suspend fun netLinkByTxn(txn: String): StoryNetLinkEntity?

    @Query("DELETE FROM story_net_links WHERE storyId = :storyId AND netChatId = :netChatId")
    suspend fun deleteNetLink(storyId: String, netChatId: String)

    @Query("DELETE FROM story_net_links WHERE storyId IN (:ids)")
    suspend fun deleteNetLinks(ids: List<String>)

    /** Verknüpfungen mit den Status-Chats einer Bridge ([prefix] = `x:<b8>:`) – entkoppelt, gibt es sie nicht mehr. */
    @Query("DELETE FROM story_net_links WHERE netChatId LIKE :prefix || '%'")
    suspend fun deleteNetLinksOfBridge(prefix: String)

    /** Eigener Status geht auch ins Netz ([netChatId]) bzw. ist dort angekommen ([netEventId]); null = nicht (mehr). */
    @Query("UPDATE stories SET netChatId = :netChatId, netEventId = :netEventId WHERE id = :id")
    suspend fun setNet(id: String, netChatId: String?, netEventId: String?)

    /** Status, deren Foto bzw. Video die Datei [fileId] ist. */
    @Query("SELECT * FROM stories WHERE fileId = :fileId LIMIT 1")
    suspend fun byFile(fileId: String): StoryEntity?

    @Query("UPDATE stories SET mediaPath = :path WHERE id = :id")
    suspend fun setMediaPath(id: String, path: String?)

    /** Status einer Bridge: aus ihren Netzen ([prefix] = `x:<b8>:`) bzw. eigene, die auch dorthin gingen. */
    @Query(
        "SELECT * FROM stories WHERE authorKey LIKE :prefix || '%' OR netChatId LIKE :prefix || '%' " +
            "OR id IN (SELECT storyId FROM story_net_links WHERE netChatId LIKE :prefix || '%')",
    )
    suspend fun ofBridge(prefix: String): List<StoryEntity>
}

@Dao
interface PollDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(poll: PollEntity): Long

    @Query("SELECT * FROM polls WHERE messageId = :messageId")
    suspend fun get(messageId: String): PollEntity?

    /** Umfragen des Chats ab [since] (Zeit der Nachricht, wie [ReactionDao.observeForConversation]). */
    @Query("SELECT p.* FROM polls p INNER JOIN messages m ON m.id = p.messageId WHERE m.conversationId = :conversationId AND m.timestamp >= :since")
    fun observeForConversation(conversationId: String, since: Long = Long.MIN_VALUE): Flow<List<PollEntity>>

    @Upsert
    suspend fun upsertVote(vote: PollVoteEntity)

    @Query("SELECT * FROM poll_votes WHERE messageId = :messageId AND voterKey = :voterKey")
    suspend fun vote(messageId: String, voterKey: String): PollVoteEntity?

    /** Stimmen zu Umfragen des Chats ab [since] (Zeit der Nachricht, wie [ReactionDao.observeForConversation]). */
    @Query(
        "SELECT v.* FROM poll_votes v INNER JOIN messages m ON m.id = v.messageId " +
            "WHERE m.conversationId = :conversationId AND m.timestamp >= :since ORDER BY v.at",
    )
    fun observeVotesForConversation(conversationId: String, since: Long = Long.MIN_VALUE): Flow<List<PollVoteEntity>>

    @Query("SELECT * FROM poll_votes WHERE messageId = :messageId ORDER BY at")
    suspend fun votes(messageId: String): List<PollVoteEntity>

    /** Als beendet markieren – nur, wenn sie es noch nicht ist; liefert 1, wenn es geklappt hat. */
    @Query("UPDATE polls SET closedAt = :closedAt WHERE messageId = :messageId AND closedAt = 0")
    suspend fun close(messageId: String, closedAt: Long): Int

    @Query("DELETE FROM poll_votes WHERE messageId = :messageId")
    suspend fun deleteVotes(messageId: String)

    /** Stand einer Ankündigung (data.Tallies): alle Stimmen außer der eigenen [keep] weg – der Stand ersetzt sie. */
    @Query("DELETE FROM poll_votes WHERE messageId = :messageId AND voterKey != :keep")
    suspend fun deleteOtherVotes(messageId: String, keep: String)

    /** Zeit des zuletzt angenommenen Stands (Platzhalter „#t:…“, data.Tallies); null = keiner. */
    @Query("SELECT MAX(at) FROM poll_votes WHERE messageId = :messageId AND voterKey LIKE '#t:%'")
    suspend fun tallyAt(messageId: String): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertVotes(votes: List<PollVoteEntity>)

    /** Eigene, noch offene Umfragen, deren Laufzeit bis [now] abgelaufen ist – das Gerät des Erstellers beendet sie. */
    @Query(
        "SELECT p.* FROM polls p INNER JOIN messages m ON m.id = p.messageId " +
            "WHERE m.outgoing = 1 AND m.deleted = 0 AND p.closedAt = 0 AND p.endsAt > 0 AND p.endsAt <= :now",
    )
    suspend fun ownDue(now: Long): List<PollEntity>

    /** Nächstes Ende einer eigenen offenen Umfrage (für den Wecker); null = keine. */
    @Query(
        "SELECT MIN(p.endsAt) FROM polls p INNER JOIN messages m ON m.id = p.messageId " +
            "WHERE m.outgoing = 1 AND m.deleted = 0 AND p.closedAt = 0 AND p.endsAt > 0",
    )
    fun observeNextOwnEnd(): Flow<Long?>

    @Query("DELETE FROM polls WHERE messageId IN (:ids)")
    suspend fun deleteForMessages(ids: List<String>)

    @Query("DELETE FROM poll_votes WHERE messageId IN (:ids)")
    suspend fun deleteVotesForMessages(ids: List<String>)

    @Query("DELETE FROM polls WHERE messageId IN (SELECT id FROM messages WHERE conversationId = :conversationId)")
    suspend fun deleteForConversation(conversationId: String)

    @Query("DELETE FROM poll_votes WHERE messageId IN (SELECT id FROM messages WHERE conversationId = :conversationId)")
    suspend fun deleteVotesForConversation(conversationId: String)
}

@Dao
interface PinDao {
    @Query("SELECT * FROM pins WHERE messageId = :messageId")
    suspend fun get(messageId: String): PinEntity?

    @Upsert
    suspend fun upsert(pin: PinEntity)

    /** Laufende Pins eines Chats (auch zu Nachrichten, die noch fehlen), neueste zuerst. */
    @Query("SELECT * FROM pins WHERE conversationId = :conversationId AND until > :now ORDER BY pinnedAt DESC")
    suspend fun active(conversationId: String, now: Long): List<PinEntity>

    /**
     * Angepinnte Nachrichten eines Chats für die Leiste, neueste zuerst. Abgelaufene filtert die
     * Oberfläche nach der Uhr; die Nachricht muss in genau diesem Chat liegen.
     */
    @Query(
        """
        SELECT m.*, p.pinnedAt AS pinnedAt, p.until AS pinUntil, p.byKey AS pinnedBy,
          COALESCE(sc.alias, NULLIF(sc.name, ''), gm.name) AS senderName, f.name AS fileName, f.mime AS fileMime
        FROM pins p
        INNER JOIN messages m ON m.id = p.messageId AND m.conversationId = p.conversationId
        LEFT JOIN contacts sc ON sc.`key` = m.senderKey
        LEFT JOIN group_members gm ON gm.groupId = m.conversationId AND gm.memberKey = m.senderKey
        LEFT JOIN files f ON f.fileId = m.fileId
        WHERE p.conversationId = :conversationId AND p.until > 0 AND m.deleted = 0
        ORDER BY p.pinnedAt DESC
        """,
    )
    fun observe(conversationId: String): Flow<List<PinnedRow>>

    @Query("DELETE FROM pins WHERE messageId IN (:ids)")
    suspend fun deleteForMessages(ids: List<String>)

    @Query("DELETE FROM pins WHERE conversationId = :conversationId")
    suspend fun deleteForConversation(conversationId: String)
}

@Dao
interface ScheduledDao {
    @Upsert
    suspend fun upsert(message: ScheduledMessageEntity)

    @Query("SELECT * FROM scheduled_messages WHERE id = :id")
    suspend fun get(id: String): ScheduledMessageEntity?

    /** Geplante Nachrichten eines Chats, die nächste zuerst. */
    @Query("SELECT * FROM scheduled_messages WHERE conversationId = :conversationId ORDER BY sendAt")
    fun observe(conversationId: String): Flow<List<ScheduledMessageEntity>>

    @Query("SELECT * FROM scheduled_messages WHERE sendAt <= :now ORDER BY sendAt")
    suspend fun due(now: Long): List<ScheduledMessageEntity>

    /** Zeitpunkt der nächsten (für den Wecker); null = keine geplant. */
    @Query("SELECT MIN(sendAt) FROM scheduled_messages")
    suspend fun next(): Long?

    /** Wie [next], ohne die Nachrichten [ids] – geplante Medien, die gerade rausgehen (ihre Zeile bleibt bis zum Ende stehen). */
    @Query("SELECT MIN(sendAt) FROM scheduled_messages WHERE id NOT IN (:ids)")
    suspend fun nextExcept(ids: List<String>): Long?

    /** Medien einer geplanten Nachricht neu schreiben (Stand des Sendens) – nur, solange es die Zeile noch gibt. */
    @Query("UPDATE scheduled_messages SET media = :media WHERE id = :id")
    suspend fun setMedia(id: String, media: String): Int

    /** Liefert 1, wenn sie noch da war – so verschickt sie nur, wer sie zuerst entfernt. */
    @Query("DELETE FROM scheduled_messages WHERE id = :id")
    suspend fun delete(id: String): Int

    @Query("DELETE FROM scheduled_messages WHERE conversationId = :conversationId")
    suspend fun deleteForConversation(conversationId: String)

    /** IDs der geplanten Nachrichten eines Chats (Kopien geplanter Medien mit löschen). */
    @Query("SELECT id FROM scheduled_messages WHERE conversationId = :conversationId")
    suspend fun idsFor(conversationId: String): List<String>

    /** Alle IDs – welche Kopien geplanter Medien noch gebraucht werden (ScheduledFiles.sweep). */
    @Query("SELECT id FROM scheduled_messages")
    suspend fun allIds(): List<String>
}

/** Treffer der Textsuche über alle Chats. */
/** Eine .vcf- bzw. .ics-Datei als möglicher Suchtreffer ([MessageDao.cardFiles]). */
data class CardFileRow(
    @Embedded val hit: SearchHit,
    val fileId: String,
    val fileName: String,
    val fileMime: String,
    val fileSize: Long,
)

data class SearchHit(
    val id: String,
    val conversationId: String,
    val text: String?,
    /** [MessageKind]: Karten zeigen ihre Namen bzw. den Titel mit Zeichen davor (cards.Cards.searchText). */
    val kind: Int,
    val timestamp: Long,
    val outgoing: Boolean,
    val title: String?,
    val type: Int,
    val peerName: String?,
    val peerAlias: String?,
    /** Broadcast-Listen: Zahl der Empfänger (für den automatischen Namen). */
    val memberCount: Int = 0,
    /** Treffer in einem Thread: dessen Wurzel (data.Threads) – der Sprung öffnet den Thread. */
    val thread: String? = null,
)

@Dao
interface ReceiptDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(receipts: List<ReceiptEntity>)

    @Query("SELECT * FROM receipts WHERE messageId = :messageId")
    suspend fun forMessage(messageId: String): List<ReceiptEntity>

    @Query("SELECT * FROM receipts WHERE messageId = :messageId")
    fun observeForMessage(messageId: String): Flow<List<ReceiptEntity>>

    /** Zustellstand einer Nachricht – bei einer Rundnachricht der ihrer Kopien in den Einzelchats. */
    @Query("SELECT * FROM receipts WHERE messageId = :messageId OR messageId IN (SELECT id FROM messages WHERE broadcastId = :messageId)")
    fun observeForMessageOrCopies(messageId: String): Flow<List<ReceiptEntity>>

    /**
     * Eigene Sprachnachrichten des Chats, die alle Empfänger schon abgespielt haben – dann wird das Mikrofon an der Blase
     * blau wie bei WhatsApp. Rundnachrichten zählen über die Kopien in den Einzelchats (kind 3 = MessageKind.VOICE). Nur ab
     * [since] (Zeit der Nachricht, wie ReactionDao.observeForConversation).
     */
    @Query(
        """
        SELECT id FROM (
          SELECT m.id AS id, r.openedAt AS openedAt FROM messages m
          INNER JOIN receipts r ON r.messageId = m.id
          WHERE m.conversationId = :conversationId AND m.timestamp >= :since AND m.outgoing = 1 AND m.kind = 3
          UNION ALL
          SELECT m.id AS id, r.openedAt AS openedAt FROM messages m
          INNER JOIN messages c ON c.broadcastId = m.id AND c.id != m.id
          INNER JOIN receipts r ON r.messageId = c.id
          WHERE m.conversationId = :conversationId AND m.timestamp >= :since AND m.outgoing = 1 AND m.kind = 3
        )
        GROUP BY id HAVING COUNT(openedAt) = COUNT(*)
        """,
    )
    fun observeHeardVoice(conversationId: String, since: Long = Long.MIN_VALUE): Flow<List<String>>

    /**
     * Wie [observeHeardVoice] in einer Netz-Gruppe (Bridge-Link 1.20, played.v1): Bestätigungen gibt es dort nur von denen,
     * die etwas gemeldet haben. Gehört haben müssen alle Mitglieder, die beim Senden schon dabei waren, ohne [excluded] (man
     * selbst, eigene weitere Nummern) – wie beim Blau der Haken ([netGroupUnread]). Kennt die App keine Mitglieder: sobald
     * einer sie abgespielt hat.
     */
    @Query(NET_HEARD_VOICE)
    fun observeNetHeardVoice(conversationId: String, since: Long, excluded: List<String>): Flow<List<String>>

    /**
     * Chatliste: letzte Nachrichten der Chats, die eigene Sprachnachrichten sind und die alle abgespielt haben – dann ist das
     * Mikrofon in der Vorschau blau wie an der Blase. Dieselben Regeln wie [observeHeardVoice] bzw. in Netz-Gruppen
     * [observeNetHeardVoice]; [excluded] = man selbst und eigene weitere Nummern bei allen Bridges.
     */
    @Query(LAST_HEARD_VOICE)
    fun observeLastHeardVoice(excluded: List<String>): Flow<List<String>>

    @Query("SELECT * FROM receipts WHERE envelopeId = :envelopeId")
    suspend fun forEnvelope(envelopeId: String): ReceiptEntity?

    @Query("UPDATE receipts SET sentAt = COALESCE(sentAt, :time) WHERE envelopeId = :envelopeId")
    suspend fun markSent(envelopeId: String, time: Long)

    @Query("UPDATE receipts SET sentAt = COALESCE(sentAt, :time), deliveredAt = COALESCE(deliveredAt, :time) WHERE envelopeId = :envelopeId")
    suspend fun markDelivered(envelopeId: String, time: Long)

    @Query(
        """
        UPDATE receipts SET sentAt = COALESCE(sentAt, :time), deliveredAt = COALESCE(deliveredAt, :time),
          readAt = COALESCE(readAt, :time)
        WHERE messageId = :messageId AND recipientKey = :recipientKey
        """,
    )
    suspend fun markRead(messageId: String, recipientKey: String, time: Long): Int

    /** „Einmal ansehen“ geöffnet bzw. Sprachnachricht abgespielt – damit auch gelesen. */
    @Query(
        """
        UPDATE receipts SET sentAt = COALESCE(sentAt, :time), deliveredAt = COALESCE(deliveredAt, :time),
          readAt = COALESCE(readAt, :time), openedAt = COALESCE(openedAt, :time)
        WHERE messageId = :messageId AND recipientKey = :recipientKey
        """,
    )
    suspend fun markOpened(messageId: String, recipientKey: String, time: Long): Int

    @Query("DELETE FROM receipts WHERE messageId IN (:ids)")
    suspend fun deleteForMessages(ids: List<String>)

    /** Erneut senden: Empfänger, bei denen die Nachricht noch nicht ankam, bekommen gleich neue Umschläge. */
    @Query("DELETE FROM receipts WHERE messageId = :messageId AND deliveredAt IS NULL")
    suspend fun deleteUndelivered(messageId: String)

    /** Mehrgeräte: weitere Umschläge derselben Nachricht an Geräte eines Empfängers. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDeviceEnvelopes(rows: List<ReceiptEnvelopeEntity>)

    @Query(
        """
        UPDATE receipts SET sentAt = COALESCE(sentAt, :time)
        WHERE messageId = (SELECT messageId FROM receipt_envelopes WHERE envelopeId = :envelopeId)
          AND recipientKey = (SELECT recipientKey FROM receipt_envelopes WHERE envelopeId = :envelopeId)
        """,
    )
    suspend fun markSentByDevice(envelopeId: String, time: Long)

    @Query(
        """
        UPDATE receipts SET sentAt = COALESCE(sentAt, :time), deliveredAt = COALESCE(deliveredAt, :time)
        WHERE messageId = (SELECT messageId FROM receipt_envelopes WHERE envelopeId = :envelopeId)
          AND recipientKey = (SELECT recipientKey FROM receipt_envelopes WHERE envelopeId = :envelopeId)
        """,
    )
    suspend fun markDeliveredByDevice(envelopeId: String, time: Long)

    @Query(
        """
        SELECT r.* FROM receipts r INNER JOIN receipt_envelopes x ON x.messageId = r.messageId AND x.recipientKey = r.recipientKey
        WHERE x.envelopeId = :envelopeId
        """,
    )
    suspend fun forDeviceEnvelope(envelopeId: String): ReceiptEntity?

    @Query("DELETE FROM receipt_envelopes WHERE messageId IN (:ids)")
    suspend fun deleteDeviceEnvelopes(ids: List<String>)

    /** „Chat leeren“: Zustellstände aller Nachrichten des Chats – vor dem Löschen der Nachrichten aufrufen. */
    @Query("DELETE FROM receipts WHERE messageId IN (SELECT id FROM messages WHERE conversationId = :conversationId)")
    suspend fun deleteForConversation(conversationId: String)

    /** Wie [deleteForConversation] für die weiteren Umschläge an Geräte desselben Empfängers. */
    @Query("DELETE FROM receipt_envelopes WHERE messageId IN (SELECT id FROM messages WHERE conversationId = :conversationId)")
    suspend fun deleteDeviceEnvelopesForConversation(conversationId: String)

    /**
     * Zustellweg (Absenderseite): Umschlag [envelopeId] ging über [path] direkt an ein Gerät des Empfängers ([direct])
     * bzw. an ein anderes Gerät zum Weiterreichen. Direkt schlägt weitergereicht; dazu der Startwert seiner Weiterreichungen.
     */
    @Query(
        """
        UPDATE receipts SET sentPath = CASE WHEN :direct THEN :path WHEN sentPath = 0 THEN ${eu.threedns.meshup.delivery.DeliveryPath.RELAYED} ELSE sentPath END,
          startHops = CASE WHEN startHops < 0 THEN :hops ELSE startHops END
        WHERE envelopeId = :envelopeId AND deliveredAt IS NULL
        """,
    )
    suspend fun markSentPath(envelopeId: String, path: Int, direct: Boolean, hops: Int)

    /** Wie [markSentPath] für einen weiteren Umschlag an ein anderes Gerät desselben Empfängers (Mehrgeräte). */
    @Query(
        """
        UPDATE receipts SET sentPath = CASE WHEN :direct THEN :path WHEN sentPath = 0 THEN ${eu.threedns.meshup.delivery.DeliveryPath.RELAYED} ELSE sentPath END
        WHERE messageId = (SELECT messageId FROM receipt_envelopes WHERE envelopeId = :envelopeId)
          AND recipientKey = (SELECT recipientKey FROM receipt_envelopes WHERE envelopeId = :envelopeId) AND deliveredAt IS NULL
        """,
    )
    suspend fun markSentPathByDevice(envelopeId: String, path: Int, direct: Boolean)

    @Query("UPDATE receipt_envelopes SET startHops = :hops WHERE envelopeId = :envelopeId AND startHops < 0")
    suspend fun setDeviceStartHops(envelopeId: String, hops: Int)

    @Query("SELECT * FROM receipt_envelopes WHERE envelopeId = :envelopeId")
    suspend fun deviceEnvelope(envelopeId: String): ReceiptEnvelopeEntity?

    /** Meldung des Empfängers (Payload.Route): Weg der letzten Strecke und Stationen dazwischen. */
    @Query("UPDATE receipts SET routeVia = :via, routeStations = :stations WHERE messageId = :messageId AND recipientKey = :recipientKey")
    suspend fun setRoute(messageId: String, recipientKey: String, via: Int, stations: Int)

    /** Ältere, zugestellte, aber noch nicht gelesene eigene Nachrichten an [recipientKey] in einem Chat. */
    @Query(
        """
        SELECT r.messageId FROM receipts r INNER JOIN messages m ON m.id = r.messageId
        WHERE m.conversationId = :conversationId AND m.outgoing = 1 AND m.timestamp < :before
          AND r.recipientKey = :recipientKey AND r.deliveredAt IS NOT NULL AND r.readAt IS NULL
        """,
    )
    suspend fun deliveredUnreadBefore(conversationId: String, recipientKey: String, before: Long): List<String>

    /** Mehrgeräte: Stand eines Empfängers ohne eigenen Umschlag (über das Hauptgerät bzw. von einem anderen eigenen Gerät). */
    @Query("UPDATE receipts SET sentAt = COALESCE(sentAt, :time) WHERE messageId = :messageId AND recipientKey = :recipientKey")
    suspend fun markSentFor(messageId: String, recipientKey: String, time: Long): Int

    @Query(
        "UPDATE receipts SET sentAt = COALESCE(sentAt, :time), deliveredAt = COALESCE(deliveredAt, :time) " +
            "WHERE messageId = :messageId AND recipientKey = :recipientKey",
    )
    suspend fun markDeliveredFor(messageId: String, recipientKey: String, time: Long): Int

    /** Mehrgeräte: Das Hauptgerät stellt im Auftrag eines Zweitgeräts zu – ab jetzt gilt sein Umschlag. */
    @Query("UPDATE receipts SET envelopeId = :envelopeId WHERE messageId = :messageId AND recipientKey = :recipientKey")
    suspend fun setEnvelope(messageId: String, recipientKey: String, envelopeId: String)

    // ---------------------------------------------------------------- Netz-Chats (networks.NetReceipts)

    /**
     * Netz-Chat: eigene Nachrichten, die „[reader] hat bis … gelesen“ (bzw. zugestellt, [delivered]) noch abdeckt – nach
     * [from] (ausschließlich) bis einschließlich [upTo], ohne Hinweise und Anrufe, neueste zuerst; schon bestätigte nicht.
     */
    @Query(
        """
        SELECT m.id FROM messages m
        WHERE m.conversationId = :conversationId AND m.outgoing = 1 AND m.deleted = 0 AND m.kind NOT IN (2, 4)
          AND m.timestamp > :from AND m.timestamp <= :upTo
          AND NOT EXISTS (
            SELECT 1 FROM receipts r WHERE r.messageId = m.id AND r.recipientKey = :reader
              AND (CASE WHEN :delivered THEN r.deliveredAt ELSE r.readAt END) IS NOT NULL
          )
        ORDER BY m.timestamp DESC LIMIT :limit
        """,
    )
    suspend fun netUnconfirmed(conversationId: String, reader: String, from: Long, upTo: Long, delivered: Boolean, limit: Int): List<String>

    /**
     * Netz-Chat: Zeit der neuesten eigenen Nachricht nach [since], die [reader] schon gelesen (bzw. bekommen, [delivered])
     * hat – vom Neuesten rückwärts über den Index des Chats, je Nachricht über den Schlüssel von receipts.
     */
    @Query(
        """
        SELECT m.timestamp FROM messages m
        WHERE m.conversationId = :conversationId AND m.outgoing = 1 AND m.timestamp > :since
          AND EXISTS (
            SELECT 1 FROM receipts r WHERE r.messageId = m.id AND r.recipientKey = :reader
              AND (CASE WHEN :delivered THEN r.deliveredAt ELSE r.readAt END) IS NOT NULL
          )
        ORDER BY m.timestamp DESC LIMIT 1
        """,
    )
    suspend fun netLastConfirmed(conversationId: String, reader: String, delivered: Boolean, since: Long): Long?

    /** Netz-Chat: Zeit der neuesten Nachricht von [sender] bis einschließlich [upTo] – wer schreibt, hat den Chat gelesen. */
    @Query("SELECT MAX(timestamp) FROM messages WHERE conversationId = :conversationId AND senderKey = :sender AND outgoing = 0 AND timestamp <= :upTo")
    suspend fun netLastFrom(conversationId: String, sender: String, upTo: Long): Long?

    /**
     * Netz-Gruppe: Zeiten der eigenen Nachrichten bis einschließlich [upTo], die noch nicht blau sind (wie [NetDao.readUpTo]:
     * auch ausstehende und fehlgeschlagene), ohne Hinweise und Anrufe, neueste zuerst.
     */
    @Query(
        """
        SELECT timestamp FROM messages
        WHERE conversationId = :conversationId AND outgoing = 1 AND deleted = 0 AND kind NOT IN (2, 4)
          AND (status < 3 OR status = 4) AND timestamp <= :upTo
        ORDER BY timestamp DESC LIMIT :limit
        """,
    )
    suspend fun netUnreadOwn(conversationId: String, upTo: Long, limit: Int): List<Long>

    /** Netz-Gruppe: Zahl der Mitglieder, die beim „gelesen von allen“ zählen können (ohne [excluded]). */
    @Query("SELECT COUNT(*) FROM group_members WHERE groupId = :conversationId AND memberKey NOT IN (:excluded)")
    suspend fun netGroupCounted(conversationId: String, excluded: List<String>): Int

    /**
     * Netz-Gruppe: Fehlt bei der eigenen Nachricht von [timestamp] noch jemand? Es zählt jedes Mitglied außer [excluded]
     * (eigenes Konto, eigene weitere Nummern), das beim Senden schon dabei war (joinedAt vor ihr); gelesen hat, wer sie oder
     * eine spätere eigene Nachricht gelesen hat – das Netz meldet „gelesen bis …“. Hört beim ersten auf, der fehlt.
     */
    @Query(
        """
        SELECT EXISTS (
          SELECT 1 FROM group_members g
          WHERE g.groupId = :conversationId AND g.joinedAt < :timestamp AND g.memberKey NOT IN (:excluded)
            AND NOT EXISTS (
              SELECT 1 FROM messages m INNER JOIN receipts r ON r.messageId = m.id
              WHERE m.conversationId = :conversationId AND m.outgoing = 1 AND m.timestamp >= :timestamp
                AND r.recipientKey = g.memberKey AND r.readAt IS NOT NULL
            )
        )
        """,
    )
    suspend fun netGroupUnread(conversationId: String, timestamp: Long, excluded: List<String>): Boolean

    /** Eigene Netz-Sendung trägt jetzt die Ereignis-ID der Bridge: Bestätigungen ziehen mit (Doppelte fallen weg). */
    @Query("UPDATE OR IGNORE receipts SET messageId = :new WHERE messageId = :old")
    suspend fun rekey(old: String, new: String)

    /** Leser in Netz-Chats für die Nachrichteninfo: Name und Profilbild wie im Netz-Chat (live, das Bild kommt nach). */
    @Query("SELECT * FROM ext_contacts WHERE id IN (:ids)")
    fun observeNetPeople(ids: List<String>): Flow<List<ExtContactEntity>>
}

/** Mehrgeräte Phase 3: Push-Adressen einzelner Geräte (Zweitgeräte der Kontakte, eigene Geräte). */
@Dao
interface PushEndpointDao {
    @Query("SELECT * FROM push_endpoints WHERE deviceKey = :deviceKey")
    suspend fun get(deviceKey: String): PushEndpointEntity?

    @Upsert
    suspend fun upsert(endpoint: PushEndpointEntity)

    @Query("DELETE FROM push_endpoints WHERE deviceKey = :deviceKey")
    suspend fun delete(deviceKey: String)

    @Query("SELECT * FROM push_endpoints WHERE accountKey = :accountKey")
    suspend fun forAccount(accountKey: String): List<PushEndpointEntity>
}

/** Mesh-Nodes der Gegenüber (siehe [PeerNodesEntity]). */
@Dao
interface PeerNodeDao {
    @Query("SELECT * FROM peer_nodes")
    fun observeAll(): Flow<List<PeerNodesEntity>>

    @Query("SELECT * FROM peer_nodes WHERE `key` = :key")
    suspend fun get(key: String): PeerNodesEntity?

    @Query("SELECT * FROM peer_nodes WHERE `key` IN (:keys)")
    suspend fun getAll(keys: List<String>): List<PeerNodesEntity>

    @Upsert
    suspend fun upsert(row: PeerNodesEntity)

    /** Postfächer eines Geräts (mesh.Mailbox) – nur in einer vorhandenen Zeile. */
    @Query("UPDATE peer_nodes SET mailboxes = :mailboxes WHERE `key` = :key")
    suspend fun setMailboxes(key: String, mailboxes: String?)

    /** Geräte, deren Postfach wir kennen (mesh.Mailbox). */
    @Query("SELECT `key` FROM peer_nodes WHERE mailboxes IS NOT NULL AND mailboxes != '[]'")
    suspend fun keysWithMailboxes(): List<String>

    @Query("DELETE FROM peer_nodes WHERE `key` = :key")
    suspend fun delete(key: String)
}

/** Mehrgeräte Phase 3: Umschläge über das Hauptgerät zu älteren Gegenübern (siehe [OwnRelayEntity]). */
@Dao
interface OwnRelayDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(rows: List<OwnRelayEntity>)

    @Query("SELECT * FROM own_relays WHERE envelopeId = :envelopeId")
    suspend fun forEnvelope(envelopeId: String): List<OwnRelayEntity>

    @Query("DELETE FROM own_relays WHERE envelopeId = :envelopeId")
    suspend fun deleteForEnvelope(envelopeId: String)

    @Query("DELETE FROM own_relays WHERE envelopeId IN (:envelopeIds)")
    suspend fun deleteForEnvelopes(envelopeIds: List<String>)

    @Query("DELETE FROM own_relays WHERE messageId IN (:messageIds)")
    suspend fun deleteForMessages(messageIds: List<String>)

    /** Auf dem Hauptgerät: an [recipientKey] für [messageId] zugestellt – die übrigen Umschläge dorthin zählen nicht mehr. */
    @Query("DELETE FROM own_relays WHERE messageId = :messageId AND recipientKey = :recipientKey AND origin IS NOT NULL")
    suspend fun deleteDelivered(messageId: String, recipientKey: String)

    /** Zweitgerät: Empfänger dieser Nachricht, für die das Hauptgerät den Umschlag noch nicht abgeholt hat. */
    @Query("SELECT DISTINCT recipientKey FROM own_relays WHERE messageId = :messageId AND origin IS NULL")
    fun observeWaiting(messageId: String): Flow<List<String>>

    @Query("SELECT DISTINCT recipientKey FROM own_relays WHERE messageId = :messageId AND origin IS NULL")
    suspend fun waiting(messageId: String): List<String>
}

@Dao
interface EnvelopeDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(envelope: EnvelopeEntity): Long

    @Query("SELECT * FROM envelopes WHERE id = :id")
    suspend fun get(id: String): EnvelopeEntity?

    @Query("SELECT id FROM envelopes WHERE id IN (:ids)")
    suspend fun existingIds(ids: List<String>): List<String>

    @Query("SELECT id, tag, receivedFrom, own FROM envelopes WHERE expiresAt > :now ORDER BY createdAt")
    suspend fun headers(now: Long): List<EnvelopeHeader>

    @Query("SELECT id FROM envelopes WHERE tag = :tag AND expiresAt > :now ORDER BY createdAt")
    suspend fun idsForTag(tag: String, now: Long): List<String>

    /** Größen zu [ids] (mesh.MeshEngine: Frame INVENTORY_SIZES) – die Spalte steht vor den Daten, gelesen wird nur der Anfang der Zeile. */
    @Query("SELECT id, size FROM envelopes WHERE id IN (:ids)")
    suspend fun sizes(ids: List<String>): List<EnvelopeSize>

    @Query("UPDATE envelopes SET transmitted = 1 WHERE id = :id")
    suspend fun markTransmitted(id: String)

    /**
     * Postfach (mesh.Mailbox): eigene Umschläge an [devices] (Geräte, deren Postfach wir kennen), die noch im Postfach eines
     * Mesh-Nodes abgelegt werden dürfen – ohne Status (die gehen an viele zugleich und wecken nie), ohne die großen Daten, die
     * ältesten zuerst. Nur an diese Geräte: Sonst füllten Umschläge an Kontakte ohne Postfach (ältere Versionen) die Liste.
     * „+storedAt“: sortiert nach dem abdeckenden Index statt über (own, storedAt, size) – der läse für jede Zeile die Daten mit.
     */
    @Query(EnvelopeSql.MAILBOX_CANDIDATES)
    suspend fun mailboxCandidates(now: Long, devices: List<String>, limit: Int): List<MailboxCandidate>

    /** Postfach-Stand eines eigenen Umschlags setzen (mesh.MailboxState). */
    @Query("UPDATE envelopes SET mailbox = :state WHERE id = :id")
    suspend fun setMailbox(id: String, state: Int)

    @Query("DELETE FROM envelopes WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM envelopes WHERE messageId IN (:messageIds) AND own = 1")
    suspend fun deleteOwnForMessages(messageIds: List<String>)

    /** Eigene Umschläge mit Kennung [tag] an Konto [recipientKey] – etwa den bisherigen „zuletzt online“-Hinweis (Outbox.SEEN_TAG). */
    @Query("DELETE FROM envelopes WHERE own = 1 AND messageId = :tag AND recipientKey = :recipientKey")
    suspend fun deleteOwnTagged(tag: String, recipientKey: String): Int

    /** Mehrgeräte Phase 5b: eigene Umschläge an Gerät [deviceKey] – etwa vorab für eine Kopplung, die nicht zustande kam. */
    @Query("DELETE FROM envelopes WHERE own = 1 AND deviceKey = :deviceKey")
    suspend fun deleteOwnForDevice(deviceKey: String): Int

    /** Abgelaufene eigene Umschläge – ohne die Daten (bis 768 KB je Zeile). */
    @Query("SELECT id, messageId FROM envelopes WHERE expiresAt <= :now AND own = 1")
    suspend fun expiredOwn(now: Long): List<ExpiredEnvelope>

    @Query("DELETE FROM envelopes WHERE expiresAt <= :now")
    suspend fun deleteExpired(now: Long)

    @Query("SELECT COUNT(*) AS count, COALESCE(SUM(size), 0) AS bytes FROM envelopes WHERE own = 0")
    suspend fun relayStats(): RelayStats

    @Query("SELECT COUNT(*) AS count, COALESCE(SUM(size), 0) AS bytes FROM envelopes WHERE own = 0")
    fun observeRelayStats(): Flow<RelayStats>

    @Query("SELECT COUNT(*) FROM envelopes WHERE own = 1")
    fun observeOutboxCount(): Flow<Int>

    /**
     * Geräte, für die eigene, noch nicht zugestellte Umschläge warten – ohne Status, ohne Feed-Beiträge (data.Feeds.envelopeTag; was einen Hinweis auslöst, weckt: data.Feeds.noticeTag) und ohne „zuletzt online“-Hinweise
     * ([eu.threedns.meshup.data.Outbox.SEEN_TAG]): für sie weckt niemand per Push, und es wird kein Tunnel über einen
     * Mesh-Node angefragt. Mehrgeräte: je Gerät (deviceKey), ohne
     * Angabe das Konto selbst (D0 = A, ältere Umschläge). [PendingDevice.receiptOnly]: nur noch Bestätigungen
     * ([eu.threedns.meshup.data.Outbox.RECEIPT_TAG]) – dafür wird ein Tunnel angefragt, geweckt wird niemand (push.WakeWait).
     * Wie Bestätigungen zählen Umschläge im Postfach eines Mesh-Nodes, der den Empfänger selbst weckt (mesh.MailboxState.DEPOSITED):
     * Für sie weckt die App nicht mehr und bleibt nicht wach. [PendingDevice.latest]: wann der neueste Inhalt (keine Bestätigung)
     * abgelegt wurde – Neues weckt gleich wieder.
     */
    @Query(EnvelopeSql.PENDING_DEVICES)
    fun observePendingDevices(): Flow<List<PendingDevice>>

    @Query("SELECT id FROM envelopes WHERE own = 0 ORDER BY storedAt LIMIT :limit")
    suspend fun oldestRelayIds(limit: Int): List<String>

    @Query("DELETE FROM envelopes WHERE own = 0")
    suspend fun clearRelay()

    /**
     * Eigene Chat-Nachrichten, die einen Empfänger noch nicht erreicht haben – je Nachricht und Empfänger-Konto (für
     * „Warum noch unterwegs?“). Mit mehreren Geräten zählt wie beim Häkchen das Konto: Hat eines die Nachricht, ist
     * sie zugestellt, auch wenn der Umschlag an ein anderes Gerät noch wartet.
     */
    @Query(
        """
        SELECT e.messageId AS messageId, m.conversationId AS conversationId, e.recipientKey AS recipientKey,
          MIN(e.createdAt) AS createdAt, MIN(e.expiresAt) AS expiresAt, MAX(e.transmitted) AS transmitted,
          MAX(e.mailbox IN (1, 2)) AS deposited
        FROM envelopes e INNER JOIN messages m ON m.id = e.messageId
        WHERE e.own = 1 AND e.recipientKey IS NOT NULL AND m.deleted = 0
          AND NOT EXISTS (SELECT 1 FROM receipts r WHERE r.messageId = e.messageId AND r.recipientKey = e.recipientKey AND r.deliveredAt IS NOT NULL)
        GROUP BY e.messageId, e.recipientKey
        """,
    )
    fun observePendingMessages(): Flow<List<PendingEnvelopeRow>>

    /** Wie [observePendingMessages] für eine Nachricht – bei einer Rundnachricht für ihre Kopien in den Einzelchats. */
    @Query(
        """
        SELECT e.messageId AS messageId, m.conversationId AS conversationId, e.recipientKey AS recipientKey,
          MIN(e.createdAt) AS createdAt, MIN(e.expiresAt) AS expiresAt, MAX(e.transmitted) AS transmitted,
          MAX(e.mailbox IN (1, 2)) AS deposited
        FROM envelopes e INNER JOIN messages m ON m.id = e.messageId
        WHERE e.own = 1 AND e.recipientKey IS NOT NULL
          AND (e.messageId = :messageId OR e.messageId IN (SELECT id FROM messages WHERE broadcastId = :messageId))
          AND NOT EXISTS (SELECT 1 FROM receipts r WHERE r.messageId = e.messageId AND r.recipientKey = e.recipientKey AND r.deliveredAt IS NOT NULL)
        GROUP BY e.messageId, e.recipientKey
        """,
    )
    fun observePendingForMessage(messageId: String): Flow<List<PendingEnvelopeRow>>

    /** Eigene Umschläge ohne Chat-Nachricht dahinter: Lesebestätigungen, Reaktionen, Profil, Status … */
    @Query("SELECT COUNT(*) FROM envelopes e WHERE e.own = 1 AND (e.messageId IS NULL OR NOT EXISTS (SELECT 1 FROM messages m WHERE m.id = e.messageId))")
    fun observeOwnOtherCount(): Flow<Int>
}

/** Größe eines Umschlags im Speicher (EnvelopeDao.sizes). */
data class EnvelopeSize(val id: String, val size: Int)

/** Abgelaufener eigener Umschlag (EnvelopeDao.expiredOwn). */
data class ExpiredEnvelope(val id: String, val messageId: String?)

/**
 * Ein Gerät, für das eigene Umschläge warten; [receiptOnly] = nur noch Bestätigungen (Lesebestätigung, Zustellweg …),
 * [latest] = wann der neueste Inhalt für es abgelegt wurde (ms seit 1970, 0 ohne Inhalt).
 */
data class PendingDevice(val device: String, val receiptOnly: Boolean, val latest: Long = 0)

/** Eine eigene Nachricht, die [recipientKey] noch nicht erreicht hat: ältester Umschlag, frühester Ablauf, schon übergeben? */
data class PendingEnvelopeRow(
    val messageId: String,
    val conversationId: String,
    val recipientKey: String,
    val createdAt: Long,
    val expiresAt: Long,
    /** An mindestens ein Gerät übergeben (an den Empfänger selbst oder zum Weiterreichen). */
    val transmitted: Boolean,
    /** Im Postfach eines Mesh-Nodes abgelegt (mesh.Mailbox). */
    val deposited: Boolean = false,
)

/** Postfach (mesh.Mailbox): ein eigener Umschlag, der noch abgelegt werden darf – an [device] des Kontos [recipientKey]. */
data class MailboxCandidate(
    val id: String,
    val device: String,
    val recipientKey: String,
    val messageId: String?,
    val storedAt: Long,
)

@Dao
interface TombstoneDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(tombstone: TombstoneEntity): Long

    @Query("SELECT id FROM tombstones WHERE id IN (:ids)")
    suspend fun existingIds(ids: List<String>): List<String>

    @Query("SELECT * FROM tombstones WHERE id = :id")
    suspend fun get(id: String): TombstoneEntity?

    @Query("DELETE FROM tombstones WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM tombstones WHERE createdAt > :since AND expiresAt > :now AND ackSecret IS NOT NULL ORDER BY createdAt DESC LIMIT :limit")
    suspend fun since(since: Long, now: Long, limit: Int): List<TombstoneEntity>

    @Query("DELETE FROM tombstones WHERE expiresAt <= :now")
    suspend fun deleteExpired(now: Long)
}

data class CallRow(
    @Embedded val call: CallEntity,
    /** Name und Bild des Gegenübers – MeshUp-Kontakt bzw. Kontakt in einem anderen Netz (Bridge-Link 1.9). */
    val name: String?,
    val alias: String?,
    val avatarPath: String?,
    /** Gruppenanruf bzw. Anruf in einem Netz-Chat: Name und Bild des Chats. */
    val groupTitle: String? = null,
    val groupAvatarPath: String? = null,
    /** Anruf in einem Netz-Chat ([CallEntity.groupId]): das Netz („whatsapp“) und die Art des Chats (dm, group …). */
    val network: String? = null,
    val netKind: String? = null,
    /** Gruppenanruf: In der Gruppe sind Gruppenanrufe inzwischen aus (ConversationEntity.callsOff) – dann ohne Rückruf-Knopf. */
    val groupCallsOff: Boolean = false,
)

@Dao
interface CallDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(call: CallEntity)

    @Query(
        """
        SELECT c.*, COALESCE(p.name, x.name) AS name, p.alias AS alias, COALESCE(p.avatarPath, x.avatarPath) AS avatarPath,
            g.title AS groupTitle, g.avatarPath AS groupAvatarPath, g.network AS network, g.netKind AS netKind,
            COALESCE(g.callsOff, 0) AS groupCallsOff
        FROM calls c LEFT JOIN contacts p ON p.`key` = c.peerKey
        LEFT JOIN ext_contacts x ON x.id = c.peerKey
        LEFT JOIN conversations g ON c.groupId IS NOT NULL AND g.id = c.groupId
        ORDER BY c.startedAt DESC LIMIT 300
        """,
    )
    fun observeAll(): Flow<List<CallRow>>

    @Query("SELECT * FROM calls WHERE id = :id")
    suspend fun get(id: String): CallEntity?

    @Query("SELECT COUNT(*) FROM calls WHERE status = 1 AND startedAt > :since")
    fun observeMissedSince(since: Long): Flow<Int>

    @Query("DELETE FROM calls")
    suspend fun clear()

    @Query("DELETE FROM calls WHERE id IN (:ids)")
    suspend fun delete(ids: List<String>): Int

    /** Beginn des jüngsten Eintrags; null = Liste leer. */
    @Query("SELECT MAX(startedAt) FROM calls")
    suspend fun latestStart(): Long?

    /** Die ganze Liste bis [before] (Beginn) – „Anrufliste löschen“. */
    @Query("DELETE FROM calls WHERE startedAt <= :before")
    suspend fun deleteUpTo(before: Long): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun rememberDeleted(deletions: List<CallDeletionEntity>)

    /** Seit wann [id] (bzw. mit [CallDeletionEntity.ALL] die ganze Liste) gelöscht ist; null = nicht. */
    @Query("SELECT at FROM call_deletions WHERE id = :id")
    suspend fun deletedAt(id: String): Long?
}

@Dao
interface FileDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(file: FileEntity): Long

    @Query("SELECT * FROM files WHERE fileId = :fileId")
    suspend fun get(fileId: String): FileEntity?

    @Query("SELECT * FROM files WHERE wanted = 1 AND complete = 0")
    suspend fun wantedIncomplete(): List<FileEntity>

    /** Wie [wantedIncomplete], nur die IDs – ohne die Prüfsummen (BLOB) jeder Zeile, etwa bei jeder neuen Verbindung. */
    @Query("SELECT fileId FROM files WHERE wanted = 1 AND complete = 0")
    suspend fun wantedIncompleteIds(): List<String>

    /** Alle Datei-IDs – für den Aufräumer verwaister Blockdateien (data.StorageJanitor). */
    @Query("SELECT fileId FROM files")
    suspend fun allIds(): List<String>

    /** Mehrgeräte (Phase 5a): als Original gesendete Fotos, die hier noch nicht geladen sind (etwa nach dem Koppeln). */
    @Query("SELECT fileId FROM files WHERE complete = 0 AND mime LIKE 'image/%' AND messageId IN (SELECT id FROM messages WHERE deleted = 0 AND viewOnce = 0)")
    suspend fun incompleteImages(): List<String>

    /** Dateien der Nachrichten eines Chats ab [since] (Zeit der Nachricht, wie ReactionDao.observeForConversation). */
    @Query(
        "SELECT fileId, name, mime, size, chunkCount, haveCount, complete, wanted, own FROM files WHERE fileId IN " +
            "(SELECT fileId FROM messages WHERE conversationId = :conversationId AND timestamp >= :since AND fileId IS NOT NULL)",
    )
    fun observeForConversation(conversationId: String, since: Long = Long.MIN_VALUE): Flow<List<FileStatus>>

    @Query("SELECT fileId, name, mime, size, chunkCount, haveCount, complete, wanted, own FROM files WHERE fileId = :fileId")
    fun observeStatus(fileId: String): Flow<FileStatus?>

    @Query("UPDATE files SET have = :have, haveCount = :haveCount, complete = :complete WHERE fileId = :fileId")
    suspend fun updateHave(fileId: String, have: ByteArray, haveCount: Int, complete: Boolean)

    @Query("UPDATE files SET wanted = :wanted WHERE fileId = :fileId")
    suspend fun setWanted(fileId: String, wanted: Boolean)

    /** Prüfsummen nachtragen (Angebot der eigenen Bridge kam ohne; danach ist es eine gewöhnliche Datei – weiterleitbar). */
    @Query("UPDATE files SET hashes = :hashes WHERE fileId = :fileId")
    suspend fun setHashes(fileId: String, hashes: ByteArray)

    /** Welche der Dateien [fileIds] noch gebraucht werden – ohne die Fotos in hoher Qualität im Feed ([feedPhotoFiles]). Höchstens 300 je Aufruf. */
    @Query(FILES_STILL_USED)
    suspend fun stillUsed(fileIds: List<String>): List<String>

    /** Foto-Dateien aller Beiträge im Feed, je Beitrag eine Liste (FeedPostEntity.photoFiles, data.Feeds.decodeFiles). */
    @Query("SELECT photoFiles FROM feed_posts WHERE photoFiles IS NOT NULL")
    suspend fun feedPhotoFiles(): List<String>

    @Query("DELETE FROM files WHERE fileId = :fileId")
    suspend fun delete(fileId: String)

    @Query("SELECT COALESCE(SUM(size * haveCount / chunkCount), 0) FROM files")
    fun observeStoredBytes(): Flow<Long>

    /**
     * Wie viele Dateien des Feeds (Videos, GIFs, Fotos in hoher Qualität; messageId „feed:…“) ganz vorliegen. Ändert sich die
     * Zahl, ist eine fertig geworden (oder weg) – dann sagt das Handy es dem Computer (desktop.DesktopApi.pushFeed).
     */
    @Query("SELECT COUNT(*) FROM files WHERE messageId LIKE 'feed:%' AND complete = 1")
    fun observeFeedComplete(): Flow<Int>

    /** Ablageorte aller Videos – für Backups ohne Videos. */
    @Query("SELECT path FROM files WHERE mime LIKE 'video/%'")
    suspend fun videoPaths(): List<String>
}

@Dao
interface SosDao {
    @Query("SELECT * FROM sos_alerts WHERE id = :id")
    suspend fun get(id: String): SosAlertEntity?

    @Query("SELECT * FROM sos_alerts WHERE id = :id")
    fun observe(id: String): Flow<SosAlertEntity?>

    @Upsert
    suspend fun upsert(alert: SosAlertEntity)

    /** Der eigene laufende Notruf (höchstens einer). */
    @Query("SELECT * FROM sos_alerts WHERE own = 1 AND endedAt = 0 ORDER BY receivedAt DESC LIMIT 1")
    suspend fun activeOwn(): SosAlertEntity?

    @Query("SELECT * FROM sos_alerts WHERE own = 1 AND endedAt = 0 ORDER BY receivedAt DESC LIMIT 1")
    fun observeActiveOwn(): Flow<SosAlertEntity?>

    /** Empfangene Notrufe: laufende und solche, die nach [since] endeten. */
    @Query("SELECT * FROM sos_alerts WHERE own = 0 AND (endedAt = 0 OR endedAt > :since) ORDER BY updatedAt DESC")
    fun observeIncoming(since: Long): Flow<List<SosAlertEntity>>

    @Query("SELECT * FROM sos_alerts WHERE own = 0 AND endedAt = 0")
    suspend fun activeIncoming(): List<SosAlertEntity>

    @Query("SELECT * FROM sos_responses WHERE sosId = :sosId ORDER BY at DESC")
    fun observeResponses(sosId: String): Flow<List<SosResponseEntity>>

    @Query("SELECT * FROM sos_responses WHERE sosId = :sosId AND responderKey = :key")
    suspend fun response(sosId: String, key: String): SosResponseEntity?

    @Upsert
    suspend fun upsertResponse(response: SosResponseEntity)

    /** Alte, beendete bzw. lange stille fremde Notrufe aufräumen. */
    @Query("DELETE FROM sos_alerts WHERE updatedAt < :before AND (endedAt > 0 OR own = 0)")
    suspend fun deleteOld(before: Long)

    @Query("DELETE FROM sos_responses WHERE sosId NOT IN (SELECT id FROM sos_alerts)")
    suspend fun deleteOrphanResponses()
}

/** Mehrgeräte: geprüfte Gerätelisten, ihre Geräte und Widerrufe, und wer die eigene Liste schon hat. */
@Dao
interface DeviceListDao {
    @Query("SELECT * FROM device_lists WHERE accountKey = :account")
    suspend fun list(account: String): DeviceListEntity?

    @Query("SELECT * FROM device_lists")
    suspend fun allLists(): List<DeviceListEntity>

    @Query("SELECT * FROM devices")
    suspend fun allDevices(): List<DeviceEntity>

    @Query("SELECT * FROM devices WHERE accountKey = :account")
    suspend fun devicesOf(account: String): List<DeviceEntity>

    /** Geräte eines Kontos – leer, solange keine geprüfte Liste vorliegt. */
    @Query("SELECT * FROM devices WHERE accountKey = :account")
    fun observeDevices(account: String): Flow<List<DeviceEntity>>

    /** Alle wirksamen Geräte – für die Beobachtung am Mesh-Node (Mehrgeräte). */
    @Query("SELECT * FROM devices")
    fun observeAllDevices(): Flow<List<DeviceEntity>>

    /**
     * Zweitgerät: Eigene Push-Adresse geändert – Liste und Adresse gehen wieder in der Absender-Hülle mit, bis jeder
     * Kontakt sie bestätigt hat.
     */
    @Query("UPDATE device_list_shares SET ackedVersion = 0")
    suspend fun resetAcks()

    /** Widerrufe eines Kontos, die neuesten zuerst (die eigene Liste führt nur die letzten 32). */
    @Query("SELECT deviceKey FROM revoked_devices WHERE accountKey = :account ORDER BY revokedAt DESC")
    suspend fun revokedOf(account: String): List<String>

    /** Widerrufene Schlüssel, die hier als Gerät ihres Kontos bekannt waren – sie sprechen für niemanden mehr. */
    @Query("SELECT deviceKey FROM revoked_devices WHERE wasDevice = 1")
    suspend fun revokedDevices(): List<String>

    /** Wem ein Schlüssel schon gehört – als Gerät einer Liste oder als dort widerrufenes Gerät. */
    @Query("SELECT accountKey FROM devices WHERE deviceKey = :key UNION SELECT accountKey FROM revoked_devices WHERE deviceKey = :key AND wasDevice = 1 LIMIT 1")
    suspend fun ownerOf(key: String): String?

    @Upsert
    suspend fun upsertList(list: DeviceListEntity)

    @Query("DELETE FROM devices WHERE accountKey = :account")
    suspend fun deleteDevices(account: String)

    /** IGNORE: Ein Geräteschlüssel, der schon einem anderen Konto gehört, bleibt dort. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDevices(devices: List<DeviceEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRevoked(revoked: List<RevokedDeviceEntity>)

    @Query("SELECT * FROM device_list_shares WHERE accountKey = :account")
    suspend fun share(account: String): DeviceListShareEntity?

    @Upsert
    suspend fun upsertShare(share: DeviceListShareEntity)

    /** Zustellquittung für den Umschlag mit der eigenen Liste: diese Version hat der Kontakt jetzt. */
    @Query("UPDATE device_list_shares SET ackedVersion = MAX(ackedVersion, sentVersion), envelopeId = NULL WHERE envelopeId = :envelopeId")
    suspend fun confirmEnvelope(envelopeId: String): Int
}

/** Mehrgeräte Phase 4: logische Uhren der abgeglichenen Werte und Abgleich-Zustand noch fehlender Nachrichten. */
@Dao
interface OwnStateDao {
    @Query("SELECT at FROM own_clocks WHERE item = :item")
    suspend fun clock(item: String): Long?

    /** Mehrgeräte Phase 7: alle Uhren, deren Name mit [prefix] beginnt (etwa die Einträge einer Gruppe). */
    @Query("SELECT * FROM own_clocks WHERE substr(item, 1, length(:prefix)) = :prefix")
    suspend fun clocksWithPrefix(prefix: String): List<OwnClockEntity>

    /** Phase 5b: alle Uhren (Lückenfüller vergleicht sie mit einem anderen eigenen Gerät). */
    @Query("SELECT * FROM own_clocks")
    suspend fun allClocks(): List<OwnClockEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun setClocks(clocks: List<OwnClockEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addPending(rows: List<OwnPendingEntity>)

    @Query("SELECT * FROM own_pending WHERE messageId = :messageId")
    suspend fun pending(messageId: String): List<OwnPendingEntity>

    @Query("DELETE FROM own_pending WHERE messageId = :messageId")
    suspend fun deletePending(messageId: String)

    /** Phase 5b: erledigt bis auf [keep] („für mich gelöscht“ bleibt als Merkzeichen). */
    @Query("DELETE FROM own_pending WHERE messageId = :messageId AND kind != :keep")
    suspend fun deletePendingExcept(messageId: String, keep: Int)

    /** Verfallenes: nach [before], „für mich gelöscht“ (kind 3) erst nach [beforeDeleted] (Phase 5b, Lückenfüller). */
    @Query("DELETE FROM own_pending WHERE (kind != 3 AND createdAt < :before) OR (kind = 3 AND createdAt < :beforeDeleted)")
    suspend fun deleteOldPending(before: Long, beforeDeleted: Long)

    /** Phase 5b: welche von [ids] einen Abgleich-Zustand [kind] haben. */
    @Query("SELECT DISTINCT messageId FROM own_pending WHERE messageId IN (:ids) AND kind = :kind")
    suspend fun withKind(ids: List<String>, kind: Int): List<String>

    @Query("SELECT COUNT(*) FROM own_pending")
    suspend fun pendingCount(): Int
}

/** Mehrgeräte Phase 7: Zustellschlüssel der Pseudonyme je eigenem Gerät (siehe [PseudonymDeviceEntity]). */
@Dao
interface PseudonymDeviceDao {
    @Query("SELECT * FROM pseudonym_devices")
    suspend fun all(): List<PseudonymDeviceEntity>

    @Query("SELECT * FROM pseudonym_devices WHERE pseudonym = :pseudonym")
    suspend fun of(pseudonym: String): List<PseudonymDeviceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rows: List<PseudonymDeviceEntity>)

    @Query("DELETE FROM pseudonym_devices WHERE pseudonym = :pseudonym AND deliveryKey = :deliveryKey")
    suspend fun delete(pseudonym: String, deliveryKey: String)

    @Query("DELETE FROM pseudonym_devices WHERE pseudonym = :pseudonym")
    suspend fun deleteAll(pseudonym: String)
}

/** Ein Einzelchat in einem Netz mit Name und Bild des Gegenübers aus ext_contacts (NetDao.observeDms). */
data class NetDmRow(
    @Embedded val conversation: ConversationEntity,
    val peerName: String?,
    val peerAvatarPath: String?,
)

/**
 * Netze über eine Bridge (Plan „MeshUp-Bridges“ §5.5): gekoppelte Bridges, ihre Logins, Kontakte in den Netzen und was
 * Netz-Chats brauchen (Sendungen über ihre Kennung finden, Haken und Lesestand bis zu einer Nachricht).
 */
@Dao
interface NetDao {
    @Query("SELECT * FROM bridges ORDER BY createdAt")
    fun observeBridges(): Flow<List<BridgeEntity>>

    @Query("SELECT * FROM bridges ORDER BY createdAt")
    suspend fun bridges(): List<BridgeEntity>

    @Query("SELECT * FROM bridges WHERE `key` = :key")
    suspend fun bridge(key: String): BridgeEntity?

    /** Ist eine Bridge gekoppelt? Erst dann zeigt die Chatliste Netz-Chats, Plakette und Filter. */
    @Query("SELECT EXISTS(SELECT 1 FROM bridges WHERE pairedAt > 0)")
    fun observeAnyPaired(): Flow<Boolean>

    @Upsert
    suspend fun upsertBridge(bridge: BridgeEntity)

    @Query("DELETE FROM bridges WHERE `key` = :key")
    suspend fun deleteBridge(key: String)

    @Query("SELECT * FROM net_logins ORDER BY network, loginId")
    fun observeLogins(): Flow<List<NetLoginEntity>>

    @Query("SELECT * FROM net_logins WHERE bridgeKey = :bridgeKey")
    suspend fun logins(bridgeKey: String): List<NetLoginEntity>

    @Query("SELECT * FROM net_logins WHERE bridgeKey = :bridgeKey AND loginId = :loginId")
    suspend fun login(bridgeKey: String, loginId: String): NetLoginEntity?

    @Upsert
    suspend fun upsertLogin(login: NetLoginEntity)

    @Query("DELETE FROM net_logins WHERE bridgeKey = :bridgeKey")
    suspend fun deleteLogins(bridgeKey: String)

    @Query("DELETE FROM net_logins WHERE bridgeKey = :bridgeKey AND loginId = :loginId")
    suspend fun deleteLogin(bridgeKey: String, loginId: String)

    @Query("SELECT * FROM net_logins WHERE bridgeKey = :bridgeKey")
    suspend fun loginsOf(bridgeKey: String): List<NetLoginEntity>

    /**
     * Netz-Chats eines Logins (für „Konto entfernen“); mit [orphans] auch ältere ohne bekannten Login – nur sinnvoll, wenn
     * es im Netz dieser Bridge keinen anderen Login gibt.
     */
    @Query("SELECT id FROM conversations WHERE type = 3 AND bridgeKey = :bridgeKey AND network = :network AND (netLogin = :login OR (:orphans AND netLogin IS NULL))")
    suspend fun netChatsOfLogin(bridgeKey: String, network: String, login: String, orphans: Boolean): List<String>

    @Query("SELECT * FROM ext_contacts WHERE id = :id")
    suspend fun extContact(id: String): ExtContactEntity?

    @Query("SELECT * FROM ext_contacts WHERE id = :id")
    fun observeExtContact(id: String): Flow<ExtContactEntity?>

    @Query("SELECT * FROM ext_contacts WHERE id IN (:ids)")
    suspend fun extContacts(ids: List<String>): List<ExtContactEntity>

    @Upsert
    suspend fun upsertExtContact(contact: ExtContactEntity)

    @Query("DELETE FROM ext_contacts WHERE bridgeKey = :bridgeKey")
    suspend fun deleteExtContacts(bridgeKey: String)

    /** Kontakte einer Bridge mit der Kennung [identifier] (etwa „tel:+49…“) in ihrer Liste. */
    @Query("SELECT id FROM ext_contacts WHERE bridgeKey = :bridgeKey AND instr(identifiers, '\"' || :identifier || '\"') > 0")
    suspend fun extContactsWithIdentifier(bridgeKey: String, identifier: String): List<String>

    /** Zeit der neuesten Nachricht eines Chats (null = noch keine). */
    @Query("SELECT MAX(timestamp) FROM messages WHERE conversationId = :conversationId")
    suspend fun newestTimestamp(conversationId: String): Long?

    /** Netz-Chats einer Bridge. */
    @Query("SELECT * FROM conversations WHERE type = 3 AND bridgeKey = :bridgeKey")
    suspend fun chats(bridgeKey: String): List<ConversationEntity>

    /**
     * Communitys (Netz-Chats mit netKind „space“) gekoppelter Bridges – die Chatliste blendet sie aus, der Reiter „Communitys“
     * und der Computer (Stufe 45) zeigen sie mit ihren Gruppen (parentId, networks.NetCommunity).
     */
    @Query("SELECT * FROM conversations WHERE type = 3 AND netKind = 'space' AND bridgeKey IN (SELECT `key` FROM bridges WHERE pairedAt > 0) ORDER BY title COLLATE NOCASE")
    fun observeSpaces(): Flow<List<ConversationEntity>>

    /** Wie [observeSpaces], einmal. */
    @Query("SELECT * FROM conversations WHERE type = 3 AND netKind = 'space' AND bridgeKey IN (SELECT `key` FROM bridges WHERE pairedAt > 0) ORDER BY title COLLATE NOCASE")
    suspend fun spaces(): List<ConversationEntity>

    /** „Nur Admins dürfen senden“ bzw. „… die Gruppeninfo ändern“ gleich nach der Antwort der Bridge (der NetChat bestätigt). */
    @Query("UPDATE conversations SET netAnnounce = COALESCE(:announce, netAnnounce), netLocked = COALESCE(:locked, netLocked) WHERE id = :id")
    suspend fun setCommunityFlags(id: String, announce: Boolean?, locked: Boolean?)

    /** Name bzw. Beschreibung eines Netz-Chats gleich nach der Antwort der Bridge (null = so lassen). */
    @Query("UPDATE conversations SET title = COALESCE(:title, title), netTopic = CASE WHEN :topic IS NULL THEN netTopic WHEN :topic = '' THEN NULL ELSE :topic END WHERE id = :id")
    suspend fun setNetInfo(id: String, title: String?, topic: String?)

    /** Gruppe aus ihrer Community genommen (community_unlink) – gleich, der NetChat bestätigt. */
    @Query("UPDATE conversations SET parentId = :parentId WHERE id = :id")
    suspend fun setParent(id: String, parentId: String?)

    /** Einzelchats in Netzen samt Name und Bild des Gegenübers – wen man über eine Bridge anrufen kann (Stufe 3). */
    @Query(
        "SELECT c.*, x.name AS peerName, x.avatarPath AS peerAvatarPath FROM conversations c " +
            "LEFT JOIN ext_contacts x ON x.id = c.peerKey WHERE c.type = 3 AND c.netKind = 'dm' AND c.peerKey IS NOT NULL",
    )
    fun observeDms(): Flow<List<NetDmRow>>

    /** Netze mit mindestens einem Chat einer gekoppelten Bridge (für den Filter der Chatliste). */
    @Query(
        "SELECT DISTINCT network FROM conversations WHERE type = 3 AND network IS NOT NULL AND (netKind IS NULL OR netKind NOT IN ('status', 'space')) " +
            "AND bridgeKey IN (SELECT `key` FROM bridges WHERE pairedAt > 0)",
    )
    fun observeChatNetworks(): Flow<List<String>>

    /** Eigene Sendung über ihre Kennung (Payload.NetSend.txn) – vor und nach der Bestätigung durch die Bridge. */
    @Query("SELECT * FROM messages WHERE netTxn = :txn LIMIT 1")
    suspend fun byTxn(txn: String): MessageEntity?

    // Neue ID für eine eigene Sendung (Ereignis-ID der Bridge), samt allem, was auf sie verweist.
    @Query("UPDATE messages SET id = :new WHERE id = :old")
    suspend fun rekeyMessage(old: String, new: String)

    /**
     * Antworten auf die Sendung ziehen mit – nur in ihrem Chat und ab ihrer Zeit (Antworten kommen danach): So läuft es über
     * den Index (conversationId, timestamp) statt durch alle Nachrichten (auf replyToId gibt es keinen Index).
     */
    @Query("UPDATE messages SET replyToId = :new WHERE conversationId = :conversationId AND timestamp >= :since AND replyToId = :old")
    suspend fun rekeyReplies(old: String, new: String, conversationId: String, since: Long)

    /** Antworten im Thread der Sendung ziehen mit (data.Threads) – über den Index (conversationId, threadRootId, timestamp). */
    @Query("UPDATE messages SET threadRootId = :new WHERE conversationId = :conversationId AND threadRootId = :old AND timestamp >= :since")
    suspend fun rekeyThreads(old: String, new: String, conversationId: String, since: Long)

    /** Geplante Nachrichten im Thread der Sendung ebenso. */
    @Query("UPDATE scheduled_messages SET threadRootId = :new WHERE threadRootId = :old")
    suspend fun rekeyScheduledThreads(old: String, new: String)

    @Query("UPDATE conversations SET lastMessageId = :new WHERE lastMessageId = :old")
    suspend fun rekeyLast(old: String, new: String)

    @Query("UPDATE OR IGNORE reactions SET messageId = :new WHERE messageId = :old")
    suspend fun rekeyReactions(old: String, new: String)

    @Query("UPDATE OR IGNORE pins SET messageId = :new WHERE messageId = :old")
    suspend fun rekeyPins(old: String, new: String)

    @Query("DELETE FROM reactions WHERE messageId = :old")
    suspend fun deleteReactionsOf(old: String)

    /** Zustand einer eigenen Sendung vorrücken (nie zurück; eine spätere Bestätigung hebt „fehlgeschlagen“ auf). */
    @Query("UPDATE messages SET status = :status, netError = NULL WHERE id = :id AND outgoing = 1 AND (status < :status OR status = 4)")
    suspend fun advance(id: String, status: Int): Int

    @Query("UPDATE messages SET status = 4, netError = :error WHERE id = :id AND outgoing = 1 AND status < 2")
    suspend fun fail(id: String, error: String): Int

    /** Gelesen beim Gegenüber: eigene Nachrichten eines Netz-Chats bis einschließlich [upTo] (Zeit der Nachricht). */
    @Query("UPDATE messages SET status = 3, netError = NULL WHERE conversationId = :conversationId AND outgoing = 1 AND timestamp <= :upTo AND (status < 3 OR status = 4) AND deleted = 0")
    suspend fun readUpTo(conversationId: String, upTo: Long): Int

    /** Auf einem anderen eigenen Gerät (bzw. im Netz) gelesen: eingegangene bis einschließlich [upTo]. Liefert die Anzahl. */
    @Query("UPDATE messages SET read = 1 WHERE conversationId = :conversationId AND outgoing = 0 AND read = 0 AND timestamp <= :upTo")
    suspend fun markReadUpTo(conversationId: String, upTo: Long): Int

    /** Wie [markReadUpTo], nur die Haupt-Timeline (die gemeldete Nachricht steht dort, data.Threads). */
    @Query("UPDATE messages SET read = 1 WHERE conversationId = :conversationId AND outgoing = 0 AND read = 0 AND timestamp <= :upTo AND threadRootId IS NULL")
    suspend fun markReadUpToInMain(conversationId: String, upTo: Long): Int

    /** Wie [markReadUpTo], nur im Thread [root] samt Wurzel (die gemeldete Nachricht steht dort). */
    @Query(
        "UPDATE messages SET read = 1 WHERE conversationId = :conversationId AND outgoing = 0 AND read = 0 AND timestamp <= :upTo " +
            "AND (threadRootId = :root OR id = :root)",
    )
    suspend fun markReadUpToInThread(conversationId: String, root: String, upTo: Long): Int

    /**
     * Neueste eingegangene Nachricht eines Chats – bis zu ihr meldet „gelesen“ an die Bridge. Ohne Hinweise und Anrufe: Deren
     * IDs kennt das Netz nicht (Anrufe aus dem Netz, Bridge-Link 1.9, tragen eine eigene ID).
     */
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND outgoing = 0 AND kind != 2 AND kind != 4 ORDER BY timestamp DESC LIMIT 1")
    suspend fun newestIncoming(conversationId: String): MessageEntity?

    /** Wie [newestIncoming], nur in der Haupt-Timeline. */
    @Query(
        "SELECT * FROM messages WHERE conversationId = :conversationId AND outgoing = 0 AND kind != 2 AND kind != 4 AND threadRootId IS NULL " +
            "ORDER BY timestamp DESC LIMIT 1",
    )
    suspend fun newestIncomingInMain(conversationId: String): MessageEntity?

    /** Wie [newestIncoming], nur im Thread [root] (Antworten; sonst die Wurzel, wenn sie eingegangen ist). */
    @Query(
        "SELECT * FROM messages WHERE conversationId = :conversationId AND outgoing = 0 AND kind != 2 AND kind != 4 " +
            "AND (threadRootId = :root OR id = :root) ORDER BY timestamp DESC LIMIT 1",
    )
    suspend fun newestIncomingInThread(conversationId: String, root: String): MessageEntity?

    /** Eigene Nachricht geht als NetSend an die Bridge: Kennung merken, „ausstehend“ (auch wenn der Chat keine Empfänger hat). */
    @Query("UPDATE messages SET netTxn = :txn, status = 0, netError = NULL WHERE id = :id AND outgoing = 1")
    suspend fun prepareSend(id: String, txn: String): Int

    @Query("UPDATE files SET messageId = :new WHERE messageId = :old")
    suspend fun rekeyFiles(old: String, new: String)

    @Query("UPDATE OR IGNORE polls SET messageId = :new WHERE messageId = :old")
    suspend fun rekeyPolls(old: String, new: String)

    @Query("UPDATE OR IGNORE poll_votes SET messageId = :new WHERE messageId = :old")
    suspend fun rekeyPollVotes(old: String, new: String)

    /** Kontakte einer Bridge in einem Netz, nach Namen (für „Neuer Chat“). */
    @Query("SELECT * FROM ext_contacts WHERE bridgeKey = :bridgeKey ORDER BY name COLLATE NOCASE")
    fun observeExtContacts(bridgeKey: String): Flow<List<ExtContactEntity>>

    @Query("SELECT * FROM ext_contacts WHERE avatar = :uri")
    suspend fun extContactsWithAvatar(uri: String): List<ExtContactEntity>

    @Query("UPDATE ext_contacts SET avatarPath = :path WHERE id = :id")
    suspend fun setExtAvatarPath(id: String, path: String?)

    /**
     * „Zuletzt online“ eines Kontakts aus dem Online-Status der Bridge (Bridge-Link 1.4) – nur vorwärts und erst ab [minStep] ms
     * Unterschied: Jede Online-Meldung schriebe sonst die Zeile neu (und die Chatliste liefe neu).
     */
    @Query("UPDATE ext_contacts SET lastSeen = :lastSeen WHERE id = :id AND lastSeen + :minStep < :lastSeen")
    suspend fun touchExtLastSeen(id: String, lastSeen: Long, minStep: Long = 0)

    /** Das Netz nennt kein „zuletzt online“ (verborgen): ein gemerktes gilt nicht mehr. */
    @Query("UPDATE ext_contacts SET lastSeen = 0 WHERE id = :id AND lastSeen != 0")
    suspend fun clearExtLastSeen(id: String)

    /** Geholte Profilbilder der Kontakte einer Bridge (beim Entkoppeln mit löschen). */
    @Query("SELECT avatarPath FROM ext_contacts WHERE bridgeKey = :bridgeKey AND avatarPath IS NOT NULL")
    suspend fun extAvatarPaths(bridgeKey: String): List<String>

    /** Kontakte im Netz anlegen, die es noch nicht gibt (vorhandene bleiben, wie sie sind). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertExtContactsIgnore(contacts: List<ExtContactEntity>)

    /** Netz-Chat-Bild hier (Gruppen; im Einzelchat zeigt die Liste das Bild des Gegenübers). */
    @Query("UPDATE conversations SET avatarPath = :path WHERE id = :id AND type = 3")
    suspend fun setChatAvatarPath(id: String, path: String?)

    /** Netz-Einzelchat: Kontakt im Netz blockiert bzw. freigegeben (Antwort auf „block“, Bridge-Link 1.21). */
    @Query("UPDATE conversations SET netBlocked = :blocked WHERE id = :id AND type = 3")
    suspend fun setChatNetBlocked(id: String, blocked: Boolean)

    /** Vorschau eines Bildes, das ohne Vorschaubild kam und jetzt ganz da ist (Datei-Angebot aus einem Netz-Chat). */
    @Query("UPDATE messages SET mediaPath = :path WHERE id = :id AND mediaPath IS NULL AND deleted = 0")
    suspend fun setPreviewPath(id: String, path: String): Int

    /** Bessere Vorschau statt des kleinen Vorschaubilds des Netzes ([old]) – nur, solange es noch dasteht. */
    @Query("UPDATE messages SET mediaPath = :path WHERE id = :id AND mediaPath = :old AND deleted = 0")
    suspend fun replacePreviewPath(id: String, old: String, path: String): Int

    /** Einzelchat mit einem Kontakt im Netz (x:-ID), falls es ihn gibt. */
    @Query("SELECT * FROM conversations WHERE type = 3 AND peerKey = :peer LIMIT 1")
    suspend fun chatWith(peer: String): ConversationEntity?

    /** Status-Chats einer Bridge in einem Netz (P6) – einer je Login (eigene Nummer), soweit sie sie schon gemeldet hat. */
    @Query("SELECT * FROM conversations WHERE type = 3 AND bridgeKey = :bridgeKey AND network = :network AND netKind = 'status' ORDER BY id")
    suspend fun statusChats(bridgeKey: String, network: String): List<ConversationEntity>

    /** Kontakte im Netz zu diesen IDs – Verfasser und Betrachter von Status (P6). */
    @Query("SELECT * FROM ext_contacts WHERE id IN (:ids)")
    fun observeExtContactsIn(ids: List<String>): Flow<List<ExtContactEntity>>

    @Query("UPDATE conversations SET netArchived = :archived WHERE id = :id AND type = 3")
    suspend fun setNetArchived(id: String, archived: Boolean)

    /** Login eines Netz-Chats nachtragen (aus einem NetEvent), solange NetChat ihn noch nicht genannt hat. */
    @Query("UPDATE conversations SET netLogin = :login WHERE id = :id AND type = 3 AND netLogin IS NULL")
    suspend fun fillNetLogin(id: String, login: String)

    /** Älteste Nachricht eines Chats (für „ältere nachladen“ beim Hochscrollen). */
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND kind != 2 ORDER BY timestamp ASC LIMIT 1")
    suspend fun oldest(conversationId: String): MessageEntity?

    /** Lesestand von [readerKey] in der Netz-Gruppe [conversationId] (networks.NetReadMarks); null = noch keiner. */
    @Query("SELECT * FROM net_read_marks WHERE conversationId = :conversationId AND readerKey = :readerKey")
    suspend fun readMark(conversationId: String, readerKey: String): NetReadMarkEntity?

    @Upsert
    suspend fun upsertReadMark(mark: NetReadMarkEntity)

    /**
     * Lesestände einer Netz-Gruppe mit dem Namen des Lesers wie am Absender ([NetReadMarkRow]), zuletzt gelesen zuerst – nur an
     * Nachrichten, die hier im Chat liegen (geleert bzw. gelöscht: keine Bilder mehr).
     */
    @Query(
        """
        SELECT k.messageId, k.readerKey, k.readAt, COALESCE(NULLIF(gm.name, ''), xc.name) AS name
        FROM net_read_marks k
        JOIN messages m ON m.id = k.messageId AND m.conversationId = k.conversationId
        LEFT JOIN group_members gm ON gm.groupId = k.conversationId AND gm.memberKey = k.readerKey
        LEFT JOIN ext_contacts xc ON xc.id = k.readerKey
        WHERE k.conversationId = :conversationId
        ORDER BY k.readAt DESC
        """,
    )
    fun observeReadMarks(conversationId: String): Flow<List<NetReadMarkRow>>

    @Query("DELETE FROM net_read_marks WHERE conversationId = :conversationId")
    suspend fun deleteReadMarks(conversationId: String)
}

/** Lesestand eines Mitglieds an einer Nachricht ([NetDao.observeReadMarks]); [name] wie am Absender, null = unbekannt. */
data class NetReadMarkRow(
    val messageId: String,
    val readerKey: String,
    val readAt: Long,
    val name: String?,
)

/** Eigene Sprachnachrichten einer Netz-Gruppe, die alle gehört haben ([ReceiptDao.observeNetHeardVoice]). */
internal const val NET_HEARD_VOICE = """
    SELECT m.id FROM messages m
    WHERE m.conversationId = :conversationId AND m.timestamp >= :since AND m.outgoing = 1 AND m.kind = 3
      AND EXISTS (SELECT 1 FROM receipts r WHERE r.messageId = m.id AND r.openedAt IS NOT NULL)
      AND NOT EXISTS (
        SELECT 1 FROM group_members g
        WHERE g.groupId = :conversationId AND g.joinedAt < m.timestamp AND g.memberKey NOT IN (:excluded)
          AND NOT EXISTS (SELECT 1 FROM receipts r WHERE r.messageId = m.id AND r.recipientKey = g.memberKey AND r.openedAt IS NOT NULL)
      )
"""

/**
 * Letzte Nachrichten der Chats, die eigene Sprachnachrichten sind und die alle gehört haben ([ReceiptDao.observeLastHeardVoice]):
 * Netz-Gruppen wie [NET_HEARD_VOICE], sonst wie [ReceiptDao.observeHeardVoice] – mindestens eine Bestätigung (Rundnachrichten
 * über die Kopien), alle abgespielt.
 */
internal const val LAST_HEARD_VOICE = """
    SELECT m.id FROM conversations c
    INNER JOIN messages m ON m.id = c.lastMessageId
    WHERE m.outgoing = 1 AND m.kind = 3 AND CASE WHEN c.type = 3 AND c.peerKey IS NULL THEN
        EXISTS (SELECT 1 FROM receipts r WHERE r.messageId = m.id AND r.openedAt IS NOT NULL)
        AND NOT EXISTS (
          SELECT 1 FROM group_members g
          WHERE g.groupId = c.id AND g.joinedAt < m.timestamp AND g.memberKey NOT IN (:excluded)
            AND NOT EXISTS (SELECT 1 FROM receipts r WHERE r.messageId = m.id AND r.recipientKey = g.memberKey AND r.openedAt IS NOT NULL)
        )
      ELSE
        EXISTS (SELECT 1 FROM receipts r WHERE r.messageId IN (SELECT b.id FROM messages b WHERE b.id = m.id OR b.broadcastId = m.id))
        AND NOT EXISTS (
          SELECT 1 FROM receipts r
          WHERE r.messageId IN (SELECT b.id FROM messages b WHERE b.id = m.id OR b.broadcastId = m.id) AND r.openedAt IS NULL
        )
      END
"""

/**
 * Eigene Nachrichten, die seit [since] und vor diesem Start der App ([before]) entstanden und noch „ausstehend“ sind, obwohl niemand
 * mehr daran arbeitet: Android hat die App beim Vorbereiten eines Mediums (sentAt = 0) oder zwischen dem Eintrag im Chat und dem
 * Versiegeln beendet – dann fehlen die Quittungszeilen. Rundnachrichten und Netz-Chats führen ihren Stand anders.
 * CROSS JOIN legt die Reihenfolge fest (Chats, dann je Chat der Index über die Zeit) – sonst liest SQLite alle Nachrichten.
 */
object InterruptedSql {
    const val IDS =
        "SELECT m.id FROM conversations c CROSS JOIN messages m ON m.conversationId = c.id AND m.timestamp BETWEEN :since AND :before " +
            "WHERE m.outgoing = 1 AND m.deleted = 0 AND m.status = ${MessageStatus.PENDING} AND (m.sentAt = 0 OR " +
            "(c.type IN (${ConversationType.DIRECT}, ${ConversationType.GROUP}) AND NOT EXISTS (SELECT 1 FROM receipts r WHERE r.messageId = m.id)))"
}

/**
 * Verweise auf Dateien in den Ordnern, die der Aufräumer (data.StorageJanitor) leert. Fehlt hier eine Spalte, löscht er nach
 * einer Woche Dateien, die noch gebraucht werden – so geschehen mit den Fotos im Feed. Deshalb prüft StorageSqlTest gegen das
 * Schema, dass jede Spalte mit Medienpfaden vorkommt.
 */
object MediaReferencesSql {
    const val PATHS =
        "SELECT mediaPath FROM messages WHERE mediaPath IS NOT NULL " +
            "UNION SELECT linkImagePath FROM messages WHERE linkImagePath IS NOT NULL " +
            "UNION SELECT mediaPath FROM stories WHERE mediaPath IS NOT NULL " +
            "UNION SELECT linkImagePath FROM stories WHERE linkImagePath IS NOT NULL " +
            "UNION SELECT mediaPath FROM feed_posts WHERE mediaPath IS NOT NULL " +
            "UNION SELECT linkImagePath FROM feed_posts WHERE linkImagePath IS NOT NULL"

    const val LISTS = "SELECT moreMedia FROM feed_posts WHERE moreMedia IS NOT NULL"
}

/**
 * Abfragen von [EnvelopeDao], die auch der Test (MailboxQueriesTest) gegen das echte Schema laufen lässt – an einer Stelle,
 * damit beide nicht auseinanderlaufen.
 */
object EnvelopeSql {
    /** [EnvelopeDao.mailboxCandidates]. */
    const val MAILBOX_CANDIDATES =
        "SELECT id, COALESCE(deviceKey, recipientKey) AS device, recipientKey, messageId, storedAt FROM envelopes " +
            "WHERE own = 1 AND mailbox = 0 AND recipientKey IS NOT NULL AND expiresAt > :now " +
            "AND (messageId IS NULL OR messageId NOT LIKE 'story:%') AND COALESCE(deviceKey, recipientKey) IN (:devices) " +
            "ORDER BY +storedAt LIMIT :limit"

    /** [EnvelopeDao.observePendingDevices]. */
    const val PENDING_DEVICES =
        "SELECT COALESCE(deviceKey, recipientKey) AS device, " +
            "MIN(CASE WHEN messageId = '" + eu.threedns.meshup.data.Outbox.RECEIPT_TAG + "' OR mailbox = 1 THEN 1 ELSE 0 END) AS receiptOnly, " +
            "MAX(CASE WHEN messageId = '" + eu.threedns.meshup.data.Outbox.RECEIPT_TAG + "' OR mailbox = 1 THEN 0 ELSE storedAt END) AS latest " +
            "FROM envelopes WHERE own = 1 AND recipientKey IS NOT NULL " +
            "AND (messageId IS NULL OR (messageId NOT LIKE 'story:%' AND messageId NOT LIKE '" + eu.threedns.meshup.data.Feeds.QUIET_PREFIX + "%' " +
            "AND messageId != '" + eu.threedns.meshup.data.Outbox.SEEN_TAG + "')) " +
            "GROUP BY COALESCE(deviceKey, recipientKey)"
}
