import Foundation

/// Ein Kontakt – immer ein MeshUp-Konto (64 Hex-Zeichen). [saved] = selbst hinzugefügt; sonst eine Kontaktanfrage bzw. jemand,
/// der uns geschrieben hat. [nodes] und [mailboxes] kommen von ihm selbst (Profil, Node-Hinweis) oder aus seiner Kontaktkarte.
public struct Contact: Sendable, Equatable, Identifiable, Hashable {
    public var key: String
    public var name: String
    public var alias: String?
    public var saved: Bool
    public var blocked: Bool
    public var verified: Bool
    public var nodes: [String]
    public var mailboxes: [MailboxHint]
    public var profileVersion: Int64
    public var profileSentVersion: Int64
    /// „Zuletzt online“ in ms (0 = unbekannt bzw. verborgen).
    public var lastSeen: Int64
    public var createdAt: Int64

    public var id: String { key }

    public var displayName: String {
        if let alias, !alias.isEmpty { return alias }
        if !name.isEmpty { return name }
        return String(key.prefix(8))
    }

    public init(key: String, name: String, saved: Bool, createdAt: Int64) {
        self.key = key
        self.name = name
        self.saved = saved
        self.createdAt = createdAt
        alias = nil
        blocked = false
        verified = false
        nodes = []
        mailboxes = []
        profileVersion = 0
        profileSentVersion = 0
        lastSeen = 0
    }

    public static func == (a: Contact, b: Contact) -> Bool {
        a.key == b.key && a.name == b.name && a.alias == b.alias && a.saved == b.saved && a.blocked == b.blocked
            && a.verified == b.verified && a.nodes == b.nodes && a.mailboxes == b.mailboxes && a.profileVersion == b.profileVersion
            && a.profileSentVersion == b.profileSentVersion && a.lastSeen == b.lastSeen
    }

    public func hash(into hasher: inout Hasher) { hasher.combine(key) }
}

/// Zustand einer eigenen Nachricht: ✓ = an ein Gerät des Empfängers (oder ins Postfach) übergeben, ✓✓ = zugestellt
/// (Umschlag quittiert), blau = gelesen.
public enum MessageStatus: Int, Sendable, Comparable {
    case failed = -1
    case pending = 0
    case sent = 1
    case delivered = 2
    case read = 3

    public static func < (a: MessageStatus, b: MessageStatus) -> Bool { a.rawValue < b.rawValue }
}

public enum MessageKind: Int, Sendable {
    case text = 0
    /// Hinweis im Verlauf („hat dich hinzugefügt“), nicht vom Gegenüber geschrieben.
    case system = 1
    /// Inhalt, den der MVP noch nicht darstellt (Foto, Sprachnachricht …) – [ChatMessage.text] trägt dann einen Hinweis.
    case unsupported = 2
}

public struct ChatMessage: Sendable, Equatable, Identifiable {
    public var id: String
    /// Schlüssel des Gegenübers – ein Einzelchat je Kontakt.
    public var chat: String
    public var outgoing: Bool
    public var kind: MessageKind
    public var text: String
    public var sentAt: Int64
    public var receivedAt: Int64
    public var status: MessageStatus
    public var read: Bool
    public var replyTo: String?
    /// Selbstlöschend: dann (ms) entfernen, 0 = bleibt.
    public var expiresAt: Int64
    public var edited: Bool
    public var deleted: Bool
    /// Reaktionen: Schlüssel des Reagierenden → Emoji (nur die jeweils neueste je Person).
    public var reactions: [String: Reaction] = [:]
    /// Umfrage (Frage in [text]) und Stimmen je Schlüssel; [pollClosedAt] = vom Ersteller beendet (1 = Zeitpunkt nicht bekannt).
    public var poll: PollInfo?
    public var votes: [String: Vote] = [:]
    public var pollClosedAt: Int64 = 0
    public var pollClosed: Bool { pollClosedAt > 0 }
    public var link: LinkPreview?
    /// Thread: ID der Wurzel-Nachricht.
    public var thread: String?
    public var forwarded = false
    /// Für alle angepinnt bis (ms); 0 = nicht.
    public var pinnedUntil: Int64 = 0
    /// Foto (JPEG) und seine Maße; die Bytes liegen in der Tabelle media.
    public var hasImage = false
    public var imageWidth = 0
    public var imageHeight = 0
    /// Status dazu (Messenger+Status): [sharedStory] = in den Chat geteilt, sonst eine Antwort auf diesen Status.
    public var storyId: String?
    public var sharedStory = false
    /// Sprachnachricht, Datei, Standort, Album, Karte, Sticker … (Media/MessageMedia.swift); nil = keine.
    public var media: MessageMedia?
    /// Gruppen: Absender (Schlüssel) einer fremden Nachricht und Erwähnungen „@Name“ im Text (Groups/).
    public var sender: String?
    public var mentions: [Mention] = []
    /// Eigene Emoji eines Netzes im Text (zum Text passend geprüft) und Bilder der Reaktionen je Kurzname (Chats/CustomEmojis.swift).
    public var customEmojis: [CustomEmojis.Span] = []
    public var reactionImages: [String: String] = [:]
    /// Rundnachricht (Broadcast/): ID des Originals – am Original selbst und an seinen Kopien in den Einzelchats.
    public var broadcastId: String?
    /// Kopie einer eigenen Rundnachricht im Einzelchat (Broadcasts.isCopy der App): kleines Megafon an der Blase.
    public var isBroadcastCopy: Bool { outgoing && broadcastId != nil && broadcastId != id }

    public struct Reaction: Codable, Equatable, Sendable {
        public var emoji: String
        public var at: Int64
    }

    public struct Vote: Codable, Equatable, Sendable {
        public var choices: [Int]
        public var at: Int64

        public init(choices: [Int], at: Int64) {
            self.choices = choices
            self.at = at
        }
    }

    public init(id: String, chat: String, outgoing: Bool, kind: MessageKind, text: String, sentAt: Int64, receivedAt: Int64,
                status: MessageStatus, read: Bool, replyTo: String?, expiresAt: Int64, edited: Bool, deleted: Bool) {
        self.id = id
        self.chat = chat
        self.outgoing = outgoing
        self.kind = kind
        self.text = text
        self.sentAt = sentAt
        self.receivedAt = receivedAt
        self.status = status
        self.read = read
        self.replyTo = replyTo
        self.expiresAt = expiresAt
        self.edited = edited
        self.deleted = deleted
    }

    /// Stimmen je Antwort.
    public func voteCounts() -> [Int] {
        guard let poll else { return [] }
        var counts = Array(repeating: 0, count: poll.options.count)
        for v in votes.values { for c in v.choices where c >= 0 && c < counts.count { counts[c] += 1 } }
        return counts
    }
}

/// Einstellungen eines Chats auf diesem Gerät (angeheftet, archiviert, stumm, Entwurf) und der selbstlöschende Timer.
public struct ChatSettings: Sendable, Equatable {
    public var pinned = false
    public var archived = false
    public var mutedUntil: Int64 = 0
    public var draft = ""
    /// Selbstlöschend: Lebensdauer neuer Nachrichten in ms, 0 = aus.
    public var disappearingMs: Int64 = 0
    public var timerAt: Int64 = 0

    public init() {}

    public var muted: Bool { mutedUntil > Store.now() }
}

/// Geplante Nachricht: geht um [sendAt] hinaus (solange die App läuft bzw. beim nächsten Start).
public struct ScheduledMessage: Sendable, Equatable, Identifiable {
    public var id: String
    public var chat: String
    public var text: String
    public var sendAt: Int64
    /// Antwort, Thread, Erwähnungen, Medien und Zeitpunkt des Planens (Chats/Store+Scheduled.swift).
    public var replyTo: String? = nil
    public var thread: String? = nil
    public var mentions: [Mention] = []
    public var media: ScheduledMedia? = nil
    public var createdAt: Int64 = 0
    /// Aus einem Backup und schon überfällig: geht nicht von selbst hinaus (das frühere Handy hat es wohl gesendet).
    public var held = false
}

public struct ChatSummary: Sendable, Equatable, Identifiable {
    public var contact: Contact
    public var last: ChatMessage?
    public var unread: Int
    public var settings = ChatSettings()
    /// Gruppen-Chat (Groups/): [contact] ist dann nur eine Attrappe mit Gruppen-ID und -Namen.
    public var group: GroupInfo?
    /// Broadcast-Liste (Broadcast/): [contact] ist dann nur eine Attrappe mit Listen-ID und -Namen.
    public var broadcast: BroadcastInfo?
    /// Gruppe in einem Netz: Name dessen, von dem [last] kommt.
    public var netSender: String?
    public var id: String { contact.key }
}

/// Eigener bzw. zwischengespeicherter Umschlag (envelopes in der App).
struct StoredEnvelope: Sendable {
    var id: String
    var tag: String
    var ackHash: String
    var createdAt: Int64
    var expiresAt: Int64
    var hops: Int
    var data: Data
    var recipient: String
    /// Nachricht dazu; [receiptTag] für Bestätigungen, nil für Profil und Hinweise.
    var messageId: String?
    var storedAt: Int64
    var transmitted: Bool
    var mailbox: Int
}

/// Postfach-Stand eines eigenen Umschlags (mesh.MailboxState in der App).
enum MailboxState {
    static let open = 0
    /// Abgelegt, der Node weckt den Empfänger.
    static let deposited = 1
    /// Abgelegt, der Node kann nicht wecken.
    static let depositedSelfWake = 2
    static let never = 3
}

/// Kennung reiner Bestätigungen im Speicher (Outbox.RECEIPT_TAG): Lesebestätigung, Zustellweg, Hinweise.
let receiptTag = "receipt"
