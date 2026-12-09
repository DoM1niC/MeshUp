import Foundation

/// Eigene Inhalte des Bereichs Gruppen (group, groupmod, Beitrittslinks …) – als Fall von Payload (.group).
/// Kodierung wie kotlinx: [SerialName, unbestimmte Map], Vorgabewerte weggelassen, Felder in Deklarationsreihenfolge.
public enum GroupPayload: Equatable, Sendable {
    /// Gruppenstand (Payload.GroupUpdate).
    case update(GroupUpdate)
    /// Moderations-Aktion (Payload.GroupModeration).
    case moderation(GroupModeration)
    /// Beitrittsanfrage bzw. Rückfrage nach einer Aufnahme durch einen Moderator (Payload.JoinRequest).
    case join(JoinRequest)
    /// Absage des Admins (Payload.JoinRejected, Gründe in [JoinRejection]).
    case joinRejected(groupId: String, reason: Int)
    /// Mitglied hat die Gruppe verlassen (Payload.GroupLeave).
    case leave(groupId: String, at: Int64)

    var serialName: String {
        switch self {
        case .update: return "group"
        case .moderation: return "groupmod"
        case .join: return "join"
        case .joinRejected: return "join-rejected"
        case .leave: return "leave"
        }
    }

    func write(_ w: inout CBORWriter) throws {
        switch self {
        case .update(let u): u.writeFields(&w)
        case .moderation(let m): m.writeFields(&w)
        case .join(let j): j.writeFields(&w)
        case .joinRejected(let groupId, let reason):
            w.text("groupId")
            w.text(groupId)
            w.text("reason")
            w.int(Int64(reason))
        case .leave(let groupId, let at):
            w.text("groupId")
            w.text(groupId)
            w.text("at")
            w.int(at)
        }
    }

    /// nil, wenn der Typ nicht zu diesem Bereich gehört.
    static func decode(_ type: String, _ o: KotlinxObject) throws -> GroupPayload? {
        switch type {
        case "group": return .update(try GroupUpdate(o))
        case "groupmod": return .moderation(try GroupModeration(o))
        case "join": return .join(try JoinRequest(o))
        case "join-rejected": return .joinRejected(groupId: try o.requiredString("groupId"), reason: try o.int("reason") ?? 0)
        case "leave": return .leave(groupId: try o.requiredString("groupId"), at: try o.requiredInt64("at"))
        default: return nil
        }
    }
}
