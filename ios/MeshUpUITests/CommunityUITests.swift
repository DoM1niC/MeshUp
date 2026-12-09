import XCTest

/// Communitys in der Oberfläche (ohne Gegenstelle): Community anlegen, Gruppe darin erstellen, Einladungslink, Ankündigungen im
/// Chat öffnen, löschen und aus der Liste nehmen. Bildschirmfotos mit TEST_RUNNER_MESHUP_SCREENSHOT_DIR.
@MainActor
final class CommunityUITests: XCTestCase {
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

    func testCreateCommunityWithGroupAndDissolve() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")

        app.tabBars.buttons["Communitys"].tap()
        XCTAssertTrue(app.staticTexts["Bleib mit deinen Communitys in Verbindung"].waitForExistence(timeout: 5))
        app.buttons["communities.new"].tap()
        let name = app.textFields["community.name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("Wanderfreunde")
        screenshot("community-neu")
        app.buttons["community.create"].tap()

        // Die neue Community öffnet sich: Ankündigungen, Gruppen, Mitglieder (ich als Admin), Einladen.
        XCTAssertTrue(app.navigationBars["Wanderfreunde"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Ankündigungen"].waitForExistence(timeout: 5))
        let newGroup = app.buttons["community.newGroup"]
        XCTAssertTrue(newGroup.waitForExistence(timeout: 5))
        screenshot("community-seite")

        // Gruppe in der Community erstellen – erst, wenn das Blatt „Neue Community“ ganz zu ist (sonst zeigt iOS kein neues).
        let gone = expectation(for: NSPredicate(format: "exists == false"), evaluatedWith: name)
        wait(for: [gone], timeout: 5)
        let groupName = app.textFields["community.group.name"]
        for _ in 0..<3 where !groupName.exists {
            newGroup.tap()
            _ = groupName.waitForExistence(timeout: 3)
        }
        XCTAssertTrue(groupName.waitForExistence(timeout: 5))
        groupName.tap()
        groupName.typeText("Samstagstour")
        app.buttons["community.group.create"].tap()
        XCTAssertTrue(app.staticTexts["Samstagstour"].waitForExistence(timeout: 10))
        screenshot("community-gruppe")

        // Einladungslink mit QR-Code.
        app.swipeUp()
        let link = app.buttons["community.link"]
        XCTAssertTrue(link.waitForExistence(timeout: 5))
        link.tap()
        XCTAssertTrue(app.images["QR-Code des Einladungslinks"].waitForExistence(timeout: 5))
        screenshot("community-link")
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.navigationBars["Wanderfreunde"].waitForExistence(timeout: 5))

        // Ankündigungen öffnen den Chat der Ankündigungsgruppe im Reiter „Chats“.
        app.swipeDown()
        app.staticTexts["Ankündigungen"].tap()
        XCTAssertTrue(app.buttons["chat.groupInfo"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Gruppe „Samstagstour“ zur Community hinzugefügt"].waitForExistence(timeout: 5))
        screenshot("community-ankuendigungen")

        // Zurück in den Reiter: die Community steht in der Liste.
        app.tabBars.buttons["Communitys"].tap()
        XCTAssertTrue(app.navigationBars["Wanderfreunde"].waitForExistence(timeout: 5))
        app.navigationBars.buttons.element(boundBy: 0).tap()
        let row = app.staticTexts["Wanderfreunde"]
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["1 Gruppe"].waitForExistence(timeout: 5))
        screenshot("community-liste")

        // Löschen (auflösen) und aus der Liste nehmen.
        row.tap()
        XCTAssertTrue(app.navigationBars["Wanderfreunde"].waitForExistence(timeout: 5))
        app.swipeUp()
        app.swipeUp()
        let delete = app.buttons["Community löschen"]
        XCTAssertTrue(delete.waitForExistence(timeout: 5))
        delete.tap()
        let confirm = app.alerts.buttons["Löschen"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 5))
        confirm.tap()
        app.swipeDown()
        app.swipeDown()
        XCTAssertTrue(app.staticTexts["Community wurde aufgelöst"].waitForExistence(timeout: 10))
        screenshot("community-aufgeloest")
        app.buttons["Aus der Liste entfernen"].tap()
        XCTAssertTrue(app.staticTexts["Bleib mit deinen Communitys in Verbindung"].waitForExistence(timeout: 10))
    }
}
