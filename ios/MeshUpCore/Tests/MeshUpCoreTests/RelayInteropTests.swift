import Foundation
import XCTest
@testable import MeshUpCore

/// Ende-zu-Ende gegen einen lokal gestarteten Mesh-Node aus relay/ und eine echte Gegenstelle (Tests/Interop/peer.js, das
/// MeshUp-Protokoll der App in JavaScript aus relay/src/mesh): Anmelden, Tunnel, SecureLink, Umschläge in beide Richtungen,
/// Haken (✓, ✓✓, gelesen), Postfach in beide Richtungen samt Zustellweg mit Quittung. Nie gegen einen öffentlichen Node.
final class RelayInteropTests: XCTestCase {

    func testTextChatAndMailboxWithJsPeerOverLocalMeshNode() async throws {
        let peer = try JSPeer.start()
        defer { peer.stop() }
        let ready = try await peer.waitFor("Node bereit") { $0.event == "ready" }
        let port = ready.int("port")
        let peerKey = ready.str("key")
        let node = "127.0.0.1:\(port)"

        let config = MessengerConfiguration(databasePath: nil, nodes: [node], allowLocalNodes: true,
                                            mailbox: MailboxPolicy(contentDelay: 0, receiptDelay: 0, courierInterval: 0.5))
        let me = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        await me.setProfileName("iPhone (Swift)")
        await me.start()
        defer { Task { await me.stop() } }

        // Eigenes Postfach auf dem Node eingerichtet (mbox-open mit Kennung und Schlüssel aus dem Geheimnis).
        try await eventually("eigenes Postfach") { await me.ownMailboxes() == [node] }

        // 1. Kontakt aus der Karte (wie nach dem QR-Scan) – die Vorstellung reist durch den Tunnel, samt Postfach-Hinweis.
        try await me.addContact(ContactCard(key: peerKey, name: "Anna"))
        _ = try await peer.command(["cmd": "connect", "watch": [me.myKey]])
        let link = try await peer.waitFor("Tunnel") { $0.event == "link" }
        XCTAssertEqual(link.str("remoteName"), "iPhone (Swift)")
        // Weiterreichen ist ab Werk an (Speicher → Mesh-Weiterleitung), wie in der App.
        XCTAssertEqual(link["remoteRelay"] as? Bool, true)
        let intro = try await peer.waitFor("Vorstellung") { $0.event == "payload" && $0.str("type") == "profile" }
        let profile = intro.dict("fields")
        XCTAssertEqual(profile.str("name"), "iPhone (Swift)")
        XCTAssertEqual(profile["intro"] as? Bool, true)
        let swiftHint = try XCTUnwrap((profile["mailboxes"] as? [[String: Any]])?.first)
        XCTAssertEqual(swiftHint.str("node"), node)
        XCTAssertEqual([swiftHint.str("id").count, swiftHint.str("label").count, swiftHint.str("token").count], [32, 32, 32])

        // 2. Gegenstelle → Swift: ankommen, quittieren (DONE).
        let sent = try await peer.command(["cmd": "send", "to": me.myKey, "id": "m-js-1", "text": "Hallo vom Nachbau der App 👋"])
        _ = try await peer.waitFor("DONE für m-js-1") { $0.event == "done" && $0.str("id") == sent.str("envelopeId") }
        let inbox = await me.messages(chat: peerKey)
        XCTAssertTrue(inbox.contains { $0.id == "m-js-1" }, "\(inbox)")
        XCTAssertTrue(inbox.contains { !$0.outgoing && $0.id == "m-js-1" && $0.text == "Hallo vom Nachbau der App 👋" })

        // 3. Swift → Gegenstelle: Text kommt an, ✓✓ nach der Quittung.
        let id = try await me.sendText("Hallo zurück aus Swift", to: peerKey)
        let got = try await peer.waitFor("Nachricht aus Swift") { $0.event == "payload" && $0.str("type") == "msg" && $0.dict("fields").str("id") == id }
        XCTAssertEqual(got.dict("fields").str("text"), "Hallo zurück aus Swift")
        XCTAssertEqual(got.str("sender"), me.myKey)
        try await eventually("✓✓") { await me.status(id, chat: peerKey) == .delivered }

        // 4. Lesebestätigungen in beide Richtungen.
        _ = try await peer.command(["cmd": "read", "to": me.myKey, "ids": [id]])
        try await eventually("gelesen") { await me.status(id, chat: peerKey) == .read }
        await me.markRead(chat: peerKey)
        let read = try await peer.waitFor("Lesebestätigung") { $0.event == "payload" && $0.str("type") == "read" }
        XCTAssertEqual(read.dict("fields")["ids"] as? [String], ["m-js-1"])

        // 5. Postfach der Gegenstelle: Hinweis an Swift, dann ist sie weg – Swift legt ab (✓), sie holt ab und meldet den
        //    Zustellweg mit Quittung über Swifts Postfach zurück (ohne Tunnel) – Swift: ✓✓.
        let opened = try await peer.command(["cmd": "openMailbox"])
        XCTAssertEqual(opened["ok"] as? Bool, true)
        _ = try await peer.command(["cmd": "profile", "to": me.myKey])
        try await eventually("Hinweis gespeichert") { await me.contact(peerKey)?.mailboxes.count == 1 }
        _ = try await peer.command(["cmd": "disconnect"])
        try await eventually("Tunnel zu") { await !me.connectionStatus().linked.contains(peerKey) }
        let offline = try await me.sendText("Liegt im Postfach", to: peerKey)
        try await eventually("abgelegt (✓)") { await me.status(offline, chat: peerKey) == .sent }
        _ = try await peer.command(["cmd": "connect", "watch": [], "quiet": true])
        let fetched = try await peer.command(["cmd": "fetchMailbox"])
        XCTAssertGreaterThanOrEqual(fetched.int("count"), 1)
        let boxed = try await peer.waitFor("aus dem Postfach") {
            $0.event == "payload" && $0.str("via") == "mailbox" && $0.str("type") == "msg" && $0.dict("fields").str("id") == offline
        }
        XCTAssertEqual(boxed.dict("fields").str("text"), "Liegt im Postfach")
        let route: [String: Any] = ["type": "route", "entries": [["envelope": boxed.str("envelopeId"), "via": 5, "hops": boxed.int("hops"), "ack": boxed.str("ackSecret")]]]
        let put = try await peer.command(["cmd": "putMailbox", "to": me.myKey, "hint": swiftHint, "payload": route])
        XCTAssertEqual(put.str("status"), "stored")
        try await eventually("✓✓ über den Zustellweg") { await me.status(offline, chat: peerKey) == .delivered }

        // 6. Nachricht in Swifts Postfach: Swift holt ab (mbox-new) und meldet den Weg samt Quittung – im Postfach der
        //    Gegenstelle, denn ein Tunnel besteht nicht.
        let boxedIn = try await peer.command(["cmd": "putMailbox", "to": me.myKey, "hint": swiftHint,
                                              "payload": ["type": "msg", "id": "m-js-box", "text": "Aus dem Postfach"]])
        XCTAssertEqual(boxedIn.str("status"), "stored")
        try await eventually("aus Swifts Postfach") { await me.messages(chat: peerKey).contains { $0.id == "m-js-box" } }
        try await eventually("Zustellweg im Postfach der Gegenstelle", timeout: 20) {
            _ = try? await peer.command(["cmd": "fetchMailbox"])
            return peer.events.contains { e in
                guard e.event == "payload", e.str("type") == "route", let entries = e.dict("fields")["entries"] as? [[String: Any]] else { return false }
                return entries.contains { $0["envelope"] as? String == boxedIn.str("envelopeId") && ($0["ack"] as? String)?.count == 64 && ($0["via"] as? Int) == 5 }
            }
        }
    }
}

extension RelayInteropTests {
    /// Zwei iOS-Clients über denselben lokalen Node: Kontakt per Karte, Text, Haken, Sicherheitsnummer – und ein Neustart des
    /// Empfängers (gleiche Identität und Datenbank), während eine Nachricht in seinem Postfach liegt.
    func testTwoSwiftClientsOverLocalMeshNode() async throws {
        let node = try JSPeer.start()
        defer { node.stop() }
        let port = try await node.waitFor("Node bereit") { $0.event == "ready" }.int("port")
        let config = { (db: String?) in
            MessengerConfiguration(databasePath: db, nodes: ["127.0.0.1:\(port)"], allowLocalNodes: true,
                                   mailbox: MailboxPolicy(contentDelay: 0, receiptDelay: 0, courierInterval: 0.5))
        }
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("meshup-two-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let bKeys = KeyPair.generate()
        let bSecret = Crypto.randomBytes(32)
        let bPath = dir.appendingPathComponent("b.sqlite").path

        let a = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config(nil))
        var b = try Messenger(identity: bKeys, mailboxSecret: bSecret, configuration: config(bPath))
        await a.setProfileName("Ada")
        await b.setProfileName("Bob")
        await a.start()
        await b.start()
        try await eventually("Postfächer") {
            let ma = await a.ownMailboxes()
            let mb = await b.ownMailboxes()
            return !ma.isEmpty && !mb.isEmpty
        }

        try await a.addContact(await b.contactCard())
        try await b.addContact(await a.contactCard())
        try await eventually("Tunnel") { await a.connectionStatus().linked.contains(b.myKey) }
        let ada = await b.contact(a.myKey)
        XCTAssertEqual(ada?.name, "Ada")

        let seen = EventLog()
        let bEvents = b.events
        let listener = Task { for await e in bEvents { await seen.add(e) } }
        defer { listener.cancel() }
        let id = try await a.sendText("Hallo Bob", to: b.myKey)
        try await eventually("bei Bob") { await b.messages(chat: a.myKey).contains { $0.id == id && $0.text == "Hallo Bob" } }
        try await eventually("✓✓") { await a.status(id, chat: b.myKey) == .delivered }
        // Für Benachrichtigungen: Bob meldet die neue Nachricht samt Absender und Vorschau.
        try await eventually("Ereignis für die Benachrichtigung") {
            await seen.events.contains(.incoming(chat: a.myKey, messageId: id, sender: "Ada", preview: "Hallo Bob"))
        }
        await b.markRead(chat: a.myKey)
        try await eventually("gelesen") { await a.status(id, chat: b.myKey) == .read }
        let ab = try await a.safetyNumber(with: b.myKey)
        let ba = try await b.safetyNumber(with: a.myKey)
        XCTAssertEqual(ab, ba)
        XCTAssertEqual(ab.count, 12)

        // Bob ist weg; Ada legt ins Postfach (✓). Bob startet neu, holt ab, Ada bekommt ✓✓.
        await b.stop()
        try await eventually("Bob getrennt") { await !a.connectionStatus().linked.contains(b.myKey) }
        let later = try await a.sendText("Während du weg warst", to: b.myKey)
        try await eventually("abgelegt") { await a.status(later, chat: b.myKey) == .sent }
        b = try Messenger(identity: bKeys, mailboxSecret: bSecret, configuration: config(bPath))
        await b.start()
        try await eventually("nach dem Neustart bei Bob") { await b.messages(chat: a.myKey).contains { $0.id == later } }
        try await eventually("✓✓ nach dem Abholen") { await a.status(later, chat: b.myKey) == .delivered }

        // Notification Service Extension: Bob ist weg, ein Weckruf startet einen kurzen Abruf im Hintergrund (fetchOnce) – die
        // Nachricht landet in derselben Datenbank, kommt als Ereignis für die Benachrichtigung, und Ada bekommt ✓✓.
        await b.stop()
        try await eventually("Bob wieder getrennt") { await !a.connectionStatus().linked.contains(b.myKey) }
        let woken = try await a.sendText("Zum Aufwecken", to: b.myKey)
        try await eventually("wieder abgelegt") { await a.status(woken, chat: b.myKey) == .sent }
        var background = config(bPath)
        background.background = true
        let nse = try Messenger(identity: bKeys, mailboxSecret: bSecret, configuration: background)
        let nseSeen = EventLog()
        let nseEvents = nse.events
        let nseListener = Task { for await e in nseEvents { await nseSeen.add(e) } }
        defer { nseListener.cancel() }
        let reached = await nse.fetchOnce(timeout: 8)
        XCTAssertTrue(reached)
        try await eventually("Ereignis aus dem Abruf") {
            await nseSeen.events.contains(.incoming(chat: a.myKey, messageId: woken, sender: "Ada", preview: "Zum Aufwecken"))
        }
        let stored = try Store(path: bPath)
        XCTAssertTrue(stored.messages(chat: a.myKey).contains { $0.id == woken })
        try await eventually("✓✓ nach dem Abruf der Erweiterung") { await a.status(woken, chat: b.myKey) == .delivered }
        await a.stop()
    }
}

extension RelayInteropTests {
    /// WLAN-Weg ohne Bonjour (das bräuchte auf dem Mac eine Freigabe): Die Gegenstelle verbindet sich direkt per TCP mit dem
    /// Listener des Kerns wie die App im WLAN; Nachricht und Quittung laufen über diese Verbindung, nicht über einen Node.
    func testLanListenerAcceptsAppConnection() async throws {
        let peer = try JSPeer.start()
        defer { peer.stop() }
        let peerKey = try await peer.waitFor("bereit") { $0.event == "ready" }.str("key")
        var config = MessengerConfiguration(databasePath: nil, nodes: [], allowLocalNodes: true, lanEnabled: true)
        config.lanPort = 0
        config.lanBonjour = false
        let me = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        await me.setProfileName("iPhone im WLAN")
        await me.start()
        var port: UInt16?
        try await eventually("Listener") {
            port = await me.lanPort()
            return port != nil
        }
        try await me.addContact(ContactCard(key: peerKey, name: "Anna"))
        _ = try await peer.command(["cmd": "connectLan", "port": Int(port!)])
        let link = try await peer.waitFor("Verbindung") { $0.event == "link" }
        XCTAssertEqual(link.str("remoteName"), "iPhone im WLAN")
        // Wartendes (die Vorstellung) geht sofort über die neue Verbindung.
        _ = try await peer.waitFor("Vorstellung") { $0.event == "payload" && $0.str("type") == "profile" }
        let sent = try await peer.command(["cmd": "send", "to": me.myKey, "id": "m-lan", "text": "Im selben WLAN"])
        _ = try await peer.waitFor("DONE") { $0.event == "done" && $0.str("id") == sent.str("envelopeId") }
        let inbox = await me.messages(chat: peerKey)
        XCTAssertTrue(inbox.contains { $0.id == "m-lan" })
        let id = try await me.sendText("Zurück übers WLAN", to: peerKey)
        _ = try await peer.waitFor("Antwort") { $0.event == "payload" && $0.str("type") == "msg" && $0.dict("fields").str("id") == id }
        try await eventually("✓✓") { await me.status(id, chat: peerKey) == .delivered }
        await me.stop()
    }
}

extension RelayInteropTests {
    /// Push: Der Node bietet APNs an (relay/src/apns.js, Apple ersetzt durch einen lokalen HTTP/2-Server). Der Kern bildet seine
    /// Push-Adresse daraus, nennt sie beim Einrichten des Postfachs und im Profil; ist er weg und legt jemand bei ihm ab, weckt
    /// der Node über APNs.
    func testMailboxWakesViaApns() async throws {
        let peer = try JSPeer.start(environment: ["MESHUP_FAKE_APNS": "1"])
        defer { peer.stop() }
        let ready = try await peer.waitFor("Node bereit") { $0.event == "ready" }
        let port = ready.int("port")
        let node = "127.0.0.1:\(port)"
        let config = MessengerConfiguration(databasePath: nil, nodes: [node], allowLocalNodes: true,
                                            mailbox: MailboxPolicy(contentDelay: 0, receiptDelay: 0, courierInterval: 0.5))
        let me = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        await me.setProfileName("iPhone")
        await me.start()
        try await eventually("eigenes Postfach") { await me.ownMailboxes() == [node] }
        let token = Data(repeating: 0xab, count: 32)
        await me.setPushToken(token)
        let endpoint = await me.pushEndpoint
        XCTAssertEqual(endpoint, "https://push.test/apns/\(token.hex)")
        // Die Vorstellung trägt die Push-Adresse (Kontakte wecken damit selbst).
        try await me.addContact(ContactCard(key: ready.str("key"), name: "Anna"))
        _ = try await peer.command(["cmd": "connect", "watch": [me.myKey]])
        let intro = try await peer.waitFor("Vorstellung") { $0.event == "payload" && $0.str("type") == "profile" }
        XCTAssertEqual(intro.dict("fields").str("pushEndpoint"), endpoint)
        let hint = try XCTUnwrap((intro.dict("fields")["mailboxes"] as? [[String: Any]])?.first)
        // iOS ist weg; die Gegenstelle legt eine Nachricht ab – der Node weckt über APNs.
        await me.stop()
        _ = try await peer.command(["cmd": "disconnect"])
        _ = try await peer.command(["cmd": "connect", "watch": [], "quiet": true])
        let put = try await peer.command(["cmd": "putMailbox", "to": me.myKey, "hint": hint, "payload": ["type": "msg", "id": "m-push", "text": "Weck mich"]])
        XCTAssertEqual(put.str("status"), "stored")
        XCTAssertEqual(put["wake"] as? Bool, true, "der Node sagt zu, selbst zu wecken")
        try await eventually("Weckruf bei Apple", timeout: 10) {
            let r = try await peer.command(["cmd": "appleRequests"])
            return (r["requests"] as? [[String: Any]])?.contains { $0["path"] as? String == "/3/device/\(token.hex)" && $0["topic"] as? String == "eu.threedns.meshup.ios" } == true
        }
    }

    /// Neustart: iOS liefert das Token, bevor der Node verbunden ist. Adresse und Profilversion bleiben – sonst ginge bei jedem
    /// Start zweimal ein neues Profil an alle Kontakte.
    func testPushAddressSurvivesRestart() async throws {
        let peer = try JSPeer.start(environment: ["MESHUP_FAKE_APNS": "1"])
        defer { peer.stop() }
        let ready = try await peer.waitFor("Node bereit") { $0.event == "ready" }
        let node = "127.0.0.1:\(ready.int("port"))"
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("push-restart-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let config = MessengerConfiguration(databasePath: dir.appendingPathComponent("meshup.sqlite").path, nodes: [node], allowLocalNodes: true)
        let keys = KeyPair.generate()
        let secret = Crypto.randomBytes(32)
        let token = Data(repeating: 0xab, count: 32)
        let expected = "https://push.test/apns/\(token.hex)"

        let first = try Messenger(identity: keys, mailboxSecret: secret, configuration: config)
        await first.setProfileName("iPhone")
        await first.setPushToken(token)
        let early = await first.pushEndpoint
        XCTAssertNil(early, "ohne Node noch keine Adresse")
        await first.start()
        try await eventually("Push-Adresse mit dem Node") { await first.pushEndpoint == expected }
        let version = await first.profileVersion
        await first.stop()

        let second = try Messenger(identity: keys, mailboxSecret: secret, configuration: config)
        await second.setPushToken(token)
        let kept = await second.pushEndpoint
        XCTAssertEqual(kept, expected, "die bekannte Adresse bleibt, bis der Node da ist")
        await second.start()
        // Auf die Verbindung warten (ownMailboxes käme schon aus der Datenbank), dann kurz, bis der Kern sie verarbeitet hat.
        try await eventually("Node verbunden") { await second.connectionStatus().nodes == [node] }
        try await Task.sleep(nanoseconds: 500_000_000)
        let after = await second.pushEndpoint
        XCTAssertEqual(after, expected)
        let versionAfter = await second.profileVersion
        XCTAssertEqual(versionAfter, version, "kein neues Profil an die Kontakte")
        await second.stop()
    }
}

actor EventLog {
    var events = [MessengerEvent]()
    func add(_ e: MessengerEvent) { events.append(e) }
}

extension Messenger {
    func status(_ id: String, chat: String) -> MessageStatus? { store.message(id, chat: chat)?.status }
}

/// Wartet, bis [condition] gilt (höchstens [timeout] Sekunden).
func eventually(_ what: String, timeout: TimeInterval = 10, _ condition: () async throws -> Bool) async throws {
    let deadline = Date().addingTimeInterval(timeout)
    while Date() < deadline {
        if try await condition() { return }
        try await Task.sleep(nanoseconds: 100_000_000)
    }
    XCTFail("Zeitüberschreitung: \(what)")
    throw CancellationError()
}

extension Dictionary where Key == String, Value == Any {
    var event: String { self["event"] as? String ?? "" }
}

/// Die Gegenstelle als Node-Prozess: Befehle als JSON-Zeilen auf stdin, Ereignisse auf stdout.
final class JSPeer: @unchecked Sendable {
    private let process = Process()
    private let input = Pipe()
    private let output = Pipe()
    private let lock = NSLock()
    private var buffer = Data()
    private var lines = [[String: Any]]()

    var events: [[String: Any]] { lock.withLock { lines } }

    static func nodeExecutable() -> String? {
        let path = ProcessInfo.processInfo.environment["PATH"] ?? ""
        let candidates = path.split(separator: ":").map { "\($0)/node" } + ["/opt/homebrew/bin/node", "/usr/local/bin/node"]
        return candidates.first { FileManager.default.isExecutableFile(atPath: $0) }
    }

    static func start(environment: [String: String] = [:]) throws -> JSPeer {
        guard let node = nodeExecutable() else { throw XCTSkip("Node.js nicht gefunden – der End-to-End-Test braucht es für Mesh-Node und Gegenstelle") }
        let peer = JSPeer()
        peer.process.executableURL = URL(fileURLWithPath: node)
        peer.process.arguments = [Repo.root.appendingPathComponent("ios/MeshUpCore/Tests/Interop/peer.js").path]
        peer.process.environment = ProcessInfo.processInfo.environment.merging(environment) { $1 }
        peer.process.standardInput = peer.input
        peer.process.standardOutput = peer.output
        peer.output.fileHandleForReading.readabilityHandler = { [weak peer] h in peer?.consume(h.availableData) }
        try peer.process.run()
        return peer
    }

    private func consume(_ data: Data) {
        lock.withLock {
            buffer.append(data)
            while let nl = buffer.firstIndex(of: 0x0a) {
                let line = buffer[buffer.startIndex..<nl]
                buffer.removeSubrange(buffer.startIndex...nl)
                if let obj = (try? JSONSerialization.jsonObject(with: Data(line))) as? [String: Any] { lines.append(obj) }
            }
        }
    }

    func send(_ command: [String: Any]) throws {
        var data = try JSONSerialization.data(withJSONObject: command)
        data.append(0x0a)
        input.fileHandleForWriting.write(data)
    }

    /// Wartet auf ein Ereignis ab [from] (Index in [events]).
    func waitFor(_ what: String, from: Int = 0, timeout: TimeInterval = 10, _ match: ([String: Any]) -> Bool) async throws -> [String: Any] {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            let all = events
            if from < all.count, let hit = all[from...].first(where: match) { return hit }
            if let fatal = all.first(where: { $0.event == "fatal" }) { throw XCTSkip("Gegenstelle gescheitert: \(fatal["message"] ?? "")") }
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        XCTFail("Zeitüberschreitung: \(what) – Ereignisse: \(events.map(\.event))")
        throw CancellationError()
    }

    /// Befehl schicken und auf seine Antwort warten; ein Fehler der Gegenstelle lässt den Test scheitern.
    func command(_ c: [String: Any], timeout: TimeInterval = 10) async throws -> [String: Any] {
        let start = events.count
        try send(c)
        let cmd = c["cmd"] as? String ?? ""
        let reply = try await waitFor("Antwort auf \(cmd)", from: start, timeout: timeout) { $0.event == "reply" && $0["cmd"] as? String == cmd }
        if let error = reply["error"] as? String {
            XCTFail("\(cmd): \(error)")
            throw CancellationError()
        }
        return reply
    }

    func stop() {
        try? input.fileHandleForWriting.close()
        if process.isRunning { process.terminate() }
        output.fileHandleForReading.readabilityHandler = nil
    }
}
