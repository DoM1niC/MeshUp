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
                                "-appearance.theme", prefix == "dunkel" ? "2" : "1", "-MeshUpNode", "127.0.0.1:9", "-MeshUpAllowLocalNodes", "YES"]
        app.launch()
    }

    private func back() { app.navigationBars.buttons.element(boundBy: 0).tap() }

    private func open(_ chat: String) -> Bool {
        let row = app.descendants(matching: .any).matching(identifier: "chats.row").matching(NSPredicate(format: "label CONTAINS %@", chat)).firstMatch
        return tap(row, chat) && app.textViews["chat.input"].waitForExistence(timeout: 8)
    }

    func testLight() { tour(dark: false) }
    func testDark() { tour(dark: true) }
    func testMoreLight() { more(dark: false) }
    func testMoreDark() { more(dark: true) }

    /// Der Verlauf rollt, egal wo der Finger ansetzt; der Pfeil nach unten steht nur da, solange man weiter oben liest, und bringt zurück.
    func testScrolling() {
        begin(dark: false)
        let arrow = app.buttons["chat.scrollDown"]
        for (chat, starts) in [("Anna Lindner", [0.3, 0.45, 0.55, 0.65, 0.8]), ("Wanderfreunde", [0.35, 0.5, 0.65])] {
            guard open(chat) else { return }
            sleep(2)
            XCTAssertFalse(arrow.exists, "\(chat): Pfeil gleich nach dem Öffnen")
            for (i, y) in starts.enumerated() {
                let from = app.coordinate(withNormalizedOffset: CGVector(dx: i % 2 == 0 ? 0.3 : 0.7, dy: y))
                from.press(forDuration: 0.02, thenDragTo: from.withOffset(CGVector(dx: 0, dy: 260)), withVelocity: .fast, thenHoldForDuration: 0)
                XCTAssertTrue(arrow.waitForExistence(timeout: 3), "\(chat): ab \(y) rollt nichts")
                if arrow.exists { arrow.tap() }
                XCTAssertTrue(arrow.waitForNonExistence(timeout: 4), "\(chat): Pfeil bleibt nach dem Antippen")
            }
            back()
        }
    }

    private func tour(dark: Bool) {
        begin(dark: dark)
        chat()
        cards()
        group()
        tabs()
        settings()
    }

    /// Was der erste Rundgang nicht zeigt: Dateien, Umfrage, Thread, Weiterleiten, Status, Feed, Notruf, Live-Karte, weitere Einstellungen.
    private func more(dark: Bool) {
        begin(dark: dark)
        files()
        liveMap()
        listMenus()
        updates()
        moreSettings()
    }

    private func begin(dark: Bool) {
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
    }

    private func any(_ format: String) -> XCUIElement { app.descendants(matching: .any).matching(NSPredicate(format: format)).firstMatch }

    /// Blatt schließen, wie es gerade heißt.
    private func close() {
        for label in ["Fertig", "Abbrechen", "Schließen"] {
            let b = app.buttons[label].firstMatch
            if b.exists && b.isHittable {
                b.tap()
                sleep(1)
                return
            }
        }
        app.swipeDown(velocity: .fast)
        sleep(1)
    }

    private func files() {
        guard open("Emre") else { return }
        sleep(2)
        shot("50-dateien-unten")
        if element("poll.votes").exists {
            element("poll.votes").tap()
            sleep(1)
            shot("51-stimmen")
            close()
        }
        app.swipeDown()
        sleep(1)
        shot("52-dateien-oben")
        if tap(element("thread.summary"), "Thread") {
            sleep(2)
            shot("53-thread")
            back()
            sleep(1)
        }
        let text = any("label BEGINSWITH 'Wollen wir'")
        if text.waitForExistence(timeout: 3) {
            text.press(forDuration: 1.2)
            sleep(1)
            if tap(app.buttons["Weiterleiten"].firstMatch, "Weiterleiten") {
                sleep(2)
                shot("54-weiterleiten")
                close()
            }
        }
        back()
        sleep(1)
    }

    private func liveMap() {
        guard tap(element("chats.liveMap"), "Live-Karte") else { return }
        sleep(4)
        shot("55-live-karte")
        tap(element("livemap.done"), "Fertig (Karte)")
        sleep(1)
    }

    private func listMenus() {
        if tap(element("chats.more"), "Mehr") {
            sleep(1)
            shot("56-listenmenue")
            if tap(app.buttons["Markierte Nachrichten"].firstMatch, "Markierte") {
                sleep(1)
                shot("57-markierte")
                close()
            }
        }
        if tap(element("chats.sos"), "Notruf") {
            sleep(1)
            shot("58-notruf")
            close()
        }
        let search = app.searchFields.firstMatch
        if tap(search, "Suche") {
            search.typeText("Hütte")
            sleep(2)
            shot("59-suche")
            for label in ["Abbrechen", "Schließen", "Cancel"] where app.buttons[label].firstMatch.exists {
                app.buttons[label].firstMatch.tap()
                break
            }
            sleep(1)
        }
    }

    private func updates() {
        app.tabBars.buttons["Aktuelles"].tap()
        sleep(1)
        if tap(element("status.mine"), "Mein Status") {
            sleep(2)
            shot("60-statusbetrachter")
            if element("story.close").exists { element("story.close").tap() } else { app.swipeDown(velocity: .fast) }
            sleep(1)
        }
        if tap(element("status.newText"), "Textstatus") {
            sleep(2)
            shot("61-textstatus")
            if element("story.editor.close").exists { element("story.editor.close").tap() } else { close() }
            sleep(1)
        }
        let section = app.segmentedControls["updates.section"]
        guard section.waitForExistence(timeout: 5) else { return XCTFail("Status | Feed") }
        section.buttons.element(boundBy: 1).tap()
        sleep(2)
        shot("62-feed")
        app.swipeUp()
        sleep(1)
        shot("63-feed-unten")
        app.swipeDown()
        if tap(element("feed.compose"), "Neuer Beitrag") {
            sleep(1)
            shot("64-feed-neu")
            close()
        }
        if tap(element("feed.settings"), "Feed-Einstellungen") {
            sleep(1)
            shot("65-feed-einstellungen")
            back()
            sleep(1)
        }
        app.tabBars.buttons["Chats"].tap()
        sleep(1)
    }

    private func moreSettings() {
        guard tap(app.buttons["chats.settings"], "Einstellungen"), app.navigationBars["Einstellungen"].waitForExistence(timeout: 5) else { return }
        for (i, page) in [("settings.profile", "profil"), ("settings.account", "konto"), ("settings.devices", "geraete"), ("settings.storage", "speicher")].enumerated() {
            let row = app.buttons[page.0].firstMatch
            for _ in 0..<4 where !(row.exists && row.isHittable) { app.swipeUp() }
            guard row.exists else {
                XCTFail(page.0)
                continue
            }
            row.tap()
            sleep(1)
            shot("7\(i)-\(page.1)")
            if page.0 == "settings.storage" {
                app.swipeUp()
                sleep(1)
                shot("75-speicher-unten")
            }
            back()
            sleep(1)
        }
    }

    private func chat() {
        guard open("Anna Lindner") else { return }
        sleep(2)
        shot("02-chat-unten")
        // Der Pfeil nach unten nur, solange man weiter oben liest.
        XCTAssertFalse(app.buttons["chat.scrollDown"].exists, "Pfeil nach unten, obwohl der Verlauf unten steht")
        app.swipeDown()
        sleep(1)
        XCTAssertTrue(app.buttons["chat.scrollDown"].exists, "Pfeil nach unten fehlt")
        // Mit Schwung ist das Album schon vorbei: langsam zurück, bis es zu sehen ist.
        let album = app.descendants(matching: .any).matching(identifier: "message.album.tile").element(boundBy: 1)
        for _ in 0..<4 where !(album.exists && album.isHittable) { app.swipeUp(velocity: .slow); sleep(1) }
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
        // In der Reihenfolge der Liste – so muss der Test nur nach unten blättern.
        let pages = [("settings.privacy", "datenschutz"), ("settings.chats", "chats"), ("settings.appearance", "darstellung"),
                     ("settings.notifications", "benachrichtigungen"), ("settings.connections", "verbindungen"), ("settings.storage", "speicher")]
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
        }
    }
}
