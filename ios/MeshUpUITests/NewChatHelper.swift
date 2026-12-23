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
}
