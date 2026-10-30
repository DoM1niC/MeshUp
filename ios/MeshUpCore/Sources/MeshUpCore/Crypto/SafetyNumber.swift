import Foundation

/// Sicherheitsnummer zweier Schlüssel (crypto/SafetyNumber.kt): 60 Ziffern in 12 Fünfergruppen. Beide Seiten sehen dieselbe
/// Nummer (Schlüssel werden sortiert); stimmt sie beim Vergleich überein, sitzt niemand dazwischen.
public enum SafetyNumber {
    /// Nur für zwei MeshUp-Schlüssel (64 Hex-Zeichen, klein).
    public static func of(_ a: String, _ b: String) throws -> [String] {
        guard a.isMeshKey, b.isMeshKey, let ka = Data(hex: a), let kb = Data(hex: b) else {
            throw CryptoError("Sicherheitsnummer nur für MeshUp-Schlüssel")
        }
        // Wie in Kotlin: Vergleich der Hex-Texte (bei gleicher Länge und Kleinbuchstaben dasselbe wie der Bytes).
        let (first, second) = a < b ? (ka, kb) : (kb, ka)
        let digest = [UInt8](Crypto.sha512(Data("MeshUp-safety/1".utf8), first, second))
        return (0..<12).map { i in
            var value: UInt64 = 0
            for j in 0..<5 { value = value << 8 | UInt64(digest[i * 5 + j]) }
            let group = String(value % 100_000)
            return String(repeating: "0", count: 5 - group.count) + group
        }
    }
}
