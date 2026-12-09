import Foundation

/// Notruf an die Notfallkontakte (Payload.Sos, „sos“): Ende-zu-Ende im Umschlag. [seq] zählt die Stände (neuer Standort,
/// beendet); [nearby] = der Absender alarmiert auch Geräte in der Nähe.
public struct SosAlert: Equatable, Sendable {
    /// 32 Hex-Zeichen.
    public var id: String
    public var startedAt: Int64
    public var seq = 0
    /// Zeitpunkt dieses Stands (Uhr des Absenders).
    public var at: Int64
    public var lat: Double?
    public var lon: Double?
    public var accuracy: Float = 0
    public var locatedAt: Int64 = 0
    public var text: String?
    public var ended = false
    public var nearby = false

    public init(id: String, startedAt: Int64, seq: Int = 0, at: Int64, lat: Double? = nil, lon: Double? = nil, accuracy: Float = 0,
                locatedAt: Int64 = 0, text: String? = nil, ended: Bool = false, nearby: Bool = false) {
        self.id = id
        self.startedAt = startedAt
        self.seq = seq
        self.at = at
        self.lat = lat
        self.lon = lon
        self.accuracy = accuracy
        self.locatedAt = locatedAt
        self.text = text
        self.ended = ended
        self.nearby = nearby
    }

    public var hasLocation: Bool { lat != nil && lon != nil }

    init(_ o: KotlinxObject) throws {
        id = try o.requiredString("id")
        startedAt = try o.requiredInt64("startedAt")
        seq = try o.int("seq") ?? 0
        at = try o.requiredInt64("at")
        lat = try o.double("lat")
        lon = try o.double("lon")
        accuracy = try o.float("accuracy") ?? 0
        locatedAt = try o.int64("locatedAt") ?? 0
        text = try o.string("text")
        ended = try o.bool("ended") ?? false
        nearby = try o.bool("nearby") ?? false
    }

    func write(_ w: inout CBORWriter) {
        w.text("id")
        w.text(id)
        w.text("startedAt")
        w.int(startedAt)
        if seq != 0 {
            w.text("seq")
            w.int(Int64(seq))
        }
        w.text("at")
        w.int(at)
        if let lat {
            w.text("lat")
            w.double(lat)
        }
        if let lon {
            w.text("lon")
            w.double(lon)
        }
        if accuracy != 0 {
            w.text("accuracy")
            w.float(accuracy)
        }
        if locatedAt != 0 {
            w.text("locatedAt")
            w.int(locatedAt)
        }
        w.optionalText("text", text)
        if ended {
            w.text("ended")
            w.bool(true)
        }
        if nearby {
            w.text("nearby")
            w.bool(true)
        }
    }

    public static func newId() -> String { Crypto.randomBytes(16).hex }
}

/// Notruf an alle Geräte in der Nähe (SosBeacon.kt, Frame 0x60, WLAN und Bluetooth): wird weitergereicht, auch von Fremden. Alles außer
/// [hops] ist mit dem Identitätsschlüssel [key] signiert (XEdDSA über [signedBytes]).
public struct SosBeacon: Equatable, Sendable {
    public static let idSize = 16
    public static let defaultMaxHops = 6
    public static let maxHopsLimit = 8
    public static let maxName = 64
    public static let maxText = 280
    public static let maxBytes = 2048
    static let label = Data("MeshUp-sos/1".utf8)

    /// 16 Byte, zufällig.
    public var id: Data
    /// Öffentlicher X25519-Identitätsschlüssel der Person in Not.
    public var key: Data
    public var name = ""
    public var startedAt: Int64
    public var seq = 0
    public var sentAt: Int64
    public var lat: Double?
    public var lon: Double?
    public var accuracy: Float = 0
    public var locatedAt: Int64 = 0
    public var text: String?
    public var ended = false
    public var maxHops = SosBeacon.defaultMaxHops
    /// Nicht signiert: so oft weitergereicht.
    public var hops = 0
    public var sig = Data()

    public init(id: Data, key: Data, name: String = "", startedAt: Int64, seq: Int = 0, sentAt: Int64, lat: Double? = nil,
                lon: Double? = nil, accuracy: Float = 0, locatedAt: Int64 = 0, text: String? = nil, ended: Bool = false,
                maxHops: Int = SosBeacon.defaultMaxHops, hops: Int = 0, sig: Data = Data()) {
        self.id = id
        self.key = key
        self.name = name
        self.startedAt = startedAt
        self.seq = seq
        self.sentAt = sentAt
        self.lat = lat
        self.lon = lon
        self.accuracy = accuracy
        self.locatedAt = locatedAt
        self.text = text
        self.ended = ended
        self.maxHops = maxHops
        self.hops = hops
        self.sig = sig
    }

    public var idHex: String { id.hex }
    public var hasLocation: Bool { lat != nil && lon != nil }

    /// Was signiert wird: feste Reihenfolge (ByteBuffer, Big Endian), unabhängig von CBOR.
    public func signedBytes() -> Data {
        let nameBytes = Data(name.utf8)
        let textBytes = Data((text ?? "").utf8)
        let flags = (hasLocation ? 1 : 0) | (ended ? 2 : 0) | (text != nil ? 4 : 0)
        var out = SosBeacon.label
        out.append(id)
        out.append(key)
        out.appendBigEndian(startedAt)
        out.appendBigEndian(UInt32(bitPattern: Int32(truncatingIfNeeded: seq)))
        out.appendBigEndian(sentAt)
        out.append(UInt8(flags))
        out.appendBigEndian((lat ?? 0).bitPattern)
        out.appendBigEndian((lon ?? 0).bitPattern)
        out.appendBigEndian(accuracy.bitPattern)
        out.appendBigEndian(locatedAt)
        out.append(UInt8(min(255, max(0, maxHops))))
        out.appendBigEndian(UInt16(truncatingIfNeeded: nameBytes.count))
        out.append(nameBytes)
        out.appendBigEndian(UInt16(truncatingIfNeeded: textBytes.count))
        out.append(textBytes)
        return out
    }

    /// Mit dem eigenen privaten Schlüssel signiert.
    public func signed(privateKey: Data) throws -> SosBeacon {
        var b = self
        b.sig = try XEdDSA.sign(privateKey: privateKey, message: signedBytes())
        return b
    }

    /// Aufbau plausibel? Prüft nicht die Signatur.
    public var isWellFormed: Bool {
        id.count == SosBeacon.idSize && key.count == 32 && sig.count == 64 &&
            name.utf16.count <= SosBeacon.maxName && (text?.utf16.count ?? 0) <= SosBeacon.maxText &&
            seq >= 0 && (1...SosBeacon.maxHopsLimit).contains(maxHops) && (0...255).contains(hops) &&
            (lat == nil) == (lon == nil) &&
            (lat.map { $0.isFinite && (-90...90).contains($0) } ?? true) &&
            (lon.map { $0.isFinite && (-180...180).contains($0) } ?? true) &&
            accuracy.isFinite && accuracy >= 0
    }

    public func verify() -> Bool {
        sig.count == 64 && XEdDSA.verify(publicKey: key, message: signedBytes(), signature: sig)
    }

    public func encode() -> Data {
        var w = CBORWriter()
        w.startMap()
        w.text("id")
        w.intBytes(id)
        w.text("key")
        w.intBytes(key)
        if !name.isEmpty {
            w.text("name")
            w.text(name)
        }
        w.text("startedAt")
        w.int(startedAt)
        if seq != 0 {
            w.text("seq")
            w.int(Int64(seq))
        }
        w.text("sentAt")
        w.int(sentAt)
        if let lat {
            w.text("lat")
            w.double(lat)
        }
        if let lon {
            w.text("lon")
            w.double(lon)
        }
        if accuracy != 0 {
            w.text("accuracy")
            w.float(accuracy)
        }
        if locatedAt != 0 {
            w.text("locatedAt")
            w.int(locatedAt)
        }
        w.optionalText("text", text)
        if ended {
            w.text("ended")
            w.bool(true)
        }
        if maxHops != SosBeacon.defaultMaxHops {
            w.text("maxHops")
            w.int(Int64(maxHops))
        }
        if hops != 0 {
            w.text("hops")
            w.int(Int64(hops))
        }
        // Ein ByteArray-Vorgabewert gilt für kotlinx nie als gleich (Vergleich der Referenz): sig steht immer da.
        w.text("sig")
        w.intBytes(sig)
        w.end()
        return w.data
    }

    /// nil bei kaputten oder zu großen Daten.
    public static func decode(_ data: Data) -> SosBeacon? {
        guard !data.isEmpty, data.count <= maxBytes, let o = try? KotlinxObject(data: data, context: "SosBeacon") else { return nil }
        do {
            return SosBeacon(
                id: try o.requiredBytes("id"),
                key: try o.requiredBytes("key"),
                name: try o.string("name") ?? "",
                startedAt: try o.requiredInt64("startedAt"),
                seq: try o.int("seq") ?? 0,
                sentAt: try o.requiredInt64("sentAt"),
                lat: try o.double("lat"),
                lon: try o.double("lon"),
                accuracy: try o.float("accuracy") ?? 0,
                locatedAt: try o.int64("locatedAt") ?? 0,
                text: try o.string("text"),
                ended: try o.bool("ended") ?? false,
                maxHops: try o.int("maxHops") ?? defaultMaxHops,
                hops: try o.int("hops") ?? 0,
                sig: try o.bytes("sig") ?? Data()
            )
        } catch {
            return nil
        }
    }
}
