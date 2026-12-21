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
}
