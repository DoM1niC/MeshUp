import Foundation

/// Gleitkomma wie kotlinx: Double kommt als 0xFB (8 Byte), Float als 0xFA (4 Byte); gelesen wird jede Breite (und zur Not eine
/// Ganzzahl). Ein Float, der als 0xFA kam, übersteht den Umweg über Double genau.
extension KotlinxObject {
    func double(_ name: String) throws -> Double? {
        guard let v = raw(name) else { return nil }
        switch v {
        case .float(let d): return d
        default:
            if let n = v.int64 { return Double(n) }
            throw CBORError("\(context).\(name): keine Zahl")
        }
    }

    func requiredDouble(_ name: String) throws -> Double {
        guard let d = try double(name) else { throw CBORError("\(context).\(name) fehlt") }
        return d
    }

    func float(_ name: String) throws -> Float? {
        try double(name).map { Float($0) }
    }

    /// Byte-String (@ByteString ohne MediaBytes): kotlinx liest dort nur einen echten Byte-String, wir nehmen beides.
    func requiredBytes(_ name: String) throws -> Data {
        guard let b = try bytes(name) else { throw CBORError("\(context).\(name) fehlt") }
        return b
    }

    func requiredInt(_ name: String) throws -> Int {
        guard let n = try int(name) else { throw CBORError("\(context).\(name) fehlt") }
        return n
    }

    func requiredBool(_ name: String) throws -> Bool {
        guard let b = try bool(name) else { throw CBORError("\(context).\(name) fehlt") }
        return b
    }
}

extension CBORWriter {
    /// Ganzzahlfeld mit Vorgabe 0: fehlt bei 0.
    mutating func optionalInt(_ name: String, _ value: Int64) {
        guard value != 0 else { return }
        text(name)
        int(value)
    }

    /// Wahrheitsfeld mit Vorgabe false: fehlt bei false.
    mutating func optionalTrue(_ name: String, _ value: Bool) {
        guard value else { return }
        text(name)
        bool(true)
    }

    /// Medienfeld (MediaBytesSerializer, Schritt 1): Zahlenliste mit Vorzeichen; fehlt bei nil.
    mutating func optionalIntBytes(_ name: String, _ value: Data?) {
        guard let value else { return }
        text(name)
        intBytes(value)
    }
}
