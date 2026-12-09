import Foundation

/// Eigene Inhalte des Bereichs Konto und Daten: mehrere Geräte, Backup, Kontakte finden, Datenschutz – als Fall von Payload (.device).
/// Kodierung wie kotlinx: [SerialName, unbestimmte Map], Vorgabewerte weggelassen, Felder in Deklarationsreihenfolge.
public enum DevicePayload: Equatable, Sendable {
    /// Signierte Geräteliste eines Kontos (Payload.DeviceList, „devices“).
    case deviceList(body: Data, sig: Data)
    /// Absender-Hülle eines Zweitgeräts (Payload.FromDevice, „mdd“): [listVersion] = Version der Liste des Empfängers,
    /// [senderVersion] = der eigenen; [listBody]/[listSig] = eigene Liste, solange der Empfänger sie nicht bestätigt hat.
    case fromDevice(listVersion: Int64, inner: Data, senderVersion: Int64, listBody: Data? = nil, listSig: Data? = nil, push: String? = nil, features: Int = 0)
    /// Ein Zweitgerät meldet sich ab (Payload.DeviceLeave, „devices-leave“).
    case deviceLeave(at: Int64)

    var serialName: String {
        switch self {
        case .deviceList: return "devices"
        case .fromDevice: return "mdd"
        case .deviceLeave: return "devices-leave"
        }
    }

    func write(_ w: inout CBORWriter) throws {
        switch self {
        case .deviceList(let body, let sig):
            w.text("body")
            w.bytes(body)
            w.text("sig")
            w.bytes(sig)
        case .fromDevice(let listVersion, let inner, let senderVersion, let listBody, let listSig, let push, let features):
            w.text("listVersion")
            w.int(listVersion)
            w.text("inner")
            w.bytes(inner)
            w.text("senderVersion")
            w.int(senderVersion)
            if let listBody {
                w.text("listBody")
                w.bytes(listBody)
            }
            if let listSig {
                w.text("listSig")
                w.bytes(listSig)
            }
            if let push {
                w.text("push")
                w.text(push)
            }
            if features != 0 {
                w.text("features")
                w.int(Int64(features))
            }
        case .deviceLeave(let at):
            w.text("at")
            w.int(at)
        }
    }

    /// nil, wenn der Typ nicht zu diesem Bereich gehört.
    static func decode(_ type: String, _ o: KotlinxObject) throws -> DevicePayload? {
        switch type {
        case "devices":
            guard let body = try o.bytes("body"), let sig = try o.bytes("sig") else { throw CBORError("devices: body/sig fehlt") }
            return .deviceList(body: body, sig: sig)
        case "mdd":
            guard let inner = try o.bytes("inner") else { throw CBORError("mdd: inner fehlt") }
            return .fromDevice(listVersion: try o.requiredInt64("listVersion"), inner: inner, senderVersion: try o.requiredInt64("senderVersion"),
                               listBody: try o.bytes("listBody"), listSig: try o.bytes("listSig"), push: try o.string("push"),
                               features: try o.int("features") ?? 0)
        case "devices-leave":
            return .deviceLeave(at: try o.requiredInt64("at"))
        default:
            return nil
        }
    }
}
