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

        app.newChat("chats.newGroup")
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
        let input = app.textViews["chat.input"]
        XCTAssertTrue(input.waitForExistence(timeout: 5))
        input.tap()
        input.typeText("Samstag um 9 am Parkplatz?")
        app.buttons["chat.send"].tap()
        XCTAssertTrue(app.staticTexts["Samstag um 9 am Parkplatz?"].waitForExistence(timeout: 10))
        // Unten im Verlauf: kein Pfeil über der letzten Nachricht.
        XCTAssertTrue(app.buttons["chat.scrollDown"].waitForNonExistence(timeout: 3))
        screenshot("gruppe-chat")

        // Gruppeninfo: Einstellungen, Mitglieder, Gruppenlink.
        header.tap()
        XCTAssertTrue(app.navigationBars["Gruppeninfo"].waitForExistence(timeout: 5))
        screenshot("gruppe-info")
        // Admins ändern Bild und Banner (mit Zuschneiden).
        XCTAssertTrue(app.buttons["group.bannerChange"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Bild ändern"].exists)
        let announce = app.switches["group.announce"]
        app.reveal(announce)
        announce.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5)).tap()
        expectation(for: NSPredicate(format: "value == '1'"), evaluatedWith: announce)
        waitForExpectations(timeout: 5)
        let link = app.buttons["group.link"]
        app.reveal(link)
        XCTAssertTrue(app.staticTexts["Admin"].waitForExistence(timeout: 5))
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

    /// Anonym beitreten über einen Gruppenlink (Admin nicht erreichbar): Schalter setzt den Fantasienamen, der Chat zeigt
    /// „Du bist hier anonym als …“ und die wartende Anfrage, die Gruppeninfo ebenso.
    func testJoinAnonymouslyViaLink() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")

        app.newChat("chats.newGroup")
        let link = app.textFields["group.joinLink"]
        XCTAssertTrue(link.waitForExistence(timeout: 5))
        link.tap()
        link.typeText("meshup://join?g=3f9c2a10-6b7d-4e21-9a8b-0c1d2e3f4a5b&s=XB4KfZOyT26KHC0-T1Bhcg"
                      + "&a=jyptHEs-WnCRwtPk9aa3yNng8aKzxNXm9wgZKjtMXW4&n=Wandergruppe")
        app.buttons["Beitreten"].firstMatch.tap()

        // Bestätigung: erst mit dem eigenen Namen, anonym mit vorgeschlagenem Fantasienamen.
        let anonymous = app.switches["group.joinAnonymous"]
        XCTAssertTrue(anonymous.waitForExistence(timeout: 5))
        let name = app.textFields["group.joinName"]
        expectation(for: NSPredicate(format: "value == 'Dominic'"), evaluatedWith: name)
        waitForExpectations(timeout: 5)
        anonymous.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5)).tap()
        expectation(for: NSPredicate(format: "value BEGINSWITH 'Anonym-'"), evaluatedWith: name)
        waitForExpectations(timeout: 5)
        let pseudonym = name.value as? String ?? ""
        screenshot("gruppe-anonym-beitreten")
        app.buttons["group.join"].tap()

        // Chat: Hinweis oben, Anfrage im Verlauf, Eingabe gesperrt bis zur Aufnahme.
        let banner = app.descendants(matching: .any)["chat.anonymousBanner"]
        XCTAssertTrue(banner.waitForExistence(timeout: 10))
        XCTAssertTrue(banner.label.contains("Du bist hier anonym als „\(pseudonym)“"), banner.label)
        let request = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Du trittst anonym als „\(pseudonym)“ bei.'")).firstMatch
        XCTAssertTrue(request.waitForExistence(timeout: 5))
        screenshot("gruppe-anonym-chat")

        app.buttons["chat.groupInfo"].tap()
        XCTAssertTrue(app.navigationBars["Gruppeninfo"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.descendants(matching: .any)["group.anonymousSelf"].waitForExistence(timeout: 5))
        screenshot("gruppe-anonym-info")
    }
}
