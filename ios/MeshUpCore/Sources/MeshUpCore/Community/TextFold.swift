import Foundation

/// Text zum Suchen falten (util/TextFold.kt der App) – ohne Groß/Klein, Akzente und Umlautpunkte, „ß“ wie „ss“ (dazu æ, œ, ø, ł,
/// đ, ı): „sud“ findet „Süd“, „fussball“ findet „Fußball“, „strasse“ findet „Straße“ und umgekehrt. Für die Suche im Reiter
/// „Communitys“ ([CommunityFilter]) und auf der Seite einer Community.
///
/// [find] liefert die Stelle im Originaltext – in UTF-16-Einheiten wie in der App, auch wenn ein Zeichen beim Falten länger wird
/// („ß“) oder ein Akzent als eigenes Zeichen dasteht –, damit die Hervorhebung genau den Treffer markiert. Verglichen wird wie in
/// der App Einheit für Einheit (UTF-16), nicht nach Graphemen.
public enum TextFold {
    /// Treffer im Originaltext: [start] bis ausschließlich [end] (UTF-16).
    public struct Match: Equatable, Sendable {
        public var start: Int
        public var end: Int

        public init(start: Int, end: Int) {
            self.start = start
            self.end = end
        }
    }

    /// Gefalteter Text als UTF-16-Einheiten, je Einheit Anfang und Ende des Zeichens im Original.
    private struct Folded {
        var units: [UInt16] = []
        var starts: [Int] = []
        var ends: [Int] = []
    }

    /// Der gefaltete Text.
    public static func fold(_ text: String) -> String {
        String(decoding: folded(text).units, as: UTF16.self)
    }

    /// Steht [query] (gefaltet, ohne Rand) in [text]? Leere Suche passt immer.
    public static func contains(_ text: String?, _ query: String) -> Bool {
        let q = foldedQuery(query)
        if q.isEmpty { return true }
        guard let text else { return false }
        return index(of: q, in: folded(text).units, from: 0) != nil
    }

    /// Erster Treffer von [query] in [text] ab Stelle [from] (UTF-16) des Originaltexts; nil = keiner bzw. leere Suche.
    public static func find(_ text: String, _ query: String, from: Int = 0) -> Match? {
        let q = foldedQuery(query)
        if q.isEmpty || text.isEmpty { return nil }
        return find(folded(text), q, from: from)
    }

    /// Alle Treffer von [query] in [text], ohne Überlappung.
    public static func findAll(_ text: String, _ query: String) -> [Match] {
        let q = foldedQuery(query)
        if q.isEmpty || text.isEmpty { return [] }
        let f = folded(text)
        var out = [Match]()
        var m = find(f, q, from: 0)
        while let hit = m {
            out.append(hit)
            m = hit.end > hit.start ? find(f, q, from: hit.end) : nil
        }
        return out
    }

    /// Bereich eines Treffers [m] in [text] (für die Hervorhebung); nil, wenn er nicht auf Zeichengrenzen liegt.
    public static func range(of m: Match, in text: String) -> Range<String.Index>? {
        let utf16 = text.utf16
        guard m.start >= 0, m.end >= m.start, m.end <= utf16.count,
              let lower = String.Index(utf16.index(utf16.startIndex, offsetBy: m.start), within: text.unicodeScalars),
              let upper = String.Index(utf16.index(utf16.startIndex, offsetBy: m.end), within: text.unicodeScalars) else { return nil }
        return lower..<upper
    }

    // ---------------------------------------------------------------- Intern

    private static func foldedQuery(_ query: String) -> [UInt16] {
        folded(query.trimmingCharacters(in: .whitespacesAndNewlines)).units
    }

    private static func find(_ f: Folded, _ q: [UInt16], from: Int) -> Match? {
        // Erste gefaltete Stelle, die zu from oder später gehört.
        var begin = 0
        while begin < f.starts.count && f.starts[begin] < from { begin += 1 }
        guard let at = index(of: q, in: f.units, from: begin) else { return nil }
        return Match(start: f.starts[at], end: f.ends[at + q.count - 1])
    }

    private static func index(of needle: [UInt16], in hay: [UInt16], from: Int) -> Int? {
        guard !needle.isEmpty, hay.count >= needle.count, from <= hay.count - needle.count else { return nil }
        var i = max(0, from)
        while i <= hay.count - needle.count {
            if hay[i] == needle[0] {
                var j = 1
                while j < needle.count && hay[i + j] == needle[j] { j += 1 }
                if j == needle.count { return i }
            }
            i += 1
        }
        return nil
    }

    private static func folded(_ text: String) -> Folded {
        var f = Folded()
        f.units.reserveCapacity(text.utf16.count)
        var i = 0
        for scalar in text.unicodeScalars {
            let len = scalar.utf16.count
            let units = foldPoint(scalar)
            // Fällt ein Zeichen weg (zerlegter Akzent), gehört es zum Zeichen davor – die Hervorhebung nimmt es mit.
            if units.isEmpty, !f.ends.isEmpty { f.ends[f.ends.count - 1] = i + len }
            for u in units {
                f.units.append(u)
                f.starts.append(i)
                f.ends.append(i + len)
            }
            i += len
        }
        return f
    }

    private static func foldPoint(_ scalar: Unicode.Scalar) -> [UInt16] {
        let cp = scalar.value
        if cp < 0x80 {
            // ASCII: nur A–Z klein.
            return [UInt16(cp >= 0x41 && cp <= 0x5A ? cp + 0x20 : cp)]
        }
        switch cp {
        case 0xDF, 0x1E9E: return Array("ss".utf16)
        case 0xE6, 0xC6: return Array("ae".utf16)
        case 0x153, 0x152: return Array("oe".utf16)
        case 0xF8, 0xD8: return Array("o".utf16)
        case 0x142, 0x141: return Array("l".utf16)
        case 0x111, 0x110: return Array("d".utf16)
        case 0x131: return Array("i".utf16)
        default:
            // Klein, zerlegen (NFD) und Akzente (Mn) weglassen – wie die App nur im BMP (sie prüft einzelne UTF-16-Einheiten).
            let lower = String(Character(scalar)).lowercased().decomposedStringWithCanonicalMapping
            var out = [UInt16]()
            for s in lower.unicodeScalars {
                if s.value <= 0xFFFF && s.properties.generalCategory == .nonspacingMark { continue }
                out.append(contentsOf: s.utf16)
            }
            return out
        }
    }
}
