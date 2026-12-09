import Foundation

/// Eine kotlinx-Klasse beim Lesen: Map mit Text-Schlüsseln. Wie `Cbor { ignoreUnknownKeys = true }` überliest sie unbekannte
/// Felder; fehlende bekommen beim Aufrufer ihren Standardwert. Ein Feld mit falschem Typ ist ein Fehler (so scheitert auch
/// kotlinx), null gilt als „fehlt“.
struct KotlinxObject {
    private let fields: [String: CBOR]
    let context: String

    init(_ value: CBOR, context: String) throws {
        guard case .map(let pairs) = value else { throw CBORError("\(context): keine Map") }
        var out = [String: CBOR]()
        for p in pairs {
            guard case .text(let k) = p.key else { continue }
            out[k] = p.value
        }
        fields = out
        self.context = context
    }

    init(data: Data, context: String) throws {
        try self.init(try CBORDecoder.decode(data), context: context)
    }

    func has(_ name: String) -> Bool {
        if let v = fields[name], v != .null { return true }
        return false
    }

    /// Rohwert eines Felds (null = fehlt) – für Felder, die unverändert weitergeschrieben werden (etwa ein Datei-Angebot),
    /// und Leser in anderen Dateien (Gleitkomma in Media/KotlinxObject+Media.swift).
    func raw(_ name: String) -> CBOR? {
        guard let v = fields[name], v != .null else { return nil }
        return v
    }

    func string(_ name: String) throws -> String? {
        guard let v = raw(name) else { return nil }
        guard case .text(let s) = v else { throw CBORError("\(context).\(name): kein Text") }
        return s
    }

    func requiredString(_ name: String) throws -> String {
        guard let s = try string(name) else { throw CBORError("\(context).\(name) fehlt") }
        return s
    }

    func int64(_ name: String) throws -> Int64? {
        guard let v = raw(name) else { return nil }
        guard let n = v.int64 else { throw CBORError("\(context).\(name): keine Ganzzahl") }
        return n
    }

    func requiredInt64(_ name: String) throws -> Int64 {
        guard let n = try int64(name) else { throw CBORError("\(context).\(name) fehlt") }
        return n
    }

    func int(_ name: String) throws -> Int? {
        guard let n = try int64(name) else { return nil }
        guard let i = Int32(exactly: n) else { throw CBORError("\(context).\(name): außerhalb von Int") }
        return Int(i)
    }

    func bool(_ name: String) throws -> Bool? {
        guard let v = raw(name) else { return nil }
        guard case .bool(let b) = v else { throw CBORError("\(context).\(name): kein Wahrheitswert") }
        return b
    }

    /// Bytes: Byte-String (@ByteString, Medien ab Schritt 2) oder Zahlenliste (ByteArray ohne @ByteString, Byte mit Vorzeichen).
    func bytes(_ name: String) throws -> Data? {
        guard let v = raw(name) else { return nil }
        return try KotlinxObject.bytes(v, context: "\(context).\(name)")
    }

    static func bytes(_ v: CBOR, context: String) throws -> Data {
        switch v {
        case .bytes(let b): return b
        case .array(let items):
            var out = Data(capacity: items.count)
            for item in items {
                guard let n = item.int64, (-128...255).contains(n) else { throw CBORError("\(context): kein Byte") }
                out.append(UInt8(truncatingIfNeeded: n))
            }
            return out
        default: throw CBORError("\(context): keine Bytes")
        }
    }

    func list(_ name: String) throws -> [CBOR]? {
        guard let v = raw(name) else { return nil }
        guard case .array(let items) = v else { throw CBORError("\(context).\(name): keine Liste") }
        return items
    }

    func stringList(_ name: String) throws -> [String]? {
        guard let items = try list(name) else { return nil }
        return try items.map {
            guard case .text(let s) = $0 else { throw CBORError("\(context).\(name): kein Text") }
            return s
        }
    }

    func intList(_ name: String) throws -> [Int]? {
        guard let items = try list(name) else { return nil }
        return try items.map {
            guard let n = $0.int64, let i = Int32(exactly: n) else { throw CBORError("\(context).\(name): keine Ganzzahl") }
            return Int(i)
        }
    }

    func object(_ name: String) throws -> KotlinxObject? {
        guard let v = raw(name) else { return nil }
        return try KotlinxObject(v, context: "\(context).\(name)")
    }
}
