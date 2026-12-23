import Foundation
import XCTest
@testable import MeshUpCore

/// Fehler aus dem Abgleich mit der App (2026-12-23): nichts geht verloren, Gelöschtes ist weg, Blockierte bleiben draußen, der
/// Online-Status gilt dem Konto, und Vertauschtes ersetzt nichts Neueres.
final class CoreFixesTests: XCTestCase {
    private func pair() async throws -> (SocialPeer, SocialPeer) {
        let alice = try await SocialPeer.make("Alice"), bob = try await SocialPeer.make("Bob")
        await SocialPeer.befriend([alice, bob])
        return (alice, bob)
    }

    private func arrival() -> EnvelopeArrival {
        EnvelopeArrival(envelopeId: Crypto.randomBytes(16).hex, via: .relay, fromSender: true, hops: 1, expiresAt: Store.now() + Envelope.ttlMs,
                        mailbox: false, ack: nil)
    }

    private func receive(_ to: SocialPeer, from: String, _ payload: Payload) async throws {
        try await to.core.envelopeOpened(sender: from, payload: try payload.encode(), arrival: arrival())
    }

    /// [device] ist ein Zweitgerät von [account] – wie nach dem Prüfen seiner Geräteliste.
    private func listDevice(_ p: SocialPeer, _ device: String, account: String) throws {
        try p.core.store.db.execute("INSERT INTO listed_devices(key, account, kind, flags, added_at) VALUES(?, ?, 1, 0, 1)", [.text(device), .text(account)])
    }

    // ---------------------------------------------------------------- Blockieren

    func testBlockedKeepsTheContactAndSendsNothing() async throws {
        let (alice, bob) = try await pair()
        let live = try await alice.core.sendLocation(lat: 48.1, lon: 11.5, accuracy: 5, to: bob.key, liveForMs: 3_600_000)
        await alice.core.setBlocked(bob.key, true)
        let c = try XCTUnwrap(alice.core.store.contact(bob.key))
        XCTAssertTrue(c.blocked && c.saved, "gespeichert bleibt er")
        let until = try XCTUnwrap(alice.core.store.media(chat: bob.key, id: live)?.location?.liveUntil)
        XCTAssertLessThanOrEqual(until, Store.now(), "eigener Live-Standort endet")

        do {
            try await alice.core.sendText("Hallo", to: bob.key)
            XCTFail("an Blockierte geht nichts")
        } catch {}
        // Ohne Aufsicht (geplant, Direktantwort): bleibt als nicht gesendet stehen.
        let id = await alice.core.sendOrKeep(OutgoingMessage(text: "Antwort"), to: bob.key)
        XCTAssertNil(id)
        let kept = alice.core.store.messages(chat: bob.key, limit: 10).filter { $0.text == "Antwort" }
        XCTAssertEqual(kept.map(\.status), [.failed])

        await alice.core.setBlocked(bob.key, false)
        XCTAssertEqual(alice.core.store.contact(bob.key)?.saved, true)
        try await alice.core.sendText("Wieder da", to: bob.key)
    }

    func testBlockingAnnouncesTheProfileOnlyToThoseWhoHaveIt() async throws {
        let (alice, bob) = try await pair()
        await alice.core.setBlocked(bob.key, true)
        XCTAssertEqual(alice.core.store.contact(bob.key)?.profileSentVersion, 0, "nie vorgestellt – auch jetzt nicht")
        await alice.core.setBlocked(bob.key, false)
        try await alice.core.introduce(bob.key)
        let before = try XCTUnwrap(alice.core.store.contact(bob.key)?.profileSentVersion)
        await alice.core.setBlocked(bob.key, true)
        let during = try XCTUnwrap(alice.core.store.contact(bob.key)?.profileSentVersion)
        XCTAssertGreaterThan(during, before, "eingeschränkt, mit neuer Version")
        await alice.core.setBlocked(bob.key, false)
        XCTAssertGreaterThan(try XCTUnwrap(alice.core.store.contact(bob.key)?.profileSentVersion), during, "wieder das volle")
    }

    func testBlockedCannotEnterWithTheTablet() async throws {
        let (alice, bob) = try await pair()
        let tablet = KeyPair.generate(), unknown = KeyPair.generate()
        try listDevice(alice, tablet.publicKey.hex, account: bob.key)
        let hello = Hello(name: "Bob am Tablet")
        let open = await alice.core.peerConnected(tablet.publicKey.hex, hello: hello)
        XCTAssertTrue(open)
        XCTAssertEqual(alice.core.store.contact(bob.key)?.name, "Bob am Tablet", "der Name gehört dem Konto")
        await alice.core.setBlocked(bob.key, true)
        let listed = await alice.core.peerConnected(tablet.publicKey.hex, hello: hello)
        XCTAssertFalse(listed)
        var claiming = hello
        claiming.account = bob.keys.publicKey
        let claimed = await alice.core.peerConnected(unknown.publicKey.hex, hello: claiming)
        XCTAssertFalse(claimed, "nennt das blockierte Konto selbst")
        let refused = await alice.core.refusedDevices([bob.key])
        XCTAssertEqual(refused, [bob.key, tablet.publicKey.hex])
    }

    // ---------------------------------------------------------------- Online-Status je Konto

    func testPresenceBelongsToTheAccount() async throws {
        let (alice, bob) = try await pair()
        let tablet = KeyPair.generate().publicKey.hex
        try listDevice(alice, tablet, account: bob.key)
        await alice.core.peerPresence(tablet, PresenceSignal(active: true, lastActiveAgoMs: 0))
        let online = await alice.core.activeAccounts(of: [tablet])
        XCTAssertEqual(online, [bob.key], "nur am Tablet – trotzdem online")
        XCTAssertGreaterThan(alice.core.store.contact(bob.key)?.lastSeen ?? 0, 0)

        await alice.core.peerPresence(tablet, PresenceSignal(active: false, lastActiveAgoMs: 600_000))
        let away = await alice.core.activeAccounts(of: [tablet])
        XCTAssertEqual(away, [])
        // Teilt es nicht mehr: Der alte Wert verschwindet – über die Verbindung wie über das Postfach.
        await alice.core.peerPresence(tablet, PresenceSignal(active: false))
        XCTAssertEqual(alice.core.store.contact(bob.key)?.lastSeen, 0)
        let at = Store.now() - 300_000
        try await receive(alice, from: bob.key, .lastSeen(at: at))
        XCTAssertEqual(alice.core.store.contact(bob.key)?.lastSeen, at)
        try await receive(alice, from: bob.key, .lastSeen(at: at + 5_000))
        XCTAssertEqual(alice.core.store.contact(bob.key)?.lastSeen, at, "auf die Minute genau reicht")
        try await receive(alice, from: bob.key, .lastSeen(at: 0))
        XCTAssertEqual(alice.core.store.contact(bob.key)?.lastSeen, 0)
    }

    func testLeavingWhileActiveCountsAsLastSeen() async throws {
        let (alice, bob) = try await pair()
        await alice.core.peerPresence(bob.key, PresenceSignal(active: true, lastActiveAgoMs: 0))
        var c = try XCTUnwrap(alice.core.store.contact(bob.key))
        c.lastSeen = Store.now() - 3_600_000
        alice.core.store.upsert(c)
        await alice.core.dropPresence(except: [])
        XCTAssertGreaterThan(alice.core.store.contact(bob.key)?.lastSeen ?? 0, Store.now() - 10_000)
        // Wer es nicht teilt, hinterlässt auch beim Trennen nichts.
        await alice.core.peerPresence(bob.key, PresenceSignal(active: true))
        await alice.core.dropPresence(except: [])
        XCTAssertEqual(alice.core.store.contact(bob.key)?.lastSeen, 0)
    }

    // ---------------------------------------------------------------- Status

    func testStoryVideoSurvivesTheCleanup() throws {
        let store = try Store(path: nil), now = Store.now(), me = String(repeating: "a", count: 64)
        func file(_ id: String, story: String, age: Int64) throws {
            try store.db.execute("""
                INSERT INTO files(file_id, chat, message_id, name, mime, size, chunk_size, chunk_count, complete, own, created_at)
                VALUES(?, ?, ?, 'v.mp4', 'video/mp4', 1, 1, 1, 1, 1, ?)
                """, [.text(id), .text(me), .text("story:" + story), .int(now - age)])
        }
        XCTAssertTrue(store.insertStory(Story(id: "laeuft", author: me, kind: StoryKind.video, createdAt: now, sentAt: now, expiresAt: now + 1_000_000), image: nil))
        try file("mit-status", story: "laeuft", age: 7_200_000)
        try file("eben-angemeldet", story: "kommt-gleich", age: 1_000)
        try file("verwaist", story: "abgelaufen", age: 7_200_000)
        XCTAssertEqual(store.sweepOrphanedMedia(now: now), ["verwaist"])
    }

    func testStoriesPostedInANetworkStayThere() async throws {
        let (alice, bob) = try await pair()
        let own = try await alice.core.postStory(.text("In MeshUp", background: StoryRules.backgrounds[0]))
        let net = try await alice.core.postStory(.text("In WhatsApp", background: StoryRules.backgrounds[0]))
        alice.core.store.setNetStory(NetStoryLink(storyId: net, bridge: "b", chat: "c", eventId: "$1", network: "whatsapp"))
        let store = alice.core.store
        func waiting(_ story: String) -> [String] { store.envelopeIds(messageId: StoryRules.envelopeTag(story)) }
        for id in waiting(own) + waiting(net) { store.deleteEnvelope(id) }
        await alice.core.shareActiveStories(with: bob.key)
        XCTAssertEqual(waiting(own).count, 1)
        XCTAssertEqual(waiting(net), [], "im Netz sah ihn nur, wer dort gewählt war")
    }

    // ---------------------------------------------------------------- Löschen

    func testDeletedForAllLeavesNothingBehind() async throws {
        let (alice, bob) = try await pair()
        var photo = OutgoingMessage(text: "Am Strand")
        photo.image = Data(repeating: 0xD8, count: 4_000)
        photo.imageWidth = 40
        photo.imageHeight = 30
        let id = try await alice.core.send(photo, to: bob.key)
        try await SocialNet.settle([alice, bob])
        XCTAssertNotNil(bob.core.store.image(chat: alice.key, id: id))
        try await alice.core.deleteForAll([id], in: bob.key)
        try await SocialNet.settle([alice, bob])
        for (core, chat) in [(alice.core, bob.key), (bob.core, alice.key)] {
            let m = try XCTUnwrap(core.store.message(id, chat: chat))
            XCTAssertTrue(m.deleted)
            XCTAssertEqual(m.text, "")
            XCTAssertFalse(m.hasImage)
            XCTAssertNil(core.store.image(chat: chat, id: id))
        }
        // Reaktionen auf Gelöschtes zählen nicht mehr.
        try await receive(bob, from: alice.key, .reaction(messageId: id, emoji: "👍", at: Store.now()))
        XCTAssertEqual(bob.core.store.message(id, chat: alice.key)?.reactions.count, 0)
    }

    func testDeletedBeforeDeliveryNeverArrives() async throws {
        let (alice, bob) = try await pair()
        let id = try await alice.core.sendText("Doch nicht", to: bob.key)
        XCTAssertFalse(alice.core.store.envelopeIds(messageId: id).isEmpty)
        try await alice.core.deleteForAll([id], in: bob.key)
        XCTAssertTrue(alice.core.store.envelopeIds(messageId: id).isEmpty, "der wartende Umschlag geht nicht mehr hinaus")
        try await SocialNet.settle([alice, bob])
        XCTAssertNil(bob.core.store.message(id, chat: alice.key))
    }

    // ---------------------------------------------------------------- Eingang

    func testPreviewAndEditOnlyWhereTheyBelong() async throws {
        let (alice, bob) = try await pair()
        let id = try await alice.core.sendText("Schau: https://beispiel.de/a", to: bob.key)
        let poll = try await alice.core.send(OutgoingMessage(text: "Wann?", poll: PollInfo(options: ["Heute", "Morgen"], multiple: false, endsAt: 0)), to: bob.key)
        try await SocialNet.settle([alice, bob])
        try await receive(bob, from: alice.key, .addLinkPreview(id: id, link: LinkPreview(url: "https://boese.example", title: "Fremd")))
        XCTAssertNil(bob.core.store.message(id, chat: alice.key)?.link, "steht nicht im Text")
        try await receive(bob, from: alice.key, .addLinkPreview(id: id, link: LinkPreview(url: "https://beispiel.de/a", title: "Beispiel")))
        XCTAssertEqual(bob.core.store.message(id, chat: alice.key)?.link?.title, "Beispiel")
        try await receive(bob, from: alice.key, .edit(id: poll, text: "Untergeschoben", editedAt: Store.now()))
        XCTAssertEqual(bob.core.store.message(poll, chat: alice.key)?.text, "Wann?", "Umfragen bearbeitet niemand")
        // Der Link fiel beim Bearbeiten weg: die Vorschau auch.
        try await receive(bob, from: alice.key, .edit(id: id, text: "Ohne Link", editedAt: Store.now()))
        let edited = try XCTUnwrap(bob.core.store.message(id, chat: alice.key))
        XCTAssertEqual(edited.text, "Ohne Link")
        XCTAssertNil(edited.link)
    }

    func testOlderNodesDoNotReplaceNewer() async throws {
        let (alice, bob) = try await pair()
        try await receive(alice, from: bob.key, .nodes(NodesPayload(nodes: ["neu.example.com:47480"], version: 200, mailboxes: nil)))
        try await receive(alice, from: bob.key, .nodes(NodesPayload(nodes: ["alt.example.com:47480"], version: 100, mailboxes: nil)))
        XCTAssertEqual(alice.core.store.contact(bob.key)?.nodes, ["neu.example.com:47480"])
        try await receive(alice, from: bob.key, .profile(ProfilePayload(name: "Bob", version: 150, nodes: ["mittel.example.com:47480"])))
        XCTAssertEqual(alice.core.store.contact(bob.key)?.nodes, ["neu.example.com:47480"])
        try await receive(alice, from: bob.key, .profile(ProfilePayload(name: "Bob", version: 300, nodes: ["neuer.example.com:47480"])))
        XCTAssertEqual(alice.core.store.contact(bob.key)?.nodes, ["neuer.example.com:47480"])
    }

    func testContactRequestNotifies() async throws {
        let alice = try await SocialPeer.make("Alice"), eve = try await SocialPeer.make("Eva")
        let log = EventLog(), events = alice.core.events
        let listener = Task { for await e in events { await log.add(e) } }
        defer { listener.cancel() }
        try await receive(alice, from: eve.key, .profile(ProfilePayload(name: "Eva", version: 1, intro: true)))
        try await eventually("Hinweis", timeout: 3) {
            await log.events.contains { if case .incoming(let chat, _, let sender, let preview) = $0 { return chat == eve.key && sender == "Eva" && !preview.isEmpty } else { return false } }
        }
    }

    func testVerifiedIsAlsoSaved() async throws {
        let alice = try await SocialPeer.make("Alice"), bob = try await SocialPeer.make("Bob")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        await alice.core.markVerified(bob.key)
        let c = try XCTUnwrap(alice.core.store.contact(bob.key))
        XCTAssertTrue(c.verified && c.saved)
        XCTAssertGreaterThan(c.profileSentVersion, 0, "und wir haben uns vorgestellt")
    }

    // ---------------------------------------------------------------- Weiterleiten

    func testForwardGoesOnPastARefusedTarget() async throws {
        let (alice, bob) = try await pair()
        let carl = try await SocialPeer.make("Carl")
        await SocialPeer.befriend([alice, carl])
        let id = try await alice.core.sendText("Zum Weitersagen", to: carl.key)
        let m = try XCTUnwrap(alice.core.store.message(id, chat: carl.key))
        await alice.core.setBlocked(bob.key, true)
        _ = try? await alice.core.forward([m], to: [bob.key, carl.key])
        XCTAssertEqual(alice.core.store.messages(chat: carl.key, limit: 10).filter { $0.text == "Zum Weitersagen" }.count, 2)
        XCTAssertTrue(alice.core.store.messages(chat: bob.key, limit: 10).isEmpty)
    }
}
