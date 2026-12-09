import Foundation

/// Eigene Inhalte des Bereichs Medien – als Fall von Payload (.media).
/// Kodierung wie kotlinx: [SerialName, unbestimmte Map], Vorgabewerte weggelassen, Felder in Deklarationsreihenfolge.
public enum MediaPayload: Equatable, Sendable {
    /// „Einmal ansehen“ geöffnet bzw. Sprachnachricht zum ersten Mal abgespielt (Payload.Opened) – nur mit Lesebestätigungen.
    case opened(ids: [String], at: Int64)
    /// Neue Position eines Live-Standorts (Payload.LocationUpdate, „loc“).
    case locationUpdate(LocationUpdate)
    /// Antwort auf eine Bitte um den Live-Standort (Payload.LocationRequestAnswer): [answer] = [MediaPayload.declined].
    case locationAnswer(requestId: String, answer: Int, at: Int64)

    /// LocationRequestAnswer.DECLINED.
    public static let declined = 2

    var serialName: String {
        switch self {
        case .opened: return "opened"
        case .locationUpdate: return "loc"
        case .locationAnswer: return "loc-answer"
        }
    }

    func write(_ w: inout CBORWriter) throws {
        switch self {
        case .opened(let ids, let at):
            w.text("ids")
            w.textList(ids)
            w.text("at")
            w.int(at)
        case .locationUpdate(let u):
            u.write(&w)
        case .locationAnswer(let requestId, let answer, let at):
            w.text("requestId")
            w.text(requestId)
            w.text("answer")
            w.int(Int64(answer))
            w.text("at")
            w.int(at)
        }
    }

    /// nil, wenn der Typ nicht zu diesem Bereich gehört.
    static func decode(_ type: String, _ o: KotlinxObject) throws -> MediaPayload? {
        switch type {
        case "opened": return .opened(ids: try o.stringList("ids") ?? [], at: try o.requiredInt64("at"))
        case "loc": return .locationUpdate(try LocationUpdate(o))
        case "loc-answer":
            return .locationAnswer(requestId: try o.requiredString("requestId"), answer: try o.requiredInt("answer"), at: try o.requiredInt64("at"))
        default: return nil
        }
    }
}
