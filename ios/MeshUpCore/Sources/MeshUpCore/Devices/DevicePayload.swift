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
    /// Abgleich eigener Geräte (Payload.Own, „own“).
    case own(OwnPayload)
    /// Vom Hauptgerät weitergereicht: Inhalt eines Kontakts, der nur das Hauptgerät erreichte (Payload.Bridged, „bridged“).
    case bridged(from: String, device: String, inner: Data, features: Int = 0, quiet: Bool = false)
    /// „Für mich gelöscht“ (Payload.DeleteForMe, „delete-me“).
    case deleteMe(ids: [String])
    case ownReceipt(OwnReceipt)
    /// Gesammelte Zustellstände (Payload.OwnReceipts, „own-receipts“).
    case ownReceipts([OwnReceipt])
    case ownContact(OwnContact)
    case ownChat(OwnChat)
    /// Konto-Einstellungen mit Uhr je Name (Payload.OwnSettings, „own-settings“).
    case ownSettings([OwnSetting])
    case ownCall(OwnCall)
    /// Anrufe aus der Liste löschen (Payload.OwnCallDelete, „own-call-delete“): [upTo] > 0 = alle bis dahin.
    case ownCallDelete(ids: [String], upTo: Int64)
    /// Gruppenstand mit Uhren je Eintrag (Payload.OwnGroup, „own-group“).
    case ownGroup(OwnGroup)
    /// Broadcast-Liste mit Uhren (Payload.OwnBroadcast, „own-broadcast“).
    case ownBroadcast(OwnBroadcast)
    /// Eigene Liste der Chatliste (Payload.OwnChatList, „own-chat-list“).
    case ownChatList(OwnChatList)
    /// Eigene Sticker-Sammlung (Payload.OwnStickers, „own-stickers“).
    case ownStickers(OwnStickers)
    /// Laufender Status aus einem Netz, den das Hauptgerät einem eigenen Gerät nachreicht (Payload.OwnNetStory, „own-net-story“).
    case ownNetStory(OwnNetStory)
    /// Abgleich zwischen den eigenen Geräten mit demselben Pseudonym (Payload.PseudonymSync, „pseudo“; Groups/PseudonymTransfer.swift).
    case pseudonymSync(PseudonymSync)

    var serialName: String {
        switch self {
        case .deviceList: return "devices"
        case .fromDevice: return "mdd"
        case .deviceLeave: return "devices-leave"
        case .own: return "own"
        case .bridged: return "bridged"
        case .deleteMe: return "delete-me"
        case .ownReceipt: return "own-receipt"
        case .ownReceipts: return "own-receipts"
        case .ownContact: return "own-contact"
        case .ownChat: return "own-chat"
        case .ownSettings: return "own-settings"
        case .ownCall: return "own-call"
        case .ownCallDelete: return "own-call-delete"
        case .ownGroup: return "own-group"
        case .ownBroadcast: return "own-broadcast"
        case .ownChatList: return "own-chat-list"
        case .ownStickers: return "own-stickers"
        case .ownNetStory: return "own-net-story"
        case .pseudonymSync: return "pseudo"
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
        case .own(let o): o.write(&w)
        case .bridged(let from, let device, let inner, let features, let quiet):
            w.text("from")
            w.text(from)
            w.text("device")
            w.text(device)
            w.text("inner")
            w.bytes(inner)
            if features != 0 {
                w.text("features")
                w.int(Int64(features))
            }
            if quiet {
                w.text("quiet")
                w.bool(true)
            }
        case .deleteMe(let ids):
            w.text("ids")
            w.textList(ids)
        case .ownReceipt(let r): r.write(&w)
        case .ownReceipts(let list):
            w.text("receipts")
            w.startArray()
            for r in list {
                w.startMap()
                r.write(&w)
                w.end()
            }
            w.end()
        case .ownContact(let c): c.write(&w)
        case .ownChat(let c): c.write(&w)
        case .ownSettings(let entries):
            w.text("entries")
            w.startArray()
            for e in entries {
                w.startMap()
                w.text("key")
                w.text(e.key)
                w.text("value")
                w.text(e.value)
                w.text("at")
                w.int(e.at)
                w.end()
            }
            w.end()
        case .ownCall(let c): c.write(&w)
        case .ownCallDelete(let ids, let upTo):
            if !ids.isEmpty {
                w.text("ids")
                w.textList(ids)
            }
            if upTo != 0 {
                w.text("upTo")
                w.int(upTo)
            }
        case .ownGroup(let g): g.write(&w)
        case .ownBroadcast(let b): b.write(&w)
        case .ownChatList(let l): l.write(&w)
        case .ownStickers(let s): s.write(&w)
        case .ownNetStory(let s): s.write(&w)
        case .pseudonymSync(let s): s.writeFields(&w)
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
        case "own": return .own(try OwnPayload(o))
        case "bridged":
            guard let inner = try o.bytes("inner") else { throw CBORError("bridged: inner fehlt") }
            return .bridged(from: try o.requiredString("from"), device: try o.requiredString("device"), inner: inner,
                            features: try o.int("features") ?? 0, quiet: try o.bool("quiet") ?? false)
        case "delete-me": return .deleteMe(ids: try o.stringList("ids") ?? [])
        case "own-receipt": return .ownReceipt(try OwnReceipt(o))
        case "own-receipts":
            return .ownReceipts(try (o.list("receipts") ?? []).map { try OwnReceipt(KotlinxObject($0, context: "own-receipt")) })
        case "own-contact": return .ownContact(try OwnContact(o))
        case "own-chat": return .ownChat(try OwnChat(o))
        case "own-settings":
            return .ownSettings(try (o.list("entries") ?? []).map {
                let e = try KotlinxObject($0, context: "own-settings")
                return OwnSetting(key: try e.requiredString("key"), value: try e.string("value") ?? "", at: try e.requiredInt64("at"))
            })
        case "own-call": return .ownCall(try OwnCall(o))
        case "own-call-delete": return .ownCallDelete(ids: try o.stringList("ids") ?? [], upTo: try o.int64("upTo") ?? 0)
        case "own-group": return .ownGroup(try OwnGroup(o))
        case "own-broadcast": return .ownBroadcast(try OwnBroadcast(o))
        case "own-chat-list": return .ownChatList(try OwnChatList(o))
        case "own-stickers": return .ownStickers(try OwnStickers(o))
        case "own-net-story": return .ownNetStory(try OwnNetStory(o))
        case "pseudo": return .pseudonymSync(try PseudonymSync(o))
        default:
            return nil
        }
    }
}
