import Foundation

/// Wer in einer Netz-Gruppe bis wohin gelesen hat – wie bei Element die kleinen Profilbilder an der Nachricht, bis zu der jemand
/// gelesen hat, und „Gelesen von N Personen“ beim Antippen (NetReadMarks.kt). Nur in Netzen, in denen jede Lesebestätigung für
/// alle im Raum sichtbar ist (Matrix: m.read); bei WhatsApp und Signal geht eine Bestätigung nur an den Absender.
public enum NetReadMarkRules {
    /// Netze, deren Lesebestätigungen alle im Raum sehen.
    static let sharedNetworks: Set<String> = ["matrix"]

    /// Höchstens so viele Profilbilder stehen an einer Nachricht, dahinter „+N“.
    public static let maxFaces = 4

    /// Zeigt [chat] die Lesestände der Mitglieder? Netz-Gruppen (kein Einzelchat, kein Status) in einem Netz aus [sharedNetworks].
    public static func shown(_ chat: NetChatInfo?) -> Bool {
        guard let chat else { return false }
        return !chat.isDirect && chat.kind != NetStoryRules.kindStatus && sharedNetworks.contains(chat.network)
    }

    /// Rückt eine Bestätigung den Stand vor? Nur nach vorn; dieselbe Nachricht noch einmal behält die erste Lesezeit.
    public static func advances(current: Int64?, time: Int64) -> Bool { NetReceiptRules.advances(current: current, time: time) }

    /// Wie viele Leser hinter den Profilbildern als „+N“ stehen (0 = keiner).
    public static func overflow(_ count: Int) -> Int { max(0, count - maxFaces) }

    /// Leser je Eintrag (beim Album die aller Teile): jeder nur einmal, mit seinem neuesten Stand, zuletzt gelesen zuerst.
    public static func faces(_ ids: [String], in marks: [String: [NetReadFace]]) -> [NetReadFace] {
        if ids.count == 1 { return marks[ids[0]] ?? [] }
        var seen = Set<String>()
        return ids.flatMap { marks[$0] ?? [] }.sorted { $0.readAt > $1.readAt }.filter { seen.insert($0.key).inserted }
    }
}

/// Ein Leser unter einer Nachricht: x:-ID, Name wie am Absender und wann er gelesen hat.
public struct NetReadFace: Sendable, Equatable, Identifiable {
    public var key: String
    public var name: String
    public var readAt: Int64
    public var id: String { key }

    public init(key: String, name: String, readAt: Int64) {
        self.key = key
        self.name = name
        self.readAt = readAt
    }
}

extension Messenger {
    /// Leser je Nachricht einer Matrix-Gruppe, zuletzt gelesen zuerst – nur an Nachrichten, die hier im Chat liegen. Leer in
    /// anderen Chats und mit eigenen Lesebestätigungen aus (wer keine sendet, sieht keine).
    public func netReadFaces(chat: String) -> [String: [NetReadFace]] {
        guard acceptsReceipts, NetReadMarkRules.shown(store.netChat(chat)) else { return [:] }
        let marks = store.netReadMarks(chat: chat)
        guard !marks.isEmpty else { return [:] }
        let names = netNames(chat)
        var present = [String: Bool]()
        var out = [String: [NetReadFace]]()
        for mark in marks {
            if present[mark.messageId] == nil { present[mark.messageId] = store.message(mark.messageId, chat: chat) != nil }
            guard present[mark.messageId] == true else { continue }
            let name = names[mark.member].flatMap { $0.isEmpty ? nil : $0 } ?? store.netGhost(mark.member)?.name.flatMap { $0.isEmpty ? nil : $0 }
                ?? "~" + String(mark.member.prefix(8))
            out[mark.messageId, default: []].append(NetReadFace(key: mark.member, name: name, readAt: mark.readAt))
        }
        for k in out.keys { out[k]?.sort { $0.readAt > $1.readAt } }
        return out
    }
}
