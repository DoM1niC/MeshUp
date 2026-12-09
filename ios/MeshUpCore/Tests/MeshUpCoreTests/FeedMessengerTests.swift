import Foundation
import XCTest
@testable import MeshUpCore

/// Feed über mehrere Kerne ohne Netz: Folgen samt Nachliefern, Kommentare (weitergereicht), Reaktionen und gebündelter
/// Stand, Umfragen, Bearbeiten, Löschen, Folgen nur nach Bestätigung und Teilen – durch den echten Code.
final class FeedMessengerTests: XCTestCase {
    /// Fällige Stände sofort verteilen (statt nach der Bündelpause).
    private func flushStats(_ p: SocialPeer) async {
        try? p.core.store.db.execute("UPDATE fd_stats_due SET due_at = 0")
        await p.core.flushDueFeedStats()
    }

    func testFollowCatchUpCommentRelayAndStats() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna"), ben = try await SocialPeer.make("Ben")
        await SocialPeer.befriend([me, anna, ben])
        let first = try await me.core.postToFeed(text: "Erster Beitrag #mesh")
        try await me.core.postToFeed(text: "Zweiter", images: [(Data([0xFF, 0xD8, 1, 0xFF, 0xD9]), 4, 3)])

        // Anna und Ben folgen mir (automatisch, wie gespeicherte Kontakte): Bestätigung und die Beiträge kommen nach.
        await anna.core.autoFollowContacts()
        await ben.core.follow(me.key)
        try await SocialNet.settle([me, anna, ben])
        let annaFollows = await anna.core.feedPerson(me.key)
        XCTAssertEqual(annaFollows?.following, .following)
        let followers = await me.core.feedFollowers()
        XCTAssertEqual(Set(followers), [anna.key, ben.key])
        var timeline = await anna.core.feedTimeline()
        XCTAssertEqual(timeline.filter { $0.author == me.key }.compactMap(\.text), ["Zweiter", "Erster Beitrag #mesh"])
        XCTAssertTrue(timeline.allSatisfy(\.signed))
        let images = await anna.core.feedImages(FeedRef(author: me.key, id: timeline[0].postId))
        XCTAssertEqual(images.count, 1)
        let tags = await anna.core.feedTopTags()
        XCTAssertEqual(tags, ["mesh"])

        // Anna kommentiert – ich reiche es (signiert) an Ben weiter; Ben sieht es mit Anna als Verfasserin.
        let comment = try await anna.core.postToFeed(text: "Schön!", reply: FeedRef(author: me.key, id: first))
        try await SocialNet.settle([me, anna, ben])
        let atBen = await ben.core.feedComments(FeedRef(author: me.key, id: first))
        XCTAssertEqual(atBen.map(\.text), ["Schön!"])
        XCTAssertEqual(atBen.first?.author, anna.key)
        XCTAssertEqual(atBen.first?.via, me.key)

        // Reaktionen: Anna 👍 an mich, ich zähle und verteile den Stand gebündelt.
        await anna.core.reactInFeed(FeedRef(author: me.key, id: first), emoji: "👍")
        try await SocialNet.settle([me, anna, ben])
        let likers = await me.core.feedLikers(first)
        XCTAssertEqual(likers.map(\.emoji), ["👍"])
        await flushStats(me)
        try await SocialNet.settle([me, anna, ben])
        let post = await ben.core.feedItem(FeedRef(author: me.key, id: first))
        XCTAssertEqual(post?.likes, 1)
        XCTAssertEqual(post?.replies, 1)
        XCTAssertEqual(post?.reactions.first?.emoji, "👍")

        // Anna ändert ihren Kommentar: bei mir und – weitergereicht – bei Ben.
        let edited = await anna.core.editFeedPost(comment, text: "Sehr schön!")
        XCTAssertTrue(edited)
        try await SocialNet.settle([me, anna, ben])
        let editedAtBen = await ben.core.feedComments(FeedRef(author: me.key, id: first))
        XCTAssertEqual(editedAtBen.first?.text, "Sehr schön!")
        XCTAssertEqual(editedAtBen.first?.edited, true)

        // Ich entferne den Kommentar unter meinem Beitrag – auch bei Ben; dann lösche ich den Beitrag.
        await me.core.removeFeedComment(FeedRef(author: anna.key, id: comment))
        try await SocialNet.settle([me, anna, ben])
        let gone = await ben.core.feedComments(FeedRef(author: me.key, id: first))
        XCTAssertTrue(gone.isEmpty)
        await me.core.deleteFeedPost(first)
        try await SocialNet.settle([me, anna, ben])
        timeline = await ben.core.feedTimeline()
        XCTAssertEqual(timeline.compactMap(\.text), ["Zweiter"])

        // Entfolgen: Annas Zeitleiste vergisst meine Beiträge, ich habe einen Follower weniger.
        await anna.core.unfollow(me.key)
        try await SocialNet.settle([me, anna, ben])
        let annaTimeline = await anna.core.feedTimeline()
        XCTAssertTrue(annaTimeline.isEmpty)
        let left = await me.core.feedFollowers()
        XCTAssertEqual(left, [ben.key])
    }

    func testPollsApprovalAndBoost() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna"), ben = try await SocialPeer.make("Ben")
        await SocialPeer.befriend([me, anna, ben])
        // Folgen nur nach Bestätigung: Annas Anfrage wartet, bis ich annehme.
        await me.core.setFeedFollowPolicy(.approve)
        await anna.core.follow(me.key)
        try await SocialNet.settle([me, anna])
        var request = await me.core.feedPerson(anna.key)
        XCTAssertGreaterThan(request?.requestAt ?? 0, 0)
        XCTAssertEqual(request?.follower, false)
        await me.core.answerFollowRequest(anna.key, accept: true)
        try await SocialNet.settle([me, anna])
        request = await me.core.feedPerson(anna.key)
        XCTAssertEqual(request?.follower, true)
        let annaState = await anna.core.feedPerson(me.key)
        XCTAssertEqual(annaState?.following, .following)

        // Umfrage mit Mehrfachauswahl: Anna stimmt ab, ich zähle; nach dem Ende zählt nichts mehr.
        let poll = try XCTUnwrap(FeedRules.newPoll(["Sa", "So", "Mo"], days: 1, now: Store.now(), multi: true))
        let id = try await me.core.postToFeed(text: "Wann grillen?", poll: poll)
        try await SocialNet.settle([me, anna])
        await anna.core.voteInFeed(FeedRef(author: me.key, id: id), mask: FeedRules.maskOf([0, 2]))
        try await SocialNet.settle([me, anna])
        var mine = await me.core.feedItem(FeedRef(author: me.key, id: id))
        XCTAssertEqual(mine?.pollCounts, [1, 0, 1])
        XCTAssertEqual(mine?.pollVoters, 1)
        await me.core.endFeedPoll(id)
        await flushStats(me)
        try await SocialNet.settle([me, anna])
        let atAnna = await anna.core.feedItem(FeedRef(author: me.key, id: id))
        XCTAssertEqual(atAnna?.pollEnded, true)
        XCTAssertEqual(atAnna?.pollCounts, [1, 0, 1])
        XCTAssertEqual(atAnna?.myVote, FeedRules.maskOf([0, 2]))
        await anna.core.voteInFeed(FeedRef(author: me.key, id: id), mask: FeedRules.maskOf([1]))
        try await SocialNet.settle([me, anna])
        mine = await me.core.feedItem(FeedRef(author: me.key, id: id))
        XCTAssertEqual(mine?.pollCounts, [1, 0, 1], "nach dem Ende keine Stimmen mehr")

        // Ben folgt Anna; Anna teilt meinen Beitrag – Ben bekommt das Abbild mit meiner Signatur.
        await ben.core.follow(anna.key)
        try await SocialNet.settle([anna, ben])
        let boosted = await anna.core.boostInFeed(FeedRef(author: me.key, id: id), comment: "Kommt alle!")
        XCTAssertNotNil(boosted)
        try await SocialNet.settle([me, anna, ben])
        let atBen = await ben.core.feedTimeline()
        let boost = try XCTUnwrap(atBen.first)
        XCTAssertEqual(boost.author, anna.key)
        XCTAssertEqual(boost.boost?.author, me.key)
        XCTAssertEqual(boost.text, "Wann grillen?")
        XCTAssertEqual(boost.comment, "Kommt alle!")
        XCTAssertEqual(boost.target, FeedRef(author: me.key, id: id))
        // Eigene Beiträge teilt man nicht; Kommentare auch nicht.
        let own = await me.core.boostInFeed(FeedRef(author: me.key, id: id))
        XCTAssertNil(own)
    }

    func testForgedBoostsAndRelaysAreDropped() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna")
        await SocialPeer.befriend([me, anna])
        await me.core.follow(anna.key)
        try await SocialNet.settle([me, anna])
        // Anna „teilt“ einen Beitrag in meinem Namen ohne gültige Signatur: verworfen.
        var fake = FeedBoost(author: String(repeating: "c", count: 64), name: "Carl", id: "x1", sentAt: Store.now() - 1000)
        fake.text = "Gefälscht"
        fake.auth = FeedSignature(sig: Data(count: 64))
        var outer = FeedPost(id: "b1", sentAt: Store.now())
        outer.boost = fake
        let arrival = EnvelopeArrival(envelopeId: "e1", via: .relay, fromSender: true, hops: 1, expiresAt: Store.now() + 1000, mailbox: false, ack: nil)
        try await me.core.onFeedPayload(anna.key, .post(outer), arrival: arrival)
        let timeline = await me.core.feedTimeline()
        XCTAssertTrue(timeline.isEmpty)
        // Unsigniert direkt vom Verfasser gilt, lässt sich aber nicht teilen.
        try await me.core.onFeedPayload(anna.key, .post(FeedPost(id: "p1", sentAt: Store.now(), text: "Ohne Signatur")), arrival: arrival)
        let direct = await me.core.feedTimeline()
        XCTAssertEqual(direct.map(\.text), ["Ohne Signatur"])
        XCTAssertEqual(direct.first?.signed, false)
        XCTAssertEqual(direct.first?.canBoost, false)
    }
}
