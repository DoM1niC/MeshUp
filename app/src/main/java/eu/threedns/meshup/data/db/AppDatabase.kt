package eu.threedns.meshup.data.db

import android.content.Context
import androidx.room3.AutoMigration
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.migration.Migration
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.execSQL

/** Aktuelle Schemaversion – auch für die Kontoübertragung (neuere Backups ablehnen). */
const val DB_VERSION = 60

/**
 * 11 → 12: Likes für Status (story_views.liked und likedAt). Von Hand statt als AutoMigration: nur zwei
 * neue Spalten mit Standardwert, ohne Abhängigkeit von den Schema-Dateien.
 */
val MIGRATION_STORY_LIKES = Migration(11, 12) { connection ->
    connection.execSQL("ALTER TABLE `story_views` ADD COLUMN `liked` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `story_views` ADD COLUMN `likedAt` INTEGER NOT NULL DEFAULT 0")
}

/**
 * 12 → 13: Broadcast-Listen (messages.broadcastId verbindet Original und Kopien). Von Hand wie 11 → 12:
 * eine neue Spalte ohne Wert und ihr Index.
 */
val MIGRATION_BROADCASTS = Migration(12, 13) { connection ->
    connection.execSQL("ALTER TABLE `messages` ADD COLUMN `broadcastId` TEXT")
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_broadcastId` ON `messages` (`broadcastId`)")
}

/**
 * 13 → 14: Mehrgeräte – geprüfte Gerätelisten (device_lists), ihre Geräte (devices) und Widerrufe
 * (revoked_devices), wer die eigene Liste schon hat (device_list_shares) und weitere Umschläge einer Nachricht
 * an Geräte desselben Empfängers (receipt_envelopes). Von Hand wie 11 → 12: nur neue, leere Tabellen; bestehende
 * Daten bleiben unberührt. Die Anweisungen entsprechen genau dem, was Room für das Schema 14 anlegt
 * (DeviceListsMigrationTest vergleicht sie mit 14.json).
 */
val MIGRATION_DEVICE_LISTS = Migration(13, 14) { connection ->
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `device_lists` (`accountKey` TEXT NOT NULL, `version` INTEGER NOT NULL, `issuedAt` INTEGER NOT NULL, " +
            "`body` BLOB NOT NULL, `signature` BLOB NOT NULL, `verifiedAt` INTEGER NOT NULL, PRIMARY KEY(`accountKey`))",
    )
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `devices` (`deviceKey` TEXT NOT NULL, `accountKey` TEXT NOT NULL, `kind` INTEGER NOT NULL, " +
            "`flags` INTEGER NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`deviceKey`))",
    )
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_devices_accountKey` ON `devices` (`accountKey`)")
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `revoked_devices` (`accountKey` TEXT NOT NULL, `deviceKey` TEXT NOT NULL, `revokedAt` INTEGER NOT NULL, " +
            "`wasDevice` INTEGER NOT NULL, PRIMARY KEY(`accountKey`, `deviceKey`))",
    )
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_revoked_devices_deviceKey` ON `revoked_devices` (`deviceKey`)")
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `device_list_shares` (`accountKey` TEXT NOT NULL, `sentVersion` INTEGER NOT NULL, `envelopeId` TEXT, " +
            "`ackedVersion` INTEGER NOT NULL, PRIMARY KEY(`accountKey`))",
    )
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `receipt_envelopes` (`envelopeId` TEXT NOT NULL, `messageId` TEXT NOT NULL, `recipientKey` TEXT NOT NULL, " +
            "PRIMARY KEY(`envelopeId`))",
    )
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_receipt_envelopes_messageId` ON `receipt_envelopes` (`messageId`)")
}

/**
 * 14 → 15: Laufzeit und Ende von Umfragen (polls.endsAt und closedAt). Von Hand wie 11 → 12: zwei neue Spalten
 * mit Standardwert, in sich geschlossen (PollEndMigrationTest vergleicht sie mit den Schema-Dateien).
 */
val MIGRATION_POLL_END = Migration(14, 15) { connection ->
    connection.execSQL("ALTER TABLE `polls` ADD COLUMN `endsAt` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `polls` ADD COLUMN `closedAt` INTEGER NOT NULL DEFAULT 0")
}

/**
 * 15 → 16: Schriftgröße von Textstatus (stories.textScale, 1 = automatisch nach Länge). Von Hand wie 11 → 12: eine
 * neue Spalte mit Standardwert, vorhandene Status behalten ihre Größe (StoryTextScaleMigrationTest vergleicht sie mit
 * den Schema-Dateien).
 */
val MIGRATION_STORY_TEXT_SCALE = Migration(15, 16) { connection ->
    connection.execSQL("ALTER TABLE `stories` ADD COLUMN `textScale` REAL NOT NULL DEFAULT 1")
}

/**
 * 16 → 17: Bitte um den Live-Standort – Stand und Ablauf an der Nachricht (messages.requestState und requestUntil).
 * Von Hand wie 14 → 15: zwei neue Spalten mit Standardwert; bestehende Nachrichten sind keine Anfragen. In sich
 * geschlossen, damit sie sich beim Zusammenführen umnummerieren lässt (LocationRequestMigrationTest vergleicht sie mit
 * den Schema-Dateien).
 */
val MIGRATION_LOCATION_REQUESTS = Migration(16, 17) { connection ->
    connection.execSQL("ALTER TABLE `messages` ADD COLUMN `requestState` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `messages` ADD COLUMN `requestUntil` INTEGER NOT NULL DEFAULT 0")
}

/**
 * 17 → 18: Zustellweg für die Nachrichteninfo (receipts.sentPath, startHops, routeVia, routeStations und
 * receipt_envelopes.startHops). Von Hand wie 11 → 12: nur neue Spalten mit Standardwert, in sich geschlossen
 * (DeliveryRouteMigrationTest vergleicht sie mit den Schema-Dateien); vorhandene Nachrichten zeigen keinen Weg.
 */
val MIGRATION_DELIVERY_ROUTE = Migration(17, 18) { connection ->
    connection.execSQL("ALTER TABLE `receipts` ADD COLUMN `sentPath` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `receipts` ADD COLUMN `startHops` INTEGER NOT NULL DEFAULT -1")
    connection.execSQL("ALTER TABLE `receipts` ADD COLUMN `routeVia` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `receipts` ADD COLUMN `routeStations` INTEGER NOT NULL DEFAULT -1")
    connection.execSQL("ALTER TABLE `receipt_envelopes` ADD COLUMN `startHops` INTEGER NOT NULL DEFAULT -1")
}

/**
 * 18 → 19: Mehrgeräte Phase 3 – Gerät eigener Umschläge (envelopes.deviceKey, für Weckruf und Tunnel je Gerät), bekannte
 * Fähigkeiten der Kontakte (contacts.features), Push-Adressen einzelner Geräte (push_endpoints) und Umschläge über das
 * Hauptgerät zu älteren Gegenübern (own_relays). Von Hand wie 13 → 14: neue Spalten mit Standardwert und neue, leere
 * Tabellen; bestehende Daten bleiben unberührt (DeviceSyncMigrationTest vergleicht mit den Schema-Dateien).
 */
val MIGRATION_DEVICE_SYNC = Migration(18, 19) { connection ->
    connection.execSQL("ALTER TABLE `envelopes` ADD COLUMN `deviceKey` TEXT")
    connection.execSQL("ALTER TABLE `contacts` ADD COLUMN `features` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `push_endpoints` (`deviceKey` TEXT NOT NULL, `accountKey` TEXT NOT NULL, `endpoint` TEXT NOT NULL, " +
            "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`deviceKey`))",
    )
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_push_endpoints_accountKey` ON `push_endpoints` (`accountKey`)")
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `own_relays` (`envelopeId` TEXT NOT NULL, `recipientKey` TEXT NOT NULL, `messageId` TEXT, " +
            "`origin` TEXT, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`envelopeId`, `recipientKey`))",
    )
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_own_relays_messageId` ON `own_relays` (`messageId`)")
}

/**
 * 19 → 20: Mehrgeräte Phase 4 – logische Uhren der abgeglichenen Werte (own_clocks), Abgleich-Zustand noch fehlender
 * Nachrichten (own_pending) und das Gerät, das einen eigenen Live-Standort teilt (messages.liveDevice). Von Hand wie
 * 18 → 19: eine neue Spalte ohne Wert und neue, leere Tabellen (OwnStateMigrationTest vergleicht mit den Schema-Dateien).
 * In sich geschlossen, damit sie sich beim Zusammenführen umnummerieren lässt.
 */
val MIGRATION_OWN_STATE = Migration(19, 20) { connection ->
    connection.execSQL("ALTER TABLE `messages` ADD COLUMN `liveDevice` TEXT")
    connection.execSQL("CREATE TABLE IF NOT EXISTS `own_clocks` (`item` TEXT NOT NULL, `at` INTEGER NOT NULL, PRIMARY KEY(`item`))")
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `own_pending` (`messageId` TEXT NOT NULL, `kind` INTEGER NOT NULL, `recipient` TEXT NOT NULL, " +
            "`at` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`messageId`, `kind`, `recipient`))",
    )
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_own_pending_createdAt` ON `own_pending` (`createdAt`)")
}

/**
 * 20 → 21: Mehrgeräte Phase 7 – Zustellschlüssel der Pseudonyme je eigenem Gerät (pseudonym_devices), damit anonyme Gruppen
 * auf allen eigenen Geräten laufen. Von Hand wie 19 → 20: nur eine neue, leere Tabelle; bestehende Daten bleiben unberührt
 * (PseudonymDevicesMigrationTest vergleicht mit den Schema-Dateien). In sich geschlossen, damit sie sich beim
 * Zusammenführen umnummerieren lässt.
 */
val MIGRATION_PSEUDONYM_DEVICES = Migration(20, 21) { connection ->
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `pseudonym_devices` (`pseudonym` TEXT NOT NULL, `deliveryKey` TEXT NOT NULL, `deviceKey` TEXT NOT NULL, " +
            "`sealedPrivateKey` BLOB, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`pseudonym`, `deliveryKey`))",
    )
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_pseudonym_devices_deliveryKey` ON `pseudonym_devices` (`deliveryKey`)")
}

/**
 * 21 → 22: Netze über eine Bridge (Plan „MeshUp-Bridges“ §5.5) – gekoppelte Bridges (bridges), ihre Logins (net_logins) und
 * Kontakte in den Netzen (ext_contacts); Netz-Chats in conversations (network, bridgeKey, remoteChatId, netKind, parentId,
 * capabilities, ConversationType.NETWORK), Sendungen über die Bridge in messages (netTxn mit Index, netError) und Status
 * aus Netzen (stories.network). Von Hand wie 18 → 19: neue, leere Tabellen und neue Spalten ohne Wert; bestehende Daten
 * bleiben unberührt (NetworksMigrationTest vergleicht mit den Schema-Dateien). In sich geschlossen, damit sie sich beim
 * Zusammenführen umnummerieren lässt.
 */
val MIGRATION_NETWORKS = Migration(21, 22) { connection ->
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `bridges` (`key` TEXT NOT NULL, `name` TEXT NOT NULL, `addresses` TEXT NOT NULL, `ownerAccount` TEXT NOT NULL, " +
            "`remoteOwner` TEXT NOT NULL, `pairedAt` INTEGER NOT NULL, `version` TEXT NOT NULL, `gateway` TEXT NOT NULL, `upstream` TEXT NOT NULL, `sourceUrl` TEXT NOT NULL, " +
            "`networks` TEXT NOT NULL, `features` TEXT NOT NULL, `connected` INTEGER NOT NULL, `lastSeen` INTEGER NOT NULL, `pairError` TEXT, " +
            "`createdAt` INTEGER NOT NULL, PRIMARY KEY(`key`))",
    )
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `net_logins` (`bridgeKey` TEXT NOT NULL, `loginId` TEXT NOT NULL, `network` TEXT NOT NULL, `remoteName` TEXT, " +
            "`remoteProfile` TEXT, `state` TEXT NOT NULL, `stateError` TEXT, `stateMessage` TEXT, `phoneLastSeen` INTEGER NOT NULL, " +
            "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`bridgeKey`, `loginId`))",
    )
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `ext_contacts` (`id` TEXT NOT NULL, `bridgeKey` TEXT NOT NULL, `network` TEXT NOT NULL, `remoteUserId` TEXT NOT NULL, " +
            "`name` TEXT, `avatar` TEXT, `identifiers` TEXT NOT NULL, `isBot` INTEGER NOT NULL, `linkedContactKey` TEXT, `updatedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`id`))",
    )
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_ext_contacts_bridgeKey` ON `ext_contacts` (`bridgeKey`)")
    for (column in listOf("network", "bridgeKey", "remoteChatId", "netKind", "parentId", "capabilities")) {
        connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `$column` TEXT")
    }
    connection.execSQL("ALTER TABLE `messages` ADD COLUMN `netTxn` TEXT")
    connection.execSQL("ALTER TABLE `messages` ADD COLUMN `netError` TEXT")
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_netTxn` ON `messages` (`netTxn`)")
    connection.execSQL("ALTER TABLE `stories` ADD COLUMN `network` TEXT")
}

/**
 * 22 → 23: Kontakte in Netzen (Plan „MeshUp-Bridges“ P5) – geholtes Profilbild (ext_contacts.avatarPath) und die Info laut
 * Netz: About samt Datum, bestätigter Unternehmensname, zuletzt online, Zeit der Abfrage; dazu „im Netz archiviert“
 * (conversations.netArchived). Nur neue Spalten (NetInfoMigrationTest vergleicht mit den Schema-Dateien); in sich
 * geschlossen, damit sie sich beim Zusammenführen umnummerieren lässt.
 */
val MIGRATION_NET_INFO = Migration(22, 23) { connection ->
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `netArchived` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `ext_contacts` ADD COLUMN `avatarPath` TEXT")
    connection.execSQL("ALTER TABLE `ext_contacts` ADD COLUMN `about` TEXT")
    connection.execSQL("ALTER TABLE `ext_contacts` ADD COLUMN `aboutAt` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `ext_contacts` ADD COLUMN `business` TEXT")
    connection.execSQL("ALTER TABLE `ext_contacts` ADD COLUMN `lastSeen` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `ext_contacts` ADD COLUMN `infoAt` INTEGER NOT NULL DEFAULT 0")
}

/**
 * 23 → 24: Status in beide Richtungen über eine Bridge (Plan „MeshUp-Bridges“ P6) – Status-Chat und Ereignis-ID der
 * Bridge an Status aus dem Netz und an eigenen, die auch dorthin gingen (stories.netChatId, netEventId). Nur neue
 * Spalten (NetStoriesMigrationTest vergleicht mit den Schema-Dateien); in sich geschlossen, damit sie sich beim
 * Zusammenführen umnummerieren lässt.
 */
val MIGRATION_NET_STORIES = Migration(23, 24) { connection ->
    connection.execSQL("ALTER TABLE `stories` ADD COLUMN `netChatId` TEXT")
    connection.execSQL("ALTER TABLE `stories` ADD COLUMN `netEventId` TEXT")
}

/**
 * 24 → 25: Chat-Zustand aus dem Netz (Bridge-Link 1.6) – Login eines Netz-Chats (conversations.netLogin, etwa für „In
 * WhatsApp gepostet · Nummer“ bei zwei eigenen Logins) und der zuletzt gemeldete Favoriten-Stand im Netz (netFavorite).
 * „Im Netz als ungelesen markiert“ braucht keine Spalte (Zähler wie „Als ungelesen markieren“). Nur neue Spalten
 * (NetChatStateMigrationTest vergleicht mit den Schema-Dateien); in sich geschlossen, damit sie sich beim Zusammenführen
 * umnummerieren lässt.
 */
val MIGRATION_NET_CHAT_STATE = Migration(24, 25) { connection ->
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `netLogin` TEXT")
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `netFavorite` INTEGER NOT NULL DEFAULT 0")
}

/**
 * 25 → 26: Netz-Gruppen – seit wann ein Mitglied zählt (group_members.joinedAt), damit die Haken einer eigenen Nachricht
 * wie bei WhatsApp erst blau werden, wenn alle gelesen haben, die beim Senden schon dabei waren. Nur eine neue Spalte
 * (NetMemberJoinedMigrationTest vergleicht mit den Schema-Dateien); in sich geschlossen, damit sie sich beim
 * Zusammenführen umnummerieren lässt.
 */
val MIGRATION_NET_MEMBER_JOINED = Migration(25, 26) { connection ->
    connection.execSQL("ALTER TABLE `group_members` ADD COLUMN `joinedAt` INTEGER NOT NULL DEFAULT 0")
}

/**
 * 26 → 27: Eigene Status über alle eigenen Nummern eines Netzes (story_net_links) – je Status-Chat die Kennung der Sendung
 * und die Ereignis-ID der Bridge. Eine neue Tabelle; die bisherigen Verknüpfungen (eigene MeshUp-Status, die schon ins Netz
 * gingen: stories.netChatId ohne network) kommen als erste Zeile mit, ihre Kennung war die Status-ID
 * (StoryNetLinksMigrationTest vergleicht mit den Schema-Dateien). In sich geschlossen, damit sie sich beim Zusammenführen
 * umnummerieren lässt.
 */
val MIGRATION_STORY_NET_LINKS = Migration(26, 27) { connection ->
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `story_net_links` (`storyId` TEXT NOT NULL, `netChatId` TEXT NOT NULL, `txn` TEXT NOT NULL, " +
            "`netEventId` TEXT, PRIMARY KEY(`storyId`, `netChatId`))",
    )
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_story_net_links_netEventId` ON `story_net_links` (`netEventId`)")
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_story_net_links_txn` ON `story_net_links` (`txn`)")
    connection.execSQL(
        "INSERT OR IGNORE INTO `story_net_links` (`storyId`, `netChatId`, `txn`, `netEventId`) " +
            "SELECT `id`, `netChatId`, `id`, `netEventId` FROM `stories` WHERE `network` IS NULL AND `netChatId` IS NOT NULL",
    )
}

/**
 * 27 → 28: Linkvorschau an Status (stories.linkUrl, linkTitle, linkDescription, linkImagePath) wie an Nachrichten. Nur neue
 * Spalten (StoryLinksMigrationTest vergleicht mit den Schema-Dateien); in sich geschlossen, damit sie sich beim
 * Zusammenführen umnummerieren lässt.
 */
val MIGRATION_STORY_LINKS = Migration(27, 28) { connection ->
    connection.execSQL("ALTER TABLE `stories` ADD COLUMN `linkUrl` TEXT")
    connection.execSQL("ALTER TABLE `stories` ADD COLUMN `linkTitle` TEXT")
    connection.execSQL("ALTER TABLE `stories` ADD COLUMN `linkDescription` TEXT")
    connection.execSQL("ALTER TABLE `stories` ADD COLUMN `linkImagePath` TEXT")
}

/**
 * 28 → 29: Videonotizen (messages.videoNote) – rundes Video im Chat. Nur eine neue Spalte (VideoNoteMigrationTest vergleicht
 * mit den Schema-Dateien); in sich geschlossen, damit sie sich beim Zusammenführen umnummerieren lässt.
 */
val MIGRATION_VIDEO_NOTES = Migration(28, 29) { connection ->
    connection.execSQL("ALTER TABLE `messages` ADD COLUMN `videoNote` INTEGER NOT NULL DEFAULT 0")
}

/**
 * 29 → 30: Erwähnungen in Gruppen – messages.mentions (Bereiche als JSON) und mentionsMe (ich bin gemeint, mit Index je Chat
 * für das „@“ in der Chatliste), conversations.draftMentions (im Entwurf) und scheduled_messages.mentions (geplant). Nur
 * neue Spalten und ein Index (MentionsMigrationTest vergleicht mit den Schema-Dateien); in sich geschlossen, damit sie sich
 * beim Zusammenführen umnummerieren lässt.
 */
val MIGRATION_MENTIONS = Migration(29, 30) { connection ->
    connection.execSQL("ALTER TABLE `messages` ADD COLUMN `mentions` TEXT")
    connection.execSQL("ALTER TABLE `messages` ADD COLUMN `mentionsMe` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_conversationId_mentionsMe` ON `messages` (`conversationId`, `mentionsMe`)")
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `draftMentions` TEXT")
    connection.execSQL("ALTER TABLE `scheduled_messages` ADD COLUMN `mentions` TEXT")
}

/**
 * 30 → 31: Netz-Gruppen – Zahl der Mitglieder laut Bridge (conversations.netMemberCount, NetChat.memberCount seit
 * Bridge-Link 1.14), große Gruppen kommen mit gekürzter Liste. Nur eine neue Spalte (NetMemberCountMigrationTest vergleicht
 * mit den Schema-Dateien); in sich geschlossen, damit sie sich beim Zusammenführen umnummerieren lässt.
 */
val MIGRATION_NET_MEMBER_COUNT = Migration(30, 31) { connection ->
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `netMemberCount` INTEGER NOT NULL DEFAULT 0")
}

/**
 * 31 → 32: Status, die der Verfasser nicht speichern oder weiterleiten lassen möchte (stories.noSave, Payload.Story.noSave).
 * Nur eine neue Spalte, vorhandene Status bleiben erlaubt (StoryNoSaveMigrationTest vergleicht mit den Schema-Dateien).
 */
val MIGRATION_STORY_NO_SAVE = Migration(31, 32) { connection ->
    connection.execSQL("ALTER TABLE `stories` ADD COLUMN `noSave` INTEGER NOT NULL DEFAULT 0")
}

/** 32 → 33: Erwähnungen in Status (stories.mentions, Payload.Story.mentions) – nur eine neue Spalte. */
val MIGRATION_STORY_MENTIONS = Migration(32, 33) { connection ->
    connection.execSQL("ALTER TABLE `stories` ADD COLUMN `mentions` TEXT")
}

/**
 * 33 → 34: GIFs als Video (messages.gif, FileOffer.gif) – im Chat stumm in Schleife. Nur eine neue Spalte (GifMigrationTest
 * vergleicht mit den Schema-Dateien); in sich geschlossen, damit sie sich beim Zusammenführen umnummerieren lässt.
 */
val MIGRATION_GIF = Migration(33, 34) { connection ->
    connection.execSQL("ALTER TABLE `messages` ADD COLUMN `gif` INTEGER NOT NULL DEFAULT 0")
}

/**
 * 34 → 35: Mesh-Nodes der Gegenüber (peer_nodes) – damit Kontakte mit verschiedenen Nodes einander erreichen (mesh.NodeHints).
 * Nur eine neue, leere Tabelle (PeerNodesMigrationTest vergleicht mit den Schema-Dateien); in sich geschlossen, damit sie sich
 * beim Zusammenführen umnummerieren lässt.
 */
val MIGRATION_PEER_NODES = Migration(34, 35) { connection ->
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `peer_nodes` (`key` TEXT NOT NULL, `nodes` TEXT NOT NULL, `source` INTEGER NOT NULL, " +
            "`version` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`key`))",
    )
}

/**
 * 35 → 36: Indizes nach Messungen mit 200 000 Nachrichten. messages: (conversationId, read, timestamp) für Ungelesenes je Chat
 * (Zähler, Benachrichtigung, Lesen, „@“ der Chatliste – ersetzt (conversationId, mentionsMe)), expiresAt (Selbstlöschen alle
 * 30 s), liveUntil (Live-Standorte) und fileId (Verweise auf Dateien); senderKey fällt weg (keine Abfrage nutzt ihn). envelopes:
 * abdeckende Indizes, damit die häufigen Abfragen die großen Daten nicht mitlesen (expiresAt wird Teil des Inventar-Index). Nur
 * Index-Anweisungen, keine Daten (IndexesMigrationTest vergleicht mit den Schema-Dateien); in sich geschlossen, damit sie sich
 * beim Zusammenführen umnummerieren lässt.
 */
val MIGRATION_INDEXES = Migration(35, 36) { connection ->
    connection.execSQL("DROP INDEX IF EXISTS `index_messages_senderKey`")
    connection.execSQL("DROP INDEX IF EXISTS `index_messages_conversationId_mentionsMe`")
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_conversationId_read_timestamp` ON `messages` (`conversationId`, `read`, `timestamp`)")
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_expiresAt` ON `messages` (`expiresAt`)")
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_liveUntil` ON `messages` (`liveUntil`)")
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_fileId` ON `messages` (`fileId`)")
    connection.execSQL("DROP INDEX IF EXISTS `index_envelopes_expiresAt`")
    connection.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_envelopes_expiresAt_createdAt_id_tag_receivedFrom_own` ON `envelopes` " +
            "(`expiresAt`, `createdAt`, `id`, `tag`, `receivedFrom`, `own`)",
    )
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_envelopes_own_storedAt_size` ON `envelopes` (`own`, `storedAt`, `size`)")
    connection.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_envelopes_own_recipientKey_deviceKey_messageId_storedAt_createdAt_expiresAt_transmitted` " +
            "ON `envelopes` (`own`, `recipientKey`, `deviceKey`, `messageId`, `storedAt`, `createdAt`, `expiresAt`, `transmitted`)",
    )
}

/**
 * 36 → 37: Vertrauensdaten signierter Gruppenstände (group_trust, groups.GroupTrust): Gründer und Zufall der Gruppen-ID,
 * Ernennungen der Admins, wer den geltenden Stand gesetzt hat. Nur eine neue, leere Tabelle (GroupTrustMigrationTest vergleicht
 * mit den Schema-Dateien).
 */
val MIGRATION_GROUP_TRUST = Migration(36, 37) { connection ->
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `group_trust` (`groupId` TEXT NOT NULL, `data` BLOB NOT NULL, `updatedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`groupId`))",
    )
}

/**
 * 37 → 38: Geplante Fotos, Videos und Dateien (scheduled_messages.media – data.ScheduledMedia als JSON, die Kopien liegen in
 * filesDir/scheduled). Nur eine neue Spalte, bestehende geplante Nachrichten bleiben Text (ScheduledMediaMigrationTest
 * vergleicht mit den Schema-Dateien).
 */
val MIGRATION_SCHEDULED_MEDIA = Migration(37, 38) { connection ->
    connection.execSQL("ALTER TABLE `scheduled_messages` ADD COLUMN `media` TEXT")
}

// ---------------------------------------------------------------- Chats sperren, Hintergrund je Chat
// In sich geschlossener Block (ChatLockMigrationTest liest die Versionen aus der Migration selbst).

/**
 * 38 → 39: Chats sperren und Hintergrund je Chat – conversations.locked (data.ChatLocks, Standard: nicht gesperrt) und die neue,
 * leere Tabelle chat_wallpapers (data.ChatWallpapers). Nur eine neue Spalte und eine neue Tabelle, keine Daten
 * (ChatLockMigrationTest vergleicht mit den Schema-Dateien).
 */
val MIGRATION_CHAT_LOCK = Migration(38, 39) { connection ->
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `locked` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `chat_wallpapers` (`conversationId` TEXT NOT NULL, `image` TEXT, `color` INTEGER, " +
            "`pattern` INTEGER NOT NULL, `dim` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`conversationId`))",
    )
}

/**
 * 39 → 40: Postfach auf dem Mesh-Node (mesh.Mailbox). envelopes.mailbox (eigene
 * Umschläge im Postfach eines Nodes abgelegt, mesh.MailboxState) – samt der ID auch im abdeckenden Index der wartenden Geräte,
 * damit „wartet noch“ und „was ins Postfach darf“ die großen Daten nicht lesen –, peer_nodes.mailboxes (Postfächer der Gegenüber samt Ablage-Token).
 * Nur neue Spalten mit Standardwert und ein ersetzter Index (MailboxMigrationTest vergleicht mit den Schema-Dateien); in sich
 * geschlossen, damit sie sich beim Zusammenführen umnummerieren lässt.
 */
val MIGRATION_MAILBOX = Migration(39, 40) { connection ->
    connection.execSQL("ALTER TABLE `envelopes` ADD COLUMN `mailbox` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `peer_nodes` ADD COLUMN `mailboxes` TEXT")
    connection.execSQL("DROP INDEX IF EXISTS `index_envelopes_own_recipientKey_deviceKey_messageId_storedAt_createdAt_expiresAt_transmitted`")
    connection.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_envelopes_own_recipientKey_deviceKey_messageId_storedAt_createdAt_expiresAt_transmitted_mailbox_id` " +
            "ON `envelopes` (`own`, `recipientKey`, `deviceKey`, `messageId`, `storedAt`, `createdAt`, `expiresAt`, `transmitted`, `mailbox`, `id`)",
    )
}

/**
 * 40 → 41: Sticker – an der Nachricht ihre Angaben (messages.sticker, data.Stickers als JSON) und die Sticker auf diesem Gerät
 * (stickers: Favoriten, zuletzt benutzt; sticker_packs und sticker_pack_items: eigene Pakete, siehe data.StickerStore). Eine
 * neue Spalte ohne Wert und neue, leere Tabellen; in sich geschlossen, damit sie sich beim Zusammenführen umnummerieren lässt
 * (StickerMigrationTest vergleicht mit den Schema-Dateien).
 */
val MIGRATION_STICKERS = Migration(40, 41) { connection ->
    connection.execSQL("ALTER TABLE `messages` ADD COLUMN `sticker` TEXT")
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `stickers` (`id` TEXT NOT NULL, `mime` TEXT NOT NULL, `width` INTEGER NOT NULL, `height` INTEGER NOT NULL, " +
            "`size` INTEGER NOT NULL, `animated` INTEGER NOT NULL DEFAULT 0, `emoji` TEXT, `favoriteAt` INTEGER NOT NULL DEFAULT 0, " +
            "`usedAt` INTEGER NOT NULL DEFAULT 0, `addedAt` INTEGER NOT NULL, `packId` TEXT, `packName` TEXT, `publisher` TEXT, PRIMARY KEY(`id`))",
    )
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_stickers_usedAt` ON `stickers` (`usedAt`)")
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_stickers_favoriteAt` ON `stickers` (`favoriteAt`)")
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `sticker_packs` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `publisher` TEXT, " +
            "`position` INTEGER NOT NULL DEFAULT 0, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    )
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `sticker_pack_items` (`packId` TEXT NOT NULL, `stickerId` TEXT NOT NULL, " +
            "`position` INTEGER NOT NULL DEFAULT 0, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`packId`, `stickerId`))",
    )
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_sticker_pack_items_stickerId` ON `sticker_pack_items` (`stickerId`)")
}

/**
 * 41 → 42: Threads wie Matrix m.thread (data.Threads) – an der Nachricht die Wurzel ihres Threads (messages.threadRootId, null =
 * Haupt-Timeline) und ob ihr Zitat nur der Rückfall für Geräte ohne Threads ist (messages.replyFallback), dazu der Index für
 * Haupt-Timeline, Thread und die Zusammenfassungen je Wurzel; geplante Nachrichten im Thread (scheduled_messages.threadRootId).
 * Nur neue Spalten mit bzw. ohne Standardwert und ein neuer Index; in sich geschlossen, damit sie sich beim Zusammenführen
 * umnummerieren lässt (ThreadsMigrationTest vergleicht mit den Schema-Dateien).
 */
val MIGRATION_THREADS = Migration(41, 42) { connection ->
    connection.execSQL("ALTER TABLE `messages` ADD COLUMN `threadRootId` TEXT")
    connection.execSQL("ALTER TABLE `messages` ADD COLUMN `replyFallback` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_messages_conversationId_threadRootId_timestamp` ON `messages` (`conversationId`, `threadRootId`, `timestamp`)",
    )
    connection.execSQL("ALTER TABLE `scheduled_messages` ADD COLUMN `threadRootId` TEXT")
}

/**
 * 42 → 43: aus der Anrufliste gelöschte Anrufe (call_deletions, CallDeletionEntity), damit sie kein Abgleich und kein Verlauf
 * einer Bridge zurückbringt. Nur eine neue Tabelle; in sich geschlossen, damit sie sich beim Zusammenführen umnummerieren lässt
 * (CallDeletionsMigrationTest vergleicht mit den Schema-Dateien).
 */
val MIGRATION_CALL_DELETIONS = Migration(42, 43) { connection ->
    connection.execSQL("CREATE TABLE IF NOT EXISTS `call_deletions` (`id` TEXT NOT NULL, `at` INTEGER NOT NULL, PRIMARY KEY(`id`))")
}

/**
 * 43 → 44: eigene Emoji der Netze (data.CustomEmojis) – an der Nachricht die Bereiche samt Bild (messages.emojis, JSON), an der
 * Reaktion das Bild (reactions.emojiImage). Nur zwei neue Spalten ohne Wert; in sich geschlossen, damit sie sich beim
 * Zusammenführen umnummerieren lässt (CustomEmojiMigrationTest vergleicht mit den Schema-Dateien).
 */
val MIGRATION_CUSTOM_EMOJI = Migration(43, 44) { connection ->
    connection.execSQL("ALTER TABLE `messages` ADD COLUMN `emojis` TEXT")
    connection.execSQL("ALTER TABLE `reactions` ADD COLUMN `emojiImage` TEXT")
}

/**
 * 44 → 45: Lesestand je Mitglied in Matrix-Gruppen (net_read_marks, NetReadMarkEntity) für die Profilbilder an der Nachricht
 * wie bei Element. Nur eine neue Tabelle; in sich geschlossen, damit sie sich beim Zusammenführen umnummerieren lässt
 * (NetReadMarksMigrationTest vergleicht mit den Schema-Dateien).
 */
val MIGRATION_NET_READ_MARKS = Migration(44, 45) { connection ->
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `net_read_marks` (`conversationId` TEXT NOT NULL, `readerKey` TEXT NOT NULL, `messageId` TEXT NOT NULL, " +
            "`messageTime` INTEGER NOT NULL, `readAt` INTEGER NOT NULL, PRIMARY KEY(`conversationId`, `readerKey`))",
    )
}

/**
 * 45 → 46: Netz-Einzelchats – Kontakt im Netz blockiert (conversations.netBlocked, NetChat.blocked seit Bridge-Link 1.21
 * block.v1). Nur eine neue Spalte; in sich geschlossen, damit sie sich beim Zusammenführen umnummerieren lässt
 * (NetBlockedMigrationTest vergleicht mit den Schema-Dateien).
 */
val MIGRATION_NET_BLOCKED = Migration(45, 46) { connection ->
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `netBlocked` INTEGER NOT NULL DEFAULT 0")
}

/**
 * 46 → 47: Chats archivieren (conversations.archived, wie bei WhatsApp). Nur eine neue Spalte; in sich geschlossen, damit sie
 * sich beim Zusammenführen umnummerieren lässt (ArchivedMigrationTest vergleicht mit den Schema-Dateien).
 */
val MIGRATION_ARCHIVED = Migration(46, 47) { connection ->
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `archived` INTEGER NOT NULL DEFAULT 0")
}

/**
 * 47 → 48: Eigene Listen der Chatliste (chat_lists, chat_list_members – data.ChatLists, wie „Neue Liste“ bei WhatsApp). Nur zwei
 * neue Tabellen und ein Index; in sich geschlossen, damit sie sich beim Zusammenführen umnummerieren lässt (ChatListsMigrationTest
 * vergleicht mit den Schema-Dateien).
 */
val MIGRATION_CHAT_LISTS = Migration(47, 48) { connection ->
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `chat_lists` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `emoji` TEXT, `color` TEXT NOT NULL, " +
            "`position` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `deleted` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
    )
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `chat_list_members` (`listId` TEXT NOT NULL, `conversationId` TEXT NOT NULL, `addedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`listId`, `conversationId`))",
    )
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_list_members_conversationId` ON `chat_list_members` (`conversationId`)")
}

/**
 * 48 → 49: Communitys (NetChat seit community.v1, networks.NetCommunity) – conversations.netAnnounce (nur Admins senden),
 * netLocked (nur Admins ändern die Gruppeninfo), netDefaultSub (Ankündigungsgruppe), netSelfAdmin (ich bin Admin) und
 * netTopic (Beschreibung). Nur neue Spalten; in sich geschlossen, damit sie sich beim Zusammenführen umnummerieren lässt
 * (CommunitiesMigrationTest vergleicht mit den Schema-Dateien).
 */
val MIGRATION_COMMUNITIES = Migration(48, 49) { connection ->
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `netAnnounce` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `netLocked` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `netDefaultSub` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `netSelfAdmin` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `netTopic` TEXT")
}

/**
 * 49 → 50: MeshUp-Communitys (docs/communities-meshup.md) – conversations.description (Beschreibung von MeshUp-Gruppen und
 * -Communitys), conversations.announce (nur Admins senden) und die Tabelle community_groups (Gruppen laut Community-Stand). Eine
 * Community ist ein Eintrag in conversations mit type 4 – dafür braucht es keine Spalte. In sich geschlossen, damit sie sich beim
 * Zusammenführen umnummerieren lässt (MeshCommunitiesMigrationTest vergleicht mit den Schema-Dateien).
 */
val MIGRATION_MESH_COMMUNITIES = Migration(49, 50) { connection ->
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `description` TEXT")
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `announce` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `community_groups` (`communityId` TEXT NOT NULL, `groupId` TEXT NOT NULL, `name` TEXT NOT NULL, " +
            "`admins` TEXT NOT NULL, `members` INTEGER NOT NULL, `announcement` INTEGER NOT NULL, `position` INTEGER NOT NULL, " +
            "PRIMARY KEY(`communityId`, `groupId`))",
    )
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_community_groups_groupId` ON `community_groups` (`groupId`)")
}

/**
 * 50 → 51: Schreibrechte in Netz-Chats (NetChat seit readonly.v1, Bridge-Link 1.25, networks.NetWriteAccess) –
 * conversations.netReadOnly (darf ich hier schreiben? null = unbekannt), netSendRole (wer darf), netSendLevel und netOwnLevel
 * (Matrix: nötige und eigene Stufe). Nur neue Spalten ohne Vorgabe (null); in sich geschlossen, damit sie sich beim
 * Zusammenführen umnummerieren lässt (NetReadOnlyMigrationTest vergleicht mit den Schema-Dateien).
 */
val MIGRATION_NET_READ_ONLY = Migration(50, 51) { connection ->
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `netReadOnly` INTEGER")
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `netSendRole` TEXT")
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `netSendLevel` INTEGER")
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `netOwnLevel` INTEGER")
}

/**
 * 51 → 52: Rollen in Netz-Communitys (docs/communities.md „Rollen“, Bridge-Link 1.26) – group_members.moderator: Matrix-Moderator
 * (Stufe 50 bis unter 100); admin bleibt dabei an, damit alles Übrige einen Moderator wie bisher wie einen Admin behandelt. In
 * sich geschlossen, damit sie sich beim Zusammenführen umnummerieren lässt (MemberRolesMigrationTest vergleicht mit den
 * Schema-Dateien).
 */
val MIGRATION_MEMBER_ROLES = Migration(51, 52) { connection ->
    connection.execSQL("ALTER TABLE `group_members` ADD COLUMN `moderator` INTEGER NOT NULL DEFAULT 0")
}

/**
 * 52 → 53: Einladungen zu Communitys (docs/communities-meshup.md „Einladungen“, data.CommunityInvites) – die Tabelle
 * community_invites (eingehende und ausgehende MeshUp-Einladungen, eingehende in Matrix-Spaces über die Bridge) samt Index. In
 * sich geschlossen, damit sie sich beim Zusammenführen umnummerieren lässt (CommunityInvitesMigrationTest vergleicht mit den
 * Schema-Dateien).
 */
val MIGRATION_COMMUNITY_INVITES = Migration(52, 53) { connection ->
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `community_invites` (`id` TEXT NOT NULL, `communityId` TEXT NOT NULL, `outgoing` INTEGER NOT NULL, " +
            "`peerKey` TEXT NOT NULL, `peerName` TEXT NOT NULL, `name` TEXT NOT NULL, `description` TEXT, `avatarPath` TEXT, " +
            "`members` INTEGER NOT NULL, `announcement` TEXT, `secret` TEXT, `network` TEXT, `bridgeKey` TEXT, `remoteChatId` TEXT, " +
            "`avatarUri` TEXT, `state` INTEGER NOT NULL, `sentAt` INTEGER NOT NULL, `until` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`id`))",
    )
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_community_invites_communityId` ON `community_invites` (`communityId`)")
}

/**
 * 53 → 54: WhatsApp-Erweiterungen aus Bridge-Link 1.28 – messages.netInvite (Einladung in eine Gruppe als Karte, JSON;
 * networks.NetGroupInvites), messages.netViewOnceElsewhere (Einmal-Ansicht, die nur am Handy aufgeht) und
 * conversations.netThreadReplies (in Threads trotz readOnly antworten, Kommentare in Ankündigungsgruppen;
 * networks.NetWriteAccess). Nur neue Spalten; in sich geschlossen, damit sie sich beim Zusammenführen umnummerieren lässt
 * (NetWaExtrasMigrationTest vergleicht mit den Schema-Dateien).
 */
val MIGRATION_NET_WA_EXTRAS = Migration(53, 54) { connection ->
    connection.execSQL("ALTER TABLE `messages` ADD COLUMN `netInvite` TEXT")
    connection.execSQL("ALTER TABLE `messages` ADD COLUMN `netViewOnceElsewhere` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `netThreadReplies` INTEGER NOT NULL DEFAULT 0")
}

/**
 * 54 → 55: Lücken bei Communitys (docs/communities-meshup.md „Löschen“, „Bilder der Gruppen“) – community_groups.avatarHash und
 * avatarPath: Vorschaubilder der Gruppen einer MeshUp-Community für Mitglieder, die nicht darin sind. Aufgelöste Communitys
 * brauchen keine Spalte (conversations.active = 0 bei type 4). Nur neue Spalten ohne Vorgabe (null); in sich geschlossen, damit
 * sie sich beim Zusammenführen umnummerieren lässt (CommunityGapsMigrationTest vergleicht mit den Schema-Dateien).
 */
val MIGRATION_COMMUNITY_GAPS = Migration(54, 55) { connection ->
    connection.execSQL("ALTER TABLE `community_groups` ADD COLUMN `avatarHash` TEXT")
    connection.execSQL("ALTER TABLE `community_groups` ADD COLUMN `avatarPath` TEXT")
}

/**
 * 55 → 56: Gruppenanrufe ein/aus (Format 3 des Gruppenstands, Payload.GroupUpdate.calls) – conversations.callsOff. Bestehende
 * MeshUp-Gruppen, in denen nur Admins senden (Ankündigungsgruppen), bekommen Anrufe aus – wie neue; das gilt auf jedem Gerät
 * gleich, weil announce dort überall gleich steht. In sich geschlossen, damit sie sich beim Zusammenführen umnummerieren lässt
 * (GroupCallsOffMigrationTest vergleicht mit den Schema-Dateien).
 */
val MIGRATION_GROUP_CALLS_OFF = Migration(55, 56) { connection ->
    connection.execSQL("ALTER TABLE `conversations` ADD COLUMN `callsOff` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("UPDATE `conversations` SET `callsOff` = 1 WHERE `type` = 1 AND `announce` = 1")
}

/**
 * 56 → 57: Feed (docs/feeds.md, data.FeedRepository) – die Tabellen feed_posts (Beiträge, Kommentare, geteilte Beiträge samt
 * Fotos, Video, Signatur, Erwähnungen, Hashtags), feed_likes (Reaktionen auf eigene Beiträge) und feed_people (wem ich folge, wer
 * mir folgt, Ausgeblendete, offene Anfragen) samt Indizes. Die Zwischenschritte aus der Entwicklung im Branch sind hier
 * zusammengefasst. In sich geschlossen, damit sie sich beim Zusammenführen umnummerieren lässt (FeedMigrationTest vergleicht mit
 * den Schema-Dateien).
 */
val MIGRATION_FEEDS = Migration(56, 57) { connection ->
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `feed_posts` (`authorKey` TEXT NOT NULL, `id` TEXT NOT NULL, `authorName` TEXT, " +
            "`at` INTEGER NOT NULL, `receivedAt` INTEGER NOT NULL, `text` TEXT, `mediaPath` TEXT, " +
            "`width` INTEGER NOT NULL DEFAULT 0, `height` INTEGER NOT NULL DEFAULT 0, `linkUrl` TEXT, `linkTitle` TEXT, " +
            "`linkDescription` TEXT, `linkImagePath` TEXT, `replyAuthor` TEXT, `replyId` TEXT, `boostAuthor` TEXT, `boostId` TEXT, " +
            "`boostName` TEXT, `boostAt` INTEGER NOT NULL DEFAULT 0, `via` TEXT, `likes` INTEGER NOT NULL DEFAULT 0, " +
            "`replies` INTEGER NOT NULL DEFAULT 0, `statsAt` INTEGER NOT NULL DEFAULT 0, `liked` INTEGER NOT NULL DEFAULT 0, " +
            "`likedAt` INTEGER NOT NULL DEFAULT 0, `moreMedia` TEXT, `reactions` TEXT, `myReaction` TEXT, `fileId` TEXT, " +
            "`durationMs` INTEGER NOT NULL DEFAULT 0, `quoteAuthor` TEXT, `quoteId` TEXT, `sentAt` INTEGER NOT NULL DEFAULT 0, " +
            "`auth` BLOB, `editedAt` INTEGER NOT NULL DEFAULT 0, `mentions` TEXT, `tags` TEXT, `comment` TEXT, " +
            "PRIMARY KEY(`authorKey`, `id`))",
    )
    connection.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_feed_posts_at` ON `feed_posts` (`at`)",
    )
    connection.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_feed_posts_replyAuthor_replyId` ON `feed_posts` (`replyAuthor`, `replyId`)",
    )
    connection.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_feed_posts_boostAuthor_boostId` ON `feed_posts` (`boostAuthor`, `boostId`)",
    )
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `feed_likes` (`postId` TEXT NOT NULL, `likerKey` TEXT NOT NULL, `liked` INTEGER NOT NULL, " +
            "`at` INTEGER NOT NULL, `emoji` TEXT NOT NULL, PRIMARY KEY(`postId`, `likerKey`))",
    )
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `feed_people` (`key` TEXT NOT NULL, `following` INTEGER NOT NULL DEFAULT 0, " +
            "`followingAt` INTEGER NOT NULL DEFAULT 0, `follower` INTEGER NOT NULL DEFAULT 0, " +
            "`followerAt` INTEGER NOT NULL DEFAULT 0, `muted` INTEGER NOT NULL DEFAULT 0, `requestAt` INTEGER NOT NULL DEFAULT 0, " +
            "PRIMARY KEY(`key`))",
    )
}

/**
 * Feed, zweiter Teil (docs/feeds.md): Umfragen (Spalten an feed_posts, Stimmen in feed_votes), „Fotos in hoher Qualität“
 * (feed_posts.photoFiles) und geplante Beiträge als Tabelle (feed_scheduled – vorher die Datei „feed-scheduled“, die
 * data.FeedRepository beim ersten Start übernimmt). In sich geschlossen (FeedExtrasMigrationTest vergleicht mit den
 * Schema-Dateien).
 */
val MIGRATION_FEED_EXTRAS = Migration(57, 58) { connection ->
    connection.execSQL("ALTER TABLE `feed_posts` ADD COLUMN `pollOptions` TEXT")
    connection.execSQL("ALTER TABLE `feed_posts` ADD COLUMN `pollEndsAt` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `feed_posts` ADD COLUMN `pollCounts` TEXT")
    connection.execSQL("ALTER TABLE `feed_posts` ADD COLUMN `myVote` INTEGER NOT NULL DEFAULT -1")
    connection.execSQL("ALTER TABLE `feed_posts` ADD COLUMN `votedAt` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `feed_posts` ADD COLUMN `photoFiles` TEXT")
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `feed_votes` (`postId` TEXT NOT NULL, `voterKey` TEXT NOT NULL, `choice` INTEGER NOT NULL, " +
            "`at` INTEGER NOT NULL, PRIMARY KEY(`postId`, `voterKey`))",
    )
    connection.execSQL(
        "CREATE TABLE IF NOT EXISTS `feed_scheduled` (`id` TEXT NOT NULL, `sendAt` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, " +
            "`text` TEXT NOT NULL, `content` TEXT, `attempts` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
    )
}

/**
 * Feed, Umfragen ausgebaut (docs/feeds.md): Mehrfachauswahl (feed_posts.pollMulti), Zahl der Abstimmenden (pollVoters) und
 * vorzeitiges Ende (pollClosedAt). Eine Stimme steht jetzt als Maske mit einem Bit je Antwort statt als Nummer der Antwort
 * (feed_posts.myVote, feed_votes.choice; 0 = keine) – vorhandene Stimmen werden umgerechnet. In sich geschlossen
 * (FeedPollsMigrationTest vergleicht mit den Schema-Dateien).
 */
val MIGRATION_FEED_POLLS = Migration(58, 59) { connection ->
    connection.execSQL("ALTER TABLE `feed_posts` ADD COLUMN `pollMulti` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `feed_posts` ADD COLUMN `pollVoters` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `feed_posts` ADD COLUMN `pollClosedAt` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("UPDATE `feed_posts` SET `myVote` = CASE WHEN `myVote` BETWEEN 0 AND 5 THEN 1 << `myVote` ELSE 0 END")
    connection.execSQL("UPDATE `feed_votes` SET `choice` = CASE WHEN `choice` BETWEEN 0 AND 5 THEN 1 << `choice` ELSE 0 END")
}

/** 59 → 60: Abwesenheit eines Kontakts (data.Away) – Zeitraum, Text und wann er sie zuletzt geändert hat. */
val MIGRATION_AWAY = Migration(59, 60) { connection ->
    connection.execSQL("ALTER TABLE `contacts` ADD COLUMN `awayFrom` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `contacts` ADD COLUMN `awayUntil` INTEGER NOT NULL DEFAULT 0")
    connection.execSQL("ALTER TABLE `contacts` ADD COLUMN `awayText` TEXT")
    connection.execSQL("ALTER TABLE `contacts` ADD COLUMN `awayAt` INTEGER NOT NULL DEFAULT 0")
}

@Database(
    entities = [
        ContactEntity::class,
        ConversationEntity::class,
        GroupMemberEntity::class,
        MessageEntity::class,
        ReceiptEntity::class,
        EnvelopeEntity::class,
        TombstoneEntity::class,
        CallEntity::class,
        GroupBanEntity::class,
        IdentityEntity::class,
        FileEntity::class,
        ReactionEntity::class,
        PollEntity::class,
        PollVoteEntity::class,
        StoryEntity::class,
        StoryViewEntity::class,
        StoryNetLinkEntity::class,
        PinEntity::class,
        ScheduledMessageEntity::class,
        SosAlertEntity::class,
        SosResponseEntity::class,
        DeviceListEntity::class,
        DeviceEntity::class,
        RevokedDeviceEntity::class,
        DeviceListShareEntity::class,
        ReceiptEnvelopeEntity::class,
        PushEndpointEntity::class,
        OwnRelayEntity::class,
        OwnClockEntity::class,
        OwnPendingEntity::class,
        PseudonymDeviceEntity::class,
        BridgeEntity::class,
        NetLoginEntity::class,
        ExtContactEntity::class,
        PeerNodesEntity::class,
        GroupTrustEntity::class,
        ChatWallpaperEntity::class,
        StickerEntity::class,
        StickerPackEntity::class,
        StickerPackItemEntity::class,
        CallDeletionEntity::class,
        NetReadMarkEntity::class,
        ChatListEntity::class,
        ChatListMemberEntity::class,
        CommunityGroupEntity::class,
        CommunityInviteEntity::class,
        FeedPostEntity::class,
        FeedLikeEntity::class,
        FeedPersonEntity::class,
        FeedVoteEntity::class,
        FeedScheduledEntity::class,
    ],
    version = DB_VERSION,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5), AutoMigration(from = 5, to = 6), AutoMigration(from = 6, to = 7), AutoMigration(from = 7, to = 8), AutoMigration(from = 8, to = 9), AutoMigration(from = 9, to = 10), AutoMigration(from = 10, to = 11)],
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun contacts(): ContactDao
    abstract fun conversations(): ConversationDao
    abstract fun groups(): GroupDao
    abstract fun messages(): MessageDao
    abstract fun receipts(): ReceiptDao
    abstract fun envelopes(): EnvelopeDao
    abstract fun tombstones(): TombstoneDao
    abstract fun calls(): CallDao
    abstract fun identities(): IdentityDao
    abstract fun files(): FileDao
    abstract fun reactions(): ReactionDao
    abstract fun polls(): PollDao
    abstract fun stories(): StoryDao
    abstract fun pins(): PinDao
    abstract fun scheduled(): ScheduledDao
    abstract fun sos(): SosDao
    abstract fun deviceLists(): DeviceListDao
    abstract fun pushEndpoints(): PushEndpointDao
    abstract fun ownRelays(): OwnRelayDao
    abstract fun ownState(): OwnStateDao
    abstract fun pseudonymDevices(): PseudonymDeviceDao
    abstract fun net(): NetDao
    abstract fun peerNodes(): PeerNodeDao
    abstract fun chatWallpapers(): ChatWallpaperDao

    /** „Chat exportieren“ und „Speicher verwalten“ (nur Abfragen, keine eigenen Tabellen). */
    abstract fun storage(): StorageDao
    abstract fun stickers(): StickerDao

    /** Eigene Listen der Chatliste (data.ChatLists). */
    abstract fun chatLists(): ChatListDao

    /** MeshUp-Communitys (data.MeshCommunities). */
    abstract fun communities(): CommunityDao

    /** Feed (data.FeedRepository). */
    abstract fun feed(): FeedDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "meshup.db")
                .setDriver(AndroidSQLiteDriver())
                .addMigrations(
                    MIGRATION_STORY_LIKES, MIGRATION_BROADCASTS, MIGRATION_DEVICE_LISTS, MIGRATION_POLL_END, MIGRATION_STORY_TEXT_SCALE,
                    MIGRATION_LOCATION_REQUESTS, MIGRATION_DELIVERY_ROUTE, MIGRATION_DEVICE_SYNC, MIGRATION_OWN_STATE,
                    MIGRATION_PSEUDONYM_DEVICES, MIGRATION_NETWORKS, MIGRATION_NET_INFO, MIGRATION_NET_STORIES,
                    MIGRATION_NET_CHAT_STATE, MIGRATION_NET_MEMBER_JOINED, MIGRATION_STORY_NET_LINKS, MIGRATION_STORY_LINKS,
                    MIGRATION_VIDEO_NOTES, MIGRATION_MENTIONS, MIGRATION_NET_MEMBER_COUNT, MIGRATION_STORY_NO_SAVE, MIGRATION_STORY_MENTIONS,
                    MIGRATION_GIF, MIGRATION_PEER_NODES, MIGRATION_INDEXES, MIGRATION_GROUP_TRUST, MIGRATION_SCHEDULED_MEDIA,
                    MIGRATION_CHAT_LOCK,
                    MIGRATION_MAILBOX,
                    MIGRATION_STICKERS,
                    MIGRATION_THREADS,
                    MIGRATION_CALL_DELETIONS,
                    MIGRATION_CUSTOM_EMOJI,
                    MIGRATION_NET_READ_MARKS,
                    MIGRATION_NET_BLOCKED,
                    MIGRATION_ARCHIVED,
                    MIGRATION_CHAT_LISTS,
                    MIGRATION_COMMUNITIES,
                    MIGRATION_MESH_COMMUNITIES,
                    MIGRATION_NET_READ_ONLY,
                    MIGRATION_MEMBER_ROLES,
                    MIGRATION_COMMUNITY_INVITES,
                    MIGRATION_NET_WA_EXTRAS,
                    MIGRATION_COMMUNITY_GAPS,
                    MIGRATION_GROUP_CALLS_OFF,
                    MIGRATION_FEEDS,
                    MIGRATION_FEED_EXTRAS, MIGRATION_FEED_POLLS,
                    MIGRATION_AWAY,
                )
                .build()
    }
}
