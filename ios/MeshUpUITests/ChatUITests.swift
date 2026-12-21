import XCTest

/// Bereich Chats in der Oberfläche (ohne Gegenstelle, in einer eigenen Gruppe): Formatierung, Markieren, Suche im Chat,
/// Markierte Nachrichten, Thread, Hintergrund, Darstellung, Filter-Chips und eigene Liste. Bildschirmfotos mit
/// TEST_RUNNER_MESHUP_SCREENSHOT_DIR.
@MainActor
final class ChatUITests: XCTestCase {
    private func launch() -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-MeshUpResetForTesting", "YES", "-AppleLanguages", "(de)", "-AppleLocale", "de_DE",
                               "-MeshUpNode", "127.0.0.1:9", "-MeshUpAllowLocalNodes", "YES"]
        app.launch()
        return app
    }

    private func onboard(_ app: XCUIApplication, name: String) {
        addUIInterruptionMonitor(withDescription: "Benachrichtigungen") { alert in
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
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.8)).tap()
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for label in ["Erlauben", "Allow"] where springboard.buttons[label].waitForExistence(timeout: 4) {
            springboard.buttons[label].tap()
        }
    }

    private func openMenu(on element: XCUIElement, until item: XCUIElement) {
        for _ in 0..<3 {
            element.press(forDuration: 1.2)
            if item.waitForExistence(timeout: 3) { return }
        }
        XCTFail("Kontextmenü ging nicht auf")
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

    func testFormattingStarSearchThreadAndLists() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")

        app.buttons["chats.newGroup"].tap()
        let name = app.textFields["group.name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("Notizen")
        app.buttons["group.create"].tap()
        let input = app.textViews["chat.input"]
        XCTAssertTrue(input.waitForExistence(timeout: 10))

        // Formatierung: Markierungen verschwinden in der Blase.
        input.tap()
        input.typeText("Das ist *fett* und _kursiv_")
        app.buttons["chat.send"].tap()
        let bubble = app.staticTexts["Das ist fett und kursiv"]
        XCTAssertTrue(bubble.waitForExistence(timeout: 10), "Formatierter Text fehlt")
        // Emoticons werden zu Emojis.
        input.tap()
        // Zeichen einzeln tippen: Was in einem Rutsch ankommt, gilt als eingefügt und bleibt (wie in der App).
        for c in "Super :) " { input.typeText(String(c)) }
        XCTAssertEqual(input.value as? String, "Super 🙂 ")
        app.buttons["chat.send"].tap()
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Super 🙂")).firstMatch.waitForExistence(timeout: 10))
        screenshot("chat-formatierung")

        // Markieren: Stern an der Blase, „Markierte Nachrichten“ zeigt sie.
        openMenu(on: bubble, until: app.buttons["Markieren"])
        app.buttons["Markieren"].tap()
        XCTAssertTrue(app.images["Markiert"].waitForExistence(timeout: 5), "Stern fehlt")
        app.buttons["Mehr"].tap()
        app.buttons["Markierte Nachrichten"].tap()
        XCTAssertTrue(app.navigationBars["Markierte Nachrichten"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Das ist fett und kursiv"].waitForExistence(timeout: 5))
        screenshot("chat-markiert")
        app.buttons["Fertig"].tap()

        // Suche im Chat.
        app.buttons["Mehr"].tap()
        app.buttons["Suchen"].tap()
        let search = app.textFields["chat.search"]
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.typeText("kursiv")
        XCTAssertTrue(app.staticTexts["1 von 1"].waitForExistence(timeout: 5), "Treffer fehlt")
        screenshot("chat-suche")
        app.buttons["Fertig"].tap()

        // Thread: Antwort erscheint nur im Thread, unter der Wurzel „1 Antwort“.
        openMenu(on: bubble, until: app.buttons["Im Thread antworten"])
        app.buttons["Im Thread antworten"].tap()
        let threadInput = app.textViews["thread.input"]
        XCTAssertTrue(threadInput.waitForExistence(timeout: 5))
        threadInput.tap()
        threadInput.typeText("Antwort im Thread")
        app.buttons["thread.send"].tap()
        XCTAssertTrue(app.staticTexts["Antwort im Thread"].waitForExistence(timeout: 5))
        screenshot("chat-thread")
        app.navigationBars.buttons["Fertig"].tap()
        XCTAssertTrue(app.buttons["thread.summary"].waitForExistence(timeout: 5), "Thread-Zusammenfassung fehlt")
        screenshot("chat-thread-zusammenfassung")

        // Hintergrund des Chats.
        app.buttons["Mehr"].tap()
        app.buttons["Hintergrund"].tap()
        XCTAssertTrue(app.navigationBars["Hintergrund"].waitForExistence(timeout: 5))
        app.buttons["Sichern"].tap()

        // Chatliste: Filter „Gruppen“, neue Liste.
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.buttons["Gruppen"].waitForExistence(timeout: 5))
        app.buttons["chats.newList"].tap()
        let listName = app.textFields["chatlist.name"]
        XCTAssertTrue(listName.waitForExistence(timeout: 5))
        listName.tap()
        listName.typeText("Wichtig\n")   // Tastatur weg, sonst liegt sie über der Chat-Zeile
        let member = app.buttons["chatlist.chat"].firstMatch
        member.tap()
        let picked = expectation(for: NSPredicate(format: "isSelected == true"), evaluatedWith: member)
        XCTAssertEqual(XCTWaiter.wait(for: [picked], timeout: 5), .completed, "Chat nicht ausgewählt")
        app.buttons["Erstellen"].tap()
        let chip = app.buttons["Wichtig"]
        XCTAssertTrue(chip.waitForExistence(timeout: 5), "Listen-Chip fehlt")
        XCTAssertTrue(chip.isSelected && chip.isHittable, "Listen-Chip nicht gewählt bzw. nicht sichtbar")
        // Die Liste zeigt den aufgenommenen Chat (Zeile als Ganzes, Name im Label).
        let row = app.descendants(matching: .any).matching(NSPredicate(format: "identifier == 'chats.row' AND label CONTAINS 'Notizen'")).firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 5), "Chat in der Liste fehlt")
        screenshot("chatliste-filter")

        // Darstellung: dunkles Design.
        app.buttons["chats.settings"].tap()
        app.buttons["settings.appearance"].tap()
        XCTAssertTrue(app.navigationBars["Darstellung"].waitForExistence(timeout: 5))
        app.buttons["Dunkel"].tap()
        screenshot("darstellung-dunkel")
    }

    /// Sticker-Fach im Anhang-Menü, geplante Nachricht öffnen und sofort senden, Anpinnen mit Dauer.
    func testStickersScheduledAndPin() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")
        app.buttons["chats.newGroup"].tap()
        let name = app.textFields["group.name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("Planung")
        app.buttons["group.create"].tap()
        let input = app.textViews["chat.input"]
        XCTAssertTrue(input.waitForExistence(timeout: 10))

        // Sticker-Fach aus dem Anhang-Menü.
        app.buttons["chat.attach"].tap()
        app.buttons["Sticker"].tap()
        XCTAssertTrue(app.staticTexts["Noch keine Sticker"].waitForExistence(timeout: 5), "Sticker-Fach fehlt")
        screenshot("sticker-fach")
        app.buttons["Fertig"].tap()

        // Senden planen; die geplante Nachricht öffnen und sofort senden.
        input.tap()
        input.typeText("Später")
        app.buttons["chat.send"].press(forDuration: 1.2)
        XCTAssertTrue(app.buttons["Senden planen"].waitForExistence(timeout: 5))
        app.buttons["Senden planen"].tap()
        XCTAssertTrue(app.buttons["Planen"].waitForExistence(timeout: 5))
        app.buttons["Planen"].tap()
        let planned = app.staticTexts["Später"]
        XCTAssertTrue(planned.waitForExistence(timeout: 5), "Geplante Nachricht fehlt")
        XCTAssertTrue(app.buttons["Geplante Nachricht verwerfen"].exists)
        planned.tap()
        XCTAssertTrue(app.navigationBars["Geplante Nachricht"].waitForExistence(timeout: 5))
        screenshot("geplant-bearbeiten")
        app.buttons["Jetzt senden"].tap()
        let gone = NSPredicate(format: "exists == false")
        expectation(for: gone, evaluatedWith: app.buttons["Geplante Nachricht verwerfen"])
        waitForExpectations(timeout: 10)
        let bubble = app.staticTexts["Später"]
        XCTAssertTrue(bubble.waitForExistence(timeout: 10), "Gesendete Nachricht fehlt")

        // Anpinnen für 24 Stunden.
        openMenu(on: bubble, until: app.buttons["Anpinnen"])
        app.buttons["Anpinnen"].tap()
        XCTAssertTrue(app.buttons["24 Stunden"].waitForExistence(timeout: 5))
        app.buttons["24 Stunden"].tap()
        // Leiste der angepinnten Nachrichten (Chats/PinnedBar.swift): ein Element mit „Angepinnte Nachricht: Absender: Vorschau“.
        let pinned = app.descendants(matching: .any)["chat.pinned"]
        XCTAssertTrue(pinned.waitForExistence(timeout: 10), "Angepinnt fehlt")
        XCTAssertTrue(pinned.label.hasPrefix("Angepinnte Nachricht"), pinned.label)
        screenshot("angepinnt")
    }
}
