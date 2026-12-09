import Foundation
import XCTest
@testable import MeshUpCore

/// Regeln des Feeds ohne Datenbank und Netz – portiert aus FeedsTest.kt, FeedExtrasTest.kt und FeedAuthTest.kt der App.
final class FeedRulesTests: XCTestCase {
    private let me = String(repeating: "a", count: 64)
    private let anna = String(repeating: "b", count: 64)
    private let ben = String(repeating: "c", count: 64)
    private let now: Int64 = 1_800_000_000_000
    private let day: Int64 = 86_400_000

    private func post(id: String = "p1", text: String? = "Hallo", reply: FeedRef? = nil, boost: FeedBoost? = nil, author: FeedAuthor? = nil) -> FeedPost {
        var p = FeedPost(id: id, sentAt: 1_800_000_000_000, text: text)
        p.reply = reply
        p.boost = boost
        p.author = author
        return p
    }

    func testPostsOnlyFromPeopleIFollow() {
        XCTAssertEqual(FeedRules.classify(post(), sender: anna, me: me, following: true), .followed)
        XCTAssertEqual(FeedRules.classify(post(), sender: anna, me: me, following: false), .drop)
        XCTAssertEqual(FeedRules.classify(post(), sender: me, me: me, following: true), .drop)
        XCTAssertEqual(FeedRules.classify(post(id: "../x"), sender: anna, me: me, following: true), .drop)
        XCTAssertEqual(FeedRules.classify(post(text: " "), sender: anna, me: me, following: true), .drop)
    }

    func testCommentsOnMyPostsComeFromAnyone() {
        let comment = post(reply: FeedRef(author: me, id: "mine"))
        XCTAssertEqual(FeedRules.classify(comment, sender: ben, me: me, following: false), .commentOnMine)
        let other = post(reply: FeedRef(author: anna, id: "hers"))
        XCTAssertEqual(FeedRules.classify(other, sender: ben, me: me, following: false), .drop)
        XCTAssertEqual(FeedRules.classify(other, sender: ben, me: me, following: true), .followed)
        XCTAssertEqual(FeedRules.classify(post(reply: FeedRef(author: "kurz", id: "x")), sender: anna, me: me, following: true), .drop)
    }

    func testOnlyThePostAuthorRelaysComments() {
        let relayed = post(reply: FeedRef(author: anna, id: "hers"), author: FeedAuthor(key: ben, name: "Ben"))
        XCTAssertEqual(FeedRules.classify(relayed, sender: anna, me: me, following: true), .relayed)
        XCTAssertEqual(FeedRules.classify(relayed, sender: anna, me: me, following: false), .drop)
        XCTAssertEqual(FeedRules.classify(post(reply: FeedRef(author: ben, id: "his"), author: FeedAuthor(key: ben, name: "Ben")), sender: anna, me: me, following: true), .drop)
        XCTAssertEqual(FeedRules.classify(post(author: FeedAuthor(key: ben, name: "Ben")), sender: anna, me: me, following: true), .drop)
        XCTAssertEqual(FeedRules.classify(post(reply: FeedRef(author: anna, id: "hers"), author: FeedAuthor(key: me, name: "Ich")), sender: anna, me: me, following: true), .drop)
        XCTAssertEqual(FeedRules.classify(post(reply: FeedRef(author: anna, id: "hers"), author: FeedAuthor(key: anna, name: "Anna")), sender: anna, me: me, following: true), .drop)
    }

    func testBoostsNeedTheOriginalContent() {
        var boost = FeedBoost(author: ben, name: "Ben", id: "orig", sentAt: 1_700_000_000_000)
        boost.text = "Original"
        XCTAssertEqual(FeedRules.classify(post(text: nil, boost: boost), sender: anna, me: me, following: true), .followed)
        var empty = boost
        empty.text = nil
        XCTAssertEqual(FeedRules.classify(post(text: nil, boost: empty), sender: anna, me: me, following: true), .drop)
        XCTAssertEqual(FeedRules.classify(post(reply: FeedRef(author: me, id: "mine"), boost: boost), sender: anna, me: me, following: true), .drop)
    }

    func testAnswersToCommentsStayUnderThePost() throws {
        var answer = FeedPost(id: "p9", sentAt: 1, text: "Stimmt")
        answer.reply = FeedRef(author: anna, id: "hers")
        answer.quote = FeedRef(author: ben, id: "c1")
        XCTAssertEqual(FeedRules.classify(answer, sender: anna, me: me, following: true), .followed)
        guard case .feed(.post(let decoded)) = try Payload.decode(Payload.feed(.post(answer)).encode()) else { return XCTFail() }
        XCTAssertEqual(decoded.quote, FeedRef(author: ben, id: "c1"))
        var noReply = answer
        noReply.reply = nil
        XCTAssertEqual(FeedRules.classify(noReply, sender: anna, me: me, following: true), .drop)
        var badQuote = answer
        badQuote.quote = FeedRef(author: "kurz", id: "c1")
        XCTAssertEqual(FeedRules.classify(badQuote, sender: anna, me: me, following: true), .drop)
    }

    func testHashtagsAreFoundAndCounted() {
        XCTAssertEqual(FeedRules.tags("Los #Mesh, #urlaub_2026! #mesh und #Über, kein#tag, #x, ##doppelt"), ["mesh", "urlaub_2026", "über"])
        XCTAssertEqual(FeedRules.tags(nil), [])
        let found = FeedRules.tagRanges("Hi #Mesh")
        XCTAssertEqual(found.count, 1)
        XCTAssertEqual("Hi #Mesh"[found[0].range], "#Mesh")
        XCTAssertEqual(found[0].tag, "mesh")
        XCTAssertEqual(FeedRules.topTags(["#mesh #mesh", "#mesh #bb", "#aa", nil, "#bb"], limit: 3), ["bb", "mesh", "aa"])
        XCTAssertEqual(FeedRules.encodeTags(["mesh", "test"]), " mesh test ")
        XCTAssertNil(FeedRules.encodeTags([]))
        XCTAssertEqual(FeedRules.likePattern(" 50% _x "), "%50\\% \\_x%")
    }

    func testTimesNeverLieInTheFuture() {
        XCTAssertEqual(FeedRules.clampTime(now - 5, now: now), now - 5)
        XCTAssertEqual(FeedRules.clampTime(now + 60_000, now: now), now)
        XCTAssertEqual(FeedRules.clampTime(0, now: now), now)
        XCTAssertEqual(FeedRules.nextAt(last: 10, now: 5), 11)
        XCTAssertEqual(FeedRules.nextAt(last: 10, now: 20), 20)
        XCTAssertTrue(FeedRules.newer(5, than: 4))
        XCTAssertFalse(FeedRules.newer(4, than: 4))
        XCTAssertFalse(FeedRules.newer(0, than: -1))
    }

    func testReactionsCountPerEmoji() {
        XCTAssertEqual(FeedRules.reaction(nil), "❤️")
        XCTAssertEqual(FeedRules.reaction(" 👍 "), "👍")
        XCTAssertEqual(FeedRules.reaction("abc"), "❤️")
        XCTAssertEqual(FeedRules.reaction("👍=3"), "❤️")
        let top = FeedRules.topReactions(["👍": 1, "❤️": 3, "😂": 0])
        XCTAssertEqual(top, [.init(emoji: "❤️", count: 3), .init(emoji: "👍", count: 1)])
        let switched = FeedRules.switchReaction(top, old: "❤️", new: "👍")
        XCTAssertEqual(Dictionary(uniqueKeysWithValues: switched.map { ($0.emoji, $0.count) }), ["❤️": 2, "👍": 2])
        let withdrawn = FeedRules.switchReaction(switched, old: "👍", new: nil)
        XCTAssertEqual(Dictionary(uniqueKeysWithValues: withdrawn.map { ($0.emoji, $0.count) }), ["❤️": 2, "👍": 1])
        XCTAssertEqual(FeedRules.switchReaction([], old: nil, new: "🔥"), [.init(emoji: "🔥", count: 1)])
        XCTAssertEqual(FeedRules.imageLimit(1), FeedRules.imageBudget)
        XCTAssertEqual(FeedRules.imageLimit(9), FeedRules.imageBudget / 4)
    }

    func testSharedPostsAreLinks() {
        let url = FeedRules.shareUrl(author: anna, id: "post-1")
        XCTAssertEqual(FeedRules.parseShareUrl(url), FeedRef(author: anna, id: "post-1"))
        XCTAssertEqual(FeedRules.parseShareUrl(url + "?x=1"), FeedRef(author: anna, id: "post-1"))
        XCTAssertNil(FeedRules.parseShareUrl("https://meshup.3xd.eu/p/kurz/post-1"))
        XCTAssertNil(FeedRules.parseShareUrl("https://example.org/p/\(anna)/post-1"))
        XCTAssertNil(FeedRules.parseShareUrl(url + "/mehr"))
    }

    // MARK: Umfragen (FeedExtrasTest)

    func testAPollNeedsTwoToSixAnswers() throws {
        let poll = try XCTUnwrap(FeedRules.newPoll([" Ja ", "", "Nein\nvielleicht", String(repeating: "x", count: 200)], days: 3, now: now))
        XCTAssertEqual(poll.options, ["Ja", "Nein vielleicht", String(repeating: "x", count: FeedRules.maxPollOption)])
        XCTAssertEqual(poll.endsAt, now + 3 * day)
        XCTAssertEqual(FeedRules.newPoll(["a", "b"], days: 0, now: now)?.endsAt, 0)
        XCTAssertNil(FeedRules.newPoll(["nur eine", "  "], days: 1, now: now))
        XCTAssertNil(FeedRules.newPoll((0..<7).map { "a\($0)" }, days: 1, now: now))
        XCTAssertNotNil(FeedRules.newPoll((0..<6).map { "a\($0)" }, days: 1, now: now))
        XCTAssertEqual(FeedRules.pollDays, [1, 3, 7, 0])
    }

    func testReceivedPollsAreTakenAsSignedOrNotAtAll() {
        let good = FeedPoll(options: ["Ja", "Nein"], endsAt: now + day)
        XCTAssertEqual(FeedRules.validPoll(good), good)
        XCTAssertNil(FeedRules.validPoll(nil))
        XCTAssertNil(FeedRules.validPoll(FeedPoll(options: ["Ja"])))
        XCTAssertNil(FeedRules.validPoll(FeedPoll(options: (0..<7).map { "a\($0)" })))
        XCTAssertNil(FeedRules.validPoll(FeedPoll(options: ["Ja", " "])))
        XCTAssertNil(FeedRules.validPoll(FeedPoll(options: ["Ja", " Nein"])))
        XCTAssertNil(FeedRules.validPoll(FeedPoll(options: ["Ja", "Nein\nDoch"])))
        XCTAssertNil(FeedRules.validPoll(FeedPoll(options: ["Ja", String(repeating: "x", count: 81)])))
        XCTAssertNil(FeedRules.validPoll(FeedPoll(options: ["Ja", "Nein"], endsAt: -5)))
        XCTAssertEqual(FeedRules.validPoll(FeedPoll(options: ["See", "Berge"], endsAt: 99, closedAt: -4))?.closedAt, 0)
    }

    func testCountingVotes() {
        func one(_ i: Int) -> Int { FeedRules.maskOf([i]) }
        XCTAssertEqual(FeedRules.tally(options: 3, votes: [one(0), one(2), one(0), FeedRules.noVotes, one(5), -3]), [2, 0, 1])
        XCTAssertEqual(FeedRules.tally(options: 2, votes: []), [0, 0])
        XCTAssertEqual(FeedRules.tally(options: 0, votes: [one(0), one(1)]), [])
        XCTAssertEqual(FeedRules.tally(options: 3, votes: [FeedRules.maskOf([0, 1]), FeedRules.maskOf([0, 2])]), [2, 1, 1])
        XCTAssertEqual(FeedRules.share([2, 1, 1], index: 0), 0.5, accuracy: 0.0001)
        XCTAssertEqual(FeedRules.share([0, 0], index: 1), 0)
        XCTAssertEqual(FeedRules.share([1, 1], index: 5), 0)
        XCTAssertEqual(FeedRules.voters([2, 1, 1], voters: 2, multi: true), 2)
        XCTAssertEqual(FeedRules.share([2, 1, 1], index: 0, total: 2), 1)
        XCTAssertEqual(FeedRules.voters([2, 1, 1], voters: 0, multi: false), 4)
        XCTAssertEqual(FeedRules.voters([3, 1], voters: 0, multi: true), 3)
    }

    func testVotesAsMasks() {
        XCTAssertEqual(FeedRules.chosen(FeedRules.maskOf([2, 0, 2])), [0, 2])
        XCTAssertEqual(FeedRules.chosen(FeedRules.noVotes), [])
        XCTAssertEqual(FeedRules.chosen(-1), [])
        XCTAssertEqual(FeedRules.maskOf([-1, 6, 99]), FeedRules.noVotes)
        XCTAssertEqual(FeedRules.toggle(FeedRules.noVotes, index: 1, multi: false), FeedRules.maskOf([1]))
        XCTAssertEqual(FeedRules.toggle(FeedRules.maskOf([1]), index: 2, multi: false), FeedRules.maskOf([2]))
        XCTAssertEqual(FeedRules.toggle(FeedRules.maskOf([1]), index: 1, multi: false), FeedRules.noVotes)
        XCTAssertEqual(FeedRules.toggle(-1, index: 1, multi: false), FeedRules.maskOf([1]))
        XCTAssertEqual(FeedRules.toggle(FeedRules.maskOf([1]), index: 2, multi: true), FeedRules.maskOf([1, 2]))
        XCTAssertEqual(FeedRules.toggle(FeedRules.maskOf([1, 2]), index: 1, multi: true), FeedRules.maskOf([2]))
        XCTAssertEqual(FeedRules.toggle(FeedRules.maskOf([2]), index: 2, multi: true), FeedRules.noVotes)
    }

    func testVotesFromTheNetwork() {
        XCTAssertEqual(FeedRules.voteMask(option: 2, options: [], multi: false, count: 3), FeedRules.maskOf([2]))
        XCTAssertEqual(FeedRules.voteMask(option: FeedRules.noVote, options: [], multi: false, count: 3), FeedRules.noVotes)
        XCTAssertNil(FeedRules.voteMask(option: 3, options: [], multi: false, count: 3))
        XCTAssertNil(FeedRules.voteMask(option: -2, options: [], multi: false, count: 3))
        XCTAssertNil(FeedRules.voteMask(option: 0, options: [], multi: false, count: 0))
        XCTAssertNil(FeedRules.voteMask(option: 0, options: [0, 1], multi: false, count: 3))
        XCTAssertEqual(FeedRules.voteMask(option: 0, options: [0, 1], multi: true, count: 3), FeedRules.maskOf([0, 1]))
        XCTAssertEqual(FeedRules.voteMask(option: 1, options: [], multi: true, count: 3), FeedRules.maskOf([1]))
        XCTAssertEqual(FeedRules.voteMask(option: FeedRules.noVote, options: [], multi: true, count: 3), FeedRules.noVotes)
        XCTAssertNil(FeedRules.voteMask(option: 0, options: [0, 3], multi: true, count: 3))
        XCTAssertNil(FeedRules.voteMask(option: 0, options: [0, 0], multi: true, count: 3))
    }

    func testChangingAndWithdrawingMyVote() {
        func one(_ i: Int) -> Int { FeedRules.maskOf([i]) }
        XCTAssertEqual(FeedRules.switchVote([0, 3], old: FeedRules.noVotes, new: one(0)), [1, 3])
        XCTAssertEqual(FeedRules.switchVote([1, 3], old: one(0), new: one(1)), [0, 4])
        XCTAssertEqual(FeedRules.switchVote([0, 4], old: one(1), new: FeedRules.noVotes), [0, 3])
        XCTAssertEqual(FeedRules.switchVote([0, 0], old: one(0), new: one(1)), [0, 1])
        XCTAssertEqual(FeedRules.switchVote([1, 3], old: one(0), new: FeedRules.maskOf([0, 1])), [1, 4])
        XCTAssertEqual(FeedRules.switchVoters(0, old: FeedRules.noVotes, new: one(0)), 1)
        XCTAssertEqual(FeedRules.switchVoters(1, old: one(0), new: FeedRules.maskOf([0, 1])), 1)
        XCTAssertEqual(FeedRules.switchVoters(1, old: one(0), new: FeedRules.noVotes), 0)
        XCTAssertEqual(FeedRules.switchVoters(0, old: one(0), new: FeedRules.noVotes), 0)
    }

    func testNoVotesAfterTheEnd() {
        let end = now + day
        XCTAssertFalse(FeedRules.pollEnded(endsAt: 0, now: now))
        XCTAssertFalse(FeedRules.pollEnded(endsAt: end, now: now))
        XCTAssertTrue(FeedRules.pollEnded(endsAt: end, now: end))
        XCTAssertTrue(FeedRules.pollEnded(endsAt: end, now: end + 1))
        XCTAssertTrue(FeedRules.acceptVote(options: 3, endsAt: end, now: now))
        XCTAssertTrue(FeedRules.acceptVote(options: 2, endsAt: 0, now: now + 1000 * day))
        XCTAssertFalse(FeedRules.acceptVote(options: 0, endsAt: 0, now: now))
        XCTAssertFalse(FeedRules.acceptVote(options: 3, endsAt: end, now: end))
        XCTAssertFalse(FeedRules.acceptVote(options: 3, endsAt: end, now: end + 5))
        XCTAssertTrue(FeedRules.pollEnded(endsAt: 0, now: now, closedAt: now - 1))
        XCTAssertTrue(FeedRules.pollEnded(endsAt: end, now: now, closedAt: 1))
        XCTAssertFalse(FeedRules.acceptVote(options: 3, endsAt: end, now: now, closedAt: now))
        XCTAssertFalse(FeedRules.acceptVote(options: 3, endsAt: 0, now: now, closedAt: 5))
    }

    func testMultipleChoiceIsSignedAndEndingEarlyIsNot() {
        let author = String(repeating: "a1", count: 32)
        func message(_ poll: FeedPoll) -> Data {
            FeedAuth.message(author: author, id: "p1", sentAt: 5, text: "Wohin?", images: [], file: nil, reply: nil, quote: nil, poll: poll)
        }
        let single = FeedPoll(options: ["See", "Berge"], endsAt: 99)
        var multi = single
        multi.multi = true
        var closed = single
        closed.closedAt = 77
        XCTAssertNotEqual(message(single), message(multi))
        XCTAssertEqual(message(single), message(closed))
    }

    // MARK: Signaturen (FeedAuthTest)

    func testSignaturesBreakOnAnyChange() throws {
        let anna = try KeyPair.fromPrivate(Data(repeating: 0x31, count: 32))
        let ben = try KeyPair.fromPrivate(Data(repeating: 0x32, count: 32))
        let key = anna.publicKey.hex
        func message(text: String? = "Hallo", images: [Data] = [Data([1, 2, 3])], author: String? = nil, reply: FeedRef? = nil) -> Data {
            FeedAuth.message(author: author ?? key, id: "p1", sentAt: 1_800_000_000_000, text: text, images: images, file: nil, reply: reply, quote: nil)
        }
        let auth = try FeedAuth.sign(author: key, message: message(), keys: anna)
        XCTAssertTrue(FeedAuth.verify(author: key, auth: auth, message: message()))
        XCTAssertFalse(FeedAuth.verify(author: key, auth: auth, message: message(text: "Hallo!")))
        XCTAssertFalse(FeedAuth.verify(author: key, auth: auth, message: message(images: [Data([1, 2, 4])])))
        XCTAssertFalse(FeedAuth.verify(author: key, auth: auth, message: message(images: [])))
        XCTAssertFalse(FeedAuth.verify(author: key, auth: auth, message: message(reply: FeedRef(author: key, id: "x"))))
        // Niemand signiert für jemand anderen.
        let forged = FeedSignature(sig: try XEdDSA.sign(privateKey: ben.privateKey, message: message()))
        XCTAssertFalse(FeedAuth.verify(author: key, auth: forged, message: message()))
        XCTAssertFalse(FeedAuth.verify(author: key, auth: FeedSignature(sig: forged.sig, signer: ben.publicKey), message: message()))
        XCTAssertNil(try FeedAuth.sign(author: key, message: message(), keys: ben))
        XCTAssertFalse(FeedAuth.verify(author: key, auth: nil, message: message()))
        XCTAssertFalse(FeedAuth.verify(author: key, auth: FeedSignature(sig: Data(count: 10)), message: message()))
        XCTAssertFalse(FeedAuth.verify(author: "kein-schluessel", auth: auth, message: message()))
        XCTAssertNil(FeedSignature.decode(Data([1, 2, 3])))
    }
}
