import Foundation

/// Einträge des Verlaufs, älteste zuerst (ui/chat/ChatItems.kt der App): Nachrichten bzw. Alben, Datums-Chips, der Trenner
/// „ungelesen“, der Hinweis zur Verschlüsselung ganz oben.
public enum ChatItem: Identifiable, Equatable, Sendable {
    case message(Row)
    /// Beginn des Tages (ms).
    case day(Int64)
    case unread(Int)
    case encryption
    /// Thread-Ansicht: „N Antworten“ unter der Wurzel bzw. Platzhalter, wenn es sie hier nicht gibt.
    case threadHeader(Int)
    case threadRootMissing

    /// Eine Nachricht oder ein Album ([parts] = alle Teile der Reihe nach, sonst leer; [message] = der erste).
    ///
    /// Gruppe (ChatItems.clusterGapMs): [first] = oberste Blase (darüber mehr Abstand, außen runde Ecken), [last] = unterste (Zeit und
    /// Häkchen darunter, in Gruppen das Profilbild daneben). [showSender] = Name darüber (nur bei neuem Absender).
    public struct Row: Equatable, Sendable, Identifiable {
        public let message: ChatMessage
        public let parts: [ChatMessage]
        public let first: Bool
        public let last: Bool
        public let showSender: Bool

        public init(message: ChatMessage, parts: [ChatMessage], first: Bool, last: Bool, showSender: Bool) {
            (self.message, self.parts) = (message, parts)
            (self.first, self.last, self.showSender) = (first, last, showSender)
        }

        public var id: String { message.id }

        /// Zeile für Zeit und Häkchen: beim Album die Zeit des letzten Teils und der schlechteste Status aller Teile.
        public var meta: ChatMessage {
            guard parts.count > 1 else { return message }
            var m = message
            m.receivedAt = parts.map(\.receivedAt).max() ?? m.receivedAt
            m.status = parts.map(\.status).min() ?? m.status
            return m
        }

        public var ids: [String] { parts.isEmpty ? [message.id] : parts.map(\.id) }
    }

    public var id: String {
        switch self {
        case .message(let r): return r.id
        case .day(let ms): return "day-\(ms)"
        case .unread: return "unread"
        case .encryption: return "e2e"
        case .threadHeader: return "thread-header"
        case .threadRootMissing: return "thread-root-missing"
        }
    }

    public var row: Row? { if case .message(let r) = self { r } else { nil } }
}

public enum ChatItems {
    /// Höchstens so weit auseinander bilden Nachrichten desselben Absenders eine Gruppe – sonst stünde unter ihr eine Zeit, die für die
    /// oberen nicht stimmt.
    public static let clusterGapMs: Int64 = 3 * 60_000

    /// [messages] älteste zuerst. [names]: Gruppe – Name über neuen Absendern. [unread] Nachrichten waren beim Öffnen ungelesen, die
    /// älteste davon [firstUnread]. [complete]: alles geladen (oben steht dann der Hinweis zur Verschlüsselung). [thread]: nur dieser
    /// Thread, seine Wurzel oben; sonst die Haupt-Timeline ohne Thread-Antworten.
    public static func build(_ messages: [ChatMessage], names: Bool, unread: Int = 0, firstUnread: String? = nil, complete: Bool = true,
                             thread: String? = nil, calendar: Calendar = .current) -> [ChatItem] {
        let shown = messages.filter { m in
            if let thread { return m.thread == thread && m.id != thread }
            return m.thread == nil || m.thread == m.id
        }
        var units = [Unit]()
        units.reserveCapacity(shown.count + 1)
        if let thread, let root = messages.first(where: { $0.id == thread }) { units.append(Unit(parts: [root])) }
        let hasRoot = !units.isEmpty
        // Album: seine Teile werden ein Eintrag an der Stelle des ersten – auch wenn eine andere Nachricht dazwischengeriet.
        var albums = [AlbumKey: Int]()
        for m in shown {
            if let key = AlbumKey(m) {
                if let at = albums[key] {
                    units[at].parts.append(m)
                    continue
                }
                albums[key] = units.count
            }
            units.append(Unit(parts: [m]))
        }
        for i in albums.values { units[i].parts.sort { ($0.media?.album?.index ?? 0) < ($1.media?.album?.index ?? 0) } }

        var days = DayCache(calendar)
        var out = [ChatItem]()
        out.reserveCapacity(units.count + 16)
        if thread != nil {
            // Wurzel unbekannt: Die Antworten bilden trotzdem den Thread, oben der Platzhalter.
            if !hasRoot, complete {
                out.append(.threadRootMissing)
                out.append(.threadHeader(shown.count))
            }
        } else if complete {
            out.append(.encryption)
        }
        var lastDay: Int64?
        for (i, u) in units.enumerated() {
            let day = days.start(of: u.start)
            if day != lastDay { out.append(.day(day)) }
            let unreadHere = firstUnread != nil && u.parts.contains { $0.id == firstUnread }
            if unreadHere, unread > 0 { out.append(.unread(unread)) }
            let older = i > 0 ? units[i - 1] : nil
            let newer = i + 1 < units.count ? units[i + 1] : nil
            // Die Wurzel eines Threads steht für sich – die erste Antwort gehört nicht zu ihrer Gruppe.
            let sameAsOlder = older.map { lastDay == day && Unit.together($0, u) && !(hasRoot && i == 1) } ?? false
            let first = !sameAsOlder || u.start - older!.end > clusterGapMs || unreadHere
            let last = !(newer.map { n in
                days.start(of: n.start) == day && Unit.together(u, n) && !(hasRoot && i == 0) && n.start - u.end <= clusterGapMs
                    && !(firstUnread != nil && n.parts.contains { $0.id == firstUnread })
            } ?? false)
            out.append(.message(.init(message: u.parts[0], parts: u.parts.count > 1 ? u.parts : [], first: first, last: last,
                                      showSender: names && !u.parts[0].outgoing && !sameAsOlder && u.parts[0].kind != .system)))
            // Noch ohne Antworten (gerade „Im Thread antworten“): kein „0 Antworten“.
            if hasRoot, i == 0, !shown.isEmpty { out.append(.threadHeader(shown.count)) }
            lastDay = day
        }
        return out
    }

    /// Zeile, in der [id] steht (Teile eines Albums: dessen Zeile) – Ziel fürs Rollen.
    public static func rowId(of id: String, in items: [ChatItem]) -> String? {
        items.first { $0.row.map { $0.id == id || $0.parts.contains { $0.id == id } } ?? false }?.id
    }

    /// Teile, die als Album erscheinen (albumCandidate der App): Fotos und Videos ohne eigene Bildunterschrift – Bilder mit Text stehen
    /// einzeln, sonst ginge der Text der übrigen Teile unter.
    public static func albumPart(_ m: ChatMessage) -> Bool {
        m.media?.album != nil && !m.deleted && m.text.allSatisfy(\.isWhitespace)
    }

    private struct AlbumKey: Hashable {
        let id: String
        let sender: String?
        let outgoing: Bool

        init?(_ m: ChatMessage) {
            guard ChatItems.albumPart(m), let album = m.media?.album else { return nil }
            (id, sender, outgoing) = (album.id, m.sender, m.outgoing)
        }
    }

    private struct Unit {
        var parts: [ChatMessage]
        var start: Int64 { parts[0].receivedAt }
        var end: Int64 { parts.count == 1 ? parts[0].receivedAt : parts.map(\.receivedAt).max() ?? 0 }

        /// Vom selben Absender und keine Hinweise bzw. Anrufe (die stehen für sich).
        static func together(_ a: Unit, _ b: Unit) -> Bool {
            let x = a.parts[0], y = b.parts[0]
            return x.kind != .system && y.kind != .system && x.outgoing == y.outgoing && x.sender == y.sender
        }
    }

    /// Tagesbeginn je Zeit; der Kalender ist teuer, und aufeinanderfolgende Nachrichten liegen fast immer am selben Tag.
    private struct DayCache {
        let calendar: Calendar
        var start: Int64 = 0
        var end: Int64 = 0

        init(_ calendar: Calendar) { self.calendar = calendar }

        mutating func start(of ms: Int64) -> Int64 {
            if ms >= start && ms < end { return start }
            let day = calendar.dateInterval(of: .day, for: Date(timeIntervalSince1970: Double(ms) / 1000))
                ?? DateInterval(start: Date(timeIntervalSince1970: Double(ms) / 1000), duration: 1)
            start = Int64(day.start.timeIntervalSince1970 * 1000)
            end = Int64(day.end.timeIntervalSince1970 * 1000)
            return start
        }
    }
}
