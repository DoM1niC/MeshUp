@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.data.db

import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey

/** Schlüssel sind überall der öffentliche X25519-Schlüssel als Hex-String (64 Zeichen). */
@Entity(tableName = "contacts")
data class ContactEntity(
    @PrimaryKey val key: String,
    /** Name aus dem Profil der Gegenseite. */
    val name: String,
    /** Lokal vergebener Name, hat Vorrang. */
    val alias: String? = null,
    val about: String = "",
    val avatarPath: String? = null,
    val avatarHash: String? = null,
    val bannerPath: String? = null,
    val bannerHash: String? = null,
    val profileVersion: Long = 0,
    /** Vom Nutzer als Kontakt gespeichert (sonst nur bekannt, z. B. über eine Nachricht). */
    val saved: Boolean = false,
    /** Schlüssel persönlich per QR-Code bestätigt. */
    val verified: Boolean = false,
    val blocked: Boolean = false,
    val lastSeen: Long = 0,
    val createdAt: Long,
    /** Version des eigenen Profils, die dieser Kontakt zuletzt bekommen hat. */
    val profileSentVersion: Long = 0,
)

object ConversationType {
    const val DIRECT = 0
    const val GROUP = 1
}

@Entity(tableName = "conversations", indices = [Index("lastActivity")])
data class ConversationEntity(
    /** Direktchat: Schlüssel des Gegenübers. Gruppe: Gruppen-ID. */
    @PrimaryKey val id: String,
    val type: Int,
    val peerKey: String? = null,
    val title: String? = null,
    val createdAt: Long,
    val lastActivity: Long,
    val lastMessageId: String? = null,
    val unreadCount: Int = 0,
    val pinned: Boolean = false,
    val muted: Boolean = false,
    val draft: String? = null,
    val groupVersion: Long = 0,
    /** Gruppen: ob man selbst noch Mitglied ist. */
    val active: Boolean = true,
    /** Eigene Identität in dieser Unterhaltung; null = Hauptidentität, sonst ein Pseudonym (anonym beigetreten). */
    val selfKey: String? = null,
    /** Gruppen, nur für Admins: Geheimnis des Einladungslinks (Hex). */
    val inviteSecret: String? = null,
)

@Entity(tableName = "group_members", primaryKeys = ["groupId", "memberKey"])
data class GroupMemberEntity(
    val groupId: String,
    val memberKey: String,
    val name: String,
    val admin: Boolean,
    /** Über ein Pseudonym beigetreten — kein Profil, nur in der Gruppe erreichbar. */
    val anonymous: Boolean = false,
)

/** Gesperrte Mitglieder einer Gruppe; Beitrittsanfragen von ihnen werden abgelehnt. */
@Entity(tableName = "group_bans", primaryKeys = ["groupId", "memberKey"])
data class GroupBanEntity(
    val groupId: String,
    val memberKey: String,
    val name: String,
    val bannedAt: Long,
)

/** Pseudonyme Identitäten für anonym beigetretene Gruppen. Privater Schlüssel per Keystore verschlüsselt. */
@Entity(tableName = "identities")
data class IdentityEntity(
    @PrimaryKey val key: String,
    val sealedPrivateKey: ByteArray,
    val name: String,
    val groupId: String,
    val createdAt: Long,
)

object MessageKind {
    const val TEXT = 0
    const val IMAGE = 1
    const val SYSTEM = 2
    const val VOICE = 3
    /** Anrufeintrag im Chat; text = Anrufstatus, mediaDuration = Dauer in Sekunden. */
    const val CALL = 4
    /** Große Datei oder Video, P2P in Blöcken übertragen; mediaPath = Vorschaubild. */
    const val FILE = 5
}

object MessageStatus {
    const val PENDING = 0
    const val SENT = 1
    const val DELIVERED = 2
    const val READ = 3
    const val FAILED = 4
}

@Entity(
    tableName = "messages",
    indices = [Index(value = ["conversationId", "timestamp"]), Index("senderKey")],
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val senderKey: String,
    val outgoing: Boolean,
    val kind: Int,
    val text: String? = null,
    val mediaPath: String? = null,
    val mediaWidth: Int = 0,
    val mediaHeight: Int = 0,
    /** Sprachnachricht: Dauer in ms. Anruf: Dauer in Sekunden. */
    val mediaDuration: Int = 0,
    /** Sprachnachricht: Pegel 0..255 je Balken. */
    val waveform: ByteArray? = null,
    /** Sprachnachricht schon abgespielt. */
    val played: Boolean = false,
    /** Große Datei: Verweis auf [FileEntity]. */
    val fileId: String? = null,
    val replyToId: String? = null,
    /** Lokale Zeit: Senden bzw. Empfangen. Danach wird sortiert und angezeigt. */
    val timestamp: Long,
    /** Uhrzeit des Absenders. */
    val sentAt: Long,
    val status: Int = MessageStatus.PENDING,
    /** Eingehend: schon gelesen. */
    val read: Boolean = true,
    val deleted: Boolean = false,
)

/** Zustellstand einer ausgehenden Nachricht je Empfänger. */
@Entity(tableName = "receipts", primaryKeys = ["messageId", "recipientKey"], indices = [Index("envelopeId")])
data class ReceiptEntity(
    val messageId: String,
    val recipientKey: String,
    val envelopeId: String?,
    val sentAt: Long? = null,
    val deliveredAt: Long? = null,
    val readAt: Long? = null,
)

/** Ein Umschlag im lokalen Speicher — eigene (Ausgang) und für andere zwischengespeicherte. */
@Entity(tableName = "envelopes", indices = [Index("tag"), Index("expiresAt"), Index("messageId")])
data class EnvelopeEntity(
    @PrimaryKey val id: String,
    val tag: String,
    val ackHash: String,
    val createdAt: Long,
    val expiresAt: Long,
    val hops: Int,
    val size: Int,
    val data: ByteArray,
    val own: Boolean,
    val messageId: String? = null,
    val recipientKey: String? = null,
    val receivedFrom: String? = null,
    val storedAt: Long,
    val transmitted: Boolean = false,
)

/** Umschlag-Kopf ohne Daten — für Inventar-Abfragen. */
data class EnvelopeHeader(
    val id: String,
    val tag: String,
    val receivedFrom: String?,
    val own: Boolean,
)

/** Zugestellte oder selbst geöffnete Umschläge; verhindert erneute Annahme. */
@Entity(tableName = "tombstones", indices = [Index("createdAt")])
data class TombstoneEntity(
    @PrimaryKey val id: String,
    val ackSecret: ByteArray?,
    val createdAt: Long,
    val expiresAt: Long,
)

object CallStatus {
    const val COMPLETED = 0
    const val MISSED = 1
    const val DECLINED = 2
    const val FAILED = 3
}

@Entity(tableName = "calls", indices = [Index("startedAt")])
data class CallEntity(
    @PrimaryKey val id: String,
    val peerKey: String,
    val outgoing: Boolean,
    val startedAt: Long,
    val durationSec: Int,
    val status: Int,
)

/**
 * Eine große Datei, die in verschlüsselten Blöcken von Gerät zu Gerät geht.
 * Auf der Platte liegen die Blöcke verschlüsselt (Block i bei i * (chunkSize + 16));
 * so kann jedes Gerät, das Blöcke hat, sie weitergeben, ohne den Inhalt zu kennen.
 */
@Entity(tableName = "files")
data class FileEntity(
    @PrimaryKey val fileId: String,
    val messageId: String?,
    val name: String,
    val mime: String,
    val size: Long,
    val chunkSize: Int,
    val chunkCount: Int,
    val key: ByteArray,
    /** SHA-256 je verschlüsseltem Block, aneinandergehängt. */
    val hashes: ByteArray,
    /** Bitfeld der vorhandenen Blöcke. */
    val have: ByteArray,
    val haveCount: Int,
    val path: String,
    val complete: Boolean,
    /** Soll heruntergeladen werden (automatisch oder vom Nutzer angestoßen). */
    val wanted: Boolean,
    val own: Boolean,
    val createdAt: Long,
)

/** Fortschritt ohne die großen Felder — für Listen. */
data class FileStatus(
    val fileId: String,
    val name: String,
    val mime: String,
    val size: Long,
    val chunkCount: Int,
    val haveCount: Int,
    val complete: Boolean,
    val wanted: Boolean,
    val own: Boolean,
)
