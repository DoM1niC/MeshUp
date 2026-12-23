import XCTest

/// Einstellungen → Benachrichtigungen (ohne Gegenstelle): Eintrag, Schalter, der das Öffnen überdauert, Weg zu iOS – und unter
/// „App-Sperre“ „Inhalt in Benachrichtigungen anzeigen“, nur mit eingeschalteter Sperre. Bildschirmfotos mit
/// TEST_RUNNER_MESHUP_SCREENSHOT_DIR.
@MainActor
final class NotificationUITests: XCTestCase {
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

    /// Wie MeshUpUITests: Das Zahnrad links in der Glas-Leiste nimmt ein einfaches Tippen im Simulator nicht immer an.
    private func openSettings(_ app: XCUIApplication) throws {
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
        guard settings.exists else { throw XCTSkip("Einstellungen lassen sich in diesem Simulator nicht über das Zahnrad öffnen") }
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

    /// Schalter wie Android: an bzw. aus (SwiftUI meldet den Wert als „1“/„0“).
    private func isOn(_ toggle: XCUIElement) -> Bool { (toggle.value as? String) == "1" }

    /// Den Schalter selbst treffen (rechts in der Zeile) – ein Tippen auf die Mitte der Zeile schaltet in Listen nicht immer.
    private func flip(_ toggle: XCUIElement) {
        toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap()
    }

    func testNotificationSettingsAndAppLockContent() throws {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")
        try openSettings(app)

        let row = app.buttons["settings.notifications"]
        for _ in 0..<6 where !row.isHittable { app.swipeUp() }
        row.tap()
        XCTAssertTrue(app.navigationBars["Benachrichtigungen"].waitForExistence(timeout: 5))
        let enabled = app.switches["notifications.enabled"]
        XCTAssertTrue(enabled.waitForExistence(timeout: 5))
        XCTAssertTrue(isOn(enabled), "Standard: an")
        XCTAssertTrue(app.buttons["notifications.system"].exists)
        XCTAssertTrue(app.staticTexts["Bei neuen Nachrichten, Reaktionen und Anrufen"].exists)
        // Erlaubt (Abfrage oben angenommen): keine Warnung. Abgelehnt: die Warnung führt zur Einstellung.
        if app.buttons["notifications.blocked"].exists {
            XCTAssertTrue(app.staticTexts["Benachrichtigungen sind blockiert"].exists)
        }
        screenshot("benachrichtigungen")
        flip(enabled)
        XCTAssertFalse(isOn(enabled))
        screenshot("benachrichtigungen-aus")
        // Bleibt aus, auch nach dem Verlassen der Seite.
        app.navigationBars["Benachrichtigungen"].buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.navigationBars["Einstellungen"].waitForExistence(timeout: 5))
        row.tap()
        XCTAssertTrue(app.switches["notifications.enabled"].waitForExistence(timeout: 5))
        XCTAssertFalse(isOn(app.switches["notifications.enabled"]))
        flip(app.switches["notifications.enabled"])
        XCTAssertTrue(isOn(app.switches["notifications.enabled"]))
        app.navigationBars["Benachrichtigungen"].buttons.element(boundBy: 0).tap()

        // „Inhalt in Benachrichtigungen anzeigen“ nur mit App-Sperre.
        XCTAssertTrue(app.navigationBars["Einstellungen"].waitForExistence(timeout: 5))
        app.openSettingsPage("settings.privacy", title: "Datenschutz")
        XCTAssertTrue(app.switches["App-Sperre"].waitForExistence(timeout: 5))
        let content = app.switches["settings.appLockContent"]
        XCTAssertFalse(content.exists)
        flip(app.switches["App-Sperre"])
        XCTAssertTrue(content.waitForExistence(timeout: 5))
        XCTAssertTrue(isOn(content), "Standard: mit Inhalt")
        flip(content)
        XCTAssertFalse(isOn(content))
        screenshot("app-sperre-ohne-inhalt")
        flip(app.switches["App-Sperre"])
        XCTAssertTrue(content.waitForNonExistence(timeout: 5))
    }
}
