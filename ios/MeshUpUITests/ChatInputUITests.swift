import XCTest

/// Eingabefeld (ohne Gegenstelle): @-Erwähnungen samt „@alle“ in einer Gruppe, geplanter Text mit Erwähnung und „Jetzt
/// senden“, Kontakt mit Feldwahl und „Termin zum Senden“. Kontakte kommen per `simctl addmedia` (Erika Musterfrau), der
/// Kalender per `simctl privacy … grant calendar` – sonst beantwortet der Test die Abfrage selbst.
@MainActor
final class ChatInputUITests: XCTestCase {
    private func launch() -> XCUIApplication {
        let app = XCUIApplication()
        // Eine Adresse, die sicher nicht antwortet – nie der öffentliche Node.
        app.launchArguments = ["-MeshUpResetForTesting", "YES", "-AppleLanguages", "(de)", "-AppleLocale", "de_DE",
                               "-MeshUpNode", "127.0.0.1:9", "-MeshUpAllowLocalNodes", "YES"]
        app.launch()
        return app
    }

    private func onboard(_ app: XCUIApplication, name: String) {
        addUIInterruptionMonitor(withDescription: "Abfragen") { alert in
            for label in ["Vollen Zugriff erlauben", "Allow Full Access", "Erlauben", "Allow", "OK"] where alert.buttons[label].exists {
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
        for label in ["Erlauben", "Allow"] where springboard.buttons[label].waitForExistence(timeout: 4) {
            springboard.buttons[label].tap()
        }
    }

    /// Kontakt über seinen Link (32 Bytes Schlüssel); danach steht man in seinem Chat.
    private func addContact(_ app: XCUIApplication, name: String, keyByte: UInt8) {
        let key = Data((0..<32).map { keyByte &+ UInt8($0) }).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        app.buttons["chats.add"].tap()
        app.segmentedControls["add.mode"].buttons["Scannen"].tap()
        let field = app.textFields["add.link"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        app.tap()
        field.tap()
        field.typeText("meshup://add?k=\(key)&n=\(name)")
        app.buttons["add.check"].tap()
        let confirm = app.buttons["add.confirm"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 5))
        confirm.tap()
        XCTAssertTrue(app.textViews["chat.input"].waitForExistence(timeout: 10))
    }

    private func openMenu(on element: XCUIElement, until item: XCUIElement) {
        for _ in 0..<3 {
            element.press(forDuration: 1.2)
            if item.waitForExistence(timeout: 3) { return }
        }
        XCTFail("Kontextmenü ging nicht auf")
    }

    private func bubble(_ app: XCUIApplication, containing text: String) -> XCUIElement {
        app.staticTexts.containing(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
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

    /// Gruppe mit Anna: „@An“ schlägt Anna vor, „@al“ „alle“; gesendet steht die Erwähnung im Verlauf. Dann ein geplanter Text
    /// mit „@alle“, der über „Jetzt senden“ hinausgeht.
    func testMentionsAndScheduledMention() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")
        addContact(app, name: "Anna", keyByte: 0x11)
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.navigationBars["Chats"].waitForExistence(timeout: 5))

        app.buttons["chats.newGroup"].tap()
        let name = app.textFields["group.name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("Wandergruppe")
        app.buttons.containing(NSPredicate(format: "label CONTAINS 'Anna'")).firstMatch.tap()
        app.buttons["group.create"].tap()
        XCTAssertTrue(app.buttons["chat.groupInfo"].waitForExistence(timeout: 10))

        // Kamera im leeren Feld.
        XCTAssertTrue(app.buttons["chat.camera"].waitForExistence(timeout: 5))
        let input = app.textViews["chat.input"]
        input.tap()
        input.typeText("Hallo @An")
        let anna = app.buttons["chat.mention.suggestion"]
        XCTAssertTrue(anna.waitForExistence(timeout: 5), "keine Vorschläge nach „@An“")
        screenshot("erwaehnung-vorschlag")
        anna.tap()
        expectation(for: NSPredicate(format: "value == 'Hallo @Anna '"), evaluatedWith: input)
        waitForExpectations(timeout: 5)
        input.typeText("und @al")
        let all = app.buttons["chat.mention.all"]
        XCTAssertTrue(all.waitForExistence(timeout: 5), "„alle“ fehlt nach „@al“")
        all.tap()
        expectation(for: NSPredicate(format: "value == 'Hallo @Anna und @alle '"), evaluatedWith: input)
        waitForExpectations(timeout: 5)
        app.buttons["chat.send"].tap()
        XCTAssertTrue(bubble(app, containing: "Hallo @Anna und @alle").waitForExistence(timeout: 10))
        screenshot("erwaehnung-gesendet")

        // Geplant: „@alle“ bleibt Erwähnung, „Jetzt senden“ schickt ihn.
        input.tap()
        input.typeText("Morgen 9 Uhr @al")
        XCTAssertTrue(all.waitForExistence(timeout: 5))
        all.tap()
        let send = app.buttons["chat.send"]
        openMenu(on: send, until: app.buttons["Senden planen"])
        app.buttons["Senden planen"].tap()
        let plan = app.buttons["Planen"]
        XCTAssertTrue(plan.waitForExistence(timeout: 5))
        plan.tap()
        let row = bubble(app, containing: "Morgen 9 Uhr @alle")
        XCTAssertTrue(row.waitForExistence(timeout: 5), "geplante Nachricht fehlt über dem Eingabefeld")
        screenshot("erwaehnung-geplant")
        openMenu(on: row, until: app.buttons["Jetzt senden"])
        app.buttons["Jetzt senden"].tap()
        let sent = app.staticTexts.matching(NSPredicate(format: "label CONTAINS 'Morgen 9 Uhr @alle'"))
        expectation(for: NSPredicate(format: "count >= 1"), evaluatedWith: sent)
        waitForExpectations(timeout: 10)
        XCTAssertFalse(app.buttons["Geplante Nachricht verwerfen"].exists, "geplante Nachricht steht noch da")
    }

    /// Kontakt aus dem Adressbuch: in der Vorschau die erste Nummer und das Foto abwählen, senden – die Karte steht im Verlauf.
    func testContactWithFieldChoice() throws {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")
        addContact(app, name: "Anna", keyByte: 0x21)

        app.buttons["chat.attach"].tap()
        app.buttons["Kontakt"].tap()
        let erika = app.staticTexts["Erika Musterfrau"]
        guard erika.waitForExistence(timeout: 10) else {
            screenshot("kontakt-auswahl")
            throw XCTSkip("Kein Kontakt „Erika Musterfrau“ im Simulator (xcrun simctl addmedia … erika.vcf)")
        }
        erika.tap()
        // Mehrfachauswahl: mit „Fertig“ bestätigen.
        for label in ["Fertig", "Done"] where app.buttons[label].waitForExistence(timeout: 2) {
            app.buttons[label].tap()
            break
        }
        XCTAssertTrue(app.navigationBars["Kontakt senden"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Wähle ab, was du nicht teilen möchtest."].exists)
        let phone = app.buttons["contacts.field.0.p0"]
        XCTAssertTrue(phone.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["contacts.field.0.e0"].exists, "E-Mail fehlt in der Auswahl")
        phone.tap()
        XCTAssertFalse(phone.isSelected)
        screenshot("kontakt-felder")
        app.buttons["contacts.send"].tap()
        XCTAssertTrue(bubble(app, containing: "Erika Musterfrau").waitForExistence(timeout: 10))
        screenshot("kontakt-gesendet")
    }

    /// „Termin“: „Termin zum Senden“ – den ersten kommenden Termin (im Simulator Geburtstage der Kontakte, jährlich) samt
    /// Wiederholung senden; danach einen selbst eingegebenen – beide Ansichten schließen.
    func testEventPickerAndManualEvent() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")
        addContact(app, name: "Anna", keyByte: 0x31)

        app.buttons["chat.attach"].tap()
        app.buttons["Termin"].tap()
        XCTAssertTrue(app.navigationBars["Termin zum Senden"].waitForExistence(timeout: 10))
        // Abfrage des Kalenders (falls nicht schon erlaubt) – die Überwachung oben antwortet erst bei einer Berührung.
        app.navigationBars["Termin zum Senden"].tap()
        screenshot("termin-auswahl")
        let row = app.buttons["event.row"].firstMatch
        if row.waitForExistence(timeout: 5) {
            let title = row.label.components(separatedBy: ", ").first ?? row.label
            row.tap()
            XCTAssertTrue(app.navigationBars["Termin senden"].waitForExistence(timeout: 5))
            let repeatToggle = app.switches["event.repeat"]
            if repeatToggle.waitForExistence(timeout: 3) {
                XCTAssertEqual(repeatToggle.value as? String, "1", "Wiederholung ist vorgewählt")
            }
            screenshot("termin-vorschau")
            // Ganztägig: Die Vorschau zeigt denselben Tag wie die Karte danach im Verlauf.
            let allDay = app.staticTexts.containing(NSPredicate(format: "label ENDSWITH ' · ganztägig'")).firstMatch
            let day = allDay.exists ? allDay.label.replacingOccurrences(of: " · ganztägig", with: "") : nil
            app.buttons["event.send"].tap()
            XCTAssertTrue(bubble(app, containing: title).waitForExistence(timeout: 10), "Termin „\(title)“ fehlt im Verlauf")
            if let day { XCTAssertTrue(bubble(app, containing: day).waitForExistence(timeout: 5), "Tag „\(day)“ fehlt in der Karte") }
            app.buttons["chat.attach"].tap()
            app.buttons["Termin"].tap()
            XCTAssertTrue(app.navigationBars["Termin zum Senden"].waitForExistence(timeout: 10))
        }
        let manual = app.buttons["event.manual"]
        XCTAssertTrue(manual.waitForExistence(timeout: 5))
        manual.tap()
        let title = app.textFields["Titel"]
        XCTAssertTrue(title.waitForExistence(timeout: 5))
        title.tap()
        title.typeText("Grillen im Park")
        app.navigationBars["Termin"].buttons["Senden"].tap()
        XCTAssertTrue(bubble(app, containing: "Grillen im Park").waitForExistence(timeout: 10))
        XCTAssertFalse(app.navigationBars["Termin zum Senden"].exists, "Terminauswahl ist noch offen")
        screenshot("termin-gesendet")
    }
}
