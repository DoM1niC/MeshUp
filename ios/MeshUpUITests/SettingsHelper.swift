import XCTest

extension XCUIApplication {
    /// In den Einstellungen die Seite [id] öffnen („settings.chats“, „settings.account“ …); [title] = Titel der Seite.
    func openSettingsPage(_ id: String, title: String, file: StaticString = #filePath, line: UInt = #line) {
        let row = buttons[id]
        for _ in 0..<6 where !(row.exists && row.isHittable) { swipeUp() }
        XCTAssertTrue(row.exists, id, file: file, line: line)
        row.tap()
        XCTAssertTrue(navigationBars[title].waitForExistence(timeout: 5), title, file: file, line: line)
    }

    /// Eine Seite zurück.
    func leaveSettingsPage(_ title: String) {
        navigationBars[title].buttons.element(boundBy: 0).tap()
    }
}
