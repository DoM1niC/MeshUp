import XCTest

/// Chatliste, Chats verwalten und Kontaktinfo in der Oberfläche (ohne Gegenstelle): Kontakt über eine Kontaktkarte, Chat leeren,
/// Kontaktinfo (gemeinsame Gruppen, „Gruppe mit … erstellen“, „Namen ändern“, „Kontakt löschen“), Auswahl und Löschen in der
/// Chatliste, Suche nach Namen, „Neuer Anruf“, die Karte „Telefonnummer verknüpfen?“; in einer eigenen Gruppe der Schalter
/// „Gruppenanrufe“, Chips ausblenden mit „Rückgängig“, „Listen ordnen“ und Anheften über die Auswahl.
@MainActor
final class ChatListUITests: XCTestCase {
    /// Kontaktkarte eines Kontakts, den es nicht gibt (öffentlicher X25519-Schlüssel ohne Gegenstelle).
    private let annaLink = "meshup://add?k=DLLiaduZatP_DDMcqlJqmS5ChnmjdBLw8Uolo4x1zls&n=Anna"

    private func launch() -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-MeshUpResetForTesting", "YES", "-AppleLanguages", "(de)", "-AppleLocale", "de_DE",
                               "-MeshUpNode", "127.0.0.1:9", "-MeshUpAllowLocalNodes", "YES"]
        app.launch()
        return app
    }

    private func onboard(_ app: XCUIApplication, name: String) {
        addUIInterruptionMonitor(withDescription: "Hinweise") { alert in
            for label in ["Erlauben", "Allow", "OK", "Nicht erlauben", "Don’t Allow"] where alert.buttons[label].exists {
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
        for label in ["Erlauben", "Allow"] where springboard.buttons[label].waitForExistence(timeout: 4) {
            springboard.buttons[label].tap()
        }
    }

    private func openMenu(on element: XCUIElement, until item: XCUIElement) {
        for _ in 0..<3 {
            element.press(forDuration: 1.2)
            if item.waitForExistence(timeout: 3) { return }
        }
        XCTFail("Kontextmenü ging nicht auf")
    }

    private func row(_ app: XCUIApplication, _ name: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "identifier == 'chats.row' AND label CONTAINS %@", name)).firstMatch
    }

    private func gone(_ element: XCUIElement, timeout: TimeInterval = 10) -> Bool {
        let e = expectation(for: NSPredicate(format: "exists == false"), evaluatedWith: element)
        return XCTWaiter.wait(for: [e], timeout: timeout) == .completed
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

    private func back(_ app: XCUIApplication) {
        app.navigationBars.buttons.element(boundBy: 0).tap()
    }

    func testContactChatClearDeleteAndContactInfo() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")

        // Kontakt über seine Kontaktkarte.
        app.newChat("chats.add")
        app.segmentedControls["add.mode"].buttons["Scannen"].tap()
        let link = app.textFields["add.link"]
        XCTAssertTrue(link.waitForExistence(timeout: 5))
        link.tap()
        app.tap()
        link.tap()
        link.typeText(annaLink)
        app.buttons["add.check"].tap()
        let confirm = app.buttons["add.confirm"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 5))
        confirm.tap()
        let input = app.textViews["chat.input"]
        // Öffnet sich der Chat nicht von selbst (Blatt noch im Schließen), aus der Liste öffnen.
        if !input.waitForExistence(timeout: 10) {
            screenshot("nach-hinzufuegen")
            row(app, "Anna").tap()
        }
        XCTAssertTrue(input.waitForExistence(timeout: 10))

        // Chat leeren: Nachricht weg, der Chat bleibt.
        input.tap()
        input.typeText("Hallo Anna")
        app.buttons["chat.send"].tap()
        let bubble = app.staticTexts["Hallo Anna"]
        XCTAssertTrue(bubble.waitForExistence(timeout: 10))
        app.buttons["Mehr"].tap()
        // Einträge in Menüs verlieren ihre Kennung: über die Beschriftung.
        app.buttons["Chat leeren"].tap()
        let clearAlert = app.alerts["Chat leeren?"]
        XCTAssertTrue(clearAlert.waitForExistence(timeout: 5))
        screenshot("chat-leeren")
        clearAlert.buttons["Chat leeren"].tap()
        XCTAssertTrue(gone(bubble), "Nachricht nach dem Leeren noch da")

        // Kontaktinfo: gemeinsame Gruppen, „Gruppe mit … erstellen“ mit Anna gewählt, „Namen ändern“.
        app.buttons["chat.info"].tap()
        XCTAssertTrue(app.navigationBars["Kontaktinfo"].waitForExistence(timeout: 5))
        app.reveal(app.staticTexts["Keine gemeinsamen Gruppen"])
        app.reveal(app.buttons["contact.newGroup"])
        app.buttons["contact.newGroup"].tap()
        XCTAssertTrue(app.navigationBars["Neue Gruppe"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["1 von 1 ausgewählt"].waitForExistence(timeout: 5), "Anna nicht vorausgewählt")
        app.buttons["Abbrechen"].tap()
        XCTAssertTrue(app.navigationBars["Kontaktinfo"].waitForExistence(timeout: 5))
        app.buttons["contact.menu"].tap()
        app.buttons["contact.rename"].tap()
        let renameAlert = app.alerts["Namen ändern"]
        XCTAssertTrue(renameAlert.waitForExistence(timeout: 5))
        XCTAssertTrue(renameAlert.staticTexts["Nur für dich sichtbar."].exists)
        let nameField = renameAlert.textFields.firstMatch
        nameField.tap()
        nameField.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 6) + "Anni")
        renameAlert.buttons["Speichern"].tap()
        XCTAssertTrue(app.staticTexts["Anni"].waitForExistence(timeout: 5), "Neuer Name fehlt")
        screenshot("kontaktinfo")
        app.buttons["Fertig"].tap()
        back(app)

        // Karte „Telefonnummer verknüpfen?“ – „Nicht jetzt“ beantwortet sie.
        let card = app.staticTexts["Telefonnummer verknüpfen?"]
        XCTAssertTrue(card.waitForExistence(timeout: 5), "Entdecken-Karte fehlt")
        screenshot("entdecken-karte")
        app.buttons["discovery.later"].tap()
        XCTAssertTrue(gone(card))

        // Auswahl: Chat löschen – er fehlt in der Liste, die Suche nach dem Namen findet den Kontakt weiter.
        let anni = row(app, "Anni")
        XCTAssertTrue(anni.waitForExistence(timeout: 5))
        openMenu(on: anni, until: app.buttons["Auswählen"])
        app.buttons["Auswählen"].tap()
        XCTAssertTrue(app.staticTexts["1 ausgewählt"].waitForExistence(timeout: 5))
        screenshot("chatliste-auswahl")
        app.buttons["chats.selectDelete"].tap()
        let deleteAlert = app.alerts["Diesen Chat löschen?"]
        XCTAssertTrue(deleteAlert.waitForExistence(timeout: 5))
        deleteAlert.buttons["Löschen"].tap()
        XCTAssertTrue(gone(anni), "Gelöschter Chat noch in der Liste")
        let search = app.searchFields.firstMatch
        search.tap()
        search.typeText("Ann")
        let hit = app.descendants(matching: .any)["chats.searchChat"].firstMatch
        XCTAssertTrue(hit.waitForExistence(timeout: 5), "Suche nach dem Namen findet nichts")
        screenshot("chatliste-suche")
        app.staticTexts.matching(NSPredicate(format: "label == 'Anni'")).firstMatch.tap()
        if !input.waitForExistence(timeout: 10) { screenshot("nach-suchtreffer") }
        XCTAssertTrue(input.exists, "Suchtreffer öffnet den Chat nicht")
        back(app)
        search.tap()
        search.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 3))
        // Suche beenden (iOS 26: „Schließen“ statt „Abbrechen“), sonst liegt die Tastatur über der Tableiste.
        let closeSearch = app.buttons["Schließen"].firstMatch
        if closeSearch.exists { closeSearch.tap() } else if app.buttons["Abbrechen"].exists { app.buttons["Abbrechen"].firstMatch.tap() }
        // Geöffnet: wieder in der Liste.
        XCTAssertTrue(row(app, "Anni").waitForExistence(timeout: 5), "Geöffneter Chat fehlt in der Liste")

        // „Neuer Anruf“: der Kontakt steht in der Auswahl.
        app.tabBars.buttons["Anrufe"].tap()
        app.buttons["calls.new"].tap()
        XCTAssertTrue(app.navigationBars["Anruf starten"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Anni"].waitForExistence(timeout: 5), "Kontakt fehlt bei „Neuer Anruf“")
        screenshot("neuer-anruf")
        app.buttons["Abbrechen"].tap()
        app.tabBars.buttons["Chats"].tap()

        // Kontakt löschen: Der Chat bleibt, „Namen ändern“ und „Kontakt löschen“ verschwinden.
        row(app, "Anni").tap()
        XCTAssertTrue(input.waitForExistence(timeout: 10))
        app.buttons["chat.info"].tap()
        let delete = app.buttons["contact.delete"]
        XCTAssertTrue(app.navigationBars["Kontaktinfo"].waitForExistence(timeout: 5))
        app.reveal(delete)
        delete.tap()
        XCTAssertTrue(gone(delete), "Kontakt nicht gelöscht")
        XCTAssertFalse(app.buttons["contact.menu"].exists)
        screenshot("kontakt-geloescht")
    }

    func testGroupCallsChipsOrderAndPin() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")
        app.newChat("chats.newGroup")
        let name = app.textFields["group.name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("Notizen")
        app.buttons["group.create"].tap()
        XCTAssertTrue(app.textViews["chat.input"].waitForExistence(timeout: 10))

        // Gruppeninfo: Admins schalten Gruppenanrufe aus.
        app.buttons["chat.groupInfo"].tap()
        let calls = app.switches["group.calls"]
        XCTAssertTrue(app.navigationBars["Gruppeninfo"].waitForExistence(timeout: 5))
        app.reveal(calls)
        XCTAssertEqual(calls.value as? String, "1")
        calls.coordinate(withNormalizedOffset: CGVector(dx: 0.95, dy: 0.5)).tap()
        let off = expectation(for: NSPredicate(format: "value == '0'"), evaluatedWith: calls)
        XCTAssertEqual(XCTWaiter.wait(for: [off], timeout: 10), .completed, "Gruppenanrufe nicht ausgeschaltet")
        screenshot("gruppenanrufe")
        app.buttons["Fertig"].tap()
        back(app)
        // Der Node der Tests ist nicht erreichbar: Nach ein paar Sekunden sagt es die Liste.
        XCTAssertTrue(app.descendants(matching: .any)["chats.offline"].firstMatch.waitForExistence(timeout: 12), "Hinweis „Kein Mesh-Node verbunden“ fehlt")

        // Chip „Gruppen“ ausblenden, „Rückgängig“ holt ihn zurück.
        let groups = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Gruppen")).firstMatch
        XCTAssertTrue(groups.waitForExistence(timeout: 5))
        openMenu(on: groups, until: app.buttons["Ausblenden"])
        app.buttons["Ausblenden"].tap()
        XCTAssertTrue(gone(groups), "Chip nicht ausgeblendet")
        let undo = app.buttons["Rückgängig"]
        XCTAssertTrue(undo.waitForExistence(timeout: 5))
        undo.tap()
        XCTAssertTrue(groups.waitForExistence(timeout: 5), "Chip nicht zurück")

        // „Listen ordnen“.
        let unread = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Ungelesen")).firstMatch
        openMenu(on: unread, until: app.buttons["Listen ordnen"])
        app.buttons["Listen ordnen"].tap()
        XCTAssertTrue(app.navigationBars["Listen ordnen"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Voreingestellt"].firstMatch.exists)
        screenshot("listen-ordnen")
        app.buttons["Fertig"].tap()

        // Auswahl: anheften – wieder gewählt, bietet die Leiste „Lösen“.
        let notes = row(app, "Notizen")
        XCTAssertTrue(notes.waitForExistence(timeout: 5))
        openMenu(on: notes, until: app.buttons["Auswählen"])
        app.buttons["Auswählen"].tap()
        XCTAssertTrue(app.staticTexts["1 ausgewählt"].waitForExistence(timeout: 5))
        app.buttons["Anheften"].tap()
        XCTAssertTrue(gone(app.staticTexts["1 ausgewählt"]))
        openMenu(on: notes, until: app.buttons["Auswählen"])
        app.buttons["Auswählen"].tap()
        XCTAssertTrue(app.buttons["Lösen"].waitForExistence(timeout: 5), "Nicht angeheftet")
        screenshot("chatliste-angeheftet")
        app.buttons["chats.selectDone"].tap()
    }
}
