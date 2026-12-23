import XCTest
@testable import MeshUpCore

/// Gliederung langer Kontaktlisten (ContactLettersTest der App).
final class ContactLettersTests: XCTestCase {
    func testLetter() {
        XCTAssertEqual(ContactLetters.letter("Ärzte"), "A")
        XCTAssertEqual(ContactLetters.letter(" émile"), "E")
        XCTAssertEqual(ContactLetters.letter("112 Notruf"), "#")
        XCTAssertEqual(ContactLetters.letter("🚀 Rakete"), "#")
        XCTAssertEqual(ContactLetters.letter(""), "#")
    }

    func testShortListHasNoTitles() {
        let s = ContactLetters.sections(["Zoe", "anna", "Ärzte"]) { $0 }
        XCTAssertEqual(s.count, 1)
        XCTAssertNil(s[0].letter)
        XCTAssertEqual(s[0].items, ["anna", "Ärzte", "Zoe"])
        XCTAssertTrue(ContactLetters.sections([String]()) { $0 }.isEmpty)
    }

    func testSectionsWithOtherLast() {
        let s = ContactLetters.sections(["1&1", "Bea", "Ära", "anna", "bert", "🙂"], from: 3) { $0 }
        XCTAssertEqual(s.map(\.letter), ["A", "B", "#"])
        XCTAssertEqual(s[0].items, ["anna", "Ära"])
        XCTAssertEqual(s[1].items, ["Bea", "bert"])
        XCTAssertEqual(Set(s[2].items), ["1&1", "🙂"])
    }
}
