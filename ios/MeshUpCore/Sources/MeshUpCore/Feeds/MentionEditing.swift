import Foundation

/// Erwähnungen beim Schreiben (util/Mentions.kt der App, gemeinsame Fälle in app/src/test/resources/mention_cases.json): „@Name“
/// steht im Klartext, dazu je Erwähnung ein Bereich mit der ID ([Mention], UTF-16 wie in der App). Hier: was der Editor braucht –
/// Bereiche beim Tippen mitführen ([edit]), Vorschläge nach „@“ ([query]), einen Vorschlag einsetzen ([insert]), vor dem Senden
/// kürzen ([trimmed]) und Namen zur Suche passend finden ([match]).
///
/// Wer in eine Erwähnung hinein löscht, löscht sie ganz; wer darin tippt oder eine Auswahl über ihren Rand ersetzt, macht sie zu
/// gewöhnlichem Text. Vorschläge erscheinen nach einem „@“ am Wortanfang, solange bis zur Schreibmarke höchstens [maxQuery]
/// Zeichen ohne Zeilenumbruch stehen und die Stelle nicht schon in einer Erwähnung liegt.
public enum MentionEditing {
    /// So viele Zeichen nach dem „@“ zählen noch als Suche nach einem Namen.
    public static let maxQuery = 40
    /// Zeichen, nach denen ein „@“ einen Namen beginnt (außer Leerraum).
    static let openers = Set("([{\"'„“‚‘«»‹›*_~".utf16)

    // ---------------------------------------------------------------- Senden

    /// Text vor dem Senden: Leerraum außen weg und höchstens [maxLength] UTF-16-Einheiten – die Bereiche rücken mit, was nicht
    /// mehr ganz im Text steht, fällt weg (Mentions.trimmed).
    public static func trimmed(_ text: String, _ mentions: [Mention], maxLength: Int) -> (text: String, mentions: [Mention]) {
        let lead = text.utf16.count - String(text.unicodeScalars.drop(while: isTrimmed)).utf16.count
        let out = ProfileRules.prefixUTF16(text.kotlinTrimmed, maxLength)
        let shifted = mentions.map { Mention(id: $0.id, start: $0.start - lead, length: $0.length) }
        return (out, Mention.clean(shifted, text: out))
    }

    private static func isTrimmed(_ s: Unicode.Scalar) -> Bool {
        CharacterSet.whitespacesAndNewlines.contains(s) || CharacterSet.controlCharacters.contains(s)
    }

    // ---------------------------------------------------------------- Tippen

    /// Ergebnis einer Änderung: neuer Text (anders als getippt, wenn eine Erwähnung ganz wegfiel), Bereiche, Schreibmarke.
    public struct Change: Equatable, Sendable {
        public var text: String
        public var mentions: [Mention]
        public var caret: Int?
    }

    /// Text wurde von [old] zu [new] geändert; [caret] = Schreibmarke danach (UTF-16, sonst unbekannt). Bereiche wandern mit, fallen
    /// weg oder nehmen ihre Erwähnung ganz mit. [expand] = false: nie ganz löschen – die angebrochene Erwähnung wird Text.
    public static func edit(old: String, new: String, mentions: [Mention], caret: Int? = nil, expand: Bool = true) -> Change {
        if old == new || mentions.isEmpty { return Change(text: new, mentions: mentions, caret: nil) }
        let o = Array(old.utf16), n = Array(new.utf16)
        let d = diff(o, n, caret: caret)
        let removed = d.oldEnd - d.start
        let inserted = d.newEnd - d.start
        // Nur gelöscht, ganz innerhalb einer Erwähnung (aber nicht sie ganz): sie fällt ganz weg.
        if expand && inserted == 0 && removed > 0,
           let index = mentions.firstIndex(where: { d.start >= $0.start && d.oldEnd <= $0.end && removed < $0.length }) {
            let hit = mentions[index]
            let rest = hit.end - removed
            let text = string(Array(n[0..<hit.start]) + Array(n[rest...]))
            var shifted = [Mention]()
            for (i, m) in mentions.enumerated() where i != index {
                shifted.append(m.start >= hit.end ? Mention(id: m.id, start: m.start - hit.length, length: m.length) : m)
            }
            return Change(text: text, mentions: shifted, caret: hit.start)
        }
        let delta = inserted - removed
        let kept = mentions.compactMap { m -> Mention? in
            if m.end <= d.start { return m }
            if m.start >= d.oldEnd { return Mention(id: m.id, start: m.start + delta, length: m.length) }
            return nil
        }
        return Change(text: new, mentions: kept, caret: nil)
    }

    /// Kleinster geänderter Bereich: [start, oldEnd) im alten Text wurde zu [start, newEnd) im neuen. Mehrdeutig (gleiche Zeichen
    /// am Rand, etwa die Rücktaste im „nn“ von „Anna“): so verschoben, dass er an der Schreibmarke endet.
    private static func diff(_ o: [UInt16], _ n: [UInt16], caret: Int?) -> (start: Int, oldEnd: Int, newEnd: Int) {
        let shorter = min(o.count, n.count)
        var p = 0
        while p < shorter && o[p] == n[p] { p += 1 }
        var s = 0
        while s < shorter - p && o[o.count - 1 - s] == n[n.count - 1 - s] { s += 1 }
        var start = p
        var oldEnd = o.count - s
        var newEnd = n.count - s
        if let caret, caret >= 0, caret < newEnd {
            let t = newEnd - caret
            if t <= start && o[(oldEnd - t)..<oldEnd].elementsEqual(n[(newEnd - t)..<newEnd]) {
                start -= t
                oldEnd -= t
                newEnd -= t
            }
        }
        return (start, oldEnd, newEnd)
    }

    // ---------------------------------------------------------------- Vorschläge

    /// Angefangene Erwähnung: „@“ bei [start], getippt bis [end] (die Schreibmarke), gesucht wird [text].
    public struct Query: Equatable, Sendable {
        public var start: Int
        public var end: Int
        public var text: String

        public init(start: Int, end: Int, text: String) {
            self.start = start
            self.end = end
            self.text = text
        }
    }

    /// Wird an der Schreibmarke [cursor] (UTF-16) gerade ein Name nach „@“ getippt? nil = nein.
    public static func query(_ text: String, cursor: Int, mentions: [Mention]) -> Query? {
        let u = Array(text.utf16)
        guard cursor >= 0, cursor <= u.count else { return nil }
        var i = cursor - 1
        while i >= 0 && cursor - i <= maxQuery + 1 {
            let c = u[i]
            if c == 0x0A || c == 0x0D { return nil }
            if c == 0x40 {
                if i > 0, !isWhitespace(u[i - 1]), !openers.contains(u[i - 1]) { return nil }
                if mentions.contains(where: { i >= $0.start && i < $0.end }) { return nil }
                let q = Array(u[(i + 1)..<cursor])
                if let first = q.first, isWhitespace(first) { return nil }
                if q.filter({ $0 == 0x20 }).count > 2 { return nil }
                return Query(start: i, end: cursor, text: string(q))
            }
            i -= 1
        }
        return nil
    }

    /// Text nach [insert]: mit der neuen Erwähnung, die Schreibmarke dahinter (hinter dem Leerzeichen).
    public struct Inserted: Equatable, Sendable {
        public var text: String
        public var mentions: [Mention]
        public var caret: Int
    }

    /// Name für den Text: eine Zeile, Leerraum zusammengefasst, ohne „@“ am Anfang.
    public static func label(_ name: String) -> String {
        let words = name.split(whereSeparator: { $0.isWhitespace }).joined(separator: " ")
        let out = String(words.drop(while: { $0 == "@" }))
        return out.isEmpty ? "?" : out
    }

    /// Statt der angefangenen [query] „@Name “ einsetzen (ein Leerzeichen dahinter, wenn dort keins steht) und die Erwähnung mit
    /// [id] merken.
    public static func insert(_ text: String, mentions: [Mention], query: Query, id: String, name: String) -> Inserted {
        let u = Array(text.utf16)
        let start = min(max(query.start, 0), u.count)
        let end = min(max(query.end, start), u.count)
        let shown = Array(("@" + label(name)).utf16)
        let space = end < u.count && u[end] == 0x20
        let tail: [UInt16] = space ? [] : [0x20]
        let out = Array(u[0..<start]) + shown + tail + Array(u[end...])
        let delta = shown.count + tail.count - (end - start)
        let kept = mentions.compactMap { m -> Mention? in
            if m.end <= start { return m }
            if m.start >= end { return Mention(id: m.id, start: m.start + delta, length: m.length) }
            return nil
        }
        let all = (kept + [Mention(id: id, start: start, length: shown.count)]).sorted { $0.start < $1.start }
        return Inserted(text: string(out), mentions: all, caret: start + shown.count + 1)
    }

    // ---------------------------------------------------------------- Suche

    /// Für die Suche in Namen: klein, ohne Akzente („Zoë“ findet man mit „zoe“).
    public static func fold(_ s: String) -> String {
        var scalars = String.UnicodeScalarView()
        for c in s.lowercased().decomposedStringWithCanonicalMapping.unicodeScalars where !c.properties.generalCategory.isMark {
            scalars.append(c)
        }
        return String(scalars)
    }

    /// Wie gut passt [name] (bzw. [extra], etwa eine Nummer) zur Suche [query]: 0 = Name beginnt so, 1 = ein Wort im Namen beginnt
    /// so, 2 = [extra] bzw. ein Wort darin beginnt so oder die Ziffern stecken in der Nummer; nil = gar nicht. Leer passt immer (0).
    public static func match(_ name: String, query: String, extra: String? = nil) -> Int? {
        let q = fold(query.trimmingCharacters(in: .whitespacesAndNewlines))
        if q.isEmpty { return 0 }
        let n = fold(name)
        if n.hasPrefix(q) { return 0 }
        if words(n).dropFirst().contains(where: { $0.hasPrefix(q) }) || n.contains(" " + q) { return 1 }
        guard let extra else { return nil }
        let x = fold(extra)
        if x.hasPrefix(q) || words(x).contains(where: { $0.hasPrefix(q) }) || x.contains(" " + q) { return 2 }
        // Nummer: Ziffern genügen.
        let digits = q.filter(\.isDecimalDigit)
        let number = q.allSatisfy { $0.isDecimalDigit || $0 == " " || $0 == "+" }
        return number && digits.count >= 3 && extra.filter(\.isDecimalDigit).contains(digits) ? 2 : nil
    }

    private static func words(_ s: String) -> [Substring] {
        s.split(omittingEmptySubsequences: false, whereSeparator: { $0 == " " || $0 == "-" || $0 == "_" || $0 == "." })
    }

    // ---------------------------------------------------------------- Hilfen

    private static func isWhitespace(_ unit: UInt16) -> Bool {
        guard let scalar = Unicode.Scalar(unit) else { return false }
        return Character(scalar).isWhitespace
    }

    private static func string(_ units: [UInt16]) -> String { String(decoding: units, as: UTF16.self) }
}

private extension Unicode.GeneralCategory {
    var isMark: Bool { self == .nonspacingMark || self == .spacingMark || self == .enclosingMark }
}

private extension Character {
    /// Ziffer wie Char.isDigit in Kotlin (Kategorie Nd).
    var isDecimalDigit: Bool { unicodeScalars.count == 1 && unicodeScalars.first!.properties.generalCategory == .decimalNumber }
}
