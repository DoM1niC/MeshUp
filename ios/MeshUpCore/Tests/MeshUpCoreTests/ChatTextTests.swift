import Foundation
import XCTest
@testable import MeshUpCore

/// Textformatierung, Emoticons und Emoji-Nachrichten – dieselben Fälle wie App (TextFormatTest.kt, EmoticonsTest.kt,
/// EmojiOnlyTest.kt) und Computer (app/src/test/resources/*.json).
final class ChatTextTests: XCTestCase {
    private func cases(_ name: String) throws -> [String: Any] { try Repo.json("app/src/test/resources/\(name)") }

    private func ranges(_ v: Any?) -> [[Int]]? { (v as? [[NSNumber]])?.map { $0.map(\.intValue) } }

    /// Anzeige mit Tags wie tagged() in TextFormatTest.kt: Zeilen außen, dann Formate, Links innen.
    private func tagged(_ text: String, links: [TextFormat.Range] = []) -> String {
        let p = TextFormat.parse(text, links: links)
        struct Item { let s: Int; let e: Int; let prio: Int; let tag: String }
        var items = [Item]()
        for l in p.lines { items.append(Item(s: l.start, e: l.end, prio: 0, tag: l.kind == .quote ? "q" : l.kind == .bullet ? "ul" : "ol")) }
        for s in p.spans {
            let tag: String
            switch s.style {
            case .bold: tag = "b"
            case .italic: tag = "i"
            case .strike: tag = "s"
            case .mono: tag = "m"
            case .code: tag = "c"
            }
            items.append(Item(s: s.start, e: s.end, prio: 1, tag: tag))
        }
        for l in p.links where l.end > l.start { items.append(Item(s: l.start, e: l.end, prio: 2, tag: "a")) }
        items = items.enumerated().sorted { x, y in
            if x.element.s != y.element.s { return x.element.s < y.element.s }
            if x.element.e != y.element.e { return x.element.e > y.element.e }
            if x.element.prio != y.element.prio { return x.element.prio < y.element.prio }
            return x.offset < y.offset
        }.map(\.element)
        let display = Array(p.display.utf16)
        var out = [UInt16]()
        var pos = 0
        var stack = [Item]()
        func emit(_ until: Int) {
            if until > pos { out.append(contentsOf: display[pos..<until]) }
            pos = max(pos, until)
        }
        func close() {
            let top = stack.removeLast()
            emit(p.toDisplay(top.e))
            out.append(contentsOf: Array("</\(top.tag)>".utf16))
        }
        for item in items {
            while let last = stack.last, !(last.s <= item.s && item.e <= last.e) { close() }
            emit(p.toDisplay(item.s))
            out.append(contentsOf: Array("<\(item.tag)>".utf16))
            stack.append(item)
        }
        while !stack.isEmpty { close() }
        emit(display.count)
        return String(decoding: out, as: UTF16.self)
    }

    func testFormatCasesSharedWithAppAndDesktop() throws {
        let list = try cases("text_format_cases.json")["format"] as! [[String: Any]]
        XCTAssertGreaterThanOrEqual(list.count, 60)
        for c in list {
            let name = c.str("name")
            let links = (ranges(c["links"]) ?? []).map { TextFormat.Range($0[0], $0[1]) }
            XCTAssertEqual(tagged(c.str("in"), links: links), c.str("out"), name)
            if let plain = c["plain"] as? String { XCTAssertEqual(TextFormat.plain(c.str("in")), plain, "\(name) (ohne Markierungen)") }
            let parsed = TextFormat.parse(c.str("in"), links: links)
            if let out = ranges(c["linksOut"]) { XCTAssertEqual(parsed.links.map { [$0.start, $0.end] }, out, "\(name) (Links)") }
            if let marks = ranges(c["marks"]) { XCTAssertEqual(parsed.markers.map { [$0.start, $0.end] }, marks, "\(name) (Markierungen)") }
        }
    }

    /// „Hallo [Welt]“ → Text und Auswahl.
    private func selection(_ s: String) -> TextFormat.Edit {
        let u = Array(s.utf16)
        let start = u.firstIndex(of: 0x5B)!
        let end = u.firstIndex(of: 0x5D)! - 1
        return TextFormat.Edit(text: s.replacingOccurrences(of: "[", with: "").replacingOccurrences(of: "]", with: ""), selectionStart: start, selectionEnd: end)
    }

    func testToggleCasesSharedWithAppAndDesktop() throws {
        for c in try cases("text_format_cases.json")["toggle"] as! [[String: Any]] {
            let name = c.str("name")
            let before = selection(c.str("in"))
            let after = selection(c.str("out"))
            let r = TextFormat.toggle(before.text, before.selectionStart, before.selectionEnd, marker: c.str("mark"))
            XCTAssertEqual(r, after, name)
            let partial = (c["partial"] as? Bool) == true
            if r.text.utf16.count > before.text.utf16.count && before.selectionStart != before.selectionEnd && !partial {
                XCTAssertEqual(TextFormat.toggle(r.text, r.selectionStart, r.selectionEnd, marker: c.str("mark")), before, "\(name) (zurück)")
            }
        }
    }

    func testSearchCasesSharedWithAppAndDesktop() throws {
        for c in try cases("text_format_cases.json")["search"] as! [[String: Any]] {
            XCTAssertEqual(TextFormat.matches(c.str("text"), c.str("query")), c["match"] as! Bool, "\(c.str("text")) / \(c.str("query"))")
        }
        XCTAssertEqual(TextFormat.searchable("*fett* _kursiv_"), "fett kursiv")
    }

    func testLinksStayWholeAndWithLinks() {
        let p = TextFormat.parse("_www.x.de_ und *a*b")
        XCTAssertEqual(p.display, "www.x.de und *a*b")
        XCTAssertEqual(p.rawRange(0, 8), TextFormat.Range(1, 9))
        XCTAssertNil(TextFormat.parse("*a* b").rawRange(0, 3))
        XCTAssertNil(TextFormat.parse("- a").rawRange(0, 3))
        let find = { (t: String) in ChatLinks.find(t) }
        let (_, bold) = TextFormat.withLinks("*https://3dns.eu*", find: find)
        XCTAssertEqual(bold.map { [$0.start, $0.end] }, [[1, 16]])
        XCTAssertEqual(bold.first?.url, "https://3dns.eu")
        let (parsed, links) = TextFormat.withLinks("Seite _www.3dns.eu_", find: find)
        XCTAssertEqual(parsed.display, "Seite www.3dns.eu")
        XCTAssertEqual(links.map { [$0.start, $0.end] }, [[7, 18]])
        XCTAssertEqual(ChatLinks.find("Schau auf 3dns.eu vorbei").map(\.url), ["https://3dns.eu"])
    }

    // ---------------------------------------------------------------- Emoticons

    private static let caret = "‸"

    private func value(_ s: String) -> Emoticons.Value {
        let u = Array(s.utf16)
        let c = Array(Self.caret.utf16)[0]
        let at = u.firstIndex(of: c) ?? u.count
        return Emoticons.Value(s.replacingOccurrences(of: Self.caret, with: ""), at, at)
    }

    private func show(_ v: Emoticons.Value) -> String {
        let a = min(v.selectionStart, v.selectionEnd)
        let b = max(v.selectionStart, v.selectionEnd)
        guard a == b else { return v.text }
        let u = Array(v.text.utf16)
        return String(decoding: Array(u[..<a]) + Array(Self.caret.utf16) + Array(u[a...]), as: UTF16.self)
    }

    /// Tippt [keys] (⌫ ← → «…») – jede Taste eine Änderung im Feld.
    private func type(_ start: Emoticons.Value, _ keys: String, off: Bool) -> (Emoticons.Value, Emoticons.Memo) {
        var v = start
        var memo = Emoticons.fresh(start.text)
        func apply(_ next: Emoticons.Value) {
            let step = Emoticons.edit(v, next, memo, other: off)
            v = step.value
            memo = step.memo
        }
        func insert(_ s: String) {
            let u = Array(v.text.utf16)
            let a = min(v.selectionStart, v.selectionEnd)
            let b = max(v.selectionStart, v.selectionEnd)
            let ins = Array(s.utf16)
            apply(Emoticons.Value(String(decoding: Array(u[..<a]) + ins + Array(u[b...]), as: UTF16.self), a + ins.count, a + ins.count))
        }
        /// Eine Stelle (Codepoint) zurück bzw. vor.
        func step(_ text: String, _ at: Int, _ dir: Int) -> Int {
            let u = Array(text.utf16)
            if dir < 0 { return at >= 2 && UTF16.isTrailSurrogate(u[at - 1]) && UTF16.isLeadSurrogate(u[at - 2]) ? at - 2 : at - 1 }
            return at + 1 < u.count && UTF16.isLeadSurrogate(u[at]) && UTF16.isTrailSurrogate(u[at + 1]) ? at + 2 : at + 1
        }
        let scalars = Array(keys.unicodeScalars)
        var i = 0
        while i < scalars.count {
            let c = scalars[i]
            switch c {
            case "«":
                var end = i + 1
                while scalars[end] != "»" { end += 1 }
                insert(String(String.UnicodeScalarView(scalars[(i + 1)..<end])))
                i = end + 1
                continue
            case "⌫":
                let at = v.selectionStart
                if at > 0 {
                    let from = step(v.text, at, -1)
                    let u = Array(v.text.utf16)
                    apply(Emoticons.Value(String(decoding: Array(u[..<from]) + Array(u[at...]), as: UTF16.self), from, from))
                }
            case "←":
                if v.selectionStart > 0 { apply(Emoticons.Value(v.text, step(v.text, v.selectionStart, -1))) }
            case "→":
                if v.selectionStart < v.text.utf16.count { apply(Emoticons.Value(v.text, step(v.text, v.selectionStart, 1))) }
            default:
                insert(String(c))
            }
            i += 1
        }
        return (v, memo)
    }

    func testEmoticonTableLikeApp() throws {
        let table = try cases("emoticon_cases.json")["table"] as! [String: String]
        XCTAssertEqual(table, Emoticons.table)
    }

    func testEmoticonTypingCasesSharedWithAppAndDesktop() throws {
        let list = try cases("emoticon_cases.json")["typing"] as! [[String: Any]]
        XCTAssertGreaterThanOrEqual(list.count, 60)
        for c in list {
            let name = c.str("name")
            let off = (c["off"] as? Bool) == true
            let (v, memo) = type(value(c["start"] as? String ?? ""), c.str("keys"), off: off)
            if let out = c["out"] as? String { XCTAssertEqual(show(v), out, name) }
            if let send = c["send"] as? String { XCTAssertEqual(Emoticons.finish(v, memo).value.text, send, "\(name) (Senden)") }
        }
    }

    // ---------------------------------------------------------------- Emoji-Nachrichten

    func testEmojiOnlyLikeApp() {
        XCTAssertEqual(EmojiOnly.count("😅"), 1)
        XCTAssertEqual(EmojiOnly.count("😂😂"), 2)
        XCTAssertEqual(EmojiOnly.count(" 👍 🎉 🚀 "), 3)
        XCTAssertEqual(EmojiOnly.count("⚽"), 1)
        XCTAssertEqual(EmojiOnly.count("👍🏽"), 1)
        XCTAssertEqual(EmojiOnly.count("👨‍👩‍👧‍👦"), 1)
        XCTAssertEqual(EmojiOnly.count("🏳️‍🌈"), 1)
        XCTAssertEqual(EmojiOnly.count("❤️‍🔥"), 1)
        XCTAssertEqual(EmojiOnly.count("👩‍❤️‍👨"), 1)
        XCTAssertEqual(EmojiOnly.count("🇩🇪"), 1)
        XCTAssertEqual(EmojiOnly.count("🏴󠁧󠁢󠁥󠁮󠁧󠁿"), 1)
        XCTAssertEqual(EmojiOnly.count("1️⃣"), 1)
        XCTAssertEqual(EmojiOnly.count("#⃣"), 1)
        XCTAssertEqual(EmojiOnly.count("🇦🇹🇨🇭"), 2)
        XCTAssertEqual(EmojiOnly.count("❤️"), 1)
        XCTAssertEqual(EmojiOnly.count("☺️"), 1)
        XCTAssertEqual(EmojiOnly.count("❤"), 0)
        XCTAssertEqual(EmojiOnly.count("©"), 0)
        XCTAssertEqual(EmojiOnly.count("★"), 0)
        XCTAssertEqual(EmojiOnly.count("Geil 😅"), 0)
        XCTAssertEqual(EmojiOnly.count("😅!"), 0)
        XCTAssertEqual(EmojiOnly.count("1"), 0)
        XCTAssertEqual(EmojiOnly.count("12"), 0)
        XCTAssertEqual(EmojiOnly.count("😀😀😀😀"), 0)
        XCTAssertEqual(EmojiOnly.count(""), 0)
        XCTAssertEqual(EmojiOnly.count(nil), 0)
        XCTAssertEqual(EmojiOnly.count("   "), 0)
        XCTAssertEqual(EmojiOnly.count("🇩"), 0)
        XCTAssertEqual(EmojiOnly.count("😀‍"), 0)
    }
}
