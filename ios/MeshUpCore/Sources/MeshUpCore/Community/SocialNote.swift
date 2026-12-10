import Foundation

/// Hinweis im Verlauf zu Broadcast-Listen und Communitys („Du hast die Community „…“ erstellt“) – gespeichert als Systemnachricht
/// „social:{JSON}“ wie GroupNote; den Satz in der Sprache des Geräts baut die Oberfläche (SocialNoteText). Die Texte entsprechen
/// den bc_*- bzw. community_*-Texten der App.
public struct SocialNote: Codable, Equatable, Sendable {
    public static let prefix = "social:"

    public enum Kind: String, Codable, Sendable {
        /// Broadcast-Liste mit [count] Empfängern erstellt bzw. Empfänger dazu / entfernt.
        case broadcastCreated, broadcastAdded, broadcastRemoved
        /// Community [text] erstellt; Gruppe [text] hinzugefügt / entfernt; [by] über die Community beigetreten.
        case communityCreated, communityGroupAdded, communityGroupRemoved, communityJoinedVia
        /// Beitritt zur Community [text] angefragt – wartet auf einen Admin.
        case communityJoinPending
        /// Die Community [text] wurde aufgelöst (Ankündigungsgruppe endet, Gruppen bleiben).
        case communityDissolved
        /// Gruppe gehört zur Community [text] (bzw. nicht mehr).
        case groupLinked, groupUnlinked
        /// [by] hat mich über die Gruppe [text] als Kontakt hinzugefügt (Kontaktanfrage aus einer Gruppe, Groups/GroupContactRequests).
        case contactViaGroup
    }

    public var kind: Kind
    public var count: Int?
    public var text: String?
    public var by: String?

    public init(_ kind: Kind, count: Int? = nil, text: String? = nil, by: String? = nil) {
        self.kind = kind
        self.count = count
        self.text = text
        self.by = by
    }

    public func encoded() -> String {
        let data = (try? JSONEncoder().encode(self)) ?? Data()
        return SocialNote.prefix + String(decoding: data, as: UTF8.self)
    }

    /// nil, wenn [text] kein solcher Hinweis ist.
    public static func decode(_ text: String) -> SocialNote? {
        guard text.hasPrefix(prefix) else { return nil }
        return try? JSONDecoder().decode(SocialNote.self, from: Data(text.dropFirst(prefix.count).utf8))
    }
}

extension Messenger {
    /// Hinweis [note] als Systemnachricht in [chat].
    func addSocialNote(_ chat: String, _ note: SocialNote) {
        let now = Store.now()
        let id = "s\(now)-\(UInt32.random(in: 0...UInt32.max))"
        store.insert(ChatMessage(id: id, chat: chat, outgoing: true, kind: .system, text: note.encoded(), sentAt: now, receivedAt: now,
                                 status: .read, read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false))
    }
}
