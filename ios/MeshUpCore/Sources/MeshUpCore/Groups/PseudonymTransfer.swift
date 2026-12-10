import Foundation

/// Zustellschlüssel [delivery] eines Pseudonyms auf dem eigenen Gerät [device] (beide 32 Byte, PseudonymDevice der App).
public struct PseudonymDevice: Equatable, Sendable {
    public var delivery: Data
    public var device: Data

    public init(delivery: Data, device: Data) {
        self.delivery = delivery
        self.device = device
    }

    init(_ o: KotlinxObject) throws {
        guard let delivery = try o.bytes("delivery"), let device = try o.bytes("device") else { throw CBORError("PseudonymDevice unvollständig") }
        self.init(delivery: delivery, device: device)
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("delivery")
        w.bytes(delivery)
        w.text("device")
        w.bytes(device)
        w.end()
    }

    static func writeList(_ list: [PseudonymDevice], _ w: inout CBORWriter) {
        w.startArray()
        for d in list { d.write(&w) }
        w.end()
    }

    static func list(_ o: KotlinxObject, _ name: String) throws -> [PseudonymDevice]? {
        try o.list(name)?.map { try PseudonymDevice(KotlinxObject($0, context: "PseudonymDevice")) }
    }
}

/// Ein Eintrag im Pseudonym-Abgleich (PseudonymItem der App): kodierter Inhalt [inner] in Gruppe [chat]; [from] = Absender (Konto
/// bzw. Pseudonym eines Mitglieds, Hex), nil = vom Pseudonym selbst auf einem anderen eigenen Gerät geschickt.
public struct PseudonymItem: Equatable, Sendable {
    public var chat: String
    public var inner: Data
    public var from: String?

    public init(chat: String, inner: Data, from: String? = nil) {
        self.chat = chat
        self.inner = inner
        self.from = from
    }

    init(_ o: KotlinxObject) throws {
        guard let inner = try o.bytes("inner") else { throw CBORError("PseudonymItem ohne inner") }
        self.init(chat: try o.requiredString("chat"), inner: inner, from: try o.string("from"))
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("chat")
        w.text(chat)
        w.text("inner")
        w.bytes(inner)
        w.optionalText("from", from)
        w.end()
    }
}

/// Abgleich zwischen den eigenen Geräten mit demselben Pseudonym P (Payload.PseudonymSync der App, „pseudo“): [items] = was ein
/// Gerät als P geschickt bzw. als P bekommen hat; [devices] = der aktuelle Satz der Zustellschlüssel von P (nil = unverändert).
/// Gilt nur an einen eigenen Zustellschlüssel von P und nur von P.
public struct PseudonymSync: Equatable, Sendable {
    public var items: [PseudonymItem] = []
    public var devices: [PseudonymDevice]?

    public init(items: [PseudonymItem] = [], devices: [PseudonymDevice]? = nil) {
        self.items = items
        self.devices = devices
    }

    init(_ o: KotlinxObject) throws {
        items = try (o.list("items") ?? []).map { try PseudonymItem(KotlinxObject($0, context: "PseudonymItem")) }
        devices = try PseudonymDevice.list(o, "devices")
    }

    func writeFields(_ w: inout CBORWriter) {
        if !items.isEmpty {
            w.text("items")
            w.startArray()
            for i in items { i.write(&w) }
            w.end()
        }
        if let devices {
            w.text("devices")
            PseudonymDevice.writeList(devices, &w)
        }
    }
}

/// Übergabe eines Pseudonyms an ein anderes eigenes Gerät (PseudonymTransfer der App, Frame PSEUDONYM 0x26) – nur über eine
/// direkte Verbindung in der Nähe, nie über einen Mesh-Node und nie in Umschlägen. Kein Payload.
///
/// [offer]: [pseudonym] mit privatem Schlüssel, Name, Gruppe, [createdAt], der Gruppenstand [group] (kodierter Payload.GroupUpdate
/// mit Bildern, Einladungsgeheimnis nur, wenn P Admin bzw. Moderator ist), [disappearingMs] und die bekannten Zustellschlüssel
/// [devices]. [accept]: Das andere Gerät hat P (jetzt) und nennt seinen Zustellschlüssel [delivery].
public struct PseudonymTransfer: Equatable, Sendable {
    public static let offer = 1
    public static let accept = 2

    public var kind: Int
    public var pseudonym: Data
    public var privateKey: Data?
    public var name = ""
    public var groupId = ""
    public var createdAt: Int64 = 0
    public var group: Data?
    public var disappearingMs: Int64 = 0
    public var devices: [PseudonymDevice] = []
    public var delivery: Data?

    public init(kind: Int, pseudonym: Data, privateKey: Data? = nil, name: String = "", groupId: String = "", createdAt: Int64 = 0,
                group: Data? = nil, disappearingMs: Int64 = 0, devices: [PseudonymDevice] = [], delivery: Data? = nil) {
        self.kind = kind
        self.pseudonym = pseudonym
        self.privateKey = privateKey
        self.name = name
        self.groupId = groupId
        self.createdAt = createdAt
        self.group = group
        self.disappearingMs = disappearingMs
        self.devices = devices
        self.delivery = delivery
    }

    public func encode() -> Data {
        var w = CBORWriter()
        w.startMap()
        w.text("kind")
        w.int(Int64(kind))
        w.text("pseudonym")
        w.bytes(pseudonym)
        if let privateKey {
            w.text("privateKey")
            w.bytes(privateKey)
        }
        if !name.isEmpty {
            w.text("name")
            w.text(name)
        }
        if !groupId.isEmpty {
            w.text("groupId")
            w.text(groupId)
        }
        if createdAt != 0 {
            w.text("createdAt")
            w.int(createdAt)
        }
        if let group {
            w.text("group")
            w.bytes(group)
        }
        if disappearingMs != 0 {
            w.text("disappearingMs")
            w.int(disappearingMs)
        }
        if !devices.isEmpty {
            w.text("devices")
            PseudonymDevice.writeList(devices, &w)
        }
        if let delivery {
            w.text("delivery")
            w.bytes(delivery)
        }
        w.end()
        return w.data
    }

    public static func decode(_ data: Data) throws -> PseudonymTransfer {
        let o = try KotlinxObject(data: data, context: "PseudonymTransfer")
        guard let pseudonym = try o.bytes("pseudonym") else { throw CBORError("PseudonymTransfer ohne pseudonym") }
        return PseudonymTransfer(
            kind: try o.requiredInt("kind"), pseudonym: pseudonym, privateKey: try o.bytes("privateKey"), name: try o.string("name") ?? "",
            groupId: try o.string("groupId") ?? "", createdAt: try o.int64("createdAt") ?? 0, group: try o.bytes("group"),
            disappearingMs: try o.int64("disappearingMs") ?? 0, devices: try PseudonymDevice.list(o, "devices") ?? [], delivery: try o.bytes("delivery")
        )
    }
}
