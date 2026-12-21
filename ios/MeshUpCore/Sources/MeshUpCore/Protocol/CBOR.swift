import Foundation

/// CBOR (RFC 8949) ohne Abhängigkeiten, zugeschnitten auf kotlinx-serialization-cbor (Codec.cbor in der App):
///
///  - **Lesen** nimmt jede gültige Kodierung an (bestimmte und unbestimmte Längen, alle Gleitkomma-Breiten) und lehnt
///    doppelte Map-Schlüssel ab – wie relay/src/mesh/cbor.js.
///  - **Schreiben** ([CBORWriter]) so, wie kotlinx schreibt: Maps und Listen mit unbestimmter Länge (0xBF/0x9F … 0xFF),
///    Ganzzahlen so kurz wie möglich, Double immer 8 Byte, ByteArray ohne @ByteString als Zahlenliste mit Vorzeichen.
///    Welche Felder in welcher Reihenfolge stehen, legen die Inhalte selbst fest (Payload.swift).
public indirect enum CBOR: Equatable, Sendable {
    case unsigned(UInt64)
    /// Wert = −1 − n.
    case negative(UInt64)
    case bytes(Data)
    case text(String)
    case array([CBOR])
    case map([CBORPair])
    case bool(Bool)
    case null
    case undefined
    case float(Double)
    case tagged(UInt64, CBOR)
    case simple(UInt8)

    /// Ganzzahl als Int64, wenn sie hineinpasst.
    public var int64: Int64? {
        switch self {
        case .unsigned(let n): return n <= UInt64(Int64.max) ? Int64(n) : nil
        case .negative(let n): return n <= UInt64(Int64.max) ? -1 - Int64(n) : nil
        default: return nil
        }
    }
}

public struct CBORPair: Equatable, Sendable {
    public let key: CBOR
    public let value: CBOR
}

public struct CBORError: Error, CustomStringConvertible, Equatable {
    public let description: String
    init(_ description: String) { self.description = description }
}

// ---------------------------------------------------------------- Lesen

public enum CBORDecoder {
    private static let maxDepth = 64

    /// Halbe Genauigkeit (IEEE 754 binary16) – von Hand, Float16 gibt es nicht auf jeder Plattform.
    static func halfToDouble(_ h: UInt16) -> Double {
        let sign: Double = h & 0x8000 != 0 ? -1 : 1
        let exp = Int((h >> 10) & 0x1f)
        let mant = Double(h & 0x3ff)
        if exp == 0 { return sign * mant * pow(2, -24) }
        if exp == 31 { return mant != 0 ? .nan : sign * .infinity }
        return sign * (1 + mant / 1024) * pow(2, Double(exp - 15))
    }

    /// Genau ein Datenelement; Bytes danach sind ein Fehler.
    public static func decode(_ data: Data) throws -> CBOR {
        var r = Reader(bytes: [UInt8](data))
        let v = try r.item(depth: 0)
        guard r.pos == r.bytes.count else { throw CBORError("CBOR: Daten nach dem Element") }
        return v
    }

    private struct Reader {
        let bytes: [UInt8]
        var pos = 0

        mutating func byte() throws -> UInt8 {
            guard pos < bytes.count else { throw CBORError("CBOR: unerwartetes Ende") }
            defer { pos += 1 }
            return bytes[pos]
        }

        mutating func take(_ n: Int) throws -> [UInt8] {
            guard n >= 0, pos + n <= bytes.count else { throw CBORError("CBOR: unerwartetes Ende") }
            defer { pos += n }
            return Array(bytes[pos..<(pos + n)])
        }

        mutating func argument(_ info: UInt8) throws -> UInt64 {
            switch info {
            case 0..<24: return UInt64(info)
            case 24: return UInt64(try byte())
            case 25: return try take(2).reduce(0) { $0 << 8 | UInt64($1) }
            case 26: return try take(4).reduce(0) { $0 << 8 | UInt64($1) }
            case 27: return try take(8).reduce(0) { $0 << 8 | UInt64($1) }
            default: throw CBORError("CBOR: ungültige Zusatzinformation \(info)")
            }
        }

        mutating func length(_ info: UInt8) throws -> Int {
            let n = try argument(info)
            guard n <= UInt64(bytes.count) else { throw CBORError("CBOR: Länge zu groß") }
            return Int(n)
        }

        mutating func peekBreak() throws -> Bool {
            guard pos < bytes.count else { throw CBORError("CBOR: unerwartetes Ende") }
            if bytes[pos] == 0xff {
                pos += 1
                return true
            }
            return false
        }

        mutating func string(major: UInt8, info: UInt8) throws -> [UInt8] {
            if info != 31 { return try take(try length(info)) }
            var out = [UInt8]()
            while try !peekBreak() {
                let h = try byte()
                guard h >> 5 == major, h & 0x1f != 31 else { throw CBORError("CBOR: ungültiges Stück") }
                out += try take(try length(h & 0x1f))
            }
            return out
        }

        mutating func item(depth: Int) throws -> CBOR {
            guard depth <= maxDepth else { throw CBORError("CBOR: zu tief verschachtelt") }
            let head = try byte()
            let major = head >> 5
            let info = head & 0x1f
            switch major {
            case 0: return .unsigned(try argument(info))
            case 1: return .negative(try argument(info))
            case 2: return .bytes(Data(try string(major: 2, info: info)))
            case 3:
                let raw = try string(major: 3, info: info)
                guard let text = String(bytes: raw, encoding: .utf8) else { throw CBORError("CBOR: Text ist kein gültiges UTF-8") }
                return .text(text)
            case 4:
                var out = [CBOR]()
                if info == 31 {
                    while try !peekBreak() { out.append(try item(depth: depth + 1)) }
                } else {
                    for _ in 0..<(try length(info)) { out.append(try item(depth: depth + 1)) }
                }
                return .array(out)
            case 5:
                var out = [CBORPair]()
                if info == 31 {
                    while try !peekBreak() { out.append(CBORPair(key: try item(depth: depth + 1), value: try item(depth: depth + 1))) }
                } else {
                    for _ in 0..<(try length(info)) { out.append(CBORPair(key: try item(depth: depth + 1), value: try item(depth: depth + 1))) }
                }
                // Der Vergleich unten ist quadratisch – so große Maps gibt es bei uns nicht.
                guard out.count <= 4096 else { throw CBORError("CBOR: Map zu groß") }
                for i in out.indices {
                    for j in out.indices where j > i && out[i].key == out[j].key { throw CBORError("CBOR: Schlüssel doppelt") }
                }
                return .map(out)
            case 6:
                return .tagged(try argument(info), try item(depth: depth + 1))
            default:
                switch info {
                case 20: return .bool(false)
                case 21: return .bool(true)
                case 22: return .null
                case 23: return .undefined
                case 25: return .float(CBORDecoder.halfToDouble(UInt16(try argument(25))))
                case 26: return .float(Double(Float(bitPattern: UInt32(try argument(26)))))
                case 27: return .float(Double(bitPattern: try argument(27)))
                case 0..<20: return .simple(info)
                case 24: return .simple(try byte())
                default: throw CBORError("CBOR: ungültiger einfacher Wert \(info)")
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Schreiben

/// Bausteine für die kotlinx-Kodierung. Klassen schreiben `startMap()`, je Feld `text(name)` und den Wert, dann `end()`.
public struct CBORWriter {
    public private(set) var data = Data()

    public init() {}

    mutating func head(_ major: UInt8, _ value: UInt64) {
        let m = major << 5
        switch value {
        case 0..<24: data.append(m | UInt8(value))
        case 24..<0x100:
            data.append(m | 24)
            data.append(UInt8(value))
        case 0x100..<0x10000:
            data.append(m | 25)
            data.appendBigEndian(UInt16(value))
        case 0x10000..<0x1_0000_0000:
            data.append(m | 26)
            data.appendBigEndian(UInt32(value))
        default:
            data.append(m | 27)
            data.appendBigEndian(value)
        }
    }

    public mutating func int(_ v: Int64) {
        if v >= 0 { head(0, UInt64(v)) } else { head(1, UInt64(-1 - v)) }
    }

    public mutating func text(_ s: String) {
        let b = Data(s.utf8)
        head(3, UInt64(b.count))
        data.append(b)
    }

    /// Byte-String (Major-Typ 2) – für Felder mit @ByteString.
    public mutating func bytes(_ b: Data) {
        head(2, UInt64(b.count))
        data.append(b)
    }

    /// ByteArray ohne @ByteString (und Medienfelder, MediaBytesSerializer Schritt 1): unbestimmte Liste, je Byte eine Zahl mit
    /// Vorzeichen wie Kotlins Byte.
    public mutating func intBytes(_ b: Data) {
        startArray()
        for x in b { int(Int64(Int8(bitPattern: x))) }
        end()
    }

    public mutating func bool(_ v: Bool) { data.append(v ? 0xf5 : 0xf4) }

    public mutating func null() { data.append(0xf6) }

    /// Immer 8 Byte (so schreibt kotlinx Double).
    public mutating func double(_ v: Double) {
        data.append(0xfb)
        data.appendBigEndian(v.bitPattern)
    }

    /// Immer 4 Byte (so schreibt kotlinx Float).
    public mutating func float(_ v: Float) {
        data.append(0xfa)
        data.appendBigEndian(v.bitPattern)
    }

    public mutating func startArray() { data.append(0x9f) }

    public mutating func startMap() { data.append(0xbf) }

    public mutating func end() { data.append(0xff) }

    /// Optionales Textfeld: fehlt bei nil (Standardwert null).
    public mutating func optionalText(_ name: String, _ value: String?) {
        guard let value else { return }
        text(name)
        text(value)
    }

    public mutating func intList(_ items: [Int]) {
        startArray()
        for i in items { int(Int64(i)) }
        end()
    }

    /// Liste von Texten wie kotlinx: unbestimmte Länge.
    public mutating func textList(_ items: [String]) {
        startArray()
        for s in items { text(s) }
        end()
    }
}
