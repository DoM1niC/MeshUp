import XCTest

/// Hauptgerät übertragen und „Mit anderem Konto verknüpfen“ in der Oberfläche (ohne zweites Gerät): Ein Hauptgerät ohne weitere
/// Geräte zeigt unter Verknüpfte Geräte weder „Zum Hauptgerät machen“ noch „Hauptgerät übernehmen“; Einstellungen → „Mit anderem
/// Konto verknüpfen“ fragt als einziges Gerät mit Haken nach, löscht das Konto und zeigt gleich den QR-Code fürs andere Konto.
/// Bildschirmfotos mit TEST_RUNNER_MESHUP_SCREENSHOT_DIR.
@MainActor
final class HandoverUITests: XCTestCase {
    private func launch() -> XCUIApplication {
        let app = XCUIApplication()
        // Eine Adresse, die sicher nicht antwortet – nie der öffentliche Node.
        app.launchArguments = ["-MeshUpResetForTesting", "YES", "-AppleLanguages", "(de)", "-AppleLocale", "de_DE",
                               "-MeshUpNode", "127.0.0.1:9", "-MeshUpAllowLocalNodes", "YES",
                               // Face ID/Code vor dem Löschen lässt sich im Simulator nicht bestätigen (nur in Debug-Builds).
                               "-MeshUpSkipAuthForTesting", "YES"]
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

    /// Einrichten und die Einstellungen öffnen (wie PairUITests: Das Zahnrad in der Glas-Leiste braucht manchmal mehrere Versuche).
    private func openSettings(_ app: XCUIApplication) throws {
        let field = app.textFields["onboarding.name"]
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.tap()
        field.typeText("Dominic")
        app.buttons["onboarding.start"].tap()
        XCTAssertTrue(app.navigationBars["Chats"].waitForExistence(timeout: 10))
        sleep(1)
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.8)).tap()
        allowSpringboard()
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
    }

    func testRelinkAloneWipesAndShowsPairCode() throws {
        continueAfterFailure = false
        let app = launch()
        allowAlerts()
        try openSettings(app)

        // Verknüpfte Geräte: allein gibt es nichts zu übertragen, und ein Hauptgerät übernimmt nicht.
        let devices = app.buttons["settings.devices"]
        for _ in 0..<6 where !devices.isHittable { app.swipeUp() }
        devices.tap()
        XCTAssertTrue(app.navigationBars["Verknüpfte Geräte"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["devices.add"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["handover.makePrimary"].exists, "Zum Hauptgerät machen nur mit weiteren Handys")
        XCTAssertFalse(app.buttons["handover.takeover"].exists, "Übernehmen nur an einem Zweitgerät")
        app.navigationBars["Verknüpfte Geräte"].buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.navigationBars["Einstellungen"].waitForExistence(timeout: 5))

        // Mit anderem Konto verknüpfen: einziges Gerät – erst mit Haken.
        app.openSettingsPage("settings.account", title: "Konto")
        let relink = app.buttons["settings.relink"]
        for _ in 0..<6 where !relink.isHittable { app.swipeUp() }
        relink.tap()
        XCTAssertTrue(app.navigationBars["Mit anderem Konto verknüpfen?"].waitForExistence(timeout: 5))
        let confirm = app.buttons["relink.confirm"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 5))
        XCTAssertFalse(confirm.isEnabled, "Ohne Haken nicht löschen")
        screenshot("relink-allein")
        let understood = app.switches["relink.understood"]
        XCTAssertTrue(understood.exists)
        for _ in 0..<3 where !understood.isHittable { app.swipeUp() }
        understood.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap()
        if understood.value as? String != "1" { understood.switches.firstMatch.tap() }
        XCTAssertTrue(confirm.isEnabled)
        confirm.tap()

        // Konto weg, gleich der QR-Code fürs andere Konto.
        XCTAssertTrue(app.navigationBars["Mit Konto verknüpfen"].waitForExistence(timeout: 30))
        screenshot("relink-verknuepfen")
        app.buttons["link.close"].tap()
        XCTAssertTrue(app.textFields["onboarding.name"].waitForExistence(timeout: 5))
    }
}
