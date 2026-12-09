import Foundation

/// Einladung in eine Gruppe als Link (contact/GroupInvite.kt):
///
///   meshup://join?g=<Gruppen-ID>&s=<Geheimnis>&a=<Admin-Schlüssel>&n=<Gruppenname>
///
/// Wer den Link hat, schickt dem Admin eine Beitrittsanfrage mit dem Geheimnis; dessen Gerät nimmt sie automatisch an, solange
/// der Link gilt und der Anfragende nicht gesperrt ist.
public struct GroupInvite: Equatable, Sendable, Identifiable {
    public static let scheme = "meshup"
    public static let host = "join"
    static let nameMax = 64

    public var groupId: String
    /// Geheimnis (Hex, 16 Byte).
    public var secret: String
    /// Admin, der die Anfrage annimmt (Hex).
    public var adminKey: String
    public var name: String

    public var id: String { "\(groupId)/\(secret)" }

    public init(groupId: String, secret: String, adminKey: String, name: String) {
        self.groupId = groupId
        self.secret = secret
        self.adminKey = adminKey
        self.name = name
    }

    public func toUri() -> String {
        let n = GroupInvite.formEncode(GroupInvite.prefixUtf16(name, GroupInvite.nameMax)).replacingOccurrences(of: "+", with: "%20")
        return "\(GroupInvite.scheme)://\(GroupInvite.host)?g=\(GroupInvite.formEncode(groupId))&s=\(GroupInvite.base64Url(Data(hex: secret) ?? Data()))"
            + "&a=\(GroupInvite.base64Url(Data(hex: adminKey) ?? Data()))&n=\(n)"
    }

    /// Erster gültiger Link in [text].
    public static func find(_ text: String) -> GroupInvite? {
        guard let regex = try? NSRegularExpression(pattern: "meshup://join\\?[A-Za-z0-9_\\-%.~=&+]+") else { return nil }
        let ns = text as NSString
        for match in regex.matches(in: text, range: NSRange(location: 0, length: ns.length)) {
            if let invite = parse(ns.substring(with: match.range)) { return invite }
        }
        return nil
    }

    public static func parse(_ uri: String) -> GroupInvite? {
        let trimmed = uri.trimmingCharacters(in: .whitespacesAndNewlines)
        let prefix = "\(scheme)://\(host)?"
        guard trimmed.lowercased().hasPrefix(prefix) else { return nil }
        let query = trimmed[trimmed.index(trimmed.startIndex, offsetBy: prefix.count)...]
        var params = [String: String]()
        for part in query.split(separator: "&", omittingEmptySubsequences: false) {
            guard let i = part.firstIndex(of: "="), i != part.startIndex else { continue }
            params[String(part[..<i])] = String(part[part.index(after: i)...])
        }
        guard let g = params["g"], let groupId = formDecode(g), let s = params["s"], let secret = base64UrlDecode(s),
              let a = params["a"], let admin = base64UrlDecode(a) else { return nil }
        guard GroupStateCodec.isValidGroupId(groupId), secret.count == 16, admin.count == 32 else { return nil }
        let name = params["n"].flatMap(formDecode) ?? ""
        return GroupInvite(groupId: groupId, secret: secret.hex, adminKey: admin.hex,
                           name: prefixUtf16(name, nameMax).trimmingCharacters(in: .whitespacesAndNewlines))
    }

    /// Wie java.net.URLEncoder (application/x-www-form-urlencoded, UTF-8).
    static func formEncode(_ s: String) -> String {
        var out = ""
        for byte in s.utf8 {
            switch byte {
            case UInt8(ascii: "a")...UInt8(ascii: "z"), UInt8(ascii: "A")...UInt8(ascii: "Z"), UInt8(ascii: "0")...UInt8(ascii: "9"),
                 UInt8(ascii: "."), UInt8(ascii: "-"), UInt8(ascii: "*"), UInt8(ascii: "_"):
                out.append(Character(UnicodeScalar(byte)))
            case UInt8(ascii: " "):
                out.append("+")
            default:
                out += String(format: "%%%02X", byte)
            }
        }
        return out
    }

    /// Wie java.net.URLDecoder: „+“ = Leerzeichen, %XX = Byte; nil bei kaputter Kodierung.
    static func formDecode(_ s: String) -> String? {
        var bytes = [UInt8]()
        var utf8 = Array(s.utf8)[...]
        while let c = utf8.first {
            utf8 = utf8.dropFirst()
            if c == UInt8(ascii: "+") {
                bytes.append(UInt8(ascii: " "))
            } else if c == UInt8(ascii: "%") {
                guard utf8.count >= 2, let v = UInt8(String(decoding: utf8.prefix(2), as: UTF8.self), radix: 16) else { return nil }
                bytes.append(v)
                utf8 = utf8.dropFirst(2)
            } else {
                bytes.append(c)
            }
        }
        return String(bytes: bytes, encoding: .utf8)
    }

    static func base64Url(_ d: Data) -> String {
        d.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    static func base64UrlDecode(_ s: String) -> Data? {
        guard s.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-" || $0 == "_" || $0 == "=") }) else { return nil }
        var b = s.replacingOccurrences(of: "=", with: "").replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while b.count % 4 != 0 { b += "=" }
        return Data(base64Encoded: b)
    }

    /// Höchstens [max] UTF-16-Einheiten (wie Kotlins take), ohne ein Zeichen zu zerteilen.
    static func prefixUtf16(_ s: String, _ max: Int) -> String {
        var count = 0
        var out = ""
        for ch in s {
            count += ch.utf16.count
            if count > max { break }
            out.append(ch)
        }
        return out
    }
}

/// Was mit einer ankommenden Gruppennachricht geschieht (data/PendingGroupMessages.kt GroupArrival).
public enum GroupArrival {
    public enum Action: Sendable { case store, hold, drop }

    /// [known] = die Gruppe gibt es hier; [ours] = als Gruppe (iOS: immer die eigene Identität); [banned]/[member] = der Absender
    /// laut Stand; [version] ≤ 0 = noch kein Stand; [announce] = nur Admins senden, [admin] = Absender ist Admin bzw. Moderator.
    public static func decide(known: Bool, ours: Bool, banned: Bool, member: Bool, version: Int64, main: Bool,
                              announce: Bool = false, admin: Bool = false) -> Action {
        if !known { return main ? .hold : .drop }
        if !ours || banned { return .drop }
        if member && version > 0 { return !announce || admin ? .store : .drop }
        return .hold
    }
}

/// Gruppennachrichten, die vor dem passenden Gruppenstand ankamen (data/PendingGroupMessages.kt) – reine Logik.
public struct PendingGroupMessages: Sendable {
    public static let maxAgeMs: Int64 = 14 * 24 * 3_600_000
    public static let notifyWindowMs: Int64 = 3_600_000
    public static let maxEntries = 200
    public static let maxPerSender = 50
    public static let maxBytes = 8 * 1024 * 1024

    public struct Entry: Codable, Equatable, Sendable {
        public var groupId: String
        public var senderKey: String
        public var messageId: String
        /// Die Nachricht so, wie sie kam (Payload-Kodierung).
        public var payload: Data
        public var receivedAt: Int64
        public var quiet = false

        public init(groupId: String, senderKey: String, messageId: String, payload: Data, receivedAt: Int64, quiet: Bool = false) {
            self.groupId = groupId
            self.senderKey = senderKey
            self.messageId = messageId
            self.payload = payload
            self.receivedAt = receivedAt
            self.quiet = quiet
        }

        func sameMessage(_ o: Entry) -> Bool { groupId == o.groupId && senderKey == o.senderKey && messageId == o.messageId }
    }

    public private(set) var entries: [Entry] = []
    let maxAgeMs: Int64
    let maxEntries: Int
    let maxPerSender: Int
    let maxBytes: Int

    public init(maxAgeMs: Int64 = PendingGroupMessages.maxAgeMs, maxEntries: Int = PendingGroupMessages.maxEntries,
                maxPerSender: Int = PendingGroupMessages.maxPerSender, maxBytes: Int = PendingGroupMessages.maxBytes) {
        self.maxAgeMs = maxAgeMs
        self.maxEntries = maxEntries
        self.maxPerSender = maxPerSender
        self.maxBytes = maxBytes
    }

    public var size: Int { entries.count }
    public var bytes: Int { entries.reduce(0) { $0 + $1.payload.count } }
    public var isEmpty: Bool { entries.isEmpty }

    /// Zurückhalten; dieselbe Nachricht noch einmal ersetzt die frühere. false = zu groß für den ganzen Puffer.
    @discardableResult
    public mutating func add(_ entry: Entry, now: Int64) -> Bool {
        prune(now: now)
        if entry.payload.count > maxBytes { return false }
        entries.removeAll { $0.sameMessage(entry) }
        entries.append(entry)
        let same = entries.indices.filter { entries[$0].groupId == entry.groupId && entries[$0].senderKey == entry.senderKey }
        if same.count > maxPerSender {
            let drop = Set(same.prefix(same.count - maxPerSender))
            entries = entries.enumerated().filter { !drop.contains($0.offset) }.map(\.element)
        }
        while entries.count > maxEntries { entries.removeFirst() }
        var total = bytes
        while total > maxBytes && !entries.isEmpty { total -= entries.removeFirst().payload.count }
        return true
    }

    /// Was in [groupId] jetzt übernommen werden darf (von [members]); was von [banned] kam, fällt weg.
    public mutating func take(_ groupId: String, members: Set<String>, banned: Set<String>, now: Int64) -> [Entry] {
        prune(now: now)
        var ready = [Entry]()
        var rest = [Entry]()
        for e in entries {
            if e.groupId != groupId { rest.append(e); continue }
            if banned.contains(e.senderKey) { continue }
            if members.contains(e.senderKey) { ready.append(e) } else { rest.append(e) }
        }
        entries = rest
        return ready
    }

    /// Der Absender hat Nachrichten gelöscht, bevor sie übernommen waren; true, wenn eine davon wartete.
    @discardableResult
    public mutating func remove(senderKey: String, messageIds: [String]) -> Bool {
        guard !messageIds.isEmpty else { return false }
        let ids = Set(messageIds)
        let before = entries.count
        entries.removeAll { $0.senderKey == senderKey && ids.contains($0.messageId) }
        return entries.count != before
    }

    @discardableResult
    public mutating func prune(now: Int64) -> Bool {
        let before = entries.count
        entries.removeAll { now - $0.receivedAt > maxAgeMs }
        return entries.count != before
    }

    public static func notifies(_ e: Entry, now: Int64) -> Bool { !e.quiet && now - e.receivedAt <= notifyWindowMs }

    public func encode() -> Data { entries.isEmpty ? Data() : ((try? JSONEncoder().encode(entries)) ?? Data()) }

    public static func decode(_ data: Data?, now: Int64) -> PendingGroupMessages {
        var p = PendingGroupMessages()
        if let data, !data.isEmpty, let list = try? JSONDecoder().decode([Entry].self, from: data) {
            for e in list { p.add(e, now: now) }
        }
        p.prune(now: now)
        return p
    }
}

/// Nachreichen an neue Gruppenmitglieder (data/GroupCatchUp.kt).
public enum GroupCatchUp {
    public static let windowMs: Int64 = 24 * 3_600_000
    public static let maxMessages = 50

    public static func since(version: Int64, now: Int64) -> Int64 { max(version, now - windowMs) }

    /// Eigene, gesendete Nachrichten – keine Hinweise, gelöschten, nicht gesendeten oder fehlgeschlagenen.
    public static func eligible(_ m: ChatMessage) -> Bool {
        m.outgoing && !m.deleted && m.sentAt > 0 && m.status != .failed && m.kind != .system
    }

    public static func targets(_ newMembers: [String], haveIt: Set<String>) -> [String] {
        var seen = Set<String>()
        return newMembers.filter { !haveIt.contains($0) && seen.insert($0).inserted }
    }
}

/// Zustand einer eigenen Gruppennachricht aus dem der einzelnen Empfänger (ChatRepository.refreshStatus): gelesen, wenn alle
/// gelesen haben; zugestellt, wenn bei allen angekommen; gesendet, wenn an alle übergeben.
public enum GroupReceipts {
    /// nil ohne Empfänger.
    public static func aggregate(_ states: [MessageStatus]) -> MessageStatus? {
        guard !states.isEmpty else { return nil }
        if states.allSatisfy({ $0 >= .read }) { return .read }
        if states.allSatisfy({ $0 >= .delivered }) { return .delivered }
        if states.allSatisfy({ $0 >= .sent }) { return .sent }
        return .pending
    }
}

extension Mention {
    public static let maxCount = 100
    public static let maxId = 255

    public var end: Int { start + length }

    /// Nur brauchbare Bereiche (util/Mentions.kt clean), nach Lage sortiert: „@“ am Anfang, ganz im Text (UTF-16), ohne
    /// Überlappung, höchstens [max].
    public static func clean(_ mentions: [Mention], text: String?, max: Int = maxCount) -> [Mention] {
        guard !mentions.isEmpty, let text, !text.isEmpty else { return [] }
        let units = Array(text.utf16)
        var out = [Mention]()
        for m in mentions.sorted(by: { $0.start < $1.start }) {
            if m.id.isEmpty || m.id.utf16.count > maxId || m.start < 0 || m.length < 2 { continue }
            if m.start >= units.count || m.length > units.count - m.start || units[m.start] != UInt16(UInt8(ascii: "@")) { continue }
            if let last = out.last, m.start < last.end { continue }
            out.append(m)
            if out.count >= max { break }
        }
        return out
    }
}
