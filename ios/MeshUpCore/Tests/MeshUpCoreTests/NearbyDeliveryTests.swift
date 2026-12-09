import Foundation
import XCTest
@testable import MeshUpCore

/// „In der Nähe“ (verbundene Konten, feste Adressen) und „Warum noch nicht zugestellt?“ (PendingReasons der App).
final class NearbyDeliveryTests: XCTestCase {
    private let me = String(repeating: "a", count: 64)
    private let bea = String(repeating: "b", count: 64)
    private let cem = String(repeating: "c", count: 64)
    private let beaPhone = String(repeating: "d", count: 64)

    // ---------------------------------------------------------------- Feste Adressen

    func testParseAddressLikeApp() {
        XCTAssertTrue(LanTransport.parseAddress("10.0.0.5")! == ("10.0.0.5", 47474))
        XCTAssertTrue(LanTransport.parseAddress(" host.tailnet:4000 ")! == ("host.tailnet", 4000))
        XCTAssertTrue(LanTransport.parseAddress("[fd00::1]:5000")! == ("fd00::1", 5000))
        XCTAssertTrue(LanTransport.parseAddress("[fd00::1]")! == ("fd00::1", 47474))
        XCTAssertTrue(LanTransport.parseAddress("fd00::1")! == ("fd00::1", 47474), "IPv6 ohne Klammern: alles ist der Host")
        XCTAssertNil(LanTransport.parseAddress(""))
        XCTAssertNil(LanTransport.parseAddress("host:0"))
        XCTAssertNil(LanTransport.parseAddress("host:70000"))
        XCTAssertNil(LanTransport.parseAddress("host:abc"))
        XCTAssertNil(LanTransport.parseAddress("[fd00::1"))
    }

    func testFixedBackoffLikeConnectSchedule() {
        XCTAssertEqual(LanTransport.fixedBackoff(0), 4)
        XCTAssertEqual(LanTransport.fixedBackoff(1), 8)
        XCTAssertEqual(LanTransport.fixedBackoff(4), 64)
        XCTAssertEqual(LanTransport.fixedBackoff(5), 120)
        XCTAssertEqual(LanTransport.fixedBackoff(30), 120)
    }

    func testFixedAddressesAreRemembered() async throws {
        let m = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        let ok = await m.connect(address: "127.0.0.1:1", remember: true)
        XCTAssertFalse(ok, "ohne WLAN-Transport keine Verbindung – gemerkt wird trotzdem")
        _ = await m.connect(address: "127.0.0.1:1", remember: true)
        _ = await m.connect(address: "kaputt:0", remember: true)
        var list = await m.fixedAddresses
        XCTAssertEqual(list, ["127.0.0.1:1"])
        await m.removeFixedAddress("127.0.0.1:1")
        list = await m.fixedAddresses
        XCTAssertEqual(list, [])
    }

    // ---------------------------------------------------------------- Verbundene Konten

    private func peer(_ key: String, account: String? = nil, kind: TransportKind = .lan, at: TimeInterval = 0) -> LinkedPeer {
        LinkedPeer(key: key, shortId: String(key.prefix(16)), name: "N", about: "", kind: kind, direct: false, since: Date(timeIntervalSince1970: at), account: account)
    }

    func testNearbyPeersOnePerAccountWithoutOwnAndUnknownSecondaries() {
        let listed: [String: String] = [beaPhone: bea]
        let linked = [
            peer(bea, at: 1),
            peer(beaPhone, account: bea, kind: .bluetooth, at: 2),
            peer(cem, account: me, at: 3),
            peer(String(repeating: "e", count: 64), account: String(repeating: "f", count: 64), at: 4),
            peer(String(repeating: "9", count: 64), at: 5),
        ]
        let out = Messenger.nearbyPeers(linked, myKey: me) { p in
            guard let account = p.account, account != p.key else { return p.key }
            return listed[p.key] == account ? account : nil
        }
        XCTAssertEqual(out.map(\.account), [bea, String(repeating: "9", count: 64)],
                       "Bea einmal (Hauptgerät zuerst), eigenes Konto und unbekanntes Zweitgerät nicht")
        XCTAssertEqual(out.first?.key, bea)
    }

    // ---------------------------------------------------------------- Gründe

    private func links(internet: Bool = true, nodes: MeshNodeState = .connected(["node"]), connected: [String: DeliveryVia] = [:],
                       wakeable: Set<String> = [], at: Int64 = 1_000_000) -> DeliveryLinks {
        DeliveryLinks(own: OwnLink(internet: internet, nodes: nodes), connected: connected, wakeable: wakeable, at: at)
    }

    func testReasonOrderLikeApp() {
        XCTAssertEqual(PendingReasons.reason(bea, links(internet: false, connected: [bea: .bluetooth])), .connected(.bluetooth),
                       "verbunden geht vor allem")
        XCTAssertEqual(PendingReasons.reason(bea, links(internet: false)), .noInternet)
        XCTAssertEqual(PendingReasons.reason(bea, links(nodes: .off)), .nodesOff)
        XCTAssertEqual(PendingReasons.reason(bea, links(nodes: .unreachable)), .nodeUnreachable)
        XCTAssertEqual(PendingReasons.reason(bea, links(nodes: .connecting)), .nodeConnecting)
        XCTAssertEqual(PendingReasons.reason(bea, links()), .notWakeable)
        XCTAssertEqual(PendingReasons.reason(bea, links(wakeable: [bea])), .waking)
    }

    func testInfoMailboxExpiredHandedOn() {
        let row = PendingEnvelope(chat: bea, messageId: "m1", recipient: bea, createdAt: 10, expiresAt: 2_000_000, transmitted: true, deposited: true)
        XCTAssertEqual(PendingReasons.info(row, links()), PendingInfo(reason: .inMailbox, since: 10, expiresAt: 2_000_000, handedOn: true))
        let connected = PendingReasons.info(row, links(connected: [bea: .address]))
        XCTAssertEqual(connected.reason, .connected(.address), "verbunden: geht gerade raus, nicht „im Postfach“")
        XCTAssertFalse(connected.handedOn)
        XCTAssertEqual(PendingReasons.info(row, links(at: 2_000_000)).reason, .expired)
    }

    func testByChatOldestFirst() {
        let rows = [
            PendingEnvelope(chat: "g", messageId: "m2", recipient: cem, createdAt: 50, expiresAt: 900, transmitted: false, deposited: false),
            PendingEnvelope(chat: "g", messageId: "m2", recipient: bea, createdAt: 40, expiresAt: 800, transmitted: false, deposited: false),
            PendingEnvelope(chat: "g", messageId: "m3", recipient: bea, createdAt: 60, expiresAt: 950, transmitted: false, deposited: false),
            PendingEnvelope(chat: bea, messageId: "m1", recipient: bea, createdAt: 20, expiresAt: 700, transmitted: false, deposited: false),
        ]
        let chats = PendingReasons.byChat(rows)
        XCTAssertEqual(chats.map(\.chat), [bea, "g"])
        XCTAssertEqual(chats[1], PendingChat(chat: "g", messages: 2, oldest: 40, expiresAt: 800, recipients: [bea, cem]))
        XCTAssertEqual(PendingReasons.messageCount(rows), 3)
    }

    func testSpansLikeApp() {
        XCTAssertEqual(DeliverySpan.elapsed(59_999), .now)
        XCTAssertEqual(DeliverySpan.elapsed(180_000), .minutes(3))
        XCTAssertEqual(DeliverySpan.elapsed(2 * 3_600_000 + 5), .hours(2))
        XCTAssertEqual(DeliverySpan.elapsed(47 * 3_600_000), .days(1))
        XCTAssertEqual(DeliverySpan.remaining(Envelope.ttlMs - 1000), .days(14), "frisch gesendet: läuft in 14 Tagen ab")
        XCTAssertEqual(DeliverySpan.remaining(10), .minutes(1))
        XCTAssertEqual(DeliverySpan.remaining(3_600_000), .hours(1))
    }

    // ---------------------------------------------------------------- Speicher

    func testPendingEnvelopesDirectAndGroup() throws {
        let store = try Store(path: nil)
        func message(_ id: String, chat: String, outgoing: Bool = true) -> ChatMessage {
            ChatMessage(id: id, chat: chat, outgoing: outgoing, kind: .text, text: "x", sentAt: 1, receivedAt: 1, status: .pending, read: true,
                        replyTo: nil, expiresAt: 0, edited: false, deleted: false)
        }
        func envelope(_ id: String, to recipient: String, tag: String?, mailbox: Int = MailboxState.open) -> StoredEnvelope {
            StoredEnvelope(id: id, tag: "t", ackHash: "h", createdAt: 100, expiresAt: 900, hops: 0, data: Data([1]), recipient: recipient,
                           messageId: tag, storedAt: 100, transmitted: false, mailbox: mailbox)
        }
        _ = store.insert(message("m1", chat: bea))
        _ = store.insert(message("g1", chat: "group"))
        try store.insert(envelope("e1", to: bea, tag: "m1", mailbox: MailboxState.deposited))
        try store.insert(envelope("e2", to: bea, tag: Messenger.groupEnvelopeTag(chat: "group", messageId: "g1")))
        try store.insert(envelope("e3", to: cem, tag: Messenger.groupEnvelopeTag(chat: "group", messageId: "g1")))
        try store.insert(envelope("e4", to: bea, tag: receiptTag))
        try store.insert(envelope("e5", to: cem, tag: nil))

        let rows = store.pendingEnvelopes().sorted { ($0.chat, $0.recipient) < ($1.chat, $1.recipient) }
        XCTAssertEqual(rows.map(\.chat), [bea, "group", "group"])
        XCTAssertEqual(rows.map(\.recipient), [bea, bea, cem])
        XCTAssertTrue(rows[0].deposited)
        XCTAssertFalse(rows[1].deposited)
        XCTAssertEqual(store.pendingEnvelopes(chat: "group", messageId: "g1").count, 2)
        XCTAssertEqual(store.pendingEnvelopes(chat: bea, messageId: "g1").count, 0)
        XCTAssertEqual(store.envelopeCount() - rows.count, 2, "Bestätigung und Profil zählen als kleine Meldungen")
    }
}
