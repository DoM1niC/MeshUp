import Foundation
import XCTest
@testable import MeshUpCore

/// Erwähnungen beim Schreiben (MentionsTest.kt): dieselben Fälle wie App und Computer (app/src/test/resources/mention_cases.json) –
/// Tippen, Vorschläge, Einsetzen, Kürzen vor dem Senden und die Suche in Namen.
final class MentionEditingTests: XCTestCase {
    private func cases(_ key: String) throws -> [[String: Any]] {
        try XCTUnwrap(try Repo.json("app/src/test/resources/mention_cases.json")[key] as? [[String: Any]], key)
    }

    private func spans(_ raw: Any?) -> [Mention] {
        (raw as? [[Any]] ?? []).map { Mention(id: $0[0] as! String, start: ($0[1] as! NSNumber).intValue, length: ($0[2] as! NSNumber).intValue) }
    }

    private func number(_ raw: Any?) -> Int? { (raw as? NSNumber)?.intValue }

    func testEdit() throws {
        let all = try cases("edit")
        XCTAssertFalse(all.isEmpty)
        for c in all {
            let name = c["name"] as? String ?? c.str("new")
            let out = MentionEditing.edit(old: c.str("old"), new: c.str("new"), mentions: spans(c["mentions"]),
                                          caret: number(c["caret"]), expand: c["expand"] as? Bool ?? true)
            XCTAssertEqual(out.text, c.str("text"), name)
            XCTAssertEqual(out.mentions, spans(c["out"]), name)
            XCTAssertEqual(out.caret, number(c["outCaret"]), name)
        }
    }

    func testQuery() throws {
        for c in try cases("query") {
            let q = MentionEditing.query(c.str("text"), cursor: number(c["cursor"]) ?? 0, mentions: spans(c["mentions"]))
            if let e = c["expect"] as? [Any] {
                XCTAssertEqual(q, MentionEditing.Query(start: (e[0] as! NSNumber).intValue, end: (e[1] as! NSNumber).intValue,
                                                       text: e[2] as! String), c.str("text"))
            } else {
                XCTAssertNil(q, c.str("text"))
            }
        }
    }

    func testInsert() throws {
        for c in try cases("insert") {
            let range = c["query"] as! [NSNumber]
            let text = c.str("text")
            let q = MentionEditing.Query(start: range[0].intValue, end: range[1].intValue,
                                         text: (text as NSString).substring(with: NSRange(location: range[0].intValue + 1,
                                                                                          length: range[1].intValue - range[0].intValue - 1)))
            let out = MentionEditing.insert(text, mentions: spans(c["mentions"]), query: q, id: c.str("id"), name: c.str("name"))
            XCTAssertEqual(out.text, c.str("out"), text)
            XCTAssertEqual(out.mentions, spans(c["spans"]), text)
            XCTAssertEqual(out.caret, number(c["caret"]), text)
        }
    }

    func testTrimmed() throws {
        for c in try cases("trimmed") {
            let out = MentionEditing.trimmed(c.str("text"), spans(c["mentions"]), maxLength: number(c["max"]) ?? 0)
            XCTAssertEqual(out.text, c.str("out"), c.str("text"))
            XCTAssertEqual(out.mentions, spans(c["spans"]), c.str("text"))
        }
    }

    func testMatch() throws {
        for c in try cases("match") {
            let rank = MentionEditing.match(c.str("name"), query: c.str("query"), extra: c["extra"] as? String)
            XCTAssertEqual(rank, number(c["rank"]), "\(c.str("name")) / \(c.str("query"))")
        }
    }

    func testLabelAndFold() {
        XCTAssertEqual(MentionEditing.label("  Anna \n Müller "), "Anna Müller")
        XCTAssertEqual(MentionEditing.label("@@"), "?")
        XCTAssertEqual(MentionEditing.fold("Zoë ÄRGER"), "zoe arger")
    }
}
