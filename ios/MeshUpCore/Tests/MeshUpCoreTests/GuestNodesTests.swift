import Foundation
import XCTest
@testable import MeshUpCore

/// Wann die App als Gast an den Mesh-Node eines Gegenübers geht (GuestNodesTest der App) – und Ende zu Ende: zwei iOS-Clients an
/// verschiedenen lokalen Nodes finden einander als Gast, legen ins Postfach am fremden Node ab; dazu der Schalter fürs Postfach.
final class GuestNodesTests: XCTestCase {
    private let own: Set<String> = ["mesh-node1.3xd.eu:47480"]
    private let ben = String(repeating: "b1", count: 32)
    private let cleo = String(repeating: "c1", count: 32)
    private let dora = String(repeating: "d1", count: 32)
    private let now: Int64 = 100 * 60 * 60_000

    private var nodes: [String: [String]] {
        [ben: ["node-b.example:47480"], cleo: ["mesh-node1.3xd.eu:47480", "node-c.example:47480"], dora: ["node-d1.example:47480", "node-d2.example:47480"]]
    }

    private func plan(_ inputs: GuestNodes.Inputs) -> [String: Set<String>] {
        let n = nodes
        return GuestNodes.plan(inputs) { n[$0] ?? [] }
    }

    func testAFreshMessageForSomeoneOnAnotherNodeOpensAGuestNode() {
        XCTAssertEqual(plan(.init(own: own, pending: [ben: now - 1000], now: now)), ["node-b.example:47480": [ben]])
    }

    func testSharedNodesLinkedPeersAndUnknownNodesNeedNoGuest() {
        let unknown = String(repeating: "e1", count: 32)
        XCTAssertEqual(plan(.init(own: own, pending: [cleo: now, unknown: now], now: now)), [:])
        XCTAssertEqual(plan(.init(own: own, pending: [ben: now], linked: [ben], now: now)), [:])
    }

    func testCallsAndTheOpenChatAlwaysCount() {
        XCTAssertEqual(Set(plan(.init(own: own, calls: [ben], now: now)).keys), ["node-b.example:47480"])
        XCTAssertEqual(Set(plan(.init(own: own, focus: [ben], now: now)).keys), ["node-b.example:47480"])
    }

    func testOldMessagesOnlyInWakeAndRetryWindows() {
        let old = now - GuestNodes.hold - 5 * 60_000
        XCTAssertTrue(plan(.init(own: own, pending: [ben: old], now: now)).isEmpty)
        XCTAssertEqual(plan(.init(own: own, pending: [ben: old], woken: [ben: now - 60_000], now: now)).values.first, [ben], "frisch geweckt")
        let retry = now - GuestNodes.retryEvery * 3 - 30_000
        XCTAssertEqual(plan(.init(own: own, pending: [ben: retry], now: now)).values.first, [ben], "im Wiederholfenster")
    }

    func testADownNodeFallsBackToTheNextOfTheContact() {
        XCTAssertEqual(Set(plan(.init(own: own, pending: [dora: now], down: ["node-d1.example:47480"], now: now)).keys), ["node-d2.example:47480"])
    }

    func testReceiptsRideAlongButOpenNothing() {
        XCTAssertTrue(plan(.init(own: own, pending: [ben: 0], now: now)).isEmpty)
        XCTAssertEqual(plan(.init(own: own, calls: [dora], pending: [ben: 0, dora: 0], now: now)), ["node-d1.example:47480": [dora]])
    }

    func testAtMostSoManyGuestNodes() {
        let many = Dictionary(uniqueKeysWithValues: (1...20).map { (String(format: "%064x", $0), ["n\($0).example:47480"]) })
        let inputs = GuestNodes.Inputs(own: own, pending: many.mapValues { _ in now }, now: now)
        XCTAssertEqual(GuestNodes.plan(inputs) { many[$0] ?? [] }.count, GuestNodes.maxNodes)
    }

    // ---------------------------------------------------------------- Ende zu Ende

    /// Ada nutzt Node 1, Bob Node 2 – kein gemeinsamer. Die Karten nennen die Nodes; wartet etwas für Bob, geht Ada als Gast an
    /// Node 2 (und Bob für die Quittung an Node 1). Ohne „Nodes von Kontakten nutzen“ nicht. Ist Bob weg, legt Ada in sein
    /// Postfach an Node 2 ab.
    func testTwoClientsOnDifferentNodesMeetAsGuests() async throws {
        let node1 = try JSPeer.start()
        defer { node1.stop() }
        let node2 = try JSPeer.start()
        defer { node2.stop() }
        let port1 = try await node1.waitFor("Node 1 bereit") { $0.event == "ready" }.int("port")
        let port2 = try await node2.waitFor("Node 2 bereit") { $0.event == "ready" }.int("port")
        let config = { (port: Int64, db: String?) in
            MessengerConfiguration(databasePath: db, nodes: ["127.0.0.1:\(port)"], allowLocalNodes: true,
                                   mailbox: MailboxPolicy(contentDelay: 0, receiptDelay: 0, courierInterval: 0.5))
        }
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("meshup-guest-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let bKeys = KeyPair.generate()
        let bSecret = Crypto.randomBytes(32)
        let bPath = dir.appendingPathComponent("b.sqlite").path

        let a = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config(port1, nil))
        var b = try Messenger(identity: bKeys, mailboxSecret: bSecret, configuration: config(port2, bPath))
        await a.setProfileName("Ada")
        await b.setProfileName("Bob")
        await a.start()
        await b.start()
        try await eventually("Postfächer") {
            let ma = await a.ownMailboxes()
            let mb = await b.ownMailboxes()
            return !ma.isEmpty && !mb.isEmpty
        }
        // Erst ohne Gast-Nodes (Bob bleibt so – die Quittungen gehen durch Adas Tunnel).
        await a.setContactNodesEnabled(false)
        await b.setContactNodesEnabled(false)
        try await a.addContact(await b.contactCard())
        try await b.addContact(await a.contactCard())
        let first = try await a.sendText("Hallo über Node 2", to: b.myKey)
        try await Task.sleep(nanoseconds: 1_500_000_000)
        let noGuests = await a.guestNodes()
        XCTAssertTrue(noGuests.isEmpty, "ausgeschaltet: kein Gast-Node")
        let linkedEarly = await a.connectionStatus().linked
        XCTAssertFalse(linkedEarly.contains(b.myKey))

        await a.setContactNodesEnabled(true)
        try await eventually("Ada als Gast an Node 2") { await a.guestNodes() == ["127.0.0.1:\(port2)"] }
        try await eventually("Tunnel über den Gast-Node") { await a.connectionStatus().linked.contains(b.myKey) }
        try await eventually("bei Bob") { await b.messages(chat: a.myKey).contains { $0.id == first } }
        try await eventually("✓✓") { await a.status(first, chat: b.myKey) == .delivered }
        // Das eigene Postfach richtet Ada nur an ihrem Node ein, nie am Gast-Node.
        let adaBoxes = await a.ownMailboxes()
        XCTAssertEqual(adaBoxes, ["127.0.0.1:\(port1)"])

        // Bob ist weg: Ada legt in sein Postfach an Node 2 ab (✓), Bob holt nach dem Neustart ab, Ada bekommt ✓✓.
        await b.stop()
        try await eventually("Bob getrennt") { await !a.connectionStatus().linked.contains(b.myKey) }
        let later = try await a.sendText("Während du weg warst", to: b.myKey)
        try await eventually("im Postfach am fremden Node") { await a.status(later, chat: b.myKey) == .sent }
        b = try Messenger(identity: bKeys, mailboxSecret: bSecret, configuration: config(port2, bPath))
        await b.start()
        try await eventually("nach dem Neustart bei Bob") { await b.messages(chat: a.myKey).contains { $0.id == later } }
        try await eventually("✓✓ nach dem Abholen", timeout: 20) { await a.status(later, chat: b.myKey) == .delivered }
        await a.stop()
        await b.stop()
    }

    /// „Postfach auf dem Mesh-Node“ aus: Kontakte bekommen keine Hinweise mehr, der Node schließt das Postfach; wieder an: neu
    /// eingerichtet.
    func testMailboxSwitch() async throws {
        let node = try JSPeer.start()
        defer { node.stop() }
        let port = try await node.waitFor("Node bereit") { $0.event == "ready" }.int("port")
        let config = MessengerConfiguration(databasePath: nil, nodes: ["127.0.0.1:\(port)"], allowLocalNodes: true,
                                            mailbox: MailboxPolicy(contentDelay: 0, receiptDelay: 0, courierInterval: 0.5))
        let a = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        await a.setProfileName("Ada")
        await a.start()
        try await eventually("Postfach eingerichtet") { await !a.ownMailboxes().isEmpty }
        let bob = KeyPair.generate().publicKey.hex
        let before = await a.mailbox.hints(for: bob)
        XCTAssertEqual(before.count, 1)
        await a.setMailboxEnabled(false)
        let off = await a.mailboxEnabled()
        XCTAssertFalse(off)
        let boxesOff = await a.ownMailboxes()
        XCTAssertTrue(boxesOff.isEmpty)
        let hintsOff = await a.mailbox.hints(for: bob)
        XCTAssertTrue(hintsOff.isEmpty)
        try await eventually("am Node geschlossen") { a.store.setting("mailbox.closing") == nil }
        await a.setMailboxEnabled(true)
        try await eventually("wieder eingerichtet") { await !a.ownMailboxes().isEmpty }
        await a.stop()
    }
}
