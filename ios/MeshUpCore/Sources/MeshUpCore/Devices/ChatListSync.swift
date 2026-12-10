import Foundation

/// „Eigene Listen“ der Chatliste auf allen eigenen Geräten („own-chat-list“, devices.ChatListSync der App): Je Eintrag (Name,
/// Emoji, Farbe, Reihenfolge, je Chat) gewinnt die letzte Änderung nach der logischen Uhr; gelöscht bleibt gelöscht (der
/// Grabstein ist auf iOS die Uhr „l.del“ in own_clocks). Uhren: `list:<ID>:<Eintrag>`.
public enum ChatListSync {
    public static let name = "l.name"
    public static let emoji = "l.emoji"
    public static let color = "l.color"
    public static let position = "l.pos"
    public static let deleted = "l.del"
    static let memberPrefix = "l.m."

    public static func member(_ chat: String) -> String { memberPrefix + chat }

    public static let clockPrefix = "list:"

    public static func clockItem(_ id: String, _ item: String) -> String { "\(clockPrefix)\(id):\(item)" }
    public static func clockPrefix(_ id: String) -> String { "\(clockPrefix)\(id):" }

    /// Uhr einer Liste? Dann (Liste, Eintrag).
    public static func parseClock(_ item: String) -> (id: String, field: String)? {
        guard item.hasPrefix(clockPrefix) else { return nil }
        let rest = item.dropFirst(clockPrefix.count)
        guard let colon = rest.firstIndex(of: ":") else { return nil }
        let id = String(rest[..<colon]), field = String(rest[rest.index(after: colon)...])
        return validId(id) && validItem(field) ? (id, field) : nil
    }

    public static let maxLists = 200
    public static let maxChats = 1000
    public static let maxClocks = 2048
    public static let maxName = 40
    public static let maxEmoji = 16

    /// Die festen Farben – dieselbe Reihenfolge wie ChatListColors der iOS-App (Index = Farbe hier).
    public static let colors = ["green", "teal", "blue", "indigo", "purple", "pink", "red", "orange", "amber", "brown"]
    public static let defaultColor = "green"

    private static let idPattern = #"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"#
    private static let netChatPattern = #"^x:[0-9a-f]{8}:[A-Za-z0-9._=\-]{1,96}$"#

    public static func validId(_ id: String) -> Bool { id.range(of: idPattern, options: .regularExpression) != nil }

    public static func validChat(_ chat: String) -> Bool {
        chat.isMeshKey || validId(chat) || chat.range(of: netChatPattern, options: .regularExpression) != nil
    }

    public static func validItem(_ item: String) -> Bool {
        [name, emoji, color, position, deleted].contains(item) || (item.hasPrefix(memberPrefix) && validChat(String(item.dropFirst(memberPrefix.count))))
    }

    public static func cleanName(_ raw: String) -> String {
        // Folgen von Steuerzeichen (nur Cc, wie \p{Cntrl}) und Zeilentrennern werden ein Leerzeichen.
        var out = ""
        var inControl = false
        for scalar in raw.unicodeScalars {
            if isControl(scalar) || scalar == "\u{2028}" || scalar == "\u{2029}" {
                if !inControl { out.append(" ") }
                inControl = true
            } else {
                out.unicodeScalars.append(scalar)
                inControl = false
            }
        }
        let trimmed = out.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.count > maxName ? String(trimmed.prefix(maxName)).trimmingCharacters(in: .whitespacesAndNewlines) : trimmed
    }

    /// Ohne Leerraum und Steuerzeichen (Cc – ein Verbinder wie U+200D in Familien-Emojis bleibt).
    public static func cleanEmoji(_ raw: String?) -> String? {
        guard let raw else { return nil }
        var e = ""
        for scalar in raw.unicodeScalars where !CharacterSet.whitespacesAndNewlines.contains(scalar) && !isControl(scalar) { e.unicodeScalars.append(scalar) }
        return e.isEmpty || e.utf16.count > maxEmoji ? nil : e
    }

    private static func isControl(_ s: Unicode.Scalar) -> Bool { s.properties.generalCategory == .control }

    public static func cleanColor(_ raw: String?) -> String { raw.flatMap { colors.contains($0) ? $0 : nil } ?? defaultColor }

    public static func colorName(_ index: Int) -> String { colors.indices.contains(index) ? colors[index] : defaultColor }
    public static func colorIndex(_ name: String) -> Int { colors.firstIndex(of: name) ?? 0 }

    /// Eine Liste ohne Zeitstempel.
    public struct State: Equatable, Sendable {
        public var name: String
        public var emoji = ""
        public var color = ChatListSync.defaultColor
        public var position: Int64 = 0
        public var deleted = false
        public var chats: Set<String> = []

        public init(name: String, emoji: String = "", color: String = ChatListSync.defaultColor, position: Int64 = 0, deleted: Bool = false, chats: Set<String> = []) {
            self.name = name
            self.emoji = emoji
            self.color = color
            self.position = position
            self.deleted = deleted
            self.chats = chats
        }

        public func items() -> [String: String] {
            var map = [ChatListSync.name: name, ChatListSync.color: color, ChatListSync.position: String(position)]
            if !emoji.isEmpty { map[ChatListSync.emoji] = emoji }
            if deleted { map[ChatListSync.deleted] = "1" }
            for c in chats { map[ChatListSync.member(c)] = "1" }
            return map
        }
    }

    public static func stateOf(_ values: [String: String], fallback: State) -> State {
        State(name: values[name] ?? fallback.name, emoji: values[emoji] ?? "", color: values[color].map { cleanColor($0) } ?? fallback.color,
              position: values[position].flatMap { Int64($0) } ?? fallback.position, deleted: values[deleted] != nil,
              chats: Set(values.keys.filter { $0.hasPrefix(memberPrefix) }.map { String($0.dropFirst(memberPrefix.count)) }))
    }

    public struct Merge: Equatable {
        public var state: State
        public var clocks: [String: Int64]
        public var changed: Set<String>
    }

    /// Abgleich [remote] auf die Liste hier ([local], nil = hier unbekannt). Gelöscht bleibt gelöscht – egal, auf welcher Seite.
    public static func merge(local: State?, localClocks: [String: Int64], remote: State, remoteClocks: [String: Int64]) -> Merge {
        let validRemote = remoteClocks.filter { validItem($0.key) }
        guard let local else { return Merge(state: remote, clocks: validRemote, changed: Set(remote.items().keys)) }
        let r = ItemMerge.merge(local: local.items(), localClocks: localClocks, localVersion: 0, remote: remote.items(), remoteClocks: validRemote, remoteVersion: 0)
        var merged = stateOf(r.values, fallback: local)
        if local.deleted || remote.deleted {
            let at = max(localClocks[deleted] ?? 0, validRemote[deleted] ?? 0)
            var clocks = r.clocks
            if at > 0 { clocks[deleted] = at }
            merged.deleted = true
            merged.chats = []
            return Merge(state: merged, clocks: clocks, changed: local.deleted ? [] : [deleted])
        }
        return Merge(state: merged, clocks: r.clocks, changed: r.fromRemote)
    }

    /// Uhren für den Abgleich, die wichtigen zuerst; höchstens [maxClocks].
    public static func ordered(_ state: State, _ clocks: [String: Int64]) -> [(String, Int64)] {
        var current = Set(state.items().keys)
        current.insert(deleted)
        // Feste Einträge vor den Chats, sonst nach Namen (die App behält die Reihenfolge ihrer Map).
        let first = clocks.filter { current.contains($0.key) }
            .sorted { ($0.key.hasPrefix(memberPrefix) ? 1 : 0, $0.key) < ($1.key.hasPrefix(memberPrefix) ? 1 : 0, $1.key) }.map { ($0.key, $0.value) }
        let rest = clocks.filter { !current.contains($0.key) }.sorted { $0.value > $1.value }.map { ($0.key, $0.value) }
        return Array((first + rest).prefix(maxClocks))
    }

    public static func changedItems(_ old: State?, _ new: State) -> Set<String> {
        let before = old?.items() ?? [:]
        let after = new.items()
        return Set(Set(before.keys).union(after.keys).filter { before[$0] != after[$0] })
    }

    public static let positionStep: Int64 = 1024

    /// Neue Reihenfolge der Chips: nur die Listen, deren Zahl sich ändert (die längste schon richtige Folge bleibt).
    public static func reorder(_ current: [(String, Int64)], wanted: [String]) -> [String: Int64] {
        let pos = Dictionary(current, uniquingKeysWith: { a, _ in a })
        var seen = [String]()
        var seenSet = Set<String>()
        for id in wanted where pos[id] != nil && seenSet.insert(id).inserted { seen.append(id) }
        for (id, _) in current.sorted(by: { ($0.1, $0.0) < ($1.1, $1.0) }) where seenSet.insert(id).inserted { seen.append(id) }
        let order = seen
        guard order.count >= 2 else { return [:] }
        let values = order.map { pos[$0]! }
        let keep = longestIncreasing(values)
        var out = [String: Int64]()
        var i = 0
        while i < order.count {
            if keep.contains(i) {
                i += 1
                continue
            }
            var end = i
            while end < order.count && !keep.contains(end) { end += 1 }
            let lo: Int64? = i > 0 ? (out[order[i - 1]] ?? values[i - 1]) : nil
            let hi: Int64? = end < order.count ? values[end] : nil
            let count = end - i
            guard let slots = between(lo, hi, count) else { return renumber(order, pos) }
            for k in 0..<count { out[order[i + k]] = slots[k] }
            i = end
        }
        return out.filter { pos[$0.key] != $0.value }
    }

    private static func between(_ lo: Int64?, _ hi: Int64?, _ count: Int) -> [Int64]? {
        switch (lo, hi) {
        case (nil, nil): return (0..<count).map { Int64($0) * positionStep }
        case (nil, let hi?): return (0..<count).map { hi - Int64(count - $0) * positionStep }
        case (let lo?, nil): return (0..<count).map { lo + Int64($0 + 1) * positionStep }
        case (let lo?, let hi?):
            if hi - lo - 1 < Int64(count) { return nil }
            let gap = (hi - lo) / Int64(count + 1)
            return (0..<count).map { lo + Int64($0 + 1) * gap }
        }
    }

    private static func renumber(_ order: [String], _ pos: [String: Int64]) -> [String: Int64] {
        var out = [String: Int64]()
        for (i, id) in order.enumerated() where pos[id] != Int64(i + 1) * positionStep { out[id] = Int64(i + 1) * positionStep }
        return out
    }

    private static func longestIncreasing(_ values: [Int64]) -> Set<Int> {
        let n = values.count
        guard n > 0 else { return [] }
        var len = [Int](repeating: 1, count: n), prev = [Int](repeating: -1, count: n)
        for i in 0..<n {
            for j in 0..<i where values[j] < values[i] && len[j] + 1 > len[i] {
                len[i] = len[j] + 1
                prev[i] = j
            }
        }
        // Wie maxByOrNull: bei Gleichstand der erste.
        var best = 0
        for i in 1..<max(n, 1) where len[i] > len[best] { best = i }
        var out = Set<Int>()
        while best >= 0 {
            out.insert(best)
            best = prev[best]
        }
        return out
    }

    /// Chats beim Speichern aus der Sicht eines Bildschirms, der nur [shown] kennt: Was er nicht sehen konnte, bleibt.
    public static func keepHidden(current: Set<String>, shown: Set<String>, chosen: [String]) -> Set<String> {
        current.filter { !shown.contains($0) }.union(chosen.filter { validChat($0) })
    }
}
