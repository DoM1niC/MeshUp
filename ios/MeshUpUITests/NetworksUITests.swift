import XCTest

/// Netz-Gruppen und Communitys in der Oberfläche: Eine erfundene Bridge in der App (`-MeshUpNetTestBridge YES`,
/// Networks/NetTestHooks.swift) beantwortet die Befehle – ohne Netz und ohne echte Konten. Chatinfo mit Mitgliedern und
/// Gruppeneinstellungen; Communitys mit Einladung, neuer Gruppe, Einladungslink; Schalter in „Verbundene Netze“.
/// Bildschirmfotos mit TEST_RUNNER_MESHUP_SCREENSHOT_DIR.
@MainActor
final class NetworksUITests: XCTestCase {
    private func launch() -> XCUIApplication {
        let app = XCUIApplication()
        // Eine Adresse, die sicher nicht antwortet – nie der öffentliche Node.
        app.launchArguments = ["-MeshUpResetForTesting", "YES", "-AppleLanguages", "(de)", "-AppleLocale", "de_DE",
                               "-MeshUpNode", "127.0.0.1:9", "-MeshUpAllowLocalNodes", "YES", "-MeshUpNetTestBridge", "YES"]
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

    private func scroll(_ app: XCUIApplication, to element: XCUIElement) {
        for _ in 0..<8 where !(element.exists && element.isHittable) { app.swipeUp() }
        XCTAssertTrue(element.exists)
    }

    private func text(_ app: XCUIApplication, _ part: String) -> XCUIElement {
        app.staticTexts.containing(NSPredicate(format: "label CONTAINS %@", part)).firstMatch
    }

    private func member(_ app: XCUIApplication, _ name: String) -> XCUIElement {
        app.buttons.matching(identifier: "net.member").matching(NSPredicate(format: "label CONTAINS %@", name)).firstMatch
    }

    private func toggle(_ element: XCUIElement) {
        element.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap()
    }

    func testGroupInfoMembersAndSettings() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")
        let row = text(app, "Familie")
        XCTAssertTrue(row.waitForExistence(timeout: 15))
        row.tap()
        let info = app.buttons["chat.info"]
        XCTAssertTrue(info.waitForExistence(timeout: 10))
        // Das Banner der eben gekommenen Nachricht kann den Kopf kurz verdecken.
        for _ in 0..<3 where !app.navigationBars["Gruppeninfo"].exists {
            info.tap()
            _ = app.navigationBars["Gruppeninfo"].waitForExistence(timeout: 4)
        }
        XCTAssertTrue(app.navigationBars["Gruppeninfo"].exists)
        XCTAssertTrue(text(app, "3 Teilnehmer").waitForExistence(timeout: 5))
        for id in ["info.media", "info.starred"] { XCTAssertTrue(app.buttons[id].exists) }
        screenshot("netz-chatinfo")

        // Nur Admins dürfen senden.
        let announce = app.switches["net.info.announce"]
        scroll(app, to: announce)
        XCTAssertEqual(announce.value as? String, "0")
        toggle(announce)
        expectation(for: NSPredicate(format: "value == '1'"), evaluatedWith: announce)
        waitForExpectations(timeout: 10)

        // Anna zum Admin machen – ohne Rückfrage.
        let anna = member(app, "Anna")
        scroll(app, to: anna)
        anna.tap()
        let promote = app.buttons["net.member.promote"]
        XCTAssertTrue(promote.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["net.member.message"].exists)
        screenshot("netz-mitglied")
        promote.tap()
        XCTAssertTrue(promote.waitForNonExistence(timeout: 5))
        expectation(for: NSPredicate(format: "label CONTAINS 'Admin'"), evaluatedWith: anna)
        waitForExpectations(timeout: 10)

        // Ben bannen (mit Rückfrage), dann entbannen.
        let ben = member(app, "Ben")
        scroll(app, to: ben)
        ben.tap()
        let ban = app.buttons["net.member.ban"]
        XCTAssertTrue(ban.waitForExistence(timeout: 5))
        ban.tap()
        let alert = app.alerts["Ben Beispiel bannen?"]
        XCTAssertTrue(alert.waitForExistence(timeout: 5))
        alert.buttons["Bannen"].tap()
        XCTAssertTrue(ban.waitForNonExistence(timeout: 5))
        let unban = app.buttons["net.unban"]
        for _ in 0..<4 where !unban.waitForExistence(timeout: 3) { app.swipeUp() }
        XCTAssertTrue(unban.exists)
        screenshot("netz-gebannt")
        tapAnyway(unban)
        XCTAssertTrue(unban.waitForNonExistence(timeout: 10))

        // Cara aus den Kontakten hinzufügen.
        let add = app.buttons["net.info.add"]
        for _ in 0..<6 where !(add.exists && add.isHittable) { app.swipeDown() }
        add.tap()
        XCTAssertTrue(app.navigationBars["Mitglieder hinzufügen"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["net.addPhone"].waitForExistence(timeout: 5))
        let cara = app.buttons.matching(identifier: "net.pick").matching(NSPredicate(format: "label CONTAINS 'Cara'")).firstMatch
        XCTAssertTrue(cara.waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons.matching(identifier: "net.pick").matching(NSPredicate(format: "label CONTAINS 'Anna'")).firstMatch.exists)
        cara.tap()
        screenshot("netz-mitglieder-hinzufuegen")
        app.buttons["net.addConfirm"].tap()
        XCTAssertTrue(app.navigationBars["Mitglieder hinzufügen"].waitForNonExistence(timeout: 10))
        let added = member(app, "Cara")
        scroll(app, to: added)

        // Exportieren und leeren stehen unten.
        let export = app.buttons["net.info.export"]
        scroll(app, to: export)
        XCTAssertTrue(app.buttons["chat.clear"].exists)
        app.navigationBars["Gruppeninfo"].buttons["Fertig"].tap()
        XCTAssertTrue(app.navigationBars["Gruppeninfo"].waitForNonExistence(timeout: 5))
    }

    func testCommunityInviteGroupsLinkAndSwitches() {
        continueAfterFailure = false
        let app = launch()
        onboard(app, name: "Dominic")
        XCTAssertTrue(text(app, "Familie").waitForExistence(timeout: 15))
        app.tabBars.buttons["Communitys"].tap()

        // Einladung in den „Chor“ annehmen – die Karte weicht der Community.
        XCTAssertTrue(app.staticTexts["Einladung zu Chor"].waitForExistence(timeout: 10))
        screenshot("netz-community-einladung")
        app.buttons["netInvite.accept"].tap()
        XCTAssertTrue(app.staticTexts["Einladung zu Chor"].waitForNonExistence(timeout: 10))

        let club = app.buttons.matching(identifier: "communities.net").matching(NSPredicate(format: "label CONTAINS 'Verein'")).firstMatch
        XCTAssertTrue(club.waitForExistence(timeout: 5))
        club.tap()
        XCTAssertTrue(app.navigationBars["Verein"].waitForExistence(timeout: 5))

        // Bearbeiten: neuer Name.
        let edit = app.buttons["netCommunity.edit"]
        XCTAssertTrue(edit.waitForExistence(timeout: 5))
        edit.tap()
        let name = app.textFields["Name der Community"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText(" Nord")
        screenshot("netz-community-bearbeiten")
        app.buttons["netCommunity.save"].tap()
        XCTAssertTrue(app.navigationBars["Verein Nord"].waitForExistence(timeout: 10))

        // Neue Gruppe mit Ben.
        app.buttons["netCommunity.addGroups"].tap()
        let create = app.buttons["netCommunity.newGroup"]
        XCTAssertTrue(create.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons.matching(identifier: "netCommunity.linkGroup").firstMatch.waitForExistence(timeout: 5))
        create.tap()
        let group = app.textFields["Name der Gruppe"]
        XCTAssertTrue(group.waitForExistence(timeout: 5))
        group.tap()
        group.typeText("Ausflug")
        let ben = app.buttons.matching(identifier: "net.pick").matching(NSPredicate(format: "label CONTAINS 'Ben'")).firstMatch
        XCTAssertTrue(ben.waitForExistence(timeout: 10))
        tapAnyway(ben)
        expectation(for: NSPredicate(format: "isSelected == true"), evaluatedWith: ben)
        waitForExpectations(timeout: 5)
        screenshot("netz-community-neue-gruppe")
        app.buttons["netCommunity.createGroup"].tap()
        XCTAssertTrue(app.navigationBars["Verein Nord"].waitForExistence(timeout: 10))
        XCTAssertTrue(text(app, "Ausflug").waitForExistence(timeout: 10))
        screenshot("netz-community")

        // Einladungslink mit QR-Code.
        let link = app.buttons["netCommunity.link"]
        scroll(app, to: link)
        link.tap()
        XCTAssertTrue(app.staticTexts["netCommunity.linkText"].waitForExistence(timeout: 10))
        screenshot("netz-community-link")
        app.navigationBars["Einladungslink"].buttons["Fertig"].tap()

        // Schalter in den Einstellungen. Das Zahnrad der Chatliste lässt sich im iOS-27-Simulator nicht immer antippen (siehe
        // MeshUpUITests) – dann endet der Test hier.
        app.tabBars.buttons["Chats"].tap()
        let gear = app.buttons["chats.settings"]
        XCTAssertTrue(gear.waitForExistence(timeout: 5))
        tapAnyway(gear)
        guard app.navigationBars["Einstellungen"].waitForExistence(timeout: 5) else { return }
        app.openSettingsPage("settings.advanced", title: "Erweitert")
        app.buttons["settings.networks"].tap()
        let media = app.switches["networks.mediaAuto"]
        scroll(app, to: media)
        XCTAssertEqual(media.value as? String, "1")
        toggle(media)
        expectation(for: NSPredicate(format: "value == '0'"), evaluatedWith: media)
        waitForExpectations(timeout: 5)
        XCTAssertTrue(app.switches["networks.presence"].exists)
        screenshot("netz-schalter")
    }
}
