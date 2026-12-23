import Foundation

/// Eine Zeile einer vCard bzw. eines iCalendar (ContentLines.kt der App; RFC 6350/5545): `[Gruppe.]NAME[;PARAM=WERT…]:Wert`.
/// [name] und die Schlüssel in [params] groß geschrieben, [rawValue] noch kodiert (Escapes, ggf. Quoted-Printable).
struct ContentLine {
    var group: String?
    var name: String
    var params: [String: [String]]
    var rawValue: String

    func param(_ key: String) -> String? { params[key]?.first }

    /// Wert ohne Transportkodierung: Quoted-Printable (vCard 2.1) samt Zeichensatz aufgelöst.
    var decoded: String {
        guard param("ENCODING")?.uppercased() == "QUOTED-PRINTABLE" else { return rawValue }
        return ContentLines.quotedPrintable(rawValue, charset: param("CHARSET"))
    }

    /// Text ohne Escapes (`\n`, `\,`, `\;`, `\\`).
    var text: String { ContentLines.unescape(decoded) }

    /// Strukturierter Wert (N, ADR, ORG): an nicht maskierten Semikolons geteilt, jeder Teil ohne Escapes.
    var components: [String] {
        ContentLines.splitUnescaped(decoded, ";").map { ContentLines.unescape($0).trimmingCharacters(in: .whitespacesAndNewlines) }
    }
}

/// Zeilen lesen – gemeinsam für vCard und iCalendar. Geteilt wird an ASCII-Zeichen in der UTF-8-Ansicht, damit ein folgendes
/// kombinierendes Zeichen kein Trennzeichen verschluckt.
enum ContentLines {
    /// Höchstens so viele (entfaltete) Zeilen – größere Dateien sind keine Visitenkarte und kein Termin.
    private static let maxLines = 20_000

    /// Logische Zeilen: Zeilenenden vereinheitlicht, gefaltete Zeilen wieder zusammengefügt. [quotedPrintable] beachtet zusätzlich
    /// die weichen Umbrüche von vCard 2.1 („=“ am Zeilenende, die Fortsetzung beginnt ohne Leerzeichen).
    static func unfold(_ text: String, quotedPrintable: Bool) -> [String] {
        var out = [String]()
        var softBreak = false
        var source = text
        if source.unicodeScalars.first == "\u{FEFF}" { source.unicodeScalars.removeFirst() }
        source = source.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
        for raw in source.utf8.split(separator: UInt8(ascii: "\n"), omittingEmptySubsequences: false) {
            if out.count >= maxLines { break }
            let line = Substring(raw)
            if softBreak, !out.isEmpty {
                out[out.count - 1].removeLast()
                out[out.count - 1] += line
            } else if !out.isEmpty, let first = raw.first, first == UInt8(ascii: " ") || first == UInt8(ascii: "\t") {
                out[out.count - 1] += Substring(raw.dropFirst())
            } else if line.allSatisfy(\.isWhitespace) {
                softBreak = false
                continue
            } else {
                out.append(String(line))
            }
            softBreak = quotedPrintable && out[out.count - 1].utf8.last == UInt8(ascii: "=") && isQuotedPrintable(out[out.count - 1])
        }
        return out
    }

    private static func isQuotedPrintable(_ line: String) -> Bool {
        guard let colon = valueStart(line), colon > line.startIndex else { return false }
        return line[..<colon].range(of: "QUOTED-PRINTABLE", options: .caseInsensitive) != nil
    }

    /// Stelle des Doppelpunkts vor dem Wert – außerhalb von Anführungszeichen.
    private static func valueStart(_ line: String) -> String.Index? {
        var quoted = false
        for i in line.utf8.indices {
            let c = line.utf8[i]
            if c == UInt8(ascii: "\"") { quoted.toggle() } else if c == UInt8(ascii: ":"), !quoted { return i }
        }
        return nil
    }

    static func parse(_ line: String) -> ContentLine? {
        guard let colon = valueStart(line), colon > line.startIndex else { return nil }
        let parts = splitQuoted(line[..<colon], ";")
        let full = parts[0].trimmingCharacters(in: .whitespaces)
        guard !full.isEmpty else { return nil }
        // Gruppen-Präfix („item1.TEL“).
        let dot = full.utf8.lastIndex(of: UInt8(ascii: "."))
        let group = dot.flatMap { $0 > full.startIndex ? String(full[..<$0]) : nil }
        let name = (dot.map { String(full[full.utf8.index(after: $0)...]) } ?? full).uppercased()
        var params = [String: [String]]()
        for raw in parts.dropFirst() {
            let param = raw.trimmingCharacters(in: .whitespaces)
            if param.isEmpty { continue }
            if let eq = param.utf8.firstIndex(of: UInt8(ascii: "=")) {
                let key = param[..<eq].trimmingCharacters(in: .whitespaces).uppercased()
                params[key, default: []] += splitQuoted(param[param.utf8.index(after: eq)...], ",").map(unquoted)
            } else {
                // vCard 2.1: nackte Parameter („TEL;CELL;VOICE:“, „;QUOTED-PRINTABLE“, „;BASE64“).
                params[encodings.contains(param.uppercased()) ? "ENCODING" : "TYPE", default: []].append(param)
            }
        }
        return ContentLine(group: group, name: name, params: params, rawValue: String(line[line.utf8.index(after: colon)...]))
    }

    private static let encodings: Set<String> = ["QUOTED-PRINTABLE", "BASE64", "B", "8BIT", "7BIT"]

    static func unquoted(_ s: String) -> String {
        let t = s.trimmingCharacters(in: .whitespaces)
        return t.utf8.count >= 2 && t.hasPrefix("\"") && t.hasSuffix("\"") ? String(t.dropFirst().dropLast()) : t
    }

    /// An [separator] teilen, aber nicht innerhalb von Anführungszeichen.
    private static func splitQuoted(_ s: Substring, _ separator: Unicode.Scalar) -> [String] {
        var out = [String]()
        var current = String.UnicodeScalarView()
        var quoted = false
        for c in s.unicodeScalars {
            if c == "\"" { quoted.toggle() }
            if c == separator, !quoted {
                out.append(String(current))
                current = .init()
            } else {
                current.append(c)
            }
        }
        out.append(String(current))
        return out
    }

    /// An [separator] teilen, aber nicht an maskierten (`\;`); die Escapes bleiben für [unescape] stehen.
    static func splitUnescaped(_ s: String, _ separator: Unicode.Scalar) -> [String] {
        var out = [String]()
        var current = String.UnicodeScalarView()
        var it = s.unicodeScalars.makeIterator()
        while let c = it.next() {
            if c == "\\" {
                current.append(c)
                if let next = it.next() { current.append(next) }
            } else if c == separator {
                out.append(String(current))
                current = .init()
            } else {
                current.append(c)
            }
        }
        out.append(String(current))
        return out
    }

    /// `\n` bzw. `\N` → Zeilenumbruch, `\,` `\;` `\:` `\\` → das Zeichen selbst.
    static func unescape(_ s: String) -> String {
        guard s.utf8.contains(UInt8(ascii: "\\")) else { return s }
        var out = String.UnicodeScalarView()
        var it = s.unicodeScalars.makeIterator()
        while let c = it.next() {
            if c == "\\", let next = it.next() {
                out.append(next == "n" || next == "N" ? "\n" : next)
            } else {
                out.append(c)
            }
        }
        return String(out)
    }

    /// Quoted-Printable (vCard 2.1) dekodieren; kaputte Folgen werden übersprungen.
    static func quotedPrintable(_ s: String, charset: String?) -> String {
        var encoding = String.Encoding.utf8
        if let charset {
            let known = CFStringConvertIANACharSetNameToEncoding(charset as CFString)
            if known != kCFStringEncodingInvalidId { encoding = String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(known)) }
        }
        var out = Data()
        let scalars = Array(s.unicodeScalars)
        var i = 0
        while i < scalars.count {
            let c = scalars[i]
            if c == "=" {
                if i + 2 < scalars.count, let high = hex(scalars[i + 1]), let low = hex(scalars[i + 2]) {
                    out.append(high << 4 | low)
                    i += 3
                } else {
                    i += 1
                }
                continue
            }
            out.append(String(c).data(using: encoding, allowLossyConversion: true) ?? Data())
            i += 1
        }
        return String(data: out, encoding: encoding) ?? String(decoding: out, as: UTF8.self)
    }

    private static func hex(_ c: Unicode.Scalar) -> UInt8? {
        switch c {
        case "0"..."9": UInt8(c.value - 48)
        case "a"..."f": UInt8(c.value - 87)
        case "A"..."F": UInt8(c.value - 55)
        default: nil
        }
    }

    /// Bytes einer .vcf- oder .ics-Datei als Text: UTF-8 (mit oder ohne BOM); ist das kein gültiges UTF-8, Windows-1252
    /// (ältere Exporte, etwa Outlook oder vCard 2.1 ohne Zeichensatz).
    static func decode(_ data: Data) -> String {
        var text = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .windowsCP1252) ?? String(data: data, encoding: .isoLatin1) ?? ""
        if text.unicodeScalars.first == "\u{FEFF}" { text.unicodeScalars.removeFirst() }
        return text
    }
}
