import Foundation
import XCTest
@testable import MeshUpCore

/// Lesestand je Mitglied wie bei Element (Networks/NetReadFaces.swift, Port von NetReadMarksTest.kt): nur Matrix-Gruppen, nur nach
/// vorn, „+N“ ab dem fünften Leser – und der Weg durch den echten Kern (Bestätigungen der Bridge → Leser je Nachricht).
final class NetReadMarksTests: XCTestCase {
    private func chat(_ network: String, kind: String = "group") -> NetChatInfo {
        NetChatInfo(id: "x:ac8bed5d:chat", bridge: "b", remoteId: "!r:3dns.eu", network: network, kind: kind, title: "Raum", createdAt: 0)
    }

    func testOnlyMatrixGroups() {
        XCTAssertTrue(NetReadMarkRules.shown(chat("matrix")))
        XCTAssertTrue(NetReadMarkRules.shown(chat("matrix", kind: "channel")))
        // Einzelchat, Status, andere Netze (Bestätigung nur an den Absender), ohne Chat: nicht.
        XCTAssertFalse(NetReadMarkRules.shown(chat("matrix", kind: "dm")))
        XCTAssertFalse(NetReadMarkRules.shown(chat("matrix", kind: NetStoryRules.kindStatus)))
        XCTAssertFalse(NetReadMarkRules.shown(chat("whatsapp")))
        XCTAssertFalse(NetReadMarkRules.shown(chat("signal")))
        XCTAssertFalse(NetReadMarkRules.shown(nil))
    }

    func testOnlyForward() {
        XCTAssertTrue(NetReadMarkRules.advances(current: nil, time: 100))
        XCTAssertTrue(NetReadMarkRules.advances(current: 100, time: 101))
        // Dieselbe Nachricht noch einmal behält die erste Lesezeit; eine ältere setzt nicht zurück.
        XCTAssertFalse(NetReadMarkRules.advances(current: 100, time: 100))
        XCTAssertFalse(NetReadMarkRules.advances(current: 100, time: 99))
    }

    func testOverflowAfterFourFaces() {
        XCTAssertEqual(NetReadMarkRules.maxFaces, 4)
        XCTAssertEqual(NetReadMarkRules.overflow(0), 0)
        XCTAssertEqual(NetReadMarkRules.overflow(4), 0)
        XCTAssertEqual(NetReadMarkRules.overflow(5), 1)
        XCTAssertEqual(NetReadMarkRules.overflow(21), 17)
    }

    func testAlbumFacesOncePerReaderNewestFirst() {
        let marks = ["a": [NetReadFace(key: "anna", name: "Anna", readAt: 5)],
                     "b": [NetReadFace(key: "ben", name: "Ben", readAt: 9), NetReadFace(key: "anna", name: "Anna", readAt: 3)]]
        XCTAssertEqual(NetReadMarkRules.faces(["a"], in: marks).map(\.key), ["anna"])
        XCTAssertEqual(NetReadMarkRules.faces(["a", "b"], in: marks).map(\.key), ["ben", "anna"])
        XCTAssertEqual(NetReadMarkRules.faces(["a", "b"], in: marks).last?.readAt, 5)
        XCTAssertTrue(NetReadMarkRules.faces(["c"], in: marks).isEmpty)
    }

    // ---------------------------------------------------------------- Durch den Kern

    private struct Peer {
        let keys: KeyPair
        let core: Messenger
        var key: String { core.myKey }
    }

    private static let owner = "@a_00000000:bridge.meshup.invalid"
    private static let anna = "@anna:3dns.eu"
    private static let ben = "@ben:3dns.eu"

    private func peer(_ name: String) async throws -> Peer {
        let keys = KeyPair.generate()
        let core = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await core.setProfileName(name)
        return Peer(keys: keys, core: core)
    }

    private func deliver(_ from: Peer, _ to: Peer, open: Bool = true) async throws {
        for e in from.core.store.mailboxCandidates(recipient: to.key, now: Store.now()) {
            let opened = try EnvelopeCrypto.open(to.keys, try Envelope.decode(e.data))
            if open {
                let arrival = EnvelopeArrival(envelopeId: e.id, via: .relay, fromSender: true, hops: 1, expiresAt: e.expiresAt, mailbox: false, ack: nil)
                try await to.core.envelopeOpened(sender: from.key, payload: opened.payload, arrival: arrival)
            }
            from.core.store.deleteEnvelope(e.id)
        }
    }

    private func bridgeSends(_ bridge: Peer, _ phone: Peer, _ payloads: [NetPayload]) async throws {
        for p in payloads { _ = try await bridge.core.seal(.net(p), to: phone.key, messageId: nil) }
        try await deliver(bridge, phone)
    }

    func testReadersPerMessageInMatrixGroups() async throws {
        let phone = try await peer("Dominic"), bridge = try await peer("Bridge")
        func b64(_ d: Data) -> String {
            d.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        }
        _ = await phone.core.pairBridge("meshup://bridge?k=\(b64(bridge.keys.publicKey))&s=\(b64(Crypto.randomBytes(16)))&n=Bridge&v=1")
        try await deliver(phone, bridge, open: false)
        var hello = NetHello()
        hello.owner = Self.owner
        hello.networks = [NetNetwork(id: "matrix", displayName: "Matrix"), NetNetwork(id: "whatsapp", displayName: "WhatsApp")]
        var room = NetChat(chatId: "!raum:3dns.eu", network: "matrix", kind: "group")
        room.name = "Raum"
        room.members = [NetMember(id: Self.owner), NetMember(id: Self.anna, name: "Anna"), NetMember(id: Self.ben, name: "Ben")]
        var wa = NetChat(chatId: "!wa:bridge.meshup.invalid", network: "whatsapp", kind: "group")
        wa.members = room.members
        try await bridgeSends(bridge, phone, [.hello(hello), .chat(room), .chat(wa)])
        let chat = NetIds.chat(bridge.key, room.chatId)
        let waChat = NetIds.chat(bridge.key, wa.chatId)

        func ownMessage(_ text: String, in remote: String, local: String, event: String) async throws -> String {
            let id = try await phone.core.sendText(text, to: local)
            try await deliver(phone, bridge, open: false)
            try await bridgeSends(bridge, phone, [.ack(NetAck(chatId: remote, ok: true, txn: id, eventId: event))])
            return id
        }
        let first = try await ownMessage("Eins", in: room.chatId, local: chat, event: "$m1")
        try await Task.sleep(nanoseconds: 5_000_000)
        let second = try await ownMessage("Zwei", in: room.chatId, local: chat, event: "$m2")
        _ = try await ownMessage("Drei", in: wa.chatId, local: waChat, event: "$w1")

        // Ben bis zur ersten, Anna bis zur zweiten (später): je Nachricht der Leser, der dort steht.
        try await bridgeSends(bridge, phone, [.receipt(NetReceipt(chatId: room.chatId, reader: Self.ben, upTo: "$m1", at: Store.now() - 2000)),
                                              .receipt(NetReceipt(chatId: room.chatId, reader: Self.anna, upTo: "$m2", at: Store.now() - 1000)),
                                              .receipt(NetReceipt(chatId: wa.chatId, reader: Self.anna, upTo: "$w1"))])
        var faces = await phone.core.netReadFaces(chat: chat)
        XCTAssertEqual(faces[first]?.map(\.name), ["Ben"])
        XCTAssertEqual(faces[second]?.map(\.name), ["Anna"])
        // Ben liest weiter: er rückt zur zweiten, dort zuletzt gelesen zuerst.
        try await bridgeSends(bridge, phone, [.receipt(NetReceipt(chatId: room.chatId, reader: Self.ben, upTo: "$m2"))])
        faces = await phone.core.netReadFaces(chat: chat)
        XCTAssertNil(faces[first])
        XCTAssertEqual(faces[second]?.map(\.name), ["Ben", "Anna"])
        // WhatsApp: keine Leser an der Nachricht (Bestätigung nur an den Absender).
        let waFaces = await phone.core.netReadFaces(chat: waChat)
        XCTAssertTrue(waFaces.isEmpty)
        XCTAssertFalse(phone.core.store.netReadMarks(chat: waChat).isEmpty, "gemerkt wird es trotzdem (für die blauen Haken)")
        // Eigene Lesebestätigungen aus: keine.
        var privacy = await phone.core.privacy
        privacy.readReceipts = false
        await phone.core.setPrivacy(privacy)
        let hidden = await phone.core.netReadFaces(chat: chat)
        XCTAssertTrue(hidden.isEmpty)
    }
}
