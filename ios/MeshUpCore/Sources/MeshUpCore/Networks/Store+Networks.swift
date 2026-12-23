import Foundation

/// Eigene, gekoppelte Bridge (BridgeEntity der App).
public struct NetBridge: Codable, Sendable, Equatable, Identifiable {
    public var key: String
    public var name: String
    public var addresses: [String] = []
    /// Gekoppelt seit (ms); 0 = angefragt, noch keine Antwort.
    public var pairedAt: Int64 = 0
    public var pairError: String?
    public var lastSeen: Int64 = 0
    public var version = ""
    public var gateway = ""
    public var sourceUrl = ""
    public var upstream: [NetKeyValue] = []
    public var networks: [NetNetwork] = []
    public var features: [String] = []
    public var connected = false
    /// Eigenes Konto der Bridge (NetHello.owner).
    public var owner = ""
    public var createdAt: Int64

    public var id: String { key }
    public var paired: Bool { pairedAt > 0 }

    public init(key: String, name: String, createdAt: Int64) {
        self.key = key
        self.name = name
        self.createdAt = createdAt
    }

    public func network(_ id: String?) -> NetNetwork? { networks.first { $0.id == id } }
    public func has(_ feature: String) -> Bool { features.contains(feature) }
}

/// Login in einem Netz (NetLoginEntity).
public struct NetLogin: Codable, Sendable, Equatable, Identifiable {
    public var bridge: String
    public var login: String
    public var network: String
    public var remoteName: String?
    public var phone: String?
    public var state: String
    public var error: String?
    public var message: String?
    public var phoneLastSeen: Int64 = 0
    public var updatedAt: Int64

    public var id: String { "\(bridge)/\(login)" }
}

/// Mitglied eines Netz-Chats, wie es hier gebraucht wird: x:-ID (bzw. eigener Schlüssel), Name, Rolle.
public struct NetMemberInfo: Codable, Sendable, Equatable {
    public var key: String
    public var name: String
    public var role: String?
}

/// Ein Chat in einem verbundenen Netz (ConversationEntity mit type NETWORK) – was die Oberfläche braucht.
public struct NetChatInfo: Codable, Sendable, Equatable, Identifiable {
    /// x:-ID hier.
    public var id: String
    public var bridge: String
    /// Chat-ID bei der Bridge.
    public var remoteId: String
    public var network: String
    /// dm, group, space, channel, status …
    public var kind: String
    public var login: String?
    public var title: String
    public var topic: String?
    public var avatar: String?
    /// Einzelchat: x:-ID des Gegenübers.
    public var peer: String?
    public var parent: String?
    public var caps: String?
    public var active = true
    public var blocked = false
    public var announce = false
    public var locked = false
    public var selfAdmin = false
    public var defaultSub = false
    public var readOnly: Bool?
    public var sendRole: String?
    public var memberCount = 0
    public var members: [NetMemberInfo] = []
    /// Eingeladene (Matrix: noch nicht beigetreten) und Gebannte; nil = keine (auch in älteren gespeicherten Ständen).
    public var invited: [NetMemberInfo]?
    public var banned: [NetMemberInfo]?
    public var threadReplies = false
    public var createdAt: Int64
    /// Im Netz archiviert bzw. dort Favorit (zuletzt gemeldet) – nil = noch nichts gemeldet, auch in älteren gespeicherten Ständen.
    public var netArchived: Bool?
    public var netFavorite: Bool?

    public var isDirect: Bool { kind == "dm" }
    /// Nicht in der Chatliste: Space (Community-Hülle) und der Status-Chat.
    public var hidden: Bool { kind == "space" || kind == "status" }
}

/// Kontakt im Netz (ExtContactEntity).
/// Einladungen (Nachrichten-ID → Einladung) und Fehler eigener Sendungen (Nachrichten-ID → Fehlercode) eines Netz-Chats.
public struct NetMessageExtras: Sendable, Equatable {
    public var invites = [String: NetGroupInvite]()
    public var errors = [String: String]()

    public init() {}
}

public struct NetGhostInfo: Codable, Sendable, Equatable, Identifiable {
    public var id: String
    public var bridge: String
    public var network: String
    public var remoteId: String
    public var name: String?
    public var avatar: String?
    public var identifiers: [String] = []
    public var isBot = false
    public var about: String?
    /// Seit wann der Info-Text so lautet (0/nil = unbekannt) und der bestätigte Unternehmensname – beides nur, wenn das Netz es nennt.
    public var aboutAt: Int64?
    public var business: String?
    public var lastSeen: Int64 = 0
}

/// Eigene Nachricht in einem Netz-Chat bzw. eine aus dem Netz: Ereignis-ID, eigene Kennung, Fehler, Einladung.
struct NetMessageRef: Sendable, Equatable {
    var chat: String
    var id: String
    var eventId: String?
    var txn: String?
    var error: String?
}

extension Store {
    /// Tabellen und Spalten des Bereichs verbundene Netze (net-*, über eine eigene Bridge): benannte Schritte, je einmal ausgeführt (Store.migrateFeatures).
    static let netMigrations: [(name: String, statements: [String])] = [
        ("net.1-bridges-chats", [
            "CREATE TABLE net_bridges(key TEXT PRIMARY KEY, data TEXT NOT NULL)",
            "CREATE TABLE net_logins(bridge TEXT NOT NULL, login TEXT NOT NULL, data TEXT NOT NULL, PRIMARY KEY(bridge, login))",
            "CREATE TABLE net_chats(id TEXT PRIMARY KEY, bridge TEXT NOT NULL, remote_id TEXT NOT NULL, hidden INTEGER NOT NULL DEFAULT 0, data TEXT NOT NULL)",
            "CREATE INDEX net_chats_bridge ON net_chats(bridge, remote_id)",
            "CREATE TABLE net_ghosts(id TEXT PRIMARY KEY, bridge TEXT NOT NULL, data TEXT NOT NULL)",
            "CREATE INDEX net_ghosts_bridge ON net_ghosts(bridge)",
            // Ereignis-ID und eigene Kennung (txn) zu Nachrichten in Netz-Chats; Fehler einer eigenen Sendung, Einladung (JSON).
            "CREATE TABLE net_messages(chat TEXT NOT NULL, id TEXT NOT NULL, event_id TEXT, txn TEXT, error TEXT, invite TEXT, PRIMARY KEY(chat, id))",
            "CREATE INDEX net_messages_event ON net_messages(chat, event_id)",
            "CREATE INDEX net_messages_txn ON net_messages(txn)",
        ]),
        ("net.2-stories-reads", [
            // Status aus dem Netz (bzw. eigene, im Netz gepostete): Bridge, Status-Chat und Ereignis-ID zur Status-ID.
            "CREATE TABLE net_stories(story_id TEXT PRIMARY KEY, bridge TEXT NOT NULL, chat TEXT NOT NULL, event_id TEXT NOT NULL, network TEXT NOT NULL)",
            "CREATE INDEX net_stories_bridge ON net_stories(bridge)",
            // Eigene MeshUp-Status, auch ins Netz gesendet (StoryNetLinkEntity): je Status-Chat (eigene Nummer) Kennung der
            // Sendung und, sobald bestätigt, Ereignis-ID – für Löschen und „gesehen von“.
            """
            CREATE TABLE net_story_sends(story_id TEXT NOT NULL, chat TEXT NOT NULL, txn TEXT NOT NULL, event_id TEXT,
                                         PRIMARY KEY(story_id, chat))
            """,
            "CREATE INDEX net_story_sends_txn ON net_story_sends(txn)",
            // Netz-Gruppen: seit wann ein Mitglied beim „gelesen von allen“ zählt (NetReceipts.joinedAt) …
            "CREATE TABLE net_members(chat TEXT NOT NULL, member TEXT NOT NULL, joined_at INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(chat, member))",
            // … und bis wohin es gelesen hat (neuester Stand je Mitglied, NetReadMarks).
            """
            CREATE TABLE net_read_marks(chat TEXT NOT NULL, member TEXT NOT NULL, up_to INTEGER NOT NULL, message_id TEXT NOT NULL,
                                        read_at INTEGER NOT NULL, PRIMARY KEY(chat, member))
            """,
        ]),
        ("net.3-space-invites", [
            // Einladungen in Communitys der Netze (spaceinvite.v1), bis sie beantwortet sind bzw. der Space da ist.
            "CREATE TABLE net_space_invites(id TEXT PRIMARY KEY, data TEXT NOT NULL)",
        ]),
    ]

    private static let encoder = JSONEncoder()

    private func encoded<T: Encodable>(_ value: T) -> String {
        (try? Store.encoder.encode(value)).flatMap { String(data: $0, encoding: .utf8) } ?? "{}"
    }

    private func decoded<T: Decodable>(_ type: T.Type, _ text: String?) -> T? {
        text.flatMap { try? JSONDecoder().decode(T.self, from: Data($0.utf8)) }
    }

    // ---------------------------------------------------------------- Bridges

    public func netBridges() -> [NetBridge] {
        ((try? db.query("SELECT data FROM net_bridges")) ?? []).compactMap { decoded(NetBridge.self, $0.text("data")) }
            .sorted { $0.createdAt < $1.createdAt }
    }

    public func netBridge(_ key: String) -> NetBridge? {
        (try? db.query("SELECT data FROM net_bridges WHERE key = ?", [.text(key)]))?.first.flatMap { decoded(NetBridge.self, $0.text("data")) }
    }

    /// Bridge zum Kürzel einer x:-ID.
    func netBridge(tag: String) -> NetBridge? {
        netBridges().first { NetIds.bridgeTag($0.key) == tag }
    }

    func upsertNetBridge(_ b: NetBridge) {
        try? db.execute("INSERT OR REPLACE INTO net_bridges(key, data) VALUES(?, ?)", [.text(b.key), .text(encoded(b))])
    }

    func deleteNetBridge(_ key: String) {
        try? db.execute("DELETE FROM net_bridges WHERE key = ?", [.text(key)])
    }

    // ---------------------------------------------------------------- Logins

    public func netLogins(_ bridge: String? = nil) -> [NetLogin] {
        let rows = bridge.map { (try? db.query("SELECT data FROM net_logins WHERE bridge = ?", [.text($0)])) ?? [] }
            ?? ((try? db.query("SELECT data FROM net_logins")) ?? [])
        return rows.compactMap { decoded(NetLogin.self, $0.text("data")) }.sorted { $0.updatedAt < $1.updatedAt }
    }

    func netLogin(_ bridge: String, _ login: String) -> NetLogin? {
        (try? db.query("SELECT data FROM net_logins WHERE bridge = ? AND login = ?", [.text(bridge), .text(login)]))?.first
            .flatMap { decoded(NetLogin.self, $0.text("data")) }
    }

    func upsertNetLogin(_ l: NetLogin) {
        try? db.execute("INSERT OR REPLACE INTO net_logins(bridge, login, data) VALUES(?, ?, ?)", [.text(l.bridge), .text(l.login), .text(encoded(l))])
    }

    func deleteNetLogins(_ bridge: String, login: String? = nil) {
        if let login {
            try? db.execute("DELETE FROM net_logins WHERE bridge = ? AND login = ?", [.text(bridge), .text(login)])
        } else {
            try? db.execute("DELETE FROM net_logins WHERE bridge = ?", [.text(bridge)])
        }
    }

    // ---------------------------------------------------------------- Einladungen in Spaces

    func netSpaceInvites() -> [NetSpaceInvite] {
        ((try? db.query("SELECT data FROM net_space_invites")) ?? []).compactMap { decoded(NetSpaceInvite.self, $0.text("data")) }
            .sorted { $0.sentAt > $1.sentAt }
    }

    func netSpaceInvite(_ id: String) -> NetSpaceInvite? {
        (try? db.query("SELECT data FROM net_space_invites WHERE id = ?", [.text(id)]))?.first.flatMap { decoded(NetSpaceInvite.self, $0.text("data")) }
    }

    func upsertNetSpaceInvite(_ i: NetSpaceInvite) {
        try? db.execute("INSERT OR REPLACE INTO net_space_invites(id, data) VALUES(?, ?)", [.text(i.id), .text(encoded(i))])
    }

    func deleteNetSpaceInvite(_ id: String) {
        try? db.execute("DELETE FROM net_space_invites WHERE id = ?", [.text(id)])
    }

    // ---------------------------------------------------------------- Chats

    public func netChat(_ id: String) -> NetChatInfo? {
        guard id.isNetChat else { return nil }
        return (try? db.query("SELECT data FROM net_chats WHERE id = ?", [.text(id)]))?.first.flatMap { decoded(NetChatInfo.self, $0.text("data")) }
    }

    public func netChats(bridge: String? = nil) -> [NetChatInfo] {
        let rows = bridge.map { (try? db.query("SELECT data FROM net_chats WHERE bridge = ?", [.text($0)])) ?? [] }
            ?? ((try? db.query("SELECT data FROM net_chats")) ?? [])
        return rows.compactMap { decoded(NetChatInfo.self, $0.text("data")) }
    }

    func upsertNetChat(_ c: NetChatInfo) {
        try? db.execute("INSERT OR REPLACE INTO net_chats(id, bridge, remote_id, hidden, data) VALUES(?, ?, ?, ?, ?)",
                        [.text(c.id), .text(c.bridge), .text(c.remoteId), .bool(c.hidden), .text(encoded(c))])
    }

    /// Chat samt Verlauf und Einstellungen vergessen.
    func deleteNetChat(_ id: String) {
        try? db.transaction {
            try db.execute("DELETE FROM net_chats WHERE id = ?", [.text(id)])
            try db.execute("DELETE FROM net_messages WHERE chat = ?", [.text(id)])
            try db.execute("DELETE FROM net_members WHERE chat = ?", [.text(id)])
            try db.execute("DELETE FROM net_read_marks WHERE chat = ?", [.text(id)])
        }
        // Der ganze Verlauf, auch Abgelaufenes – nicht nur, was der Chat gerade geladen hätte.
        let ids = ((try? db.query("SELECT id FROM messages WHERE chat = ?", [.text(id)])) ?? []).compactMap { $0.text("id") }
        if !ids.isEmpty { removeMessages(chat: id, ids: ids) }
        // Geplantes, Einstellungen, Favorit, Sperre und Listen dieses Chats gehen mit.
        forgetChat(id)
    }

    // ---------------------------------------------------------------- Kontakte im Netz

    public func netGhost(_ id: String) -> NetGhostInfo? {
        (try? db.query("SELECT data FROM net_ghosts WHERE id = ?", [.text(id)]))?.first.flatMap { decoded(NetGhostInfo.self, $0.text("data")) }
    }

    func upsertNetGhost(_ g: NetGhostInfo) {
        try? db.execute("INSERT OR REPLACE INTO net_ghosts(id, bridge, data) VALUES(?, ?, ?)", [.text(g.id), .text(g.bridge), .text(encoded(g))])
    }

    /// Nur neue Kontakte (Name aus der Mitgliederliste), bekannte bleiben.
    func insertNetGhostIfMissing(_ g: NetGhostInfo) {
        try? db.execute("INSERT OR IGNORE INTO net_ghosts(id, bridge, data) VALUES(?, ?, ?)", [.text(g.id), .text(g.bridge), .text(encoded(g))])
    }

    func deleteNetGhosts(_ bridge: String) {
        try? db.execute("DELETE FROM net_ghosts WHERE bridge = ?", [.text(bridge)])
    }

    public func netGhosts(bridge: String) -> [NetGhostInfo] {
        ((try? db.query("SELECT data FROM net_ghosts WHERE bridge = ?", [.text(bridge)])) ?? []).compactMap { decoded(NetGhostInfo.self, $0.text("data")) }
    }

    // ---------------------------------------------------------------- Nachrichten

    func netRef(chat: String, id: String) -> NetMessageRef? {
        (try? db.query("SELECT * FROM net_messages WHERE chat = ? AND id = ?", [.text(chat), .text(id)]))?.first.map(Store.netRef)
    }

    /// Nachricht zur Ereignis-ID bzw. eigenen Kennung (Echo, Quittung, Antworten).
    func netMessageId(chat: String, eventOrTxn: String) -> String? {
        if message(eventOrTxn, chat: chat) != nil { return eventOrTxn }
        let row = (try? db.query("SELECT id FROM net_messages WHERE chat = ? AND (event_id = ? OR txn = ?) LIMIT 1",
                                 [.text(chat), .text(eventOrTxn), .text(eventOrTxn)]))?.first
        return row?.text("id")
    }

    /// Eigene Sendung über ihre Kennung (in allen Netz-Chats).
    func netRef(txn: String) -> NetMessageRef? {
        (try? db.query("SELECT * FROM net_messages WHERE txn = ? LIMIT 1", [.text(txn)]))?.first.map(Store.netRef)
    }

    /// Ereignis-ID einer Nachricht (eigene nach der Quittung, fremde ist ihre ID).
    func netEventId(chat: String, id: String) -> String? {
        if let ref = netRef(chat: chat, id: id) { return ref.eventId }
        return message(id, chat: chat).map { _ in id }
    }

    func setNetRef(_ r: NetMessageRef) {
        try? db.execute("""
            INSERT INTO net_messages(chat, id, event_id, txn, error) VALUES(?, ?, ?, ?, ?)
            ON CONFLICT(chat, id) DO UPDATE SET event_id = excluded.event_id, txn = excluded.txn, error = excluded.error
            """, [.text(r.chat), .text(r.id), .optionalText(r.eventId), .optionalText(r.txn), .optionalText(r.error)])
    }

    func setNetInvite(chat: String, id: String, _ invite: NetGroupInvite) {
        try? db.execute("""
            INSERT INTO net_messages(chat, id, event_id, invite) VALUES(?, ?, ?, ?)
            ON CONFLICT(chat, id) DO UPDATE SET invite = excluded.invite
            """, [.text(chat), .text(id), .text(id), .text(encoded(invite))])
    }

    public func netInvite(chat: String, id: String) -> NetGroupInvite? {
        (try? db.query("SELECT invite FROM net_messages WHERE chat = ? AND id = ?", [.text(chat), .text(id)]))?.first
            .flatMap { decoded(NetGroupInvite.self, $0.text("invite")) }
    }

    /// Fehler einer eigenen Sendung (für den Hinweis an der Blase).
    public func netSendError(chat: String, id: String) -> String? { netRef(chat: chat, id: id)?.error }

    /// Einladungen und Sendefehler aller Nachrichten eines Chats auf einmal (für den offenen Chat).
    public func netExtras(chat: String) -> NetMessageExtras {
        var out = NetMessageExtras()
        let rows = (try? db.query("SELECT id, error, invite FROM net_messages WHERE chat = ? AND (error IS NOT NULL OR invite IS NOT NULL)",
                                  [.text(chat)])) ?? []
        for r in rows {
            guard let id = r.text("id") else { continue }
            if let error = r.text("error") { out.errors[id] = error }
            if let invite = decoded(NetGroupInvite.self, r.text("invite")) { out.invites[id] = invite }
        }
        return out
    }

    private static func netRef(_ r: SQLiteDatabase.Row) -> NetMessageRef {
        NetMessageRef(chat: r.text("chat") ?? "", id: r.text("id") ?? "", eventId: r.text("event_id"), txn: r.text("txn"), error: r.text("error"))
    }

    /// Neueste fremde Nachricht im Chat (für NetRead).
    /// In der Haupt-Timeline bzw. im Thread [thread]: Die Netze zählen „gelesen bis“ für beide getrennt.
    func newestIncoming(chat: String, thread: String? = nil) -> ChatMessage? {
        let line = thread == nil ? "(thread IS NULL OR thread = id)" : "thread = ? AND thread != id"
        return (try? db.query("SELECT id FROM messages WHERE chat = ? AND outgoing = 0 AND kind != 1 AND \(line) ORDER BY received_at DESC, rowid DESC LIMIT 1",
                              [.text(chat)] + (thread.map { [.text($0)] } ?? [])))?
            .first.flatMap { message($0.text("id") ?? "", chat: chat) }
    }

    /// Zusammenfassungen der Netz-Chats für die Chatliste (wie groupSummaries): Attrappe als Kontakt mit x:-ID und Titel.
    func netSummaries(now: Int64 = Store.now()) -> [ChatSummary] {
        let all = netChats().filter { !$0.hidden }
        guard !all.isEmpty else { return [] }
        let settings = allChatSettings()
        var out = [ChatSummary]()
        for c in all {
            let last = (try? db.query("""
                SELECT id FROM messages WHERE chat = ? AND (expires_at = 0 OR expires_at > ?) ORDER BY received_at DESC, rowid DESC LIMIT 1
                """, [.text(c.id), .int(now)]))?.first?.text("id").flatMap { message($0, chat: c.id) }
            let unread = Int((try? db.query("SELECT COUNT(*) AS n FROM messages WHERE chat = ? AND outgoing = 0 AND read = 0 AND kind != 1",
                                            [.text(c.id)]))?.first?.int("n") ?? 0)
            var contact = Contact(key: c.id, name: c.title, saved: true, createdAt: c.createdAt)
            contact.blocked = c.blocked
            var summary = ChatSummary(contact: contact, last: last, unread: unread, settings: settings[c.id] ?? ChatSettings())
            if !c.isDirect, let last, !last.outgoing, last.kind != .system { summary.netSender = last.sender.flatMap(netGhost)?.name }
            out.append(summary)
        }
        return out
    }
}
