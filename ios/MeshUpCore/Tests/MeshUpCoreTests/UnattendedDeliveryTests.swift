import Foundation
import XCTest
@testable import MeshUpCore

/// „Antworten“ und „Als gelesen markieren“ aus der Benachrichtigung (Messenger.deliverNow): iOS weckt die App dafür nur kurz. Beides
/// muss draußen sein, bevor sie fertig meldet – nicht erst beim nächsten Öffnen. Mit den üblichen Fristen des Postfachs (60 s bzw.
/// 180 s): Der gewöhnliche Weg käme hier zu spät. Gegen einen lokalen Mesh-Node und Tests/Interop/peer.js.
final class UnattendedDeliveryTests: XCTestCase {
    private struct Setup {
        let peer: JSPeer
        let peerKey: String
        let node: String
        let config: MessengerConfiguration
        let keys: KeyPair
        let secret: Data
        let me: Messenger
        let dir: URL
    }

    /// Das iPhone ist verbunden und hat eine ungelesene Nachricht der Gegenstelle, deren Postfach es kennt.
    private func setUpChat() async throws -> Setup {
        let peer = try JSPeer.start()
        let ready = try await peer.waitFor("Node bereit") { $0.event == "ready" }
        let node = "127.0.0.1:\(ready.int("port"))"
        let peerKey = ready.str("key")
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("unattended-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let config = MessengerConfiguration(databasePath: dir.appendingPathComponent("meshup.sqlite").path, nodes: [node], allowLocalNodes: true)
        let keys = KeyPair.generate()
        let secret = Crypto.randomBytes(32)
        let me = try Messenger(identity: keys, mailboxSecret: secret, configuration: config)
        await me.setProfileName("iPhone")
        await me.start()
        try await me.addContact(ContactCard(key: peerKey, name: "Anna"))
        _ = try await peer.command(["cmd": "connect", "watch": [me.myKey]])
        _ = try await peer.waitFor("Tunnel") { $0.event == "link" }
        _ = try await peer.command(["cmd": "openMailbox"])
        _ = try await peer.command(["cmd": "profile", "to": me.myKey])
        try await eventually("Hinweis gespeichert") { await me.contact(peerKey)?.mailboxes.count == 1 }
        let sent = try await peer.command(["cmd": "send", "to": me.myKey, "id": "m-1", "text": "Bist du da?"])
        _ = try await peer.waitFor("DONE für m-1") { $0.event == "done" && $0.str("id") == sent.str("envelopeId") }
        return Setup(peer: peer, peerKey: peerKey, node: node, config: config, keys: keys, secret: secret, me: me, dir: dir)
    }

    /// Wie AppModel.reply: erst gelesen, dann die Antwort, dann warten. Liegt danach beides im Postfach der Gegenstelle?
    private func replyAndCheck(_ m: Messenger, _ s: Setup, within seconds: TimeInterval) async throws {
        let from = s.peer.events.count
        let started = Date()
        let since = Store.now()
        await m.markRead(chat: s.peerKey)
        let id = try await m.sendText("Ja, gleich", to: s.peerKey)
        let delivered = await m.deliverNow(since: since)
        XCTAssertTrue(delivered, "beim Fertigmelden ist alles draußen")
        XCTAssertLessThan(Date().timeIntervalSince(started), seconds)
        let status = await m.status(id, chat: s.peerKey)
        XCTAssertEqual(status, .sent)

        _ = try await s.peer.command(["cmd": "fetchMailbox"])
        let read = try await s.peer.waitFor("Lesebestätigung", from: from) { $0.event == "payload" && $0.str("type") == "read" }
        XCTAssertEqual(read.dict("fields")["ids"] as? [String], ["m-1"])
        XCTAssertEqual(read.str("via"), "mailbox")
        let reply = try await s.peer.waitFor("Antwort", from: from) { $0.event == "payload" && $0.str("type") == "msg" }
        XCTAssertEqual(reply.dict("fields").str("id"), id)
        XCTAssertEqual(reply.str("via"), "mailbox")
    }

    private func leave(_ s: Setup) async throws {
        _ = try await s.peer.command(["cmd": "disconnect"])
        try await eventually("Tunnel zu") { await !s.me.connectionStatus().linked.contains(s.peerKey) }
        _ = try await s.peer.command(["cmd": "connect", "watch": [], "quiet": true])
    }

    /// Die App war beendet: iOS startet sie für den Knopf, noch ist kein Node verbunden.
    func testReplyAfterColdStart() async throws {
        let s = try await setUpChat()
        defer { s.peer.stop(); try? FileManager.default.removeItem(at: s.dir) }
        try await leave(s)
        await s.me.stop()

        let woken = try Messenger(identity: s.keys, mailboxSecret: s.secret, configuration: s.config)
        await woken.startUnseen()
        await woken.start()
        try await replyAndCheck(woken, s, within: 10)
        await woken.stop()
    }

    /// Die App schlief: Die Erweiterung hat sich für den Weckruf mit demselben Schlüssel angemeldet, der Node trennte die Verbindung
    /// der App.
    func testReplyAfterExtensionTookTheConnection() async throws {
        let s = try await setUpChat()
        defer { s.peer.stop(); try? FileManager.default.removeItem(at: s.dir) }
        try await leave(s)
        let other = MessengerConfiguration(databasePath: nil, nodes: [s.node], allowLocalNodes: true)
        let extensionCore = try Messenger(identity: s.keys, mailboxSecret: s.secret, configuration: other)
        await extensionCore.setProfileName("iPhone")
        await extensionCore.start()
        try await eventually("Erweiterung verbunden") { await extensionCore.connectionStatus().nodes == [s.node] }
        await extensionCore.stop()

        try await replyAndCheck(s.me, s, within: 12)
        await s.me.stop()
    }

    /// Die App schlief länger: Verbindung zum Node und Tunnel zum Gegenüber sind tot, sehen aber noch offen aus.
    func testReplyOverSilentConnections() async throws {
        let s = try await setUpChat()
        defer { s.peer.stop(); try? FileManager.default.removeItem(at: s.dir) }
        let muted = try await s.peer.command(["cmd": "mute", "key": s.me.myKey])
        XCTAssertGreaterThan(muted.int("links"), 0)
        let linked = await s.me.connectionStatus().linked.contains(s.peerKey)
        XCTAssertTrue(linked, "der Tunnel gilt noch als offen")

        try await replyAndCheck(s.me, s, within: 15)
        await s.me.stop()
    }
}
