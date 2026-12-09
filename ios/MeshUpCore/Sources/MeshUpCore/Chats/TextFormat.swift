import Foundation

/// Textformatierung wie bei WhatsApp (util/TextFormat.kt der App, textformat.js am Computer) – mit derselben Auszeichnung:
/// `*fett*`, `_kursiv_`, `~durchgestrichen~`, ```` ```Monospace``` ```` (auch über Zeilen), `` `Code` ``; Zeilen mit „> “ sind
/// ein Zitat, mit „- “ bzw. „* “ eine Aufzählung, mit „1. “ eine nummerierte Liste. Die Zeichen stehen als Klartext in der
/// Nachricht – ältere Versionen zeigen sie einfach.
///
/// Regeln: Markierungen nur an Wortgrenzen (nicht in „2*3*4“ oder „snake_case_name“), nicht über Zeilen (außer ```),
/// verschachtelbar, in Code und Monospace nichts weiter; Links bleiben ganz (Zeichen darin zählen nicht, nur an ihrem Ende).
///
/// Alle Stellen zählen in UTF-16 wie in Kotlin und JavaScript – dieselben Fälle (app/src/test/resources/text_format_cases.json)
/// prüfen App, Computer und dieser Client.
public enum TextFormat {
    public enum Style: Sendable { case bold, italic, strike, mono, code }
    public enum LineKind: Sendable { case quote, bullet, numbered }

    /// Bereich [start, end) im Text (UTF-16).
    public struct Range: Equatable, Hashable, Sendable {
        public let start: Int
        public let end: Int
        public init(_ start: Int, _ end: Int) {
            self.start = start
            self.end = end
        }
    }

    /// Formatierter Inhalt [start, end) im Originaltext (ohne die Markierungen).
    public struct Span: Equatable, Sendable {
        public let start: Int
        public let end: Int
        public let style: Style
    }

    /// Markierung [start, end) im Originaltext: in der Anzeige weg bzw. durch [replacement] ersetzt („- “ → „• “).
    public struct Marker: Equatable, Sendable {
        public let start: Int
        public let end: Int
        public var replacement = ""
    }

    /// Zeile [start, end) (ohne Zeilenumbruch) als Zitat, Aufzählung oder nummerierte Liste.
    public struct Line: Equatable, Sendable {
        public let start: Int
        public let end: Int
        public let kind: LineKind
    }

    /// Link mit Ziel; Bereich [start, end) im Originaltext.
    public struct Link: Equatable, Sendable {
        public let start: Int
        public let end: Int
        public let url: String
        public init(start: Int, end: Int, url: String) {
            self.start = start
            self.end = end
            self.url = url
        }
    }

    /// Markierungszeichen (für die Suche, die sie nicht beachtet).
    public static let markChars: Set<UInt16> = Set("*_~`".utf16)
    static let emphasis: Set<UInt16> = Set("*_~".utf16)

    /// Ergebnis von [parse]; alle Bereiche im Originaltext, [display] ist der Text, wie er angezeigt wird.
    public struct Parsed: Sendable {
        public let text: String
        public let spans: [Span]
        public let markers: [Marker]
        public let lines: [Line]
        /// Die übergebenen Links in derselben Reihenfolge – ohne eine Markierung an ihrem Ende.
        public let links: [Range]
        /// Text ohne Markierungen (Aufzählungen mit „• “) – so steht er in der Blase und in Benachrichtigungen.
        public let display: String
        private let map: [Int]
        /// Stelle in [display] (UTF-16) → Stelle im Original (-1 = ersetztes Zeichen wie „• “).
        private let rawOf: [Int]

        init(text: String, units: [UInt16], spans: [Span], markers: [Marker], lines: [Line], links: [Range]) {
            self.text = text
            self.spans = spans
            self.markers = markers
            self.lines = lines
            self.links = links
            var map = [Int](repeating: 0, count: units.count + 1)
            var out = [UInt16]()
            out.reserveCapacity(units.count)
            var raw = [Int]()
            var r = 0
            var mi = 0
            while r <= units.count {
                if mi < markers.count, markers[mi].start == r {
                    let m = markers[mi]
                    map[r] = out.count
                    let rep = Array(m.replacement.utf16)
                    out.append(contentsOf: rep)
                    raw.append(contentsOf: [Int](repeating: -1, count: rep.count))
                    if m.start + 1 < m.end { for p in (m.start + 1)..<m.end { map[p] = out.count } }
                    r = m.end
                    mi += 1
                    continue
                }
                map[r] = out.count
                if r < units.count {
                    out.append(units[r])
                    raw.append(r)
                }
                r += 1
            }
            self.map = map
            rawOf = raw
            display = String(decoding: out, as: UTF16.self)
        }

        /// Stelle im Originaltext → Stelle in [display].
        public func toDisplay(_ index: Int) -> Int { map[min(max(index, 0), map.count - 1)] }

        /// Bereich [start, end) von [display] → derselbe Text am Stück im Original, sonst nil (eine Markierung oder „• “
        /// dazwischen). Für Links, die erst ohne Markierungen erkennbar sind („_www.x.de_“).
        public func rawRange(_ start: Int, _ end: Int) -> Range? {
            if start < 0 || end > rawOf.count || start >= end { return nil }
            let raw = rawOf[start]
            if raw < 0 { return nil }
            for k in 1..<(end - start) where rawOf[start + k] != raw + k { return nil }
            return Range(raw, raw + (end - start))
        }
    }

    /// Zerlegt [text]. [links] bleiben ganz – Zeichen darin zählen nicht als Markierung, außer Markierungszeichen ganz am Ende.
    public static func parse(_ text: String, links: [Range] = []) -> Parsed { Parser(text, links).run() }

    /// Zerlegen samt Links ([find] z. B. mit NSDataDetector): Links im Original bleiben ganz, endet einer vor einer Markierung
    /// („*https://x.de*“), gilt die Adresse ohne sie. Dazu Links, die erst ohne Markierungen erkennbar sind („_www.x.de_“).
    public static func withLinks(_ text: String, find: (String) -> [Link]) -> (Parsed, [Link]) {
        var usable = [Link]()
        for l in find(text) where usable.isEmpty || l.start >= usable.last!.end { usable.append(l) }
        let parsed = parse(text, links: usable.map { Range($0.start, $0.end) })
        let units = Array(text.utf16)
        var links = [Link]()
        for (i, l) in usable.enumerated() {
            let r = parsed.links[i]
            if r.end <= r.start { continue }
            let url: String?
            if r.end == l.end {
                url = l.url
            } else {
                let piece = String(decoding: units[r.start..<r.end], as: UTF16.self)
                url = find(piece).first { $0.start == 0 && $0.end == r.end - r.start }?.url
            }
            if let url { links.append(Link(start: r.start, end: r.end, url: url)) }
        }
        if !parsed.markers.isEmpty {
            for l in find(parsed.display) {
                guard let r = parsed.rawRange(l.start, l.end) else { continue }
                if !links.contains(where: { $0.start < r.end && r.start < $0.end }) { links.append(Link(start: r.start, end: r.end, url: l.url)) }
            }
            links.sort { $0.start < $1.start }
        }
        return (parsed, links)
    }

    /// Text ohne Markierungen – für Benachrichtigungen, Vorschauen und alles, was nicht formatieren kann.
    public static func plain(_ text: String) -> String {
        if !text.utf16.contains(where: { markChars.contains($0) || $0 == 0x3E || $0 == 0x2D }) { return text }
        return parse(text).display
    }

    /// Suchtext ohne Markierungszeichen: Die Suche findet „fett kursiv“ auch in „*fett* _kursiv_“.
    public static func searchable(_ text: String) -> String {
        String(decoding: text.utf16.filter { !markChars.contains($0) }, as: UTF16.self)
    }

    /// Steht [query] in [text] – mit oder ohne Markierungen, Groß und klein egal?
    public static func matches(_ text: String, _ query: String) -> Bool {
        let q = query.trimmingCharacters(in: .whitespaces)
        if q.isEmpty || text.range(of: q, options: .caseInsensitive) != nil { return true }
        let plainQuery = searchable(q).trimmingCharacters(in: .whitespaces)
        return !plainQuery.isEmpty && searchable(text).range(of: plainQuery, options: .caseInsensitive) != nil
    }

    /// Ergebnis von [toggle]: neuer Text und Auswahl (UTF-16).
    public struct Edit: Equatable, Sendable {
        public let text: String
        public let selectionStart: Int
        public let selectionEnd: Int
        public init(text: String, selectionStart: Int, selectionEnd: Int) {
            self.text = text
            self.selectionStart = selectionStart
            self.selectionEnd = selectionEnd
        }
    }

    /// Fett/Kursiv/Durchgestrichen/Monospace für die Auswahl umschalten wie das Kontextmenü bei WhatsApp: umschließen bzw. – ist
    /// sie schon umschlossen (innen oder außen) – die Markierung entfernen. Leerzeichen am Rand bleiben außen vor; mehrere
    /// Zeilen je Zeile, ``` als Ganzes. Ohne Auswahl ein leeres Paar mit der Schreibmarke in der Mitte.
    public static func toggle(_ text: String, _ selectionStart: Int, _ selectionEnd: Int, marker: String) -> Edit {
        let u = Array(text.utf16)
        let mk = Array(marker.utf16)
        let a = min(max(min(selectionStart, selectionEnd), 0), u.count)
        let b = min(max(max(selectionStart, selectionEnd), 0), u.count)
        let m = mk.count
        if a == b {
            return Edit(text: String(decoding: Array(u[..<a]) + mk + mk + Array(u[a...]), as: UTF16.self), selectionStart: a + m, selectionEnd: a + m)
        }
        var pieces = [Range]()
        if marker == "```" {
            pieces.append(Range(a, b))
        } else {
            var s = a
            while s <= b {
                var nl = b
                if let i = u[s...].firstIndex(of: 0x0A), i <= b { nl = i }
                pieces.append(Range(s, nl))
                s = nl + 1
            }
        }
        let trimmed: [Range] = pieces.compactMap { p in
            var s = p.start
            var e = p.end
            while s < e && isSpace(u[s]) { s += 1 }
            while e > s && isSpace(u[e - 1]) { e -= 1 }
            return s < e ? Range(s, e) : nil
        }
        if trimmed.isEmpty { return Edit(text: text, selectionStart: a, selectionEnd: b) }
        let marks = trimmed.map { marksAround(u, $0, mk) }
        let unwrap = marks.allSatisfy { $0 != nil }
        var edits = [(at: Int, removed: Int, inserted: [UInt16])]()
        for (i, r) in trimmed.enumerated() {
            if unwrap, let found = marks[i] {
                edits.append((found.start, m, []))
                edits.append((found.end, m, []))
            } else if marks[i] == nil {
                edits.append((r.start, 0, mk))
                edits.append((r.end, 0, mk))
            }
        }
        var out = u
        for e in edits.reversed() { out.replaceSubrange(e.at..<(e.at + e.removed), with: e.inserted) }
        return Edit(text: String(decoding: out, as: UTF16.self), selectionStart: mapThrough(a, edits, after: true),
                    selectionEnd: mapThrough(b, edits, after: false))
    }

    private static func starts(_ u: [UInt16], _ mk: [UInt16], at i: Int) -> Bool {
        i >= 0 && i + mk.count <= u.count && Array(u[i..<(i + mk.count)]) == mk
    }

    private static func marksAround(_ u: [UInt16], _ r: Range, _ mk: [UInt16]) -> Range? {
        let m = mk.count
        var lefts = [Int]()
        if starts(u, mk, at: r.start) { lefts.append(r.start) }
        if r.start - m >= 0 && starts(u, mk, at: r.start - m) { lefts.append(r.start - m) }
        var rights = [Int]()
        if r.end - m >= r.start && starts(u, mk, at: r.end - m) { rights.append(r.end - m) }
        if starts(u, mk, at: r.end) { rights.append(r.end) }
        for left in lefts { for right in rights where right >= left + m + 1 { return Range(left, right) } }
        return nil
    }

    private static func mapThrough(_ p: Int, _ edits: [(at: Int, removed: Int, inserted: [UInt16])], after: Bool) -> Int {
        var shift = 0
        for e in edits {
            let end = e.at + e.removed
            if end < p || (end == p && (e.removed > 0 || after)) {
                shift += e.inserted.count - e.removed
            } else if e.at < p {
                return e.at + shift + (after ? e.inserted.count : 0)
            } else {
                break
            }
        }
        return p + shift
    }

    /// Leerraum wie in textformat.js (Character.getType der App: SPACE/LINE/PARAGRAPH_SEPARATOR).
    public static func isSpace(_ c: UInt16) -> Bool {
        if c == 0x20 || c == 0x09 || c == 0x0A || c == 0x0D || c == 0x0B || c == 0x0C { return true }
        guard let s = Unicode.Scalar(c) else { return false }
        switch s.properties.generalCategory {
        case .spaceSeparator, .lineSeparator, .paragraphSeparator: return true
        default: return false
        }
    }

    /// Buchstabe oder Ziffer (Unicode L und Nd, wie Character.isLetterOrDigit(char) – Ersatzzeichen zählen nicht).
    public static func isWord(_ c: UInt16) -> Bool {
        guard let s = Unicode.Scalar(c) else { return false }
        switch s.properties.generalCategory {
        case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter, .decimalNumber: return true
        default: return false
        }
    }

    private final class Parser {
        let text: String
        let u: [UInt16]
        let n: Int
        var guarded: [Bool]
        var atomEnd: [Int]
        var spans = [Span]()
        var markers = [Marker]()
        var lines = [Line]()
        var blocks = [Range]()
        var links = [Range]()
        static let tick: UInt16 = 0x60
        static let newline: UInt16 = 0x0A

        init(_ text: String, _ links: [Range]) {
            self.text = text
            u = Array(text.utf16)
            n = u.count
            guarded = [Bool](repeating: false, count: u.count)
            atomEnd = [Int](repeating: -1, count: u.count)
            self.links = links.map { link in
                let start = min(max(link.start, 0), n)
                let end = min(max(link.end, start), n)
                var inner = end
                while inner > start && TextFormat.markChars.contains(u[inner - 1]) { inner -= 1 }
                for p in start..<inner { guarded[p] = true }
                return Range(start, end)
            }
        }

        func run() -> Parsed {
            fences()
            lineKinds()
            var segment = 0
            var p = 0
            while p < n {
                let end = atomEnd[p]
                if end >= 0 {
                    p = end
                    continue
                }
                if u[p] == Parser.newline {
                    inline(segment, p)
                    segment = p + 1
                }
                p += 1
            }
            inline(segment, n)
            let effective = links.map { link in
                Range(link.start, markers.filter { $0.start >= link.start && $0.start < link.end }.map(\.start).min() ?? link.end)
            }
            let sortedSpans = spans.enumerated().sorted { x, y in
                if x.element.start != y.element.start { return x.element.start < y.element.start }
                if x.element.end != y.element.end { return x.element.end > y.element.end }
                return x.offset < y.offset
            }.map(\.element)
            let sortedMarkers = markers.enumerated().sorted { x, y in
                x.element.start != y.element.start ? x.element.start < y.element.start : x.offset < y.offset
            }.map(\.element)
            let sortedLines = lines.sorted { $0.start < $1.start }
            return Parsed(text: text, units: u, spans: sortedSpans, markers: sortedMarkers, lines: sortedLines, links: effective)
        }

        func free(_ from: Int, _ to: Int) -> Bool { !(from..<to).contains { guarded[$0] } }

        func hasContent(_ from: Int, _ to: Int) -> Bool { from < to && (from..<to).contains { !TextFormat.isSpace(u[$0]) } }

        func indexOf(_ pattern: [UInt16], from: Int) -> Int? {
            guard pattern.count <= n else { return nil }
            var i = max(from, 0)
            while i + pattern.count <= n {
                if u[i] == pattern[0] && (pattern.count == 1 || Array(u[i..<(i + pattern.count)]) == pattern) { return i }
                i += 1
            }
            return nil
        }

        func startsWith(_ s: String, at i: Int) -> Bool {
            let p = Array(s.utf16)
            return i >= 0 && i + p.count <= n && Array(u[i..<(i + p.count)]) == p
        }

        /// ```Monospace``` – auch über Zeilen; Zeilenumbruch direkt nach bzw. vor einem Zaun allein auf der Zeile fällt weg.
        func fences() {
            let fence: [UInt16] = [Parser.tick, Parser.tick, Parser.tick]
            var i = 0
            while i <= n - 3 {
                guard let open = indexOf(fence, from: i) else { break }
                let opens = free(open, open + 3)
                    && (open == 0 || (!TextFormat.isWord(u[open - 1]) && u[open - 1] != Parser.tick))
                    && open + 3 < n && u[open + 3] != Parser.tick
                if !opens {
                    i = open + 1
                    continue
                }
                var close = -1
                var k = open + 3
                while let c = indexOf(fence, from: k) {
                    let closes = free(c, c + 3) && u[c - 1] != Parser.tick
                        && (c + 3 == n || (!TextFormat.isWord(u[c + 3]) && u[c + 3] != Parser.tick))
                    if closes && hasContent(open + 3, c) {
                        close = c
                        break
                    }
                    k = c + 1
                }
                if close < 0 {
                    i = open + 1
                    continue
                }
                var contentStart = open + 3
                var contentEnd = close
                if (open == 0 || u[open - 1] == Parser.newline) && u[contentStart] == Parser.newline { contentStart += 1 }
                if (close + 3 == n || u[close + 3] == Parser.newline) && u[contentEnd - 1] == Parser.newline { contentEnd -= 1 }
                markers.append(Marker(start: open, end: contentStart))
                markers.append(Marker(start: contentEnd, end: close + 3))
                spans.append(Span(start: contentStart, end: contentEnd, style: .mono))
                atomEnd[open] = close + 3
                blocks.append(Range(open, close + 3))
                i = close + 3
            }
        }

        func lineKinds() {
            var start = 0
            while true {
                let end = indexOf([Parser.newline], from: start) ?? n
                if !blocks.contains(where: { $0.start < start && start < $0.end }) { lineKind(start, end) }
                if end >= n { break }
                start = end + 1
            }
        }

        func lineKind(_ start: Int, _ end: Int) {
            if startsWith("> ", at: start) && hasContent(start + 2, end) {
                lines.append(Line(start: start, end: end, kind: .quote))
                markers.append(Marker(start: start, end: start + 2))
            } else if (startsWith("- ", at: start) || startsWith("* ", at: start)) && hasContent(start + 2, end) {
                lines.append(Line(start: start, end: end, kind: .bullet))
                markers.append(Marker(start: start, end: start + 2, replacement: "• "))
            } else {
                var d = start
                while d < end && d - start < 3 && u[d] >= 0x30 && u[d] <= 0x39 { d += 1 }
                if d > start && startsWith(". ", at: d) && hasContent(d + 2, end) { lines.append(Line(start: start, end: end, kind: .numbered)) }
            }
        }

        func inline(_ from: Int, _ to: Int) {
            var j = from
            while j < to {
                let end = atomEnd[j]
                if end >= 0 {
                    j = end
                    continue
                }
                if u[j] == Parser.tick && opensCode(j, to) {
                    let close = closeCode(j, to)
                    if close >= 0 {
                        markers.append(Marker(start: j, end: j + 1))
                        markers.append(Marker(start: close, end: close + 1))
                        spans.append(Span(start: j + 1, end: close, style: .code))
                        atomEnd[j] = close + 1
                        j = close + 1
                        continue
                    }
                }
                j += 1
            }
            emphasis(from, to)
        }

        func opensCode(_ j: Int, _ to: Int) -> Bool {
            !guarded[j] && (j == 0 || (!TextFormat.isWord(u[j - 1]) && u[j - 1] != Parser.tick))
                && j + 1 < to && !TextFormat.isSpace(u[j + 1]) && u[j + 1] != Parser.tick
        }

        func closeCode(_ j: Int, _ to: Int) -> Int {
            var c = j + 2
            while c < to {
                if atomEnd[c] >= 0 { return -1 }
                if u[c] == Parser.tick && !guarded[c] && !TextFormat.isSpace(u[c - 1]) && u[c - 1] != Parser.tick
                    && (c + 1 == n || (!TextFormat.isWord(u[c + 1]) && u[c + 1] != Parser.tick)) {
                    return c
                }
                c += 1
            }
            return -1
        }

        func emphasis(_ from: Int, _ to: Int) {
            var j = from
            while j < to {
                let end = atomEnd[j]
                if end >= 0 {
                    j = end
                    continue
                }
                let c = u[j]
                if TextFormat.emphasis.contains(c) && opens(j, to) {
                    let close = self.close(j, to)
                    if close >= 0 {
                        markers.append(Marker(start: j, end: j + 1))
                        markers.append(Marker(start: close, end: close + 1))
                        spans.append(Span(start: j + 1, end: close, style: styleOf(c)))
                        emphasis(j + 1, close)
                        j = close + 1
                        continue
                    }
                }
                j += 1
            }
        }

        func opens(_ j: Int, _ to: Int) -> Bool {
            !guarded[j] && (j == 0 || !TextFormat.isWord(u[j - 1])) && j + 1 < to && !TextFormat.isSpace(u[j + 1]) && u[j + 1] != u[j]
        }

        func close(_ j: Int, _ to: Int) -> Int {
            let c = u[j]
            var k = j + 1
            while k < to {
                let end = atomEnd[k]
                if end >= 0 {
                    k = end
                    continue
                }
                if k > j + 1 && u[k] == c && !guarded[k] && !TextFormat.isSpace(u[k - 1]) && (k + 1 >= n || !TextFormat.isWord(u[k + 1])) { return k }
                k += 1
            }
            return -1
        }

        func styleOf(_ c: UInt16) -> Style {
            switch c {
            case 0x2A: return .bold
            case 0x5F: return .italic
            default: return .strike
            }
        }
    }
}
