import Foundation

/// Inhalt einer Geräteliste (DeviceListBody der App), kanonisch kodiert wie DeviceListCodec: CBOR mit festen Längen, alle Felder
/// (auch Vorgaben), Bytes als Bytefolge, `null` als F6; Geräte und Widerrufe nach Schlüssel sortiert (Bytes vorzeichenlos).
public struct DeviceListBody: Equatable, Sendable {
    public struct Entry: Equatable, Sendable {
        public var key: Data
        /// DeviceKind: 1 Handy, 2 Tablet, 3 Computer.
        public var kind: Int
        /// Bit 0 = Hauptgerät.
        public var flags: Int
        public var addedAt: Int64
        /// XEdDSA(Gerät, „MeshUp-device/1“ ‖ Konto) – fehlt beim Hauptgerät (Schlüssel = Konto).
        public var proof: Data?

        public init(key: Data, kind: Int, flags: Int = 0, addedAt: Int64, proof: Data? = nil) {
            self.key = key
            self.kind = kind
            self.flags = flags
            self.addedAt = addedAt
            self.proof = proof
        }

        public var primary: Bool { flags & DeviceListBody.primaryFlag != 0 }
    }

    public static let primaryFlag = 1
    public static let phone = 1
    public static let tablet = 2
    public static let desktop = 3

    public var account: Data
    public var version: Int64
    public var issuedAt: Int64
    public var devices: [Entry]
    public var revoked: [Data]

    public init(account: Data, version: Int64, issuedAt: Int64, devices: [Entry], revoked: [Data] = []) {
        self.account = account
        self.version = version
        self.issuedAt = issuedAt
        self.devices = devices
        self.revoked = revoked
    }

    static func less(_ a: Data, _ b: Data) -> Bool { a.lexicographicallyPrecedes(b) }

    /// Kanonische Bytes – genau die signiert das Konto.
    public func encode() -> Data {
        var w = CBORWriter()
        w.mapHeader(6)
        w.text("format")
        w.int(Int64(DeviceListRules.format))
        w.text("account")
        w.bytes(account)
        w.text("version")
        w.int(version)
        w.text("issuedAt")
        w.int(issuedAt)
        w.text("devices")
        let sorted = devices.sorted { Self.less($0.key, $1.key) }
        w.arrayHeader(sorted.count)
        for d in sorted {
            w.mapHeader(5)
            w.text("key")
            w.bytes(d.key)
            w.text("kind")
            w.int(Int64(d.kind))
            w.text("flags")
            w.int(Int64(d.flags))
            w.text("addedAt")
            w.int(d.addedAt)
            w.text("proof")
            if let p = d.proof { w.bytes(p) } else { w.null() }
        }
        w.text("revoked")
        let revokedSorted = revoked.sorted(by: Self.less)
        w.arrayHeader(revokedSorted.count)
        for r in revokedSorted { w.bytes(r) }
        return w.data
    }

    /// Liest einen (geprüften) Body wieder ein – samt Zustimmungen, die VerifiedDeviceList nicht mitführt.
    public static func decode(_ body: Data) throws -> DeviceListBody {
        let o = try KotlinxObject(data: body, context: "devices")
        guard let account = try o.bytes("account"), let version = try o.int64("version"), let issuedAt = try o.int64("issuedAt") else {
            throw CBORError("Geräteliste unvollständig")
        }
        var devices = [Entry]()
        for d in try o.list("devices") ?? [] {
            let e = try KotlinxObject(d, context: "device")
            guard let key = try e.bytes("key"), let kind = try e.int("kind"), let addedAt = try e.int64("addedAt") else { throw CBORError("Gerät unvollständig") }
            devices.append(Entry(key: key, kind: kind, flags: try e.int("flags") ?? 0, addedAt: addedAt, proof: try? e.bytes("proof")))
        }
        var revoked = [Data]()
        for r in try o.list("revoked") ?? [] {
            guard case .bytes(let b) = r else { throw CBORError("Widerruf ungültig") }
            revoked.append(b)
        }
        return DeviceListBody(account: account, version: version, issuedAt: issuedAt, devices: devices, revoked: revoked)
    }

    /// Signatur des Kontos: XEdDSA(Konto, „MeshUp-devices/1“ ‖ Body).
    public static func sign(_ body: Data, accountKeys: KeyPair, random: Data = Crypto.randomBytes(64)) throws -> Data {
        try XEdDSA.sign(privateKey: accountKeys.privateKey, message: DeviceListRules.signatureLabel + body, random: random)
    }

    /// Zustimmung eines Geräts zum Konto: XEdDSA(Gerät, „MeshUp-device/1“ ‖ Konto).
    public static func proof(deviceKeys: KeyPair, account: Data, random: Data = Crypto.randomBytes(64)) throws -> Data {
        try XEdDSA.sign(privateKey: deviceKeys.privateKey, message: DeviceListRules.proofLabel + account, random: random)
    }
}

/// Signierte Liste über die Verbindung (Frame DEVICES, `DeviceListCodec.encode(signed)`): Map fester Länge {body, sig}.
public enum DeviceListFrame {
    /// Größte Liste, die ein Frame tragen darf (DeviceListCodec.MAX_SIGNED).
    public static let maxBytes = 8448

    public static func encode(body: Data, sig: Data) -> Data {
        var w = CBORWriter()
        w.mapHeader(2)
        w.text("body")
        w.bytes(body)
        w.text("sig")
        w.bytes(sig)
        return w.data
    }

    public static func decode(_ data: Data) -> (body: Data, sig: Data)? {
        guard (1...maxBytes).contains(data.count), let o = try? KotlinxObject(data: data, context: "SignedDeviceList"),
              let body = try? o.bytes("body"), let sig = try? o.bytes("sig") else { return nil }
        return (body, sig)
    }
}
