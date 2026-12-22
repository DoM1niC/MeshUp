import Foundation
import XCTest
@testable import MeshUpCore

/// Feed und Community-Einladungen auf allen eigenen Geräten (wie OwnSyncMessengerTests: dieses iPhone als Hauptgerät, das
/// Tablet nur als zweiter Schlüssel in der Liste) – dazu die Sammel-Ablage beim Verteilen eines Beitrags an mehrere Follower.
final class FeedOwnSyncTests: XCTestCase {
    private var main: SocialPeer!
    private var anna: SocialPeer!
    private var tablet: KeyPair!
    private var tabletKey: String { tablet.publicKey.hex }

    override func setUp() async throws {
        main = try await SocialPeer.make("Ich")
        anna = try await SocialPeer.make("Anna")
        await SocialPeer.befriend([main, anna])
        await main.core.ensureOwnList()
        tablet = KeyPair.generate()
        let proof = try DeviceListBody.proof(deviceKeys: tablet, account: main.keys.publicKey)
        let added = await main.core.addOwnDevice(key: tablet.publicKey, kind: DeviceListBody.tablet, proof: proof)
        XCTAssertNotNil(added)
        _ = try toTablet()
    }

    // ---------------------------------------------------------------- Hilfen

    private func arrival() -> EnvelopeArrival {
        EnvelopeArrival(envelopeId: Crypto.randomBytes(16).hex, via: .relay, fromSender: true, hops: 1, expiresAt: Store.now() + Envelope.ttlMs,
                        mailbox: false, ack: nil)
    }

    /// Vom Tablet: Own in seiner Absender-Hülle.
    private func fromTablet(_ chat: String?, _ inner: Payload, tag: String? = nil) async throws {
        let own = Payload.device(.own(OwnPayload(chat: chat, inner: try inner.encode(), tag: tag)))
        let version = await main.core.ownListVersion
        let hull = Payload.device(.fromDevice(listVersion: version, inner: try own.encode(), senderVersion: version))
        try await main.core.envelopeOpened(sender: tabletKey, payload: try hull.encode(), arrival: arrival())
    }

    /// Was beim Tablet ankäme (ausgepackt); danach ist der Briefkasten leer.
    private func toTablet() throws -> [Payload] {
        var out = [Payload]()
        for e in main.core.store.mailboxCandidates(recipient: tabletKey, now: Store.now()) {
            let opened = try EnvelopeCrypto.open(tablet, try Envelope.decode(e.data))
            var p = try Payload.decode(opened.payload)
            if case .multiDevice(_, let inner, _) = p { p = try Payload.decode(inner) }
            out.append(p)
            main.core.store.deleteEnvelope(e.id)
        }
        return out
    }

    /// Nur die Abgleich-Inhalte („own“) samt Chat und Tag.
    private func ownToTablet() throws -> [(chat: String?, tag: String?, inner: Payload)] {
        try toTablet().compactMap { p in
            guard case .device(.own(let o)) = p else { return nil }
            return (o.chat, o.tag, try Payload.decode(o.inner))
        }
    }

    private func feedOwn() throws -> [(chat: String?, tag: String?, feed: FeedPayload)] {
        try ownToTablet().compactMap { o in
            guard case .feed(let f) = o.inner else { return nil }
            return (o.chat, o.tag, f)
        }
    }

    /// Anna postet (mit Umfrage), ich folge ihr: ihr Beitrag liegt hier.
    private func annasPoll() async throws -> String {
        await main.core.follow(anna.key)
        try await SocialNet.settle([main, anna])
        let id = try await anna.core.postToFeed(text: "Pizza oder Pasta?", poll: FeedPoll(options: ["Pizza", "Pasta"]))
        try await SocialNet.settle([main, anna])
        XCTAssertNotNil(main.core.store.feedRow(anna.key, id))
        _ = try toTablet()
        return id
    }

    // ---------------------------------------------------------------- Eingang vom Tablet

    func testPostEditAndDeleteFromTabletAreOwn() async throws {
        let id = "tab-post-1"
        var post = FeedPost(id: id, sentAt: Store.now() - 1000, text: "Vom Tablet")
        try await fromTablet(nil, .feed(.post(post)), tag: FeedRules.envelopeTag(id))
        let row = try XCTUnwrap(main.core.store.feedRow(main.key, id))
        XCTAssertEqual(row.text, "Vom Tablet")
        XCTAssertTrue(row.signed)
        // Doppelt zugestellt: bleibt einer. Mit Verfasser (fremd weitergereicht) zählt es nicht als eigener.
        try await fromTablet(nil, .feed(.post(post)), tag: FeedRules.envelopeTag(id))
        XCTAssertEqual(main.core.store.feedRow(main.key, id)?.text, "Vom Tablet")
        post.id = "tab-post-2"
        post.author = FeedAuthor(key: anna.key, name: "Anna")
        try await fromTablet(nil, .feed(.post(post)))
        XCTAssertNil(main.core.store.feedRow(main.key, "tab-post-2"))

        // Bearbeitet: neuerer Stand gilt, älterer nicht.
        let now = Store.now()
        try await fromTablet(nil, .feed(.edit(FeedEdit(id: id, text: "Korrigiert", at: now))))
        XCTAssertEqual(main.core.store.feedRow(main.key, id)?.text, "Korrigiert")
        try await fromTablet(nil, .feed(.edit(FeedEdit(id: id, text: "Alt", at: now - 10))))
        XCTAssertEqual(main.core.store.feedRow(main.key, id)?.text, "Korrigiert")

        try await fromTablet(nil, .feed(.delete(ids: [id])))
        XCTAssertNil(main.core.store.feedRow(main.key, id))
        // Nichts davon geht zurück ans Tablet oder an andere.
        XCTAssertTrue(try feedOwn().isEmpty)
    }

    func testFollowStateLikeAndVoteFromTablet() async throws {
        let now = Store.now()
        let ben = try await SocialPeer.make("Ben")
        try await fromTablet(ben.key, .feed(.follow(follow: true, at: now)))
        var person = await main.core.feedPerson(ben.key)
        XCTAssertEqual(person?.following, .following)
        // Älter: bleibt; neuer: entfolgt.
        try await fromTablet(ben.key, .feed(.follow(follow: false, at: now - 10)))
        person = await main.core.feedPerson(ben.key)
        XCTAssertEqual(person?.following, .following)
        try await fromTablet(ben.key, .feed(.follow(follow: false, at: now + 10)))
        person = await main.core.feedPerson(ben.key)
        XCTAssertEqual(person?.following, FeedPerson.Following.none)

        // Ausgeblendet, Follower angenommen, Feed angesehen.
        try await fromTablet(ben.key, .feed(.own(muted: true, seenAt: 0, follower: true)))
        person = await main.core.feedPerson(ben.key)
        XCTAssertEqual(person?.muted, true)
        XCTAssertEqual(person?.follower, true)
        try await fromTablet(main.key, .feed(.own(muted: nil, seenAt: now, follower: nil)))
        XCTAssertEqual(main.core.store.setting("feed.seenAt"), String(now))
        // Aus der Zukunft: nicht übernommen.
        try await fromTablet(main.key, .feed(.own(muted: nil, seenAt: now + 3_600_000, follower: nil)))
        XCTAssertEqual(main.core.store.setting("feed.seenAt"), String(now))

        // Reaktion (beliebiges Emoji) und Stimme an Annas Beitrag – nur die eigene, die Zahlen kommen von Anna.
        let id = try await annasPoll()
        let at = Store.now()
        try await fromTablet(anna.key, .feed(.like(author: anna.key, id: id, at: at, liked: true, emoji: "🦄")))
        var row = try XCTUnwrap(main.core.store.feedRow(anna.key, id))
        XCTAssertEqual(row.myReaction, "🦄")
        XCTAssertEqual(row.likes, 0)
        try await fromTablet(anna.key, .feed(.like(author: anna.key, id: id, at: at - 5, liked: false, emoji: nil)))
        XCTAssertEqual(main.core.store.feedRow(anna.key, id)?.myReaction, "🦄")
        try await fromTablet(anna.key, .feed(.vote(author: anna.key, id: id, option: 1, at: at, options: [])))
        row = try XCTUnwrap(main.core.store.feedRow(anna.key, id))
        XCTAssertEqual(row.myVote, 1 << 1)
        // Unsinnige Stimme: verworfen.
        try await fromTablet(anna.key, .feed(.vote(author: anna.key, id: id, option: 7, at: at + 5, options: [])))
        XCTAssertEqual(main.core.store.feedRow(anna.key, id)?.myVote, 1 << 1)
        XCTAssertTrue(try feedOwn().isEmpty)
    }

    func testLikeOnOwnPostFromTabletCounts() async throws {
        let id = try await main.core.postToFeed(text: "Mein Beitrag")
        _ = try toTablet()
        try await fromTablet(main.key, .feed(.like(author: main.key, id: id, at: Store.now(), liked: true, emoji: "🎉")))
        let row = try XCTUnwrap(main.core.store.feedRow(main.key, id))
        XCTAssertEqual(row.myReaction, "🎉")
        XCTAssertEqual(row.likes, 1)
        XCTAssertEqual(main.core.store.feedLike(id, main.key)?.emoji, "🎉")
    }

    // ---------------------------------------------------------------- Ausgang ans Tablet

    func testOwnFeedChangesGoToTablet() async throws {
        let pollId = try await annasPoll()
        let id = try await main.core.postToFeed(text: "Vom iPhone")
        var out = try feedOwn()
        XCTAssertEqual(out.count, 1)
        XCTAssertNil(out.first?.chat)
        XCTAssertEqual(out.first?.tag, FeedRules.envelopeTag(id))
        guard case .post(let p) = out.first?.feed else { return XCTFail("Beitrag erwartet") }
        XCTAssertEqual(p.id, id)
        XCTAssertEqual(p.text, "Vom iPhone")

        _ = await main.core.editFeedPost(id, text: "Vom iPhone, korrigiert")
        await main.core.reactInFeed(FeedRef(author: anna.key, id: pollId), emoji: "🦄")
        await main.core.voteInFeed(FeedRef(author: anna.key, id: pollId), mask: 1)
        await main.core.setFeedMuted(anna.key, true)
        await main.core.deleteFeedPost(id)
        out = try feedOwn()
        XCTAssertEqual(out.count, 5)
        guard case .edit(let e) = out[0].feed else { return XCTFail("Bearbeiten erwartet") }
        XCTAssertEqual(e.text, "Vom iPhone, korrigiert")
        XCTAssertNil(out[0].chat)
        guard case .like(let author, let likeId, _, let liked, let emoji) = out[1].feed else { return XCTFail("Reaktion erwartet") }
        XCTAssertEqual(out[1].chat, anna.key)
        XCTAssertEqual([author, likeId], [anna.key, pollId])
        XCTAssertTrue(liked)
        XCTAssertEqual(emoji, "🦄")
        guard case .vote(_, _, let option, _, let options) = out[2].feed else { return XCTFail("Stimme erwartet") }
        XCTAssertEqual(option, 0)
        XCTAssertEqual(options, [])
        guard case .own(let muted, _, let follower) = out[3].feed else { return XCTFail("feed-own erwartet") }
        XCTAssertEqual(out[3].chat, anna.key)
        XCTAssertEqual(muted, true)
        XCTAssertNil(follower)
        guard case .delete(let ids) = out[4].feed else { return XCTFail("Löschen erwartet") }
        XCTAssertEqual(ids, [id])

        // Entfolgen: an das Tablet mit Anna als Chat.
        await main.core.unfollow(anna.key)
        out = try feedOwn()
        guard case .follow(let follow, _) = out.last?.feed else { return XCTFail("Folgen erwartet") }
        XCTAssertFalse(follow)
        XCTAssertEqual(out.last?.chat, anna.key)
    }

    // ---------------------------------------------------------------- Community-Einladungen

    func testCommunityInviteGoesToTabletWithoutSecretAndAnswersSync() async throws {
        let community = try await main.core.createCommunity(name: "Nachbarn")
        _ = try toTablet()
        let sent = await main.core.inviteToCommunity(community, keys: [anna.key])
        XCTAssertEqual(sent, 1)
        var own = try ownToTablet()
        let invites = own.compactMap { o -> (String?, CommunityInvitation)? in
            guard case .message(let m) = o.inner, let inv = m.communityInvite else { return nil }
            return (o.chat, inv)
        }
        XCTAssertEqual(invites.count, 1)
        XCTAssertEqual(invites.first?.0, anna.key)
        XCTAssertNil(invites.first?.1.secret)
        XCTAssertNil(invites.first?.1.state)
        XCTAssertEqual(invites.first?.1.communityId, community)
        // Nicht noch einmal als gewöhnliche Chat-Nachricht samt Geheimnis.
        XCTAssertFalse(try toTablet().contains { if case .multiDevice = $0 { return true }; return false })

        // Zurückziehen: als Antwort mit der Community als Chat.
        await main.core.revokeCommunityInvite(community, key: anna.key)
        own = try ownToTablet()
        let answers = own.compactMap { o -> (String?, CommunityInviteAnswer)? in
            guard case .community(.inviteAnswer(let a)) = o.inner else { return nil }
            return (o.chat, a)
        }
        XCTAssertEqual(answers.count, 1)
        XCTAssertEqual(answers.first?.0, community)
        XCTAssertEqual(answers.first?.1.answer, CommunityInviteAnswer.revoked)
        XCTAssertEqual(answers.first?.1.id, invites.first?.1.id)
    }

    func testCommunityInviteFromTabletShowsHereAndRevokeRemovesIt() async throws {
        let community = try await main.core.createCommunity(name: "Nachbarn")
        let info = try XCTUnwrap(main.core.store.community(community))
        let inviteId = UUID().uuidString.lowercased()
        let now = Store.now()
        var m = MessagePayload(id: inviteId, sentAt: now, text: "Einladung")
        m.communityInvite = CommunityInvitation(id: inviteId, communityId: community, announcement: info.announcement ?? "", secret: nil,
                                                until: now + CommunityInviteRules.ttlMs, state: nil, members: 1)
        try await fromTablet(anna.key, .message(m))
        let row = try XCTUnwrap(main.core.store.communityInvite(inviteId))
        XCTAssertTrue(row.outgoing)
        XCTAssertEqual(row.peerKey, anna.key)
        XCTAssertEqual(row.name, "Nachbarn")
        // Keine Chat-Nachricht an Anna hier.
        XCTAssertNil(main.core.store.message(inviteId, chat: anna.key))

        // Anderswo abgelehnt gesehen → hier „abgelehnt“; dann ausgeblendet (zurückgezogen) → weg.
        try await fromTablet(community, .community(.inviteAnswer(CommunityInviteAnswer(id: inviteId, communityId: community,
                                                                                         answer: CommunityInviteAnswer.declined, at: now))))
        XCTAssertEqual(main.core.store.communityInvite(inviteId)?.state, .declined)
        try await fromTablet(community, .community(.inviteAnswer(CommunityInviteAnswer(id: inviteId, communityId: community,
                                                                                         answer: CommunityInviteAnswer.revoked, at: now))))
        XCTAssertNil(main.core.store.communityInvite(inviteId))
    }

    // ---------------------------------------------------------------- Sammel-Ablage

    func testFeedPostToSeveralFollowersUsesSharedBlob() async throws {
        let ben = try await SocialPeer.make("Ben")
        await SocialPeer.befriend([main, anna, ben])
        await anna.core.follow(main.key)
        await ben.core.follow(main.key)
        try await SocialNet.settle([main, anna, ben])
        let followers = await main.core.feedFollowers()
        XCTAssertEqual(Set(followers), [anna.key, ben.key])

        let id = try await main.core.postToFeed(text: "An alle")
        let fans = await main.core.mailbox.fans
        let envelopes = try [anna, ben].map { p in
            try XCTUnwrap(main.core.store.mailboxCandidates(recipient: p.key, now: Store.now()).first { $0.messageId == FeedRules.envelopeTag(id) })
        }
        let refs = try envelopes.map { try XCTUnwrap(fans.ref($0.id)) }
        XCTAssertEqual(Set(refs.map(\.content)).count, 1)
        XCTAssertNotNil(fans.content(refs[0].content))
        // Zugestellt kommt der Beitrag an wie bisher.
        try await SocialNet.settle([main, anna, ben])
        XCTAssertNotNil(ben.core.store.feedRow(main.key, id))

        // Ein einzelner Follower: wie bisher ohne Sammel-Ablage.
        await ben.core.unfollow(main.key)
        try await SocialNet.settle([main, anna, ben])
        let single = try await main.core.postToFeed(text: "Nur Anna")
        let e = try XCTUnwrap(main.core.store.mailboxCandidates(recipient: anna.key, now: Store.now()).first { $0.messageId == FeedRules.envelopeTag(single) })
        XCTAssertNil(fans.ref(e.id))
    }
}
