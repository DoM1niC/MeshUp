import XCTest

/// Reiter „In der Nähe“ in der Oberfläche (ohne Gegenstelle): Stand der Wege, leere Liste, Mesh-Weiterleitung erklärt, feste
/// Adresse merken und entfernen. Bildschirmfotos mit TEST_RUNNER_MESHUP_SCREENSHOT_DIR.
@MainActor
final class NearbyUITests: XCTestCase {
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

    func testNearbyTabWithRelayInfoAndFixedAddress() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")

        app.tabBars.buttons["In der Nähe"].tap()
        XCTAssertTrue(app.staticTexts["Ohne Server, ohne Internet"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Verbunden (0)"].exists)
        XCTAssertTrue(app.staticTexts["Mesh-Node"].exists)
        screenshot("nearby-tab")

        app.staticTexts["Mesh-Weiterleitung"].tap()
        XCTAssertTrue(app.staticTexts["Gerade ist nichts unterwegs – alles ist angekommen."].waitForExistence(timeout: 5))
        screenshot("nearby-relay-info")
        app.buttons["Fertig"].tap()

        app.buttons["Mit Adresse verbinden"].tap()
        let field = app.textFields["Host oder IP[:Port]"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText("127.0.0.1:9")
        app.buttons["Verbinden"].tap()
        let toast = app.staticTexts["Keine Verbindung zu 127.0.0.1:9"].waitForExistence(timeout: 15)
        screenshot("nearby-fixed-address")
        XCTAssertTrue(toast)
        XCTAssertTrue(app.staticTexts["Feste Adressen"].waitForExistence(timeout: 10))
        app.buttons["Entfernen"].tap()
        XCTAssertTrue(app.staticTexts["Feste Adressen"].waitForNonExistence(timeout: 5))

        app.buttons["Kontakt hinzufügen"].tap()
        sleep(2)
        screenshot("nearby-add-contact")
    }
}
