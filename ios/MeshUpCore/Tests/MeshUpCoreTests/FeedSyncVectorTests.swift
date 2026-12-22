import Foundation
import XCTest
@testable import MeshUpCore

/// Feed und Community-Einladungen im Abgleich eigener Geräte – Byte für Byte wie die App (IosFeedSyncVectorsTest.kt): genau
/// das schicken Messenger+FeedOwnSync und Messenger+CommunityInviteSync.
final class FeedSyncVectorTests: XCTestCase {
    func testOwnFeedAndInvitePayloadsMatchApp() throws {
        let v = try Repo.json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-feedsync.json")
        let at = v.int("at")
        let bea = v.str("bea"), me = v.str("account"), push = v.str("push"), community = v.str("community")
        XCTAssertEqual(me, try KeyPair.fromPrivate(Data(repeating: 0x11, count: 32)).publicKey.hex)
        func own(_ chat: String?, _ inner: Payload, tag: String? = nil) throws -> Payload {
            .device(.own(OwnPayload(chat: chat, inner: try inner.encode(), tag: tag, push: push)))
        }
        var invite = MessagePayload(id: "inv-1", sentAt: at, text: "Einladung")
        invite.communityInvite = CommunityInvitation(id: "inv-1", communityId: community, announcement: "ann-1", secret: nil, until: at + 1000,
                                                     state: nil, members: 3)
        let expected: [String: Payload] = [
            "own-feed-post": try own(nil, .feed(.post(FeedPost(id: "p-1", sentAt: at, text: "Hallo #mesh"))), tag: FeedRules.envelopeTag("p-1")),
            "own-feed-edit": try own(nil, .feed(.edit(FeedEdit(id: "p-1", text: "Neu", at: at + 1))), tag: "feed:p-1"),
            "own-feed-delete": try own(nil, .feed(.delete(ids: ["p-1"])), tag: "feed:p-1"),
            "own-feed-poll-end": try own(nil, .feed(.pollEnd(id: "p-1", at: at + 2)), tag: "feed:p-1"),
            "own-feed-follow": try own(bea, .feed(.follow(follow: true, at: at))),
            "own-feed-like": try own(bea, .feed(.like(author: bea, id: "p-2", at: at, liked: true, emoji: "🦄"))),
            "own-feed-unlike": try own(bea, .feed(.like(author: bea, id: "p-2", at: at + 1, liked: false, emoji: nil))),
            "own-feed-vote": try own(bea, .feed(.vote(author: bea, id: "p-2", option: 0, at: at, options: [0, 2]))),
            "own-feed-unvote": try own(bea, .feed(.vote(author: bea, id: "p-2", option: FeedRules.noVote, at: at + 1, options: []))),
            "own-feed-muted": try own(bea, .feed(.own(muted: true, seenAt: 0, follower: nil))),
            "own-feed-seen": try own(me, .feed(.own(muted: nil, seenAt: at, follower: nil))),
            "own-feed-follower": try own(bea, .feed(.own(muted: nil, seenAt: 0, follower: false))),
            "own-community-invite": try own(bea, .message(invite)),
            "own-community-invite-answer": try own(community, .community(.inviteAnswer(CommunityInviteAnswer(
                id: "inv-1", communityId: community, answer: CommunityInviteAnswer.revoked, at: at)))),
        ]
        var seen = 0
        for c in v.list("payloads") {
            let name = c.str("name")
            guard let payload = expected[name] else { return XCTFail("unbekannt: \(name)") }
            seen += 1
            XCTAssertEqual(try payload.encode().hex, c.str("hex"), name)
            XCTAssertEqual(try Payload.decode(hex(c.str("hex"))), payload, name)
        }
        XCTAssertEqual(seen, expected.count)
    }
}
