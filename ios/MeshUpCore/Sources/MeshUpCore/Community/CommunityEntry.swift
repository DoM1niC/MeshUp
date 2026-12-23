import Foundation

/// Eine Karte im Reiter „Communitys“: eine MeshUp-Community oder eine aus einem Netz (Space). Suche und Chips gelten für beide zusammen
/// (networks/CommunityFilter.kt der App): „Alle“, „Ungelesen“ und – ab zwei Quellen – „MeshUp“ und je Netz einer, jeweils mit der Zahl der
/// Communitys mit Ungelesenem.
public enum CommunityEntry: Sendable, Equatable, Identifiable {
    case mesh(CommunityBlock)
    /// [unread] = Chats darin mit Ungelesenem.
    case net(NetCommunityBlock, unread: Int)

    public var id: String {
        switch self {
        case .mesh(let b): "mesh:" + b.id
        case .net(let b, _): b.id
        }
    }

    /// Schlüssel der Quelle: [CommunityFilter.mesh] bzw. „net:<netz>“.
    public var source: String? {
        switch self {
        case .mesh: CommunityFilter.mesh
        case .net(let b, _): b.space.network.isEmpty ? nil : CommunityFilter.net(b.space.network)
        }
    }

    public var name: String {
        switch self {
        case .mesh(let b): b.community.name
        case .net(let b, _): b.space.title
        }
    }

    public var dissolved: Bool { if case .mesh(let b) = self { b.dissolved } else { false } }

    public var lastActivity: Int64 {
        switch self {
        case .mesh(let b): b.lastActivity
        case .net(let b, _): b.lastActivity
        }
    }

    public var hasUnread: Bool {
        switch self {
        case .mesh(let b): CommunityFilter.hasUnread(b)
        case .net(_, let unread): unread > 0
        }
    }

    public var chatIds: [String] {
        switch self {
        case .mesh(let b): b.chats.map(\.id)
        case .net(let b, _): b.chats.map(\.id)
        }
    }

    func matches(_ q: String) -> Bool {
        switch self {
        case .mesh(let b): return CommunityFilter.matches(b, q)
        case .net(let b, _): return ([b.space.title, b.space.topic ?? ""] + b.chats.map(\.title)).contains { TextFold.contains($0, q) }
        }
    }
}

extension NetCommunityBlock {
    /// Ankündigungen und Gruppen.
    public var chats: [NetChatInfo] { (announcements.map { [$0] } ?? []) + groups }
}

extension CommunityFilter {
    /// Chip „MeshUp“.
    public static let mesh = "mesh"

    /// Schlüssel des Chips für das Netz [network].
    public static func net(_ network: String) -> String { "net:" + network }

    /// Netz eines Netz-Schlüssels; nil bei den übrigen.
    public static func network(of key: String) -> String? { key.hasPrefix("net:") && key.count > 4 ? String(key.dropFirst(4)) : nil }

    /// Beide Arten in einer Reihenfolge: Communitys mit Neuem zuerst, dann nach Namen; aufgelöste ganz am Ende.
    public static func merge(_ mesh: [CommunityBlock], _ nets: [(block: NetCommunityBlock, unread: Int)]) -> [CommunityEntry] {
        (mesh.map(CommunityEntry.mesh) + nets.map { .net($0.block, unread: $0.unread) }).sorted { a, b in
            if a.dissolved != b.dissolved { return !a.dissolved }
            if a.lastActivity != b.lastActivity { return a.lastActivity > b.lastActivity }
            return a.name.lowercased() < b.name.lowercased()
        }
    }

    /// Quellen-Chips: MeshUp zuerst, dann die Netze nach [label] – leer, solange alle Communitys aus derselben Quelle kommen.
    public static func sources(_ entries: [CommunityEntry], label: (String) -> String = { $0 }) -> [String] {
        let all = Set(entries.compactMap(\.source))
        guard all.count > 1 else { return [] }
        let nets = all.compactMap(network(of:)).sorted { label($0).lowercased() < label($1).lowercased() }.map(net)
        return (all.contains(mesh) ? [mesh] : []) + nets
    }

    /// Was gerade gilt: [key], solange es den Chip gibt – sonst „Alle“ (etwa wenn die letzte Community eines Netzes ging).
    public static func active(_ key: String, sources: [String]) -> String { key == all || key == unread || sources.contains(key) ? key : all }

    public static func unreadCount(_ entries: [CommunityEntry]) -> Int { entries.filter(\.hasUnread).count }

    /// Je Quelle die Zahl ihrer Communitys mit Ungelesenem.
    public static func unreadBySource(_ entries: [CommunityEntry]) -> [String: Int] {
        entries.filter(\.hasUnread).compactMap(\.source).reduce(into: [:]) { $0[$1, default: 0] += 1 }
    }

    /// Gehört die Community zum Filter [key] (schon [active])?
    public static func passes(_ entry: CommunityEntry, key: String) -> Bool {
        switch key {
        case all: true
        case unread: entry.hasUnread
        default: entry.source == key
        }
    }

    public static func apply(_ entries: [CommunityEntry], key: String, query: String) -> [CommunityEntry] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return entries.filter { passes($0, key: key) && (q.isEmpty || $0.matches(q)) }
    }

    /// Passende Gruppen einer Netz-Community beim Suchen; nil = keine Suche bzw. keine passt (dann die normale Vorschau).
    public static func hits(_ block: NetCommunityBlock, query: String) -> [NetChatInfo]? {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return nil }
        let groups = Array(block.groups.filter { TextFold.contains($0.title, q) }.prefix(maxHitGroups))
        return groups.isEmpty ? nil : groups
    }

    /// Chats der Communitys (Ankündigungen und Gruppen) – für die Nachrichten-Treffer.
    public static func chatIds(_ entries: [CommunityEntry]) -> Set<String> { Set(entries.flatMap(\.chatIds)) }
}
