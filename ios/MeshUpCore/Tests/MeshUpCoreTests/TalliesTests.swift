import Foundation
import XCTest
@testable import MeshUpCore

/// Reaktionen und Stimmen in Ankündigungsgruppen: nur an die Admins, der Verfasser verteilt einen Stand mit Zählern
/// (TalliesTest der App, dazu Speicher und Oberflächen-Hilfen).
final class TalliesTests: XCTestCase {
    private func reaction(_ emoji: String, at: Int64 = 10) -> ChatMessage.Reaction { .init(emoji: emoji, at: at) }

    private func tally(_ at: Int64, _ counts: (String, Int)..., votes: [Int] = [], voters: Int = 0) -> Tally {
        Tally(messageId: "m-1", groupId: "g-1", at: at, reactions: counts.map { Tally.Count(emoji: $0.0, n: $0.1) }, votes: votes, voters: voters)
    }

    /// Stimmen je Antwort wie in der Blase (Polls.tally der App).
    private func perOption(_ votes: [String: ChatMessage.Vote], _ options: Int) -> [Int] {
        (0..<options).map { i in votes.values.filter { $0.choices.contains(i) }.count }
    }

    func testMembersSendOnlyToAdminsWhenTheAuthorDistributes() {
        let tally = Messenger.featureAnnounceTally
        XCTAssertEqual(tally, 4096)
        XCTAssertEqual(Messenger.helloFeatures & tally, tally, "das Hello nennt das Merkmal")
        XCTAssertTrue(Tallies.routeToAdmins(announce: true, iAmAdmin: false, anonymous: false, outgoing: false, authorFeatures: tally))
        // Ältere Verfasser (ohne Merkmal): wie bisher an alle – sonst sähe niemand die Reaktion.
        XCTAssertFalse(Tallies.routeToAdmins(announce: true, iAmAdmin: false, anonymous: false, outgoing: false, authorFeatures: Messenger.featureCommunities))
        // Gewöhnliche Gruppe, eigene Admin-Rolle, anonym, eigene Nachricht: wie bisher.
        XCTAssertFalse(Tallies.routeToAdmins(announce: false, iAmAdmin: false, anonymous: false, outgoing: false, authorFeatures: tally))
        XCTAssertFalse(Tallies.routeToAdmins(announce: true, iAmAdmin: true, anonymous: false, outgoing: false, authorFeatures: tally))
        XCTAssertFalse(Tallies.routeToAdmins(announce: true, iAmAdmin: false, anonymous: true, outgoing: false, authorFeatures: tally))
        XCTAssertFalse(Tallies.routeToAdmins(announce: true, iAmAdmin: false, anonymous: false, outgoing: true, authorFeatures: tally))
        // Verteilen tut nur das Hauptgerät des Verfassers.
        XCTAssertTrue(Tallies.distributes(announce: true, outgoing: true, primary: true, anonymous: false))
        XCTAssertFalse(Tallies.distributes(announce: true, outgoing: true, primary: false, anonymous: false))
        XCTAssertFalse(Tallies.distributes(announce: true, outgoing: false, primary: true, anonymous: false))
        XCTAssertFalse(Tallies.distributes(announce: true, outgoing: true, primary: true, anonymous: true))
    }

    func testCountsWithoutNamesAndWithoutPlaceholders() {
        let rows = ["a": reaction("❤️"), "b": reaction("❤️"), "c": reaction("👍"), "#t:0": reaction("😂"), "d": reaction("")]
        XCTAssertEqual(Tallies.reactionCounts(rows), [Tally.Count(emoji: "❤️", n: 2), Tally.Count(emoji: "👍", n: 1)])
        let votes: [String: ChatMessage.Vote] = ["a": .init(choices: [0, 2], at: 1), "b": .init(choices: [2], at: 1), "c": .init(choices: [], at: 1),
                                                 "#t:0": .init(choices: [1], at: 1)]
        let counted = Tallies.voteCounts(votes, optionCount: 3)
        XCTAssertEqual(counted.votes, [1, 0, 2])
        XCTAssertEqual(counted.voters, 2)
        // Gleich viele: nach dem Emoji (UTF-16 wie Kotlin), damit beide Seiten denselben Stand bauen.
        XCTAssertEqual(Tallies.reactionCounts(["a": reaction("👍"), "b": reaction("❤️")]).map(\.emoji), ["❤️", "👍"])
    }

    func testPlaceholderRowsKeepOwnReactionVisibleAndNotDoubled() {
        // Stand: 5 Herzen, 2 Daumen. Meine Reaktion (Herz) war älter als der Stand – dort schon mitgezählt.
        let t = tally(100, ("❤️", 5), ("👍", 2))
        let counted = Tallies.reactionRows(t, mine: reaction("❤️", at: 90))
        XCTAssertEqual(counted.count, 6)
        XCTAssertEqual(counted.values.filter { $0.emoji == "❤️" }.count, 4)
        XCTAssertTrue(counted.keys.allSatisfy(Tallies.isSynthetic))
        XCTAssertTrue(counted.values.allSatisfy { $0.at == 100 })
        // Eben reagiert (nach dem Stand): kommt oben drauf, bis der nächste Stand sie enthält.
        XCTAssertEqual(Tallies.reactionRows(t, mine: reaction("❤️", at: 120)).values.filter { $0.emoji == "❤️" }.count, 5)
        // Grenze: nie mehr Zeilen als Mitglieder – auch bei unsinnig großen Zahlen.
        XCTAssertEqual(Tallies.reactionRows(tally(100, ("❤️", 1000)), mine: nil, limit: 3).count, 3)
        XCTAssertEqual(Tallies.reactionRows(tally(100, ("❤️", .max), ("👍", .min)), mine: reaction("❤️", at: 1), limit: 3).count, 3)
        // Buchstaben sind kein Emoji (wie onReaction).
        XCTAssertTrue(Tallies.reactionRows(tally(100, ("abc", 3)), mine: nil).isEmpty)
    }

    func testPlaceholderVotersMatchCountsAndVoters() {
        // Mehrfachauswahl: 4 Abstimmende, Antworten 0:3, 1:2, 2:1.
        let rows = Tallies.voteRows(tally(100, votes: [3, 2, 1], voters: 4), mine: nil, optionCount: 3, multiple: true)
        XCTAssertEqual(rows.count, 4)
        XCTAssertEqual(perOption(rows, 3), [3, 2, 1])
        XCTAssertTrue(rows.keys.allSatisfy(Tallies.isSynthetic))
        // Eigene Stimme (älter als der Stand) zieht ab; sie bleibt als echter Eintrag.
        var withMine = Tallies.voteRows(tally(100, votes: [3, 2, 1], voters: 4), mine: .init(choices: [0], at: 50), optionCount: 3, multiple: true)
        withMine["me"] = .init(choices: [0], at: 50)
        XCTAssertEqual(perOption(withMine, 3), [3, 2, 1])
        XCTAssertEqual(withMine.count, 4)
        // Einfachauswahl: je Platzhalter genau eine Antwort.
        let single = Tallies.voteRows(tally(100, votes: [2, 1], voters: 3), mine: nil, optionCount: 2, multiple: false)
        XCTAssertTrue(single.values.allSatisfy { $0.choices.count == 1 })
        XCTAssertEqual(perOption(single, 2), [2, 1])
        // Passt nicht zur Umfrage bzw. unsinnig: nichts – und nie mehr als [limit].
        XCTAssertTrue(Tallies.voteRows(tally(100, votes: [1], voters: 1), mine: nil, optionCount: 2, multiple: false).isEmpty)
        XCTAssertTrue(Tallies.voteRows(tally(100, votes: [1, -1], voters: 1), mine: nil, optionCount: 2, multiple: false).isEmpty)
        XCTAssertTrue(Tallies.voteRows(tally(100, votes: [0, 0], voters: .min), mine: .init(choices: [0], at: 1), optionCount: 2, multiple: true).isEmpty)
        XCTAssertEqual(Tallies.voteRows(tally(100, votes: [.max, .max], voters: .max), mine: nil, optionCount: 2, multiple: false, limit: 5).count, 5)
    }

    func testOnlyNewerTalliesAndPayloadRoundTrip() throws {
        XCTAssertTrue(Tallies.newer(tally(100), lastAt: 0, now: 200))
        XCTAssertFalse(Tallies.newer(tally(100), lastAt: 100, now: 200))
        XCTAssertFalse(Tallies.newer(tally(10 * 24 * 3_600_000), lastAt: 0, now: 0))
        let t = tally(100, ("❤️", 5), votes: [1, 2], voters: 3)
        XCTAssertEqual(try Payload.decode(Payload.community(.tally(t)).encode()), .community(.tally(t)))
        // Markierte Nachricht: ältere Versionen überlesen das Feld, die Bytes ohne Markierung bleiben wie bisher.
        var m = MessagePayload(id: "x", sentAt: 1, text: "hi", groupId: "g")
        let plain = try Payload.message(m).encode()
        guard case .message(let decoded) = try Payload.decode(plain) else { return XCTFail("msg") }
        XCTAssertFalse(decoded.tally)
        m.tally = true
        let marked = try Payload.message(m).encode()
        guard case .message(let decodedMarked) = try Payload.decode(marked) else { return XCTFail("msg") }
        XCTAssertTrue(decodedMarked.tally)
        XCTAssertGreaterThan(marked.count, plain.count)
    }

    func testDebounceCollectsAndSpacesTallies() {
        var d = TallyDebounce()
        XCTAssertEqual(d.delayMs, 20_000)
        XCTAssertEqual(d.gapMs, 60_000)
        // 50 Herzen in kurzer Zeit: ein Stand nach 20 s.
        let first = d.changed("m1", now: 0)
        XCTAssertEqual(first?.waitMs, 20_000)
        for i in 1..<50 { XCTAssertNil(d.changed("m1", now: Int64(i))) }
        XCTAssertTrue(d.fire("m1", token: first!.token, now: 20_000))
        XCTAssertFalse(d.fire("m1", token: first!.token, now: 20_001), "nur einmal")
        // Gleich danach: frühestens 60 s nach dem letzten – also bei 80 s.
        let second = d.changed("m1", now: 20_000)
        XCTAssertEqual(second?.waitMs, 60_000)
        // Andere Nachricht: unabhängig.
        XCTAssertEqual(d.changed("m2", now: 20_000)?.waitMs, 20_000)
        // Lange nach dem letzten Stand: wieder 20 s.
        XCTAssertTrue(d.fire("m1", token: second!.token, now: 80_000))
        XCTAssertEqual(d.changed("m1", now: 500_000)?.waitMs, 20_000)
    }

    func testReactionsReachAModeratorAuthorToo() {
        let admins = ["a1", "a2"]
        // Beitrag eines Moderators: an die Admins und an ihn – er sammelt und verteilt den Stand.
        XCTAssertEqual(Tallies.recipients(admins: admins, moderators: ["m1"], author: "m1"), ["a1", "a2", "m1"])
        // Beitrag eines Admins: nur die Admins (er ist schon dabei).
        XCTAssertEqual(Tallies.recipients(admins: admins, moderators: ["m1"], author: "a1"), admins)
        // Ein normales Mitglied als Verfasser (ältere Stände) bekommt nichts zusätzlich.
        XCTAssertEqual(Tallies.recipients(admins: admins, moderators: ["m1"], author: "x"), admins)
        XCTAssertEqual(Tallies.recipients(admins: [], moderators: ["m1"], author: "m1"), ["m1"])
    }

    // ------------------------------------------------------------ Speicher und Oberfläche

    func testStoreReplacesOthersKeepsOwnAndIgnoresOlderTallies() throws {
        let store = try Store(path: nil)
        let me = String(repeating: "a", count: 64), anna = String(repeating: "b", count: 64), ben = String(repeating: "c", count: 64)
        let chat = "g-1"
        XCTAssertTrue(store.insert(ChatMessage(id: "m-1", chat: chat, outgoing: false, kind: .text, text: "Wer kommt?", sentAt: 1, receivedAt: 1,
                                               status: .delivered, read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false)))
        store.setExtras(chat: chat, id: "m-1", poll: PollInfo(options: ["Ja", "Nein"], multiple: false), link: nil, thread: nil, forwarded: false)
        store.setReaction(chat: chat, messageId: "m-1", from: me, emoji: "❤️", at: 50)
        store.setReaction(chat: chat, messageId: "m-1", from: anna, emoji: "❤️", at: 60)
        store.setVote(chat: chat, pollId: "m-1", voter: me, choices: [0], at: 50)
        store.setVote(chat: chat, pollId: "m-1", voter: ben, choices: [1], at: 60)

        // Stand: 3 Herzen (meins dabei), Stimmen 2:1 von 3.
        XCTAssertTrue(store.applyTally(chat: chat, messageId: "m-1", me: me, tally(100, ("❤️", 3), votes: [2, 1], voters: 3), limit: 10, now: 200))
        var m = try XCTUnwrap(store.message("m-1", chat: chat))
        XCTAssertEqual(m.reactions.count, 3, "meins + 2 Platzhalter, Anna nur noch gezählt")
        XCTAssertEqual(m.reactions[me]?.emoji, "❤️")
        XCTAssertNil(m.reactions[anna])
        XCTAssertEqual(m.voteCounts(), [2, 1])
        XCTAssertEqual(m.votes[me]?.choices, [0])
        XCTAssertNil(m.votes[ben])
        XCTAssertEqual(Tallies.lastAt(m), 100)
        // Älterer bzw. gleich alter Stand: nicht.
        XCTAssertFalse(store.applyTally(chat: chat, messageId: "m-1", me: me, tally(100, ("👍", 9)), limit: 10, now: 200))
        XCTAssertFalse(store.applyTally(chat: chat, messageId: "m-1", me: me, tally(90, ("👍", 9)), limit: 10, now: 200))

        // Oberfläche: eigene zuerst, Platzhalter nur als Zahl.
        let split = Tallies.split(m.reactions, me: me)
        XCTAssertEqual(split.named.map(\.key), [me])
        XCTAssertEqual(split.others.map(\.emoji), ["❤️"])
        XCTAssertEqual(split.others.map(\.count), [2])
        let yes = Tallies.voters(m.votes, option: 0, me: me)
        XCTAssertEqual(yes.named, [me])
        XCTAssertEqual(yes.others, 1)

        // Beendet: Der Endstand mit Namen gilt, ein späterer Stand ändert die Stimmen nicht mehr (die Reaktionen schon).
        store.closePoll(chat: chat, pollId: "m-1", votes: [me: .init(choices: [0], at: 50), anna: .init(choices: [0], at: 70), ben: .init(choices: [1], at: 60)])
        XCTAssertTrue(store.applyTally(chat: chat, messageId: "m-1", me: me, tally(300, ("❤️", 4), votes: [5, 5], voters: 10), limit: 10, now: 400))
        m = try XCTUnwrap(store.message("m-1", chat: chat))
        XCTAssertEqual(Set(m.votes.keys), [me, anna, ben])
        XCTAssertEqual(m.reactions.count, 4)
    }
}
