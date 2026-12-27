@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.data.db

import androidx.room3.ColumnInfo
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
    /** UnifiedPush-Adresse zum Wecken (nur von Kontakten, über ihr Profil). */
    val pushEndpoint: String? = null,
    /**
     * Mehrgeräte: Fähigkeiten der Geräte dieses Kontos (Hello.features), soweit bekannt – aus dem Hello, aus den
     * Mehrgeräte-Hüllen und vom eigenen Hauptgerät. 0 = unbekannt bzw. ältere Version. Ein Zweitgerät schickt nur an
     * Konten mit Hello.FEATURE_MULTI_DEVICE direkt, sonst über das Hauptgerät.
     */
    @ColumnInfo(defaultValue = "0") val features: Int = 0,
    /** Abwesenheit laut Kontakt (data.Away, lesen mit ContactEntity.away()): Zeitraum in ms, 0 = keine; dazu sein Text. */
    @ColumnInfo(defaultValue = "0") val awayFrom: Long = 0,
    @ColumnInfo(defaultValue = "0") val awayUntil: Long = 0,
    val awayText: String? = null,
    /** Wann er sie zuletzt geändert hat (AwayInfo.version) – ältere Meldungen gelten nicht mehr. */
    @ColumnInfo(defaultValue = "0") val awayAt: Long = 0,
)

object ConversationType {
    const val DIRECT = 0
    const val GROUP = 1

    /**
     * Broadcast-Liste: nur auf diesem Gerät. Empfänger stehen in [GroupMemberEntity], jede Nachricht
     * geht als gewöhnliche Direktnachricht an jeden einzeln (siehe [eu.threedns.meshup.data.Broadcasts]).
     */
    const val BROADCAST = 2

    /**
     * Chat in einem anderen Netz über eine gekoppelte Bridge (Plan „MeshUp-Bridges“ §5.5): ID `x:<b8>:<raum>`
     * ([eu.threedns.meshup.networks.NetIds]), Teilnehmer sind `x:`-IDs ([ExtContactEntity]) – keine Schlüssel. Gesendet wird
     * nie an sie, sondern als Payload.NetSend an die Bridge ([ConversationEntity.bridgeKey]).
     */
    const val NETWORK = 3

    /**
     * MeshUp-Community (docs/communities-meshup.md, data.MeshCommunities): ID = Community-ID, [ConversationEntity.groupVersion] =
     * Version ihres Stands, [ConversationEntity.active] = Mitglied ihrer Ankündigungsgruppe. Admins in [GroupMemberEntity], ihre
     * Gruppen in [CommunityGroupEntity]. Kein Chat – die Chatliste zeigt sie nie, nur der Reiter „Communitys“.
     */
    const val COMMUNITY = 4
}

@Entity(tableName = "conversations", indices = [Index("lastActivity")])
data class ConversationEntity(
    /** Direktchat: Schlüssel des Gegenübers. Gruppe: Gruppen-ID. Broadcast-Liste: eigene UUID. */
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
    /** Selbstlöschende Nachrichten: Lebensdauer neuer Nachrichten in ms, 0 = aus. */
    @ColumnInfo(defaultValue = "0") val disappearingMs: Long = 0,
    /** Favorit (Filter „Favoriten" in der Chatliste). */
    @ColumnInfo(defaultValue = "0") val favorite: Boolean = false,
    /** Gruppen: Bild und Banner, von Admins festgelegt. */
    val avatarPath: String? = null,
    val avatarHash: String? = null,
    val bannerPath: String? = null,
    val bannerHash: String? = null,
    /** Gruppen: Nachrichten anpinnen dürfen nur Admins (sonst alle Mitglieder, der Standard). */
    @ColumnInfo(defaultValue = "0") val pinAdminsOnly: Boolean = false,
    /** Netz-Chat ([ConversationType.NETWORK]): Netz der Bridge, etwa „whatsapp“ – sonst null. */
    val network: String? = null,
    /** Netz-Chat: die Bridge (Schlüssel B, Hex), über die er läuft. */
    val bridgeKey: String? = null,
    /** Netz-Chat: ID des Chats bei der Bridge („!…:bridge.meshup.invalid“) – dorthin gehen Sendungen. */
    val remoteChatId: String? = null,
    /** Netz-Chat: Art laut Bridge (dm, group, status, channel, space). */
    val netKind: String? = null,
    /** Netz-Chat: übergeordneter Chat (Community, Space) als App-ID, sonst null. */
    val parentId: String? = null,
    /** Netz-Chat: Fähigkeiten laut Bridge als JSON-Text (Bearbeiten, Reaktionen …, siehe networks.NetCaps). */
    val capabilities: String? = null,
    /** Netz-Chat: im Netz archiviert (MeshUp selbst kennt kein Archiv – nur der Stand bei WhatsApp & Co.). */
    @ColumnInfo(defaultValue = "0") val netArchived: Boolean = false,
    /** Netz-Chat: Login der Bridge, über den er läuft (bei WhatsApp die eigene Nummer) – aus NetChat bzw. NetEvent. */
    val netLogin: String? = null,
    /**
     * Netz-Chat: zuletzt gemeldeter Favoriten-Stand im Netz (Bridge-Link 1.6). Nur eine Änderung dort ändert [favorite] –
     * so bleiben Favoriten, die nur in MeshUp gesetzt sind (oder das Netz nicht übernehmen konnte), bestehen.
     */
    @ColumnInfo(defaultValue = "0") val netFavorite: Boolean = false,
    /** Erwähnungen im Entwurf [draft] (util.Mentions.encode, JSON); null = keine. */
    val draftMentions: String? = null,
    /**
     * Netz-Gruppe: Zahl der Mitglieder laut Bridge (NetChat.memberCount, Bridge-Link 1.14) – große Gruppen kommen mit einer
     * gekürzten Liste (höchstens 1000, Admins und Aktive zuerst). 0 = keine Angabe, dann zählt die Liste.
     */
    @ColumnInfo(defaultValue = "0") val netMemberCount: Int = 0,
    /**
     * Chat gesperrt („Chat sperren“ wie bei WhatsApp, data.ChatLocks): steht nicht in der Chatliste, sondern unter „Gesperrte
     * Chats“, und öffnet sich erst nach Fingerabdruck, Gesicht bzw. Displaysperre. Gleicht sich mit den eigenen Handys ab
     * (Payload.OwnChat.locked); verknüpfte Computer sehen solche Chats gar nicht.
     */
    @ColumnInfo(defaultValue = "0") val locked: Boolean = false,
    /**
     * Netz-Einzelchat: Kontakt im Netz blockiert (NetChat.blocked, Bridge-Link 1.21 block.v1) – statt der Eingabe steht dann
     * „Du hast … blockiert“ (networks.NetBlock). Kommt mit jedem NetChat neu; die Antwort auf „block“ setzt es gleich.
     */
    @ColumnInfo(defaultValue = "0") val netBlocked: Boolean = false,
    /**
     * Archiviert (wie bei WhatsApp): steht nicht in der Chatliste, sondern unter „Archiviert“ oben; bleibt archiviert, auch
     * wenn Neues kommt. Gleicht sich mit den eigenen Geräten ab (Payload.OwnChat.archived).
     */
    @ColumnInfo(defaultValue = "0") val archived: Boolean = false,
    // ---- Communitys (NetChat seit community.v1, networks.NetCommunity; MIGRATION_COMMUNITIES)
    /** Netz-Chat: Nur Admins dürfen senden (NetChat.announce) – sonst steht statt der Eingabe ein Hinweis. */
    @ColumnInfo(defaultValue = "0") val netAnnounce: Boolean = false,
    /** Netz-Chat: Nur Admins ändern Name, Beschreibung und Bild (NetChat.locked). */
    @ColumnInfo(defaultValue = "0") val netLocked: Boolean = false,
    /** Netz-Gruppe: die Ankündigungsgruppe ihrer Community ([parentId], NetChat.defaultSub). */
    @ColumnInfo(defaultValue = "0") val netDefaultSub: Boolean = false,
    /** Netz-Chat: Ich bin Admin (NetChat.selfAdmin bzw. meine Rolle laut Mitgliederliste); bei einer Community: ihr Admin. */
    @ColumnInfo(defaultValue = "0") val netSelfAdmin: Boolean = false,
    /** Netz-Chat: Beschreibung laut Netz (NetChat.topic) – bei Communitys ihre Beschreibung. */
    val netTopic: String? = null,
    // ---- MeshUp-Communitys (Format 2 des Gruppenstands, data.MeshCommunities; MIGRATION_MESH_COMMUNITIES)
    /** MeshUp-Gruppe bzw. -Community: Beschreibung (Payload.GroupUpdate.description); null = keine. */
    val description: String? = null,
    /** MeshUp-Gruppe: Nur Admins dürfen senden (Payload.GroupUpdate.announce) – in Ankündigungsgruppen immer. */
    @ColumnInfo(defaultValue = "0") val announce: Boolean = false,
    // ---- Schreibrechte in Netz-Chats (NetChat seit readonly.v1, Bridge-Link 1.25, networks.NetWriteAccess; MIGRATION_NET_READ_ONLY)
    /** Netz-Chat: Ich darf hier nicht schreiben (NetChat.readOnly); null = unbekannt (ältere Bridge – dann gilt [netAnnounce]). */
    val netReadOnly: Boolean? = null,
    /** Netz-Chat ohne Schreibrecht: wer schreiben darf (NetChat.sendRole, „admin“ bzw. „moderator“); null = keine Rolle genannt. */
    val netSendRole: String? = null,
    /** Netz-Chat ohne Schreibrecht (Matrix): nötige Stufe für Nachrichten und meine Stufe (NetChat.sendLevel/ownLevel); null = keine. */
    val netSendLevel: Int? = null,
    val netOwnLevel: Int? = null,
    // ---- Kommentare in Ankündigungsgruppen (NetChat seit threadreplies.v1, Bridge-Link 1.28, networks.NetWriteAccess; MIGRATION_NET_WA_EXTRAS)
    /** Netz-Chat ohne Schreibrecht ([netReadOnly] true): In Threads darf ich trotzdem antworten (NetChat.threadReplies). */
    @ColumnInfo(defaultValue = "0") val netThreadReplies: Boolean = false,
    // ---- Gruppenanrufe ein/aus (Format 3 des Gruppenstands, Payload.GroupUpdate.calls; MIGRATION_GROUP_CALLS_OFF)
    /**
     * MeshUp-Gruppe: Gruppenanrufe aus – niemand startet hier einen Gruppenanruf, eingehende klingeln nicht. Nur Admins schalten
     * es um; in Ankündigungsgruppen (und beim Einschalten von [announce]) ist es zunächst an.
     */
    @ColumnInfo(defaultValue = "0") val callsOff: Boolean = false,
)

/**
 * Mitglieder einer Gruppe – bei einer Broadcast-Liste ihre Empfänger (nie Admin, nie anonym). In Netz-Chats
 * ([ConversationType.NETWORK]) sind es die Teilnehmer laut Bridge: `x:`-IDs bzw. das eigene Konto.
 */
@Entity(tableName = "group_members", primaryKeys = ["groupId", "memberKey"])
data class GroupMemberEntity(
    val groupId: String,
    val memberKey: String,
    val name: String,
    val admin: Boolean,
    /** Über ein Pseudonym beigetreten — kein Profil, nur in der Gruppe erreichbar. */
    val anonymous: Boolean = false,
    /**
     * Netz-Gruppe: Zeit der neuesten Nachricht des Chats, als der Beitritt bekannt wurde – für eigene Nachrichten bis dahin
     * zählt das Mitglied beim „gelesen von allen“ nicht ([eu.threedns.meshup.networks.NetReceipts.joinedAt]). 0 = von Anfang
     * an bzw. unbekannt; in MeshUp-Gruppen immer 0.
     */
    @ColumnInfo(defaultValue = "0") val joinedAt: Long = 0,
    /**
     * Netz-Chat: Moderator laut Bridge (members[].role „moderator“, Bridge-Link 1.26 – Matrix: Stufe 50 bis unter 100). [admin]
     * ist dann auch gesetzt (alles außer der Anzeige „Moderator“ behandelt ihn wie einen Admin); in MeshUp-Gruppen immer false.
     */
    @ColumnInfo(defaultValue = "0") val moderator: Boolean = false,
)

/** Gesperrte Mitglieder einer Gruppe; Beitrittsanfragen von ihnen werden abgelehnt. */
@Entity(tableName = "group_bans", primaryKeys = ["groupId", "memberKey"])
data class GroupBanEntity(
    val groupId: String,
    val memberKey: String,
    val name: String,
    val bannedAt: Long,
)

/**
 * Vertrauensdaten einer Gruppe (groups.GroupTrust, als CBOR in [data]): bei signierter Gruppen-ID Gründer und Zufall der ID,
 * Ernennungen der Admins samt nötiger Gerätelisten; in allen Gruppen, wer den geltenden Stand gesetzt hat. Eigene Tabelle statt
 * Spalte in conversations: Die Chatliste liest die Ernennungen so nicht mit, und ein veralteter Gruppen-Datensatz, den eine
 * Admin-Aktion zurückschreibt, überschreibt sie nicht. [updatedAt] = wann hier geschrieben (eigene Uhr).
 */
@Entity(tableName = "group_trust")
data class GroupTrustEntity(
    @PrimaryKey val groupId: String,
    val data: ByteArray,
    val updatedAt: Long,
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
    /** Standort; mit liveUntil > 0 ein Live-Standort, der sich laufend aktualisiert. */
    const val LOCATION = 6
    /** Umfrage; text = Frage, Antworten in [PollEntity], Stimmen in [PollVoteEntity]. */
    const val POLL = 7
    /**
     * Bitte um den Live-Standort (nur Einzelchats, siehe [eu.threedns.meshup.data.LocationRequests]); text = Hinweis für
     * ältere Versionen, Stand in [MessageEntity.requestState], Ablauf in [MessageEntity.requestUntil].
     */
    const val LOCATION_REQUEST = 8

    /**
     * Geteilte Kontakte (Visitenkarten, siehe cards.Cards); text = ihre Namen, je Zeile einer (für Suche, Chatliste,
     * Zitate), mediaPath = die vCard selbst.
     */
    const val CONTACT = 9

    /** Geteilter Termin (siehe cards.Cards); text = Titel, mediaPath = die iCalendar-Datei. */
    const val EVENT = 10

    /**
     * Geteilter Status (siehe data.SharedStories): [MessageEntity.storyId] = seine ID, text = „Status geteilt“ (für Suche
     * und Vorschau – nie Inhalt oder Verfasser). Die Vorschau kommt aus dem Status auf diesem Gerät, falls er hier liegt.
     */
    const val STORY = 11

    /**
     * Geteiltes Sticker-Paket (siehe data.StickerPacks): text = „Sticker-Paket „Name““ (für Suche, Chatliste, Zitate und ältere
     * Computer), mediaPath = die Paketdatei (Payload.StickerPackFile) – das ganze Paket bzw. nur die Vorschau, wenn das Paket als
     * P2P-Datei kam ([MessageEntity.fileId]).
     */
    const val STICKER_PACK = 12
}

/** Stand einer Bitte um den Live-Standort ([MessageEntity.requestState]); abgelaufen ist eine offene nach requestUntil. */
object RequestState {
    const val OPEN = 0
    const val SHARED = 1
    const val DECLINED = 2
    /** Eingehend: von einer neueren Anfrage desselben Kontakts abgelöst – gilt wie abgelaufen. */
    const val REPLACED = 3
}

object MessageStatus {
    const val PENDING = 0
    const val SENT = 1
    const val DELIVERED = 2
    const val READ = 3
    const val FAILED = 4
}

/**
 * Eine Nachricht. [Immutable]: Alles ist unveränderlich, auch das Array [waveform] wird nach dem Anlegen nie mehr
 * beschrieben – so vergleicht Compose Blasen nach Inhalt ([equals]) und überspringt unveränderte.
 */
@androidx.compose.runtime.Immutable
@Entity(
    tableName = "messages",
    // (conversationId, read, timestamp): Ungelesenes je Chat (Zähler, Benachrichtigung, „@“ der Chatliste, Lesen); expiresAt,
    // liveUntil, fileId: Selbstlöschen, Live-Standorte und Verweise auf Dateien ohne Lauf durch alle Nachrichten. Ohne senderKey
    // (von keiner Abfrage genutzt) und (conversationId, mentionsMe) – das „@“ deckt der Index der Ungelesenen.
    indices = [
        Index(value = ["conversationId", "timestamp"]), Index("broadcastId"), Index("netTxn"),
        Index(value = ["conversationId", "read", "timestamp"]), Index("expiresAt"), Index("liveUntil"), Index("fileId"),
        // Threads (data.Threads): Haupt-Timeline (threadRootId IS NULL), ein Thread und die Zusammenfassungen je Wurzel.
        Index(value = ["conversationId", "threadRootId", "timestamp"]),
    ],
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    /** Konto bzw. Pseudonym des Absenders; in Netz-Chats eine `x:`-ID (networks.NetIds) oder das eigene Konto. */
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
    /** Weitergeleitet — wird über der Nachricht angezeigt. */
    @ColumnInfo(defaultValue = "0") val forwarded: Boolean = false,
    /** Linkvorschau, vom Absender erzeugt (Empfänger rufen die Seite nie selbst ab). */
    val linkUrl: String? = null,
    val linkTitle: String? = null,
    val linkDescription: String? = null,
    val linkImagePath: String? = null,
    /** Standort (Grad, WGS84) und Genauigkeit in Metern. */
    val latitude: Double? = null,
    val longitude: Double? = null,
    @ColumnInfo(defaultValue = "0") val accuracy: Float = 0f,
    /** Live-Standort: Ende der Freigabe (0 = fester Standort) und letzte Aktualisierung. */
    @ColumnInfo(defaultValue = "0") val liveUntil: Long = 0,
    @ColumnInfo(defaultValue = "0") val locationUpdatedAt: Long = 0,
    /** Selbstlöschend: Zeitpunkt, ab dem die Nachricht verschwindet; 0 = nie. */
    @ColumnInfo(defaultValue = "0") val expiresAt: Long = 0,
    /** Nachträglich bearbeitet (Uhrzeit des Absenders); 0 = nie. */
    @ColumnInfo(defaultValue = "0") val editedAt: Long = 0,
    /** Antwort auf einen Status: dessen ID (Zitat mit Vorschaubild, solange es ihn gibt). */
    val storyId: String? = null,
    /** Album: mehrere Fotos/Videos, zusammen gesendet und als Raster gezeigt; [albumIndex] = Position. */
    val albumId: String? = null,
    @ColumnInfo(defaultValue = "0") val albumIndex: Int = 0,
    /** Markiert (Stern, nur auf diesem Gerät): seit wann; 0 = nicht markiert. */
    @ColumnInfo(defaultValue = "0") val starredAt: Long = 0,
    /**
     * „Einmal ansehen“ (Foto, Video oder Sprachnachricht): lässt sich nur einmal öffnen und nie
     * weiterleiten, speichern, kopieren oder teilen – prüfen über [eu.threedns.meshup.data.ChatRepository.isViewOnce].
     */
    @ColumnInfo(defaultValue = "0") val viewOnce: Boolean = false,
    /**
     * „Einmal ansehen“ geöffnet: eingehend von mir (das Medium ist danach gelöscht), ausgehend von
     * allen Empfängern. 0 = noch nicht.
     */
    @ColumnInfo(defaultValue = "0") val viewedAt: Long = 0,
    /** Sprachnachricht ist die Aufnahme eines Funkspruchs (Funkgerät). */
    @ColumnInfo(defaultValue = "0") val radio: Boolean = false,
    /**
     * Rundnachricht einer Broadcast-Liste: ID des Originals – am Original selbst und an jeder Kopie in
     * den Einzelchats (siehe [eu.threedns.meshup.data.Broadcasts]); sonst null. Nur auf diesem Gerät.
     */
    val broadcastId: String? = null,
    /** Bitte um den Live-Standort ([MessageKind.LOCATION_REQUEST]): Stand ([RequestState]) und Ablauf (lokale Zeit). */
    @ColumnInfo(defaultValue = "0") val requestState: Int = RequestState.OPEN,
    @ColumnInfo(defaultValue = "0") val requestUntil: Long = 0,
    /**
     * Mehrgeräte Phase 4: eigener Live-Standort, den ein anderes eigenes Gerät teilt – dessen Geräteschlüssel. Hier läuft
     * dann kein Standortdienst; Positionen und Ende kommen im Abgleich, „Beenden“ geht an das teilende Gerät. null = dieses
     * Gerät (bzw. kein Live-Standort).
     */
    val liveDevice: String? = null,
    /**
     * Netz-Chats: eigene Sendung über die Bridge – ihre Kennung (Payload.NetSend.txn, die ursprüngliche Nachrichten-ID).
     * Bestätigt die Bridge sie, trägt die Nachricht die Ereignis-ID der Bridge als [id]; über [netTxn] findet sie sich
     * trotzdem. Auch von anderen eigenen Geräten gesendete tragen sie (aus dem Echo). Sonst null.
     */
    val netTxn: String? = null,
    /** Netz-Chats: warum die Bridge die Sendung abgelehnt hat (Text der Bridge bzw. Fehlercode); null = kein Fehler. */
    val netError: String? = null,
    /**
     * Datei-Nachricht ist eine Videonotiz ([eu.threedns.meshup.mesh.protocol.FileOffer.videoNote]): rund im Chat, spielt
     * dort stumm in Schleife, angetippt größer mit Ton. Sonst ein gewöhnliches Video bzw. keins.
     */
    @ColumnInfo(defaultValue = "0") val videoNote: Boolean = false,
    /**
     * Video ist ein GIF ([eu.threedns.meshup.mesh.protocol.FileOffer.gif], etwa von WhatsApp: kurzes MP4 ohne Ton): im Chat
     * stumm in Schleife statt mit Abspielknopf. Echte GIF-Dateien (image/gif) erkennt die App am MIME.
     */
    @ColumnInfo(defaultValue = "0") val gif: Boolean = false,
    /**
     * Erwähnungen „@Name“ in [text] (Payload.Message.mentions, util.Mentions.encode als JSON): IDs wie in der App – Konto bzw.
     * Pseudonym, in Netz-Chats die x:-ID bzw. das eigene Konto, „*“ = alle. null = keine.
     */
    val mentions: String? = null,
    /**
     * Eingehend: Ich bin erwähnt (oder alle, util.Mentions.isMe) – die Benachrichtigung kommt dann auch in stummen Chats, die
     * Chatliste zeigt „@“, solange sie ungelesen ist.
     */
    @ColumnInfo(defaultValue = "0") val mentionsMe: Boolean = false,
    /**
     * Sticker (Payload.Message.sticker, geprüft mit data.Stickers.accept, als JSON): ohne Blase gezeigt, nicht in der Galerie.
     * Die Art bleibt IMAGE (Medium in [mediaPath]) bzw. FILE (großes animiertes WebP oder Lottie als Datei). null = kein Sticker.
     */
    val sticker: String? = null,
    /**
     * Thread (wie Matrix m.thread, data.Threads): ID der Wurzel-Nachricht in diesem Chat; null = Haupt-Timeline. Die Wurzel
     * selbst steht in der Haupt-Timeline und trägt hier null.
     */
    val threadRootId: String? = null,
    /**
     * [replyToId] ist nur der Rückfall für Geräte ohne Threads (Matrix is_falling_back): die jüngste ältere Nachricht des Threads
     * bzw. die Wurzel – kein Zitat zeigen ([quoteId]). false = echte Antwort (bzw. keine).
     */
    @ColumnInfo(defaultValue = "0") val replyFallback: Boolean = false,
    /**
     * Eigene Emoji eines Netzes in [text] (Payload.Message.emojis, data.CustomEmojis als JSON: Bereich, Name, Datei in
     * filesDir/emoji, Maße, animiert) – nur in Netz-Chats. null = keine.
     */
    val emojis: String? = null,
    /**
     * Einladung in eine Gruppe bzw. Community eines Netzes (Payload.Message.groupInvite, Bridge-Link 1.28, networks.NetGroupInvites
     * als JSON: JID, Code, Ablauf, Name, Einladender, Community, Text) – die Blase zeigt eine Karte mit „Beitreten“, [mediaPath] ist
     * das Bild der Gruppe, [text] die Zeile für Chatliste, Suche und Zitate. null = keine.
     */
    val netInvite: String? = null,
    /**
     * Einmal-Ansicht, die nur im Netz aufgeht (Bridge-Link 1.28, NetNotice „view_once_unavailable“ – WhatsApp schickt sie nicht an
     * verknüpfte Geräte): Die Blase zeigt [text] („Einmalansicht – nur am Handy in WhatsApp zu öffnen“ bzw. „… von einem anderen
     * Gerät gesendet“) mit Eins-Symbol im Stil der Einmal-Ansicht (ui.chat.ViewOnceElsewhereContent). Art bleibt TEXT, [viewOnce]
     * false – es gibt nichts zu öffnen.
     */
    @ColumnInfo(defaultValue = "0") val netViewOnceElsewhere: Boolean = false,
) {
    // Von Hand statt vom data class: [waveform] ist ein Array und zählt nach Inhalt, nicht als Objekt. Sonst wäre jede neue
    // Liste aus Room „anders“, und der Chat baute bei jedem fremden Schreibvorgang den ganzen Verlauf neu. Eine neue Spalte
    // gehört hier mit hinein – MessageEntityEqualityTest merkt es, wenn sie fehlt.
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MessageEntity) return false
        return id == other.id && conversationId == other.conversationId && senderKey == other.senderKey &&
            outgoing == other.outgoing && kind == other.kind && text == other.text && mediaPath == other.mediaPath &&
            mediaWidth == other.mediaWidth && mediaHeight == other.mediaHeight && mediaDuration == other.mediaDuration &&
            waveform.contentEquals(other.waveform) && played == other.played && fileId == other.fileId &&
            replyToId == other.replyToId && timestamp == other.timestamp && sentAt == other.sentAt &&
            status == other.status && read == other.read && deleted == other.deleted && forwarded == other.forwarded &&
            linkUrl == other.linkUrl && linkTitle == other.linkTitle && linkDescription == other.linkDescription &&
            linkImagePath == other.linkImagePath && latitude == other.latitude && longitude == other.longitude &&
            accuracy.compareTo(other.accuracy) == 0 && liveUntil == other.liveUntil &&
            locationUpdatedAt == other.locationUpdatedAt && expiresAt == other.expiresAt && editedAt == other.editedAt &&
            storyId == other.storyId && albumId == other.albumId && albumIndex == other.albumIndex &&
            starredAt == other.starredAt && viewOnce == other.viewOnce && viewedAt == other.viewedAt &&
            radio == other.radio && broadcastId == other.broadcastId && requestState == other.requestState &&
            requestUntil == other.requestUntil && liveDevice == other.liveDevice && netTxn == other.netTxn &&
            netError == other.netError && videoNote == other.videoNote && gif == other.gif && mentions == other.mentions &&
            mentionsMe == other.mentionsMe && sticker == other.sticker && threadRootId == other.threadRootId &&
            replyFallback == other.replyFallback && emojis == other.emojis && netInvite == other.netInvite &&
            netViewOnceElsewhere == other.netViewOnceElsewhere
    }

    override fun hashCode(): Int {
        var h = id.hashCode()
        h = 31 * h + conversationId.hashCode()
        h = 31 * h + senderKey.hashCode()
        h = 31 * h + outgoing.hashCode()
        h = 31 * h + kind.hashCode()
        h = 31 * h + (text?.hashCode() ?: 0)
        h = 31 * h + (mediaPath?.hashCode() ?: 0)
        h = 31 * h + mediaWidth.hashCode()
        h = 31 * h + mediaHeight.hashCode()
        h = 31 * h + mediaDuration.hashCode()
        h = 31 * h + waveform.contentHashCode()
        h = 31 * h + played.hashCode()
        h = 31 * h + (fileId?.hashCode() ?: 0)
        h = 31 * h + (replyToId?.hashCode() ?: 0)
        h = 31 * h + timestamp.hashCode()
        h = 31 * h + sentAt.hashCode()
        h = 31 * h + status.hashCode()
        h = 31 * h + read.hashCode()
        h = 31 * h + deleted.hashCode()
        h = 31 * h + forwarded.hashCode()
        h = 31 * h + (linkUrl?.hashCode() ?: 0)
        h = 31 * h + (linkTitle?.hashCode() ?: 0)
        h = 31 * h + (linkDescription?.hashCode() ?: 0)
        h = 31 * h + (linkImagePath?.hashCode() ?: 0)
        h = 31 * h + (latitude?.hashCode() ?: 0)
        h = 31 * h + (longitude?.hashCode() ?: 0)
        h = 31 * h + accuracy.hashCode()
        h = 31 * h + liveUntil.hashCode()
        h = 31 * h + locationUpdatedAt.hashCode()
        h = 31 * h + expiresAt.hashCode()
        h = 31 * h + editedAt.hashCode()
        h = 31 * h + (storyId?.hashCode() ?: 0)
        h = 31 * h + (albumId?.hashCode() ?: 0)
        h = 31 * h + albumIndex.hashCode()
        h = 31 * h + starredAt.hashCode()
        h = 31 * h + viewOnce.hashCode()
        h = 31 * h + viewedAt.hashCode()
        h = 31 * h + radio.hashCode()
        h = 31 * h + (broadcastId?.hashCode() ?: 0)
        h = 31 * h + requestState.hashCode()
        h = 31 * h + requestUntil.hashCode()
        h = 31 * h + (liveDevice?.hashCode() ?: 0)
        h = 31 * h + (netTxn?.hashCode() ?: 0)
        h = 31 * h + (netError?.hashCode() ?: 0)
        h = 31 * h + videoNote.hashCode()
        h = 31 * h + gif.hashCode()
        h = 31 * h + (mentions?.hashCode() ?: 0)
        h = 31 * h + mentionsMe.hashCode()
        h = 31 * h + (sticker?.hashCode() ?: 0)
        h = 31 * h + (threadRootId?.hashCode() ?: 0)
        h = 31 * h + replyFallback.hashCode()
        h = 31 * h + (emojis?.hashCode() ?: 0)
        h = 31 * h + (netInvite?.hashCode() ?: 0)
        h = 31 * h + netViewOnceElsewhere.hashCode()
        return h
    }
}

/**
 * Zitat, das die Blase zeigt: [MessageEntity.replyToId] – außer es ist nur der Rückfall einer Thread-Nachricht für Geräte ohne
 * Threads ([MessageEntity.replyFallback]). null = kein Zitat.
 */
val MessageEntity.quoteId: String? get() = replyToId?.takeIf { !replyFallback }

/**
 * Angepinnte Nachricht – gilt für alle im Chat, höchstens drei zugleich. Gelöste bleiben mit
 * [until] = 0 stehen: [changedAt] ordnet Änderungen, damit eine verspätete ältere die neuere nicht
 * überholt. Die Nachricht selbst muss (noch) nicht da sein – kommt sie später, erscheint sie oben.
 */
@Entity(tableName = "pins", indices = [Index("conversationId")])
data class PinEntity(
    @PrimaryKey val messageId: String,
    val conversationId: String,
    /** Wer angepinnt bzw. zuletzt gelöst hat. */
    val byKey: String,
    /** Lokale Zeit des Anpinnens – danach ordnet die Leiste (neueste zuerst). */
    val pinnedAt: Long,
    /** Lokales Ende; 0 = gelöst. */
    val until: Long,
    /** Uhr dessen, der zuletzt etwas geändert hat. */
    val changedAt: Long,
)

/**
 * Geplante Nachricht: liegt nur auf diesem Gerät und wird zum Zeitpunkt [sendAt] wie eine
 * gewöhnliche Textnachricht verschickt – ohne Verbindung geht sie dann wie jede andere in den
 * Postausgang. Die anderen erfahren vorher nichts davon. Mit [media] sind es Fotos, Videos bzw.
 * Dateien (data.ScheduledMedia, Kopien in data.ScheduledFiles), [text] bleibt dann leer.
 */
@Entity(tableName = "scheduled_messages", indices = [Index("conversationId"), Index("sendAt")])
data class ScheduledMessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val text: String,
    /** Antwort auf diese Nachricht (Zitat), falls es sie beim Senden noch gibt. */
    val replyToId: String? = null,
    val sendAt: Long,
    val createdAt: Long,
    /** Erwähnungen in [text] (util.Mentions.encode); null = keine. */
    val mentions: String? = null,
    /** Fotos, Videos bzw. Dateien samt Bildunterschriften (data.ScheduledMedia als JSON); null = Text. */
    val media: String? = null,
    /** Im Thread mit dieser Wurzel geplant (data.Threads); null = Haupt-Timeline. */
    val threadRootId: String? = null,
)

/** Reaktion (Emoji) einer Person auf eine Nachricht — höchstens eine je Person und Nachricht. */
@Entity(tableName = "reactions", primaryKeys = ["messageId", "reactorKey"], indices = [Index("messageId")])
data class ReactionEntity(
    val messageId: String,
    val reactorKey: String,
    val emoji: String,
    val at: Long,
    /**
     * Eigenes Emoji eines Netzes (Payload.Reaction.emojiImage, data.CustomEmojis): Datei des Bildes in filesDir/emoji – [emoji]
     * ist dann sein Kurzname („:steamhappy:“) und bleibt die Kennung. null = gewöhnliches Emoji.
     */
    val emojiImage: String? = null,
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
    /**
     * „Einmal ansehen“: wann dieser Empfänger es geöffnet hat; Sprachnachricht: wann er sie zum ersten
     * Mal abgespielt hat (beides nur mit Lesebestätigungen).
     */
    val openedAt: Long? = null,
    /**
     * Zustellweg, wie ihn der Absender kennt (delivery.DeliveryPath): direkt an ein Gerät des Empfängers übergeben
     * (WLAN, Bluetooth, Mesh-Node, feste Adresse) oder nur an andere Geräte zum Weiterreichen; 0 = nichts bekannt.
     */
    @ColumnInfo(defaultValue = "0") val sentPath: Int = 0,
    /** Startwert der Weiterreichungen im Umschlag [envelopeId] (zufällig 0–3); -1 = unbekannt. */
    @ColumnInfo(defaultValue = "-1") val startHops: Int = -1,
    /** Meldung des Empfängers (Payload.Route): Weg der letzten Strecke, wenn der Umschlag weitergereicht ankam; 0 = keine. */
    @ColumnInfo(defaultValue = "0") val routeVia: Int = 0,
    /** Dazu die Zahl der Stationen dazwischen; -1 = unbekannt. */
    @ColumnInfo(defaultValue = "-1") val routeStations: Int = -1,
)

/**
 * Ein Umschlag im lokalen Speicher — eigene (Ausgang) und für andere zwischengespeicherte. [data] (bis 768 KB) steht vor den
 * meisten Spalten: Ohne abdeckenden Index liest jede Abfrage, die eine Spalte dahinter braucht, die Daten jeder Zeile mit. Die
 * Indizes decken deshalb die häufigen Abfragen ganz ab – Inventar beim Verbinden (expiresAt …), Speicher für andere und Ausgang
 * (own, storedAt, size), wartende Geräte und Nachrichten (own, recipientKey …).
 */
@Entity(
    tableName = "envelopes",
    indices = [
        Index("tag"), Index("messageId"),
        Index(value = ["expiresAt", "createdAt", "id", "tag", "receivedFrom", "own"]),
        Index(value = ["own", "storedAt", "size"]),
        Index(value = ["own", "recipientKey", "deviceKey", "messageId", "storedAt", "createdAt", "expiresAt", "transmitted", "mailbox", "id"]),
    ],
)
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
    /**
     * Eigene Umschläge, Mehrgeräte: das Gerät, an das er versiegelt ist ([recipientKey] ist das Konto; auf dessen
     * Hauptgerät derselbe Schlüssel). Danach richten sich Weckruf und Tunnel am Mesh-Node; null = [recipientKey].
     */
    val deviceKey: String? = null,
    /**
     * Eigene Umschläge: im Postfach eines Mesh-Nodes abgelegt? (mesh.MailboxState: 0 = noch nicht, 1 = ja und der Node weckt den
     * Empfänger, 2 = ja, wecken muss weiter der Absender, 3 = nie – etwa von einem Pseudonym.)
     */
    @ColumnInfo(defaultValue = "0") val mailbox: Int = 0,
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
    /** Videoanruf — die Anrufliste zeigt ihn mit Kamera und ruft auch per Video zurück. */
    @ColumnInfo(defaultValue = "0") val video: Boolean = false,
    /**
     * Gruppenanruf: die Gruppe ([peerKey] = wer eingeladen hat bzw. ich). Anruf in einem anderen Netz (Bridge-Link 1.9,
     * networks.NetCalls): immer der Netz-Chat (`x:`-ID, auch bei Einzelchats); [peerKey] ist dann das Gegenüber bzw. im
     * Gruppenanruf der Anrufer (`x:`-Kontakt oder ich).
     */
    val groupId: String? = null,
)

/**
 * Aus der Anrufliste gelöscht (ChatRepository.deleteCalls): Anruf [id] seit [at] – damit ihn weder ein verspäteter Abgleich
 * eines anderen eigenen Geräts noch der Verlauf einer Bridge zurückbringt. [id] = [ALL]: die ganze Liste geleert, alle Anrufe,
 * die bis [at] begannen.
 */
@Entity(tableName = "call_deletions")
data class CallDeletionEntity(
    @PrimaryKey val id: String,
    val at: Long,
) {
    companion object {
        const val ALL = "*"
    }
}

/**
 * Lesestand eines Mitglieds in einer Netz-Gruppe, deren Netz Lesebestätigungen allen zeigt (Matrix, networks.NetReadMarks):
 * [readerKey] (x:-ID) hat bis zur Nachricht [messageId] gelesen, und zwar zum Zeitpunkt [readAt]. Daraus entstehen die
 * Profilbilder an der Nachricht wie bei Element. [messageTime] ist die Zeit der Nachricht: Ein späteres „gelesen bis …“ zu
 * einer älteren Nachricht setzt den Stand nicht zurück.
 */
@Entity(tableName = "net_read_marks", primaryKeys = ["conversationId", "readerKey"])
data class NetReadMarkEntity(
    val conversationId: String,
    val readerKey: String,
    val messageId: String,
    val messageTime: Long,
    val readAt: Long,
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

/** Foto oder Sprachnachricht einer Nachricht (Mehrgeräte: nachladen in voller Größe). */
data class MessageMedia(val id: String, val kind: Int, val mediaPath: String?)

/** Mehrgeräte Phase 5b: eine Nachricht für den Lückenfüller – Chat, gesendet laut Absender und was ihren Zustand ausmacht. */
data class GapRow(
    val id: String,
    val conversationId: String,
    val sentAt: Long,
    val outgoing: Boolean,
    val kind: Int,
    val deleted: Boolean,
    val editedAt: Long,
    val read: Boolean,
    val played: Boolean,
    val viewOnce: Boolean,
    val viewedAt: Long,
    val status: Int,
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

/**
 * Weckbares Gerät (siehe ContactDao.observePushEndpoints): [key] = Geräteschlüssel – beim Hauptgerät eines Kontakts sein
 * Konto (D0 = A), sonst der Schlüssel eines Zweitgeräts bzw. eigenen Geräts.
 */
data class PushTarget(val key: String, val pushEndpoint: String)

/** Umfrage zu einer Nachricht (die Frage ist der Nachrichtentext). */
@Entity(tableName = "polls")
data class PollEntity(
    @PrimaryKey val messageId: String,
    /** Antworten als JSON-Liste. */
    val options: String,
    /** Mehrere Antworten wählbar. */
    val multiple: Boolean,
    /** Ende der Laufzeit in der Uhr des Erstellers (0 = ohne); danach stimmt dieses Gerät nicht mehr ab. */
    @ColumnInfo(defaultValue = "0") val endsAt: Long = 0,
    /** Beendet (0 = nein): beim Ersteller beim Beenden, sonst mit dem Endstand ([eu.threedns.meshup.mesh.protocol.Payload.PollClose]). */
    @ColumnInfo(defaultValue = "0") val closedAt: Long = 0,
)

/**
 * Stimme eines Teilnehmers: die gewählten Antworten als Indizes ("0,2"; leer = zurückgezogen).
 * [at] ordnet Änderungen – eine ältere Stimme ersetzt nie eine neuere.
 */
@Entity(tableName = "poll_votes", primaryKeys = ["messageId", "voterKey"], indices = [Index("messageId")])
data class PollVoteEntity(
    val messageId: String,
    val voterKey: String,
    val choices: String,
    val at: Long,
)

object StoryKind {
    const val IMAGE = 0
    const val VIDEO = 1
    /** Nur Text auf farbigem Hintergrund. */
    const val TEXT = 2
}

/** Status (Story): 24 Stunden sichtbar, eigene und die von Kontakten. */
@Entity(tableName = "stories", indices = [Index("authorKey")])
data class StoryEntity(
    @PrimaryKey val id: String,
    val authorKey: String,
    val kind: Int,
    /** Bildunterschrift bzw. Text eines Textstatus. */
    val text: String? = null,
    /** Textstatus: Hintergrundfarbe (ARGB) und Schrift (siehe Stories.FONTS). */
    val background: Int = 0,
    val font: Int = 0,
    /** Textstatus: Schriftgröße relativ zur automatischen (1 = automatisch, siehe Stories.textScale). */
    @ColumnInfo(defaultValue = "1") val textScale: Float = 1f,
    /** Bild bzw. Vorschaubild eines Videos. */
    val mediaPath: String? = null,
    /** Video: P2P-Datei (siehe FileEntity). */
    val fileId: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Int = 0,
    /** Lokale Erstell- bzw. Empfangszeit. */
    val createdAt: Long,
    /** Uhr des Absenders. */
    val sentAt: Long,
    val expiresAt: Long,
    /** Fremder Status schon angesehen. */
    val viewed: Boolean = false,
    /** Status aus einem anderen Netz über eine Bridge: das Netz (etwa „whatsapp“), [authorKey] ist dann eine `x:`-ID. */
    val network: String? = null,
    /**
     * Status im Netz einer Bridge (P6): der Status-Chat (App-ID `x:<b8>:<raum>`) und die Ereignis-ID der Bridge. Bei
     * Status aus dem Netz immer gesetzt; bei eigenen, die auch dorthin gingen, [netChatId] beim Senden und [netEventId],
     * sobald die Bridge ihn bestätigt.
     */
    val netChatId: String? = null,
    val netEventId: String? = null,
    /**
     * Linkvorschau zum ersten Link im Text bzw. in der Bildunterschrift (vom Verfasser, wie an Nachrichten): Link, Titel,
     * Beschreibung und das kleine Bild als Datei.
     */
    val linkUrl: String? = null,
    val linkTitle: String? = null,
    val linkDescription: String? = null,
    val linkImagePath: String? = null,
    /** Der Verfasser erlaubt Speichern und Weiterleiten nicht (Payload.Story.noSave) – bei eigenen: so gepostet. */
    @ColumnInfo(defaultValue = "0") val noSave: Boolean = false,
    /** Erwähnte Kontakte in [text] (Payload.Story.mentions, util.Mentions.encode als JSON); null = keine. */
    val mentions: String? = null,
)

/**
 * Wer einen eigenen Status angesehen hat und ob er ihm gefällt (Herz wie bei WhatsApp). Eigene Likes fremder
 * Status stehen auch hier, mit dem eigenen Schlüssel als [viewerKey]. [likedAt] ordnet die Like-Änderungen in
 * der Uhr des Zuschauers (0 = nie geändert), siehe Stories.mergeView.
 */
@Entity(tableName = "story_views", primaryKeys = ["storyId", "viewerKey"])
data class StoryViewEntity(
    val storyId: String,
    val viewerKey: String,
    val viewedAt: Long,
    @ColumnInfo(defaultValue = "0") val liked: Boolean = false,
    @ColumnInfo(defaultValue = "0") val likedAt: Long = 0,
)

/**
 * Eigener Status aus MeshUp, der auch ins Netz einer Bridge ging (P6): eine Zeile je Status-Chat – bei mehreren eigenen
 * Nummern eines Netzes hat jede ihren eigenen – mit der Kennung der Sendung ([txn]) und, sobald die Bridge ihn bestätigt,
 * der Ereignis-ID dort. [StoryEntity.netChatId] und [StoryEntity.netEventId] spiegeln davon den ersten bestätigten.
 */
@Entity(tableName = "story_net_links", primaryKeys = ["storyId", "netChatId"], indices = [Index("netEventId"), Index("txn")])
data class StoryNetLinkEntity(
    val storyId: String,
    val netChatId: String,
    val txn: String,
    val netEventId: String? = null,
)

/**
 * Ein Notruf (SOS): der eigene oder ein empfangener – Ende-zu-Ende von einem Kontakt, der mich als
 * Notfallkontakt gewählt hat ([direct]), oder aus der Nähe weitergereicht ([nearby]). Zeiten des
 * Absenders ([startedAt]) und lokale Zeiten (Empfang, Aktualisierung, Ende) sind getrennt.
 */
@Entity(tableName = "sos_alerts", indices = [Index("updatedAt")])
data class SosAlertEntity(
    /** 32 Hex-Zeichen, wie im Notruf. */
    @PrimaryKey val id: String,
    val senderKey: String,
    /** Name laut Absender; für Kontakte zeigt die App ihren eigenen Namen. */
    val name: String,
    val own: Boolean = false,
    val text: String? = null,
    /** Beginn (Uhr des Absenders). */
    val startedAt: Long,
    /** Lokal: Auslösen bzw. erster Empfang und letzte Aktualisierung. */
    val receivedAt: Long,
    val updatedAt: Long,
    val seq: Int = 0,
    val latitude: Double? = null,
    val longitude: Double? = null,
    @ColumnInfo(defaultValue = "0") val accuracy: Float = 0f,
    /** Lokal: wann dieser Standort ankam bzw. gemessen wurde; 0 = keiner. */
    @ColumnInfo(defaultValue = "0") val locatedAt: Long = 0,
    /** Lokal: beendet; 0 = läuft. */
    @ColumnInfo(defaultValue = "0") val endedAt: Long = 0,
    /** Kam Ende-zu-Ende als Notfallkontakt (bzw. eigener: ging an Notfallkontakte). */
    @ColumnInfo(defaultValue = "0") val direct: Boolean = false,
    /** Kam über Geräte in der Nähe (bzw. eigener: ging auch an alle in der Nähe). */
    @ColumnInfo(defaultValue = "0") val nearby: Boolean = false,
    /** So oft wurde er bis hierher weitergereicht. */
    @ColumnInfo(defaultValue = "0") val hops: Int = 0,
    /** Eigene Antwort: 0 = keine, sonst Payload.SosReply.SEEN bzw. COMING. */
    @ColumnInfo(defaultValue = "0") val response: Int = 0,
    /** Lokal: Alarm zur Kenntnis genommen (Ton aus). */
    @ColumnInfo(defaultValue = "0") val seenAt: Long = 0,
    /**
     * Eigener Notruf: Notfallkontakte, die ihn bekommen haben (Schlüssel, durch Komma getrennt) – das
     * Ende erreicht auch die, die man inzwischen aus den Notfallkontakten entfernt hat.
     */
    @ColumnInfo(defaultValue = "") val recipients: String = "",
)

/** Antwort auf den eigenen Notruf: „Gesehen“ oder „Ich komme“. */
@Entity(tableName = "sos_responses", primaryKeys = ["sosId", "responderKey"])
data class SosResponseEntity(
    val sosId: String,
    val responderKey: String,
    val name: String,
    val kind: Int,
    val at: Long,
)

/**
 * Mehrgeräte: die zuletzt geprüfte Geräteliste eines Kontos (auch die eigene) – Body und Signatur genau wie
 * empfangen bzw. signiert, damit sie sich jederzeit neu prüfen und weitergeben lässt.
 */
@Entity(tableName = "device_lists")
data class DeviceListEntity(
    @PrimaryKey val accountKey: String,
    val version: Long,
    /** Ausgestellt laut Liste (Uhr des Hauptgeräts). */
    val issuedAt: Long,
    val body: ByteArray,
    val signature: ByteArray,
    /** Wann die Liste hier geprüft und übernommen wurde (eigene Uhr). */
    val verifiedAt: Long,
)

/** Wirksame Geräte aus den geprüften Listen. Ein Geräteschlüssel gehört höchstens zu einem Konto (Primärschlüssel). */
@Entity(tableName = "devices", indices = [Index("accountKey")])
data class DeviceEntity(
    @PrimaryKey val deviceKey: String,
    val accountKey: String,
    /** mesh.protocol.DeviceKind. */
    val kind: Int,
    val flags: Int,
    val addedAt: Long,
)

/**
 * Widerrufene Geräteschlüssel je Konto – bleiben für dieses Konto dauerhaft gesperrt, auch wenn sie aus den letzten
 * 32 der Liste fallen.
 */
@Entity(tableName = "revoked_devices", primaryKeys = ["accountKey", "deviceKey"], indices = [Index("deviceKey")])
data class RevokedDeviceEntity(
    val accountKey: String,
    val deviceKey: String,
    /** Wann der Widerruf hier ankam (eigene Uhr). */
    val revokedAt: Long,
    /**
     * War hier als Gerät dieses Kontos bekannt. Nur dann gehört der Schlüssel weiter zu diesem Konto (kein anderes
     * kann ihn übernehmen) und spricht nicht mehr für jemanden; ein Widerruf fremder, nie gesehener Schlüssel
     * könnte sonst anderen Konten Geräte sperren.
     */
    val wasDevice: Boolean,
)

/**
 * Welche Version der eigenen Geräteliste ein Kontakt hat: Sie geht in Umschlägen mit, bis die Zustellquittung
 * sie bestätigt ([ackedVersion]); über eine direkte Verbindung holt er sie sich selbst.
 */
@Entity(tableName = "device_list_shares")
data class DeviceListShareEntity(
    @PrimaryKey val accountKey: String,
    /** Zuletzt in einem Umschlag verschickte Version und dessen ID (bis zur Quittung). */
    val sentVersion: Long = 0,
    val envelopeId: String? = null,
    /** Bestätigt: per Zustellquittung oder über eine direkte Verbindung ausgeliefert. */
    val ackedVersion: Long = 0,
)

/**
 * Mehrgeräte: weitere Umschläge einer Nachricht an Geräte desselben Empfängers. Der erste steht wie bisher in
 * [ReceiptEntity.envelopeId]; Quittungen gelten je Umschlag, das Häkchen zeigt das weiteste Gerät.
 */
@Entity(tableName = "receipt_envelopes", indices = [Index("messageId")])
data class ReceiptEnvelopeEntity(
    @PrimaryKey val envelopeId: String,
    val messageId: String,
    val recipientKey: String,
    /** Startwert der Weiterreichungen in diesem Umschlag (für den Zustellweg, siehe [ReceiptEntity.startHops]); -1 = unbekannt. */
    @ColumnInfo(defaultValue = "-1") val startHops: Int = -1,
)

/**
 * Mehrgeräte Phase 3: Push-Adresse eines einzelnen Geräts – von Zweitgeräten der Kontakte und von den eigenen Geräten.
 * Die Adresse des Hauptgeräts eines Kontakts (D0 = Konto) steht wie bisher in [ContactEntity.pushEndpoint]. Geweckt
 * wird nur, solange das Gerät in der geprüften Liste seines Kontos steht.
 */
@Entity(tableName = "push_endpoints", indices = [Index("accountKey")])
data class PushEndpointEntity(
    @PrimaryKey val deviceKey: String,
    val accountKey: String,
    val endpoint: String,
    /** Wann die Adresse hier ankam (eigene Uhr). */
    val updatedAt: Long,
)

/**
 * Mesh-Nodes eines Gegenübers ([key] = Konto bzw. Gerät): Teilt man keinen Node mit ihm, verbindet sich die App bei Bedarf als
 * Gast mit einem davon (mesh.NodeHints, mesh.GuestNodes). [nodes] kommagetrennt („host:port“), [source] = woher
 * (NodeHints.SOURCE_*: das Gegenüber selbst vor Kontaktkarte vor Gruppenstand), [version] = Zeitpunkt laut Gegenüber (neuere
 * Angaben ersetzen ältere, auch wenn Umschläge vertauscht ankommen), [updatedAt] = wann hier gespeichert (eigene Uhr).
 */
@Entity(tableName = "peer_nodes")
data class PeerNodesEntity(
    @PrimaryKey val key: String,
    val nodes: String,
    val source: Int,
    val version: Long,
    val updatedAt: Long,
    /**
     * Postfächer dieses Geräts auf seinen Nodes samt Ablage-Token für uns (mesh.MailboxRules.encodeHints) – nur aus seinen eigenen
     * Angaben (Profil, Node-Hinweis); null = nichts bekannt.
     */
    val mailboxes: String? = null,
)

/**
 * Mehrgeräte Phase 3, Brücke zu älteren Gegenübern: Umschläge, die über das Hauptgerät laufen.
 *
 * Auf dem Zweitgerät ([origin] = null): Umschlag [envelopeId] ans Hauptgerät soll [recipientKey] erreichen – solange er
 * nicht quittiert ist, „wartet auf das Hauptgerät“. Auf dem Hauptgerät ([origin] = Zweitgerät): Umschlag [envelopeId] an
 * [recipientKey] hat es im Auftrag von [origin] versiegelt; die Zustellung meldet es den eigenen Geräten
 * (Payload.OwnReceipt). [messageId] = Nachricht bzw. Kennung des Umschlags.
 */
@Entity(tableName = "own_relays", primaryKeys = ["envelopeId", "recipientKey"], indices = [Index("messageId")])
data class OwnRelayEntity(
    val envelopeId: String,
    val recipientKey: String,
    val messageId: String?,
    val origin: String?,
    val createdAt: Long,
)

/**
 * Mehrgeräte Phase 4: logische Uhr je abgeglichenem Wert ([item], etwa „contact:<Schlüssel>:alias“, „chat:<ID>:muted“,
 * „setting:readReceipts“, „profile“) – der Zeitstempel der letzten bekannten Änderung, eigener wie von einem anderen
 * eigenen Gerät. Eine ältere Änderung überholt nie eine neuere (devices.LogicalClock). Nur mit mehreren eigenen Geräten.
 */
@Entity(tableName = "own_clocks")
data class OwnClockEntity(
    @PrimaryKey val item: String,
    val at: Long,
)

/**
 * Mehrgeräte Phase 4: Abgleich-Zustand einer Nachricht, die hier noch fehlt ([kind], siehe devices.OwnPending) – „gelesen“,
 * „abgespielt“ bzw. „geöffnet“ oder „für mich gelöscht“ auf einem anderen eigenen Gerät, oder ein Zustellstand einer eigenen
 * Nachricht bei [recipient] (sonst ""), deren Abgleich noch unterwegs ist. Kommt die Nachricht, gilt er sofort; nach
 * devices.OwnPending.TTL_MS verfällt er.
 */
@Entity(tableName = "own_pending", primaryKeys = ["messageId", "kind", "recipient"], indices = [Index("createdAt")])
data class OwnPendingEntity(
    val messageId: String,
    val kind: Int,
    val recipient: String,
    /** Zeitpunkt laut meldendem Gerät (bzw. Empfänger). */
    val at: Long,
    /** Wann er hier ankam (eigene Uhr). */
    val createdAt: Long,
)

/**
 * Mehrgeräte Phase 7: Zustellschlüssel eines Pseudonyms ([pseudonym]) je eigenem Gerät – [deliveryKey] gehört dem Gerät
 * [deviceKey]. Andere eigene Geräte mit demselben Pseudonym reichen einander darüber weiter, was an P ging bzw. von P kam
 * (Payload.PseudonymSync). Nur der Zustellschlüssel dieses Geräts hat einen privaten Teil ([sealedPrivateKey], mit dem
 * Keystore versiegelt) – er verlässt das Gerät nie; die übrigen kennt es nur öffentlich. Außerhalb der eigenen Geräte ist
 * keiner bekannt, und nichts davon geht beim Koppeln oder im Backup mit.
 */
@Entity(tableName = "pseudonym_devices", primaryKeys = ["pseudonym", "deliveryKey"], indices = [Index("deliveryKey")])
data class PseudonymDeviceEntity(
    val pseudonym: String,
    val deliveryKey: String,
    val deviceKey: String,
    val sealedPrivateKey: ByteArray? = null,
    val addedAt: Long,
)

/**
 * Netze über eine Bridge (Plan „MeshUp-Bridges“ §5.5–5.7): eine Bridge B, die man über ihren Kopplungslink
 * (meshup://bridge?k&s&a&n&v=1) gekoppelt hat. B ist ein gewöhnlicher Kontakt des Kontos (kein Gerät, steht nie in der
 * eigenen Geräteliste); nur von Bridges in dieser Tabelle nimmt die App Net*-Payloads an. [pairedAt] = 0, solange die
 * Kopplung läuft (NetPair verschickt, noch keine Antwort).
 */
@Entity(tableName = "bridges")
data class BridgeEntity(
    /** Schlüssel B (Hex). */
    @PrimaryKey val key: String,
    /** Name aus dem Kopplungslink bzw. Profil der Bridge. */
    val name: String,
    /** Adressen aus dem Kopplungslink (host:port, durch Komma getrennt). */
    val addresses: String = "",
    /** Konto, das gekoppelt hat (eigenes Konto). */
    val ownerAccount: String,
    /** Wie die Bridge den Besitzer nennt („@a_…:bridge.meshup.invalid“, aus NetHello); leer = unbekannt. */
    val remoteOwner: String = "",
    /** Kopplung bestätigt (eigene Uhr); 0 = läuft noch bzw. abgelehnt ([pairError]). */
    val pairedAt: Long = 0,
    /** Version von meshup-bridge laut NetHello; leer = noch nie verbunden. */
    val version: String = "",
    /** Version des Gateways. */
    val gateway: String = "",
    /** Netzbibliotheken der Bridge (Modul → Version) als JSON-Objekt. */
    val upstream: String = "{}",
    /** Quellcode der Bridge (AGPL §13). */
    val sourceUrl: String = "",
    /** Netze der Bridge (Payload NetNetwork) als JSON-Liste. */
    val networks: String = "[]",
    /** Optionale Teile des Bridge-Links, die beide Seiten können, als JSON-Liste. */
    val features: String = "[]",
    /** Das Gateway ist gerade mit der Bridge verbunden (laut letztem NetHello). */
    val connected: Boolean = false,
    /** Zuletzt etwas von der Bridge gehört (eigene Uhr). */
    val lastSeen: Long = 0,
    /** Kopplung abgelehnt: Grund laut Bridge. */
    val pairError: String? = null,
    val createdAt: Long,
)

/** Ein Login einer Bridge in einem Netz (Payload.NetState), etwa das WhatsApp-Konto des Nutzers. */
@Entity(tableName = "net_logins", primaryKeys = ["bridgeKey", "loginId"])
data class NetLoginEntity(
    val bridgeKey: String,
    val loginId: String,
    val network: String,
    /** Name im Netz (z. B. Telefonnummer oder Profilname). */
    val remoteName: String? = null,
    /** Kennung im Netz (Telefonnummer, Benutzername), soweit bekannt. */
    val remoteProfile: String? = null,
    /** Zustand laut Bridge: CONNECTED, CONNECTING, TRANSIENT_DISCONNECT, BAD_CREDENTIALS, LOGGED_OUT, wa-phone-offline … */
    val state: String,
    /** Fehlercode zum Zustand (z. B. wa-logged-out, wa-temporary-ban). */
    val stateError: String? = null,
    /** Menschenlesbarer Text der Bridge zum Zustand. */
    val stateMessage: String? = null,
    /** Handy im Netz zuletzt gesehen (Zeitpunkt der Meldung „Handy offline“, sonst 0). */
    val phoneLastSeen: Long = 0,
    /** Zeitpunkt des Zustands laut Bridge bzw. eigene Uhr. */
    val updatedAt: Long,
)

/**
 * Ein Kontakt in einem anderen Netz („Ghost“, Payload.NetGhost) – keine MeshUp-Identität, kein Schlüssel, keine
 * Sicherheitsnummer. [id] = `x:<b8>:<netz>:<id>` (networks.NetIds).
 */
@Entity(tableName = "ext_contacts", indices = [Index("bridgeKey")])
data class ExtContactEntity(
    @PrimaryKey val id: String,
    val bridgeKey: String,
    val network: String,
    /** ID des Ghosts bei der Bridge („@netz_…:bridge.meshup.invalid“). */
    val remoteUserId: String,
    val name: String? = null,
    /** Bild bei der Bridge (Medien-URI); null = keins. Geholt wird es per NetCommand „avatar“ ([avatarPath]). */
    val avatar: String? = null,
    /** Kennungen im Netz als JSON-Liste, etwa „tel:+49…“. */
    val identifiers: String = "[]",
    val isBot: Boolean = false,
    /** Verknüpfter MeshUp-Kontakt (später: „auch auf MeshUp – sicher schreiben“); null = keiner. */
    val linkedContactKey: String? = null,
    val updatedAt: Long,
    /** Profilbild hier (zu [avatar] geholt); null = (noch) keins. */
    val avatarPath: String? = null,
    /** Info-Text im Netz („About“) und seit wann er gilt (ms, 0 = unbekannt) – nur, wenn das Netz ihn liefert. */
    val about: String? = null,
    @ColumnInfo(defaultValue = "0") val aboutAt: Long = 0,
    /** Bestätigter Unternehmensname laut Netz (WhatsApp Business); null = keiner. */
    val business: String? = null,
    /** Zuletzt online laut Netz (ms, 0 = unbekannt bzw. nicht freigegeben). */
    @ColumnInfo(defaultValue = "0") val lastSeen: Long = 0,
    /** Wann die Bridge die Info zuletzt abgefragt hat (ms, 0 = nie) – „ghost_info“ höchstens alle paar Stunden. */
    @ColumnInfo(defaultValue = "0") val infoAt: Long = 0,
)
