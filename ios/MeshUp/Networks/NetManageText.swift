import Foundation
import MeshUpCore

/// Texte zur Verwaltung von Netz-Gruppen und Communitys (strings_netmembers.xml, strings_communities.xml der App): Aktionen am
/// Mitglied und warum etwas nicht ging. Meldungen der Bridge stehen wörtlich da – außer der des Gateways für eine Bridge, die
/// das Feature noch nicht kennt.
enum NetManageText {
    static func label(_ a: NetMembers.Action) -> String {
        switch a {
        case .kick: String(localized: "Aus der Gruppe entfernen")
        case .ban: String(localized: "Bannen")
        case .unban: String(localized: "Entbannen")
        case .invite: String(localized: "Hinzufügen")
        case .promote: String(localized: "Zum Admin machen")
        case .demote: String(localized: "Als Admin entfernen")
        case .moderator: String(localized: "Zum Moderator machen")
        case .unmoderator: String(localized: "Als Moderator entfernen")
        }
    }

    static func icon(_ a: NetMembers.Action) -> String {
        switch a {
        case .kick: "person.badge.minus"
        case .ban: "hand.raised"
        case .unban: "hand.raised.slash"
        case .invite: "person.badge.plus"
        case .promote: "person.badge.key"
        case .moderator: "shield"
        case .demote, .unmoderator: "shield.slash"
        }
    }

    /// „Anna konnte nicht entfernt werden: …“; [revoke] = eine Einladung zurückziehen (geht als kick).
    static func failed(_ a: NetMembers.Action, name: String, error: NetManageError, network: String, revoke: Bool = false) -> String {
        let reason = memberReason(a, error, network: network)
        if revoke { return String(localized: "Einladung für \(name) ließ sich nicht zurückziehen: \(reason)") }
        switch a {
        case .kick: return String(localized: "\(name) konnte nicht entfernt werden: \(reason)")
        case .ban: return String(localized: "\(name) konnte nicht gebannt werden: \(reason)")
        case .unban: return String(localized: "Bann für \(name) konnte nicht aufgehoben werden: \(reason)")
        case .invite: return String(localized: "\(name) konnte nicht hinzugefügt werden: \(reason)")
        case .promote: return String(localized: "\(name) konnte nicht zum Admin gemacht werden: \(reason)")
        case .demote: return String(localized: "\(name) konnte nicht als Admin entfernt werden: \(reason)")
        case .moderator: return String(localized: "\(name) konnte nicht zum Moderator gemacht werden: \(reason)")
        case .unmoderator: return String(localized: "\(name) konnte nicht als Moderator entfernt werden: \(reason)")
        }
    }

    static func memberReason(_ a: NetMembers.Action, _ error: NetManageError, network: String) -> String {
        let unknownPerson = String(localized: "Diese Person gibt es bei \(network) nicht")
        guard case .refused(let e) = error else { return error == .unknownPerson ? unknownPerson : reason(error, network: network) }
        let said = said(e, feature: "member.v1")
        switch e?.code {
        case "not_allowed", "not_admin": return said ?? String(localized: "Dafür musst du Admin der Gruppe sein")
        case "unsupported": return said ?? String(localized: "Das geht bei \(network) nicht")
        case "not_found": return said ?? (a == .invite ? unknownPerson : String(localized: "Die Person ist nicht (mehr) in der Gruppe"))
        case "bad_request": return said ?? String(localized: "Hat nicht geklappt")
        default: return NetText.errorText(e)
        }
    }

    /// Fehler bei Communitys und Gruppeneinstellungen (NetCommunity.errorText der App).
    static func reason(_ error: NetManageError, network: String) -> String {
        switch error {
        case .silent: return String(localized: "\(network)-Bridge antwortet nicht")
        case .emptyName: return String(localized: "Bitte gib einen Namen ein")
        case .noParticipants: return String(localized: "Wähle mindestens ein Mitglied")
        case .tooLarge: return String(localized: "Das Bild ist zu groß")
        case .unknownPerson: return String(localized: "Diese Person gibt es bei \(network) nicht")
        case .unknown: return NetText.errorText(code: nil)
        case .refused(let e):
            let said = said(e, feature: "community.v1")
            switch e?.code {
            case "unsupported": return said ?? String(localized: "Das geht bei \(network) nicht")
            case "not_admin", "not_allowed": return said ?? String(localized: "Das dürfen nur Admins")
            case "not_found", "no_such_chat": return said ?? String(localized: "Diese Gruppe bzw. Community gibt es nicht mehr")
            case "bad_request": return said ?? String(localized: "Hat nicht geklappt")
            case "too_large": return String(localized: "Das Bild ist zu groß")
            default: return NetText.errorText(e)
            }
        }
    }

    private static func said(_ e: NetError?, feature: String) -> String? {
        guard let text = e?.message?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty, !text.contains("(\(feature))") else { return nil }
        return text
    }

    /// „… und 3 weitere Mitglieder“ – große Gruppen schickt die Bridge nur zum Teil.
    static func more(_ n: Int) -> String {
        n == 1 ? String(localized: "… und 1 weiteres Mitglied") : String(localized: "… und \(n) weitere Mitglieder")
    }

    /// Kennungen eines Kontakts lesbar („+49170…“, „eva@…“).
    static func identifiers(_ g: NetGhostInfo?) -> [String] {
        (g?.identifiers ?? []).map { id in
            for prefix in ["tel:", "mailto:"] where id.hasPrefix(prefix) { return String(id.dropFirst(prefix.count)) }
            return id
        }
    }
}
