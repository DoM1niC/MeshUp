import XCTest

/// Eigene Geräte koppeln in der Oberfläche (ohne Gegenstelle): Das neue Gerät zeigt bei der Einrichtung „Mit bestehendem Konto
/// verknüpfen“ seinen QR-Code; am Hauptgerät führt Verknüpfte Geräte → „Gerät hinzufügen“ zum Scannen. Bildschirmfotos mit
/// TEST_RUNNER_MESHUP_SCREENSHOT_DIR.
@MainActor
final class PairUITests: XCTestCase {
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

    /// Neues Gerät: „Mit bestehendem Konto verknüpfen“ → Erklärung → QR-Code mit Gerätename, wartet aufs Hauptgerät; Abbrechen
    /// führt zur Einrichtung zurück.
    func testNewDeviceShowsPairCode() {
        continueAfterFailure = false
        let app = launch()
        allowAlerts()
        let entry = app.buttons["onboarding.link"]
        XCTAssertTrue(entry.waitForExistence(timeout: 10))
        for _ in 0..<3 where !entry.isHittable { app.swipeUp() }
        entry.tap()
        XCTAssertTrue(app.navigationBars["Mit Konto verknüpfen"].waitForExistence(timeout: 5))
        screenshot("verknuepfen-start")
        app.buttons["link.start"].tap()
        allowSpringboard()
        let code = app.descendants(matching: .any)["link.code"]
        if !code.waitForExistence(timeout: 15) {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
            allowSpringboard()
        }
        XCTAssertTrue(code.waitForExistence(timeout: 15))
        XCTAssertTrue(app.staticTexts["Warte auf dein Hauptgerät …"].exists)
        screenshot("verknuepfen-code")
        app.buttons["link.close"].tap()
        XCTAssertTrue(app.textFields["onboarding.name"].waitForExistence(timeout: 5))
    }

    /// Hauptgerät: Verknüpfte Geräte → „Gerät hinzufügen“ → Erklärung mit „QR-Code scannen“.
    func testPrimaryOffersAddDevice() throws {
        continueAfterFailure = false
        let app = launch()
        allowAlerts()
        let field = app.textFields["onboarding.name"]
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.tap()
        field.typeText("Dominic")
        app.buttons["onboarding.start"].tap()
        XCTAssertTrue(app.navigationBars["Chats"].waitForExistence(timeout: 10))
        sleep(1)
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.8)).tap()
        allowSpringboard()
        // Wie MeshUpUITests.testAccountAndDataScreens: Das Zahnrad in der Glas-Leiste braucht manchmal mehrere Versuche.
        let gear = app.buttons["chats.settings"]
        XCTAssertTrue(gear.waitForExistence(timeout: 5))
        let settings = app.navigationBars["Einstellungen"]
        let frame = gear.frame
        let attempts: [() -> Void] = [
            { gear.tap() },
            { gear.press(forDuration: 0.2) },
            { app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: frame.midX, dy: frame.midY)).tap() },
        ]
        for attempt in attempts where !settings.exists {
            attempt()
            if settings.waitForExistence(timeout: 4) { break }
        }
        guard settings.exists else {
            throw XCTSkip("Einstellungen lassen sich in diesem Simulator nicht über das Zahnrad öffnen")
        }
        let devices = app.buttons["settings.devices"]
        for _ in 0..<6 where !devices.isHittable { app.swipeUp() }
        devices.tap()
        XCTAssertTrue(app.navigationBars["Verknüpfte Geräte"].waitForExistence(timeout: 5))
        let add = app.buttons["devices.add"]
        XCTAssertTrue(add.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["devices.leave"].exists, "Abmelden gibt es nur an einem Zweitgerät")
        screenshot("geraete-hauptgeraet")
        add.tap()
        XCTAssertTrue(app.navigationBars["Gerät hinzufügen"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["pair.scan"].waitForExistence(timeout: 5))
        screenshot("geraet-hinzufuegen")
        app.navigationBars["Gerät hinzufügen"].buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.navigationBars["Verknüpfte Geräte"].waitForExistence(timeout: 5))
    }
}
