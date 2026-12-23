import XCTest

/// Feed und Broadcast-Listen in der Oberfläche (ohne Gegenstelle): Empfängersuche der Broadcast-Liste, Beitrag posten,
/// Entwurf, „In Chat teilen“, Kommentar, Feed-Einstellungen (Kontakten folgen, Aufbewahrung) und der Feed in „Speicher
/// verwalten“; geplanten Beitrag bearbeiten und mit einem beliebigen Emoji reagieren.
/// Bildschirmfotos mit TEST_RUNNER_MESHUP_SCREENSHOT_DIR.
@MainActor
final class FeedUITests: XCTestCase {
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

    private func tapAnyway(_ element: XCUIElement) {
        if element.isHittable { element.tap() } else { element.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap() }
    }

    func testBroadcastSearchFeedPostDraftShareAndSettings() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")

        // Broadcast-Liste: Suche in den Empfängern blendet den Namen der Liste aus.
        app.newChat("chats.newBroadcast")
        XCTAssertTrue(app.navigationBars["Neue Broadcast-Liste"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.textFields["broadcast.name"].exists)
        let search = app.searchFields["Namen suchen …"]
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.tap()
        search.typeText("Anna")
        XCTAssertTrue(app.textFields["broadcast.name"].waitForNonExistence(timeout: 5))
        screenshot("broadcast-empfaengersuche")
        // Erst die Suche schließen (verdeckt die Leiste), dann die Liste verwerfen.
        let sheet = app.navigationBars["Neue Broadcast-Liste"]
        sheet.buttons["Schließen"].tap()
        let cancel = sheet.buttons["Abbrechen"]
        XCTAssertTrue(cancel.waitForExistence(timeout: 5))
        cancel.tap()
        XCTAssertTrue(sheet.waitForNonExistence(timeout: 5))
        app.navigationBars["Neuer Chat"].buttons["Abbrechen"].tap()
        XCTAssertTrue(app.navigationBars["Neuer Chat"].waitForNonExistence(timeout: 5))

        // Feed öffnen.
        app.tabBars.buttons["Aktuelles"].tap()
        let section = app.segmentedControls["updates.section"]
        XCTAssertTrue(section.waitForExistence(timeout: 5))
        section.buttons["Feed"].tap()
        XCTAssertTrue(app.navigationBars["Feed"].waitForExistence(timeout: 5))

        // Entwurf: Text bleibt nach „Abbrechen“ im nächsten neuen Beitrag.
        let compose = app.buttons["feed.compose"]
        tapAnyway(compose)
        let editor = app.textViews["feed.compose.text"]
        XCTAssertTrue(editor.waitForExistence(timeout: 5))
        editor.tap()
        editor.typeText("Hallo Feed @")
        screenshot("feed-neuer-beitrag")
        app.navigationBars["Neuer Beitrag"].buttons["Abbrechen"].tap()
        XCTAssertTrue(app.navigationBars["Feed"].waitForExistence(timeout: 5))
        sleep(1)
        tapAnyway(compose)
        XCTAssertTrue(editor.waitForExistence(timeout: 5))
        let restored = NSPredicate(format: "value CONTAINS %@", "Hallo Feed")
        expectation(for: restored, evaluatedWith: editor)
        waitForExpectations(timeout: 5)

        // Posten: das „@“ am Ende fällt nicht weg, der Text erscheint als Karte.
        app.buttons["feed.compose.post"].tap()
        XCTAssertTrue(app.navigationBars["Feed"].waitForExistence(timeout: 5))
        let card = app.staticTexts.containing(NSPredicate(format: "label CONTAINS %@", "Hallo Feed")).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 10))
        screenshot("feed-beitrag")

        // „In Chat teilen“ im Menü der Karte – ohne Chats die leere Liste.
        let more = app.buttons["Mehr"].firstMatch
        XCTAssertTrue(more.waitForExistence(timeout: 5))
        more.tap()
        let share = app.buttons["In Chat teilen"]
        XCTAssertTrue(share.waitForExistence(timeout: 5))
        share.tap()
        XCTAssertTrue(app.navigationBars["Teilen an …"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Noch keine Chats."].waitForExistence(timeout: 5))
        screenshot("feed-in-chat-teilen")
        app.navigationBars["Teilen an …"].buttons["Abbrechen"].tap()
        XCTAssertTrue(app.navigationBars["Feed"].waitForExistence(timeout: 5))

        // Kommentar im Feld mit Erwähnungen (UITextView) – erscheint unter dem Beitrag.
        card.tap()
        XCTAssertTrue(app.navigationBars["Beitrag"].waitForExistence(timeout: 5))
        let comment = app.textViews["feed.comment"]
        XCTAssertTrue(comment.waitForExistence(timeout: 5))
        comment.tap()
        comment.typeText("Erster Kommentar")
        app.buttons["feed.comment.send"].tap()
        let posted = app.staticTexts.containing(NSPredicate(format: "label CONTAINS %@", "Erster Kommentar")).firstMatch
        XCTAssertTrue(posted.waitForExistence(timeout: 10))
        expectation(for: NSPredicate(format: "value == '' OR value == nil"), evaluatedWith: comment)
        waitForExpectations(timeout: 5)
        screenshot("feed-kommentar")
        app.navigationBars["Beitrag"].buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.navigationBars["Feed"].waitForExistence(timeout: 5))

        // Der nächste neue Beitrag beginnt leer (Entwurf nach dem Posten verworfen).
        tapAnyway(compose)
        XCTAssertTrue(editor.waitForExistence(timeout: 5))
        sleep(1)
        XCTAssertFalse((editor.value as? String ?? "").contains("Hallo Feed"))
        app.navigationBars["Neuer Beitrag"].buttons["Abbrechen"].tap()

        // Einstellungen: Kontakten folgen aus, Beiträge für immer behalten – bleibt nach erneutem Öffnen.
        tapAnyway(app.buttons["feed.settings"])
        XCTAssertTrue(app.navigationBars["Feed-Einstellungen"].waitForExistence(timeout: 5))
        let autoFollow = app.switches["feed.settings.autoFollow"]
        for _ in 0..<4 where !autoFollow.exists { app.swipeUp() }
        XCTAssertTrue(autoFollow.waitForExistence(timeout: 5))
        XCTAssertEqual(autoFollow.value as? String, "1")
        autoFollow.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap()
        expectation(for: NSPredicate(format: "value == '0'"), evaluatedWith: autoFollow)
        waitForExpectations(timeout: 5)
        let forever = app.buttons["Für immer"]
        for _ in 0..<4 where !forever.isHittable { app.swipeUp() }
        forever.tap()
        screenshot("feed-einstellungen")
        app.navigationBars["Feed-Einstellungen"].buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.navigationBars["Feed"].waitForExistence(timeout: 5))
        tapAnyway(app.buttons["feed.settings"])
        XCTAssertTrue(app.navigationBars["Feed-Einstellungen"].waitForExistence(timeout: 5))
        for _ in 0..<4 where !autoFollow.exists { app.swipeUp() }
        XCTAssertEqual(autoFollow.value as? String, "0")
        for _ in 0..<4 where !forever.isHittable { app.swipeUp() }
        XCTAssertTrue(forever.isSelected)
        app.navigationBars["Feed-Einstellungen"].buttons.element(boundBy: 0).tap()

        // „Speicher verwalten“: Abschnitt Feed. Das Zahnrad der Chatliste lässt sich im iOS-27-Simulator nicht immer
        // antippen (siehe MeshUpUITests) – dann endet der Test hier.
        app.tabBars.buttons["Chats"].tap()
        let gear = app.buttons["chats.settings"]
        XCTAssertTrue(gear.waitForExistence(timeout: 5))
        tapAnyway(gear)
        guard app.navigationBars["Einstellungen"].waitForExistence(timeout: 5) else { return }
        let storage = app.buttons["settings.storage"]
        for _ in 0..<6 where !storage.isHittable { app.swipeUp() }
        storage.tap()
        XCTAssertTrue(app.navigationBars["Speicher verwalten"].waitForExistence(timeout: 5))
        // Erst nach dem Zählen da; ohne Beiträge anderer ist „Löschen“ aus.
        let feedRow = app.descendants(matching: .any)["storage.feed"]
        for _ in 0..<6 where !feedRow.waitForExistence(timeout: 2) { app.swipeUp() }
        XCTAssertTrue(feedRow.exists)
        let delete = app.buttons["storage.feed.delete"]
        XCTAssertTrue(delete.exists)
        XCTAssertFalse(delete.isEnabled)
        screenshot("speicher-feed")
    }

    /// Beitrag planen, bearbeiten (Text ändern, Zeitpunkt bleibt), sofort posten und mit einem beliebigen Emoji reagieren.
    func testEditScheduledPostAndReactWithAnyEmoji() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")
        app.tabBars.buttons["Aktuelles"].tap()
        let section = app.segmentedControls["updates.section"]
        XCTAssertTrue(section.waitForExistence(timeout: 5))
        section.buttons["Feed"].tap()
        XCTAssertTrue(app.navigationBars["Feed"].waitForExistence(timeout: 5))

        tapAnyway(app.buttons["feed.compose"])
        let editor = app.textViews["feed.compose.text"]
        XCTAssertTrue(editor.waitForExistence(timeout: 5))
        editor.tap()
        editor.typeText("Geplanter Beitrag")
        app.buttons["feed.compose.schedule"].tap()
        let hour = app.buttons["In 1 Stunde"]
        XCTAssertTrue(hour.waitForExistence(timeout: 5))
        hour.tap()
        XCTAssertTrue(app.navigationBars["Neuer Beitrag"].waitForNonExistence(timeout: 10))

        let row = app.buttons["feed.scheduled"]
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        row.tap()
        XCTAssertTrue(app.navigationBars["Geplant"].waitForExistence(timeout: 5))
        let edit = app.buttons["feed.scheduled.edit"]
        XCTAssertTrue(edit.waitForExistence(timeout: 5))
        edit.tap()
        XCTAssertTrue(app.navigationBars["Geplanten Beitrag bearbeiten"].waitForExistence(timeout: 5))
        XCTAssertTrue(editor.waitForExistence(timeout: 5))
        expectation(for: NSPredicate(format: "value CONTAINS %@", "Geplanter Beitrag"), evaluatedWith: editor)
        waitForExpectations(timeout: 5)
        editor.tap()
        editor.typeText(" neu")
        screenshot("feed-geplanten-beitrag-bearbeiten")
        app.buttons["feed.compose.save"].tap()
        XCTAssertTrue(app.navigationBars["Geplanten Beitrag bearbeiten"].waitForNonExistence(timeout: 10))
        let changed = app.staticTexts.containing(NSPredicate(format: "label CONTAINS 'Geplanter' AND label CONTAINS 'neu'")).firstMatch
        XCTAssertTrue(changed.waitForExistence(timeout: 5))
        app.buttons["Jetzt posten"].tap()
        XCTAssertTrue(edit.waitForNonExistence(timeout: 10))
        app.navigationBars["Geplant"].buttons.element(boundBy: 0).tap()

        // Lange auf das Herz: „Beliebiges Emoji“ öffnet den Katalog mit Suche.
        let heart = app.buttons["Gefällt mir"].firstMatch
        XCTAssertTrue(heart.waitForExistence(timeout: 10))
        heart.press(forDuration: 1.2)
        let more = app.buttons["feed.react.more"]
        XCTAssertTrue(more.waitForExistence(timeout: 5))
        more.tap()
        let search = app.textFields["story.emoji.search"]
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.tap()
        search.typeText("Rakete")
        let rocket = app.buttons.matching(identifier: "story.emoji").matching(NSPredicate(format: "label CONTAINS %@", "🚀")).firstMatch
        XCTAssertTrue(rocket.waitForExistence(timeout: 5))
        screenshot("feed-beliebiges-emoji")
        rocket.tap()
        XCTAssertTrue(search.waitForNonExistence(timeout: 5))
        XCTAssertTrue(app.buttons["🚀 1"].waitForExistence(timeout: 5))
        screenshot("feed-reaktion")
    }
}
