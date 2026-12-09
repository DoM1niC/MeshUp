import Foundation

/// Ein Gerät aus einer geprüften Liste (ListedDevice der App).
public struct ListedDevice: Sendable, Equatable, Codable {
    public var key: String
    public var kind: Int
    public var flags: Int
    public var addedAt: Int64

    public var primary: Bool { flags & 1 != 0 }
    /// Computer (DeviceKind.DESKTOP = 3) oder Handy/Tablet.
    public var desktop: Bool { kind == 3 }
}

/// Eine geprüfte Geräteliste: Signatur und Aufbau stimmen (VerifiedDeviceList der App).
public struct VerifiedDeviceList: Sendable, Equatable {
    public var account: String
    public var version: Int64
    public var issuedAt: Int64
    public var devices: [ListedDevice]
    public var revoked: [String]
    /// Unverändert, wie empfangen.
    public var body: Data
    public var sig: Data
}

/// Signierte Geräteliste (mesh/protocol/DeviceList.kt, DeviceListRules.kt): Body kanonisch kodiert (CBOR mit festen Längen,
/// alle Felder), Signatur XEdDSA(Konto, „MeshUp-devices/1“ ‖ Body), Zustimmung jedes Geräts XEdDSA(Gerät, „MeshUp-device/1“ ‖ Konto).
public enum DeviceListRules {
    public static let format = 1
    public static let maxBodyBytes = 8 * 1024
    public static let maxHandheld = 4
    public static let maxDesktop = 2
    public static let maxRevoked = 32
    static let signatureLabel = Data("MeshUp-devices/1".utf8)
    static let proofLabel = Data("MeshUp-device/1".utf8)

    public struct Invalid: Error, Equatable, CustomStringConvertible {
        public var description: String
    }

    public static func verifySignature(account: Data, body: Data, sig: Data) -> Bool {
        (1...maxBodyBytes).contains(body.count) && sig.count == XEdDSA.signatureSize && XEdDSA.verify(publicKey: account, message: signatureLabel + body, signature: sig)
    }

    public static func verifyProof(device: Data, account: Data, proof: Data?) -> Bool {
        guard let proof, proof.count == XEdDSA.signatureSize else { return false }
        return XEdDSA.verify(publicKey: device, message: proofLabel + account, signature: proof)
    }

    /// Signatur und Aufbau einer Liste, die für Konto [account] (Hex) gelten soll.
    public static func check(account: String, body: Data, sig: Data) -> Result<VerifiedDeviceList, Invalid> {
        func invalid(_ r: String) -> Result<VerifiedDeviceList, Invalid> { .failure(Invalid(description: r)) }
        guard let accountBytes = Data(hex: account), accountBytes.count == 32 else { return invalid("Konto ungültig") }
        guard verifySignature(account: accountBytes, body: body, sig: sig) else { return invalid("Signatur passt nicht zum Konto") }
        guard let o = try? KotlinxObject(data: body, context: "devices"),
              let fmt = try? o.int("format"), let bodyAccount = try? o.bytes("account"), let version = try? o.int64("version"),
              let issuedAt = try? o.int64("issuedAt"), let devicesRaw = try? o.list("devices") else { return invalid("Aufbau ungültig") }
        guard fmt == format else { return invalid("Format \(fmt) unbekannt") }
        guard bodyAccount == accountBytes else { return invalid("Liste eines anderen Kontos") }
        guard version > 0 else { return invalid("Version \(version)") }
        guard !devicesRaw.isEmpty else { return invalid("keine Geräte") }
        var entries: [(key: Data, kind: Int, flags: Int, addedAt: Int64, proof: Data?)] = []
        for d in devicesRaw {
            guard let e = try? KotlinxObject(d, context: "device"), let key = try? e.bytes("key"), let kind = try? e.int("kind"),
                  let addedAt = try? e.int64("addedAt") else { return invalid("Aufbau ungültig") }
            let proof: Data? = try? e.bytes("proof")
            entries.append((key, kind, (try? e.int("flags")) ?? 0, addedAt, proof))
        }
        var revokedRaw: [Data] = []
        for r in (try? o.list("revoked")) ?? [] {
            guard case .bytes(let b) = r else { return invalid("Aufbau ungültig") }
            revokedRaw.append(b)
        }
        guard entries.allSatisfy({ $0.key.count == 32 }), revokedRaw.allSatisfy({ $0.count == 32 }) else { return invalid("Schlüssellänge") }
        let devices = entries.map { ListedDevice(key: $0.key.hex, kind: $0.kind, flags: $0.flags, addedAt: $0.addedAt) }
        let revoked = revokedRaw.map(\.hex)
        let keys = Set(devices.map(\.key))
        guard keys.count == devices.count else { return invalid("Gerät doppelt") }
        guard Set(revoked).count == revoked.count else { return invalid("Widerruf doppelt") }
        guard !revoked.contains(where: keys.contains) else { return invalid("Gerät zugleich widerrufen") }
        guard !revoked.contains(account) else { return invalid("Konto widerrufen") }
        guard revoked.count <= maxRevoked else { return invalid("\(revoked.count) Widerrufe") }
        guard devices.filter(\.primary).count == 1 else { return invalid("nicht genau ein Hauptgerät") }
        guard devices.filter(\.desktop).count <= maxDesktop else { return invalid("zu viele Computer") }
        guard devices.filter({ !$0.desktop }).count <= maxHandheld else { return invalid("zu viele Handys/Tablets") }
        for e in entries where e.key != accountBytes {
            guard verifyProof(device: e.key, account: accountBytes, proof: e.proof) else { return invalid("Gerät \(e.key.hex.prefix(8)) ohne gültige Zustimmung") }
        }
        return .success(VerifiedDeviceList(account: account, version: version, issuedAt: issuedAt, devices: devices,
                                           revoked: revoked, body: body, sig: sig))
    }

    public enum Decision: Equatable, Sendable {
        /// Übernehmen: wirksame Geräte, ab jetzt gesperrt, in der Liste aber nicht übernommen.
        case accept(devices: [ListedDevice], newlyRevoked: Set<String>, ignored: Set<String>)
        case unchanged
        case outdated
        case conflict(String)
    }

    /// Gilt [incoming] gegenüber dem bekannten Stand ([current], alle je gesperrten [revoked])? [ownerOf] = Konto, dem ein
    /// Schlüssel schon gehört.
    public static func decide(_ incoming: VerifiedDeviceList, current: VerifiedDeviceList?, revoked known: Set<String>,
                              ownerOf: (String) -> String?) -> Decision {
        if let current {
            if incoming.version < current.version { return .outdated }
            if incoming.version == current.version {
                return incoming.body == current.body ? .unchanged : .conflict("Version \(incoming.version) mit anderem Inhalt")
            }
        }
        let account = incoming.account
        let listed = Set(incoming.devices.map(\.key))
        let dropped = (current?.devices ?? []).map(\.key).filter { !listed.contains($0) }
        func foreign(_ key: String) -> Bool { key != account && ownerOf(key).map { $0 != account } == true }
        let blocked = known.union(incoming.revoked).union(dropped)
        let devices = incoming.devices.filter { ($0.key == account || !blocked.contains($0.key)) && !foreign($0.key) }
        if devices.isEmpty { return .conflict("kein wirksames Gerät") }
        let newlyRevoked = Set((incoming.revoked + dropped).filter { $0 != account && !known.contains($0) && !foreign($0) })
        return .accept(devices: devices, newlyRevoked: newlyRevoked, ignored: listed.subtracting(devices.map(\.key)))
    }
}

/// An welche Geräte ein Inhalt für ein Konto geht (DeliveryTargets der App): das Konto zuerst, dann die übrigen sortiert.
public struct DeliveryTargets: Equatable, Sendable {
    public var account: String
    public var keys: [String]
    public var listVersion: Int64

    /// Genau ein Umschlag an das Konto selbst, ohne Mehrgeräte-Hülle.
    public var single: Bool { keys == [account] }

    public static func single(_ account: String) -> DeliveryTargets { DeliveryTargets(account: account, keys: [account], listVersion: 0) }

    public static func of(_ account: String, devices: [ListedDevice]?, listVersion: Int64) -> DeliveryTargets {
        var seen = Set<String>()
        let keys = (devices ?? []).map(\.key).filter { seen.insert($0).inserted }
        if keys.isEmpty { return single(account) }
        return DeliveryTargets(account: account, keys: keys.filter { $0 == account } + keys.filter { $0 != account }.sorted(), listVersion: listVersion)
    }
}
