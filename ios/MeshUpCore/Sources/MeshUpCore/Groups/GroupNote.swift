import Foundation

/// Hinweis im Verlauf einer Gruppe („Anna hat Bea hinzugefügt“) – gespeichert als Systemnachricht mit dem Text
/// „group:{JSON}“; den Satz in der Sprache des Geräts baut die Oberfläche (wie „timer:…“). Die Texte entsprechen den
/// data_sys_*-Texten der App. Namen sind beim Eintreffen aufgelöst; [GroupNote.me] steht für die eigene Identität,
/// [GroupNote.anonymousPrefix] markiert anonyme Mitglieder („Laura (anonym)“).
public struct GroupNote: Codable, Equatable, Sendable {
    public static let prefix = "group:"
    /// Die eigene Identität in einer Namensliste („dich“).
    public static let me = "\u{1}me"
    /// Anonymes Mitglied: Präfix vor seinem Namen (leer = „Anonym“).
    public static let anonymousPrefix = "\u{1}anon:"

    public enum Kind: String, Codable, Sendable {
        case createdYou, addedYou, joinedYou
        case renamed, renamedYou
        case iconChanged, iconRemoved, iconChangedYou, iconRemovedYou
        /// Nachricht angepinnt – auch in Einzelchats; [ChatMessage.replyTo] nennt sie, Antippen springt hin.
        case pinned, pinnedYou
        case pinAdmins, pinAll, pinAdminsYou, pinAllYou
        case description, descriptionRemoved, descriptionYou, descriptionRemovedYou
        case announceOn, announceOff, announceOnYou, announceOffYou
        case callsOn, callsOff, callsOnYou, callsOffYou
        case moderatorOn, moderatorOff, moderatorOnMe, moderatorOffMe, moderatorOnYou, moderatorOffYou
        case membersAdded, membersAddedYou
        case membersRemoved, membersRemovedBanned, membersBanned, memberUnbanned
        case memberRemovedYou, memberRemovedBannedYou, memberBannedYou, memberUnbannedYou
        case memberJoinedLink, memberLeft, leftYou
        case joinRequested, joinRequestedAnonymous
        case joinRejectedBanned, joinRejectedFull, joinRejectedCommunity, joinRejectedInvalidLink
        case admissionNotConfirmed, stateConflict
        /// Pseudonym samt Gruppe von einem anderen eigenen Gerät übernommen ([text] = Fantasiename, leer = „Anonym“).
        case pseudonymFromOtherDevice
    }

    public var kind: Kind
    /// Wer es getan hat (Name bzw. Kennzeichen wie in [names]).
    public var by: String?
    /// Betroffene (Namen).
    public var names: [String] = []
    /// Gruppenname bzw. neuer Name.
    public var text: String?

    public init(_ kind: Kind, by: String? = nil, names: [String] = [], text: String? = nil) {
        self.kind = kind
        self.by = by
        self.names = names
        self.text = text
    }

    public func encoded() -> String {
        let data = (try? JSONEncoder().encode(self)) ?? Data()
        return GroupNote.prefix + String(decoding: data, as: UTF8.self)
    }

    /// nil, wenn [text] kein Gruppenhinweis ist.
    public static func decode(_ text: String) -> GroupNote? {
        guard text.hasPrefix(prefix) else { return nil }
        return try? JSONDecoder().decode(GroupNote.self, from: Data(text.dropFirst(prefix.count).utf8))
    }

    public static func anonymous(_ name: String?) -> String { anonymousPrefix + (name ?? "") }
}
