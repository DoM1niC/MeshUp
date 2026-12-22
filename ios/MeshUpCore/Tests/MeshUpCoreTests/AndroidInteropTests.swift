import Foundation
import XCTest
@testable import MeshUpCore

/// Gegen die echte Android-App (Debug-Build im Emulator), über einen Mesh-Node aus relay/ auf diesem Rechner. Die App steuert
/// der Test über GroupTestReceiver (nur Debug-Builds, `am broadcast`), ihren Verlauf liest er aus `dump` im Log.
///
/// Der Node lauscht auf 127.0.0.1; der Emulator erreicht ihn als 10.0.2.2 (sein Weg zum Rechner). Unter diesem Namen kennen
/// ihn beide Seiten – Loopback-Adressen nähmen die Apps in Postfach-Hinweisen nicht an –, der iOS-Kern wählt ihn aber über
/// 127.0.0.1 (nodeAliases). Läuft nur mit
///
///   MESHUP_ANDROID_SERIAL=emulator-5580 swift test --filter AndroidInteropTests
///
/// und nie gegen ein angeschlossenes Handy: Der Serial muss mit „emulator-“ beginnen.
final class AndroidInteropTests: XCTestCase {
    private var env: [String: String] { ProcessInfo.processInfo.environment }

    func testTextReceiptsAndMailboxWithAndroidApp() async throws {
        guard let serial = env["MESHUP_ANDROID_SERIAL"], serial.hasPrefix("emulator-") else {
            throw XCTSkip("Kein Android-Emulator angegeben (MESHUP_ANDROID_SERIAL=emulator-…)")
        }
        let android = Android(serial: serial)
        let port = Int(env["MESHUP_NODE_PORT"] ?? "") ?? 47610
        let node = try NodeProcess.start(host: "127.0.0.1", port: port)
        defer { node.stop() }
        let nodeAddress = "10.0.2.2:\(port)"

        // Android frisch einrichten: Name, nur dieser Node, kein WLAN/Bluetooth (nichts anderes soll mitreden).
        try android.shell("pm", "clear", Android.package)
        try android.shell("logcat", "-c")
        // Wie tools/e2e-mailbox.js: erst einrichten (der Empfänger startet den Prozess), dann die Oberfläche – so läuft die Engine.
        try android.broadcast("setup", ["--es", "name", "Android"])
        try android.broadcast("net", ["--ez", "lan", "false", "--ez", "bluetooth", "false", "--es", "nodes", nodeAddress])
        try android.launch()
        let androidKey = try await android.waitForLog("Schlüssel der App") { line in
            line.range(of: #"key=([0-9a-f]{64})"#, options: .regularExpression).map { String(line[$0].dropFirst(4)) }
        }

        // Der iOS-Kern wie in der App: echter Node, keine Ausnahmen für lokale Adressen.
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("meshup-android-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let keys = KeyPair.generate()
        let secret = Crypto.randomBytes(32)
        var config = MessengerConfiguration(databasePath: dir.appendingPathComponent("ios.sqlite").path, nodes: [nodeAddress],
                                            mailbox: MailboxPolicy(contentDelay: 5, receiptDelay: 5, courierInterval: 2))
        config.nodeAliases = [nodeAddress: "127.0.0.1:\(port)"]
        config.metered = false
        var me = try Messenger(identity: keys, mailboxSecret: secret, configuration: config)
        await me.setProfileName("iPhone")
        await me.start()
        try await eventually("eigenes Postfach", timeout: 20) { await me.ownMailboxes() == [nodeAddress] }

        // Kontakt in beide Richtungen: iOS per Karte (mit Vorstellung), Android wie nach dem Bestätigen eines Links.
        try await me.addContact(ContactCard(key: androidKey, name: "Android"))
        try android.broadcast("contact", ["--es", "key", me.myKey, "--es", "name", "iPhone"])
        try await eventually("Tunnel zur App", timeout: 60) { await me.connectionStatus().linked.contains(androidKey) }

        // Android → iOS
        try android.broadcast("send", ["--es", "chat", me.myKey, "--es", "text", "'Hallo vom Android-Emulator'"])
        try await eventually("Text von Android", timeout: 30) {
            await me.messages(chat: androidKey).contains { !$0.outgoing && $0.text == "Hallo vom Android-Emulator" }
        }
        // Profil der App: Name, Nodes und Postfach-Hinweis für uns.
        try await eventually("Postfach-Hinweis der App", timeout: 30) { await me.contact(androidKey)?.mailboxes.isEmpty == false }

        // iOS → Android, Haken bis gelesen (die App liest, sobald der Chat offen ist).
        let id = try await me.sendText("Hallo zurück aus iOS", to: androidKey)
        try await eventually("✓✓ von Android", timeout: 30) { await me.status(id, chat: androidKey) == .delivered }
        try android.openChat(me.myKey)
        try await eventually("gelesen auf Android", timeout: 30) { await me.status(id, chat: androidKey) == .read }
        let dumped = try await android.dump(me.myKey)
        XCTAssertTrue(dumped.contains { $0.contains("'Hallo zurück aus iOS'") && $0.contains("out=false") }, "\(dumped)")
        // Und umgekehrt: iOS liest – die Nachricht von Android wird dort blau.
        await me.markRead(chat: androidKey)
        try await android.waitForDump(me.myKey, "gelesen auf iOS") { $0.contains("'Hallo vom Android-Emulator'") && $0.contains("status=3") }
        try android.home()

        // Postfach 1: Android ist aus – iOS legt ab (✓), Android holt beim Start ab und meldet den Weg samt Quittung (✓✓).
        try android.shell("am", "force-stop", Android.package)
        try await eventually("Tunnel zu", timeout: 30) { await !me.connectionStatus().linked.contains(androidKey) }
        let boxed = try await me.sendText("Liegt im Postfach für Android", to: androidKey)
        try await eventually("abgelegt (✓)", timeout: 40) { await me.status(boxed, chat: androidKey) == .sent }
        try android.launch()
        try await android.waitForDump(me.myKey, "aus dem Postfach auf Android", timeout: 60) { $0.contains("'Liegt im Postfach für Android'") }
        try await eventually("✓✓ nach dem Abholen", timeout: 60) { await me.status(boxed, chat: androidKey) == .delivered }
        try android.home()

        // Postfach 2: iOS ist weg (wie eine geschlossene App) – Android legt nach seiner Frist (eine Minute) ab, iOS holt beim
        // nächsten Start ab.
        _ = await me.willSleep()
        await me.stop()
        try android.broadcast("send", ["--es", "chat", me.myKey, "--es", "text", "'Während iOS schlief'"])
        try await android.waitForLog("Ablage bei Android", timeout: 150) { $0.contains("im Postfach abgelegt") ? "ok" : nil }
        me = try Messenger(identity: keys, mailboxSecret: secret, configuration: config)
        await me.start()
        try await eventually("aus dem eigenen Postfach", timeout: 40) {
            await me.messages(chat: androidKey).contains { $0.text == "Während iOS schlief" }
        }
        // Android bekommt den Zustellweg (über den Tunnel bzw. sein Postfach) und zeigt ✓✓.
        try await android.waitForDump(me.myKey, "✓✓ auf Android", timeout: 60) { $0.contains("'Während iOS schlief'") && ($0.contains("status=2") || $0.contains("status=3")) }
        await me.stop()
    }
}

extension AndroidInteropTests {
    /// Phase 1 gegen die App: Antwort, Reaktion, Bearbeiten, Löschen für alle, Umfrage, Timer, Anheften – iOS schickt, die App
    /// zeigt es (Verlauf aus `dump`, dazu ein Bildschirmfoto nach MESHUP_SCREENSHOT_DIR).
    func testMessageFeaturesWithAndroidApp() async throws {
        guard let serial = env["MESHUP_ANDROID_SERIAL"], serial.hasPrefix("emulator-") else {
            throw XCTSkip("Kein Android-Emulator angegeben (MESHUP_ANDROID_SERIAL=emulator-…)")
        }
        let android = Android(serial: serial)
        let port = 47611
        let node = try NodeProcess.start(host: "127.0.0.1", port: port)
        defer { node.stop() }
        let nodeAddress = "10.0.2.2:\(port)"
        try android.shell("pm", "clear", Android.package)
        try android.shell("logcat", "-c")
        try android.broadcast("setup", ["--es", "name", "Android"])
        try android.broadcast("net", ["--ez", "lan", "false", "--ez", "bluetooth", "false", "--es", "nodes", nodeAddress])
        try android.launch()
        let androidKey = try await android.waitForLog("Schlüssel der App") { line in
            line.range(of: #"key=([0-9a-f]{64})"#, options: .regularExpression).map { String(line[$0].dropFirst(4)) }
        }
        var config = MessengerConfiguration(databasePath: nil, nodes: [nodeAddress])
        config.nodeAliases = [nodeAddress: "127.0.0.1:\(port)"]
        config.metered = false
        let me = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        await me.setProfileName("iPhone")
        await me.start()
        try await me.addContact(ContactCard(key: androidKey, name: "Android"))
        try android.broadcast("contact", ["--es", "key", me.myKey, "--es", "name", "iPhone"])
        try await eventually("Tunnel zur App", timeout: 60) { await me.connectionStatus().linked.contains(androidKey) }
        try android.broadcast("send", ["--es", "chat", me.myKey, "--es", "text", "'Frage von Android'"])
        try await eventually("Text von Android", timeout: 30) { await me.messages(chat: androidKey).contains { $0.text == "Frage von Android" } }
        let history = await me.messages(chat: androidKey)
        let question = try XCTUnwrap(history.first { $0.text == "Frage von Android" })

        // Antwort, Reaktion, Bearbeiten, Löschen für alle.
        let reply = try await me.send(OutgoingMessage(text: "Antwort aus iOS", replyTo: question.id), to: androidKey)
        try await me.react("👍", to: question.id, in: androidKey)
        let typo = try await me.sendText("Tippfeler", to: androidKey)
        try await me.edit(typo, in: androidKey, text: "Tippfehler korrigiert")
        let gone = try await me.sendText("Wird gelöscht", to: androidKey)
        try await eventually("✓✓ vor dem Löschen", timeout: 30) { await me.status(gone, chat: androidKey) == .delivered }
        try await me.deleteForAll([gone], in: androidKey)
        // Umfrage, Anheften, Timer.
        let pollId = try await me.send(OutgoingMessage(text: "Pizza oder Pasta?", poll: PollInfo(options: ["Pizza", "Pasta"], multiple: false)), to: androidKey)
        try await me.vote([1], poll: pollId, in: androidKey)
        try await me.pin(reply, in: androidKey, durationMs: 86_400_000)
        try await me.setTimer(86_400_000, in: androidKey)
        let ephemeral = try await me.sendText("Verschwindet in einem Tag", to: androidKey)
        try await eventually("alles zugestellt", timeout: 40) {
            for id in [reply, typo, pollId, ephemeral] where await me.status(id, chat: androidKey) != .delivered { return false }
            return true
        }
        try await android.waitForDump(me.myKey, "Bearbeitung auf Android") { $0.contains("'Tippfehler korrigiert'") }
        let lines = try await android.dump(me.myKey)
        XCTAssertTrue(lines.contains { $0.contains("'Antwort aus iOS'") }, "\(lines)")
        XCTAssertTrue(lines.contains { $0.contains("'Pizza oder Pasta?'") }, "\(lines)")
        XCTAssertFalse(lines.contains { $0.contains("'Wird gelöscht'") }, "für alle gelöscht: \(lines)")
        XCTAssertFalse(lines.contains { $0.contains("'Tippfeler'") }, "\(lines)")
        try android.openChat(me.myKey)
        try await Task.sleep(nanoseconds: 4_000_000_000)
        if let dir = env["MESHUP_SCREENSHOT_DIR"] {
            let p = Process()
            p.executableURL = URL(fileURLWithPath: "/bin/sh")
            p.arguments = ["-c", "\(Android.adb) -s \(serial) exec-out screencap -p > '\(dir)/android-phase1.png'"]
            try p.run()
            p.waitUntilExit()
        }
        // Lesestand zurück: Android hat den Chat offen, unsere Nachrichten werden blau.
        try await eventually("gelesen", timeout: 30) { await me.status(ephemeral, chat: androidKey) == .read }
        await me.stop()
    }
}

/// Die Android-App im Emulator über adb – immer mit `-s <serial>`.
struct Android {
    static let package = "eu.threedns.meshup.debug"
    static let adb = (ProcessInfo.processInfo.environment["ANDROID_HOME"] ?? NSHomeDirectory() + "/Library/Android/sdk") + "/platform-tools/adb"
    let serial: String

    @discardableResult
    func run(_ args: [String]) throws -> String {
        let p = Process()
        p.executableURL = URL(fileURLWithPath: Android.adb)
        p.arguments = ["-s", serial] + args
        let out = Pipe()
        p.standardOutput = out
        p.standardError = out
        try p.run()
        let data = out.fileHandleForReading.readDataToEndOfFile()
        p.waitUntilExit()
        return String(decoding: data, as: UTF8.self)
    }

    @discardableResult
    func shell(_ args: String...) throws -> String { try run(["shell"] + args) }

    func broadcast(_ cmd: String, _ extras: [String] = []) throws {
        try run(["shell", "am", "broadcast", "-a", "eu.threedns.meshup.DEBUG_GROUP", "-p", Android.package, "-f", "0x20", "--es", "cmd", cmd] + extras)
    }

    func launch() throws {
        try run(["shell", "am", "start", "-n", "\(Android.package)/eu.threedns.meshup.MainActivity"])
    }

    func openChat(_ key: String) throws {
        try run(["shell", "am", "start", "-n", "\(Android.package)/eu.threedns.meshup.MainActivity", "-a", "eu.threedns.meshup.OPEN_CHAT", "--es", "conversation", key])
    }

    func home() throws {
        try run(["shell", "input", "keyevent", "KEYCODE_HOME"])
    }

    func log() throws -> [String] {
        try run(["logcat", "-d", "-s", "MeshUpTest:I", "Mailbox:I"]).split(separator: "\n").map(String.init)
    }

    @discardableResult
    func waitForLog(_ what: String, timeout: TimeInterval = 30, _ match: (String) -> String?) async throws -> String {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            for line in try log().reversed() { if let hit = match(line) { return hit } }
            try await Task.sleep(nanoseconds: 1_000_000_000)
        }
        XCTFail("Zeitüberschreitung: \(what)")
        throw CancellationError()
    }

    /// Verlauf des Chats [chat] (Nachrichten mit Status) aus dem Log.
    func dump(_ chat: String) async throws -> [String] {
        try run(["logcat", "-c"])
        try broadcast("dump", ["--es", "chat", chat])
        try await Task.sleep(nanoseconds: 1_500_000_000)
        return try log().filter { $0.contains(" msg ") }
    }

    func waitForDump(_ chat: String, _ what: String, timeout: TimeInterval = 30, _ match: (String) -> Bool) async throws {
        let deadline = Date().addingTimeInterval(timeout)
        var last = [String]()
        while Date() < deadline {
            last = try await dump(chat)
            if last.contains(where: match) { return }
            try await Task.sleep(nanoseconds: 1_000_000_000)
        }
        XCTFail("Zeitüberschreitung: \(what) – \(last)")
        throw CancellationError()
    }
}

/// Ein Mesh-Node aus relay/ mit Postfach als eigener Prozess (relay/src/index.js).
final class NodeProcess: @unchecked Sendable {
    private let process = Process()
    private let dir: URL

    private init(dir: URL) { self.dir = dir }

    static func start(host: String, port: Int) throws -> NodeProcess {
        guard let node = JSPeer.nodeExecutable() else { throw XCTSkip("Node.js nicht gefunden") }
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("meshup-node-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let n = NodeProcess(dir: dir)
        n.process.executableURL = URL(fileURLWithPath: node)
        n.process.arguments = [Repo.root.appendingPathComponent("relay/src/index.js").path, "--port", String(port), "--host", host,
                               "--name", "interop-node", "--data", dir.path, "--mailbox", "on", "--directory", "off"]
        n.process.standardOutput = FileHandle.nullDevice
        n.process.standardError = FileHandle.nullDevice
        try n.process.run()
        Thread.sleep(forTimeInterval: 1)
        return n
    }

    func stop() {
        if process.isRunning { process.terminate() }
        try? FileManager.default.removeItem(at: dir)
    }
}
