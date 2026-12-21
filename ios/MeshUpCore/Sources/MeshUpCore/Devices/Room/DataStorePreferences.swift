import Foundation

/// Einstellungen der App als Datei (androidx DataStore Preferences: `datastore/settings.preferences_pb`, Protobuf
/// PreferenceMap { map<string, Value> preferences = 1 }). Value ist eines von: boolean = 1, float = 2, integer = 3 (int32),
/// long = 4, string = 5, string_set = 6 (StringSet { repeated string strings = 1 }), double = 7, bytes = 8.
enum DataStorePreferences {
    enum Value: Equatable, Sendable {
        case bool(Bool)
        case float(Float)
        case int(Int32)
        case long(Int64)
        case string(String)
        case strings([String])
        case double(Double)
        case bytes(Data)
    }

    struct FormatError: Error {}

    // ---------------------------------------------------------------- Schreiben

    static func encode(_ entries: [(String, Value)]) -> Data {
        var out = Data()
        for (key, value) in entries {
            var entry = Data()
            field(&entry, 1, Data(key.utf8))
            field(&entry, 2, encode(value))
            field(&out, 1, entry)
        }
        return out
    }

    private static func encode(_ value: Value) -> Data {
        var v = Data()
        switch value {
        case .bool(let b):
            tag(&v, 1, wire: 0)
            varint(&v, b ? 1 : 0)
        case .float(let f):
            tag(&v, 2, wire: 5)
            withUnsafeBytes(of: f.bitPattern.littleEndian) { v.append(contentsOf: $0) }
        case .int(let i):
            tag(&v, 3, wire: 0)
            // int32 wie protobuf: negativ als 64-Bit-Zweierkomplement (10 Byte).
            varint(&v, UInt64(bitPattern: Int64(i)))
        case .long(let l):
            tag(&v, 4, wire: 0)
            varint(&v, UInt64(bitPattern: l))
        case .string(let s):
            field(&v, 5, Data(s.utf8))
        case .strings(let list):
            var set = Data()
            for s in list { field(&set, 1, Data(s.utf8)) }
            field(&v, 6, set)
        case .double(let d):
            tag(&v, 7, wire: 1)
            withUnsafeBytes(of: d.bitPattern.littleEndian) { v.append(contentsOf: $0) }
        case .bytes(let b):
            field(&v, 8, b)
        }
        return v
    }

    private static func tag(_ out: inout Data, _ number: Int, wire: Int) { varint(&out, UInt64(number << 3 | wire)) }

    private static func field(_ out: inout Data, _ number: Int, _ bytes: Data) {
        tag(&out, number, wire: 2)
        varint(&out, UInt64(bytes.count))
        out.append(bytes)
    }

    private static func varint(_ out: inout Data, _ value: UInt64) {
        var v = value
        while v >= 0x80 {
            out.append(UInt8(v & 0x7F) | 0x80)
            v >>= 7
        }
        out.append(UInt8(v))
    }

    // ---------------------------------------------------------------- Lesen

    /// Alle Einträge; Unbekanntes (neuere Feldnummern) überliest es, Kaputtes wirft.
    static func decode(_ data: Data) throws -> [String: Value] {
        var r = Reader(Array(data))
        var map = [String: Value]()
        while !r.atEnd {
            let (number, wire) = try r.tag()
            guard number == 1, wire == 2 else {
                try r.skip(wire)
                continue
            }
            var entry = Reader(try r.bytes())
            var key: String?
            var value: Value?
            while !entry.atEnd {
                let (n, w) = try entry.tag()
                switch (n, w) {
                case (1, 2): key = String(decoding: try entry.bytes(), as: UTF8.self)
                case (2, 2): value = try decodeValue(try entry.bytes())
                default: try entry.skip(w)
                }
            }
            if let key, let value { map[key] = value }
        }
        return map
    }

    private static func decodeValue(_ bytes: [UInt8]) throws -> Value? {
        var r = Reader(bytes)
        var value: Value?
        while !r.atEnd {
            let (n, w) = try r.tag()
            switch (n, w) {
            case (1, 0): value = .bool(try r.varint() != 0)
            case (2, 5): value = .float(Float(bitPattern: UInt32(truncatingIfNeeded: try r.fixed(4))))
            case (3, 0): value = .int(Int32(truncatingIfNeeded: Int64(bitPattern: try r.varint())))
            case (4, 0): value = .long(Int64(bitPattern: try r.varint()))
            case (5, 2): value = .string(String(decoding: try r.bytes(), as: UTF8.self))
            case (6, 2):
                var set = Reader(try r.bytes())
                var list = [String]()
                while !set.atEnd {
                    let (sn, sw) = try set.tag()
                    if sn == 1 && sw == 2 { list.append(String(decoding: try set.bytes(), as: UTF8.self)) } else { try set.skip(sw) }
                }
                value = .strings(list)
            case (7, 1): value = .double(Double(bitPattern: try r.fixed(8)))
            case (8, 2): value = .bytes(Data(try r.bytes()))
            default: try r.skip(w)
            }
        }
        return value
    }

    private struct Reader {
        let b: [UInt8]
        var i = 0
        init(_ b: [UInt8]) { self.b = b }
        var atEnd: Bool { i >= b.count }

        mutating func varint() throws -> UInt64 {
            var v: UInt64 = 0
            var shift: UInt64 = 0
            while true {
                guard i < b.count, shift < 64 else { throw FormatError() }
                let byte = b[i]
                i += 1
                v |= UInt64(byte & 0x7F) << shift
                if byte < 0x80 { return v }
                shift += 7
            }
        }

        mutating func tag() throws -> (Int, Int) {
            let t = try varint()
            return (Int(t >> 3), Int(t & 7))
        }

        mutating func bytes() throws -> [UInt8] {
            let n = try varint()
            guard n <= UInt64(b.count - i) else { throw FormatError() }
            defer { i += Int(n) }
            return Array(b[i..<i + Int(n)])
        }

        mutating func fixed(_ n: Int) throws -> UInt64 {
            guard b.count - i >= n else { throw FormatError() }
            var v: UInt64 = 0
            for k in 0..<n { v |= UInt64(b[i + k]) << (8 * UInt64(k)) }
            i += n
            return v
        }

        mutating func skip(_ wire: Int) throws {
            switch wire {
            case 0: _ = try varint()
            case 1: _ = try fixed(8)
            case 2: _ = try bytes()
            case 5: _ = try fixed(4)
            default: throw FormatError()
            }
        }
    }
}
