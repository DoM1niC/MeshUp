import Foundation
import XCTest
@testable import MeshUpCore

/// Auswahl mehrerer Nachrichten (ChatScreen der App): was Stern, Kopieren, Weiterleiten und „Für alle löschen“ erlauben, und dass
/// weitergeleitete Teile eines Albums beim Ziel wieder ein Album sind (ForwardAlbums.kt).
final class SelectionTests: XCTestCase {
    private struct Peer {
        let keys: KeyPair
        let core: Messenger
        var key: String { core.myKey }
    }

    private func peer(_ name: String) async throws -> Peer {
        let keys = KeyPair.generate()
        let core = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await core.setProfileName(name)
        return Peer(keys: keys, core: core)
    }

    @discardableResult
    private func deliver(_ from: Peer, _ to: Peer) async throws -> Int {
        let pending = from.core.store.mailboxCandidates(recipient: to.key, now: Store.now())
        for e in pending {
            let opened = try EnvelopeCrypto.open(to.keys, try Envelope.decode(e.data))
            let arrival = EnvelopeArrival(envelopeId: e.id, via: .relay, fromSender: true, hops: 1, expiresAt: e.expiresAt, mailbox: false, ack: nil)
            try await to.core.envelopeOpened(sender: from.key, payload: opened.payload, arrival: arrival)
            await from.core.envelopeDelivered(e)
            from.core.store.deleteEnvelope(e.id)
        }
        return pending.count
    }

    private func msg(_ id: String, text: String = "t", at: Int64 = 1, outgoing: Bool = false, kind: MessageKind = .text, deleted: Bool = false,
                     media: MessageMedia? = nil) -> ChatMessage {
        var m = ChatMessage(id: id, chat: "c", outgoing: outgoing, kind: kind, text: text, sentAt: at, receivedAt: at, status: .delivered, read: true,
                            replyTo: nil, expiresAt: 0, edited: false, deleted: deleted)
        m.media = media
        return m
    }

    func testWhatTheSelectionAllows() {
        var once = MessageMedia()
        once.viewOnce = .init(kind: .photo)
        var request = MessageMedia()
        request.locationRequest = .init(until: 1)
        var poll = msg("p")
        poll.poll = PollInfo(options: ["a", "b"], multiple: false)

        XCTAssertTrue(SelectionRules.canStar(msg("a")))
        XCTAssertFalse(SelectionRules.canStar(msg("a", kind: .system)), "Hinweise und Anrufe nicht")
        XCTAssertFalse(SelectionRules.canStar(msg("a", deleted: true)))
        XCTAssertFalse(SelectionRules.canStar(msg("a", media: once)), "„Einmal ansehen“ nicht")

        XCTAssertTrue(SelectionRules.isForwardable(msg("a")))
        XCTAssertFalse(SelectionRules.isForwardable(msg("a", media: once)))
        XCTAssertFalse(SelectionRules.isForwardable(msg("a", media: request)))
        XCTAssertFalse(SelectionRules.isForwardable(poll))
        XCTAssertFalse(SelectionRules.isForwardable(msg("a", kind: .system)))

        // Kopieren: in der Reihenfolge des Chats, Zeile für Zeile; Gelöschtes und Leeres nicht.
        let copied = SelectionRules.copyText([msg("a", text: "eins", at: 1), msg("b", text: "zwei", at: 2), msg("c", text: "", at: 3),
                                              msg("d", text: "weg", at: 4, deleted: true)])
        XCTAssertEqual(copied, "eins\nzwei")
        XCTAssertNil(SelectionRules.copyText([msg("a", media: once)]))

        // Für alle löschen: nur, wenn es für alle Ausgewählten geht.
        XCTAssertTrue(SelectionRules.canDeleteForEveryone([msg("a", outgoing: true), msg("b", outgoing: true)]))
        XCTAssertFalse(SelectionRules.canDeleteForEveryone([msg("a", outgoing: true), msg("b")]))
        XCTAssertTrue(SelectionRules.canDeleteForEveryone([msg("a", outgoing: true), msg("b")], moderatable: ["b"]))
        XCTAssertFalse(SelectionRules.canDeleteForEveryone([msg("a", outgoing: true, deleted: true)]))
        XCTAssertFalse(SelectionRules.canDeleteForEveryone([msg("a", outgoing: true, kind: .system)]))
        XCTAssertFalse(SelectionRules.canDeleteForEveryone([]))
    }

    func testAlbumPartsStayAnAlbum() {
        func part(_ id: String, album: String?, sticker: Bool = false, video: Bool = false) -> ChatMessage {
            var media = MessageMedia()
            if let album { media.album = .init(id: album, index: 0, count: 3) }
            if sticker { media.sticker = .init(id: "s", emoji: "🙂") }
            var m = msg(id, media: media)
            if video {
                m.media?.file = .init(fileId: "f\(id)", name: "v.mp4", mime: "video/mp4", size: 10)
            } else {
                m.hasImage = true
            }
            return m
        }
        var n = 0
        let plan = ForwardAlbums.plan([part("1", album: "A"), part("2", album: "A", video: true), part("3", album: nil), part("4", album: "B"),
                                       part("5", album: "A", sticker: true)],
                                      isVideo: ForwardAlbums.isVideo) { n += 1; return "neu\(n)" }
        XCTAssertEqual(plan[0], AlbumInfo(id: "neu1", index: 0, count: 2, videos: 1))
        XCTAssertEqual(plan[1], AlbumInfo(id: "neu1", index: 1, count: 2, videos: 1))
        XCTAssertNil(plan[2], "ohne Album")
        XCTAssertNil(plan[3], "einzelner Teil eines Albums: kein Album")
        XCTAssertNil(plan[4], "Sticker nie")
        XCTAssertEqual(n, 1)
    }

    /// Zusammen angekommen (gleiche Millisekunde): Es zählt die Reihenfolge im Chat, nicht die der Auswahl und nicht die zufällige ID.
    func testSameMillisecondKeepsTheChatOrder() async throws {
        let bob = try await peer("Bob")
        let ids = ["z", "m", "a", "q", "b"]
        for id in ids {
            bob.core.store.insert(ChatMessage(id: id, chat: "c", outgoing: false, kind: .text, text: id, sentAt: 5, receivedAt: 5, status: .delivered,
                                              read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false))
        }
        let chat = bob.core.store.messages(chat: "c")
        XCTAssertEqual(chat.map(\.id), ids)
        XCTAssertEqual(bob.core.store.inChatOrder(chat.reversed()).map(\.id), ids)
        XCTAssertEqual(bob.core.store.inChatOrder([chat[3], chat[0], chat[2]]).map(\.id), ["z", "a", "q"])
    }

    /// Albumteile gehen dem ersten um ihren Index voraus: Was gleich danach kommt, steht trotzdem dahinter.
    func testTextRightAfterAnAlbumStaysBehindIt() async throws {
        let store = try await peer("Bob").core.store
        func add(_ id: String, _ at: Int64) {
            store.insert(ChatMessage(id: id, chat: "c", outgoing: false, kind: .text, text: id, sentAt: 5, receivedAt: at, status: .delivered,
                                     read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false))
        }
        for i in 0..<3 { add("bild\(i)", 1000 + Int64(i)) }
        add("text", store.arrivalTime(chat: "c", now: 1001))
        XCTAssertEqual(store.messages(chat: "c", now: 0).map(\.id), ["bild0", "bild1", "bild2", "text"])
        XCTAssertEqual(store.arrivalTime(chat: "c", now: 2000), 2000)
        let early = 1000 - Store.albumLeadMs - 1
        XCTAssertEqual(store.arrivalTime(chat: "c", now: early), early, "Uhr verstellt: nicht mitziehen")
        XCTAssertEqual(store.arrivalTime(chat: "anderer", now: 1001), 1001)
    }

    func testForwardingSeveralMessagesKeepsTheOrderAndTheAlbum() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob"), carol = try await peer("Carol")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        _ = await bob.core.ensureContact(alice.key, name: "Alice")
        _ = await bob.core.ensureContact(carol.key, name: "Carol")
        _ = await carol.core.ensureContact(bob.key, name: "Bob")
        let photos = (0..<3).map { AlbumItem.photo(jpeg: Data(repeating: UInt8(10 + $0), count: 200), width: 20, height: 10, caption: "Bild \($0)") }
        let ids = try await alice.core.sendAlbum(photos, to: bob.key)
        _ = try await alice.core.sendText("Und noch Text", to: bob.key)
        try await deliver(alice, bob)

        let got = bob.core.store.messages(chat: alice.key).filter { $0.kind != .system }
        XCTAssertEqual(got.count, 4)
        // Ausgewählt: Text, dann Teil 3 und Teil 1 (Reihenfolge der Auswahl egal).
        let selected = [got.first { $0.text == "Und noch Text" }!, got.first { $0.id == ids[2] }!, got.first { $0.id == ids[0] }!]
        let failed = try await bob.core.forward(selected, to: [carol.key])
        XCTAssertEqual(failed, 0)
        try await deliver(bob, carol)

        let fwd = carol.core.store.messages(chat: bob.key).filter { $0.kind != .system }
        XCTAssertEqual(fwd.map(\.text), ["Bild 0", "Bild 2", "Und noch Text"], "in der Reihenfolge des Chats")
        XCTAssertTrue(fwd.allSatisfy(\.forwarded))
        let albums = fwd.compactMap { $0.media?.album }
        XCTAssertEqual(albums.count, 2)
        XCTAssertEqual(Set(albums.map(\.id)).count, 1, "ein neues Album")
        XCTAssertNotEqual(albums[0].id, got.first { $0.id == ids[0] }?.media?.album?.id)
        XCTAssertEqual(albums.map(\.index), [0, 1])
        XCTAssertEqual(albums.map(\.count), [2, 2])
        XCTAssertEqual(carol.core.store.image(chat: bob.key, id: fwd[1].id), Data(repeating: 12, count: 200))
    }
}
