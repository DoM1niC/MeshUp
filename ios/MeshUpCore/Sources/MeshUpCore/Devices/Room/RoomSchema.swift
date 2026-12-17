// Erzeugt von RoomSchemaTests aus app/schemas/eu.threedns.meshup.data.db.AppDatabase/59.json – nicht von Hand ändern.
// Neu erzeugen: MESHUP_WRITE_ROOM_SCHEMA=1 swift test --filter RoomSchemaTests

/// Schema der Room-Datenbank der Android-App (AppDatabase, Version 59) – Tabellen, Spalten, Schlüssel, Indizes und die
/// Prüfsumme, die Room beim Öffnen vergleicht. RoomExport legt damit eine Datenbank an, die die App wie ihre eigene öffnet.
enum RoomSchema {
    struct Column: Sendable {
        let name: String
        /// TEXT, INTEGER, REAL oder BLOB.
        let affinity: String
        let notNull: Bool
        /// SQL-Vorgabe der Spalte (nil = keine).
        let defaultValue: String?
    }

    struct Table: Sendable {
        let name: String
        let columns: [Column]
        let primaryKey: [String]
        let create: String
        let indices: [String]
    }

    static let version = 59
    static let identityHash = "08289bb61a480eeff081e4a181821cf5"
    /// room_master_table samt Prüfsumme – Room liest sie beim Öffnen.
    static let setup: [String] = [
        #"CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)"#,
        #"INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '08289bb61a480eeff081e4a181821cf5')"#,
    ]

    static let tables: [Table] = [
        Table(
            name: "contacts",
            columns: [
                Column(name: "key", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "name", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "alias", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "about", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "avatarPath", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "avatarHash", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "bannerPath", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "bannerHash", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "profileVersion", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "saved", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "verified", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "blocked", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "lastSeen", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "createdAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "profileSentVersion", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "pushEndpoint", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "features", affinity: "INTEGER", notNull: true, defaultValue: "0"),
            ],
            primaryKey: ["key"],
            create: #"CREATE TABLE IF NOT EXISTS `contacts` (`key` TEXT NOT NULL, `name` TEXT NOT NULL, `alias` TEXT, `about` TEXT NOT NULL, `avatarPath` TEXT, `avatarHash` TEXT, `bannerPath` TEXT, `bannerHash` TEXT, `profileVersion` INTEGER NOT NULL, `saved` INTEGER NOT NULL, `verified` INTEGER NOT NULL, `blocked` INTEGER NOT NULL, `lastSeen` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `profileSentVersion` INTEGER NOT NULL, `pushEndpoint` TEXT, `features` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`key`))"#,
            indices: []
        ),
        Table(
            name: "conversations",
            columns: [
                Column(name: "id", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "type", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "peerKey", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "title", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "createdAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "lastActivity", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "lastMessageId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "unreadCount", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "pinned", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "muted", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "draft", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "groupVersion", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "active", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "selfKey", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "inviteSecret", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "disappearingMs", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "favorite", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "avatarPath", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "avatarHash", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "bannerPath", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "bannerHash", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "pinAdminsOnly", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "network", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "bridgeKey", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "remoteChatId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "netKind", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "parentId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "capabilities", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "netArchived", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "netLogin", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "netFavorite", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "draftMentions", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "netMemberCount", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "locked", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "netBlocked", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "archived", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "netAnnounce", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "netLocked", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "netDefaultSub", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "netSelfAdmin", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "netTopic", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "description", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "announce", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "netReadOnly", affinity: "INTEGER", notNull: false, defaultValue: nil),
                Column(name: "netSendRole", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "netSendLevel", affinity: "INTEGER", notNull: false, defaultValue: nil),
                Column(name: "netOwnLevel", affinity: "INTEGER", notNull: false, defaultValue: nil),
                Column(name: "netThreadReplies", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "callsOff", affinity: "INTEGER", notNull: true, defaultValue: "0"),
            ],
            primaryKey: ["id"],
            create: #"CREATE TABLE IF NOT EXISTS `conversations` (`id` TEXT NOT NULL, `type` INTEGER NOT NULL, `peerKey` TEXT, `title` TEXT, `createdAt` INTEGER NOT NULL, `lastActivity` INTEGER NOT NULL, `lastMessageId` TEXT, `unreadCount` INTEGER NOT NULL, `pinned` INTEGER NOT NULL, `muted` INTEGER NOT NULL, `draft` TEXT, `groupVersion` INTEGER NOT NULL, `active` INTEGER NOT NULL, `selfKey` TEXT, `inviteSecret` TEXT, `disappearingMs` INTEGER NOT NULL DEFAULT 0, `favorite` INTEGER NOT NULL DEFAULT 0, `avatarPath` TEXT, `avatarHash` TEXT, `bannerPath` TEXT, `bannerHash` TEXT, `pinAdminsOnly` INTEGER NOT NULL DEFAULT 0, `network` TEXT, `bridgeKey` TEXT, `remoteChatId` TEXT, `netKind` TEXT, `parentId` TEXT, `capabilities` TEXT, `netArchived` INTEGER NOT NULL DEFAULT 0, `netLogin` TEXT, `netFavorite` INTEGER NOT NULL DEFAULT 0, `draftMentions` TEXT, `netMemberCount` INTEGER NOT NULL DEFAULT 0, `locked` INTEGER NOT NULL DEFAULT 0, `netBlocked` INTEGER NOT NULL DEFAULT 0, `archived` INTEGER NOT NULL DEFAULT 0, `netAnnounce` INTEGER NOT NULL DEFAULT 0, `netLocked` INTEGER NOT NULL DEFAULT 0, `netDefaultSub` INTEGER NOT NULL DEFAULT 0, `netSelfAdmin` INTEGER NOT NULL DEFAULT 0, `netTopic` TEXT, `description` TEXT, `announce` INTEGER NOT NULL DEFAULT 0, `netReadOnly` INTEGER, `netSendRole` TEXT, `netSendLevel` INTEGER, `netOwnLevel` INTEGER, `netThreadReplies` INTEGER NOT NULL DEFAULT 0, `callsOff` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_conversations_lastActivity` ON `conversations` (`lastActivity`)"#,
            ]
        ),
        Table(
            name: "group_members",
            columns: [
                Column(name: "groupId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "memberKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "name", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "admin", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "anonymous", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "joinedAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "moderator", affinity: "INTEGER", notNull: true, defaultValue: "0"),
            ],
            primaryKey: ["groupId", "memberKey"],
            create: #"CREATE TABLE IF NOT EXISTS `group_members` (`groupId` TEXT NOT NULL, `memberKey` TEXT NOT NULL, `name` TEXT NOT NULL, `admin` INTEGER NOT NULL, `anonymous` INTEGER NOT NULL, `joinedAt` INTEGER NOT NULL DEFAULT 0, `moderator` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`groupId`, `memberKey`))"#,
            indices: []
        ),
        Table(
            name: "messages",
            columns: [
                Column(name: "id", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "conversationId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "senderKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "outgoing", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "kind", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "text", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "mediaPath", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "mediaWidth", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "mediaHeight", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "mediaDuration", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "waveform", affinity: "BLOB", notNull: false, defaultValue: nil),
                Column(name: "played", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "fileId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "replyToId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "timestamp", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "sentAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "status", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "read", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "deleted", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "forwarded", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "linkUrl", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "linkTitle", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "linkDescription", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "linkImagePath", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "latitude", affinity: "REAL", notNull: false, defaultValue: nil),
                Column(name: "longitude", affinity: "REAL", notNull: false, defaultValue: nil),
                Column(name: "accuracy", affinity: "REAL", notNull: true, defaultValue: "0"),
                Column(name: "liveUntil", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "locationUpdatedAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "expiresAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "editedAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "storyId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "albumId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "albumIndex", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "starredAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "viewOnce", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "viewedAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "radio", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "broadcastId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "requestState", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "requestUntil", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "liveDevice", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "netTxn", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "netError", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "videoNote", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "gif", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "mentions", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "mentionsMe", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "sticker", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "threadRootId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "replyFallback", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "emojis", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "netInvite", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "netViewOnceElsewhere", affinity: "INTEGER", notNull: true, defaultValue: "0"),
            ],
            primaryKey: ["id"],
            create: #"CREATE TABLE IF NOT EXISTS `messages` (`id` TEXT NOT NULL, `conversationId` TEXT NOT NULL, `senderKey` TEXT NOT NULL, `outgoing` INTEGER NOT NULL, `kind` INTEGER NOT NULL, `text` TEXT, `mediaPath` TEXT, `mediaWidth` INTEGER NOT NULL, `mediaHeight` INTEGER NOT NULL, `mediaDuration` INTEGER NOT NULL, `waveform` BLOB, `played` INTEGER NOT NULL, `fileId` TEXT, `replyToId` TEXT, `timestamp` INTEGER NOT NULL, `sentAt` INTEGER NOT NULL, `status` INTEGER NOT NULL, `read` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, `forwarded` INTEGER NOT NULL DEFAULT 0, `linkUrl` TEXT, `linkTitle` TEXT, `linkDescription` TEXT, `linkImagePath` TEXT, `latitude` REAL, `longitude` REAL, `accuracy` REAL NOT NULL DEFAULT 0, `liveUntil` INTEGER NOT NULL DEFAULT 0, `locationUpdatedAt` INTEGER NOT NULL DEFAULT 0, `expiresAt` INTEGER NOT NULL DEFAULT 0, `editedAt` INTEGER NOT NULL DEFAULT 0, `storyId` TEXT, `albumId` TEXT, `albumIndex` INTEGER NOT NULL DEFAULT 0, `starredAt` INTEGER NOT NULL DEFAULT 0, `viewOnce` INTEGER NOT NULL DEFAULT 0, `viewedAt` INTEGER NOT NULL DEFAULT 0, `radio` INTEGER NOT NULL DEFAULT 0, `broadcastId` TEXT, `requestState` INTEGER NOT NULL DEFAULT 0, `requestUntil` INTEGER NOT NULL DEFAULT 0, `liveDevice` TEXT, `netTxn` TEXT, `netError` TEXT, `videoNote` INTEGER NOT NULL DEFAULT 0, `gif` INTEGER NOT NULL DEFAULT 0, `mentions` TEXT, `mentionsMe` INTEGER NOT NULL DEFAULT 0, `sticker` TEXT, `threadRootId` TEXT, `replyFallback` INTEGER NOT NULL DEFAULT 0, `emojis` TEXT, `netInvite` TEXT, `netViewOnceElsewhere` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_messages_conversationId_timestamp` ON `messages` (`conversationId`, `timestamp`)"#,
                #"CREATE INDEX IF NOT EXISTS `index_messages_broadcastId` ON `messages` (`broadcastId`)"#,
                #"CREATE INDEX IF NOT EXISTS `index_messages_netTxn` ON `messages` (`netTxn`)"#,
                #"CREATE INDEX IF NOT EXISTS `index_messages_conversationId_read_timestamp` ON `messages` (`conversationId`, `read`, `timestamp`)"#,
                #"CREATE INDEX IF NOT EXISTS `index_messages_expiresAt` ON `messages` (`expiresAt`)"#,
                #"CREATE INDEX IF NOT EXISTS `index_messages_liveUntil` ON `messages` (`liveUntil`)"#,
                #"CREATE INDEX IF NOT EXISTS `index_messages_fileId` ON `messages` (`fileId`)"#,
                #"CREATE INDEX IF NOT EXISTS `index_messages_conversationId_threadRootId_timestamp` ON `messages` (`conversationId`, `threadRootId`, `timestamp`)"#,
            ]
        ),
        Table(
            name: "receipts",
            columns: [
                Column(name: "messageId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "recipientKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "envelopeId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "sentAt", affinity: "INTEGER", notNull: false, defaultValue: nil),
                Column(name: "deliveredAt", affinity: "INTEGER", notNull: false, defaultValue: nil),
                Column(name: "readAt", affinity: "INTEGER", notNull: false, defaultValue: nil),
                Column(name: "openedAt", affinity: "INTEGER", notNull: false, defaultValue: nil),
                Column(name: "sentPath", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "startHops", affinity: "INTEGER", notNull: true, defaultValue: "-1"),
                Column(name: "routeVia", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "routeStations", affinity: "INTEGER", notNull: true, defaultValue: "-1"),
            ],
            primaryKey: ["messageId", "recipientKey"],
            create: #"CREATE TABLE IF NOT EXISTS `receipts` (`messageId` TEXT NOT NULL, `recipientKey` TEXT NOT NULL, `envelopeId` TEXT, `sentAt` INTEGER, `deliveredAt` INTEGER, `readAt` INTEGER, `openedAt` INTEGER, `sentPath` INTEGER NOT NULL DEFAULT 0, `startHops` INTEGER NOT NULL DEFAULT -1, `routeVia` INTEGER NOT NULL DEFAULT 0, `routeStations` INTEGER NOT NULL DEFAULT -1, PRIMARY KEY(`messageId`, `recipientKey`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_receipts_envelopeId` ON `receipts` (`envelopeId`)"#,
            ]
        ),
        Table(
            name: "envelopes",
            columns: [
                Column(name: "id", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "tag", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "ackHash", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "createdAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "expiresAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "hops", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "size", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "data", affinity: "BLOB", notNull: true, defaultValue: nil),
                Column(name: "own", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "messageId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "recipientKey", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "receivedFrom", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "storedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "transmitted", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "deviceKey", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "mailbox", affinity: "INTEGER", notNull: true, defaultValue: "0"),
            ],
            primaryKey: ["id"],
            create: #"CREATE TABLE IF NOT EXISTS `envelopes` (`id` TEXT NOT NULL, `tag` TEXT NOT NULL, `ackHash` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `expiresAt` INTEGER NOT NULL, `hops` INTEGER NOT NULL, `size` INTEGER NOT NULL, `data` BLOB NOT NULL, `own` INTEGER NOT NULL, `messageId` TEXT, `recipientKey` TEXT, `receivedFrom` TEXT, `storedAt` INTEGER NOT NULL, `transmitted` INTEGER NOT NULL, `deviceKey` TEXT, `mailbox` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_envelopes_tag` ON `envelopes` (`tag`)"#,
                #"CREATE INDEX IF NOT EXISTS `index_envelopes_messageId` ON `envelopes` (`messageId`)"#,
                #"CREATE INDEX IF NOT EXISTS `index_envelopes_expiresAt_createdAt_id_tag_receivedFrom_own` ON `envelopes` (`expiresAt`, `createdAt`, `id`, `tag`, `receivedFrom`, `own`)"#,
                #"CREATE INDEX IF NOT EXISTS `index_envelopes_own_storedAt_size` ON `envelopes` (`own`, `storedAt`, `size`)"#,
                #"CREATE INDEX IF NOT EXISTS `index_envelopes_own_recipientKey_deviceKey_messageId_storedAt_createdAt_expiresAt_transmitted_mailbox_id` ON `envelopes` (`own`, `recipientKey`, `deviceKey`, `messageId`, `storedAt`, `createdAt`, `expiresAt`, `transmitted`, `mailbox`, `id`)"#,
            ]
        ),
        Table(
            name: "tombstones",
            columns: [
                Column(name: "id", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "ackSecret", affinity: "BLOB", notNull: false, defaultValue: nil),
                Column(name: "createdAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "expiresAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["id"],
            create: #"CREATE TABLE IF NOT EXISTS `tombstones` (`id` TEXT NOT NULL, `ackSecret` BLOB, `createdAt` INTEGER NOT NULL, `expiresAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_tombstones_createdAt` ON `tombstones` (`createdAt`)"#,
            ]
        ),
        Table(
            name: "calls",
            columns: [
                Column(name: "id", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "peerKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "outgoing", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "startedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "durationSec", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "status", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "video", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "groupId", affinity: "TEXT", notNull: false, defaultValue: nil),
            ],
            primaryKey: ["id"],
            create: #"CREATE TABLE IF NOT EXISTS `calls` (`id` TEXT NOT NULL, `peerKey` TEXT NOT NULL, `outgoing` INTEGER NOT NULL, `startedAt` INTEGER NOT NULL, `durationSec` INTEGER NOT NULL, `status` INTEGER NOT NULL, `video` INTEGER NOT NULL DEFAULT 0, `groupId` TEXT, PRIMARY KEY(`id`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_calls_startedAt` ON `calls` (`startedAt`)"#,
            ]
        ),
        Table(
            name: "group_bans",
            columns: [
                Column(name: "groupId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "memberKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "name", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "bannedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["groupId", "memberKey"],
            create: #"CREATE TABLE IF NOT EXISTS `group_bans` (`groupId` TEXT NOT NULL, `memberKey` TEXT NOT NULL, `name` TEXT NOT NULL, `bannedAt` INTEGER NOT NULL, PRIMARY KEY(`groupId`, `memberKey`))"#,
            indices: []
        ),
        Table(
            name: "identities",
            columns: [
                Column(name: "key", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "sealedPrivateKey", affinity: "BLOB", notNull: true, defaultValue: nil),
                Column(name: "name", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "groupId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "createdAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["key"],
            create: #"CREATE TABLE IF NOT EXISTS `identities` (`key` TEXT NOT NULL, `sealedPrivateKey` BLOB NOT NULL, `name` TEXT NOT NULL, `groupId` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`key`))"#,
            indices: []
        ),
        Table(
            name: "files",
            columns: [
                Column(name: "fileId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "messageId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "name", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "mime", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "size", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "chunkSize", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "chunkCount", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "key", affinity: "BLOB", notNull: true, defaultValue: nil),
                Column(name: "hashes", affinity: "BLOB", notNull: true, defaultValue: nil),
                Column(name: "have", affinity: "BLOB", notNull: true, defaultValue: nil),
                Column(name: "haveCount", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "path", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "complete", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "wanted", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "own", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "createdAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["fileId"],
            create: #"CREATE TABLE IF NOT EXISTS `files` (`fileId` TEXT NOT NULL, `messageId` TEXT, `name` TEXT NOT NULL, `mime` TEXT NOT NULL, `size` INTEGER NOT NULL, `chunkSize` INTEGER NOT NULL, `chunkCount` INTEGER NOT NULL, `key` BLOB NOT NULL, `hashes` BLOB NOT NULL, `have` BLOB NOT NULL, `haveCount` INTEGER NOT NULL, `path` TEXT NOT NULL, `complete` INTEGER NOT NULL, `wanted` INTEGER NOT NULL, `own` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`fileId`))"#,
            indices: []
        ),
        Table(
            name: "reactions",
            columns: [
                Column(name: "messageId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "reactorKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "emoji", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "at", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "emojiImage", affinity: "TEXT", notNull: false, defaultValue: nil),
            ],
            primaryKey: ["messageId", "reactorKey"],
            create: #"CREATE TABLE IF NOT EXISTS `reactions` (`messageId` TEXT NOT NULL, `reactorKey` TEXT NOT NULL, `emoji` TEXT NOT NULL, `at` INTEGER NOT NULL, `emojiImage` TEXT, PRIMARY KEY(`messageId`, `reactorKey`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_reactions_messageId` ON `reactions` (`messageId`)"#,
            ]
        ),
        Table(
            name: "polls",
            columns: [
                Column(name: "messageId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "options", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "multiple", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "endsAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "closedAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
            ],
            primaryKey: ["messageId"],
            create: #"CREATE TABLE IF NOT EXISTS `polls` (`messageId` TEXT NOT NULL, `options` TEXT NOT NULL, `multiple` INTEGER NOT NULL, `endsAt` INTEGER NOT NULL DEFAULT 0, `closedAt` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`messageId`))"#,
            indices: []
        ),
        Table(
            name: "poll_votes",
            columns: [
                Column(name: "messageId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "voterKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "choices", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "at", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["messageId", "voterKey"],
            create: #"CREATE TABLE IF NOT EXISTS `poll_votes` (`messageId` TEXT NOT NULL, `voterKey` TEXT NOT NULL, `choices` TEXT NOT NULL, `at` INTEGER NOT NULL, PRIMARY KEY(`messageId`, `voterKey`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_poll_votes_messageId` ON `poll_votes` (`messageId`)"#,
            ]
        ),
        Table(
            name: "stories",
            columns: [
                Column(name: "id", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "authorKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "kind", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "text", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "background", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "font", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "textScale", affinity: "REAL", notNull: true, defaultValue: "1"),
                Column(name: "mediaPath", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "fileId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "width", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "height", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "durationMs", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "createdAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "sentAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "expiresAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "viewed", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "network", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "netChatId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "netEventId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "linkUrl", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "linkTitle", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "linkDescription", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "linkImagePath", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "noSave", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "mentions", affinity: "TEXT", notNull: false, defaultValue: nil),
            ],
            primaryKey: ["id"],
            create: #"CREATE TABLE IF NOT EXISTS `stories` (`id` TEXT NOT NULL, `authorKey` TEXT NOT NULL, `kind` INTEGER NOT NULL, `text` TEXT, `background` INTEGER NOT NULL, `font` INTEGER NOT NULL, `textScale` REAL NOT NULL DEFAULT 1, `mediaPath` TEXT, `fileId` TEXT, `width` INTEGER NOT NULL, `height` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `sentAt` INTEGER NOT NULL, `expiresAt` INTEGER NOT NULL, `viewed` INTEGER NOT NULL, `network` TEXT, `netChatId` TEXT, `netEventId` TEXT, `linkUrl` TEXT, `linkTitle` TEXT, `linkDescription` TEXT, `linkImagePath` TEXT, `noSave` INTEGER NOT NULL DEFAULT 0, `mentions` TEXT, PRIMARY KEY(`id`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_stories_authorKey` ON `stories` (`authorKey`)"#,
            ]
        ),
        Table(
            name: "story_views",
            columns: [
                Column(name: "storyId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "viewerKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "viewedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "liked", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "likedAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
            ],
            primaryKey: ["storyId", "viewerKey"],
            create: #"CREATE TABLE IF NOT EXISTS `story_views` (`storyId` TEXT NOT NULL, `viewerKey` TEXT NOT NULL, `viewedAt` INTEGER NOT NULL, `liked` INTEGER NOT NULL DEFAULT 0, `likedAt` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`storyId`, `viewerKey`))"#,
            indices: []
        ),
        Table(
            name: "story_net_links",
            columns: [
                Column(name: "storyId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "netChatId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "txn", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "netEventId", affinity: "TEXT", notNull: false, defaultValue: nil),
            ],
            primaryKey: ["storyId", "netChatId"],
            create: #"CREATE TABLE IF NOT EXISTS `story_net_links` (`storyId` TEXT NOT NULL, `netChatId` TEXT NOT NULL, `txn` TEXT NOT NULL, `netEventId` TEXT, PRIMARY KEY(`storyId`, `netChatId`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_story_net_links_netEventId` ON `story_net_links` (`netEventId`)"#,
                #"CREATE INDEX IF NOT EXISTS `index_story_net_links_txn` ON `story_net_links` (`txn`)"#,
            ]
        ),
        Table(
            name: "pins",
            columns: [
                Column(name: "messageId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "conversationId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "byKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "pinnedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "until", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "changedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["messageId"],
            create: #"CREATE TABLE IF NOT EXISTS `pins` (`messageId` TEXT NOT NULL, `conversationId` TEXT NOT NULL, `byKey` TEXT NOT NULL, `pinnedAt` INTEGER NOT NULL, `until` INTEGER NOT NULL, `changedAt` INTEGER NOT NULL, PRIMARY KEY(`messageId`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_pins_conversationId` ON `pins` (`conversationId`)"#,
            ]
        ),
        Table(
            name: "scheduled_messages",
            columns: [
                Column(name: "id", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "conversationId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "text", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "replyToId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "sendAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "createdAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "mentions", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "media", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "threadRootId", affinity: "TEXT", notNull: false, defaultValue: nil),
            ],
            primaryKey: ["id"],
            create: #"CREATE TABLE IF NOT EXISTS `scheduled_messages` (`id` TEXT NOT NULL, `conversationId` TEXT NOT NULL, `text` TEXT NOT NULL, `replyToId` TEXT, `sendAt` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `mentions` TEXT, `media` TEXT, `threadRootId` TEXT, PRIMARY KEY(`id`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_scheduled_messages_conversationId` ON `scheduled_messages` (`conversationId`)"#,
                #"CREATE INDEX IF NOT EXISTS `index_scheduled_messages_sendAt` ON `scheduled_messages` (`sendAt`)"#,
            ]
        ),
        Table(
            name: "sos_alerts",
            columns: [
                Column(name: "id", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "senderKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "name", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "own", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "text", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "startedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "receivedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "updatedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "seq", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "latitude", affinity: "REAL", notNull: false, defaultValue: nil),
                Column(name: "longitude", affinity: "REAL", notNull: false, defaultValue: nil),
                Column(name: "accuracy", affinity: "REAL", notNull: true, defaultValue: "0"),
                Column(name: "locatedAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "endedAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "direct", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "nearby", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "hops", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "response", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "seenAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "recipients", affinity: "TEXT", notNull: true, defaultValue: "''"),
            ],
            primaryKey: ["id"],
            create: #"CREATE TABLE IF NOT EXISTS `sos_alerts` (`id` TEXT NOT NULL, `senderKey` TEXT NOT NULL, `name` TEXT NOT NULL, `own` INTEGER NOT NULL, `text` TEXT, `startedAt` INTEGER NOT NULL, `receivedAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `seq` INTEGER NOT NULL, `latitude` REAL, `longitude` REAL, `accuracy` REAL NOT NULL DEFAULT 0, `locatedAt` INTEGER NOT NULL DEFAULT 0, `endedAt` INTEGER NOT NULL DEFAULT 0, `direct` INTEGER NOT NULL DEFAULT 0, `nearby` INTEGER NOT NULL DEFAULT 0, `hops` INTEGER NOT NULL DEFAULT 0, `response` INTEGER NOT NULL DEFAULT 0, `seenAt` INTEGER NOT NULL DEFAULT 0, `recipients` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`id`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_sos_alerts_updatedAt` ON `sos_alerts` (`updatedAt`)"#,
            ]
        ),
        Table(
            name: "sos_responses",
            columns: [
                Column(name: "sosId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "responderKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "name", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "kind", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "at", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["sosId", "responderKey"],
            create: #"CREATE TABLE IF NOT EXISTS `sos_responses` (`sosId` TEXT NOT NULL, `responderKey` TEXT NOT NULL, `name` TEXT NOT NULL, `kind` INTEGER NOT NULL, `at` INTEGER NOT NULL, PRIMARY KEY(`sosId`, `responderKey`))"#,
            indices: []
        ),
        Table(
            name: "device_lists",
            columns: [
                Column(name: "accountKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "version", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "issuedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "body", affinity: "BLOB", notNull: true, defaultValue: nil),
                Column(name: "signature", affinity: "BLOB", notNull: true, defaultValue: nil),
                Column(name: "verifiedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["accountKey"],
            create: #"CREATE TABLE IF NOT EXISTS `device_lists` (`accountKey` TEXT NOT NULL, `version` INTEGER NOT NULL, `issuedAt` INTEGER NOT NULL, `body` BLOB NOT NULL, `signature` BLOB NOT NULL, `verifiedAt` INTEGER NOT NULL, PRIMARY KEY(`accountKey`))"#,
            indices: []
        ),
        Table(
            name: "devices",
            columns: [
                Column(name: "deviceKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "accountKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "kind", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "flags", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "addedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["deviceKey"],
            create: #"CREATE TABLE IF NOT EXISTS `devices` (`deviceKey` TEXT NOT NULL, `accountKey` TEXT NOT NULL, `kind` INTEGER NOT NULL, `flags` INTEGER NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`deviceKey`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_devices_accountKey` ON `devices` (`accountKey`)"#,
            ]
        ),
        Table(
            name: "revoked_devices",
            columns: [
                Column(name: "accountKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "deviceKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "revokedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "wasDevice", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["accountKey", "deviceKey"],
            create: #"CREATE TABLE IF NOT EXISTS `revoked_devices` (`accountKey` TEXT NOT NULL, `deviceKey` TEXT NOT NULL, `revokedAt` INTEGER NOT NULL, `wasDevice` INTEGER NOT NULL, PRIMARY KEY(`accountKey`, `deviceKey`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_revoked_devices_deviceKey` ON `revoked_devices` (`deviceKey`)"#,
            ]
        ),
        Table(
            name: "device_list_shares",
            columns: [
                Column(name: "accountKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "sentVersion", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "envelopeId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "ackedVersion", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["accountKey"],
            create: #"CREATE TABLE IF NOT EXISTS `device_list_shares` (`accountKey` TEXT NOT NULL, `sentVersion` INTEGER NOT NULL, `envelopeId` TEXT, `ackedVersion` INTEGER NOT NULL, PRIMARY KEY(`accountKey`))"#,
            indices: []
        ),
        Table(
            name: "receipt_envelopes",
            columns: [
                Column(name: "envelopeId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "messageId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "recipientKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "startHops", affinity: "INTEGER", notNull: true, defaultValue: "-1"),
            ],
            primaryKey: ["envelopeId"],
            create: #"CREATE TABLE IF NOT EXISTS `receipt_envelopes` (`envelopeId` TEXT NOT NULL, `messageId` TEXT NOT NULL, `recipientKey` TEXT NOT NULL, `startHops` INTEGER NOT NULL DEFAULT -1, PRIMARY KEY(`envelopeId`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_receipt_envelopes_messageId` ON `receipt_envelopes` (`messageId`)"#,
            ]
        ),
        Table(
            name: "push_endpoints",
            columns: [
                Column(name: "deviceKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "accountKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "endpoint", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "updatedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["deviceKey"],
            create: #"CREATE TABLE IF NOT EXISTS `push_endpoints` (`deviceKey` TEXT NOT NULL, `accountKey` TEXT NOT NULL, `endpoint` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`deviceKey`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_push_endpoints_accountKey` ON `push_endpoints` (`accountKey`)"#,
            ]
        ),
        Table(
            name: "own_relays",
            columns: [
                Column(name: "envelopeId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "recipientKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "messageId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "origin", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "createdAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["envelopeId", "recipientKey"],
            create: #"CREATE TABLE IF NOT EXISTS `own_relays` (`envelopeId` TEXT NOT NULL, `recipientKey` TEXT NOT NULL, `messageId` TEXT, `origin` TEXT, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`envelopeId`, `recipientKey`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_own_relays_messageId` ON `own_relays` (`messageId`)"#,
            ]
        ),
        Table(
            name: "own_clocks",
            columns: [
                Column(name: "item", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "at", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["item"],
            create: #"CREATE TABLE IF NOT EXISTS `own_clocks` (`item` TEXT NOT NULL, `at` INTEGER NOT NULL, PRIMARY KEY(`item`))"#,
            indices: []
        ),
        Table(
            name: "own_pending",
            columns: [
                Column(name: "messageId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "kind", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "recipient", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "at", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "createdAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["messageId", "kind", "recipient"],
            create: #"CREATE TABLE IF NOT EXISTS `own_pending` (`messageId` TEXT NOT NULL, `kind` INTEGER NOT NULL, `recipient` TEXT NOT NULL, `at` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`messageId`, `kind`, `recipient`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_own_pending_createdAt` ON `own_pending` (`createdAt`)"#,
            ]
        ),
        Table(
            name: "pseudonym_devices",
            columns: [
                Column(name: "pseudonym", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "deliveryKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "deviceKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "sealedPrivateKey", affinity: "BLOB", notNull: false, defaultValue: nil),
                Column(name: "addedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["pseudonym", "deliveryKey"],
            create: #"CREATE TABLE IF NOT EXISTS `pseudonym_devices` (`pseudonym` TEXT NOT NULL, `deliveryKey` TEXT NOT NULL, `deviceKey` TEXT NOT NULL, `sealedPrivateKey` BLOB, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`pseudonym`, `deliveryKey`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_pseudonym_devices_deliveryKey` ON `pseudonym_devices` (`deliveryKey`)"#,
            ]
        ),
        Table(
            name: "bridges",
            columns: [
                Column(name: "key", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "name", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "addresses", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "ownerAccount", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "remoteOwner", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "pairedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "version", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "gateway", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "upstream", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "sourceUrl", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "networks", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "features", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "connected", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "lastSeen", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "pairError", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "createdAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["key"],
            create: #"CREATE TABLE IF NOT EXISTS `bridges` (`key` TEXT NOT NULL, `name` TEXT NOT NULL, `addresses` TEXT NOT NULL, `ownerAccount` TEXT NOT NULL, `remoteOwner` TEXT NOT NULL, `pairedAt` INTEGER NOT NULL, `version` TEXT NOT NULL, `gateway` TEXT NOT NULL, `upstream` TEXT NOT NULL, `sourceUrl` TEXT NOT NULL, `networks` TEXT NOT NULL, `features` TEXT NOT NULL, `connected` INTEGER NOT NULL, `lastSeen` INTEGER NOT NULL, `pairError` TEXT, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`key`))"#,
            indices: []
        ),
        Table(
            name: "net_logins",
            columns: [
                Column(name: "bridgeKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "loginId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "network", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "remoteName", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "remoteProfile", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "state", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "stateError", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "stateMessage", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "phoneLastSeen", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "updatedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["bridgeKey", "loginId"],
            create: #"CREATE TABLE IF NOT EXISTS `net_logins` (`bridgeKey` TEXT NOT NULL, `loginId` TEXT NOT NULL, `network` TEXT NOT NULL, `remoteName` TEXT, `remoteProfile` TEXT, `state` TEXT NOT NULL, `stateError` TEXT, `stateMessage` TEXT, `phoneLastSeen` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`bridgeKey`, `loginId`))"#,
            indices: []
        ),
        Table(
            name: "ext_contacts",
            columns: [
                Column(name: "id", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "bridgeKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "network", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "remoteUserId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "name", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "avatar", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "identifiers", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "isBot", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "linkedContactKey", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "updatedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "avatarPath", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "about", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "aboutAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "business", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "lastSeen", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "infoAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
            ],
            primaryKey: ["id"],
            create: #"CREATE TABLE IF NOT EXISTS `ext_contacts` (`id` TEXT NOT NULL, `bridgeKey` TEXT NOT NULL, `network` TEXT NOT NULL, `remoteUserId` TEXT NOT NULL, `name` TEXT, `avatar` TEXT, `identifiers` TEXT NOT NULL, `isBot` INTEGER NOT NULL, `linkedContactKey` TEXT, `updatedAt` INTEGER NOT NULL, `avatarPath` TEXT, `about` TEXT, `aboutAt` INTEGER NOT NULL DEFAULT 0, `business` TEXT, `lastSeen` INTEGER NOT NULL DEFAULT 0, `infoAt` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_ext_contacts_bridgeKey` ON `ext_contacts` (`bridgeKey`)"#,
            ]
        ),
        Table(
            name: "peer_nodes",
            columns: [
                Column(name: "key", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "nodes", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "source", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "version", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "updatedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "mailboxes", affinity: "TEXT", notNull: false, defaultValue: nil),
            ],
            primaryKey: ["key"],
            create: #"CREATE TABLE IF NOT EXISTS `peer_nodes` (`key` TEXT NOT NULL, `nodes` TEXT NOT NULL, `source` INTEGER NOT NULL, `version` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `mailboxes` TEXT, PRIMARY KEY(`key`))"#,
            indices: []
        ),
        Table(
            name: "group_trust",
            columns: [
                Column(name: "groupId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "data", affinity: "BLOB", notNull: true, defaultValue: nil),
                Column(name: "updatedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["groupId"],
            create: #"CREATE TABLE IF NOT EXISTS `group_trust` (`groupId` TEXT NOT NULL, `data` BLOB NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`groupId`))"#,
            indices: []
        ),
        Table(
            name: "chat_wallpapers",
            columns: [
                Column(name: "conversationId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "image", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "color", affinity: "INTEGER", notNull: false, defaultValue: nil),
                Column(name: "pattern", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "dim", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "updatedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["conversationId"],
            create: #"CREATE TABLE IF NOT EXISTS `chat_wallpapers` (`conversationId` TEXT NOT NULL, `image` TEXT, `color` INTEGER, `pattern` INTEGER NOT NULL, `dim` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`conversationId`))"#,
            indices: []
        ),
        Table(
            name: "stickers",
            columns: [
                Column(name: "id", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "mime", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "width", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "height", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "size", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "animated", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "emoji", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "favoriteAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "usedAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "addedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "packId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "packName", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "publisher", affinity: "TEXT", notNull: false, defaultValue: nil),
            ],
            primaryKey: ["id"],
            create: #"CREATE TABLE IF NOT EXISTS `stickers` (`id` TEXT NOT NULL, `mime` TEXT NOT NULL, `width` INTEGER NOT NULL, `height` INTEGER NOT NULL, `size` INTEGER NOT NULL, `animated` INTEGER NOT NULL DEFAULT 0, `emoji` TEXT, `favoriteAt` INTEGER NOT NULL DEFAULT 0, `usedAt` INTEGER NOT NULL DEFAULT 0, `addedAt` INTEGER NOT NULL, `packId` TEXT, `packName` TEXT, `publisher` TEXT, PRIMARY KEY(`id`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_stickers_usedAt` ON `stickers` (`usedAt`)"#,
                #"CREATE INDEX IF NOT EXISTS `index_stickers_favoriteAt` ON `stickers` (`favoriteAt`)"#,
            ]
        ),
        Table(
            name: "sticker_packs",
            columns: [
                Column(name: "id", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "name", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "publisher", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "position", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "createdAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "updatedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["id"],
            create: #"CREATE TABLE IF NOT EXISTS `sticker_packs` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `publisher` TEXT, `position` INTEGER NOT NULL DEFAULT 0, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"#,
            indices: []
        ),
        Table(
            name: "sticker_pack_items",
            columns: [
                Column(name: "packId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "stickerId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "position", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "addedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["packId", "stickerId"],
            create: #"CREATE TABLE IF NOT EXISTS `sticker_pack_items` (`packId` TEXT NOT NULL, `stickerId` TEXT NOT NULL, `position` INTEGER NOT NULL DEFAULT 0, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`packId`, `stickerId`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_sticker_pack_items_stickerId` ON `sticker_pack_items` (`stickerId`)"#,
            ]
        ),
        Table(
            name: "call_deletions",
            columns: [
                Column(name: "id", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "at", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["id"],
            create: #"CREATE TABLE IF NOT EXISTS `call_deletions` (`id` TEXT NOT NULL, `at` INTEGER NOT NULL, PRIMARY KEY(`id`))"#,
            indices: []
        ),
        Table(
            name: "net_read_marks",
            columns: [
                Column(name: "conversationId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "readerKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "messageId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "messageTime", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "readAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["conversationId", "readerKey"],
            create: #"CREATE TABLE IF NOT EXISTS `net_read_marks` (`conversationId` TEXT NOT NULL, `readerKey` TEXT NOT NULL, `messageId` TEXT NOT NULL, `messageTime` INTEGER NOT NULL, `readAt` INTEGER NOT NULL, PRIMARY KEY(`conversationId`, `readerKey`))"#,
            indices: []
        ),
        Table(
            name: "chat_lists",
            columns: [
                Column(name: "id", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "name", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "emoji", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "color", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "position", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "createdAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "deleted", affinity: "INTEGER", notNull: true, defaultValue: "0"),
            ],
            primaryKey: ["id"],
            create: #"CREATE TABLE IF NOT EXISTS `chat_lists` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `emoji` TEXT, `color` TEXT NOT NULL, `position` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `deleted` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))"#,
            indices: []
        ),
        Table(
            name: "chat_list_members",
            columns: [
                Column(name: "listId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "conversationId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "addedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["listId", "conversationId"],
            create: #"CREATE TABLE IF NOT EXISTS `chat_list_members` (`listId` TEXT NOT NULL, `conversationId` TEXT NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`listId`, `conversationId`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_chat_list_members_conversationId` ON `chat_list_members` (`conversationId`)"#,
            ]
        ),
        Table(
            name: "community_groups",
            columns: [
                Column(name: "communityId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "groupId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "name", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "admins", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "members", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "announcement", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "position", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "avatarHash", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "avatarPath", affinity: "TEXT", notNull: false, defaultValue: nil),
            ],
            primaryKey: ["communityId", "groupId"],
            create: #"CREATE TABLE IF NOT EXISTS `community_groups` (`communityId` TEXT NOT NULL, `groupId` TEXT NOT NULL, `name` TEXT NOT NULL, `admins` TEXT NOT NULL, `members` INTEGER NOT NULL, `announcement` INTEGER NOT NULL, `position` INTEGER NOT NULL, `avatarHash` TEXT, `avatarPath` TEXT, PRIMARY KEY(`communityId`, `groupId`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_community_groups_groupId` ON `community_groups` (`groupId`)"#,
            ]
        ),
        Table(
            name: "community_invites",
            columns: [
                Column(name: "id", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "communityId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "outgoing", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "peerKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "peerName", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "name", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "description", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "avatarPath", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "members", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "announcement", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "secret", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "network", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "bridgeKey", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "remoteChatId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "avatarUri", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "state", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "sentAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "until", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "updatedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["id"],
            create: #"CREATE TABLE IF NOT EXISTS `community_invites` (`id` TEXT NOT NULL, `communityId` TEXT NOT NULL, `outgoing` INTEGER NOT NULL, `peerKey` TEXT NOT NULL, `peerName` TEXT NOT NULL, `name` TEXT NOT NULL, `description` TEXT, `avatarPath` TEXT, `members` INTEGER NOT NULL, `announcement` TEXT, `secret` TEXT, `network` TEXT, `bridgeKey` TEXT, `remoteChatId` TEXT, `avatarUri` TEXT, `state` INTEGER NOT NULL, `sentAt` INTEGER NOT NULL, `until` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_community_invites_communityId` ON `community_invites` (`communityId`)"#,
            ]
        ),
        Table(
            name: "feed_posts",
            columns: [
                Column(name: "authorKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "id", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "authorName", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "at", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "receivedAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "text", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "mediaPath", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "width", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "height", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "linkUrl", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "linkTitle", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "linkDescription", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "linkImagePath", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "replyAuthor", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "replyId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "boostAuthor", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "boostId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "boostName", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "boostAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "via", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "likes", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "replies", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "statsAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "liked", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "likedAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "moreMedia", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "reactions", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "myReaction", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "fileId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "durationMs", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "quoteAuthor", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "quoteId", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "sentAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "auth", affinity: "BLOB", notNull: false, defaultValue: nil),
                Column(name: "editedAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "mentions", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "tags", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "comment", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "pollOptions", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "pollEndsAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "pollCounts", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "myVote", affinity: "INTEGER", notNull: true, defaultValue: "-1"),
                Column(name: "votedAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "pollMulti", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "pollVoters", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "pollClosedAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "photoFiles", affinity: "TEXT", notNull: false, defaultValue: nil),
            ],
            primaryKey: ["authorKey", "id"],
            create: #"CREATE TABLE IF NOT EXISTS `feed_posts` (`authorKey` TEXT NOT NULL, `id` TEXT NOT NULL, `authorName` TEXT, `at` INTEGER NOT NULL, `receivedAt` INTEGER NOT NULL, `text` TEXT, `mediaPath` TEXT, `width` INTEGER NOT NULL DEFAULT 0, `height` INTEGER NOT NULL DEFAULT 0, `linkUrl` TEXT, `linkTitle` TEXT, `linkDescription` TEXT, `linkImagePath` TEXT, `replyAuthor` TEXT, `replyId` TEXT, `boostAuthor` TEXT, `boostId` TEXT, `boostName` TEXT, `boostAt` INTEGER NOT NULL DEFAULT 0, `via` TEXT, `likes` INTEGER NOT NULL DEFAULT 0, `replies` INTEGER NOT NULL DEFAULT 0, `statsAt` INTEGER NOT NULL DEFAULT 0, `liked` INTEGER NOT NULL DEFAULT 0, `likedAt` INTEGER NOT NULL DEFAULT 0, `moreMedia` TEXT, `reactions` TEXT, `myReaction` TEXT, `fileId` TEXT, `durationMs` INTEGER NOT NULL DEFAULT 0, `quoteAuthor` TEXT, `quoteId` TEXT, `sentAt` INTEGER NOT NULL DEFAULT 0, `auth` BLOB, `editedAt` INTEGER NOT NULL DEFAULT 0, `mentions` TEXT, `tags` TEXT, `comment` TEXT, `pollOptions` TEXT, `pollEndsAt` INTEGER NOT NULL DEFAULT 0, `pollCounts` TEXT, `myVote` INTEGER NOT NULL DEFAULT -1, `votedAt` INTEGER NOT NULL DEFAULT 0, `pollMulti` INTEGER NOT NULL DEFAULT 0, `pollVoters` INTEGER NOT NULL DEFAULT 0, `pollClosedAt` INTEGER NOT NULL DEFAULT 0, `photoFiles` TEXT, PRIMARY KEY(`authorKey`, `id`))"#,
            indices: [
                #"CREATE INDEX IF NOT EXISTS `index_feed_posts_at` ON `feed_posts` (`at`)"#,
                #"CREATE INDEX IF NOT EXISTS `index_feed_posts_replyAuthor_replyId` ON `feed_posts` (`replyAuthor`, `replyId`)"#,
                #"CREATE INDEX IF NOT EXISTS `index_feed_posts_boostAuthor_boostId` ON `feed_posts` (`boostAuthor`, `boostId`)"#,
            ]
        ),
        Table(
            name: "feed_likes",
            columns: [
                Column(name: "postId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "likerKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "liked", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "at", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "emoji", affinity: "TEXT", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["postId", "likerKey"],
            create: #"CREATE TABLE IF NOT EXISTS `feed_likes` (`postId` TEXT NOT NULL, `likerKey` TEXT NOT NULL, `liked` INTEGER NOT NULL, `at` INTEGER NOT NULL, `emoji` TEXT NOT NULL, PRIMARY KEY(`postId`, `likerKey`))"#,
            indices: []
        ),
        Table(
            name: "feed_people",
            columns: [
                Column(name: "key", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "following", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "followingAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "follower", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "followerAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "muted", affinity: "INTEGER", notNull: true, defaultValue: "0"),
                Column(name: "requestAt", affinity: "INTEGER", notNull: true, defaultValue: "0"),
            ],
            primaryKey: ["key"],
            create: #"CREATE TABLE IF NOT EXISTS `feed_people` (`key` TEXT NOT NULL, `following` INTEGER NOT NULL DEFAULT 0, `followingAt` INTEGER NOT NULL DEFAULT 0, `follower` INTEGER NOT NULL DEFAULT 0, `followerAt` INTEGER NOT NULL DEFAULT 0, `muted` INTEGER NOT NULL DEFAULT 0, `requestAt` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`key`))"#,
            indices: []
        ),
        Table(
            name: "feed_votes",
            columns: [
                Column(name: "postId", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "voterKey", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "choice", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "at", affinity: "INTEGER", notNull: true, defaultValue: nil),
            ],
            primaryKey: ["postId", "voterKey"],
            create: #"CREATE TABLE IF NOT EXISTS `feed_votes` (`postId` TEXT NOT NULL, `voterKey` TEXT NOT NULL, `choice` INTEGER NOT NULL, `at` INTEGER NOT NULL, PRIMARY KEY(`postId`, `voterKey`))"#,
            indices: []
        ),
        Table(
            name: "feed_scheduled",
            columns: [
                Column(name: "id", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "sendAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "createdAt", affinity: "INTEGER", notNull: true, defaultValue: nil),
                Column(name: "text", affinity: "TEXT", notNull: true, defaultValue: nil),
                Column(name: "content", affinity: "TEXT", notNull: false, defaultValue: nil),
                Column(name: "attempts", affinity: "INTEGER", notNull: true, defaultValue: "0"),
            ],
            primaryKey: ["id"],
            create: #"CREATE TABLE IF NOT EXISTS `feed_scheduled` (`id` TEXT NOT NULL, `sendAt` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `text` TEXT NOT NULL, `content` TEXT, `attempts` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))"#,
            indices: []
        ),
    ]
}
