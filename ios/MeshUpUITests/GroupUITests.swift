import XCTest

/// Gruppen in der Oberfläche (ohne Gegenstelle): Gruppe anlegen, im Chat schreiben, Gruppeninfo mit Mitgliedern, Einstellungen
/// und Gruppenlink, „Nur Admins dürfen senden“ als Hinweis im Verlauf. Bildschirmfotos mit TEST_RUNNER_MESHUP_SCREENSHOT_DIR.
@MainActor
final class GroupUITests: XCTestCase {
    private func launch() -> XCUIApplication {
        let app = XCUIApplication()
        // Eine Adresse, die sicher nicht antwortet – nie der öffentliche Node.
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
        // Leere Stelle antippen (löst den Mitteilungs-Dialog aus) – die Mitte träfe „Kontakt hinzufügen“ der leeren Liste.
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.8)).tap()
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for label in ["Erlauben", "Allow"] where springboard.buttons[label].waitForExistence(timeout: 1) {
            springboard.buttons[label].tap()
        }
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

    func testCreateGroupWriteAndManage() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")

        app.buttons["chats.newGroup"].tap()
        let name = app.textFields["group.name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("Wandergruppe")
        screenshot("gruppe-neu")
        app.buttons["group.create"].tap()

        // Der neue Gruppenchat öffnet sich mit dem Hinweis im Verlauf.
        let header = app.buttons["chat.groupInfo"]
        XCTAssertTrue(header.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Du hast die Gruppe „Wandergruppe“ erstellt"].waitForExistence(timeout: 5))
        let input = app.textFields["chat.input"]
        XCTAssertTrue(input.waitForExistence(timeout: 5))
        input.tap()
        input.typeText("Samstag um 9 am Parkplatz?")
        app.buttons["chat.send"].tap()
        XCTAssertTrue(app.staticTexts["Samstag um 9 am Parkplatz?"].waitForExistence(timeout: 10))
        screenshot("gruppe-chat")

        // Gruppeninfo: Einstellungen, Mitglieder, Gruppenlink.
        header.tap()
        XCTAssertTrue(app.navigationBars["Gruppeninfo"].waitForExistence(timeout: 5))
        let announce = app.switches["group.announce"]
        XCTAssertTrue(announce.waitForExistence(timeout: 5))
        screenshot("gruppe-info")
        announce.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5)).tap()
        expectation(for: NSPredicate(format: "value == '1'"), evaluatedWith: announce)
        waitForExpectations(timeout: 5)
        app.swipeUp()
        XCTAssertTrue(app.staticTexts["Admin"].waitForExistence(timeout: 5))
        let link = app.buttons["group.link"]
        XCTAssertTrue(link.waitForExistence(timeout: 5))
        screenshot("gruppe-mitglieder")
        link.tap()
        XCTAssertTrue(app.images["QR-Code des Gruppenlinks"].waitForExistence(timeout: 5))
        screenshot("gruppe-link")
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.navigationBars["Gruppeninfo"].waitForExistence(timeout: 5))
        app.buttons["Fertig"].tap()

        // Die Änderung steht als Hinweis im Verlauf; die Chatliste zeigt die Gruppe.
        XCTAssertTrue(app.staticTexts["Du hast eingestellt, dass nur Admins Nachrichten senden können"].waitForExistence(timeout: 5))
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.staticTexts["Wandergruppe"].waitForExistence(timeout: 5))
        screenshot("gruppe-liste")
    }
}
