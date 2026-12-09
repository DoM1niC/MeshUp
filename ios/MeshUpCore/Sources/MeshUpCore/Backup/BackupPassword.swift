import Foundation

/// Mindestanforderungen an das Backup-Passwort (BackupPassword der App): Wer die Datei hat, kann offline raten – Argon2id
/// bremst, gegen ein kurzes oder naheliegendes Passwort hilft das nicht.
public enum BackupPassword {
    public static let minLength = 10

    public enum Problem: Sendable, Hashable { case tooShort, onlyDigits, tooSimple }

    /// Was dem Passwort fehlt; leer = erfüllt die Mindestanforderungen.
    public static func problems(_ password: String) -> Set<Problem> {
        var out = Set<Problem>()
        if password.unicodeScalars.count < minLength { out.insert(.tooShort) }
        if !password.isEmpty, password.unicodeScalars.allSatisfy({ $0.properties.generalCategory == .decimalNumber }) { out.insert(.onlyDigits) }
        if !password.isEmpty, isSimple(password) { out.insert(.tooSimple) }
        return out
    }

    /// Grobe Stärke für die Anzeige: 0 = erfüllt die Anforderungen nicht, 1 = ausreichend, 2 = gut, 3 = stark.
    public static func strength(_ password: String) -> Int {
        guard problems(password).isEmpty else { return 0 }
        let units = Array(password.utf16)
        var pool = 0
        if units.contains(where: { (0x61...0x7A).contains($0) }) { pool += 26 }
        if units.contains(where: { (0x41...0x5A).contains($0) }) { pool += 26 }
        if units.contains(where: { (0x30...0x39).contains($0) }) { pool += 10 }
        if units.contains(where: { (0x20...0x7E).contains($0) && !isAsciiLetterOrDigit($0) }) { pool += 33 }
        if units.contains(where: { $0 > 0x7E }) { pool += 40 }
        let bits = Double(units.count) * log2(Double(max(pool, 2)))
        return bits < 55 ? 1 : bits < 80 ? 2 : 3
    }

    private static func isAsciiLetterOrDigit(_ u: UInt16) -> Bool {
        (0x30...0x39).contains(u) || (0x41...0x5A).contains(u) || (0x61...0x7A).contains(u)
    }

    private static let sequences = [
        "abcdefghijklmnopqrstuvwxyz",
        "01234567890123456789",
        "qwertzuiopüasdfghjklöäyxcvbnm",
        "qwertyuiopasdfghjklzxcvbnm",
        "azertyuiopqsdfghjklmwxcvbn",
    ]

    private static let common: Set<String> = [
        "passwort", "password", "meshup", "backup", "geheim", "secret", "qwertz", "qwerty",
        "hallo", "hello", "letmein", "iloveyou", "sommer", "summer", "winter", "admin",
        "passwortpasswort", "passwordpassword", "meshupbackup", "backupmeshup",
        "wolke tinte fahrrad salz", "cloud ink bicycle salt",
    ]

    /// Wenige verschiedene Zeichen, eine Tastatur- oder Zahlenfolge, Wiederholung oder ein Allerweltswort.
    private static func isSimple(_ password: String) -> Bool {
        let lower = password.lowercased()
        let units = Array(lower.utf16)
        if Set(units).count < 5 { return true }
        if sequences.contains(where: { $0.contains(lower) || String($0.reversed()).contains(lower) }) { return true }
        if units.count >= 2, (1...units.count / 2).contains(where: { unit in
            units.count % unit == 0 && stride(from: unit, to: units.count, by: unit).allSatisfy { units[$0..<($0 + unit)] == units[0..<unit] }
        }) { return true }
        let core = lower.trimmingCharacters(in: CharacterSet.letters.inverted)
        return common.contains(core)
    }
}
