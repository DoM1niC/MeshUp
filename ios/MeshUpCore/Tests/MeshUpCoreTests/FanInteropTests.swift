import Foundation
import XCTest
@testable import MeshUpCore

/// Sammel-Ablage Ende-zu-Ende gegen einen lokal gestarteten Mesh-Node aus relay/ (mbox-fan, Blob am Eintrag) und die Gegenstelle
/// aus Tests/Interop/peer.js (spricht Payload.Shared wie die App). Nie gegen einen öffentlichen Node; ohne Node.js übersprungen.
final class FanInteropTests: XCTestCase {

    /// Gruppennachricht von Swift an zwei Mitglieder, die beide nicht erreichbar sind: ein Blob, zwei kleine Einträge in einer
    /// Anfrage. Die Gegenstelle holt ab, öffnet den Blob und meldet den Zustellweg mit der Quittung des ersetzten Umschlags; das
    /// zweite Mitglied (Swift) startet neu, holt ab, sieht die Nachricht einmal – der Absender hat für beide ✓✓.
    func testGroupMessageFansOutToTwoMembersAndBothTick() async throws {
        let peer = try JSPeer.start()
        defer { peer.stop() }
        let ready = try await peer.waitFor("Node bereit") { $0.event == "ready" }
        let port = ready.int("port")
        let peerKey = ready.str("key")
        let node = "127.0.0.1:\(port)"
        let config = { (db: String?) in
            MessengerConfiguration(databasePath: db, nodes: [node], allowLocalNodes: true,
                                   mailbox: MailboxPolicy(contentDelay: 0, receiptDelay: 0, courierInterval: 0.5))
        }
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("meshup-fan-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let bKeys = KeyPair.generate()
        let bSecret = Crypto.randomBytes(32)
        let bPath = dir.appendingPathComponent("b.sqlite").path

        let a = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config(nil))
        let b = try Messenger(identity: bKeys, mailboxSecret: bSecret, configuration: config(bPath))
        await a.setProfileName("Ada")
        await b.setProfileName("Bob")
        await a.start()
        await b.start()
        defer { Task { await a.stop() } }
        try await eventually("Postfächer") {
            let ma = await a.ownMailboxes()
            let mb = await b.ownMailboxes()
            return ma == [node] && mb == [node]
        }

        // Kontakte: Bob (Swift) über den Tunnel, die Gegenstelle mit Profil samt Hinweis „nimmt Sammel-Ablagen an“.
        try await a.addContact(await b.contactCard())
        try await b.addContact(await a.contactCard())
        try await eventually("Bobs Hinweis mit shared") { await a.contact(b.myKey)?.mailboxes.first?.shared == true }
        try await a.addContact(ContactCard(key: peerKey, name: "Anna"))
        _ = try await peer.command(["cmd": "connect", "watch": [a.myKey]])
        let intro = try await peer.waitFor("Vorstellung") { $0.event == "payload" && $0.str("type") == "profile" }
        let adaHint = try XCTUnwrap((intro.dict("fields")["mailboxes"] as? [[String: Any]])?.first)
        XCTAssertEqual(adaHint["shared"] as? Bool, true, "eigene Hinweise kündigen die Sammel-Ablage an")
        let opened = try await peer.command(["cmd": "openMailbox"])
        XCTAssertEqual(opened["ok"] as? Bool, true)
        _ = try await peer.command(["cmd": "profile", "to": a.myKey, "shared": true])
        try await eventually("Annas Hinweis mit shared") { await a.contact(peerKey)?.mailboxes.first?.shared == true }

        let group = try await a.createGroup(name: "Verein", members: [b.myKey, peerKey])
        try await eventually("Gruppe bei Bob") { await b.group(group) != nil }

        // Beide weg: Ada legt gesammelt ab.
        await b.stop()
        _ = try await peer.command(["cmd": "disconnect"])
        try await eventually("Tunnel zu") {
            let linked = await a.connectionStatus().linked
            return !linked.contains(b.myKey) && !linked.contains(peerKey)
        }
        let before = try await peer.command(["cmd": "mailboxStats"])
        let id = try await a.sendText("Treffen um acht", to: group)
        var stats: [String: Any] = [:]
        try await eventually("mbox-fan am Node", timeout: 15) {
            stats = (try? await peer.command(["cmd": "mailboxStats"])) ?? [:]
            return stats.int("fanned") > before.int("fanned")
        }
        XCTAssertEqual(stats.int("fanItems") - before.int("fanItems"), 2, "ein Blob, zwei Einträge in einer Anfrage")
        XCTAssertEqual(stats.int("blobs"), 1)
        try await eventually("✓ für beide") {
            let r = a.store.groupReceipts(chat: group, messageId: id)
            return r[b.myKey] == .sent && r[peerKey] == .sent
        }

        // Die Gegenstelle holt ab: kleiner Umschlag samt Blob, Inhalt wie vom Absender, ersetzt den gewöhnlichen.
        _ = try await peer.command(["cmd": "connect", "watch": [], "quiet": true])
        _ = try await peer.command(["cmd": "fetchMailbox"])
        let shared = try await peer.waitFor("Sammel-Ablage bei der Gegenstelle") {
            $0.event == "payload" && $0.str("via") == "mailbox-shared" && $0.str("type") == "msg" && $0.dict("fields").str("id") == id
        }
        XCTAssertEqual(shared.str("sender"), a.myKey)
        XCTAssertEqual(shared.dict("fields").str("text"), "Treffen um acht")
        XCTAssertEqual(shared.dict("fields").str("groupId"), group)
        let replaced = shared.str("envelopeId")
        XCTAssertEqual([replaced.count, shared.str("ackSecret").count], [32, 64])
        XCTAssertNotEqual(replaced, shared.str("smallId"))
        XCTAssertNotNil(a.store.envelope(replaced), "der gewöhnliche Umschlag wartet beim Absender")
        let route: [String: Any] = ["type": "route", "entries": [["envelope": replaced, "via": 5, "hops": shared.int("hops"), "ack": shared.str("ackSecret")]]]
        let put = try await peer.command(["cmd": "putMailbox", "to": a.myKey, "hint": adaHint, "payload": route])
        XCTAssertEqual(put.str("status"), "stored")
        try await eventually("✓✓ für die Gegenstelle") { a.store.groupReceipts(chat: group, messageId: id)[peerKey] == .delivered }
        XCTAssertNil(a.store.envelope(replaced), "nach der Quittung verworfen")

        // Bob startet neu und holt ab; der gewöhnliche Umschlag geht vorerst nicht über den Tunnel am Node (10 Minuten).
        let bob = try Messenger(identity: bKeys, mailboxSecret: bSecret, configuration: config(bPath))
        await bob.start()
        defer { Task { await bob.stop() } }
        try await eventually("bei Bob") { await bob.messages(chat: group).contains { $0.id == id && $0.text == "Treffen um acht" && !$0.outgoing } }
        try await eventually("✓✓ für Bob") { a.store.groupReceipts(chat: group, messageId: id)[bob.myKey] == .delivered }
        let bobs = await bob.messages(chat: group).filter { $0.id == id }
        XCTAssertEqual(bobs.count, 1)
        XCTAssertTrue(a.store.mailboxCandidates(recipient: bob.myKey, now: Store.now()).allSatisfy { $0.messageId?.hasSuffix(id) != true })
    }

    /// Andersherum: Die Gegenstelle legt wie die App gesammelt in Swifts Postfach ab. Swift öffnet den Blob, zeigt die Nachricht,
    /// meldet den Zustellweg mit der Quittung des ersetzten Umschlags – und quittiert ihn per DONE, wenn er doch noch kommt.
    func testSharedDepositFromThePeerOpensOnceAndAcksTheReplacedEnvelope() async throws {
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
        try await eventually("eigenes Postfach") { await me.ownMailboxes() == [node] }
        try await me.addContact(ContactCard(key: peerKey, name: "Anna"))
        _ = try await peer.command(["cmd": "connect", "watch": [me.myKey]])
        let intro = try await peer.waitFor("Vorstellung") { $0.event == "payload" && $0.str("type") == "profile" }
        let hint = try XCTUnwrap((intro.dict("fields")["mailboxes"] as? [[String: Any]])?.first)
        XCTAssertEqual(hint["shared"] as? Bool, true)

        // Zwei Ziele (Swift und ein zweites, unbekanntes Postfach): ein Blob, zwei Einträge.
        let other = MailboxKeys.hint(master: Crypto.randomBytes(32), node: node, nodeKey: Crypto.randomBytes(32), contact: Crypto.randomBytes(32))
        let otherHint: [String: Any] = ["id": other.id.hex, "label": other.label.hex, "token": other.token.hex]
        let fan = try await peer.command(["cmd": "fanMailbox",
                                          "targets": [["to": me.myKey, "hint": hint], ["to": KeyPair.generate().publicKey.hex, "hint": otherHint]],
                                          "payload": ["type": "msg", "id": "m-fan-1", "text": "Für alle"]])
        XCTAssertEqual(fan.str("blob"), "stored")
        XCTAssertEqual(fan["status"] as? [String], ["stored", "gone"])
        let held = try XCTUnwrap((fan["envelopes"] as? [[String: Any]])?.first)
        let replaced = held.str("envelopeId")

        // Swift holt ab (mbox-new): Nachricht da, Grabstein für den ersetzten Umschlag, Weg samt Quittung zurück.
        try await eventually("aus der Sammel-Ablage") { await me.messages(chat: peerKey).contains { $0.id == "m-fan-1" && $0.text == "Für alle" } }
        let tomb = try XCTUnwrap(me.store.tombstone(replaced))
        XCTAssertEqual(tomb.ackSecret?.count, 32)
        let report = try await peer.waitFor("Zustellweg für den ersetzten Umschlag", timeout: 15) { e in
            guard e.event == "payload", e.str("type") == "route", let entries = e.dict("fields")["entries"] as? [[String: Any]] else { return false }
            return entries.contains { $0["envelope"] as? String == replaced && ($0["via"] as? Int) == 5 && ($0["ack"] as? String)?.count == 64 }
        }
        XCTAssertEqual(report.str("sender"), me.myKey)

        // Der gewöhnliche Umschlag kommt doch noch über den Tunnel: nur DONE, keine zweite Nachricht.
        _ = try await peer.command(["cmd": "sendHeld", "envelopeId": replaced])
        _ = try await peer.waitFor("DONE für den ersetzten Umschlag") { $0.event == "done" && $0.str("id") == replaced }
        let all = await me.messages(chat: peerKey).filter { $0.id == "m-fan-1" }
        XCTAssertEqual(all.count, 1)
    }
}
