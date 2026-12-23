import XCTest

extension XCUIApplication {
    /// „Neuer Chat“ in der Chatliste, darin [id] („chats.add“, „chats.newGroup“, „chats.newBroadcast“, „chats.myCode“).
    func newChat(_ id: String) {
        let new = buttons["chats.new"]
        XCTAssertTrue(new.waitForExistence(timeout: 10))
        new.tap()
        let entry = buttons[id]
        XCTAssertTrue(entry.waitForExistence(timeout: 5))
        entry.tap()
    }

    /// Leere Stelle neben dem Titel: löst nur die Rückfragen des Systems aus. Die Mitte des Bildschirms träfe in der leeren Chatliste
    /// „Kontakt hinzufügen“.
    func tapNeutral() { coordinate(withNormalizedOffset: CGVector(dx: 0.6, dy: 0.135)).tap() }

    /// In der Liste nach unten rollen, bis [element] zu treffen ist (Schalter weiter unten lädt die Liste erst beim Rollen).
    func reveal(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        for _ in 0..<8 where !(element.exists && element.isHittable) { swipeUp(velocity: .slow) }
        XCTAssertTrue(element.exists, "nicht gefunden", file: file, line: line)
    }
}
