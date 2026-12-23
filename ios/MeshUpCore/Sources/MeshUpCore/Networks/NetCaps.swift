import Foundation

/// Fähigkeiten eines Netz-Chats laut Bridge (networks/NetCaps.kt der App: NetChat.caps = RoomFeatures der Bridge als JSON). Stufen wie
/// in der Bridge: −2 abgelehnt, −1 verworfen, 0 nicht unterstützt, 1 teilweise, 2 voll. Fehlen die Fähigkeiten ganz (ältere Bridge,
/// leeres Objekt), gilt, was MeshUp selbst kann, mit den Fristen des Netzes; kommen sie, heißt eine fehlende Angabe „geht nicht“, eine
/// fehlende Frist „keine Grenze“.
public struct NetCaps: Equatable, Sendable {
    public static let defaultEditMs: Int64 = 15 * 60_000
    public static let defaultDeleteMs: Int64 = 48 * 3_600_000

    public var edit = true
    /// Bearbeiten nur so lange nach dem Senden (ms); 0 = ohne Grenze.
    public var editMaxAgeMs = NetCaps.defaultEditMs
    public var delete = true
    /// Löschen für alle nur so lange nach dem Senden (ms); 0 = ohne Grenze.
    public var deleteMaxAgeMs = NetCaps.defaultDeleteMs
    public var reply = true
    public var reaction = true
    public var readReceipts = true
    public var typing = true
    /// Längster Text (Zeichen); 0 = ohne Grenze.
    public var maxTextLength = 0
    public var location = true
    public var poll = true
    public var pollMaxOptions = 12
    public var pollOptionMaxLength = 100
    /// Anhänge, die das Netz annimmt (Arten mit mindestens einem Dateityp ab Stufe 1); nil = ohne Angabe, alle.
    public var files: Set<String>?
    public var thread = false
    /// Entsperren geht nicht über die Bridge.
    public var noUnblock = false

    public init() {}

    public static let fileImage = "m.image"
    public static let fileVideo = "m.video"
    public static let fileAudio = "m.audio"
    public static let fileDocument = "m.file"
    public static let fileVoice = "org.matrix.msc3245.voice"

    public func canEdit(sentAt: Int64, now: Int64 = Store.now()) -> Bool { edit && (editMaxAgeMs <= 0 || now - sentAt <= editMaxAgeMs) }

    public func canDelete(sentAt: Int64, now: Int64 = Store.now()) -> Bool { delete && (deleteMaxAgeMs <= 0 || now - sentAt <= deleteMaxAgeMs) }

    public func canSendFile(_ type: String) -> Bool { files?.contains(type) ?? true }

    public var images: Bool { canSendFile(NetCaps.fileImage) }
    public var videos: Bool { canSendFile(NetCaps.fileVideo) }
    public var visualMedia: Bool { images || videos }
    /// Audiodateien (nicht Sprachnachrichten).
    public var audio: Bool { canSendFile(NetCaps.fileAudio) }
    /// Sprachnachrichten; ein Netz ohne eigene Art dafür, das Audiodateien nimmt, bekommt sie als Audio.
    public var voice: Bool { canSendFile(NetCaps.fileVoice) || audio }
    public var documents: Bool { canSendFile(NetCaps.fileDocument) }
    /// Irgendein Anhang.
    public var anyFile: Bool { files.map { !$0.isEmpty } ?? true }

    /// Fristen der Netze laut ihren Bridges; nicht genannte (Telegram, Discord, Matrix …) haben keine.
    private static let networkEditMs: [String: Int64] = ["whatsapp": 15 * 60_000, "linkedin": 3_600_000, "signal": 24 * 3_600_000]
    private static let networkDeleteMs: [String: Int64] = ["whatsapp": 48 * 3_600_000, "linkedin": 3_600_000, "signal": 24 * 3_600_000]

    /// Ohne Angabe der Bridge: wie MeshUp, mit den Fristen von [network] (ohne Netz die von MeshUp).
    public static func defaults(for network: String?) -> NetCaps {
        var c = NetCaps()
        guard let network, !network.trimmingCharacters(in: .whitespaces).isEmpty else { return c }
        c.editMaxAgeMs = networkEditMs[network] ?? 0
        c.deleteMaxAgeMs = networkDeleteMs[network] ?? 0
        return c
    }

    public static func parse(_ text: String?, network: String? = nil) -> NetCaps {
        guard let o = NetCommunityRules.json(text), !o.isEmpty else { return defaults(for: network) }
        var c = NetCaps()
        c.edit = level(o["edit"]) ?? false
        c.editMaxAgeMs = seconds(o["edit_max_age"]) ?? 0
        c.delete = level(o["delete"]) ?? false
        c.deleteMaxAgeMs = seconds(o["delete_max_age"]) ?? 0
        c.reply = level(o["reply"]) ?? false
        c.reaction = level(o["reaction"]) ?? false
        c.readReceipts = bool(o["read_receipts"]) ?? false
        c.typing = bool(o["typing_notifications"]) ?? false
        c.maxTextLength = max(0, int(o["max_text_length"]) ?? 0)
        c.location = level(o["location_message"]) ?? false
        c.poll = level(o["poll"]) ?? false
        c.pollMaxOptions = int(o["poll_max_options"]).flatMap { $0 >= 2 ? $0 : nil } ?? 12
        c.pollOptionMaxLength = int(o["poll_option_max_length"]).flatMap { $0 > 0 ? $0 : nil } ?? 100
        c.files = fileTypes(o["file"] as? [String: Any])
        c.thread = level(o["thread"]) ?? false
        c.noUnblock = bool(o["no_unblock"]) ?? level(o["no_unblock"]) ?? false
        return c
    }

    /// Kontakte und Termine in einen Netz-Chat: Die Bridge kann sie ([rich] = rich.v1), das Netz sagt nicht nein („cards“) und der Chat
    /// nimmt überhaupt Anhänge an.
    public static func cards(rich: Bool, networkCaps: String?, chat: NetCaps) -> Bool {
        rich && (NetCommunityRules.json(networkCaps).flatMap { bool($0["cards"]) } ?? true) && chat.anyFile
    }

    /// Was sich als „Einmal ansehen“ ins Netz senden lässt (NetViewOnce.sendKinds der App): Die Bridge nennt viewoncesend.v1, das Netz
    /// `viewOnceSend: true`, dazu `viewOnceKinds` (fehlt = Fotos und Videos). Nie im Status-Chat, in Kanälen und Communitys, und nicht,
    /// wo der Chat selbst `viewOnceSend: false` meldet.
    public static func viewOnceKinds(features: [String], networkCaps: String?, netKind: String?, chatCaps: String?) -> Set<MessageMedia.ViewOnceKind> {
        guard features.contains("viewoncesend.v1"), !["status", "channel", "space"].contains(netKind ?? ""),
              NetCommunityRules.json(chatCaps).flatMap({ bool($0["viewOnceSend"]) }) != false,
              let caps = NetCommunityRules.json(networkCaps), bool(caps["viewOnceSend"]) == true else { return [] }
        guard let list = caps["viewOnceKinds"] as? [Any] else { return [.photo, .video] }
        let names: [String: MessageMedia.ViewOnceKind] = ["image": .photo, "video": .video, "voice": .voice]
        return Set(list.compactMap { ($0 as? String).flatMap { names[$0] } })
    }

    private static func fileTypes(_ file: [String: Any]?) -> Set<String> {
        guard let file else { return [] }
        return Set(file.filter { _, v in
            guard let mimes = (v as? [String: Any])?["mime_types"] as? [String: Any] else { return false }
            return mimes.values.contains { level($0) == true }
        }.keys)
    }

    private static func number(_ v: Any?) -> NSNumber? {
        guard let n = v as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID() else { return nil }
        return n
    }

    /// Stufe ≥ 1 heißt „geht“ (auch als Kommazahl); nil = keine Angabe.
    private static func level(_ v: Any?) -> Bool? { number(v).map { $0.doubleValue >= 1 } }

    private static func int(_ v: Any?) -> Int? { number(v)?.intValue }

    private static func seconds(_ v: Any?) -> Int64? { number(v).flatMap { $0.int64Value >= 0 ? $0.int64Value * 1000 : nil } }

    private static func bool(_ v: Any?) -> Bool? {
        guard let n = v as? NSNumber, CFGetTypeID(n) == CFBooleanGetTypeID() else { return nil }
        return n.boolValue
    }
}
