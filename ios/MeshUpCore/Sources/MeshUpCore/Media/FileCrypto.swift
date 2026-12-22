import Foundation

/// Bausteine der P2P-Dateien (files/FileTransfers.kt, relay/src/gateway/media.js): Blockgröße, Nonce, Verschlüsselung der
/// Blöcke, Dateinamen. Jeder Block geht mit ChaCha20-Poly1305 (Schlüssel nur im Ende-zu-Ende-Manifest, AD = Datei-ID) und ist per
/// SHA-256 prüfbar – liefern kann ihn jeder, der ihn hat, lesen nur, wer das Manifest kennt.
public enum FileCrypto {
    /// Größte Datei (2 GiB).
    public static let maxSize: Int64 = 2 * 1024 * 1024 * 1024
    /// Blockgrößen, die ein Empfänger annimmt; selbst geschrieben wird 256 KiB bzw. bei sehr großen Dateien mehr.
    public static let minChunk = 64 * 1024
    public static let maxChunk = 512 * 1024
    /// Verschlüsselter Block = Klartext + 16 Byte Tag.
    public static let tagSize = 16

    /// 256 KiB, bei sehr großen Dateien mehr – höchstens 4096 Blöcke (FileTransfers.chunkSizeFor).
    public static func chunkSize(for size: Int64) -> Int {
        let minForCount = (size + 4095) / 4096
        let rounded = ((minForCount + 65535) / 65536) * 65536
        return Int(min(max(rounded, 256 * 1024), Int64(maxChunk)))
    }

    public static func chunkCount(size: Int64, chunkSize: Int) -> Int {
        guard chunkSize > 0 else { return 0 }
        return Int((size + Int64(chunkSize) - 1) / Int64(chunkSize))
    }

    /// Klartextlänge von Block [index] (der letzte ist kürzer).
    public static func plainLength(index: Int, size: Int64, chunkSize: Int) -> Int {
        Int(min(Int64(chunkSize), size - Int64(index) * Int64(chunkSize)))
    }

    /// 4 Null-Bytes + Blockindex als 64 Bit Little Endian.
    public static func nonce(_ index: Int) -> Data {
        var out = Data(count: 12)
        var v = UInt64(UInt32(truncatingIfNeeded: index))
        for i in 4..<12 {
            out[i] = UInt8(v & 0xff)
            v >>= 8
        }
        return out
    }

    /// Chiffretext ‖ Tag (ab Index 0 – CryptoKit liefert sonst einen Ausschnitt).
    public static func seal(key: Data, fileId: Data, index: Int, plain: Data) throws -> Data {
        Data(try Crypto.aeadEncrypt(key: key, nonce: nonce(index), ad: fileId, plaintext: plain))
    }

    public static func open(key: Data, fileId: Data, index: Int, sealed: Data) throws -> Data {
        try Crypto.aeadDecrypt(key: key, nonce: nonce(index), ad: fileId, ciphertext: sealed)
    }

    /// Wie FileTransfers.sanitizeName: Pfad- und Steuerzeichen werden „_“, ohne Leerraum an den Enden, höchstens 120 Zeichen
    /// (UTF-16-Einheiten wie Kotlin), sonst „Datei“ – auch statt „.“ und „..“, das wären Ordner.
    public static func sanitizeName(_ name: String) -> String {
        let forbidden = Set("\\/:*?\"<>|".utf16)
        let units = name.utf16.map { $0 < 0x20 || forbidden.contains($0) ? 0x5f : $0 }
        let replaced = String(decoding: units, as: UTF16.self).trimmingCharacters(in: .whitespacesAndNewlines)
        let cut = String(decoding: Array(replaced.utf16.prefix(120)), as: UTF16.self)
        return cut.allSatisfy(\.isWhitespace) || cut == "." || cut == ".." ? "Datei" : cut
    }
}

/// Bitfeld wie java.util.BitSet: Bit i in Byte i/8 an Stelle i%8 (LSB zuerst); toByteArray kürzt Null-Bytes am Ende.
public struct ChunkBits: Equatable, Sendable {
    private(set) var bytes: [UInt8]

    public init(count: Int = 0) {
        bytes = [UInt8](repeating: 0, count: (count + 7) / 8)
    }

    /// Wie BitSet.valueOf(bytes).
    public init(packed: Data) {
        bytes = [UInt8](packed)
    }

    /// Alle Bits 0..<count gesetzt.
    public static func full(_ count: Int) -> ChunkBits {
        var b = ChunkBits(count: count)
        for i in 0..<count { b.set(i) }
        return b
    }

    public subscript(_ i: Int) -> Bool {
        guard i >= 0, i / 8 < bytes.count else { return false }
        return bytes[i / 8] & (1 << UInt8(i % 8)) != 0
    }

    public mutating func set(_ i: Int) {
        guard i >= 0 else { return }
        if i / 8 >= bytes.count { bytes += [UInt8](repeating: 0, count: i / 8 - bytes.count + 1) }
        bytes[i / 8] |= 1 << UInt8(i % 8)
    }

    public var cardinality: Int { bytes.reduce(0) { $0 + $1.nonzeroBitCount } }

    /// Kleinster freier Index ab [from].
    public func nextClear(_ from: Int = 0) -> Int {
        var i = max(0, from)
        while self[i] { i += 1 }
        return i
    }

    /// Wie BitSet.toByteArray(): ohne Null-Bytes am Ende.
    public var packed: Data {
        var end = bytes.count
        while end > 0 && bytes[end - 1] == 0 { end -= 1 }
        return Data(bytes[0..<end])
    }
}
