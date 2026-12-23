import XCTest

/// Oberfläche im Simulator: Einrichtung, eigene Kontaktkarte – und mit einem lokalen Mesh-Node samt Gegenstelle
/// (ios/tools/demo-peer.js) ein echter Chat: Kontakt per Einladungslink, Begrüßung empfangen, Nachricht senden, Antwort.
///
/// Node und Link kommen über die Umgebung (xcodebuild reicht TEST_RUNNER_-Variablen ohne Vorsilbe weiter):
///   TEST_RUNNER_MESHUP_DEMO_NODE=127.0.0.1:47499 TEST_RUNNER_MESHUP_DEMO_LINK='meshup://add?…' \
///   TEST_RUNNER_MESHUP_SCREENSHOT_DIR=/tmp/… xcodebuild test …
@MainActor
final class MeshUpUITests: XCTestCase {
    private var env: [String: String] { ProcessInfo.processInfo.environment }

    private func launch(node: String? = nil) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-MeshUpResetForTesting", "YES", "-AppleLanguages", "(de)", "-AppleLocale", "de_DE"]
        if let node {
            app.launchArguments += ["-MeshUpNode", node, "-MeshUpAllowLocalNodes", "YES"]
        } else {
            // Ohne Demo-Node: eine Adresse, die sicher nicht antwortet – nie der öffentliche Node.
            app.launchArguments += ["-MeshUpNode", "127.0.0.1:9", "-MeshUpAllowLocalNodes", "YES"]
        }
        app.launch()
        return app
    }

    private func onboard(_ app: XCUIApplication, name: String) {
        // Nach der Einrichtung fragt die App nach Benachrichtigungen (System-Dialog).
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
        app.tap()
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for label in ["Erlauben", "Allow"] where springboard.buttons[label].waitForExistence(timeout: 1) {
            springboard.buttons[label].tap()
        }
    }

    /// Kontextmenü einer Blase öffnen (langes Drücken); notfalls ein zweites Mal.
    private func openMenu(on element: XCUIElement, until item: XCUIElement) {
        for _ in 0..<3 {
            element.press(forDuration: 1.2)
            if item.waitForExistence(timeout: 3) { return }
        }
        XCTFail("Kontextmenü ging nicht auf")
    }

    private func screenshot(_ name: String) {
        let shot = XCUIScreen.main.screenshot()
        let attachment = XCTAttachment(screenshot: shot)
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
        if let dir = env["MESHUP_SCREENSHOT_DIR"] {
            try? shot.pngRepresentation.write(to: URL(fileURLWithPath: dir).appendingPathComponent("\(name).png"))
        }
    }

    func testOnboardingShowsOwnContactCard() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")
        XCTAssertTrue(app.staticTexts["Noch keine Chats"].exists)
        app.newChat("chats.myCode")
        XCTAssertTrue(app.images["QR-Code deiner Kontaktkarte"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Dominic"].exists)
        screenshot("kontaktkarte")
    }

    /// Konto und Daten: „Backup wiederherstellen“ in der Einrichtung, dann Chat-Backup, Kontakte finden, Verknüpfte Geräte,
    /// Datenschutz und Speicher in den Einstellungen.
    func testAccountAndDataScreens() throws {
        continueAfterFailure = false
        let app = launch()
        XCTAssertTrue(app.buttons["onboarding.restore"].waitForExistence(timeout: 10))
        app.buttons["onboarding.restore"].tap()
        XCTAssertTrue(app.navigationBars["Backup wiederherstellen"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["restore.pick"].exists)
        screenshot("backup-wiederherstellen")
        app.navigationBars["Backup wiederherstellen"].buttons["Abbrechen"].tap()
        onboard(app, name: "Dominic")
        // Im iOS-27-Simulator kommt ein einfaches Tippen auf das Zahnrad links in der Glas-Leiste oft nicht an (rechts „Kontakt
        // hinzufügen“ geht); kurzes Drücken öffnet die Einstellungen. Nacheinander: tippen, drücken, an die Bildschirmstelle tippen.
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
        guard settings.exists else {
            throw XCTSkip("Einstellungen lassen sich in diesem Simulator nicht über das Zahnrad öffnen")
        }
        screenshot("Einstellungen")
        func check(_ row: String, _ title: String, _ element: String = "") {
            app.openSettingsPage(row, title: title)
            if !element.isEmpty { XCTAssertTrue(app.descendants(matching: .any)[element].waitForExistence(timeout: 5), element) }
            screenshot(title)
            app.leaveSettingsPage(title)
        }
        app.openSettingsPage("settings.account", title: "Konto")
        XCTAssertTrue(app.buttons["settings.shortId"].exists)
        screenshot("Konto")
        check("settings.discovery", "Kontakte finden", "discovery.discoverable")
        check("settings.transfer", "Konto übertragen", "transfer.export")
        check("settings.account.myCode", "Mein QR-Code", "add.shortId")
        app.leaveSettingsPage("Konto")
        app.openSettingsPage("settings.chats", title: "Chats")
        check("settings.backup", "Chat-Backup", "backup.setPassword")
        app.leaveSettingsPage("Chats")
        check("settings.devices", "Verknüpfte Geräte")
        check("settings.privacy", "Datenschutz")
        check("settings.connections", "Verbindungen", "settings.nodes")
        check("settings.storage", "Speicher verwalten")
        check("settings.help", "Hilfe", "help.version")
    }

    /// Gegen die echte Android-App im Emulator (gesteuert von ios/tools/android-ui-interop.js): eigenen Schlüssel für die
    /// Gegenseite ablegen, Android per Einladungslink hinzufügen, Begrüßung empfangen, antworten, warten bis „gelesen“.
    func testChatWithAndroid() throws {
        guard let node = env["MESHUP_ANDROID_NODE"], let alias = env["MESHUP_ANDROID_ALIAS"], let link = env["MESHUP_ANDROID_LINK"],
              let dir = env["MESHUP_SCREENSHOT_DIR"] else {
            throw XCTSkip("Kein Android-Emulator angegeben")
        }
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-MeshUpResetForTesting", "YES", "-AppleLanguages", "(de)", "-AppleLocale", "de_DE",
                               "-MeshUpNode", node, "-MeshUpNodeAlias", alias]
        app.launch()
        addUIInterruptionMonitor(withDescription: "Kamera") { alert in
            for label in ["Erlauben", "OK", "Allow"] where alert.buttons[label].exists {
                alert.buttons[label].tap()
                return true
            }
            return false
        }
        onboard(app, name: "iPhone")
        // Eigenen Schlüssel für die Gegenseite ablegen (sie nimmt uns damit als Kontakt auf).
        app.buttons["chats.settings"].tap()
        XCTAssertTrue(app.buttons["settings.profile"].waitForExistence(timeout: 5))
        app.openSettingsPage("settings.account", title: "Konto")
        let keyText = app.descendants(matching: .any)["settings.key"]
        for _ in 0..<4 where !keyText.waitForExistence(timeout: 2) { app.swipeUp() }
        let key = keyText.label.replacingOccurrences(of: " ", with: "")
        XCTAssertEqual(key.count, 64)
        try key.write(toFile: dir + "/ios-key.txt", atomically: true, encoding: .utf8)
        app.leaveSettingsPage("Konto")
        app.buttons["Fertig"].tap()

        app.newChat("chats.add")
        app.segmentedControls["add.mode"].buttons["Scannen"].tap()
        let field = app.textFields["add.link"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        app.tap()
        field.tap()
        field.typeText(link)
        app.buttons["add.check"].tap()
        let confirm = app.buttons["add.confirm"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 5))
        confirm.tap()

        let greeting = app.staticTexts.containing(NSPredicate(format: "label BEGINSWITH %@", "Hallo vom Android-Emulator")).firstMatch
        XCTAssertTrue(greeting.waitForExistence(timeout: 90), "Begrüßung von Android kam nicht")
        let input = app.textViews["chat.input"]
        input.tap()
        input.typeText("Hallo Android, hier ist das iPhone!")
        app.buttons["chat.send"].tap()
        XCTAssertTrue(app.images["gelesen"].firstMatch.waitForExistence(timeout: 90) || app.otherElements["gelesen"].firstMatch.exists, "nicht gelesen")
        sleep(2)
        screenshot("ios-chat-mit-android")
        app.navigationBars.buttons.firstMatch.tap()
        sleep(1)
        screenshot("ios-chatliste-mit-android")
    }

    func testChatWithDemoPeer() throws {
        guard let node = env["MESHUP_DEMO_NODE"], let link = env["MESHUP_DEMO_LINK"] else {
            throw XCTSkip("Kein Demo-Node (ios/tools/demo-peer.js) angegeben")
        }
        continueAfterFailure = false
        let app = launch(node: node)
        addUIInterruptionMonitor(withDescription: "Kamera") { alert in
            for label in ["Erlauben", "OK", "Allow", "Nicht erlauben", "Don’t Allow"] where alert.buttons[label].exists {
                alert.buttons[label].tap()
                return true
            }
            return false
        }
        onboard(app, name: "Dominic")
        app.newChat("chats.add")
        app.segmentedControls["add.mode"].buttons["Scannen"].tap()
        let field = app.textFields["add.link"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        app.tap()
        field.tap()
        field.typeText(link)
        app.buttons["add.check"].tap()
        let confirm = app.buttons["add.confirm"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 5))
        confirm.tap()

        // Die Gegenstelle begrüßt jeden neuen Kontakt, sobald der Tunnel über den Node steht.
        let greeting = app.staticTexts.containing(NSPredicate(format: "label BEGINSWITH %@", "Hallo Dominic")).firstMatch
        XCTAssertTrue(greeting.waitForExistence(timeout: 30), "Begrüßung kam nicht")
        let input = app.textViews["chat.input"]
        XCTAssertTrue(input.waitForExistence(timeout: 5))
        input.tap()
        input.typeText("Hallo Anna, hier schreibt MeshUp auf dem iPhone!")
        app.buttons["chat.send"].tap()
        let reply = app.staticTexts.containing(NSPredicate(format: "label BEGINSWITH %@", "Angekommen und gelesen")).firstMatch
        XCTAssertTrue(reply.waitForExistence(timeout: 30), "Antwort kam nicht")
        XCTAssertTrue(app.images["gelesen"].firstMatch.waitForExistence(timeout: 10) || app.otherElements["gelesen"].firstMatch.exists)
        // Phase 1: reagieren, antworten, Umfrage.
        openMenu(on: greeting, until: app.buttons["Antworten"])
        let thumbs = app.buttons.matching(NSPredicate(format: "label == %@ OR identifier == %@", "👍", "👍")).firstMatch
        XCTAssertTrue(thumbs.waitForExistence(timeout: 5), "Reaktionen im Menü fehlen")
        thumbs.tap()
        XCTAssertTrue(app.descendants(matching: .any)["message.reactions"].waitForExistence(timeout: 5), "Reaktion fehlt")
        openMenu(on: greeting, until: app.buttons["Antworten"])
        app.buttons["Antworten"].tap()
        input.tap()
        input.typeText("Das ist eine Antwort")
        app.buttons["chat.send"].tap()
        XCTAssertTrue(app.staticTexts["Das ist eine Antwort"].waitForExistence(timeout: 5))
        app.buttons["chat.attach"].tap()
        app.buttons["Umfrage"].tap()
        let question = app.textFields["Frage"]
        XCTAssertTrue(question.waitForExistence(timeout: 5))
        question.tap()
        question.typeText("Kaffee oder Tee?")
        app.textFields["Antwort 1"].tap()
        app.textFields["Antwort 1"].typeText("Kaffee")
        app.textFields["Antwort 2"].tap()
        app.textFields["Antwort 2"].typeText("Tee")
        app.navigationBars["Umfrage"].buttons["Senden"].tap()
        XCTAssertTrue(app.staticTexts["Kaffee oder Tee?"].waitForExistence(timeout: 5))
        let tea = app.descendants(matching: .any)["poll.option.1"]
        XCTAssertTrue(tea.waitForExistence(timeout: 5))
        tea.tap()
        XCTAssertTrue(tea.waitForExistence(timeout: 2))
        sleep(2)
        screenshot("chat")
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(app.navigationBars["Chats"].waitForExistence(timeout: 5))
        sleep(1)
        screenshot("chatliste")
    }
}
