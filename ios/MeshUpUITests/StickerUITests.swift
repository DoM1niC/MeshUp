import CoreGraphics
import UIKit
import XCTest

/// Sticker: Lottie und APNG laufen im Chat und groß (bei „Bewegung reduzieren“ stehen sie), Pakete umordnen, Editor mit Radierer,
/// Wiederherstellen und Rückgängig. „Ada“ (`-MeshUpStickerTest YES`, Chats/StickerTestHooks.swift) schickt alles ohne Netz.
/// Bildschirmfotos mit TEST_RUNNER_MESHUP_SCREENSHOT_DIR.
@MainActor
final class StickerUITests: XCTestCase {
    private func launch(_ extra: [String] = []) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-MeshUpResetForTesting", "YES", "-AppleLanguages", "(de)", "-AppleLocale", "de_DE",
                               "-MeshUpNode", "127.0.0.1:9", "-MeshUpAllowLocalNodes", "YES", "-MeshUpStickerTest", "YES"] + extra
        app.launch()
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
        let chat = app.staticTexts["Ada"].firstMatch
        XCTAssertTrue(chat.waitForExistence(timeout: 60), "Ada hat geschickt")
        // Die Zeile rückt, wenn währenddessen der Hinweis „Kein Mesh-Node verbunden“ erscheint: notfalls noch einmal.
        for _ in 0..<3 where !app.textViews["chat.input"].exists {
            chat.tap()
            _ = app.textViews["chat.input"].waitForExistence(timeout: 4)
        }
        return app
    }

    private func any(_ app: XCUIApplication, _ id: String) -> XCUIElementQuery { app.descendants(matching: .any).matching(identifier: id) }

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

    private func expect(_ what: String, timeout: TimeInterval = 15, file: StaticString = #filePath, line: UInt = #line, _ condition: () -> Bool) {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return }
            usleep(200_000)
        }
        XCTFail(what, file: file, line: line)
    }

    /// Verkleinertes Bild einer Ansicht zum Vergleichen (64 × 64, Graustufen).
    private func look(_ element: XCUIElement) -> [UInt8] {
        var out = [UInt8](repeating: 0, count: 64 * 64)
        guard let image = element.screenshot().image.cgImage else { return out }
        out.withUnsafeMutableBytes { p in
            guard let c = CGContext(data: p.baseAddress, width: 64, height: 64, bitsPerComponent: 8, bytesPerRow: 64, space: CGColorSpaceCreateDeviceGray(),
                                    bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return }
            c.draw(image, in: CGRect(x: 0, y: 0, width: 64, height: 64))
        }
        return out
    }

    /// Anteil der Punkte, die sich zwischen Aufnahmen deutlich ändern (größter Wert aus [shots] Vergleichen mit der ersten).
    private func motion(_ element: XCUIElement, shots: Int = 6) -> Double {
        let first = look(element)
        var most = 0.0
        for _ in 0..<shots {
            usleep(230_000)
            let next = look(element)
            most = max(most, Double(zip(first, next).filter { abs(Int($0) - Int($1)) > 24 }.count) / Double(first.count))
        }
        return most
    }

    /// Steht etwas anderes da als eine leere Fläche?
    private func filled(_ element: XCUIElement) -> Bool {
        let p = look(element)
        return (p.max() ?? 0) - (p.min() ?? 0) > 40
    }

    private func openMenu(on element: XCUIElement, until item: XCUIElement) {
        for _ in 0..<3 {
            element.press(forDuration: 1.2)
            if item.waitForExistence(timeout: 3) { return }
        }
        XCTFail("Kontextmenü ging nicht auf")
    }

    /// Lottie (als Datei geladen) und APNG laufen im Chat; groß ebenso, dort geht es in die Favoriten.
    func testAnimatedStickersPlay() {
        let app = launch()
        let stickers = any(app, "chat.sticker")
        expect("zwei Sticker", timeout: 30) { stickers.count == 2 }
        let apng = stickers.element(boundBy: 0), lottie = stickers.element(boundBy: 1)
        expect("Lottie geladen und zu sehen", timeout: 40) { self.filled(lottie) && self.motion(lottie, shots: 3) > 0.02 }
        screenshot("sticker-chat")
        XCTAssertGreaterThan(motion(lottie), 0.02, "Lottie läuft")
        XCTAssertGreaterThan(motion(apng), 0.02, "APNG läuft")

        lottie.tap()
        let large = any(app, "sticker.large").firstMatch
        XCTAssertTrue(large.waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Bälle"].exists)
        sleep(1)
        XCTAssertGreaterThan(motion(large), 0.02, "groß läuft er auch")
        // Den Ball hat die eigene Sammlung schon als Favorit.
        let favorite = app.buttons["sticker.favorite"]
        expect("Favorit erkannt") { favorite.isEnabled && favorite.label == "Aus Favoriten entfernen" }
        favorite.tap()
        expect("entfernt") { favorite.label == "Zu Favoriten" }
        screenshot("sticker-gross")
    }

    /// „Bewegung reduzieren“: Das Standbild steht, statt leer zu bleiben.
    func testStickersStandStill() {
        let app = launch(["-MeshUpStickerStill", "YES"])
        let stickers = any(app, "chat.sticker")
        expect("zwei Sticker", timeout: 30) { stickers.count == 2 }
        let lottie = stickers.element(boundBy: 1)
        expect("Standbild", timeout: 40) { self.filled(lottie) }
        sleep(3)
        XCTAssertLessThan(motion(lottie), 0.002)
        XCTAssertLessThan(motion(stickers.element(boundBy: 0)), 0.002)
        screenshot("sticker-standbild")
    }

    /// Sticker-Fach: Pakete nach vorn und nach hinten, bleibt so; Antippen sendet.
    func testReorderPacksAndSend() {
        let app = launch()
        func open() {
            if !app.segmentedControls["chat.panel"].exists { app.buttons["chat.emoji"].tap() }
            app.segmentedControls["chat.panel"].buttons["Sticker"].tap()
            XCTAssertTrue(app.buttons["Paket Tiere"].waitForExistence(timeout: 10))
        }
        func order() -> [String] { ["Tiere", "Zahlen"].sorted { app.buttons["Paket \($0)"].frame.minY < app.buttons["Paket \($1)"].frame.minY } }
        XCTAssertTrue(app.buttons["chat.attach"].waitForExistence(timeout: 10))
        open()
        app.swipeUp()
        let before = order()
        let first = app.buttons["Paket \(before[0])"]
        screenshot("sticker-fach-pakete")
        first.tap()
        XCTAssertFalse(app.buttons["Nach vorn"].exists, "das erste Paket geht nicht weiter nach vorn")
        app.buttons["Nach hinten"].tap()
        expect("getauscht") { order() == before.reversed() }
        app.buttons["chat.emoji"].tap()
        XCTAssertTrue(app.segmentedControls["chat.panel"].waitForNonExistence(timeout: 5))
        open()
        XCTAssertEqual(order(), before.reversed(), "bleibt")

        let stickers = any(app, "chat.sticker")
        let own = any(app, "stickers.item").firstMatch
        XCTAssertTrue(own.waitForExistence(timeout: 5))
        own.tap()
        expect("gesendet") { stickers.count >= 2 }
    }

    /// Foto → „Motiv ausschneiden“: radieren, rückgängig, wiederherstellen, zuschneiden; fertigstellen, speichern, teilen, senden.
    func testEditor() {
        let app = launch()
        let photo = app.descendants(matching: .any)["Foto"].firstMatch
        XCTAssertTrue(photo.waitForExistence(timeout: 30))
        openMenu(on: photo, until: app.buttons["Teilen und mehr"])
        app.buttons["Teilen und mehr"].tap()
        XCTAssertTrue(app.buttons["Motiv ausschneiden"].waitForExistence(timeout: 5))
        app.buttons["Motiv ausschneiden"].tap()

        let canvas = any(app, "sticker.canvas").firstMatch
        XCTAssertTrue(canvas.waitForExistence(timeout: 15))
        let erase = app.buttons["sticker.erase"], undo = app.buttons["sticker.undo"]
        expect("bereit", timeout: 30) { erase.isEnabled }
        /// Sichtbarer Anteil in Prozent.
        func visible() -> Int { Int(((canvas.value as? String) ?? "").filter(\.isNumber)) ?? -1 }
        func paint(_ y: CGFloat) {
            canvas.coordinate(withNormalizedOffset: CGVector(dx: 0.2, dy: y)).press(forDuration: 0.1, thenDragTo: canvas.coordinate(withNormalizedOffset: CGVector(dx: 0.8, dy: y)))
        }
        sleep(1)
        let start = visible()
        XCTAssertGreaterThan(start, 5)
        erase.tap()
        XCTAssertTrue(app.sliders["sticker.brush"].waitForExistence(timeout: 5))
        sleep(1)
        let place = canvas.frame
        paint(0.5)
        XCTAssertEqual(canvas.frame, place, "beim Malen springt das Bild nicht")
        expect("radiert") { visible() < start - 3 }
        let erased = visible()
        screenshot("sticker-radierer")
        undo.tap()
        expect("rückgängig") { visible() == start }
        paint(0.5)
        expect("wieder radiert") { visible() < start - 3 }
        app.buttons["sticker.restore"].tap()
        paint(0.5)
        expect("wiederhergestellt") { visible() > erased + 3 }

        // Zuschneiden: drehen, dann „Fertig“ – das Bild steht hochkant.
        let wide = canvas.frame
        app.buttons["sticker.crop"].tap()
        XCTAssertTrue(app.navigationBars["Sticker zuschneiden"].waitForExistence(timeout: 5))
        app.buttons["Drehen"].tap()
        app.buttons["Fertig"].tap()
        expect("gedreht") { canvas.exists && canvas.frame.height > canvas.frame.width && wide.width > wide.height }
        undo.tap()
        expect("Zuschnitt rückgängig") { canvas.frame.width > canvas.frame.height }

        app.buttons["sticker.next"].tap()
        XCTAssertTrue(app.navigationBars["Sticker fertigstellen"].waitForExistence(timeout: 5))
        let result = any(app, "sticker.result").firstMatch
        expect("Vorschau") { self.filled(result) }
        app.buttons["🔥"].tap()
        screenshot("sticker-fertigstellen")
        app.swipeUp()
        app.buttons["sticker.save"].tap()
        let note = app.staticTexts["sticker.done"]
        expect("gespeichert") { note.exists && note.label == "Sticker gespeichert" }
        app.buttons["sticker.copy"].tap()
        expect("kopiert") { note.label == "In die Zwischenablage kopiert" }
        app.buttons["sticker.share"].tap()
        let sheet = app.otherElements["ActivityListView"]
        XCTAssertTrue(sheet.waitForExistence(timeout: 10), "Teilen-Blatt")
        sleep(2)
        screenshot("sticker-teilen")
        // Je nach iOS mit „×“ oder per Tipp daneben.
        let close = app.buttons["header.closeButton"]
        for _ in 0..<4 where sheet.exists {
            if close.exists { close.tap() } else { app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.1)).tap() }
            sleep(2)
        }
        XCTAssertFalse(sheet.exists, "Teilen-Blatt zu")
        app.buttons["sticker.send"].tap()
        expect("gesendet") { !app.navigationBars["Sticker fertigstellen"].exists && self.any(app, "chat.sticker").count == 3 }
        screenshot("sticker-gesendet")
    }
}
