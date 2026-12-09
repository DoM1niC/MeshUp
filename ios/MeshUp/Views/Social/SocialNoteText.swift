import MeshUpCore
import SwiftUI

/// Hinweise zu Broadcast-Listen und Communitys im Verlauf als Satz in der Sprache des Geräts (bc_*- bzw. community_*-Texte der
/// Android-App). Der Kern speichert sie als „social:{JSON}“ (SocialNote).
enum SocialNoteText {
    /// Satz zu einer Systemnachricht; nil, wenn sie kein solcher Hinweis ist.
    static func text(_ raw: String) -> String? {
        guard let note = SocialNote.decode(raw) else { return nil }
        let n = note.count ?? 0
        let t = note.text ?? ""
        switch note.kind {
        case .broadcastCreated: return String(localized: "Du hast eine Broadcast-Liste mit \(n) Empfängern erstellt")
        case .broadcastAdded: return String(localized: "\(n) Empfänger hinzugefügt")
        case .broadcastRemoved: return String(localized: "\(n) Empfänger entfernt")
        case .communityCreated: return String(localized: "Du hast die Community „\(t)“ erstellt")
        case .communityGroupAdded: return String(localized: "Gruppe „\(t)“ zur Community hinzugefügt")
        case .communityGroupRemoved: return String(localized: "Gruppe „\(t)“ aus der Community entfernt")
        case .communityJoinedVia: return String(localized: "\(note.by ?? "") ist über die Community beigetreten")
        case .communityJoinPending: return String(localized: "Beitritt zur Community „\(t)“ – wartet auf einen Admin.")
        case .communityDissolved:
            if note.by == GroupNote.me { return String(localized: "Du hast die Community „\(t)“ aufgelöst") }
            if let by = note.by, !by.isEmpty { return String(localized: "\(by) hat die Community „\(t)“ aufgelöst") }
            return String(localized: "Die Community „\(t)“ wurde aufgelöst")
        case .groupLinked: return String(localized: "Diese Gruppe gehört jetzt zur Community „\(t)“")
        case .groupUnlinked: return String(localized: "Diese Gruppe gehört nicht mehr zur Community „\(t)“")
        case .contactViaGroup: return String(localized: "\(note.by ?? "") hat dich über die Gruppe „\(t)“ als Kontakt hinzugefügt")
        }
    }
}
