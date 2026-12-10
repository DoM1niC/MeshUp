import Foundation

/// Eine Community im Reiter „Communitys“ (NetCommunity.Block der App): [announcement] = ihre Ankündigungsgruppe (wenn ich drin
/// bin), [groups] = die übrigen beigetretenen Gruppen (neueste zuerst), [unjoined] = Gruppen laut Community-Stand, in denen ich
/// nicht bin (für die Suche).
public struct CommunityBlock: Sendable, Equatable, Identifiable {
    public var community: CommunityInfo
    public var announcement: ChatSummary?
    public var groups: [ChatSummary]
    public var unjoined: [CommunityFilter.Unjoined]

    public var id: String { community.id }

    public init(community: CommunityInfo, announcement: ChatSummary?, groups: [ChatSummary], unjoined: [CommunityFilter.Unjoined] = []) {
        self.community = community
        self.announcement = announcement
        self.groups = groups
        self.unjoined = unjoined
    }

    /// Die ersten [CommunityFilter.previewGroups] Gruppen – stehen ohne Suche auf der Karte.
    public var preview: [ChatSummary] { Array(groups.prefix(CommunityFilter.previewGroups)) }

    /// Ankündigungen und Gruppen.
    public var chats: [ChatSummary] { (announcement.map { [$0] } ?? []) + groups }

    /// Zahl der Gruppen auf der Karte („Community · 3 Gruppen“): beigetretene samt Ankündigungen.
    public var count: Int { chats.count }

    /// Zuletzt Neues in der Community (für die Reihenfolge der Übersicht).
    public var lastActivity: Int64 { chats.map(CommunityFilter.activity).reduce(community.createdAt, max) }

    /// Chats mit Ungelesenem.
    public var unread: Int { chats.filter { $0.unread > 0 }.count }

    /// Aufgelöst (Grabstein).
    public var dissolved: Bool { community.dissolved }
}

/// Suche und Filter-Chips im Reiter „Communitys“ (networks/CommunityFilter.kt der App): „Alle“ und „Ungelesen“, jeweils mit der
/// Zahl der Communitys mit Ungelesenem – die Chips je Quelle („MeshUp“, Netze) gibt es erst ab zwei Quellen, iOS kennt hier nur
/// MeshUp-Communitys. Gesucht wird gefaltet ([TextFold]: „sud“ findet „Süd“) im Namen der Community, ihrer Beschreibung, den
/// Namen ihrer Gruppen und auch der Gruppen, in denen ich nicht bin (Community-Stand). Beim Suchen zeigt eine Karte die passenden
/// Gruppen ([hits]) statt der neuesten. Aufgelöste Communitys zählen nicht als ungelesen ([hasUnread]) und stehen am Ende
/// ([overview]).
public enum CommunityFilter {
    /// Filter-Schlüssel wie in der App (gemerkt über Neustarts).
    public static let all = "all"
    public static let unread = "unread"

    /// Ab so vielen Einträgen (Ankündigungen und Gruppen) hat die Seite einer Community ein Suchfeld über ihren Gruppen.
    public static let pageSearchMin = 8
    /// So viele passende Gruppen bzw. nicht beigetretene zeigt eine Karte beim Suchen höchstens.
    public static let maxHitGroups = 5
    public static let maxHitUnjoined = 3
    /// Ab so vielen Zeichen sucht der Reiter auch in Nachrichten („Nachrichten in Communitys“).
    public static let minMessageQuery = 2
    /// So viele beigetretene Gruppen zeigt eine Karte ohne Suche.
    public static let previewGroups = 3

    /// Gruppe laut Community-Stand, in der ich nicht bin (auch angefragte, [pending]).
    public struct Unjoined: Sendable, Equatable, Identifiable {
        public var groupId: String
        public var name: String
        public var members: Int
        public var pending: Bool
        public var thumbHash: Data?

        public var id: String { groupId }

        public init(groupId: String, name: String, members: Int = 0, pending: Bool = false, thumbHash: Data? = nil) {
            self.groupId = groupId
            self.name = name
            self.members = members
            self.pending = pending
            self.thumbHash = thumbHash
        }
    }

    /// Passende Gruppen einer Karte beim Suchen: beigetretene ([groups]) und nicht beigetretene ([unjoined]).
    public struct Hits: Sendable, Equatable {
        public var groups: [ChatSummary]
        public var unjoined: [Unjoined]
    }

    // ---------------------------------------------------------------- Übersicht

    /// Name eines Chats wie in der Liste.
    public static func title(_ chat: ChatSummary) -> String { chat.group?.name ?? chat.contact.displayName }

    /// Letzte Aktivität eines Chats wie in der Chatliste.
    public static func activity(_ chat: ChatSummary) -> Int64 { chat.last?.receivedAt ?? chat.contact.createdAt }

    /// Übersicht wie bei WhatsApp: je Community ([communities]) ihre Ankündigungen und Gruppen aus den Chats ([chats]) – nur
    /// Gruppen, die die Community nennt und die selbst die Community nennen, in denen ich bin; ohne gesperrte Chats ([hidden]).
    /// Communitys mit Neuem zuerst, dann nach Namen; aufgelöste ganz am Ende.
    public static func overview(_ communities: [CommunityInfo], chats: [ChatSummary], hidden: Set<String> = []) -> [CommunityBlock] {
        var groups = [String: ChatSummary]()
        for c in chats { if let g = c.group { groups[g.id] = c } }
        let blocks = communities.map { c -> CommunityBlock in
            let children = c.groups.compactMap { e -> ChatSummary? in
                guard let chat = groups[e.groupId], let g = chat.group, g.active, g.communityId == c.id, !hidden.contains(g.id) else { return nil }
                return chat
            }.sorted { activity($0) > activity($1) }
            let announcement = children.first { $0.id == c.announcement }
            let unjoined = c.linked.compactMap { e -> Unjoined? in
                let local = groups[e.groupId]?.group
                let joined = local.map { $0.active && $0.version > 0 } ?? false
                let name = e.name.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !joined, !name.isEmpty else { return nil }
                return Unjoined(groupId: e.groupId, name: e.name, members: e.members, pending: local.map { !$0.active && $0.version == 0 } ?? false,
                                thumbHash: e.thumbHash)
            }
            return CommunityBlock(community: c, announcement: announcement, groups: children.filter { $0.id != announcement?.id }, unjoined: unjoined)
        }
        return blocks.sorted { a, b in
            if a.dissolved != b.dissolved { return !a.dissolved }
            if a.lastActivity != b.lastActivity { return a.lastActivity > b.lastActivity }
            return a.community.name.lowercased() < b.community.name.lowercased()
        }
    }

    // ---------------------------------------------------------------- Chips

    /// Ungelesenes, das zählt: nicht in aufgelösten Communitys.
    public static func hasUnread(_ block: CommunityBlock) -> Bool { block.unread > 0 && !block.dissolved }

    /// Communitys mit Ungelesenem (Zahl am Chip „Ungelesen“).
    public static func unreadCount(_ blocks: [CommunityBlock]) -> Int { blocks.filter(hasUnread).count }

    /// Was gerade gilt: [key], solange es den Chip gibt – sonst „Alle“.
    public static func active(_ key: String) -> String { key == unread ? unread : all }

    /// Gibt es die Chips? Ab zwei Communitys.
    public static func showsChips(_ blocks: [CommunityBlock]) -> Bool { blocks.count > 1 }

    // ---------------------------------------------------------------- Suche

    /// Die Übersicht mit Filter [key] und Suchtext [query].
    public static func apply(_ blocks: [CommunityBlock], key: String, query: String) -> [CommunityBlock] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return blocks.filter { passes($0, key: key) && (q.isEmpty || matches($0, q)) }
    }

    /// Gehört die Community zum Filter [key]?
    public static func passes(_ block: CommunityBlock, key: String) -> Bool {
        active(key) == unread ? hasUnread(block) : true
    }

    /// Passt [q] auf Name oder Beschreibung der Community bzw. den Namen einer ihrer (auch nicht beigetretenen) Gruppen?
    public static func matches(_ block: CommunityBlock, _ q: String) -> Bool {
        if TextFold.contains(block.community.name, q) { return true }
        if TextFold.contains(block.community.description ?? "", q) { return true }
        if block.chats.contains(where: { TextFold.contains(title($0), q) }) { return true }
        return block.unjoined.contains { TextFold.contains($0.name, q) }
    }

    /// Was die Karte beim Suchen [query] statt der neuesten Gruppen zeigt; nil = keine Suche bzw. keine Gruppe passt (dann die
    /// normale Vorschau – etwa wenn nur Name oder Beschreibung der Community passen). Die Ankündigungen bleiben ohnehin oben.
    public static func hits(_ block: CommunityBlock, query: String) -> Hits? {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if q.isEmpty { return nil }
        let groups = Array(block.groups.filter { TextFold.contains(title($0), q) }.prefix(maxHitGroups))
        let rest = Array(block.unjoined.filter { TextFold.contains($0.name, q) }.prefix(maxHitUnjoined))
        return groups.isEmpty && rest.isEmpty ? nil : Hits(groups: groups, unjoined: rest)
    }

    /// Einträge der Seite einer Community nach [query] (gefaltet); [title] = angezeigter Name (Ankündigungen übersetzt).
    public static func filterEntries<T>(_ entries: [T], query: String, title: (T) -> String) -> [T] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return q.isEmpty ? entries : entries.filter { TextFold.contains(title($0), q) }
    }

    /// Chats der Communitys [blocks] (Ankündigungen und Gruppen) – für die Nachrichten-Treffer.
    public static func chatIds(_ blocks: [CommunityBlock]) -> Set<String> {
        Set(blocks.flatMap { $0.chats.map(\.id) })
    }

    /// Sucht der Reiter bei [query] auch in Nachrichten?
    public static func searchesMessages(_ query: String) -> Bool {
        query.trimmingCharacters(in: .whitespacesAndNewlines).count >= minMessageQuery
    }
}

/// Suche unter „Alle Mitglieder“ einer Community (networks/CommunityMembers.search der App): Teile des Namens, ohne Groß/Klein
/// und Akzente („Jose“ findet „José“; „ß“ bleibt) – jedes Wort der Suche muss im Namen stehen; leer = alle.
public enum CommunityMemberSearch {
    public static func search<T>(_ list: [T], query: String, name: (T) -> String) -> [T] {
        let words = fold(query).split(separator: " ").map(String.init).filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
        if words.isEmpty { return list }
        return list.filter { m in
            let n = fold(name(m))
            return words.allSatisfy { n.range(of: $0, options: .literal) != nil }
        }
    }

    /// Kleinbuchstaben ohne diakritische Zeichen (ß bleibt), für Suche und Sortierung.
    public static func fold(_ s: String) -> String {
        var scalars = String.UnicodeScalarView()
        for u in s.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().decomposedStringWithCanonicalMapping.unicodeScalars
        where u.properties.generalCategory != .nonspacingMark {
            scalars.append(u)
        }
        return String(scalars)
    }
}

extension Messenger {
    /// „Nachrichten in Communitys“: Treffer der Textsuche [query] in den Chats [chats] (Ankündigungen und Gruppen der Communitys),
    /// neueste zuerst; erst ab [CommunityFilter.minMessageQuery] Zeichen.
    public func searchCommunityMessages(_ query: String, in chats: Set<String>, limit: Int = 100) -> [ChatMessage] {
        guard CommunityFilter.searchesMessages(query) else { return [] }
        return chats.flatMap { store.search(query, chat: $0, limit: limit) }
            .sorted { $0.receivedAt > $1.receivedAt }
            .prefix(limit)
            .map { $0 }
    }
}
