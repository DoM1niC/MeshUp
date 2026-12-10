import Foundation
import XCTest
@testable import MeshUpCore

extension MeshEngine {
    /// Test: Quittung an ein Pseudonym ohne Verzögerung.
    func setPseudonymDoneDelay(_ ms: Int64) { pseudonyms.doneDelay = { ms } }

    /// Test: Netz getaktet bzw. nicht (Tarnabruf).
    func setMetered(_ metered: Bool) { pseudonyms.metered = { metered } }
}

extension Store {
    /// Test: alle eigenen wartenden Umschläge an [recipients] – gleich in welchem Postfach-Stand.
    func testEnvelopes(recipients: [String]) -> [StoredEnvelope] {
        recipients.flatMap { r in
            ((try? db.query("SELECT id FROM envelopes WHERE recipient = ? ORDER BY stored_at", [.text(r)])) ?? []).compactMap { $0.text("id").flatMap(envelope) }
        }
    }
}

/// Anonym beitreten über mehrere Kerne ohne Netz (ChatRepository.joinGroup mit anonymous, IncomingHandler mit pseudonym): Die
/// Umschläge gehen über die Engine des Empfängers ([MeshEngine.receiveFromMailbox]), die die eigene Identität am Tag erkennt –
/// so laufen Pseudonym, Versiegeln, Zuordnung, Gruppenstand, Sperren und Austritt durch den echten Code.
final class AnonymousGroupTests: XCTestCase {

    fileprivate struct Peer {
        let keys: KeyPair
        let core: Messenger
        var key: String { core.myKey }
    }

    /// Ein zugestellter Umschlag: wer ihn versiegelt hat, an welche Identität, Postfach-Stand und Inhalt.
    private struct Sent {
        var from: String
        var sender: String
        var recipient: String
        var mailbox: Int
        var payload: Payload
    }

    private var log = [Sent]()

    private func peer(_ name: String) async throws -> Peer {
        let keys = KeyPair.generate()
        let core = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await core.setProfileName(name)
        await core.engine.setDelegate(core)
        await core.engine.setPseudonymDoneDelay(0)
        return Peer(keys: keys, core: core)
    }

    /// Alle wartenden Umschläge von [from] an eine Identität von [to] (Hauptidentität oder Pseudonym) zustellen – über die Engine
    /// des Empfängers wie aus einem Postfach. Gemerkt wird, wer versiegelt hat.
    @discardableResult
    private func deliver(_ from: Peer, _ to: Peer, file: StaticString = #filePath, line: UInt = #line) async throws -> Int {
        let identities = [to.key] + to.core.store.pseudonyms().map(\.key)
        let pending = from.core.store.testEnvelopes(recipients: identities)
        for e in pending {
            let keys = e.recipient == to.key ? to.keys : await to.core.pseudonymKeys(e.recipient)
            let opened = try EnvelopeCrypto.open(try XCTUnwrap(keys, file: file, line: line), try Envelope.decode(e.data))
            log.append(Sent(from: from.key, sender: opened.senderKey.hex, recipient: e.recipient, mailbox: e.mailbox, payload: try Payload.decode(opened.payload)))
            let intake = await to.core.engine.receiveFromMailbox(e.data)
            XCTAssertEqual(intake, .accepted, file: file, line: line)
            await from.core.envelopeDelivered(e)
            from.core.store.deleteEnvelope(e.id)
        }
        return pending.count
    }

    private func settle(_ peers: [Peer], file: StaticString = #filePath, line: UInt = #line) async throws {
        for _ in 0..<12 {
            var moved = 0
            for a in peers { for b in peers where a.key != b.key { moved += try await deliver(a, b, file: file, line: line) } }
            if moved == 0 { return }
        }
        XCTFail("Zustellung kommt nicht zur Ruhe", file: file, line: line)
    }

    private func texts(_ p: Peer, _ chat: String) -> [ChatMessage] { p.core.store.messages(chat: chat).filter { $0.kind != .system } }

    private func notes(_ p: Peer, _ chat: String) -> [GroupNote] {
        p.core.store.messages(chat: chat).filter { $0.kind == .system }.compactMap { GroupNote.decode($0.text) }
    }

    /// Alles, was [p] verschickt hat, ging von einem seiner Pseudonyme [pseudonyms] aus – nie ein Profil, ein Postfach-Hinweis oder
    /// etwas mit der echten Identität, und nichts davon darf ins Postfach.
    private func assertOnlyPseudonym(_ p: Peer, _ pseudonyms: String..., file: StaticString = #filePath, line: UInt = #line) {
        let sent = log.filter { $0.from == p.key }
        XCTAssertFalse(sent.isEmpty, file: file, line: line)
        for s in sent {
            XCTAssertTrue(pseudonyms.contains(s.sender), "\(s.payload)", file: file, line: line)
            XCTAssertEqual(s.mailbox, MailboxState.never, "\(s.payload)", file: file, line: line)
            switch s.payload {
            case .profile, .nodes, .lastSeen, .route, .status, .device: XCTFail("verrät die Identität: \(s.payload)", file: file, line: line)
            default: break
            }
        }
    }

    /// Alice gründet „Team“ mit Bob; Carol tritt über den Link anonym als [name] bei. Liefert Gruppe, Link und Carols Pseudonym.
    private func anonymousGroup(_ alice: Peer, _ bob: Peer, _ carol: Peer, name: String = "Fuchs") async throws -> (String, GroupInvite, String) {
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        let id = try await alice.core.createGroup(name: "Team", members: [bob.key])
        try await deliver(alice, bob)
        let link = await alice.core.groupInvite(id)
        let invite = try XCTUnwrap(link)
        try await carol.core.joinGroup(invite, name: name, anonymous: true)
        let p = try XCTUnwrap(carol.core.store.group(id)?.selfKey)
        try await settle([alice, bob, carol])
        return (id, invite, p)
    }

    // ------------------------------------------------------------ Beitritt und Nachrichten

    func testAnonymousJoinMessagesBothWaysAdminSeesOnlyThePseudonym() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob"), carol = try await peer("Carol")
        let (id, _, p) = try await anonymousGroup(alice, bob, carol)
        XCTAssertNotEqual(p, carol.key)
        XCTAssertTrue(carol.core.store.isPseudonym(p))

        // Beitrittsanfrage: anonym, mit Fantasienamen, vom Pseudonym.
        let join = try XCTUnwrap(log.first { if case .group(.join) = $0.payload { return $0.from == carol.key }; return false })
        guard case .group(.join(let request)) = join.payload else { return XCTFail() }
        XCTAssertTrue(request.anonymous)
        XCTAssertEqual(request.name, "Fuchs")
        XCTAssertEqual(join.sender, p)

        // Carol: Mitglied unter dem Pseudonym, Hinweis „Du trittst anonym als „Fuchs“ bei“.
        let g = try XCTUnwrap(carol.core.store.group(id))
        XCTAssertTrue(g.active)
        XCTAssertTrue(g.anonymous)
        XCTAssertGreaterThan(g.version, 0)
        let isAdmin = await carol.core.isGroupAdmin(id)
        XCTAssertFalse(isAdmin)
        XCTAssertTrue(carol.isPseudonymChat(id))
        XCTAssertEqual(carol.core.chatSelfKey(id), p)
        XCTAssertEqual(carol.core.anonymousName(id), "Fuchs")
        XCTAssertNil(alice.core.anonymousName(id))
        XCTAssertTrue(notes(carol, id).contains { $0.kind == .joinRequestedAnonymous && $0.text == "Fuchs" })
        XCTAssertTrue(notes(carol, id).contains { $0.kind == .joinedYou })
        let ownName = await carol.core.memberName(p, in: id)
        XCTAssertEqual(ownName, String(localized: "Du"))

        // Admin und Bob sehen nur das Pseudonym – anonym, ohne Kontakt, nichts von Carols echtem Schlüssel.
        for other in [alice, bob] {
            let member = try XCTUnwrap(other.core.store.groupMembers(id).first { $0.key == p })
            XCTAssertTrue(member.anonymous)
            XCTAssertEqual(member.name, "Fuchs")
            XCTAssertNil(other.core.store.contact(p))
            XCTAssertNil(other.core.store.contact(carol.key))
            XCTAssertFalse(other.core.store.groupMembers(id).contains { $0.key == carol.key })
            let shown = await other.core.memberName(p, in: id)
            XCTAssertEqual(shown, String(localized: "Fuchs (anonym)"))
        }
        XCTAssertTrue(notes(alice, id).contains { $0.kind == .memberJoinedLink && $0.names == [GroupNote.anonymous("Fuchs")] })
        // Carol legt für die anderen keine Kontakte an (das echte Konto kennt sie nicht).
        XCTAssertNil(carol.core.store.contact(alice.key))
        XCTAssertNil(carol.core.store.contact(bob.key))

        // Carol schreibt: vom Pseudonym an Alice und Bob.
        let fromCarol = try await carol.core.send(OutgoingMessage(text: "Hallo vom Fuchs"), to: id)
        try await settle([alice, bob, carol])
        for other in [alice, bob] {
            let m = try XCTUnwrap(texts(other, id).first { $0.id == fromCarol })
            XCTAssertEqual(m.sender, p)
            XCTAssertEqual(m.text, "Hallo vom Fuchs")
        }
        XCTAssertEqual(carol.core.store.message(fromCarol, chat: id)?.status, .delivered)

        // Bob schreibt: an das Pseudonym, Carol öffnet es damit.
        let fromBob = try await bob.core.send(OutgoingMessage(text: "Hallo Fuchs"), to: id)
        try await settle([alice, bob, carol])
        let got = try XCTUnwrap(texts(carol, id).first { $0.id == fromBob })
        XCTAssertEqual(got.sender, bob.key)
        XCTAssertTrue(log.contains { $0.from == bob.key && $0.recipient == p })

        // Lesebestätigung vom Pseudonym; Reaktion und Stimme unter dem Pseudonym.
        await carol.core.markRead(chat: id)
        await alice.core.markRead(chat: id)
        try await carol.core.react("👍", to: fromBob, in: id)
        try await settle([alice, bob, carol])
        XCTAssertEqual(bob.core.store.message(fromBob, chat: id)?.status, .read)
        XCTAssertEqual(bob.core.store.message(fromBob, chat: id)?.reactions[p]?.emoji, "👍")
        XCTAssertEqual(carol.core.store.message(fromBob, chat: id)?.reactions[p]?.emoji, "👍")
        XCTAssertNil(carol.core.store.message(fromBob, chat: id)?.reactions[carol.key])

        assertOnlyPseudonym(carol, p)
    }

    // ------------------------------------------------------------ Sperren, erneuter Beitritt, Austritt

    func testBanRenewsTheLinkAndTheOldLinkIsRejected() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob"), carol = try await peer("Carol")
        let (id, invite, p) = try await anonymousGroup(alice, bob, carol)
        let secret = alice.core.store.group(id)?.inviteSecret

        await alice.core.banGroupMember(id, key: p)
        XCTAssertNotEqual(alice.core.store.group(id)?.inviteSecret, secret, "Sperren eines Anonymen erneuert den Link")
        try await settle([alice, bob, carol])
        XCTAssertEqual(carol.core.store.group(id)?.active, false)
        XCTAssertTrue(notes(carol, id).contains { $0.kind == .membersRemovedBanned && $0.names == [GroupNote.me] })
        XCTAssertFalse(bob.core.store.groupMembers(id).contains { $0.key == p })
        XCTAssertTrue(bob.core.store.groupBans(id).contains { $0.key == p })

        // Mit neuem Pseudonym über den alten Link: abgelehnt.
        try await carol.core.joinGroup(invite, name: "Wolf", anonymous: true)
        let p2 = try XCTUnwrap(carol.core.store.group(id)?.selfKey)
        XCTAssertNotEqual(p2, p)
        try await settle([alice, bob, carol])
        XCTAssertEqual(carol.core.store.group(id)?.version, -1)
        XCTAssertTrue(notes(carol, id).contains { $0.kind == .joinRejectedInvalidLink })
        XCTAssertFalse(alice.core.store.groupMembers(id).contains { $0.key == p2 })
        XCTAssertTrue(log.contains { $0.from == alice.key && $0.recipient == p2 })
        assertOnlyPseudonym(carol, p, p2)
    }

    func testLeaveAsPseudonym() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob"), carol = try await peer("Carol")
        let (id, _, p) = try await anonymousGroup(alice, bob, carol)
        try await carol.core.leaveGroup(id)
        XCTAssertEqual(carol.core.store.group(id)?.active, false)
        try await settle([alice, bob, carol])
        for other in [alice, bob] {
            XCTAssertFalse(other.core.store.groupMembers(id).contains { $0.key == p })
            XCTAssertTrue(notes(other, id).contains { $0.kind == .memberLeft && $0.names == [GroupNote.anonymous("Fuchs")] })
        }
        XCTAssertTrue(log.contains { if case .group(.leave) = $0.payload { return $0.from == carol.key && $0.sender == p }; return false })
        assertOnlyPseudonym(carol, p)
    }

    // ------------------------------------------------------------ Was an ein Pseudonym darf

    func testPseudonymTakesOnlyGroupContentOfItsOwnGroup() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob"), carol = try await peer("Carol")
        let (id, _, p) = try await anonymousGroup(alice, bob, carol)

        // Bob schreibt dem Pseudonym direkt und schickt sein Profil: beides verworfen (und quittiert).
        _ = try await bob.core.seal(.message(MessagePayload(id: "direkt-1", sentAt: Store.now(), text: "privat")), to: p, messageId: nil)
        _ = try await bob.core.seal(.profile(await bob.core.profilePayload(for: p, intro: true)), to: p, messageId: nil)
        try await deliver(bob, carol)
        XCTAssertNil(carol.core.store.contact(bob.key))
        XCTAssertNil(carol.core.store.contact(p))
        XCTAssertTrue(carol.core.store.messages(chat: bob.key).isEmpty)
        XCTAssertTrue(carol.core.store.messages(chat: p).isEmpty)

        // Inhalt der anonymen Gruppe an Carols echte Identität: gehört nicht zu ihr – verworfen, nicht zurückgehalten.
        _ = try await bob.core.seal(.message(MessagePayload(id: "falsch-1", sentAt: Store.now(), text: "an die falsche", groupId: id)), to: carol.key, messageId: nil)
        try await deliver(bob, carol)
        XCTAssertNil(carol.core.store.message("falsch-1", chat: id))
        XCTAssertTrue(PendingGroupMessages.decode(carol.core.store.heldGroupMessages(), now: Store.now()).isEmpty)

        // Ein Gruppenstand einer fremden Gruppe an das Pseudonym legt keine Gruppe an.
        _ = await bob.core.ensureContact(alice.key, name: "Alice")
        let other = try await bob.core.createGroup(name: "Andere", members: [alice.key])
        _ = try await bob.core.seal(.group(.update(GroupUpdate(groupId: other, name: "Andere", members: [], admins: [], version: Store.now()))), to: p, messageId: nil)
        try await deliver(bob, carol)
        XCTAssertNil(carol.core.store.group(other))
    }

    // ------------------------------------------------------------ Anonymer Admin

    /// Die App erlaubt anonyme Admins: Sie signieren mit dem Pseudonym, ihr Einladungslink nennt das Pseudonym.
    func testAnonymousAdminSignsAndInvitesAsPseudonym() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob"), carol = try await peer("Carol"), dave = try await peer("Dave")
        let (id, _, p) = try await anonymousGroup(alice, bob, carol)
        await alice.core.setGroupAdmin(id, key: p, admin: true)
        try await settle([alice, bob, carol])
        let isAdmin = await carol.core.isGroupAdmin(id)
        XCTAssertTrue(isAdmin)
        XCTAssertNotNil(carol.core.store.group(id)?.inviteSecret)

        await carol.core.renameGroup(id, name: "Rudel")
        try await settle([alice, bob, carol])
        XCTAssertEqual(alice.core.store.group(id)?.name, "Rudel")
        XCTAssertEqual(bob.core.store.group(id)?.name, "Rudel")
        XCTAssertEqual(bob.core.store.groupTrust(id)?.lastBy, p)

        // Link des anonymen Admins: nennt das Pseudonym; Dave tritt darüber bei, Carol nimmt ihn als Pseudonym auf.
        let link = await carol.core.groupInvite(id)
        let invite = try XCTUnwrap(link)
        XCTAssertEqual(invite.adminKey, p)
        try await dave.core.joinGroup(invite, name: "Dave")
        try await settle([alice, bob, carol, dave])
        XCTAssertEqual(dave.core.store.group(id)?.active, true)
        XCTAssertTrue(dave.core.store.groupMembers(id).contains { $0.key == p && $0.anonymous && $0.admin })
        XCTAssertTrue(alice.core.store.groupMembers(id).contains { $0.key == dave.key })
        assertOnlyPseudonym(carol, p)
    }

    // ------------------------------------------------------------ Zustellung über eine Verbindung

    /// Ein Umschlag an ein Pseudonym erreicht dessen Gerät über das Inventar einer Verbindung, die mit den Hauptidentitäten
    /// läuft: Alice bietet ihn an (Größen vorweg), Carols Gerät fordert zur Tarnung an, öffnet ihn mit dem Pseudonym und quittiert.
    func testInventoryDeliversToThePseudonymOverAMainLink() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob"), carol = try await peer("Carol")
        let (id, _, p) = try await anonymousGroup(alice, bob, carol)
        await alice.core.engine.start()
        await carol.core.engine.start()
        await carol.core.engine.setMetered(false)

        let mid = try await alice.core.send(OutgoingMessage(text: "Über den Tunnel"), to: id)
        let tag = Messenger.groupEnvelopeTag(chat: id, messageId: mid)
        let waiting = alice.core.store.testEnvelopes(recipients: [p]).filter { $0.messageId == tag }
        XCTAssertEqual(waiting.count, 1)

        let (a, b) = MemoryStream.pair()
        async let left = alice.core.engine.accept(stream: a, kind: .relay, initiator: true)
        async let right = carol.core.engine.accept(stream: b, kind: .relay, initiator: false)
        let (l, r) = await (left, right)
        XCTAssertEqual(l, carol.key)
        XCTAssertEqual(r, alice.key)

        // Ankommen und quittiert werden (Quittung an ein Pseudonym hier ohne Verzögerung).
        var tries = 0
        while tries < 250 && (alice.core.store.envelope(waiting[0].id) != nil || !texts(carol, id).contains(where: { $0.id == mid })) {
            tries += 1
            try await Task.sleep(nanoseconds: 20_000_000)
        }
        let m = try XCTUnwrap(texts(carol, id).first { $0.id == mid })
        XCTAssertEqual(m.sender, alice.key)
        XCTAssertNil(alice.core.store.envelope(waiting[0].id), "per DONE zugestellt")
        await alice.core.engine.stop()
        await carol.core.engine.stop()
    }
}

private extension AnonymousGroupTests.Peer {
    func isPseudonymChat(_ id: String) -> Bool { core.isPseudonymChat(id) }
}
