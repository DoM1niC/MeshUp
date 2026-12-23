import XCTest

/// Rundgang durch die wichtigsten Bildschirme mit Beispielchats (Chats/SampleChats.swift), hell und dunkel, für Bilder der Oberfläche.
/// Prüft nur, dass die Bildschirme aufgehen; läuft ohne Gegenstelle.
@MainActor
final class TourUITests: XCTestCase {
    private var app: XCUIApplication!
    private var prefix = "hell"

    override func tearDown() async throws { XCUIDevice.shared.appearance = .light }

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        a.name = "\(prefix)-\(name)"
        a.lifetime = .keepAlways
        add(a)
    }

    private func element(_ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    /// Antippen, wenn es da ist; sonst nur vermerken – der Rundgang geht weiter.
    @discardableResult
    private func tap(_ e: XCUIElement, _ what: String) -> Bool {
        guard e.waitForExistence(timeout: 4) else {
            XCTFail("fehlt: \(what)")
            return false
        }
        if e.isHittable { e.tap() } else { e.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap() }
        return true
    }

    private func launch(reset: Bool) {
        app = XCUIApplication()
        app.launchArguments = (reset ? ["-MeshUpResetForTesting", "YES"] : []) + ["-MeshUpSampleChats", "YES", "-AppleLanguages", "(de)", "-AppleLocale", "de_DE",
                                "-MeshUpNode", "127.0.0.1:9", "-MeshUpAllowLocalNodes", "YES"]
        app.launch()
    }

    private func back() { app.navigationBars.buttons.element(boundBy: 0).tap() }

    private func open(_ chat: String) -> Bool {
        let row = app.descendants(matching: .any).matching(identifier: "chats.row").matching(NSPredicate(format: "label CONTAINS %@", chat)).firstMatch
        return tap(row, chat) && app.textViews["chat.input"].waitForExistence(timeout: 8)
    }

    func testLight() { tour(dark: false) }
    func testDark() { tour(dark: true) }

    private func tour(dark: Bool) {
        XCUIDevice.shared.appearance = dark ? .dark : .light
        prefix = dark ? "dunkel" : "hell"
        launch(reset: true)
        let name = app.textFields["onboarding.name"]
        XCTAssertTrue(name.waitForExistence(timeout: 15))
        shot("00-einrichtung")
        name.tap()
        name.typeText("Dominic")
        app.buttons["onboarding.start"].tap()
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for label in ["Erlauben", "Allow"] where springboard.buttons[label].waitForExistence(timeout: 4) { springboard.buttons[label].tap() }
        XCTAssertTrue(app.navigationBars["Chats"].waitForExistence(timeout: 10))
        if element("discovery.later").waitForExistence(timeout: 2) { element("discovery.later").tap() }
        sleep(4)
        shot("01-chats")
        chat()
        cards()
        group()
        tabs()
        settings()
    }

    private func chat() {
        guard open("Anna Lindner") else { return }
        sleep(2)
        shot("02-chat-unten")
        app.swipeDown()
        sleep(1)
        shot("03-chat-mitte")
        let tile = app.descendants(matching: .any).matching(identifier: "message.album.tile").element(boundBy: 1)
        sleep(1)
        if tap(tile, "Album-Kachel") {
            sleep(2)
            // Rollte der Verlauf beim Antippen noch, hielt der erste Tipp ihn nur an.
            if !app.buttons["Schließen"].firstMatch.exists { tile.tap(); sleep(2) }
            shot("04-grossansicht")
            app.swipeLeft()
            sleep(1)
            shot("05-grossansicht-weiter")
            tap(app.buttons["Schließen"].firstMatch, "Schließen")
            sleep(1)
        }
        app.swipeDown()
        app.swipeDown()
        sleep(1)
        shot("06-chat-oben")
        let text = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Traumhaft'")).firstMatch
        if text.exists {
            text.press(forDuration: 1.2)
            sleep(1)
            shot("07-menue")
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.02, dy: 0.5)).tap()
            sleep(1)
        }
        if tap(element("chat.attach"), "Anhängen") {
            sleep(1)
            shot("08-anhaengen")
            app.swipeDown(velocity: .fast)
            if !element("chat.input").isHittable { app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.1)).tap() }
            sleep(1)
        }
        if tap(element("chat.emoji"), "Emoji-Fach") {
            sleep(1)
            shot("09-emoji")
            element("chat.emoji").tap()
            sleep(1)
            shot("10-tastatur")
        }
        if tap(element("chat.info"), "Kontaktinfo") {
            sleep(1)
            shot("11-kontaktinfo")
            app.swipeUp()
            sleep(1)
            shot("12-kontaktinfo-unten")
            tap(app.buttons["Fertig"].firstMatch, "Fertig")
        }
        sleep(1)
        back()
    }

    private func cards() {
        guard open("Clara Weiß") else { return }
        sleep(2)
        shot("15-standort")
        app.swipeDown()
        sleep(1)
        shot("16-karten")
        app.swipeDown()
        sleep(1)
        shot("17-karten-oben")
        let event = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS 'Hüttenabend'")).firstMatch
        if tap(event, "Termin") {
            sleep(1)
            shot("18-termin")
            tap(app.buttons["Fertig"].firstMatch, "Fertig")
            sleep(1)
        }
        let person = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS 'Jonas Keller'")).firstMatch
        if tap(person, "Visitenkarte") {
            sleep(1)
            shot("19-visitenkarte")
            tap(app.buttons["Fertig"].firstMatch, "Fertig")
            sleep(1)
        }
        back()
    }

    private func group() {
        guard open("Wanderfreunde") else { return }
        sleep(2)
        shot("20-gruppe")
        if tap(element("chat.groupInfo"), "Gruppeninfo") {
            sleep(1)
            shot("21-gruppeninfo")
            app.swipeUp()
            sleep(1)
            shot("22-gruppeninfo-unten")
            tap(app.buttons["Fertig"].firstMatch, "Fertig")
        }
        sleep(1)
        back()
    }

    private func tabs() {
        for (i, tab) in ["Aktuelles", "Communitys", "Anrufe", "In der Nähe"].enumerated() {
            let button = app.tabBars.buttons[tab]
            guard button.waitForExistence(timeout: 3) else {
                XCTFail("Reiter \(tab)")
                continue
            }
            button.tap()
            sleep(1)
            shot("3\(i)-\(tab)")
        }
        app.tabBars.buttons["Chats"].tap()
        if tap(app.buttons["chats.new"], "Neuer Chat") {
            sleep(1)
            shot("35-neuer-chat")
            tap(app.buttons["Abbrechen"].firstMatch, "Abbrechen")
        }
    }

    private func settings() {
        guard tap(app.buttons["chats.settings"], "Einstellungen"), app.navigationBars["Einstellungen"].waitForExistence(timeout: 5) else { return }
        sleep(1)
        shot("40-einstellungen")
        let pages = [("settings.notifications", "benachrichtigungen"), ("settings.appearance", "darstellung"), ("settings.privacy", "datenschutz"),
                     ("settings.storage", "speicher"), ("settings.chats", "chats")]
        for (i, page) in pages.enumerated() {
            let row = app.buttons[page.0]
            for _ in 0..<4 where !(row.exists && row.isHittable) { app.swipeUp() }
            guard row.exists else {
                XCTFail(page.0)
                continue
            }
            row.tap()
            sleep(1)
            shot("4\(i + 1)-\(page.1)")
            back()
            sleep(1)
            for _ in 0..<2 { app.swipeDown() }
        }
    }
}
