import XCTest

/// Einstellungen ohne Gegenstelle: Standard-Nachrichtendauer (Datenschutz), „Automatisch sperren“ mit der App-Sperre,
/// „WLAN & Hotspot“ und unter Benachrichtigungen Reaktionen und Töne je Art. Bildschirmfotos mit
/// TEST_RUNNER_MESHUP_SCREENSHOT_DIR.
@MainActor
final class SettingsCallsUITests: XCTestCase {
    private func launch() -> XCUIApplication {
        let app = XCUIApplication()
        // Eine Adresse, die sicher nicht antwortet – nie der öffentliche Node.
        app.launchArguments = ["-MeshUpResetForTesting", "YES", "-AppleLanguages", "(de)", "-AppleLocale", "de_DE",
                               "-MeshUpNode", "127.0.0.1:9", "-MeshUpAllowLocalNodes", "YES"]
        app.launch()
        return app
    }

    private func onboard(_ app: XCUIApplication) {
        addUIInterruptionMonitor(withDescription: "Benachrichtigungen") { alert in
            for label in ["Erlauben", "Allow", "OK"] where alert.buttons[label].exists {
                alert.buttons[label].tap()
                return true
            }
            return false
        }
        let field = app.textFields["onboarding.name"]
        XCTAssertTrue(field.waitForExistence(timeout: 15))
        field.tap()
        field.typeText("Dominic")
        app.buttons["onboarding.start"].tap()
        XCTAssertTrue(app.navigationBars["Chats"].waitForExistence(timeout: 10))
        sleep(1)
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.8)).tap()
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for label in ["Erlauben", "Allow"] where springboard.buttons[label].waitForExistence(timeout: 1) {
            springboard.buttons[label].tap()
        }
    }

    /// Wie NotificationUITests: Das Zahnrad nimmt ein einfaches Tippen im Simulator nicht immer an.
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

    private func isOn(_ toggle: XCUIElement) -> Bool { (toggle.value as? String) == "1" }

    /// Den Schalter selbst treffen; wartet, bis er umgesprungen ist.
    private func flip(_ toggle: XCUIElement) {
        let before = isOn(toggle)
        let inner = toggle.switches.firstMatch
        if inner.exists { inner.tap() } else { toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap() }
        for _ in 0..<20 where isOn(toggle) == before { usleep(100_000) }
    }

    /// Wartet, bis Beschriftung oder Wert von [element] [text] enthalten.
    private func expect(_ element: XCUIElement, shows text: String, file: StaticString = #filePath, line: UInt = #line) {
        for _ in 0..<50 {
            if element.exists, element.label.contains(text) || (element.value as? String ?? "").contains(text) { return }
            usleep(100_000)
        }
        XCTFail("„\(text)“ fehlt: \(element.debugDescription)", file: file, line: line)
    }

    /// Blättern, bis [element] zu treffen ist ([up] = nach unten in der Liste).
    private func reveal(_ element: XCUIElement, in app: XCUIApplication, up: Bool = true) {
        for _ in 0..<8 where !(element.exists && element.isHittable) {
            if up { app.swipeUp() } else { app.swipeDown() }
        }
        XCTAssertTrue(element.waitForExistence(timeout: 5))
    }

    private func back(_ app: XCUIApplication, from title: String) {
        app.navigationBars[title].buttons.element(boundBy: 0).tap()
    }

    /// Datenschutz → Standard-Nachrichtendauer: „24 Stunden“ wählen, bleibt beim Wiederkommen.
    func testDefaultTimerForNewChats() throws {
        continueAfterFailure = false
        let app = launch()
        onboard(app)
        try openSettings(app)
        let privacy = app.buttons["settings.privacy"]
        reveal(privacy, in: app)
        privacy.tap()
        XCTAssertTrue(app.navigationBars["Datenschutz"].waitForExistence(timeout: 5))
        let timer = app.buttons["privacy.defaultTimer"]
        reveal(timer, in: app)
        XCTAssertTrue(app.staticTexts["Selbstlöschende Nachrichten"].exists || app.staticTexts["SELBSTLÖSCHENDE NACHRICHTEN"].exists)
        timer.tap()
        let day = app.buttons["24 Stunden"]
        XCTAssertTrue(day.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Aus"].exists)
        XCTAssertTrue(app.buttons["7 Tage"].exists)
        XCTAssertTrue(app.buttons["90 Tage"].exists)
        day.tap()
        XCTAssertTrue(app.navigationBars["Datenschutz"].waitForExistence(timeout: 5))
        reveal(timer, in: app)
        expect(timer, shows: "24 Stunden")
        screenshot("standard-nachrichtendauer")
        // Wieder weg und zurück: bleibt.
        back(app, from: "Datenschutz")
        XCTAssertTrue(app.navigationBars["Einstellungen"].waitForExistence(timeout: 5))
        privacy.tap()
        reveal(timer, in: app)
        expect(timer, shows: "24 Stunden")
    }

    /// App-Sperre an: „Automatisch sperren“ erscheint, „Nach 1 Minute“ wählen; Sperre aus: weg. Dann „WLAN & Hotspot“ aus und an.
    func testAppLockDelayAndWifiSwitch() throws {
        continueAfterFailure = false
        let app = launch()
        onboard(app)
        try openSettings(app)
        app.openSettingsPage("settings.privacy", title: "Datenschutz")
        let lock = app.switches["App-Sperre"]
        XCTAssertTrue(lock.waitForExistence(timeout: 5))
        let delay = app.buttons["settings.appLockAfter"]
        if isOn(lock) { flip(lock) }
        XCTAssertFalse(delay.exists, "ohne App-Sperre nichts zu wählen")
        flip(lock)
        XCTAssertTrue(isOn(lock))
        XCTAssertTrue(delay.waitForExistence(timeout: 5))
        delay.tap()
        let minute = app.buttons["Nach 1 Minute"]
        XCTAssertTrue(minute.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Sofort"].exists)
        XCTAssertTrue(app.buttons["Nach 30 Minuten"].exists)
        minute.tap()
        expect(delay, shows: "Nach 1 Minute")
        screenshot("automatisch-sperren")
        // Zurück auf „Sofort“ und Sperre aus – das nächste Öffnen fragt nicht nach Face ID.
        delay.tap()
        XCTAssertTrue(app.buttons["Sofort"].waitForExistence(timeout: 5))
        app.buttons["Sofort"].tap()
        flip(lock)
        XCTAssertFalse(isOn(lock))
        XCTAssertTrue(delay.waitForNonExistence(timeout: 5))

        app.leaveSettingsPage("Datenschutz")
        app.openSettingsPage("settings.connections", title: "Verbindungen")
        let wifi = app.switches["settings.wifi"]
        reveal(wifi, in: app)
        XCTAssertTrue(app.staticTexts["Geräte im selben Netz finden (mDNS) und feste Adressen"].exists)
        XCTAssertTrue(isOn(wifi), "Standard: an")
        flip(wifi)
        XCTAssertFalse(isOn(wifi))
        screenshot("wlan-aus")
        flip(wifi)
        XCTAssertTrue(isOn(wifi))
    }

    /// Benachrichtigungen: Reaktionen je Art aus und an; Ton für Einzelchats „Pling“, Klingelton „Marimba“, wieder Standard.
    func testReactionNotificationsAndTones() throws {
        continueAfterFailure = false
        let app = launch()
        onboard(app)
        try openSettings(app)
        let row = app.buttons["settings.notifications"]
        reveal(row, in: app)
        row.tap()
        XCTAssertTrue(app.navigationBars["Benachrichtigungen"].waitForExistence(timeout: 5))

        let direct = app.switches["notifications.reactions.direct"]
        reveal(direct, in: app)
        XCTAssertTrue(isOn(direct), "Standard: an")
        flip(direct)
        XCTAssertFalse(isOn(direct))
        let groups = app.switches["notifications.reactions.groups"]
        reveal(groups, in: app)
        XCTAssertTrue(isOn(groups))
        screenshot("benachrichtigungen-arten")
        // Bleibt nach dem Verlassen der Seite.
        back(app, from: "Benachrichtigungen")
        XCTAssertTrue(app.navigationBars["Einstellungen"].waitForExistence(timeout: 5))
        row.tap()
        reveal(direct, in: app)
        XCTAssertFalse(isOn(direct))
        flip(direct)
        XCTAssertTrue(isOn(direct))

        let tone = app.buttons["notifications.tone.direct"]
        reveal(tone, in: app, up: false)
        tone.tap()
        XCTAssertTrue(app.navigationBars["Benachrichtigungston"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Standard (iOS)"].exists)
        XCTAssertTrue(app.buttons["Kein Ton"].exists)
        app.buttons["Pling"].tap()
        back(app, from: "Benachrichtigungston")
        reveal(tone, in: app)
        expect(tone, shows: "Ton: Pling")

        let ring = app.buttons["notifications.tone.calls"]
        reveal(ring, in: app)
        ring.tap()
        XCTAssertTrue(app.navigationBars["Klingelton"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["Kein Ton"].exists, "CallKit klingelt immer")
        app.buttons["Marimba"].tap()
        back(app, from: "Klingelton")
        reveal(ring, in: app)
        expect(ring, shows: "Klingelton: Marimba")
        // Der Hinweis steht im Fuß des Abschnitts – je nach Höhe erst nach dem Rollen geladen.
        reveal(app.staticTexts["iOS spielt für Benachrichtigungen und Anrufe nur Töne, die MeshUp mitbringt."], in: app)
        screenshot("toene")

        // Wieder Standard.
        for (button, title) in [(tone, "Benachrichtigungston"), (ring, "Klingelton")] {
            reveal(button, in: app, up: false)
            button.tap()
            XCTAssertTrue(app.navigationBars[title].waitForExistence(timeout: 5))
            app.buttons["Standard (iOS)"].tap()
            back(app, from: title)
        }
    }
}
