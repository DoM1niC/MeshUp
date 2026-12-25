import Foundation
import XCTest
@testable import MeshUpCore

/// Erwähnungen senden (Text, „@alle“, Bearbeiten, Bildunterschriften) und Medien in Gruppen über mehrere Kerne ohne Netz
/// (wie GroupMessengerTests): Umschläge des einen werden beim anderen geöffnet.
final class GroupMediaMentionsTests: XCTestCase {

    private struct Peer {
        let keys: KeyPair
        let core: Messenger
        var key: String { core.myKey }
    }

    private let jpeg = Data([0xff, 0xd8, 0xff, 0xe0, 0, 16, 74, 70, 73, 70])

    private func peer(_ name: String) async throws -> Peer {
        let keys = KeyPair.generate()
        let core = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []).unmetered())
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

    private func message(_ p: Peer, _ chat: String, _ id: String) throws -> ChatMessage {
        try XCTUnwrap(p.core.store.messages(chat: chat).first { $0.id == id })
    }

    /// Gruppe Alice (Admin), Bob, Carol – bei allen angekommen.
    private func group() async throws -> (Peer, Peer, Peer, String) {
        let alice = try await peer("Alice"), bob = try await peer("Bob"), carol = try await peer("Carol")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        _ = await alice.core.ensureContact(carol.key, name: "Carol")
        let id = try await alice.core.createGroup(name: "Team", members: [bob.key, carol.key])
        try await deliver(alice, bob)
        try await deliver(alice, carol)
        return (alice, bob, carol, id)
    }

    func testTextMentionsAllAndEdit() async throws {
        let (alice, bob, carol, id) = try await group()

        // Leerraum außen fällt weg, die Bereiche rücken mit (Mentions.trimmed); „@alle“ ist id „*“.
        let typed = "  Hallo @Bob und @alle "
        let draft = OutgoingMessage.typed(typed, mentions: [Mention(id: bob.key, start: 8, length: 4), Mention(id: Mention.all, start: 17, length: 5)])
        XCTAssertEqual(draft.text, "Hallo @Bob und @alle")
        let mid = try await alice.core.send(draft, to: id)
        XCTAssertEqual(try message(alice, id, mid).mentions.map(\.id), [bob.key, Mention.all])
        try await deliver(alice, bob)
        try await deliver(alice, carol)
        for p in [bob, carol] {
            let m = try message(p, id, mid)
            XCTAssertEqual(m.mentions, [Mention(id: bob.key, start: 6, length: 4), Mention(id: Mention.all, start: 15, length: 5)])
        }

        // Bearbeiten: neue Erwähnungen gehen mit, alte fallen weg.
        try await alice.core.edit(mid, in: id, text: "Hallo @Carol", mentions: [Mention(id: carol.key, start: 6, length: 6)])
        XCTAssertEqual(try message(alice, id, mid).mentions, [Mention(id: carol.key, start: 6, length: 6)])
        try await deliver(alice, bob)
        let edited = try message(bob, id, mid)
        XCTAssertEqual(edited.text, "Hallo @Carol")
        XCTAssertEqual(edited.mentions, [Mention(id: carol.key, start: 6, length: 6)])

        // Nur die Erwähnungen ändern sich: trotzdem eine Bearbeitung.
        try await alice.core.edit(mid, in: id, text: "Hallo @Carol", mentions: [])
        try await deliver(alice, bob)
        XCTAssertEqual(try message(bob, id, mid).mentions, [])

        // Im Einzelchat gehen keine Erwähnungen hinaus.
        let direct = try await alice.core.send(OutgoingMessage.typed("Hi @Bob", mentions: [Mention(id: bob.key, start: 3, length: 4)]), to: bob.key)
        try await deliver(alice, bob)
        XCTAssertEqual(try message(bob, alice.key, direct).mentions, [])
    }

    /// Empfänger übernehmen nur neuere Bearbeitungen. Trägt die vorige einen Zeitpunkt, den die Uhr hier noch nicht erreicht hat (dieselbe
    /// Millisekunde, ein eigenes Gerät mit vorgehender Uhr), gilt die nächste trotzdem – in der Gruppe wie im Einzelchat.
    func testEditCountsAfterOneFromAFasterClock() async throws {
        let (alice, bob, _, group) = try await group()
        for (chat, there) in [(group, group), (bob.key, alice.key)] {
            let mid = try await alice.core.send(OutgoingMessage(text: "Eins"), to: chat)
            try await deliver(alice, bob)
            let ahead = Store.now() + 30_000
            alice.core.store.noteEdited(mid, at: ahead)
            bob.core.store.noteEdited(mid, at: ahead)
            for text in ["Zwei", "Drei"] {
                try await alice.core.edit(mid, in: chat, text: text)
                try await deliver(alice, bob)
                XCTAssertEqual(try message(bob, there, mid).text, text)
            }
        }
    }

    func testPhotoCaptionMentionsAndAlbum() async throws {
        let (alice, bob, _, id) = try await group()

        let single = try await alice.core.sendAlbum([.photo(jpeg: jpeg, width: 4, height: 3, caption: "Schau @Bob")], to: id,
                                                    mentions: [[Mention(id: bob.key, start: 6, length: 4)]])
        XCTAssertEqual(single.count, 1)
        try await deliver(alice, bob)
        let photo = try message(bob, id, single[0])
        XCTAssertEqual(photo.text, "Schau @Bob")
        XCTAssertTrue(photo.hasImage)
        XCTAssertEqual(photo.mentions, [Mention(id: bob.key, start: 6, length: 4)])
        XCTAssertEqual(photo.sender, alice.key)

        let album = try await alice.core.sendAlbum([.photo(jpeg: jpeg, width: 1, height: 2, caption: "Eins"),
                                                    .photo(jpeg: jpeg, width: 3, height: 4, caption: "@alle zwei")], to: id,
                                                   mentions: [[], [Mention(id: Mention.all, start: 0, length: 5)]])
        try await deliver(alice, bob)
        let first = try message(bob, id, album[0]), second = try message(bob, id, album[1])
        XCTAssertEqual(first.media?.album?.index, 0)
        XCTAssertEqual(second.media?.album?.index, 1)
        XCTAssertEqual(first.media?.album?.id, second.media?.album?.id)
        XCTAssertEqual(second.mentions, [Mention(id: Mention.all, start: 0, length: 5)])
        XCTAssertEqual(first.mentions, [])
    }

    func testFileCardAndLiveLocationInGroup() async throws {
        let (alice, bob, _, id) = try await group()

        let url = FileManager.default.temporaryDirectory.appendingPathComponent("plan-\(UUID().uuidString).pdf")
        try Data(repeating: 7, count: 3000).write(to: url)
        defer { try? FileManager.default.removeItem(at: url) }
        var draft = FileDraft(url: url, name: "Plan.pdf", mime: "application/pdf", caption: "Für @Bob")
        draft.mentions = [Mention(id: bob.key, start: 4, length: 4)]
        let fid = try await alice.core.sendFile(draft, to: id)
        try await deliver(alice, bob)
        let file = try message(bob, id, fid)
        XCTAssertEqual(file.media?.file?.name, "Plan.pdf")
        XCTAssertEqual(file.mentions, [Mention(id: bob.key, start: 4, length: 4)])
        // Laden vom Absender (Tunnel zu ihm), nicht zur Gruppen-ID.
        let sources = await bob.core.fileSources()
        XCTAssertTrue(sources.contains(alice.key))
        XCTAssertFalse(sources.contains(id))

        let vcard = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Dora Beispiel\r\nTEL:+49301234567\r\nEND:VCARD\r\n"
        let cid = try await alice.core.sendContacts(vcard: vcard, to: id)
        try await deliver(alice, bob)
        let card = try message(bob, id, cid)
        XCTAssertNotNil(card.media?.card?.vcard)
        XCTAssertEqual(card.text, try message(alice, id, cid).text)

        // Live-Standort: läuft bei den Mitgliedern mit, bis ihn beendet, wer ihn teilt.
        let live = try await alice.core.sendLocation(lat: 52.5, lon: 13.4, accuracy: 10, to: id, liveForMs: 15 * 60_000)
        try await deliver(alice, bob)
        XCTAssertEqual(try message(bob, id, live).media?.location?.isLive, true)
        let running = await alice.core.activeLiveLocations()
        XCTAssertEqual(running.map(\.messageId), [live])
        await alice.core.updateLiveLocation(live, in: id, lat: 52.6, lon: 13.5, accuracy: 8)
        try await deliver(alice, bob)
        XCTAssertEqual(try message(bob, id, live).media?.location?.lat, 52.6)
        await alice.core.stopLiveLocation(live, in: id)
        try await deliver(alice, bob)
        XCTAssertEqual(try message(bob, id, live).media?.location?.isActive(now: Store.now()), false)
        do {
            _ = try await alice.core.requestLiveLocation(in: id)
            XCTFail("Bitte um den Live-Standort in Gruppen")
        } catch is MediaError {}
        let loc = try await alice.core.sendLocation(lat: 52.5, lon: 13.4, accuracy: 10, to: id)
        try await deliver(alice, bob)
        XCTAssertEqual(try message(bob, id, loc).media?.location?.lat, 52.5)
    }
}
