import XCTest

/// Konto umziehen in der Oberfläche (ohne Gegenstelle): neues Handy zeigt bei der Einrichtung seinen Code; am alten Handy öffnet
/// ein Umzugslink die Seite und fragt erst nach, dann die Suche per Zahl. Bildschirmfotos mit TEST_RUNNER_MESHUP_SCREENSHOT_DIR.
@MainActor
final class MoveUITests: XCTestCase {
    private func launch() -> XCUIApplication {
        let app = XCUIApplication()
        // Eine Adresse, die sicher nicht antwortet – nie der öffentliche Node.
        app.launchArguments = ["-MeshUpResetForTesting", "YES", "-AppleLanguages", "(de)", "-AppleLocale", "de_DE",
                               "-MeshUpNode", "127.0.0.1:9", "-MeshUpAllowLocalNodes", "YES"]
        app.launch()
        return app
    }

    /// Erlaubnis-Abfragen (Mitteilungen, Bluetooth, lokales Netz) bestätigen, sobald sie stören.
    private func allowAlerts() {
        addUIInterruptionMonitor(withDescription: "Erlaubnis") { alert in
            for label in ["Erlauben", "Allow", "OK"] where alert.buttons[label].exists {
                alert.buttons[label].tap()
                return true
            }
            return false
        }
    }

    private func allowSpringboard() {
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for label in ["Erlauben", "Allow", "OK"] where springboard.buttons[label].waitForExistence(timeout: 1) {
            springboard.buttons[label].tap()
        }
    }

    private func onboard(_ app: XCUIApplication, name: String) {
        allowAlerts()
        let field = app.textFields["onboarding.name"]
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.tap()
        field.typeText(name)
        app.buttons["onboarding.start"].tap()
        XCTAssertTrue(app.navigationBars["Chats"].waitForExistence(timeout: 10))
        sleep(1)
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.8)).tap()
        allowSpringboard()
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

    /// Neues Handy: „Vom alten Handy übertragen“ → Erklärung → Code mit Gerätename; Abbrechen führt zur Einrichtung zurück.
    func testNewPhoneShowsMoveCode() {
        continueAfterFailure = false
        let app = launch()
        allowAlerts()
        XCTAssertTrue(app.buttons["onboarding.move"].waitForExistence(timeout: 10))
        // Das Namensfeld hat den Fokus; die Vorschlagsleiste der Tastatur deckt den untersten Knopf zu. Erst die einmalige
        // Erklärung zum Wischen-Tippen wegtippen, dann die Tastatur mit der Eingabetaste schließen (leerer Name startet nichts).
        for label in ["Continue", "Weiter"] where app.buttons[label].waitForExistence(timeout: 2) { app.buttons[label].tap() }
        app.textFields["onboarding.name"].typeText("\n")
        sleep(1)
        XCTAssertTrue(app.buttons["onboarding.move"].isHittable)
        app.buttons["onboarding.move"].tap()
        XCTAssertTrue(app.navigationBars["Vom alten Handy übertragen"].waitForExistence(timeout: 5))
        screenshot("umzug-neu-start")
        app.buttons["move.in.start"].tap()
        allowSpringboard()
        let code = app.descendants(matching: .any)["move.in.code"]
        if !code.waitForExistence(timeout: 15) {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
            allowSpringboard()
        }
        XCTAssertTrue(code.waitForExistence(timeout: 15))
        XCTAssertTrue(app.staticTexts["Scanne diesen Code mit dem alten Handy"].exists)
        XCTAssertTrue(app.staticTexts["Warte auf das alte Handy …"].exists)
        screenshot("umzug-neu-code")
        app.buttons["move.in.close"].tap()
        XCTAssertTrue(app.textFields["onboarding.name"].waitForExistence(timeout: 5))
    }

    /// Altes Handy: Ein Umzugslink öffnet die Seite und fragt erst nach; abgelehnt bleibt es bei der Erklärung. Dann die Suche
    /// per Zahl (findet ohne neues Handy nichts) und zurück.
    func testOldPhoneLinkAsksFirstAndSearches() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")
        let link = "meshup://move?v=1&d=fTSkgV-muYJTXmCvO9m0lVaBYIDxZB_4HSt8iugmikQ&s=MzMzMzMzMzMzMzMzMzMzMw&n=Testhandy&k=1"
        // Über das System öffnen (XCUIApplication.open startet die App neu) und die Rückfrage bestätigen.
        XCUIDevice.shared.system.open(URL(string: link)!)
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for label in ["Öffnen", "Open"] where springboard.buttons[label].waitForExistence(timeout: 3) { springboard.buttons[label].tap() }
        let alert = app.alerts["Umzugscode geöffnet"]
        XCTAssertTrue(alert.waitForExistence(timeout: 10))
        screenshot("umzug-alt-link")
        alert.buttons["Abbrechen"].tap()
        XCTAssertTrue(app.buttons["move.out.scan"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Konto auf ein neues Handy umziehen"].exists)
        screenshot("umzug-alt-start")
        app.buttons["move.out.number"].tap()
        XCTAssertTrue(app.staticTexts["Suche neue Handys in der Nähe …"].waitForExistence(timeout: 5))
        screenshot("umzug-alt-suche")
        app.buttons["move.out.cancel"].tap()
        XCTAssertTrue(app.buttons["move.out.scan"].waitForExistence(timeout: 5))
        app.buttons["move.out.back"].tap()
        XCTAssertTrue(app.navigationBars["Chats"].waitForExistence(timeout: 5))
    }
}
