import Foundation

/// Suche in der Mitgliederliste der Gruppeninfo (util/MemberSearch.kt der App, gemeinsame Fälle in member_search_cases.json,
/// hier über Vectors/kotlin-members.json). Ab [minMembers] Mitgliedern steht über der Liste ein Suchfeld „Mitglieder suchen“.
///
/// Gesucht wird live in Name und Kennung jedes Mitglieds ([matches]): ohne Groß/Klein und ohne Akzente („jose“ findet „José“,
/// „strasse“ findet „Straße“). Besteht die Suche nur aus Ziffern und Zeichen einer Telefonnummer (mindestens drei Ziffern),
/// zählen nur die Ziffern. Die Reihenfolge der Liste bleibt (Admins zuerst).
public enum MemberSearch {
    /// Ab so vielen Mitgliedern gibt es das Suchfeld.
    public static let minMembers = 15
    /// Längste Suche (MemberSearchField der App).
    public static let maxQuery = 64

    /// Gibt es bei [count] Mitgliedern ein Suchfeld?
    public static func shows(_ count: Int) -> Bool { count >= minMembers }

    /// Text zum Vergleichen: ohne Akzente, klein, „ß“ wie „ss“.
    public static func normalize(_ text: String) -> String {
        var scalars = String.UnicodeScalarView()
        for s in text.decomposedStringWithCanonicalMapping.unicodeScalars where s.properties.generalCategory != .nonspacingMark {
            scalars.append(s)
        }
        return String(scalars).lowercased().replacingOccurrences(of: "ß", with: "ss")
    }

    /// Passt ein Mitglied mit diesen Texten (Name, Kennungen, Nummern; nil wird übersprungen) zur Suche [query]?
    public static func matches(_ query: String, _ texts: [String?]) -> Bool {
        let q = normalize(query).trimmingCharacters(in: .whitespacesAndNewlines)
        if q.isEmpty { return true }
        let digits = asciiDigits(q)
        let number = digits.count >= 3 && q.unicodeScalars.allSatisfy(isNumberScalar)
        return texts.contains { t in
            guard let t, !t.isEmpty else { return false }
            if number && asciiDigits(t).range(of: digits, options: .literal) != nil { return true }
            return normalize(t).range(of: q, options: .literal) != nil
        }
    }

    /// Die Mitglieder aus [items], die zu [query] passen – in ihrer Reihenfolge; leere Suche = alle.
    public static func filter<T>(_ items: [T], query: String, texts: (T) -> [String?]) -> [T] {
        if query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return items }
        return items.filter { matches(query, texts($0)) }
    }

    /// Eingabe im Suchfeld: ohne Zeilenumbruch, höchstens [maxQuery] Zeichen.
    public static func clean(_ query: String) -> String {
        String(query.filter { $0 != "\n" }.prefix(maxQuery))
    }

    private static func asciiDigits(_ s: String) -> String {
        String(String.UnicodeScalarView(s.unicodeScalars.filter { $0.value >= 0x30 && $0.value <= 0x39 }))
    }

    /// Zeichen einer Telefonnummer: Ziffern, „+()./-“ und Leerraum (wie [0-9+()./\-\s] in der App).
    private static func isNumberScalar(_ s: Unicode.Scalar) -> Bool {
        switch s.value {
        case 0x30...0x39: return true
        case 0x2B, 0x28, 0x29, 0x2E, 0x2F, 0x2D: return true
        case 0x20, 0x09, 0x0A, 0x0B, 0x0C, 0x0D: return true
        default: return false
        }
    }
}
