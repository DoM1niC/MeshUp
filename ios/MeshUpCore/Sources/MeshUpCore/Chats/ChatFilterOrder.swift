import Foundation

/// Reihenfolge der Filter-Chips über der Chatliste wie bei WhatsApp (devices.ChatFilterOrder der App). „Alle“ steht immer vorn;
/// frei sortierbar sind dahinter die eingebauten Filter „Ungelesen“, „Favoriten“, „Gruppen“ ([builtin], feste Schlüssel
/// `@unread`, `@favorites`, `@groups`), die Netz-Chips (WhatsApp, Signal …; fester Schlüssel je Netz `@net:<Netz>`) und die
/// eigenen Listen (Schlüssel = ID der Liste) in einer gemeinsamen Reihenfolge.
///
/// Eine Zahl für alle: Jede Liste trägt ihre Reihenfolge (ChatList.position, abgeglichen über ChatListSync), eingebaute und
/// Netze tragen ihre in den Konto-Einstellungen (AccountSync `chatFilterPos:@unread`, `chatFilterPos:@net:whatsapp` …). Solange
/// niemand einen eingebauten verschoben hat, gilt seine Standardzahl ([defaultPosition]) – weit vor jeder Liste. Ein Netz ohne
/// gespeicherte Zahl steht hinter allen anderen (in der Reihenfolge, in der die Chatliste die Netze nennt); eine Zahl bekommt es
/// erst, wenn das Ordnen sie braucht ([reorder]). Eingebaute und Netze lassen sich ausblenden ([visible]) – beim Netz nur der
/// Chip, seine Chats bleiben unter „Alle“; ein gewählter, der ausgeblendet ist, gilt als „Alle“ ([effective]).
public enum ChatFilterOrder {
    public static let unread = "@unread"
    public static let favorites = "@favorites"
    public static let groups = "@groups"

    /// Die eingebauten Filter in ihrer Standard-Reihenfolge.
    public static let builtin = [unread, favorites, groups]

    /// Vorsilbe des Schlüssels eines Netz-Chips: „@net:whatsapp“.
    public static let netPrefix = "@net:"

    /// Höchstens so viele Netze merkt sich die Reihenfolge (Zahlen und „ausgeblendet“ je höchstens so viele).
    public static let maxNetworks = 64

    /// Standardzahl des ersten eingebauten Filters: weit vor jeder Liste (Listen beginnen bei der Uhrzeit ihres Anlegens).
    public static let defaultBase: Int64 = -(1 << 40)

    private static let network = #"^[a-z0-9]{1,32}$"#

    public static func isBuiltin(_ key: String) -> Bool { builtin.contains(key) }

    /// Schlüssel des Chips für Netz [network] („whatsapp“ → „@net:whatsapp“).
    public static func netKey(_ network: String) -> String { netPrefix + network }

    /// Netz eines Netz-Chips („@net:whatsapp“ → „whatsapp“) – oder nil.
    public static func networkOf(_ key: String) -> String? {
        guard key.hasPrefix(netPrefix) else { return nil }
        let n = String(key.dropFirst(netPrefix.count))
        return n.range(of: network, options: .regularExpression) != nil ? n : nil
    }

    public static func isNetwork(_ key: String) -> Bool { networkOf(key) != nil }

    /// Fester Schlüssel (eingebauter Filter oder Netz)? Nur sie lassen sich ausblenden (eigene Listen löscht man).
    public static func isFixed(_ key: String) -> Bool { isBuiltin(key) || isNetwork(key) }

    /// Taugt [key] als Eintrag einer Reihenfolge (eingebauter Filter, Netz oder ID einer Liste)?
    public static func validKey(_ key: String) -> Bool { isFixed(key) || ChatListSync.validId(key) }

    /// Standardzahl eines eingebauten Filters (in der Reihenfolge von [builtin]).
    public static func defaultPosition(_ key: String) -> Int64 {
        defaultBase + Int64(max(builtin.firstIndex(of: key) ?? 0, 0)) * ChatListSync.positionStep
    }

    /// Zahlen aller eingebauten: gespeicherte ([stored]), sonst die Standardzahl.
    public static func positions(_ stored: [String: Int64]) -> [String: Int64] {
        Dictionary(uniqueKeysWithValues: builtin.map { ($0, stored[$0] ?? defaultPosition($0)) })
    }

    private static func netKeys(_ networks: [String]) -> [String] {
        var seen = Set<String>()
        var out = [String]()
        for n in networks {
            let k = netKey(n)
            guard isNetwork(k), seen.insert(k).inserted else { continue }
            out.append(k)
            if out.count == maxNetworks { break }
        }
        return out
    }

    /// [placed] = Listen, eingebaute und Netze mit gespeicherter Zahl; [unplaced] = Netze ohne – mit einer gedachten Zahl hinter
    /// allen anderen, in der Reihenfolge der Netze.
    private struct Entries {
        var placed: [(String, Int64)]
        var unplaced: [(String, Int64)]
        var all: [(String, Int64)] { placed + unplaced }
    }

    private static func entries(_ lists: [(String, Int64)], _ stored: [String: Int64], _ networks: [String]) -> Entries {
        let nets = netKeys(networks)
        let builtins = builtin.map { ($0, stored[$0] ?? defaultPosition($0)) }
        let placed = lists + builtins + nets.compactMap { k in stored[k].map { (k, $0) } }
        let last = placed.map(\.1).max() ?? 0
        let unplaced = nets.filter { stored[$0] == nil }.enumerated().map { ($0.element, last + Int64($0.offset + 1) * ChatListSync.positionStep) }
        return Entries(placed: placed, unplaced: unplaced)
    }

    private static func sorted(_ entries: [(String, Int64)]) -> [String] {
        entries.sorted { ($0.1, $0.0) < ($1.1, $1.0) }.map(\.0)
    }

    /// Alle sortierbaren Chips in ihrer Reihenfolge – ausgeblendete eingeschlossen. [lists] = eigene Listen (ID, Zahl), [stored] =
    /// gespeicherte Zahlen der eingebauten und Netze, [networks] = Netze, in denen es Chats gibt (nur sie bekommen einen Chip).
    public static func order(_ lists: [(String, Int64)], stored: [String: Int64], networks: [String] = []) -> [String] {
        sorted(entries(lists, stored, networks).all)
    }

    /// Chips über der Chatliste: [order] ohne die ausgeblendeten eingebauten und Netze.
    public static func visible(_ order: [String], hidden: Set<String>) -> [String] { order.filter { !isFixed($0) || !hidden.contains($0) } }

    /// Gewählter eingebauter Filter bzw. Netz-Chip [selected] (nil = „Alle“), wie er gilt: ausgeblendet „Alle“ (nil).
    public static func effective(_ selected: String?, hidden: Set<String>) -> String? { selected.flatMap { hidden.contains($0) ? nil : $0 } }

    /// Neue Zahlen nach dem Ordnen: eigene Listen und feste Schlüssel (eingebaute und Netze) – nur, was sich ändert.
    public struct Moves: Equatable, Sendable {
        public var lists: [String: Int64]
        public var fixed: [String: Int64]
        public var isEmpty: Bool { lists.isEmpty && fixed.isEmpty }
    }

    /// Neue Reihenfolge („Listen ordnen“): [wanted] = Schlüssel in der gewünschten Reihenfolge (unbekannte fallen weg),
    /// [networks] = Netze mit Chats wie bei [order]. Fehlende Listen und eingebaute bleiben dahinter; fehlende Netze bleiben an
    /// ihrem Platz. Alle bekommen gemeinsam so wenige neue Zahlen wie möglich (ChatListSync.reorder); Netze ohne Zahl bekommen
    /// erst eine, wenn etwas zwischen oder hinter sie rückt – dann alle zugleich (ihre gedachte Zahl), damit sie so stehen bleiben.
    public static func reorder(_ lists: [(String, Int64)], stored: [String: Int64], wanted: [String], networks: [String] = []) -> Moves {
        let e = entries(lists, stored, networks)
        let all = e.all
        let keys = Set(all.map(\.0))
        var asked = [String]()
        var askedSet = Set<String>()
        for k in wanted where keys.contains(k) && askedSet.insert(k).inserted { asked.append(k) }
        let now = sorted(all)
        // Netze, die [wanted] nicht nennt, behalten ihren Platz; die übrigen Plätze füllt [wanted] der Reihe nach.
        let kept = Set(now.filter { isNetwork($0) && !askedSet.contains($0) })
        let full: [String]
        if kept.isEmpty {
            full = asked
        } else {
            var rest = (asked + now.filter { !askedSet.contains($0) && !kept.contains($0) }).makeIterator()
            var out = [String]()
            for k in now {
                if kept.contains(k) {
                    out.append(k)
                } else if let next = rest.next() {
                    out.append(next)
                } else {
                    out.append(k)
                }
            }
            full = out
        }
        let moves = ChatListSync.reorder(all, wanted: full)
        if moves.isEmpty { return Moves(lists: [:], fixed: [:]) }
        // Steht danach alles wie gewünscht? Sonst rücken die Netze ohne Zahl mit ihrer gedachten Zahl ein.
        var expected = [String]()
        var expectedSet = Set<String>()
        for k in full + now.filter({ !full.contains($0) }) where expectedSet.insert(k).inserted { expected.append(k) }
        let listsAfter = lists.map { ($0.0, moves[$0.0] ?? $0.1) }
        let storedAfter = stored.merging(moves.filter { isFixed($0.key) }) { _, new in new }
        let result: [String: Int64]
        if order(listsAfter, stored: storedAfter, networks: networks) == expected {
            result = moves
        } else {
            result = Dictionary(e.unplaced, uniquingKeysWith: { a, _ in a }).merging(moves) { _, new in new }
        }
        let listIds = Set(lists.map(\.0))
        return Moves(lists: result.filter { listIds.contains($0.key) }, fixed: result.filter { !listIds.contains($0.key) && isFixed($0.key) })
    }

    /// Zahl einer neuen Liste: hinter allen Chips mit Zahl (auch hinter verschobenen eingebauten und Netzen), mindestens [now].
    public static func newPosition(now: Int64, lists: [Int64], stored: [String: Int64]) -> Int64 {
        let all = lists + Array(positions(stored).values) + stored.filter { isNetwork($0.key) }.map(\.value)
        return max(now, (all.max() ?? 0) + 1)
    }

    /// Gespeicherte Zahlen als Text („@unread=123“, „@net:whatsapp=456“).
    public static func encodePositions(_ positions: [String: Int64]) -> Set<String> {
        let keep = limit(Array(positions.keys))
        return Set(positions.filter { keep.contains($0.key) }.map { "\($0.key)=\($0.value)" })
    }

    /// Umkehrung von [encodePositions]; Unbrauchbares fällt weg.
    public static func decodePositions(_ raw: Set<String>?) -> [String: Int64] {
        var all = [String: Int64]()
        for e in raw ?? [] {
            guard let eq = e.firstIndex(of: "=") else { continue }
            let k = String(e[..<eq])
            guard let v = Int64(e[e.index(after: eq)...]), isFixed(k) else { continue }
            all[k] = v
        }
        let keep = limit(Array(all.keys))
        return all.filter { keep.contains($0.key) }
    }

    /// Ausgeblendete, wie sie gespeichert werden: nur eingebaute und Netze.
    public static func cleanHidden(_ raw: Set<String>?) -> Set<String> { limit(Array(raw ?? [])) }

    /// Feste Schlüssel aus [keys]: alle eingebauten, Netze höchstens [maxNetworks] (nach Namen).
    private static func limit(_ keys: [String]) -> Set<String> {
        Set(keys.filter(isBuiltin)).union(keys.filter(isNetwork).sorted().prefix(maxNetworks))
    }
}
