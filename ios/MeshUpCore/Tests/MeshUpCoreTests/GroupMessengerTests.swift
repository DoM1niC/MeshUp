import Foundation
import XCTest
@testable import MeshUpCore

/// Gruppen über mehrere Kerne ohne Netz: Umschläge des einen werden beim anderen geöffnet (wie über einen Node), so laufen
/// Zustand, Signatur, Verteilung je Mitglied, Haken je Empfänger, zurückgehaltene Nachrichten und Austritt durch den echten Code.
final class GroupMessengerTests: XCTestCase {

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

    /// Alle wartenden Umschläge von [from] an [to] öffnen und zustellen; beim Absender gelten sie danach als zugestellt.
    @discardableResult
    private func deliver(_ from: Peer, _ to: Peer) async throws -> Int {
        let pending = from.core.store.mailboxCandidates(recipient: to.key, now: Store.now())
        for e in pending {
            let opened = try EnvelopeCrypto.open(to.keys, try Envelope.decode(e.data))
            XCTAssertEqual(opened.senderKey.hex, from.key)
            let arrival = EnvelopeArrival(envelopeId: e.id, via: .relay, fromSender: true, hops: 1, expiresAt: e.expiresAt, mailbox: false, ack: nil)
            try await to.core.envelopeOpened(sender: from.key, payload: opened.payload, arrival: arrival)
            await from.core.envelopeDelivered(e)
            from.core.store.deleteEnvelope(e.id)
        }
        return pending.count
    }

    /// Zustellen, bis zwischen [peers] nichts mehr wartet (Antworten lösen weitere Umschläge aus).
    private func settle(_ peers: [Peer]) async throws {
        for _ in 0..<10 {
            var moved = 0
            for a in peers { for b in peers where a.key != b.key { moved += try await deliver(a, b) } }
            if moved == 0 { return }
        }
        XCTFail("Zustellung kommt nicht zur Ruhe")
    }

    private func texts(_ p: Peer, _ chat: String) -> [ChatMessage] {
        p.core.store.messages(chat: chat).filter { $0.kind != .system }
    }

    private func status(_ p: Peer, _ chat: String, _ id: String) -> MessageStatus? {
        texts(p, chat).first { $0.id == id }?.status
    }

    private func memberKeys(_ p: Peer, _ chat: String) -> Set<String> { Set(p.core.store.groupMembers(chat).map(\.key)) }

    func testCreateSendReceiptsRenameAndLeave() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob"), carol = try await peer("Carol")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        _ = await alice.core.ensureContact(carol.key, name: "Carol")

        let id = try await alice.core.createGroup(name: "Team", members: [bob.key, carol.key], description: "Planung")
        XCTAssertTrue(GroupStateCodec.isValidGroupId(id))
        let sent = try await deliver(alice, bob)
        XCTAssertGreaterThan(sent, 0)
        try await deliver(alice, carol)

        for p in [bob, carol] {
            let g = try XCTUnwrap(p.core.store.group(id))
            XCTAssertEqual(g.name, "Team")
            XCTAssertEqual(g.description, "Planung")
            XCTAssertTrue(g.active)
            let members = p.core.store.groupMembers(id)
            XCTAssertEqual(Set(members.map(\.key)), [alice.key, bob.key, carol.key])
            XCTAssertEqual(members.filter(\.admin).map(\.key), [alice.key])
            let selfAdmin = await p.core.isGroupAdmin(id)
            XCTAssertFalse(selfAdmin)
            let chats = await p.core.chats()
            XCTAssertTrue(chats.contains { $0.contact.key == id && $0.group?.name == "Team" })
        }

        // Nachricht von Bob: je Mitglied ein Umschlag, beim Empfänger mit Absender.
        let mid = try await bob.core.send(OutgoingMessage(text: "Hallo Gruppe"), to: id)
        let tag = Messenger.groupEnvelopeTag(chat: id, messageId: mid)
        for r in [alice, carol] {
            XCTAssertEqual(bob.core.store.mailboxCandidates(recipient: r.key, now: Store.now()).filter { $0.messageId == tag }.count, 1)
        }
        try await deliver(bob, alice)
        XCTAssertNotEqual(status(bob, id, mid), .delivered, "erst zugestellt, wenn alle es haben")
        try await deliver(bob, carol)
        XCTAssertEqual(status(bob, id, mid), .delivered)

        for p in [alice, carol] {
            let m = try XCTUnwrap(texts(p, id).first { $0.id == mid })
            XCTAssertEqual(m.text, "Hallo Gruppe")
            XCTAssertEqual(m.sender, bob.key)
            XCTAssertFalse(m.outgoing)
        }

        // Gelesen erst, wenn beide gelesen haben.
        await alice.core.markRead(chat: id)
        try await deliver(alice, bob)
        XCTAssertNotEqual(status(bob, id, mid), .read)
        await carol.core.markRead(chat: id)
        try await deliver(carol, bob)
        XCTAssertEqual(status(bob, id, mid), .read)

        // Nur Admins ändern den Namen.
        await alice.core.renameGroup(id, name: "Kernteam")
        try await deliver(alice, bob)
        XCTAssertEqual(bob.core.store.group(id)?.name, "Kernteam")
        let notes = bob.core.store.messages(chat: id).filter { $0.kind == .system }.compactMap { GroupNote.decode($0.text) }
        XCTAssertTrue(notes.contains { $0.kind == .renamed && $0.text == "Kernteam" })

        // Carol verlässt die Gruppe: bei Alice und Bob ist sie danach kein Mitglied mehr.
        try await carol.core.leaveGroup(id)
        XCTAssertEqual(carol.core.store.group(id)?.active, false)
        try await deliver(carol, alice)
        try await deliver(carol, bob)
        XCTAssertFalse(memberKeys(alice, id).contains(carol.key))
        try await deliver(alice, bob)
        XCTAssertFalse(memberKeys(bob, id).contains(carol.key))
    }

    /// Kommt eine Nachricht vor dem Gruppenzustand an, wartet sie und erscheint, sobald der Zustand das Mitglied bestätigt.
    func testMessageBeforeStateIsHeldAndAdopted() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob"), carol = try await peer("Carol")
        let id = try await alice.core.createGroup(name: "Team", members: [bob.key, carol.key])
        try await deliver(alice, carol)
        let mid = try await carol.core.send(OutgoingMessage(text: "Früh dran"), to: id)
        try await deliver(carol, bob)
        XCTAssertTrue(texts(bob, id).isEmpty)
        try await deliver(alice, bob)
        let m = try XCTUnwrap(texts(bob, id).first { $0.id == mid })
        XCTAssertEqual(m.sender, carol.key)
        XCTAssertEqual(m.text, "Früh dran")
    }

    /// Im Ankündigungsmodus schreiben nur Admins; Fremde (keine Mitglieder) erreichen die Gruppe nicht.
    func testAnnounceOnlyAndStrangersAreIgnored() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob"), mallory = try await peer("Mallory")
        let id = try await alice.core.createGroup(name: "News", members: [bob.key], announce: true)
        try await deliver(alice, bob)
        let mayPost = await bob.core.mayPostInGroup(id)
        XCTAssertFalse(mayPost)
        do {
            _ = try await bob.core.send(OutgoingMessage(text: "Darf ich?"), to: id)
            XCTFail("Mitglied darf im Ankündigungsmodus nicht schreiben")
        } catch {}

        // Selbst gebaute Gruppennachricht eines Nicht-Mitglieds.
        let forged = MessagePayload(id: "fremd-1", sentAt: Store.now(), text: "Spam", groupId: id)
        _ = try await mallory.core.seal(.message(forged), to: bob.key, messageId: nil)
        try await deliver(mallory, bob)
        XCTAssertTrue(texts(bob, id).isEmpty)

        // Nachricht der Admin kommt an.
        let mid = try await alice.core.send(OutgoingMessage(text: "Neuigkeiten"), to: id)
        try await deliver(alice, bob)
        XCTAssertEqual(texts(bob, id).map(\.id), [mid])
    }

    /// Beitritt über den Link eines Admins und eines Moderators; der Moderator entfernt ein Mitglied (groupmod).
    func testJoinLinksAndModeratorActions() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob"), carol = try await peer("Carol")
        let dave = try await peer("Dave"), erin = try await peer("Erin")
        let all = [alice, bob, carol, dave, erin]
        let id = try await alice.core.createGroup(name: "Verein", members: [bob.key, carol.key])
        try await settle(all)

        await alice.core.setGroupModerator(id, key: bob.key, on: true)
        try await settle(all)
        let bobIsModerator = await bob.core.isGroupModerator(id)
        XCTAssertTrue(bobIsModerator)
        XCTAssertTrue(carol.core.store.groupMembers(id).contains { $0.key == bob.key && $0.moderator })

        // Link der Admin.
        let adminInvite = await alice.core.groupInvite(id)
        let adminLink = try XCTUnwrap(adminInvite)
        let parsed = try XCTUnwrap(GroupInvite.parse(adminLink.toUri()))
        XCTAssertEqual(parsed, adminLink)
        let joined = try await dave.core.joinGroup(parsed, name: "Dave")
        XCTAssertEqual(joined, id)
        XCTAssertEqual(dave.core.store.group(id)?.placeholder, true)
        try await settle(all)
        XCTAssertEqual(dave.core.store.group(id)?.active, true)
        XCTAssertEqual(memberKeys(dave, id), [alice.key, bob.key, carol.key, dave.key])
        XCTAssertTrue(memberKeys(carol, id).contains(dave.key))

        // Link des Moderators: er nimmt selbst auf und meldet es per groupmod.
        let modInvite = await bob.core.groupInvite(id)
        let modLink = try XCTUnwrap(modInvite)
        XCTAssertEqual(modLink.adminKey, bob.key)
        try await erin.core.joinGroup(modLink, name: "Erin")
        try await settle(all)
        XCTAssertEqual(erin.core.store.group(id)?.active, true)
        for p in [alice, bob, carol, dave, erin] { XCTAssertTrue(memberKeys(p, id).contains(erin.key), String(p.key.prefix(8))) }

        // Der Moderator entfernt Carol.
        await bob.core.removeGroupMember(id, key: carol.key)
        try await settle(all)
        for p in [alice, bob, dave, erin] { XCTAssertFalse(memberKeys(p, id).contains(carol.key)) }
        XCTAssertEqual(carol.core.store.group(id)?.active, false)

        // Falsches Geheimnis: abgelehnt, die Gruppe bleibt beim Anfragenden inaktiv.
        let mallory = try await peer("Mallory")
        let forged = GroupInvite(groupId: id, secret: String(repeating: "ab", count: 16), adminKey: alice.key, name: "Verein")
        try await mallory.core.joinGroup(forged, name: "Mallory")
        try await settle(all + [mallory])
        XCTAssertNotEqual(mallory.core.store.group(id)?.active, true)
        XCTAssertEqual(mallory.core.store.group(id)?.rejected, true)
        let rejection = mallory.core.store.messages(chat: id).compactMap { GroupNote.decode($0.text) }.last
        XCTAssertEqual(rejection?.kind, .joinRejectedInvalidLink)
        XCTAssertFalse(memberKeys(alice, id).contains(mallory.key))
    }

    /// Gruppe nur mit sich selbst (Mitglieder kommen später über den Link): Schreiben geht, die Nachricht gilt als gesendet.
    func testGroupWithoutOthers() async throws {
        let alice = try await peer("Alice")
        let id = try await alice.core.createGroup(name: "Allein", members: [])
        let mayPost = await alice.core.mayPostInGroup(id)
        XCTAssertTrue(mayPost)
        let mid = try await alice.core.send(OutgoingMessage(text: "Notiz"), to: id)
        XCTAssertEqual(status(alice, id, mid), .sent)
        XCTAssertEqual(texts(alice, id).map(\.text), ["Notiz"])
    }
}
