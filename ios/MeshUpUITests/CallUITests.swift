import XCTest

/// Anrufe, Funkgerät und Notruf in der Oberfläche (Simulator, ohne Gegenstelle): Die App startet mit CallKit und PushKit, der
/// Reiter „Anrufe“ ist da und leer; Funkgerät und Notruf lassen sich einschalten.
@MainActor
final class CallUITests: XCTestCase {
    func testCallsTabStartsEmpty() {
        continueAfterFailure = false
        let app = launchAndOnboard()

        app.tabBars.buttons["Anrufe"].tap()
        XCTAssertTrue(app.navigationBars["Anrufe"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Noch keine Anrufe"].waitForExistence(timeout: 5))
        screenshot("anrufe")
    }

    /// Funkgerät und Notruf sind aus, bis man sie einschaltet: Erst dann gibt es den SOS-Knopf in der Chatliste; ohne
    /// Notfallkontakte zeigt das Auslösen, was fehlt.
    func testRadioAndSosSettings() {
        continueAfterFailure = false
        let app = launchAndOnboard()
        XCTAssertFalse(app.buttons["chats.sos"].exists)
        app.buttons["chats.settings"].tap()
        XCTAssertTrue(app.buttons["settings.profile"].waitForExistence(timeout: 5))
        app.openSettingsPage("settings.chats", title: "Chats")
        let radio = app.switches["settings.radio"]
        for _ in 0..<6 where !radio.exists || !radio.isHittable { app.swipeUp() }
        XCTAssertTrue(radio.waitForExistence(timeout: 5))
        XCTAssertEqual(radio.value as? String, "0")
        radio.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap()
        XCTAssertEqual(radio.value as? String, "1")
        app.leaveSettingsPage("Chats")
        app.openSettingsPage("settings.sos", title: "Notruf")
        let enable = app.switches["settings.sos.enabled"]
        XCTAssertTrue(enable.waitForExistence(timeout: 5))
        enable.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap()
        XCTAssertTrue(app.staticTexts["Notfallkontakte"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Noch keine gespeicherten Kontakte"].exists)
        screenshot("notruf-einstellungen")
        app.navigationBars.buttons.element(boundBy: 0).tap()
        app.buttons["Fertig"].tap()
        let sos = app.buttons["chats.sos"]
        XCTAssertTrue(sos.waitForExistence(timeout: 5))
        sos.tap()
        XCTAssertTrue(app.staticTexts["Noch keine Notfallkontakte gewählt"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Wähle Notfallkontakte oder erlaube, Geräte in der Nähe zu alarmieren"].exists)
        screenshot("notruf")
    }

    /// Videoqualität in den Einstellungen; Links öffnen weiter die App (eigener Szenen-Delegat für die Schnellaktion), und die
    /// Schnellaktion „Notruf“ am App-Symbol gibt es, sobald die Notruf-Funktion an ist.
    func testVideoQualityDeepLinkAndSosQuickAction() {
        continueAfterFailure = false
        let app = launchAndOnboard()

        // Über das System öffnen (XCUIApplication.open startete die App neu) und die Rückfrage bestätigen.
        XCUIDevice.shared.system.open(URL(string: "meshup://new-chat")!)
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for label in ["Öffnen", "Open"] where springboard.buttons[label].waitForExistence(timeout: 3) { springboard.buttons[label].tap() }
        XCTAssertTrue(app.navigationBars["Kontakt hinzufügen"].waitForExistence(timeout: 5))
        app.navigationBars["Kontakt hinzufügen"].buttons["Schließen"].tap()
        XCTAssertTrue(app.buttons["chats.settings"].waitForExistence(timeout: 5))

        app.buttons["chats.settings"].tap()
        XCTAssertTrue(app.buttons["settings.profile"].waitForExistence(timeout: 5))
        app.openSettingsPage("settings.connections", title: "Verbindungen")
        let quality = app.buttons["settings.videoQuality"]
        for _ in 0..<6 where !quality.exists || !quality.isHittable { app.swipeUp() }
        XCTAssertTrue(quality.waitForExistence(timeout: 5))
        quality.tap()
        let high = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Hoch")).firstMatch
        XCTAssertTrue(high.waitForExistence(timeout: 5))
        high.tap()
        // Der Hinweis steht im Fuß des Abschnitts – je nach Höhe des Bildschirms erst nach dem Rollen in der Liste.
        let footer = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Hoch – auch in Gruppen")).firstMatch
        for _ in 0..<4 where !footer.waitForExistence(timeout: 1) { app.swipeUp() }
        XCTAssertTrue(footer.waitForExistence(timeout: 5))
        screenshot("videoqualitaet")

        app.leaveSettingsPage("Verbindungen")
        app.openSettingsPage("settings.sos", title: "Notruf")
        let enable = app.switches["settings.sos.enabled"]
        XCTAssertTrue(enable.waitForExistence(timeout: 5))
        enable.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap()
        XCTAssertTrue(app.staticTexts["Notfallkontakte"].waitForExistence(timeout: 5))

        // Zum Home-Bildschirm, App-Symbol lange drücken, „Notruf“ wählen.
        XCUIDevice.shared.press(.home)
        let icon = springboard.icons["MeshUp"].firstMatch
        XCTAssertTrue(icon.waitForExistence(timeout: 5))
        // Liegt das Symbol auf einer anderen Seite, fragt isHittable ins Leere (Fehler statt false): am Rahmen blättern.
        for _ in 0..<4 where !springboard.frame.contains(icon.frame) { springboard.swipeLeft() }
        icon.press(forDuration: 1.5)
        let action = springboard.buttons["eu.threedns.meshup.ios.sos"]
        XCTAssertTrue(action.waitForExistence(timeout: 5))
        action.tap()
        XCTAssertTrue(app.staticTexts["Noch keine Notfallkontakte gewählt"].waitForExistence(timeout: 10))
        screenshot("notruf-schnellaktion")
    }

    private func screenshot(_ name: String) {
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    private func launchAndOnboard() -> XCUIApplication {
        let app = XCUIApplication()
        // Eine Adresse, die sicher nicht antwortet – nie der öffentliche Node.
        app.launchArguments = ["-MeshUpResetForTesting", "YES", "-AppleLanguages", "(de)", "-AppleLocale", "de_DE",
                               "-MeshUpNode", "127.0.0.1:9", "-MeshUpAllowLocalNodes", "YES"]
        app.launch()
        addUIInterruptionMonitor(withDescription: "Berechtigungen") { alert in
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
        // Auf den Titel tippen, nicht in die Mitte – dort liegt „Kontakt hinzufügen“.
        app.navigationBars["Chats"].tap()
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for label in ["Erlauben", "Allow"] where springboard.buttons[label].waitForExistence(timeout: 1) {
            springboard.buttons[label].tap()
        }
        return app
    }
}
