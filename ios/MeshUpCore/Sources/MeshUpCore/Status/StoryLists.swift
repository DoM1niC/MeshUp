import Foundation

/// Filter über der Statusliste (StoryLists.filtered der App, P6): alle, nur MeshUp-Kontakte oder nur die Kontakte eines Netzes.
/// Die Chips gibt es nur, solange Status aus einem Netz da sind.
public enum StoryFilter: Hashable, Sendable {
    case all
    case meshup
    /// Netz wie „whatsapp“ (aus der ID des Kontakts im Netz).
    case network(String)
}

/// Ordnung der Statusliste (StoryLists der App), ohne Oberfläche.
public enum StoryLists {
    /// Netz eines Verfassers: Kontakte im Netz heißen „x:<bridge8>:<netz>:<nutzer>“; nil = MeshUp-Kontakt.
    public static func network(ofAuthor key: String) -> String? {
        guard NetIds.isExternal(key) else { return nil }
        let parts = key.split(separator: ":", maxSplits: 3, omittingEmptySubsequences: false)
        guard parts.count == 4, !parts[2].isEmpty else { return nil }
        return String(parts[2])
    }

    /// Netze, aus denen gerade Status da sind (je einmal, sortiert) – nur dann zeigt die Liste ihre Filter.
    public static func networks(_ authors: [String]) -> [String] {
        Array(Set(authors.compactMap(network(ofAuthor:)))).sorted()
    }

    /// Gehört [author] unter [filter] in die Liste?
    public static func matches(_ author: String, _ filter: StoryFilter) -> Bool {
        switch filter {
        case .all: return true
        case .meshup: return network(ofAuthor: author) == nil
        case .network(let n): return network(ofAuthor: author) == n
        }
    }

    /// Ein Filter für ein Netz, das es nicht mehr gibt, gilt nicht mehr (zurück auf „Alle“).
    public static func valid(_ filter: StoryFilter, networks: [String]) -> StoryFilter {
        if case .network(let n) = filter, !networks.contains(n) { return .all }
        if networks.isEmpty { return .all }
        return filter
    }

    /// Wer nach [key] in der Liste [keys] steht – dort läuft der Betrachter weiter; leer, wenn [key] fehlt.
    public static func queueAfter(_ keys: [String], _ key: String) -> [String] {
        keys.firstIndex(of: key).map { Array(keys[($0 + 1)...]) } ?? []
    }

    /// Wer in der Liste vor [key] steht (in Reihenfolge) – „Zurück“ auf dem ersten Status führt dorthin; leer, wenn [key] fehlt.
    public static func queueBefore(_ keys: [String], _ key: String) -> [String] {
        keys.firstIndex(of: key).map { Array(keys[..<$0]) } ?? []
    }

    /// Index des ersten eigenen Status, der neuer ist als [seenUpTo] – sonst 0 (alle gesehen: von vorn; OwnStorySeen).
    public static func firstUnseen(own: [Story], seenUpTo: Int64) -> Int {
        own.firstIndex { $0.createdAt > seenUpTo } ?? 0
    }
}

/// Verfasser im Status-Betrachter (StoryAuthors der App): [current], die davor ([past], der letzte ist der vorige) und die danach
/// ([next]). „Weiter“ nach dem letzten Status geht zum nächsten, „Zurück“ auf dem ersten zum vorigen – dort beim letzten Status.
public struct StoryAuthors: Sendable, Equatable {
    public var current: String
    public var past: [String]
    public var next: [String]

    public init(current: String, past: [String] = [], next: [String] = []) {
        self.current = current
        self.past = past
        self.next = next
    }

    /// Zum nächsten Verfasser, der noch Status hat; nil = keiner mehr (der Betrachter schließt).
    public func forward(_ hasStories: (String) -> Bool) -> StoryAuthors? {
        guard let i = next.firstIndex(where: hasStories) else { return nil }
        return StoryAuthors(current: next[i], past: past + [current] + next[..<i], next: Array(next[(i + 1)...]))
    }

    /// Zum vorigen Verfasser, der noch Status hat; nil = keiner (dann beginnt der erste Status von vorn).
    public func backward(_ hasStories: (String) -> Bool) -> StoryAuthors? {
        guard let i = past.lastIndex(where: hasStories) else { return nil }
        return StoryAuthors(current: past[i], past: Array(past[..<i]), next: [current] + next)
    }
}
