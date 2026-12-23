import Foundation

/// Eine Gruppe auf diesem Gerät (ConversationEntity vom Typ GROUP in der App). [version] ≤ 0 = Platzhalter einer eigenen
/// Beitrittsanfrage (0 = wartet, -1 = abgelehnt); [active] = man ist Mitglied.
public struct GroupInfo: Sendable, Equatable, Identifiable {
    public var id: String
    public var name: String
    public var version: Int64
    public var active: Bool
    /// Platzhalter: Admin aus dem Einladungslink – nur er liefert den ersten Stand.
    public var peerKey: String?
    /// Einladungsgeheimnis (Hex) – nur Admins und Moderatoren kennen es.
    public var inviteSecret: String?
    public var avatarHash: Data?
    public var bannerHash: Data?
    public var pinAdminsOnly = false
    public var description: String?
    /// Nur Admins (und Moderatoren) senden.
    public var announce = false
    public var communityId: String?
    public var callsOff = false
    /// Anonym beigetreten: eigenes Pseudonym in dieser Gruppe (Hex, ConversationEntity.selfKey); nil = Hauptidentität.
    public var selfKey: String?
    public var createdAt: Int64
    /// Nur in der Chatliste: Name des Absenders der letzten Nachricht.
    public var lastSender: String?

    public init(id: String, name: String, version: Int64, active: Bool, createdAt: Int64) {
        self.id = id
        self.name = name
        self.version = version
        self.active = active
        self.createdAt = createdAt
    }

    public var placeholder: Bool { version <= 0 }
    /// Man ist hier unter einem Pseudonym (anonym beigetreten).
    public var anonymous: Bool { selfKey != nil }
    public var rejected: Bool { version < 0 }
    /// Gruppe mit signierter ID (Moderatoren, Ernennungen).
    public var signed: Bool { GroupStateCodec.isSignedId(id) }
}

/// Mitglied bzw. Gesperrter einer Gruppe (GroupMemberEntity, GroupBanEntity).
public struct GroupMemberInfo: Sendable, Equatable, Identifiable, Hashable {
    public var key: String
    public var name: String
    public var admin = false
    public var anonymous = false
    public var moderator = false

    public init(key: String, name: String, admin: Bool = false, anonymous: Bool = false, moderator: Bool = false) {
        self.key = key
        self.name = name
        self.admin = admin
        self.anonymous = anonymous
        self.moderator = moderator
    }

    public var id: String { key }
}

extension Store {
    /// Tabellen und Spalten des Bereichs Gruppen (group, groupmod, Beitrittslinks …): benannte Schritte, je einmal ausgeführt (Store.migrateFeatures).
    static let groupMigrations: [(name: String, statements: [String])] = [
        (name: "groups-1", statements: [
            """
            CREATE TABLE IF NOT EXISTS groups(
              id TEXT PRIMARY KEY, name TEXT NOT NULL DEFAULT '', version INTEGER NOT NULL DEFAULT 0, active INTEGER NOT NULL DEFAULT 0,
              peer_key TEXT, invite_secret TEXT, avatar_hash BLOB, avatar BLOB, banner_hash BLOB, banner BLOB,
              pin_admins_only INTEGER NOT NULL DEFAULT 0, description TEXT, announce INTEGER NOT NULL DEFAULT 0, community_id TEXT,
              calls_off INTEGER NOT NULL DEFAULT 0, trust BLOB, created_at INTEGER NOT NULL)
            """,
            """
            CREATE TABLE IF NOT EXISTS group_members(
              group_id TEXT NOT NULL, key TEXT NOT NULL, name TEXT NOT NULL DEFAULT '', admin INTEGER NOT NULL DEFAULT 0,
              anonymous INTEGER NOT NULL DEFAULT 0, moderator INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(group_id, key))
            """,
            """
            CREATE TABLE IF NOT EXISTS group_bans(
              group_id TEXT NOT NULL, key TEXT NOT NULL, name TEXT NOT NULL DEFAULT '', at INTEGER NOT NULL, PRIMARY KEY(group_id, key))
            """,
            // Zustellstand eigener Gruppennachrichten je Empfänger (receipts in der App): 0 unterwegs, 1 übergeben, 2 zugestellt,
            // 3 gelesen.
            """
            CREATE TABLE IF NOT EXISTS group_receipts(
              chat TEXT NOT NULL, message_id TEXT NOT NULL, member TEXT NOT NULL, status INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(chat, message_id, member))
            """,
            // Vor dem Gruppenstand angekommene Nachrichten (PendingGroupMessages) – eine Zeile.
            "CREATE TABLE IF NOT EXISTS group_held(id INTEGER PRIMARY KEY, data BLOB NOT NULL)",
            // Absender einer Gruppennachricht (Schlüssel) und Erwähnungen (JSON).
            "ALTER TABLE messages ADD COLUMN sender TEXT",
            "ALTER TABLE messages ADD COLUMN mentions TEXT",
            "CREATE INDEX IF NOT EXISTS messages_id ON messages(id)",
        ]),
        // Anonym beitreten (Groups/Pseudonyms.swift): eigene Pseudonyme – der private Schlüssel mit einem aus der Identität
        // abgeleiteten Schlüssel versiegelt – und das Pseudonym, unter dem man in einer Gruppe ist.
        (name: "groups-2-pseudonyms", statements: [
            """
            CREATE TABLE IF NOT EXISTS group_pseudonyms(
              key TEXT PRIMARY KEY, sealed BLOB NOT NULL, name TEXT NOT NULL DEFAULT '', group_id TEXT NOT NULL, created_at INTEGER NOT NULL)
            """,
            "ALTER TABLE groups ADD COLUMN pseudonym_self TEXT",
        ]),
        // Pseudonyme auf allen eigenen Geräten (Groups/Messenger+PseudonymDevices.swift, PseudonymDeviceEntity der App): je
        // Pseudonym die Zustellschlüssel der Geräte – beim eigenen samt versiegeltem privatem Schlüssel – und was zum
        // Weiterreichen wartet (Groups/Messenger+PseudonymFanout.swift).
        (name: "groups-3-pseudonym-devices", statements: [
            """
            CREATE TABLE IF NOT EXISTS pseudonym_devices(
              pseudonym TEXT NOT NULL, delivery_key TEXT NOT NULL, device_key TEXT NOT NULL, sealed BLOB, added_at INTEGER NOT NULL,
              PRIMARY KEY(pseudonym, delivery_key))
            """,
            """
            CREATE TABLE IF NOT EXISTS pseudonym_fanout(
              id INTEGER PRIMARY KEY AUTOINCREMENT, pseudonym TEXT NOT NULL, chat TEXT NOT NULL, inner BLOB NOT NULL, from_key TEXT)
            """,
        ]),
    ]

    // ---------------------------------------------------------------- Gruppen

    public func group(_ id: String) -> GroupInfo? {
        (try? db.query("SELECT * FROM groups WHERE id = ?", [.text(id)]))?.first.map(Store.groupInfo)
    }

    public func groups() -> [GroupInfo] {
        ((try? db.query("SELECT * FROM groups ORDER BY created_at")) ?? []).map(Store.groupInfo)
    }

    /// Ist [id] eine Gruppe auf diesem Gerät?
    public func isGroup(_ id: String) -> Bool {
        !((try? db.query("SELECT 1 AS x FROM groups WHERE id = ?", [.text(id)])) ?? []).isEmpty
    }

    /// Gruppe speichern – Bilder und Vertrauensdaten bleiben ([setGroupImages], [saveGroupTrust]).
    func upsertGroup(_ g: GroupInfo) {
        try? db.execute("""
            INSERT INTO groups(id, name, version, active, peer_key, invite_secret, avatar_hash, banner_hash, pin_admins_only, description,
                               announce, community_id, calls_off, pseudonym_self, created_at)
            VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET name = excluded.name, version = excluded.version, active = excluded.active,
              peer_key = excluded.peer_key, invite_secret = excluded.invite_secret, avatar_hash = excluded.avatar_hash,
              banner_hash = excluded.banner_hash, pin_admins_only = excluded.pin_admins_only, description = excluded.description,
              announce = excluded.announce, community_id = excluded.community_id, calls_off = excluded.calls_off,
              pseudonym_self = excluded.pseudonym_self
            """, [
                .text(g.id), .text(g.name), .int(g.version), .bool(g.active), .optionalText(g.peerKey), .optionalText(g.inviteSecret),
                g.avatarHash.map { .blob($0) } ?? .null, g.bannerHash.map { .blob($0) } ?? .null, .bool(g.pinAdminsOnly),
                .optionalText(g.description), .bool(g.announce), .optionalText(g.communityId), .bool(g.callsOff), .optionalText(g.selfKey),
                .int(g.createdAt),
            ])
    }

    /// Gruppe ganz vergessen (Verlauf, Mitglieder, Vertrauensdaten).
    func deleteGroup(_ id: String) {
        _ = try? db.transaction {
            for sql in ["DELETE FROM groups WHERE id = ?", "DELETE FROM group_members WHERE group_id = ?", "DELETE FROM group_bans WHERE group_id = ?",
                        "DELETE FROM group_receipts WHERE chat = ?", "DELETE FROM messages WHERE chat = ?", "DELETE FROM chats WHERE chat = ?"] {
                try db.execute(sql, [.text(id)])
            }
        }
    }

    private static func groupInfo(_ r: SQLiteDatabase.Row) -> GroupInfo {
        var g = GroupInfo(id: r.text("id") ?? "", name: r.text("name") ?? "", version: r.int("version"), active: r.bool("active"),
                          createdAt: r.int("created_at"))
        g.peerKey = r.text("peer_key")
        g.inviteSecret = r.text("invite_secret")
        g.avatarHash = r.blob("avatar_hash")
        g.bannerHash = r.blob("banner_hash")
        g.pinAdminsOnly = r.bool("pin_admins_only")
        g.description = r.text("description")
        g.announce = r.bool("announce")
        g.communityId = r.text("community_id")
        g.callsOff = r.bool("calls_off")
        g.selfKey = r.text("pseudonym_self")
        return g
    }

    public func groupMembers(_ id: String) -> [GroupMemberInfo] {
        ((try? db.query("SELECT * FROM group_members WHERE group_id = ? ORDER BY rowid", [.text(id)])) ?? []).map {
            GroupMemberInfo(key: $0.text("key") ?? "", name: $0.text("name") ?? "", admin: $0.bool("admin"), anonymous: $0.bool("anonymous"),
                            moderator: $0.bool("moderator"))
        }
    }

    public func groupBans(_ id: String) -> [GroupMemberInfo] {
        ((try? db.query("SELECT * FROM group_bans WHERE group_id = ? ORDER BY rowid", [.text(id)])) ?? []).map {
            GroupMemberInfo(key: $0.text("key") ?? "", name: $0.text("name") ?? "")
        }
    }

    /// Gruppe samt Mitgliedern und Sperren in einem Zug – endete der Prozess dazwischen, stünde sie sonst ohne Mitglieder da.
    func saveGroup(_ g: GroupInfo, members: [GroupMemberInfo]? = nil, bans: [GroupMemberInfo]? = nil) {
        _ = try? db.transaction {
            upsertGroup(g)
            if let members {
                try db.execute("DELETE FROM group_members WHERE group_id = ?", [.text(g.id)])
                for m in members { try insertMember(g.id, m) }
            }
            if let bans {
                try db.execute("DELETE FROM group_bans WHERE group_id = ?", [.text(g.id)])
                for b in bans { try insertBan(g.id, b) }
            }
        }
    }

    /// Einzelne Mitglieder ändern bzw. hinzufügen (ohne die übrigen anzufassen).
    func upsertGroupMembers(_ groupId: String, _ members: [GroupMemberInfo]) {
        _ = try? db.transaction { for m in members { try insertMember(groupId, m) } }
    }

    func deleteGroupMember(_ groupId: String, _ key: String) {
        try? db.execute("DELETE FROM group_members WHERE group_id = ? AND key = ?", [.text(groupId), .text(key)])
    }

    func upsertGroupBans(_ groupId: String, _ bans: [GroupMemberInfo]) {
        _ = try? db.transaction { for b in bans { try insertBan(groupId, b) } }
    }

    func deleteGroupBan(_ groupId: String, _ key: String) {
        try? db.execute("DELETE FROM group_bans WHERE group_id = ? AND key = ?", [.text(groupId), .text(key)])
    }

    private func insertMember(_ groupId: String, _ m: GroupMemberInfo) throws {
        try db.execute("""
            INSERT INTO group_members(group_id, key, name, admin, anonymous, moderator) VALUES(?, ?, ?, ?, ?, ?)
            ON CONFLICT(group_id, key) DO UPDATE SET name = excluded.name, admin = excluded.admin, anonymous = excluded.anonymous,
              moderator = excluded.moderator
            """, [.text(groupId), .text(m.key), .text(m.name), .bool(m.admin), .bool(m.anonymous), .bool(m.moderator)])
    }

    private func insertBan(_ groupId: String, _ b: GroupMemberInfo) throws {
        try db.execute("INSERT OR REPLACE INTO group_bans(group_id, key, name, at) VALUES(?, ?, ?, ?)",
                       [.text(groupId), .text(b.key), .text(b.name), .int(Store.now())])
    }

    // ---------------------------------------------------------------- Bilder und Vertrauensdaten

    public func groupImages(_ id: String) -> (avatar: Data?, banner: Data?) {
        guard let r = (try? db.query("SELECT avatar, banner FROM groups WHERE id = ?", [.text(id)]))?.first else { return (nil, nil) }
        return (r.blob("avatar"), r.blob("banner"))
    }

    func setGroupAvatar(_ id: String, _ data: Data?) {
        try? db.execute("UPDATE groups SET avatar = ? WHERE id = ?", [data.map { .blob($0) } ?? .null, .text(id)])
    }

    func setGroupBanner(_ id: String, _ data: Data?) {
        try? db.execute("UPDATE groups SET banner = ? WHERE id = ?", [data.map { .blob($0) } ?? .null, .text(id)])
    }

    func groupTrust(_ id: String) -> GroupTrust? {
        GroupTrust.decode((try? db.query("SELECT trust FROM groups WHERE id = ?", [.text(id)]))?.first?.blob("trust"))
    }

    func saveGroupTrust(_ id: String, _ trust: GroupTrust) {
        try? db.execute("UPDATE groups SET trust = ? WHERE id = ?", [.blob(trust.encode()), .text(id)])
    }

    // ---------------------------------------------------------------- Nachrichten in Gruppen

    /// Absender und Erwähnungen einer Gruppennachricht – nach [insert].
    func setGroupMessageInfo(chat: String, id: String, sender: String?, mentions: [Mention]) {
        var mentionsText = SQLiteDatabase.Value.null
        if !mentions.isEmpty, let data = try? JSONEncoder().encode(mentions) { mentionsText = .text(String(decoding: data, as: UTF8.self)) }
        try? db.execute("UPDATE messages SET sender = ?, mentions = ? WHERE chat = ? AND id = ?",
                        [.optionalText(sender), mentionsText, .text(chat), .text(id)])
    }

    /// Erwähnungen einer Nachricht setzen, der Absender bleibt (Gruppen in Netzen, Networks/).
    func setMentions(chat: String, id: String, _ mentions: [Mention]) {
        var text = SQLiteDatabase.Value.null
        if !mentions.isEmpty, let data = try? JSONEncoder().encode(mentions) { text = .text(String(decoding: data, as: UTF8.self)) }
        try? db.execute("UPDATE messages SET mentions = ? WHERE chat = ? AND id = ?", [text, .text(chat), .text(id)])
    }

    /// Absender (nil = eigene) einer Nachricht.
    func messageSender(chat: String, id: String) -> String? {
        (try? db.query("SELECT sender FROM messages WHERE chat = ? AND id = ?", [.text(chat), .text(id)]))?.first?.text("sender")
    }

    /// Nachrichten mit ID [id] in Gruppen-Chats (auch unter „id~absender“ abgelegte).
    func groupMessages(id: String) -> [ChatMessage] {
        let rows = (try? db.query("SELECT m.chat AS chat, m.id AS id FROM messages m JOIN groups g ON g.id = m.chat WHERE m.id = ? OR m.id LIKE ?",
                                  [.text(id), .text(id + "~%")])) ?? []
        return rows.compactMap { r in message(r.text("id") ?? "", chat: r.text("chat") ?? "") }
    }

    /// Eigene Nachrichten in [chat] seit [since] (ms, eigene Uhr), neueste zuerst.
    func outgoingSince(chat: String, since: Int64, limit: Int) -> [ChatMessage] {
        let rows = (try? db.query("SELECT id FROM messages WHERE chat = ? AND outgoing = 1 AND received_at >= ? ORDER BY received_at DESC LIMIT ?",
                                  [.text(chat), .int(since), .int(Int64(limit))])) ?? []
        return rows.compactMap { message($0.text("id") ?? "", chat: chat) }
    }

    func mentions(chat: String, id: String) -> [Mention] {
        guard let text = (try? db.query("SELECT mentions FROM messages WHERE chat = ? AND id = ?", [.text(chat), .text(id)]))?.first?.text("mentions"),
              let data = text.data(using: .utf8) else { return [] }
        return (try? JSONDecoder().decode([Mention].self, from: data)) ?? []
    }

    // ---------------------------------------------------------------- Zustellstand je Empfänger

    /// Empfänger einer eigenen Gruppennachricht eintragen (unterwegs); schon eingetragene bleiben.
    func addGroupReceipts(chat: String, messageId: String, members: [String]) {
        _ = try? db.transaction {
            for m in members {
                try db.execute("INSERT OR IGNORE INTO group_receipts(chat, message_id, member, status) VALUES(?, ?, ?, 0)",
                               [.text(chat), .text(messageId), .text(m)])
            }
        }
    }

    /// Stand eines Empfängers nur nach vorn; liefert true, wenn es ihn gab.
    @discardableResult
    func raiseGroupReceipt(chat: String, messageId: String, member: String, to status: MessageStatus) -> Bool {
        try? db.execute("UPDATE group_receipts SET status = ? WHERE chat = ? AND message_id = ? AND member = ? AND status < ?",
                        [.int(Int64(status.rawValue)), .text(chat), .text(messageId), .text(member), .int(Int64(status.rawValue))])
        return db.changes > 0
    }

    func groupReceipts(chat: String, messageId: String) -> [String: MessageStatus] {
        var out = [String: MessageStatus]()
        for r in (try? db.query("SELECT member, status FROM group_receipts WHERE chat = ? AND message_id = ?", [.text(chat), .text(messageId)])) ?? [] {
            out[r.text("member") ?? ""] = MessageStatus(rawValue: Int(r.int("status"))) ?? .pending
        }
        return out
    }

    /// Eigene Gruppennachrichten in [chat], die [member] zugestellt, aber noch nicht gelesen hat und nicht neuer als [before] sind.
    func deliveredUnreadBefore(chat: String, member: String, before: Int64) -> [String] {
        ((try? db.query("""
            SELECT r.message_id AS id FROM group_receipts r JOIN messages m ON m.chat = r.chat AND m.id = r.message_id
            WHERE r.chat = ? AND r.member = ? AND r.status >= 1 AND r.status < 3 AND m.received_at <= ?
            """, [.text(chat), .text(member), .int(before)])) ?? []).compactMap { $0.text("id") }
    }

    /// Gruppen-Chats, in denen [ids] eigene Nachrichten sind.
    func ownGroupMessages(ids: [String]) -> [ChatMessage] {
        var out = [ChatMessage]()
        for id in ids {
            let rows = (try? db.query("SELECT m.chat AS chat FROM messages m JOIN groups g ON g.id = m.chat WHERE m.id = ? AND m.outgoing = 1",
                                      [.text(id)])) ?? []
            out += rows.compactMap { message(id, chat: $0.text("chat") ?? "") }
        }
        return out
    }

    // ---------------------------------------------------------------- Zurückgehaltene Nachrichten

    func heldGroupMessages() -> Data? {
        (try? db.query("SELECT data FROM group_held WHERE id = 1"))?.first?.blob("data")
    }

    func saveHeldGroupMessages(_ data: Data) { try? writeHeldGroupMessages(data) }

    /// Wie [saveHeldGroupMessages], wirft aber, wenn die Datenbank nicht schreiben konnte.
    func writeHeldGroupMessages(_ data: Data) throws {
        if data.isEmpty {
            try db.execute("DELETE FROM group_held WHERE id = 1")
        } else {
            try db.execute("INSERT OR REPLACE INTO group_held(id, data) VALUES(1, ?)", [.blob(data)])
        }
    }

    /// Gruppen-Chats für die Chatliste (wie [chatSummaries], ohne Kontakte): Kontakt-Attrappe mit Gruppen-ID und -Namen.
    func groupSummaries(now: Int64 = Store.now()) -> [ChatSummary] {
        let all = groups()
        guard !all.isEmpty else { return [] }
        let settings = allChatSettings()
        var out = [ChatSummary]()
        for g in all {
            let last = (try? db.query("""
                SELECT id FROM messages WHERE chat = ? AND (expires_at = 0 OR expires_at > ?) ORDER BY received_at DESC, rowid DESC LIMIT 1
                """, [.text(g.id), .int(now)]))?.first?.text("id").flatMap { message($0, chat: g.id) }
            let unread = Int((try? db.query("SELECT COUNT(*) AS n FROM messages WHERE chat = ? AND outgoing = 0 AND read = 0 AND kind != 1",
                                            [.text(g.id)]))?.first?.int("n") ?? 0)
            let contact = Contact(key: g.id, name: g.name, saved: true, createdAt: g.createdAt)
            var summary = ChatSummary(contact: contact, last: last, unread: unread, settings: settings[g.id] ?? ChatSettings())
            var info = g
            if let key = last?.sender, last?.kind != .system {
                let member = (try? db.query("SELECT name, anonymous FROM group_members WHERE group_id = ? AND key = ?", [.text(g.id), .text(key)]))?.first
                let contactName = self.contact(key).map { $0.alias?.nilIfEmpty ?? $0.name }?.nilIfEmpty
                if member?.bool("anonymous") == true {
                    info.lastSender = Messenger.plainLabel(GroupNote.anonymous(member?.text("name")?.nilIfEmpty))
                } else {
                    info.lastSender = contactName ?? member?.text("name")?.nilIfEmpty ?? String(key.prefix(8))
                }
            }
            summary.group = info
            out.append(summary)
        }
        return out
    }
}
