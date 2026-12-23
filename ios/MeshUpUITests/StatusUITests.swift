import XCTest

/// Status (ohne Gegenstelle): Textstatus mit Erwähnung, Foto-Editor mit Text samt Hervorhebung, Emoji und Bildunterschrift mit
/// Erwähnung, Collage aus drei Fotos und Videostatus mit eingebranntem Text. Fotos und Video erzeugt die Debug-App selbst
/// (`-MeshUpStatusTestPhotos N`, `-MeshUpStatusTestVideo YES`, Status/StatusTestHooks.swift) – Mediathek und Kamera lassen sich
/// im Simulator nicht verlässlich bedienen.
@MainActor
final class StatusUITests: XCTestCase {
    private func launch(_ extra: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        // Eine Adresse, die sicher nicht antwortet – nie der öffentliche Node.
        app.launchArguments = ["-MeshUpResetForTesting", "YES", "-AppleLanguages", "(de)", "-AppleLocale", "de_DE",
                               "-MeshUpNode", "127.0.0.1:9", "-MeshUpAllowLocalNodes", "YES"] + extra
        app.launch()
        return app
    }

    private func onboard(_ app: XCUIApplication, name: String) {
        addUIInterruptionMonitor(withDescription: "Abfragen") { alert in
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
        for label in ["Erlauben", "Allow"] where springboard.buttons[label].waitForExistence(timeout: 4) {
            springboard.buttons[label].tap()
        }
    }

    /// Kontakt über seinen Link (32 Bytes Schlüssel), danach zurück in die Chatliste.
    private func addContact(_ app: XCUIApplication, name: String, keyByte: UInt8) {
        let key = Data((0..<32).map { keyByte &+ UInt8($0) }).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        app.newChat("chats.add")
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
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(app.navigationBars["Chats"].waitForExistence(timeout: 5))
    }

    private func openStatus(_ app: XCUIApplication) {
        app.tabBars.buttons["Aktuelles"].tap()
        let section = app.segmentedControls["updates.section"]
        XCTAssertTrue(section.waitForExistence(timeout: 5))
        section.buttons["Status"].tap()
        XCTAssertTrue(app.buttons["status.mine"].waitForExistence(timeout: 5))
    }

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: id).firstMatch
    }

    private func waitFor(_ format: String, _ args: CVarArg..., on element: XCUIElement, timeout: TimeInterval = 5) {
        expectation(for: NSPredicate(format: format, argumentArray: args), evaluatedWith: element)
        waitForExpectations(timeout: timeout)
    }

    /// „@An“ im Feld schlägt Anna vor; danach steht „@Anna “ im Text.
    private func mention(_ app: XCUIApplication, in field: XCUIElement, prefix: String) {
        field.typeText("\(prefix)@An")
        let anna = app.buttons["story.mention.suggestion"]
        XCTAssertTrue(anna.waitForExistence(timeout: 5), "keine Vorschläge nach „@An“")
        anna.tap()
        waitFor("value == %@", "\(prefix)@Anna ", on: field)
    }

    /// Nach dem Senden zurück in der Liste: der eigene Status öffnet den Viewer.
    private func openMine(_ app: XCUIApplication, timeout: TimeInterval = 30) {
        let mine = app.buttons["status.mine"]
        XCTAssertTrue(mine.waitForExistence(timeout: timeout))
        waitFor("label CONTAINS %@", "Mein Status", on: mine, timeout: timeout)
        // Ein Video wird erst im Hintergrund umgewandelt („Wird gesendet … 40 %“).
        waitFor("NOT (label CONTAINS %@)", "Wird gesendet", on: mine, timeout: timeout)
        waitFor("NOT (label CONTAINS %@)", "Tippen, um", on: mine, timeout: timeout)
        mine.tap()
        XCTAssertTrue(app.buttons["story.close"].waitForExistence(timeout: 10), "Viewer ging nicht auf")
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

    /// Textstatus mit Erwähnung: „@An“ schlägt Anna vor, im Viewer steht „@Anna“ im Text.
    func testTextStatusWithMention() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")
        addContact(app, name: "Anna", keyByte: 0x21)
        openStatus(app)

        app.buttons["status.newText"].tap()
        let text = app.textViews["story.composer.text"]
        XCTAssertTrue(text.waitForExistence(timeout: 5))
        mention(app, in: text, prefix: "Hallo ")
        text.typeText("schau mal")
        screenshot("status-text-erwaehnung")
        app.buttons["story.composer.send"].tap()

        openMine(app)
        let shown = app.descendants(matching: .any).containing(NSPredicate(format: "label CONTAINS %@", "Hallo @Anna schau mal")).firstMatch
        XCTAssertTrue(shown.waitForExistence(timeout: 5), "Text mit Erwähnung fehlt im Viewer")
        screenshot("status-text-viewer")
        app.buttons["story.close"].tap()
    }

    /// Foto im Editor: Text mit Hervorhebung (Umrandung → Hintergrund, Deckkraft), Emoji aus der Suche, verschieben, eine
    /// Bildunterschrift mit Erwähnung – gesendet steht die Unterschrift mit „@Anna“ im Viewer.
    func testPhotoEditorLayersAndCaption() {
        continueAfterFailure = false
        let app = launch(["-MeshUpStatusTestPhotos", "1"])
        onboard(app, name: "Dominic")
        addContact(app, name: "Anna", keyByte: 0x31)
        openStatus(app)

        app.buttons["status.testPhotos"].tap()
        let send = app.buttons["story.editor.send"]
        XCTAssertTrue(send.waitForExistence(timeout: 10), "Editor ging nicht auf")

        // Text mit Hervorhebung.
        app.buttons["story.editor.text"].tap()
        let input = app.textViews["story.text.input"]
        XCTAssertTrue(input.waitForExistence(timeout: 5))
        input.typeText("Sommer am See")
        let highlight = app.buttons["story.text.highlight"]
        XCTAssertEqual(highlight.value as? String, "Keine")
        highlight.tap()
        waitFor("value == %@", "Umrandung", on: highlight)
        let weight = app.buttons["story.text.weight"]
        XCTAssertTrue(weight.waitForExistence(timeout: 3), "Stärke fehlt bei der Umrandung")
        weight.tap()
        waitFor("value == %@", "Dick", on: weight)
        highlight.tap()
        waitFor("value == %@", "Hintergrund", on: highlight)
        XCTAssertFalse(weight.exists, "Stärke gibt es nur bei der Umrandung")
        let opacity = app.sliders["story.text.opacity"]
        XCTAssertTrue(opacity.waitForExistence(timeout: 3))
        opacity.adjust(toNormalizedSliderPosition: 0.4)
        screenshot("editor-text-hervorhebung")
        app.buttons["story.text.done"].tap()
        let textLayer = element(app, "story.layer.text")
        XCTAssertTrue(textLayer.waitForExistence(timeout: 5), "Textebene fehlt")
        XCTAssertEqual(textLayer.label, "Sommer am See")

        // Emoji aus der Suche.
        app.buttons["story.editor.emoji"].tap()
        let search = app.textFields["story.emoji.search"]
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.tap()
        search.typeText("Sonne")
        let emoji = app.buttons.matching(identifier: "story.emoji").firstMatch
        XCTAssertTrue(emoji.waitForExistence(timeout: 5), "keine Emojis zu „Sonne“")
        emoji.tap()
        let emojiLayer = element(app, "story.layer.emoji")
        XCTAssertTrue(emojiLayer.waitForExistence(timeout: 5), "Emoji-Ebene fehlt")

        // Emoji nach oben links ziehen.
        let before = emojiLayer.frame
        emojiLayer.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            .press(forDuration: 0.2, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.3)))
        sleep(1)
        let after = emojiLayer.frame
        XCTAssertLessThan(after.midY, before.midY - 50, "Emoji ließ sich nicht verschieben")
        screenshot("editor-ebenen")

        // Bildunterschrift mit Erwähnung.
        let caption = app.textViews["story.editor.caption"]
        XCTAssertTrue(caption.exists)
        caption.tap()
        mention(app, in: caption, prefix: "Mit ")
        send.tap()

        openMine(app)
        let shown = element(app, "story.caption")
        XCTAssertTrue(shown.waitForExistence(timeout: 5), "Bildunterschrift fehlt im Viewer")
        XCTAssertTrue(shown.label.contains("Mit @Anna"), "Unterschrift: \(shown.label)")
        screenshot("editor-foto-viewer")
        app.buttons["story.close"].tap()
    }

    /// Collage aus drei Fotos: anderes Layout wählen, „Fertig“ öffnet den Editor, gesendet ist der Status da.
    func testCollage() {
        continueAfterFailure = false
        let app = launch(["-MeshUpStatusTestPhotos", "3"])
        onboard(app, name: "Dominic")
        openStatus(app)

        app.buttons["status.testPhotos"].tap()
        let done = app.buttons["story.collage.done"]
        XCTAssertTrue(done.waitForExistence(timeout: 10), "Collage ging nicht auf")
        let layouts = app.buttons.matching(identifier: "story.collage.layout")
        expectation(for: NSPredicate(format: "count >= 2"), evaluatedWith: layouts)
        waitForExpectations(timeout: 10)
        let second = layouts.element(boundBy: 1)
        XCTAssertEqual(second.label, "Layout 2 von \(layouts.count)")
        second.tap()
        waitFor("selected == true", on: second)
        screenshot("collage-layout")
        done.tap()

        let send = app.buttons["story.editor.send"]
        XCTAssertTrue(send.waitForExistence(timeout: 15), "Editor nach der Collage fehlt")
        screenshot("collage-editor")
        send.tap()
        openMine(app)
        screenshot("collage-viewer")
        app.buttons["story.close"].tap()
    }

    /// Videostatus: Text auf das (hochkant gedrehte) Video, gesendet wird er eingebrannt – das Bild im Viewer zeigt, ob
    /// Video und Text aufrecht sind (oben rot, links blau).
    func testVideoWithTextOverlay() {
        continueAfterFailure = false
        let app = launch(["-MeshUpStatusTestVideo", "YES"])
        onboard(app, name: "Dominic")
        openStatus(app)

        app.buttons["status.testVideo"].tap()
        let send = app.buttons["story.editor.send"]
        // Der Simulator kodiert das Testvideo langsam.
        XCTAssertTrue(send.waitForExistence(timeout: 90), "Editor ging nicht auf")
        XCTAssertTrue(app.buttons["story.editor.trim"].exists, "Zuschneiden fehlt beim Video")
        app.buttons["story.editor.text"].tap()
        let input = app.textViews["story.text.input"]
        XCTAssertTrue(input.waitForExistence(timeout: 5))
        input.typeText("Oben steht rot")
        app.buttons["story.text.highlight"].tap()
        app.buttons["story.text.done"].tap()
        XCTAssertTrue(element(app, "story.layer.text").waitForExistence(timeout: 5))
        screenshot("video-editor")
        send.tap()

        // Einbrennen und Umwandeln dauern im Simulator.
        openMine(app, timeout: 180)
        // Gleich fotografieren: das Testvideo ist nach zwei Sekunden zu Ende, dann schließt der Betrachter selbst.
        screenshot("video-viewer")
        let close = app.buttons["story.close"]
        if close.exists { close.tap() }
        XCTAssertTrue(app.buttons["status.mine"].waitForExistence(timeout: 10))
    }
}
