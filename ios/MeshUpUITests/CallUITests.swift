import XCTest

/// Anrufe in der Oberfläche (Simulator, ohne Gegenstelle): Die App startet mit CallKit und PushKit, der Reiter „Anrufe“ ist da
/// und leer.
@MainActor
final class CallUITests: XCTestCase {
    func testCallsTabStartsEmpty() {
        continueAfterFailure = false
        let app = XCUIApplication()
        // Eine Adresse, die sicher nicht antwortet – nie der öffentliche Node.
        app.launchArguments = ["-MeshUpResetForTesting", "YES", "-AppleLanguages", "(de)", "-AppleLocale", "de_DE",
                               "-MeshUpNode", "127.0.0.1:9", "-MeshUpAllowLocalNodes", "YES"]
        app.launch()
        addUIInterruptionMonitor(withDescription: "Berechtigungen") { alert in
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
        // Auf den Titel tippen, nicht in die Mitte – dort liegt „Kontakt hinzufügen“.
        app.navigationBars["Chats"].tap()
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for label in ["Erlauben", "Allow"] where springboard.buttons[label].waitForExistence(timeout: 1) {
            springboard.buttons[label].tap()
        }

        app.tabBars.buttons["Anrufe"].tap()
        XCTAssertTrue(app.navigationBars["Anrufe"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Noch keine Anrufe"].waitForExistence(timeout: 5))
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = "anrufe"
        shot.lifetime = .keepAlways
        add(shot)
    }
}
