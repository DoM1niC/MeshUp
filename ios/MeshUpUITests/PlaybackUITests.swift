import XCTest

/// Medien-Einstellungen (automatisches Laden über Mobilfunk je Art, GIFs) und Abspielen, während die Datei noch lädt: „Ada“
/// (`-MeshUpPlaybackTest YES`, Media/PlaybackTestHooks.swift) schickt Video, Musik, GIF und Videostatus, deren Blöcke langsam eintreffen –
/// ohne Netz. Bildschirmfotos mit TEST_RUNNER_MESHUP_SCREENSHOT_DIR.
@MainActor
final class PlaybackUITests: XCTestCase {
    private func launch(_ extra: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        // Eine Adresse, die sicher nicht antwortet – nie der öffentliche Node.
        app.launchArguments = ["-MeshUpResetForTesting", "YES", "-AppleLanguages", "(de)", "-AppleLocale", "de_DE",
                               "-MeshUpNode", "127.0.0.1:9", "-MeshUpAllowLocalNodes", "YES"] + extra
        app.launch()
        return app
    }

    private func onboard(_ app: XCUIApplication) {
        addUIInterruptionMonitor(withDescription: "Benachrichtigungen") { alert in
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
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.8)).tap()
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for label in ["Erlauben", "Allow"] where springboard.buttons[label].waitForExistence(timeout: 1) {
            springboard.buttons[label].tap()
        }
    }

    /// Wie SettingsCallsUITests: Das Zahnrad nimmt ein einfaches Tippen im Simulator nicht immer an.
    private func openSettings(_ app: XCUIApplication) throws {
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
        guard settings.exists else { throw XCTSkip("Einstellungen lassen sich in diesem Simulator nicht über das Zahnrad öffnen") }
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

    private func isOn(_ toggle: XCUIElement) -> Bool { (toggle.value as? String) == "1" }

    private func flip(_ toggle: XCUIElement) {
        let before = isOn(toggle)
        let inner = toggle.switches.firstMatch
        if inner.exists { inner.tap() } else { toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap() }
        for _ in 0..<20 where isOn(toggle) == before { usleep(100_000) }
        XCTAssertNotEqual(isOn(toggle), before)
    }

    private func reveal(_ element: XCUIElement, in app: XCUIApplication) {
        for _ in 0..<8 where !(element.exists && element.isHittable) { app.swipeUp() }
        XCTAssertTrue(element.waitForExistence(timeout: 5))
    }

    /// Wartet, bis [condition] gilt.
    private func expect(_ what: String, timeout: TimeInterval = 15, file: StaticString = #filePath, line: UInt = #line, _ condition: () -> Bool) {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return }
            usleep(200_000)
        }
        XCTFail(what, file: file, line: line)
    }

    /// Je Art ein Schalter, die Zeile nennt die Auswahl; nichts gewählt = „Nichts – …“. Bleibt nach einem Neustart.
    func testMobileDownloadAndGifSettings() throws {
        continueAfterFailure = false
        let app = launch()
        onboard(app)
        try openSettings(app)
        app.openSettingsPage("settings.chats", title: "Chats")
        let row = app.buttons["settings.mobileAuto"]
        reveal(row, in: app)
        XCTAssertTrue(row.label.contains("Fotos und GIFs, Sprach- und Videonachrichten, Audio"), row.label)
        let gif = app.switches["settings.gifAutoplay"]
        reveal(gif, in: app)
        // Das Zurücksetzen leert die Einstellungen der App nicht: Ein abgebrochener Lauf kann sie aus gelassen haben.
        if !isOn(gif) { flip(gif) }
        flip(gif)
        screenshot("medien-einstellungen")

        row.tap()
        let title = app.navigationBars["Über Mobilfunk automatisch laden"]
        XCTAssertTrue(title.waitForExistence(timeout: 5))
        let photo = app.switches["settings.mobileAuto.photo"], audio = app.switches["settings.mobileAuto.audio"]
        let video = app.switches["settings.mobileAuto.video"], document = app.switches["settings.mobileAuto.document"]
        XCTAssertTrue(isOn(photo) && isOn(audio))
        XCTAssertFalse(isOn(video) || isOn(document))
        flip(video)
        flip(audio)
        screenshot("mobilfunk-laden")
        title.buttons.element(boundBy: 0).tap()
        expect("Auswahl steht in der Zeile") { row.exists && row.label.contains("Fotos und GIFs, Videos") }
        row.tap()
        XCTAssertTrue(photo.waitForExistence(timeout: 5))
        flip(photo)
        flip(video)
        title.buttons.element(boundBy: 0).tap()
        expect("nichts gewählt") { row.exists && row.label.contains("Nichts – erst im WLAN oder per Tipp") }

        // Neu gestartet (ohne Zurücksetzen): alles wie eingestellt.
        app.terminate()
        app.launchArguments = Array(app.launchArguments.dropFirst(2))
        app.launch()
        XCTAssertTrue(app.navigationBars["Chats"].waitForExistence(timeout: 15))
        try openSettings(app)
        app.openSettingsPage("settings.chats", title: "Chats")
        reveal(row, in: app)
        expect("bleibt") { row.label.contains("Nichts – erst im WLAN oder per Tipp") }
        reveal(gif, in: app)
        XCTAssertFalse(isOn(gif))
        flip(gif)
    }

    /// Video und Musik laufen, bevor sie ganz da sind; danach lässt sich das Video teilen. Dann der Videostatus.
    func testPlayingWhileLoading() throws {
        continueAfterFailure = false
        let app = launch(["-MeshUpPlaybackTest", "YES"])
        onboard(app)
        let chat = app.staticTexts["Ada"].firstMatch
        XCTAssertTrue(chat.waitForExistence(timeout: 60), "Ada hat geschickt")
        chat.tap()

        let play = app.buttons["music.play"]
        XCTAssertTrue(play.waitForExistence(timeout: 10))
        XCTAssertEqual(play.label, "Schon während des Ladens abspielen")
        screenshot("chat-medien-laden")
        play.tap()
        let state = app.staticTexts["music.state"]
        expect("Musik läuft, während sie lädt") { state.label.hasPrefix("0:02 / 0:20") }
        XCTAssertTrue(app.descendants(matching: .any)["Wiedergabeposition"].firstMatch.exists)
        XCTAssertTrue(app.buttons["Laden anhalten"].firstMatch.exists, "lädt noch")
        screenshot("musik-laedt")
        play.tap()
        expect("angehalten") { play.label != "Pause" }

        app.descendants(matching: .any)["Video"].firstMatch.tap()
        let loading = app.descendants(matching: .any)["video.loading"].firstMatch
        XCTAssertTrue(loading.waitForExistence(timeout: 10))
        let buffering = app.descendants(matching: .any)["video.buffering"].firstMatch
        expect("Video läuft, während es lädt") { !buffering.exists && loading.exists }
        XCTAssertFalse(app.descendants(matching: .any)["video.problem"].exists)
        XCTAssertFalse(app.buttons["Teilen"].exists, "erst, wenn es ganz da ist")
        sleep(2)
        screenshot("video-laedt")
        expect("ganz geladen", timeout: 90) { !loading.exists && app.buttons["Teilen"].exists }
        screenshot("video-fertig")
        app.buttons["Schließen"].firstMatch.tap()
        XCTAssertTrue(play.waitForExistence(timeout: 5))
        expect("Musik ganz geladen", timeout: 30) { play.label == "Abspielen" }
    }

    /// Der Videostatus läuft gleich beim Öffnen, obwohl die Datei noch lädt (kein „Video laden“ mehr).
    func testStatusVideoWhileLoading() throws {
        continueAfterFailure = false
        let app = launch(["-MeshUpPlaybackTest", "YES"])
        onboard(app)
        XCTAssertTrue(app.staticTexts["Ada"].firstMatch.waitForExistence(timeout: 60))
        app.tabBars.buttons["Aktuelles"].tap()
        let story = app.staticTexts["Ada"].firstMatch
        XCTAssertTrue(story.waitForExistence(timeout: 10))
        story.tap()
        XCTAssertTrue(app.buttons["story.close"].waitForExistence(timeout: 10))
        let loading = app.descendants(matching: .any)["story.video.loading"].firstMatch
        expect("Status läuft") { !loading.exists }
        XCTAssertTrue(app.staticTexts["story.caption"].exists)
        sleep(2)
        screenshot("status-laedt")
        app.buttons["story.close"].tap()
    }
}
