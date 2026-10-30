import Foundation

/// Kleine Hilfen für Bytes: Hex wie `toHex`/`hexToBytes` in der App, Ganzzahlen in Big Endian wie `ByteBuffer`.
extension Data {
    private static let hexDigits = Array("0123456789abcdef".utf8)

    /// Kleinbuchstaben ohne Trenner – so stehen Schlüssel und IDs überall im Protokoll (watch, Postfach, Speicher).
    public var hex: String {
        var out = [UInt8]()
        out.reserveCapacity(count * 2)
        for b in self {
            out.append(Data.hexDigits[Int(b >> 4)])
            out.append(Data.hexDigits[Int(b & 0x0f)])
        }
        return String(decoding: out, as: UTF8.self)
    }

    /// nil bei ungerader Länge oder fremden Zeichen.
    public init?(hex: String) {
        let chars = Array(hex.utf8)
        guard chars.count % 2 == 0 else { return nil }
        var out = Data(capacity: chars.count / 2)
        var i = 0
        while i < chars.count {
            guard let hi = Data.nibble(chars[i]), let lo = Data.nibble(chars[i + 1]) else { return nil }
            out.append(hi << 4 | lo)
            i += 2
        }
        self = out
    }

    private static func nibble(_ c: UInt8) -> UInt8? {
        switch c {
        case UInt8(ascii: "0")...UInt8(ascii: "9"): return c - UInt8(ascii: "0")
        case UInt8(ascii: "a")...UInt8(ascii: "f"): return c - UInt8(ascii: "a") + 10
        case UInt8(ascii: "A")...UInt8(ascii: "F"): return c - UInt8(ascii: "A") + 10
        default: return nil
        }
    }

    mutating func appendBigEndian(_ value: Int64) {
        appendBigEndian(UInt64(bitPattern: value))
    }

    mutating func appendBigEndian(_ value: UInt64) {
        for shift in stride(from: 56, through: 0, by: -8) { append(UInt8(truncatingIfNeeded: value >> UInt64(shift))) }
    }

    mutating func appendBigEndian(_ value: UInt32) {
        for shift in stride(from: 24, through: 0, by: -8) { append(UInt8(truncatingIfNeeded: value >> UInt32(shift))) }
    }

    mutating func appendBigEndian(_ value: UInt16) {
        append(UInt8(value >> 8))
        append(UInt8(value & 0xff))
    }

    /// Ein unabhängiger Ausschnitt mit Index ab 0 – Data-Slices behalten sonst die Indizes des Originals.
    func bytes(_ range: Range<Int>) -> Data {
        Data(self[(startIndex + range.lowerBound)..<(startIndex + range.upperBound)])
    }

    func readBigEndianInt64(at offset: Int) -> Int64 {
        var v: UInt64 = 0
        for i in 0..<8 { v = v << 8 | UInt64(self[startIndex + offset + i]) }
        return Int64(bitPattern: v)
    }

    func readBigEndianUInt32(at offset: Int) -> UInt32 {
        var v: UInt32 = 0
        for i in 0..<4 { v = v << 8 | UInt32(self[startIndex + offset + i]) }
        return v
    }

    func readBigEndianUInt16(at offset: Int) -> UInt16 {
        UInt16(self[startIndex + offset]) << 8 | UInt16(self[startIndex + offset + 1])
    }

    /// Überschreibt den Inhalt mit Nullen (Schlüsselmaterial nach Gebrauch).
    mutating func wipe() {
        resetBytes(in: 0..<count)
    }
}

extension String {
    /// 64 Hex-Zeichen in Kleinbuchstaben – ein MeshUp-Schlüssel (wie NetIds.isKey in der App).
    public var isMeshKey: Bool {
        utf8.count == 64 && utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
    }
}
