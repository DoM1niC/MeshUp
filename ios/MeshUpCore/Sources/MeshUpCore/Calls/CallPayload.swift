import Foundation

/// Eigene Inhalte des Bereichs Anrufe, Funkgerät und Notruf – als Fall von Payload (.call).
/// Kodierung wie kotlinx: [SerialName, unbestimmte Map], Vorgabewerte weggelassen, Felder in Deklarationsreihenfolge.
/// Anrufsignale und Funk gehen nicht im Umschlag, sondern als eigene Frames (CallSignal, RadioSignal).
public enum CallPayload: Equatable, Sendable {
    /// Notruf an die Notfallkontakte (Payload.Sos).
    case sos(SosAlert)
    /// Antwort auf einen Notruf an die Person in Not (Payload.SosReply): [kind] = [CallPayload.sosSeen] oder [CallPayload.sosComing].
    case sosReply(id: String, kind: Int, at: Int64, name: String)

    public static let sosSeen = 1
    public static let sosComing = 2

    var serialName: String {
        switch self {
        case .sos: return "sos"
        case .sosReply: return "sos-reply"
        }
    }

    func write(_ w: inout CBORWriter) throws {
        switch self {
        case .sos(let s):
            s.write(&w)
        case .sosReply(let id, let kind, let at, let name):
            w.text("id")
            w.text(id)
            w.text("kind")
            w.int(Int64(kind))
            w.text("at")
            w.int(at)
            if !name.isEmpty {
                w.text("name")
                w.text(name)
            }
        }
    }

    /// nil, wenn der Typ nicht zu diesem Bereich gehört.
    static func decode(_ type: String, _ o: KotlinxObject) throws -> CallPayload? {
        switch type {
        case "sos": return .sos(try SosAlert(o))
        case "sos-reply":
            return .sosReply(id: try o.requiredString("id"), kind: try o.requiredInt("kind"), at: try o.requiredInt64("at"),
                             name: try o.string("name") ?? "")
        default: return nil
        }
    }
}
