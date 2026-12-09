import Foundation

/// Emoticons beim Tippen zu Emojis wie bei WhatsApp Web und Telegram (util/Emoticons.kt der App, emoticons.js am Computer):
/// „:)“ → 🙂, „:D“ → 😀, „<3“ → ❤️ … Ein Emoticon ist ein ganzes Wort; ersetzt wird, sobald ein getipptes Leerzeichen bzw.
/// ein Zeilenumbruch es abschließt, und beim Senden, was davon noch dasteht. Nicht in Code, „8)“/„B)“ nicht in Listen oder
/// offener Klammer; die Rücktaste gleich danach holt das Emoticon zurück. Eingefügtes und vorbelegter Text bleiben.
///
/// Stellen in UTF-16 wie in der App – dieselben Fälle (app/src/test/resources/emoticon_cases.json).
public enum Emoticons {
    /// Emoticon → Emoji (Reihenfolge wie in der App).
    public static let pairs: [(String, String)] = [
        (":)", "🙂"), (":-)", "🙂"),
        (":D", "😀"), (":-D", "😀"),
        ("xD", "😆"), ("XD", "😆"),
        (";)", "😉"), (";-)", "😉"),
        (":(", "🙁"), (":-(", "🙁"),
        (":'(", "😢"), (":'-(", "😢"),
        (":P", "😛"), (":p", "😛"), (":-P", "😛"), (":-p", "😛"),
        (";P", "😜"), (";p", "😜"), (";-P", "😜"), (";-p", "😜"),
        (":O", "😮"), (":o", "😮"), (":-O", "😮"), (":-o", "😮"),
        (":*", "😘"), (":-*", "😘"),
        ("<3", "❤️"), ("</3", "💔"),
        (":|", "😐"), (":-|", "😐"),
        (":/", "😕"), (":-/", "😕"),
        ("B)", "😎"), ("B-)", "😎"), ("8)", "😎"), ("8-)", "😎"),
        ("^^", "😊"), ("^_^", "😊"),
        (":S", "😖"), (":-S", "😖"),
        (">:(", "😠"), (">:-(", "😠"),
        ("o.O", "😳"), ("O.o", "😳"),
        ("O:)", "😇"), ("O:-)", "😇"),
        ("3:)", "😈"), ("3:-)", "😈"),
        ("(y)", "👍"), ("(Y)", "👍"),
        ("(n)", "👎"), ("(N)", "👎"),
    ]

    public static let table: [String: String] = Dictionary(uniqueKeysWithValues: pairs)
    private static let tableUnits: [[UInt16]: [UInt16]] = Dictionary(uniqueKeysWithValues: pairs.map { (Array($0.0.utf16), Array($0.1.utf16)) })
    private static let strict: Set<[UInt16]> = [Array("8)".utf16), Array("B)".utf16)]

    public struct Range: Equatable, Hashable, Sendable {
        public let start: Int
        public let end: Int
        public init(_ start: Int, _ end: Int) {
            self.start = start
            self.end = end
        }
    }

    /// Emoticon [start, end) im Text.
    public struct Match: Equatable, Sendable {
        public let start: Int
        public let end: Int
        public let emoticon: String
        public let emoji: String
    }

    /// Inhalt eines Eingabefelds samt Auswahl (UTF-16; Cursor: Anfang = Ende).
    public struct Value: Equatable, Sendable {
        public var text: String
        public var selectionStart: Int
        public var selectionEnd: Int
        public init(_ text: String, _ selectionStart: Int? = nil, _ selectionEnd: Int? = nil) {
            self.text = text
            self.selectionStart = selectionStart ?? text.utf16.count
            self.selectionEnd = selectionEnd ?? self.selectionStart
        }
    }

    /// Letzte Ersetzung: Die Rücktaste bei [caret] in [text] holt [emoticon] an [start] zurück.
    public struct Undo: Equatable, Sendable {
        let text: String
        let caret: Int
        let start: Int
        let emoticon: [UInt16]
        let emoji: [UInt16]
    }

    /// Gedächtnis eines Felds: Emoticons, die stehen bleiben ([keep]), und was die Rücktaste zurückholt ([undo]).
    public struct Memo: Equatable, Sendable {
        public var keep: [Range] = []
        public var undo: Undo?
        public init(keep: [Range] = [], undo: Undo? = nil) {
            self.keep = keep
            self.undo = undo
        }
    }

    public struct Step: Equatable, Sendable {
        public let value: Value
        public let memo: Memo
    }

    /// Gedächtnis für von außen gesetzten Text (Entwurf, Bearbeiten, Geteiltes): Seine Emoticons bleiben stehen.
    public static func fresh(_ text: String) -> Memo {
        let u = Array(text.utf16)
        return Memo(keep: words(u, 0, u.count).map { Range($0.start, $0.end) })
    }

    private struct UMatch {
        let start: Int
        let end: Int
        let emoticon: [UInt16]
        let emoji: [UInt16]
    }

    private static func words(_ u: [UInt16], _ from: Int, _ to: Int) -> [UMatch] {
        var out = [UMatch]()
        var s = wordStart(u, min(max(from, 0), u.count))
        while s < u.count && s <= to {
            if TextFormat.isSpace(u[s]) {
                s += 1
                continue
            }
            var e = s
            while e < u.count && !TextFormat.isSpace(u[e]) { e += 1 }
            let word = Array(u[s..<e])
            if let emoji = tableUnits[word] { out.append(UMatch(start: s, end: e, emoticon: word, emoji: emoji)) }
            s = e
        }
        return out
    }

    /// Emoticons in [text] als ganze Wörter, die [from, to) berühren (ohne Prüfung auf Code).
    public static func words(_ text: String, _ from: Int, _ to: Int) -> [Match] {
        words(Array(text.utf16), from, to).map { Match(start: $0.start, end: $0.end, emoticon: string($0.emoticon), emoji: string($0.emoji)) }
    }

    /// Emoticon direkt vor [caret] (ein ganzes Wort bis dorthin, dahinter Leerraum oder Ende) – sonst nil.
    public static func before(_ text: String, _ caret: Int) -> Match? {
        let u = Array(text.utf16)
        if caret <= 0 || caret > u.count || (caret < u.count && !TextFormat.isSpace(u[caret])) { return nil }
        let s = wordStart(u, caret)
        let word = Array(u[s..<caret])
        return tableUnits[word].map { Match(start: s, end: caret, emoticon: string(word), emoji: string($0)) }
    }

    /// Feld geändert von [old] zu [new]. [other]: nicht getippt (eingefügt, Rückgängig, Umwandlung aus) – dann wird nichts
    /// ersetzt, und Emoticons im neuen Teil bleiben stehen. Sonst: Schließt ein getipptes Leerzeichen bzw. ein Zeilenumbruch ein
    /// Emoticon ab, wird es ersetzt; die Rücktaste gleich danach holt es zurück.
    public static func edit(_ old: Value, _ new: Value, _ memo: Memo, other: Bool = false) -> Step {
        let a = Array(old.text.utf16)
        let b = Array(new.text.utf16)
        if a == b {
            let moved = old.selectionStart != new.selectionStart || old.selectionEnd != new.selectionEnd
            var m = memo
            if moved && memo.undo != nil { m.undo = nil }
            return Step(value: new, memo: m)
        }
        let shorter = min(a.count, b.count)
        var p = 0
        while p < shorter && a[p] == b[p] { p += 1 }
        var s = 0
        while s < shorter - p && a[a.count - 1 - s] == b[b.count - 1 - s] { s += 1 }
        let removed = a.count - p - s
        let inserted = b.count - p - s
        let caret = new.selectionStart == new.selectionEnd ? new.selectionStart : -1
        if removed == 0 && caret - inserted >= 0 && caret - inserted < p {
            let at = caret - inserted
            if region(b, 0, a, 0, at) && region(b, caret, a, at, a.count - at) { p = at }
        } else if inserted == 0 && caret >= 0 && caret < p {
            if region(a, 0, b, 0, caret) && region(a, caret + removed, b, caret, b.count - caret) { p = caret }
        }
        let delta = inserted - removed
        var keep: [Range] = memo.keep.compactMap { r in
            if r.end <= p { return r }
            if r.start >= p + removed { return Range(r.start + delta, r.end + delta) }
            return nil
        }

        if let undo = memo.undo, !other, old.text == undo.text, old.selectionStart == undo.caret, old.selectionEnd == undo.caret,
           removed == 1, inserted == 0, p == undo.caret - 1, caret == p {
            // Rücktaste direkt nach dem Ersetzen: Emoticon zurück, dort nicht noch einmal.
            let end = undo.start + undo.emoji.count
            let d = undo.emoticon.count - undo.emoji.count
            let text = Array(b[..<undo.start]) + undo.emoticon + Array(b[end...])
            keep = (keep.map { $0.start >= end ? Range($0.start + d, $0.end + d) : $0 } + [Range(undo.start, undo.start + undo.emoticon.count)])
                .enumerated().sorted { $0.element.start != $1.element.start ? $0.element.start < $1.element.start : $0.offset < $1.offset }.map(\.element)
            return Step(value: Value(string(text), caret + d, caret + d), memo: Memo(keep: keep, undo: nil))
        }

        if other {
            let added = words(b, p, p + inserted).filter { $0.start < p + inserted && $0.end > p }
            return Step(value: new, memo: Memo(keep: merge(keep, added), undo: nil))
        }

        let pure = removed == 0
        if pure { keep = merge(keep, words(b, p, p + inserted).filter { $0.start >= p && $0.end <= p + inserted }) }
        var w = -1
        for i in p..<(p + inserted) where TextFormat.isSpace(b[i]) {
            w = i
            break
        }
        if w > 0 {
            let ts = wordStart(b, w)
            let emoticon = Array(b[ts..<w])
            if let emoji = tableUnits[emoticon], !(pure && ts >= p), !keep.contains(Range(ts, w)), allowed(b, ts, w, emoticon) {
                let d = emoji.count - emoticon.count
                let text = Array(b[..<ts]) + emoji + Array(b[w...])
                let map = { (i: Int) -> Int in i >= w ? i + d : (i > ts ? ts + emoji.count : i) }
                keep = keep.map { $0.start >= w ? Range($0.start + d, $0.end + d) : $0 }
                let t = string(text)
                return Step(value: Value(t, map(new.selectionStart), map(new.selectionEnd)),
                            memo: Memo(keep: keep, undo: Undo(text: t, caret: w + 1 + d, start: ts, emoticon: emoticon, emoji: emoji)))
            }
        }
        return Step(value: new, memo: Memo(keep: keep, undo: nil))
    }

    /// Vor dem Senden: getippte Emoticons, die noch dastehen (etwa am Textende), ersetzen.
    public static func finish(_ value: Value, _ memo: Memo) -> Step {
        let u = Array(value.text.utf16)
        let found = words(u, 0, u.count).filter { !memo.keep.contains(Range($0.start, $0.end)) && allowed(u, $0.start, $0.end, $0.emoticon) }
        if found.isEmpty {
            var m = memo
            m.undo = nil
            return Step(value: value, memo: m)
        }
        var out = [UInt16]()
        var pos = 0
        for m in found {
            out.append(contentsOf: u[pos..<m.start])
            out.append(contentsOf: m.emoji)
            pos = m.end
        }
        out.append(contentsOf: u[pos...])
        func map(_ i: Int) -> Int {
            var shift = 0
            for m in found {
                if i >= m.end {
                    shift += m.emoji.count - m.emoticon.count
                } else if i > m.start {
                    return m.start + shift + m.emoji.count
                }
            }
            return i + shift
        }
        let keep = memo.keep.map { Range(map($0.start), map($0.end)) }
        return Step(value: Value(string(out), map(value.selectionStart), map(value.selectionEnd)), memo: Memo(keep: keep, undo: nil))
    }

    /// Alles, was beim Senden ersetzt würde, ohne Gedächtnis (etwa Text aus einem Feld ohne Tipp-Verfolgung).
    public static func replaceAll(_ text: String) -> String { finish(Value(text), Memo()).value.text }

    private static func allowed(_ u: [UInt16], _ start: Int, _ end: Int, _ emoticon: [UInt16]) -> Bool {
        if strict.contains(emoticon) {
            let lineStart = (u[..<max(start, 0)].lastIndex(of: 0x0A) ?? -1) + 1
            let lineEnd = u[end...].firstIndex(of: 0x0A) ?? u.count
            if lineStart == start && lineEnd != end { return false }
            var depth = 0
            for i in lineStart..<start {
                if u[i] == 0x28 { depth += 1 } else if u[i] == 0x29 && depth > 0 { depth -= 1 }
            }
            if depth > 0 { return false }
        }
        return !inCode(u, start, end)
    }

    private static func inCode(_ u: [UInt16], _ start: Int, _ end: Int) -> Bool {
        let tick: UInt16 = 0x60
        if !u.contains(tick) { return false }
        let parsed = TextFormat.parse(string(u))
        let code = parsed.spans.filter { $0.style == .code || $0.style == .mono }
        if code.contains(where: { $0.start <= start && end <= $0.end }) { return true }
        let taken = { (i: Int) -> Bool in
            parsed.markers.contains { i >= $0.start && i < $0.end } || code.contains { i >= $0.start && i < $0.end }
        }
        let fence: [UInt16] = [tick, tick, tick]
        func indexOfFence(_ from: Int) -> Int {
            var i = from
            while i + 3 <= u.count {
                if u[i] == tick && u[i + 1] == tick && u[i + 2] == tick { return i }
                i += 1
            }
            return -1
        }
        _ = fence
        var f = indexOfFence(0)
        while f >= 0 && f < start {
            if !taken(f) && (f == 0 || (!TextFormat.isWord(u[f - 1]) && u[f - 1] != tick)) && f + 3 < u.count && u[f + 3] != tick { return true }
            f = indexOfFence(f + 3)
        }
        let lineStart = (u[..<max(start, 0)].lastIndex(of: 0x0A) ?? -1) + 1
        for j in lineStart..<start where u[j] == tick && !taken(j) && (j == 0 || (!TextFormat.isWord(u[j - 1]) && u[j - 1] != tick))
            && j + 1 < u.count && !TextFormat.isSpace(u[j + 1]) && u[j + 1] != tick {
            return true
        }
        return false
    }

    private static func wordStart(_ u: [UInt16], _ end: Int) -> Int {
        var s = end
        while s > 0 && !TextFormat.isSpace(u[s - 1]) { s -= 1 }
        return s
    }

    private static func merge(_ keep: [Range], _ add: [UMatch]) -> [Range] {
        if add.isEmpty { return keep }
        var all = keep
        for m in add where !all.contains(Range(m.start, m.end)) { all.append(Range(m.start, m.end)) }
        return all.enumerated().sorted { $0.element.start != $1.element.start ? $0.element.start < $1.element.start : $0.offset < $1.offset }.map(\.element)
    }

    private static func region(_ x: [UInt16], _ xo: Int, _ y: [UInt16], _ yo: Int, _ len: Int) -> Bool {
        if len < 0 || xo < 0 || yo < 0 || xo + len > x.count || yo + len > y.count { return false }
        for k in 0..<len where x[xo + k] != y[yo + k] { return false }
        return true
    }

    private static func string(_ u: [UInt16]) -> String { String(decoding: u, as: UTF16.self) }
}
