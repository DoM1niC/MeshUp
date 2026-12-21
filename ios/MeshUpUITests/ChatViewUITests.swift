import XCTest

/// Chatverlauf (ohne Gegenstelle – der Node antwortet nie): mehrere Nachrichten auswählen und für mich löschen, im Thread
/// antworten, bearbeiten und reagieren, mehrere angepinnte Nachrichten in der Leiste durchschalten.
@MainActor
final class ChatViewUITests: XCTestCase {
    private func launch() -> XCUIApplication {
        let app = XCUIApplication()
        // Eine Adresse, die sicher nicht antwortet – nie der öffentliche Node.
        app.launchArguments = ["-MeshUpResetForTesting", "YES", "-AppleLanguages", "(de)", "-AppleLocale", "de_DE",
                               "-MeshUpNode", "127.0.0.1:9", "-MeshUpAllowLocalNodes", "YES"]
        app.launch()
        return app
    }

    private func onboard(_ app: XCUIApplication, name: String) {
        addUIInterruptionMonitor(withDescription: "Abfragen") { alert in
            for label in ["Erlauben", "Allow", "OK"] where alert.buttons[label].exists {
                alert.buttons[label].tap()
                return true
            }
            return false
        }
        let field = app.textFields["onboarding.name"]
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.tap()
        field.typeText(name)
        app.buttons["onboarding.start"].tap()
        XCTAssertTrue(app.navigationBars["Chats"].waitForExistence(timeout: 10))
        sleep(1)
        // Leere Stelle antippen (löst den Mitteilungs-Dialog aus) – die Mitte träfe „Kontakt hinzufügen“ der leeren Liste.
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.8)).tap()
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for label in ["Erlauben", "Allow"] where springboard.buttons[label].waitForExistence(timeout: 4) {
            springboard.buttons[label].tap()
        }
    }

    /// Kontakt über seinen Link (32 Bytes Schlüssel); danach steht man in seinem Chat.
    private func addContact(_ app: XCUIApplication, name: String, keyByte: UInt8) {
        let key = Data((0..<32).map { keyByte &+ UInt8($0) }).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        app.buttons["chats.add"].tap()
        app.segmentedControls["add.mode"].buttons["Scannen"].tap()
        let field = app.textFields["add.link"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        app.tap()
        field.tap()
        field.typeText("meshup://add?k=\(key)&n=\(name)")
        app.buttons["add.check"].tap()
        let confirm = app.buttons["add.confirm"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 5))
        confirm.tap()
        XCTAssertTrue(app.textViews["chat.input"].waitForExistence(timeout: 10))
    }

    private func send(_ app: XCUIApplication, _ texts: [String], input: String = "chat.input", button: String = "chat.send") {
        let field = app.textViews[input]
        for t in texts {
            field.tap()
            field.typeText(t)
            app.buttons[button].tap()
            XCTAssertTrue(bubble(app, t).waitForExistence(timeout: 10), "„\(t)“ fehlt im Verlauf")
        }
    }

    private func openMenu(on element: XCUIElement, until item: XCUIElement) {
        for _ in 0..<3 {
            element.press(forDuration: 1.2)
            if item.waitForExistence(timeout: 3) { return }
        }
        XCTFail("Kontextmenü ging nicht auf")
    }

    private func bubble(_ app: XCUIApplication, _ text: String) -> XCUIElement {
        app.staticTexts.containing(NSPredicate(format: "label == %@", text)).firstMatch
    }

    private func gone(_ element: XCUIElement, timeout: TimeInterval = 5) -> Bool {
        let e = expectation(for: NSPredicate(format: "exists == false"), evaluatedWith: element)
        return XCTWaiter().wait(for: [e], timeout: timeout) == .completed
    }

    private func screenshot(_ name: String) {
        let shot = XCUIScreen.main.screenshot()
        let attachment = XCTAttachment(screenshot: shot)
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
        if let dir = ProcessInfo.processInfo.environment["MESHUP_SCREENSHOT_DIR"] {
            try? shot.pngRepresentation.write(to: URL(fileURLWithPath: dir).appendingPathComponent("\(name).png"))
        }
    }

    /// „Auswählen“ im Menü, eine zweite antippen, „2 ausgewählt“, Löschen → „2 Nachrichten löschen?“ → „Für mich löschen“.
    func testSelectSeveralAndDeleteForMe() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")
        addContact(app, name: "Anna", keyByte: 0x21)
        send(app, ["Eins", "Zwei", "Drei"])

        openMenu(on: bubble(app, "Eins"), until: app.buttons["Auswählen"])
        app.buttons["Auswählen"].tap()
        let count = app.staticTexts["selection.count"]
        XCTAssertTrue(count.waitForExistence(timeout: 5))
        XCTAssertEqual(count.label, "1 ausgewählt")
        XCTAssertFalse(app.textViews["chat.input"].exists, "Die Leiste ersetzt die Eingabe")
        let zwei = app.descendants(matching: .any).matching(identifier: "message.selectable").matching(NSPredicate(format: "label == 'Zwei'")).firstMatch
        XCTAssertTrue(zwei.waitForExistence(timeout: 5))
        zwei.tap()
        expectation(for: NSPredicate(format: "label == '2 ausgewählt'"), evaluatedWith: count)
        waitForExpectations(timeout: 5)
        screenshot("auswahl-zwei")

        app.buttons["selection.delete"].tap()
        XCTAssertTrue(app.staticTexts["2 Nachrichten löschen?"].waitForExistence(timeout: 5))
        let forMe = app.buttons["Für mich löschen"]
        XCTAssertTrue(forMe.exists)
        forMe.tap()
        XCTAssertTrue(gone(bubble(app, "Eins")), "„Eins“ ist noch da")
        XCTAssertTrue(gone(bubble(app, "Zwei")), "„Zwei“ ist noch da")
        XCTAssertTrue(bubble(app, "Drei").exists)
        XCTAssertTrue(app.textViews["chat.input"].waitForExistence(timeout: 5), "Nach dem Löschen wieder die Eingabe")
    }

    /// „Im Thread antworten“ öffnet den Thread als Chat: Antwort senden („1 Antwort“), bearbeiten, reagieren.
    func testThreadReplyEditAndReact() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")
        addContact(app, name: "Bea", keyByte: 0x41)
        send(app, ["Wurzel des Threads"])

        openMenu(on: bubble(app, "Wurzel des Threads"), until: app.buttons["Im Thread antworten"])
        app.buttons["Im Thread antworten"].tap()
        XCTAssertTrue(app.textViews["thread.input"].waitForExistence(timeout: 5))
        send(app, ["Erste Antwort"], input: "thread.input", button: "thread.send")
        let replies = app.staticTexts["thread.replies"]
        XCTAssertTrue(replies.waitForExistence(timeout: 5))
        XCTAssertEqual(replies.label, "1 Antwort")

        // Bearbeiten im Thread.
        openMenu(on: bubble(app, "Erste Antwort"), until: app.buttons["Bearbeiten"])
        app.buttons["Bearbeiten"].tap()
        let input = app.textViews["thread.input"]
        expectation(for: NSPredicate(format: "value == 'Erste Antwort'"), evaluatedWith: input)
        waitForExpectations(timeout: 5)
        // Ans Ende der Zeile tippen (mittig landete der Cursor mitten im Wort) und anhängen; erst senden, wenn es dasteht.
        input.coordinate(withNormalizedOffset: CGVector(dx: 0.97, dy: 0.5)).tap()
        input.typeText(" neu")
        expectation(for: NSPredicate(format: "value == 'Erste Antwort neu'"), evaluatedWith: input)
        waitForExpectations(timeout: 5)
        app.buttons["thread.send"].tap()
        XCTAssertTrue(bubble(app, "Erste Antwort neu").waitForExistence(timeout: 10), "Bearbeitung fehlt")
        XCTAssertTrue(gone(bubble(app, "Erste Antwort")))
        XCTAssertTrue(app.staticTexts["bearbeitet"].exists)

        // Reagieren im Thread.
        openMenu(on: bubble(app, "Erste Antwort neu"), until: app.buttons["👍"])
        app.buttons["👍"].tap()
        XCTAssertTrue(app.descendants(matching: .any)["message.reactions"].waitForExistence(timeout: 5), "Reaktion fehlt")
        screenshot("thread-antwort")
    }

    /// Zwei angepinnte Nachrichten: Die Leiste zeigt „1 von 2“ (die zuletzt angepinnte), Antippen springt und schaltet weiter.
    func testPinnedBarShowsAllPins() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")
        addContact(app, name: "Cara", keyByte: 0x61)
        send(app, ["Erster Pin", "Zweiter Pin"])

        for text in ["Erster Pin", "Zweiter Pin"] {
            openMenu(on: bubble(app, text), until: app.buttons["Anpinnen"])
            app.buttons["Anpinnen"].tap()
            let week = app.buttons["7 Tage"]
            XCTAssertTrue(week.waitForExistence(timeout: 5))
            week.tap()
            sleep(1)
        }
        let bar = app.descendants(matching: .any)["chat.pinned"]
        XCTAssertTrue(bar.waitForExistence(timeout: 5))
        expectation(for: NSPredicate(format: "label BEGINSWITH 'Angepinnte Nachricht 1 von 2' AND label CONTAINS 'Zweiter Pin'"), evaluatedWith: bar)
        waitForExpectations(timeout: 5)
        screenshot("pins-leiste")
        bar.tap()
        expectation(for: NSPredicate(format: "label BEGINSWITH 'Angepinnte Nachricht 2 von 2' AND label CONTAINS 'Erster Pin'"), evaluatedWith: bar)
        waitForExpectations(timeout: 5)
        bar.tap()
        expectation(for: NSPredicate(format: "label BEGINSWITH 'Angepinnte Nachricht 1 von 2'"), evaluatedWith: bar)
        waitForExpectations(timeout: 5)
        XCTAssertTrue(app.descendants(matching: .any)["chat.pinned.more"].exists)
    }
}
