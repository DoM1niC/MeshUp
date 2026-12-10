import Foundation
import XCTest
@testable import MeshUpCore

/// Reaktionen und Stimmen in Ankündigungsgruppen über mehrere Kerne ohne Netz (ChatRepository.react/vote/sendTally und
/// IncomingHandler.onTally der App): Mitglieder schicken nur an die Admins, der Verfasser verteilt den Stand, Mitglieder sehen
/// Zähler, Admins Namen. Die Umschläge gehen über die Engine des Empfängers (wie aus dem Postfach) – so laufen auch Pseudonyme
/// durch den echten Code.
final class TallyMessengerTests: XCTestCase {
    /// Ein zugestellter Umschlag: von wem (Kern), an welche Identität und was.
    private struct Sent {
        var from: String
        var recipient: String
        var payload: Payload
    }

    private var log = [Sent]()

    private func peer(_ name: String) async throws -> SocialPeer {
        let p = try await SocialPeer.make(name)
        await p.core.engine.setDelegate(p.core)
        await p.core.engine.setPseudonymDoneDelay(0)
        return p
    }

    @discardableResult
    private func deliver(_ from: SocialPeer, _ to: SocialPeer, file: StaticString = #filePath, line: UInt = #line) async throws -> Int {
        let identities = [to.key] + to.core.store.pseudonyms().map(\.key)
        let pending = from.core.store.testEnvelopes(recipients: identities)
        for e in pending {
            let keys = e.recipient == to.key ? to.keys : await to.core.pseudonymKeys(e.recipient)
            let opened = try EnvelopeCrypto.open(try XCTUnwrap(keys, file: file, line: line), try Envelope.decode(e.data))
            log.append(Sent(from: from.key, recipient: e.recipient, payload: try Payload.decode(opened.payload)))
            let intake = await to.core.engine.receiveFromMailbox(e.data)
            XCTAssertEqual(intake, .accepted, file: file, line: line)
            await from.core.envelopeDelivered(e)
            from.core.store.deleteEnvelope(e.id)
        }
        return pending.count
    }

    private func settle(_ peers: [SocialPeer], file: StaticString = #filePath, line: UInt = #line) async throws {
        for _ in 0..<12 {
            var moved = 0
            for a in peers { for b in peers where a.key != b.key { moved += try await deliver(a, b, file: file, line: line) } }
            if moved == 0 { return }
        }
        XCTFail("Zustellung kommt nicht zur Ruhe", file: file, line: line)
    }

    /// Empfänger der wartenden Umschläge von [p] (vor dem Zustellen).
    private func waiting(_ p: SocialPeer, to peers: [SocialPeer]) -> Set<String> {
        Set(p.core.store.testEnvelopes(recipients: peers.map(\.key)).map(\.recipient))
    }

    private func message(_ p: SocialPeer, _ id: String, in chat: String, file: StaticString = #filePath, line: UInt = #line) throws -> ChatMessage {
        try XCTUnwrap(p.core.store.message(id, chat: chat), file: file, line: line)
    }

    /// Reaktionen je Emoji wie in der Blase (Platzhalter zählen mit).
    private func counts(_ m: ChatMessage) -> [String: Int] {
        Dictionary(grouping: m.reactions.values.map(\.emoji), by: { $0 }).mapValues(\.count)
    }

    func testMembersReactOnlyToAdminsAndSeeCountsAdminsSeeNames() async throws {
        let boss = try await peer("Chefin"), vice = try await peer("Vize")
        let anna = try await peer("Anna"), ben = try await peer("Ben"), carl = try await peer("Carl")
        let all = [boss, vice, anna, ben, carl]
        let members = [anna, ben, carl]
        await SocialPeer.befriend(all)
        let id = try await boss.core.createGroup(name: "Verein", members: [vice, anna, ben, carl].map(\.key), announce: true)
        await boss.core.setGroupAdmin(id, key: vice.key, admin: true)
        try await settle(all)

        // Ankündigung und Umfrage der Admin: markiert – die Mitglieder merken sich, dass sie den Stand verteilt.
        let post = try await boss.core.send(OutgoingMessage(text: "Sommerfest am Samstag"), to: id)
        let poll = try await boss.core.send(OutgoingMessage(text: "Wer hilft?", poll: PollInfo(options: ["Ich", "Nicht"], multiple: false)), to: id)
        try await settle(all)
        let marked = log.compactMap { s -> MessagePayload? in if case .message(let m) = s.payload, m.groupId == id { return m } else { return nil } }
        XCTAssertEqual(marked.count, 8)
        XCTAssertTrue(marked.allSatisfy(\.tally))
        for p in members {
            let features = await p.core.peerFeatures(boss.key)
            XCTAssertNotEqual(features & Messenger.featureAnnounceTally, 0)
        }

        // Mitglieder reagieren und stimmen ab: nur an die Admins, die eigene Reaktion ist sofort da.
        try await anna.core.react("❤️", to: post, in: id)
        try await ben.core.react("❤️", to: post, in: id)
        try await carl.core.react("👍", to: post, in: id)
        try await anna.core.vote([0], poll: poll, in: id)
        try await ben.core.vote([0], poll: poll, in: id)
        try await carl.core.vote([1], poll: poll, in: id)
        for p in members {
            let name = await p.core.profileName
            XCTAssertEqual(waiting(p, to: all), [boss.key, vice.key], "\(name) schickt nur an die Admins")
        }
        XCTAssertEqual(try message(anna, post, in: id).reactions[anna.key]?.emoji, "❤️")
        try await settle(all)

        // Admins sehen die Namen; Mitglieder vor dem Stand nur die eigene Reaktion.
        for admin in [boss, vice] {
            let m = try message(admin, post, in: id)
            XCTAssertEqual(Set(m.reactions.keys), [anna.key, ben.key, carl.key])
            XCTAssertEqual(Set(try message(admin, poll, in: id).votes.keys), [anna.key, ben.key, carl.key])
        }
        XCTAssertEqual(Set(try message(anna, post, in: id).reactions.keys), [anna.key])

        // Der Verfasser verteilt entprellt: nach 20 s (hier sofort) an die Mitglieder ohne Admin-Rolle, ohne Namen.
        let pending = await boss.core.tallyDebounce.pending.count
        XCTAssertEqual(pending, 2, "je Nachricht ein Stand")
        let vicePending = await vice.core.tallyDebounce.pending.count
        XCTAssertEqual(vicePending, 0, "nur der Verfasser verteilt")
        await boss.core.flushTallies()
        XCTAssertEqual(waiting(boss, to: all), Set(members.map(\.key)))
        // Ab zwei Empfängern per Sammel-Ablage: je Stand ein Blob, je Mitglied ein Verweis.
        let fans = await boss.core.mailbox.fans
        let sealed = boss.core.store.testEnvelopes(recipients: members.map(\.key))
        XCTAssertEqual(sealed.count, 6)
        let refs = sealed.compactMap { fans.ref($0.id) }
        XCTAssertEqual(refs.count, 6)
        XCTAssertEqual(Set(refs.map(\.content)).count, 2)
        log.removeAll()
        try await settle(all)
        let tallies = log.compactMap { s -> (String, Tally)? in if case .community(.tally(let t)) = s.payload { return (s.recipient, t) } else { return nil } }
        XCTAssertEqual(tallies.count, 6)
        XCTAssertEqual(Set(tallies.map(\.0)), Set(members.map(\.key)))
        let postTally = try XCTUnwrap(tallies.first { $0.1.messageId == post }?.1)
        XCTAssertEqual(postTally.reactions, [Tally.Count(emoji: "❤️", n: 2), Tally.Count(emoji: "👍", n: 1)])
        let pollTally = try XCTUnwrap(tallies.first { $0.1.messageId == poll }?.1)
        XCTAssertEqual(pollTally.votes, [2, 1])
        XCTAssertEqual(pollTally.voters, 3)

        // Mitglieder: Zähler stimmen, die eigene Reaktion bzw. Stimme bleibt echt und zählt nicht doppelt, keine fremden Namen.
        for p in members {
            let name = await p.core.profileName
            let m = try message(p, post, in: id)
            XCTAssertEqual(counts(m), ["❤️": 2, "👍": 1], name)
            XCTAssertEqual(m.reactions.keys.filter { !Tallies.isSynthetic($0) }, [p.key])
            let v = try message(p, poll, in: id)
            XCTAssertEqual(v.voteCounts(), [2, 1])
            XCTAssertEqual(v.votes.keys.filter { !Tallies.isSynthetic($0) }, [p.key])
        }
        let annaSplit = Tallies.split(try message(anna, post, in: id).reactions, me: anna.key)
        XCTAssertEqual(annaSplit.named.map(\.key), [anna.key])
        XCTAssertEqual(annaSplit.others.map(\.emoji), ["❤️", "👍"])
        XCTAssertEqual(annaSplit.others.map(\.count), [1, 1])
        // Admins behalten die echten Einträge (der Stand geht nicht an sie).
        XCTAssertEqual(Set(try message(vice, post, in: id).reactions.keys), [anna.key, ben.key, carl.key])

        // Anna ändert ihre Reaktion: sofort sichtbar, der nächste Stand zählt sie mit – wieder nicht doppelt.
        try await anna.core.react("😂", to: post, in: id)
        XCTAssertEqual(counts(try message(anna, post, in: id)), ["❤️": 1, "👍": 1, "😂": 1])
        try await settle(all)
        await boss.core.flushTallies()
        try await settle(all)
        XCTAssertEqual(counts(try message(anna, post, in: id)), ["❤️": 1, "👍": 1, "😂": 1])
        XCTAssertEqual(counts(try message(ben, post, in: id)), ["❤️": 1, "👍": 1, "😂": 1])

        // Beendet: Der Endstand mit Namen gilt wie bisher.
        try await boss.core.closePoll(poll, in: id)
        try await settle(all)
        let closed = try message(anna, poll, in: id)
        XCTAssertTrue(closed.pollClosed)
        XCTAssertEqual(Set(closed.votes.keys), [anna.key, ben.key, carl.key])

        // Admins reagieren an alle; kennt ein Mitglied das Merkmal des Verfassers nicht (ältere Version), wie bisher an alle.
        try await vice.core.react("🙏", to: post, in: id)
        XCTAssertEqual(waiting(vice, to: all), [boss.key, anna.key, ben.key, carl.key])
        anna.core.store.setPeerFeatures(boss.key, Messenger.featureCommunities)
        try await anna.core.react("❤️", to: post, in: id)
        XCTAssertEqual(waiting(anna, to: all), [boss.key, vice.key, ben.key, carl.key])
    }

    func testAnonymousMemberSendsToAllAndIgnoresTallies() async throws {
        let boss = try await peer("Chefin"), anna = try await peer("Anna"), ben = try await peer("Ben"), carol = try await peer("Carol")
        let all = [boss, anna, ben, carol]
        await SocialPeer.befriend([boss, anna, ben])
        let id = try await boss.core.createGroup(name: "Verein", members: [anna.key, ben.key], announce: true)
        try await settle(all)
        let link = await boss.core.groupInvite(id)
        let invite = try XCTUnwrap(link)
        try await carol.core.joinGroup(invite, name: "Fuchs", anonymous: true)
        try await settle(all)
        let pseudonym = try XCTUnwrap(carol.core.store.group(id)?.selfKey)
        XCTAssertTrue(carol.core.store.groupMembers(id).contains { $0.key == pseudonym })

        let post = try await boss.core.send(OutgoingMessage(text: "Neuigkeiten"), to: id)
        try await settle(all)
        // Unter einem Pseudonym lernt Carol nichts über die Hauptidentität der Admin – und schickt wie bisher an alle.
        try await carol.core.react("❤️", to: post, in: id)
        let fromCarol = carol.core.store.testEnvelopes(recipients: [boss.key, anna.key, ben.key]).map(\.recipient)
        XCTAssertEqual(Set(fromCarol), [boss.key, anna.key, ben.key])
        try await anna.core.react("❤️", to: post, in: id)
        XCTAssertEqual(Set(anna.core.store.testEnvelopes(recipients: [boss.key, ben.key, pseudonym]).map(\.recipient)), [boss.key])
        try await settle(all)

        // Der Stand geht an alle ohne Admin-Rolle – das Pseudonym verwirft ihn wie die App.
        await boss.core.flushTallies()
        log.removeAll()
        try await settle(all)
        let tallyRecipients = log.compactMap { s -> String? in if case .community(.tally) = s.payload { return s.recipient } else { return nil } }
        XCTAssertEqual(Set(tallyRecipients), [anna.key, ben.key, pseudonym])
        let atCarol = try message(carol, post, in: id)
        XCTAssertFalse(atCarol.reactions.keys.contains(where: Tallies.isSynthetic))
        XCTAssertEqual(Set(atCarol.reactions.keys), [pseudonym])
        // Ben (kein Admin, Hauptidentität) zählt beide – Carols direkte Reaktion ersetzt der Stand.
        let atBen = try message(ben, post, in: id)
        XCTAssertEqual(counts(atBen), ["❤️": 2])
        XCTAssertTrue(atBen.reactions.keys.allSatisfy(Tallies.isSynthetic))
    }
}
