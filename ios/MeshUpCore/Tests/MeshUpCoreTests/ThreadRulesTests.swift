import Foundation
import XCTest
@testable import MeshUpCore

/// Threads wie Matrix m.thread (ThreadsTest der App portiert): Rückfall-Antwort, Wurzel ohne Verschachtelung, wo es Threads gibt,
/// Prüfung eingehender Angaben – dazu mehrere Kerne ohne Netz: Medien im Thread, Rückfall-Antworten der App.
final class ThreadRulesTests: XCTestCase {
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

    private func msg(_ id: String, thread: String? = nil, kind: MessageKind = .text, deleted: Bool = false, storyId: String? = nil,
                     shared: Bool = false) -> ChatMessage {
        var m = ChatMessage(id: id, chat: "c", outgoing: false, kind: kind, text: "t", sentAt: 1, receivedAt: 1, status: .delivered, read: true,
                            replyTo: nil, expiresAt: 0, edited: false, deleted: deleted)
        m.thread = thread
        m.storyId = storyId
        m.sharedStory = shared
        return m
    }

    func testReplyInThreadOrFallback() {
        // Echte Antwort im Thread: Zitat, kein Rückfall.
        XCTAssertEqual(ThreadRules.link(root: "root", explicit: "m2", latest: "m3"), .init(root: "root", replyTo: "m2", fallback: false))
        // Ohne Antwortziel: Rückfall auf die jüngste ältere Nachricht des Threads …
        XCTAssertEqual(ThreadRules.link(root: "root", explicit: nil, latest: "m3"), .init(root: "root", replyTo: "m3", fallback: true))
        // … bzw. bei der ersten Antwort auf die Wurzel (wie Matrix is_falling_back).
        XCTAssertEqual(ThreadRules.link(root: "root", explicit: nil, latest: nil), .init(root: "root", replyTo: "root", fallback: true))
    }

    func testNoNestedThreads() {
        XCTAssertEqual(ThreadRules.rootFor(msg("m5", thread: "root")), "root")
        XCTAssertEqual(ThreadRules.rootFor(msg("m1")), "m1")
        XCTAssertEqual(ThreadRules.normalize("m5", known: msg("m5", thread: "root")), "root")
        XCTAssertEqual(ThreadRules.normalize("m1", known: msg("m1")), "m1")
        XCTAssertEqual(ThreadRules.normalize("unknown", known: nil), "unknown")
    }

    func testWhichMessagesCanStartAThread() {
        XCTAssertTrue(ThreadRules.canThread(msg("a")))
        XCTAssertFalse(ThreadRules.canThread(msg("a", kind: .system)))
        XCTAssertFalse(ThreadRules.canThread(msg("a", deleted: true)))
        // Antworten auf einen Status gehören zum Status; ein geteilter Status ist eine gewöhnliche Nachricht.
        XCTAssertFalse(ThreadRules.canThread(msg("a", storyId: "s1")))
        XCTAssertTrue(ThreadRules.canThread(msg("a", storyId: "s1", shared: true)))
        // Schon im Thread: dessen Thread öffnen geht immer.
        XCTAssertTrue(ThreadRules.canThread(msg("a", thread: "root", deleted: true)))
    }

    func testWhereThreadsExist() {
        let mesh = String(repeating: "ab", count: 32)
        XCTAssertTrue(ThreadRules.allowedIn(chat: mesh, netThread: false, netKind: nil))
        XCTAssertFalse(ThreadRules.allowedIn(chat: "bc-1234", netThread: true, netKind: nil))
        XCTAssertTrue(ThreadRules.allowedIn(chat: "x:abc", netThread: true, netKind: "group"))
        XCTAssertFalse(ThreadRules.allowedIn(chat: "x:abc", netThread: false, netKind: "group"))
        XCTAssertFalse(ThreadRules.allowedIn(chat: "x:abc", netThread: true, netKind: "channel"))
        // Fähigkeiten der Bridge: „thread“ ab Stufe 1, Wahrheitswerte zählen nicht.
        XCTAssertTrue(ThreadRules.netThread(caps: #"{"thread":1}"#))
        XCTAssertTrue(ThreadRules.netThread(caps: #"{"thread":2.0}"#))
        XCTAssertFalse(ThreadRules.netThread(caps: #"{"thread":0}"#))
        XCTAssertFalse(ThreadRules.netThread(caps: #"{"thread":true}"#))
        XCTAssertFalse(ThreadRules.netThread(caps: nil))
        XCTAssertFalse(ThreadRules.netThread(caps: "kaputt"))
    }

    func testIncomingThreadIsChecked() {
        XCTAssertEqual(ThreadRules.incoming("root", messageId: "m1", story: false), "root")
        XCTAssertNil(ThreadRules.incoming(nil, messageId: "m1", story: false))
        XCTAssertNil(ThreadRules.incoming("m1", messageId: "m1", story: false))
        XCTAssertNil(ThreadRules.incoming("", messageId: "m1", story: false))
        XCTAssertNil(ThreadRules.incoming("a\u{0}b", messageId: "m1", story: false))
        XCTAssertNil(ThreadRules.incoming(String(repeating: "x", count: ThreadRules.maxId + 1), messageId: "m1", story: false))
        XCTAssertNil(ThreadRules.incoming("root", messageId: "m1", story: true), "Antwort auf einen Status: nie in einem Thread")
        XCTAssertTrue(ThreadRules.fallback(true, replyTo: "m0", thread: "root"))
        XCTAssertFalse(ThreadRules.fallback(true, replyTo: nil, thread: "root"))
        XCTAssertFalse(ThreadRules.fallback(true, replyTo: "m0", thread: nil))
        XCTAssertFalse(ThreadRules.fallback(false, replyTo: "m0", thread: "root"))
    }

    func testMediaSentInAThreadCarriesTheRoot() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        _ = await bob.core.ensureContact(alice.key, name: "Alice")
        let root = try await alice.core.sendText("Wohin heute?", to: bob.key)
        try await deliver(alice, bob)

        // Im Thread (Thread-Ansicht der Oberfläche): Standort als Antwort im Thread, ohne Zitat.
        let here = Messenger.OutgoingThread(chat: alice.key, root: root)
        let inThread = try await Messenger.$outgoingThread.withValue(here) {
            try await bob.core.sendLocation(lat: 52.5, lon: 13.4, accuracy: 5, to: alice.key)
        }
        // Thread eines anderen Chats bzw. keiner: Haupt-Timeline.
        let elsewhere = Messenger.OutgoingThread(chat: String(repeating: "cd", count: 32), root: root)
        let outside = try await Messenger.$outgoingThread.withValue(elsewhere) {
            try await bob.core.sendLocation(lat: 48.1, lon: 11.6, accuracy: 5, to: alice.key)
        }
        let mine = try XCTUnwrap(bob.core.store.message(inThread, chat: alice.key))
        XCTAssertEqual(mine.thread, root)
        XCTAssertEqual(mine.replyTo, root, "Rückfall auf die Wurzel")
        XCTAssertNil(bob.core.store.message(outside, chat: alice.key)?.thread)
        try await deliver(bob, alice)

        let got = try XCTUnwrap(alice.core.store.message(inThread, chat: bob.key))
        XCTAssertEqual(got.thread, root)
        XCTAssertEqual(got.replyTo, root)
        XCTAssertNotNil(got.media?.location)
        XCTAssertNil(alice.core.store.message(outside, chat: bob.key)?.thread)
        XCTAssertEqual(alice.core.store.message(outside, chat: bob.key)?.media?.location?.lat, 48.1)
    }

    func testFallbackRepliesAndNestedRootsFromTheAppAreNormalised() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        let root = try await alice.core.sendText("Wurzel", to: bob.key)
        let arrival = EnvelopeArrival(envelopeId: "e", via: .relay, fromSender: true, hops: 1, expiresAt: Store.now() + 60_000, mailbox: false, ack: nil)

        // Wie die App: erste Antwort im Thread …
        var first = MessagePayload(id: "r1", sentAt: Store.now(), text: "Antwort 1", replyTo: root)
        first.thread = root
        first.replyFallback = true
        try await alice.core.onMessage(bob.key, first, arrival: arrival)
        // … zweite ohne Antwortziel: Rückfall auf die jüngste Nachricht des Threads – zeigt hier auf die Wurzel (kein Zitat).
        var second = MessagePayload(id: "r2", sentAt: Store.now(), text: "Antwort 2", replyTo: "r1")
        second.thread = root
        second.replyFallback = true
        try await alice.core.onMessage(bob.key, second, arrival: arrival)
        // Echte Antwort im Thread: Zitat bleibt; Wurzel ist eine Antwort im Thread (ältere Gegenstelle): deren Wurzel zählt.
        var third = MessagePayload(id: "r3", sentAt: Store.now(), text: "Antwort 3", replyTo: "r1")
        third.thread = "r2"
        try await alice.core.onMessage(bob.key, third, arrival: arrival)
        // Unbrauchbar: auf sich selbst – Haupt-Timeline.
        var fourth = MessagePayload(id: "r4", sentAt: Store.now(), text: "Antwort 4", replyTo: nil)
        fourth.thread = "r4"
        try await alice.core.onMessage(bob.key, fourth, arrival: arrival)

        let r = { (id: String) in alice.core.store.message(id, chat: bob.key) }
        XCTAssertEqual(r("r1")?.thread, root)
        XCTAssertEqual(r("r1")?.replyTo, root)
        XCTAssertEqual(r("r2")?.thread, root)
        XCTAssertEqual(r("r2")?.replyTo, root, "Rückfall ohne Zitat")
        XCTAssertEqual(r("r3")?.thread, root, "nie verschachtelt")
        XCTAssertEqual(r("r3")?.replyTo, "r1")
        XCTAssertNil(r("r4")?.thread)
    }
}
