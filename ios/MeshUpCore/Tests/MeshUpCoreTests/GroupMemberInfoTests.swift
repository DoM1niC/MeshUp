import Foundation
import XCTest
@testable import MeshUpCore

/// Mitglieder einer Gruppe über mehrere Kerne ohne Netz: was das Antippen eines Mitglieds öffnet, die Kontaktanfrage aus der
/// Gruppe heraus samt Hinweis beim Empfänger und das Gruppenbanner, das ein Admin setzt und alle bekommen.
final class GroupMemberInfoTests: XCTestCase {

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

    private func settle(_ peers: [Peer]) async throws {
        for _ in 0..<10 {
            var moved = 0
            for a in peers { for b in peers where a.key != b.key { moved += try await deliver(a, b) } }
            if moved == 0 { return }
        }
        XCTFail("Zustellung kommt nicht zur Ruhe")
    }

    /// Alice legt „Familie“ mit Bob und Carol an; Bob und Carol kennen sich nur aus der Gruppe.
    private func family() async throws -> (alice: Peer, bob: Peer, carol: Peer, id: String) {
        let alice = try await peer("Alice"), bob = try await peer("Bob"), carol = try await peer("Carol")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        _ = await alice.core.ensureContact(carol.key, name: "Carol")
        let id = try await alice.core.createGroup(name: "Familie", members: [bob.key, carol.key])
        try await settle([alice, bob, carol])
        return (alice, bob, carol, id)
    }

    func testContactRequestFromTheGroupNamesItAtTheReceiver() async throws {
        let (alice, bob, carol, id) = try await family()

        // Bob tippt Carol an: kein gespeicherter Kontakt → erst die Anfrage; sich selbst nie, Alice (bei Bob ungespeichert) ebenso.
        var tap = await bob.core.groupMemberTap(carol.key, in: id)
        XCTAssertEqual(tap, .request)
        tap = await bob.core.groupMemberTap(bob.key, in: id)
        XCTAssertEqual(tap, .none)
        tap = await bob.core.groupMemberTap("x:ac8bed5d:wa-gerda", in: id)
        XCTAssertEqual(tap, .none)

        let sent = try await bob.core.sendContactRequest(carol.key, in: id)
        XCTAssertTrue(sent)
        XCTAssertEqual(bob.core.store.contact(carol.key)?.saved, true)
        // Danach gleich die Kontakt-Info, keine zweite Anfrage.
        tap = await bob.core.groupMemberTap(carol.key, in: id)
        XCTAssertEqual(tap, .info)
        let again = try await bob.core.sendContactRequest(carol.key, in: id)
        XCTAssertFalse(again)

        try await deliver(bob, carol)
        let intro = try XCTUnwrap(carol.core.store.messages(chat: bob.key).first { $0.kind == .system })
        let note = try XCTUnwrap(SocialNote.decode(intro.text))
        XCTAssertEqual(note.kind, .contactViaGroup)
        XCTAssertEqual(note.text, "Familie")
        XCTAssertEqual(note.by, "Bob")
        XCTAssertEqual(carol.core.store.contact(bob.key)?.saved, false, "Carol entscheidet mit Hinzufügen/Blockieren")

        // Ohne Gruppe (bzw. eine, die der Empfänger nicht kennt) bleibt es beim bisherigen Hinweis.
        let dave = try await peer("Dave")
        let unknown = try await bob.core.sendContactRequest(dave.key, in: id)
        XCTAssertFalse(unknown, "kein Mitglied")
        _ = try await alice.core.addContact(ContactCard(key: dave.key, name: "Dave", nodes: []))
        try await deliver(alice, dave)
        XCTAssertEqual(dave.core.store.messages(chat: alice.key).first { $0.kind == .system }?.text, "intro")
    }

    func testNoContactRequestUnderAPseudonymOrForBlocked() async throws {
        let (_, bob, carol, id) = try await family()
        await bob.core.setBlocked(carol.key, true)
        let tap = await bob.core.groupMemberTap(carol.key, in: id)
        XCTAssertEqual(tap, .info, "Blockierte: wie bisher die Kontakt-Info")
        let sent = try await bob.core.sendContactRequest(carol.key, in: id)
        XCTAssertFalse(sent)

        // Bin ich in der Gruppe anonym, geht von dort keine Anfrage (sie käme von meinem Konto).
        guard var g = carol.core.store.group(id) else { return XCTFail("keine Gruppe") }
        g.selfKey = String(repeating: "c", count: 64)
        carol.core.store.upsertGroup(g)
        let fromPseudonym = await carol.core.groupMemberTap(bob.key, in: id)
        XCTAssertEqual(fromPseudonym, .info)
        let viaPseudonym = try await carol.core.sendContactRequest(bob.key, in: id)
        XCTAssertFalse(viaPseudonym)
    }

    func testGroupBannerFromTheAdminReachesTheMembers() async throws {
        let (alice, bob, carol, id) = try await family()
        let banner = Data((0..<4000).map { UInt8(truncatingIfNeeded: $0 * 7) })

        // Nur Admins.
        await bob.core.setGroupBanner(id, banner)
        let bobsOwn = await bob.core.groupBanner(id)
        XCTAssertNil(bobsOwn)
        // Zu groß: bleibt aus.
        await alice.core.setGroupBanner(id, Data(count: Messenger.groupBannerBytes + 1))
        XCTAssertNil(alice.core.store.group(id)?.bannerHash)

        await alice.core.setGroupBanner(id, banner)
        try await settle([alice, bob, carol])
        for p in [alice, bob, carol] {
            let received = await p.core.groupBanner(id)
            XCTAssertEqual(received, banner)
            XCTAssertEqual(p.core.store.group(id)?.bannerHash, Messenger.imageHash(banner))
        }

        await alice.core.setGroupBanner(id, nil)
        try await settle([alice, bob, carol])
        for p in [alice, bob, carol] {
            let removed = await p.core.groupBanner(id)
            XCTAssertNil(removed)
            XCTAssertNil(p.core.store.group(id)?.bannerHash)
        }
    }

    /// Übersicht im Reiter „Communitys“ aus echten Daten: Ankündigungen und Gruppe auf der Karte, Nachrichten-Treffer.
    func testCommunityOverviewFromRealCommunities() async throws {
        let alice = try await peer("Alice")
        let id = try await alice.core.createCommunity(name: "Wanderfreunde")
        let tour = try await alice.core.createCommunityGroup(id, name: "Samstagstour", members: [])
        let other = try await alice.core.createCommunity(name: "Lesekreis Köln")
        let communities = await alice.core.communities()
        let chats = await alice.core.chats()
        let blocks = CommunityFilter.overview(communities, chats: chats)
        XCTAssertEqual(Set(blocks.map(\.id)), [id, other])
        let wander = try XCTUnwrap(blocks.first { $0.id == id })
        XCTAssertEqual(wander.announcement?.id, communities.first { $0.id == id }?.announcement)
        XCTAssertEqual(wander.groups.map(\.id), [tour])
        XCTAssertEqual(wander.count, 2)
        XCTAssertEqual(CommunityFilter.apply(blocks, key: CommunityFilter.all, query: "koln").map(\.id), [other])

        let a = try XCTUnwrap(wander.announcement?.id)
        _ = try await alice.core.send(OutgoingMessage(text: "Treffpunkt am Bahnhof"), to: a)
        let hits = await alice.core.searchCommunityMessages("bahnhof", in: CommunityFilter.chatIds(blocks))
        XCTAssertEqual(hits.map(\.text), ["Treffpunkt am Bahnhof"])
    }
}
