import Foundation
import XCTest
@testable import MeshUpCore

/// Verhalten, das aus der Android-App nachgezogen wurde: Moderatoren in Communitys, Bilder der Verfasser im Feed, Weiterleiten von
/// Live-Standort und Sticker-Paket, Benachrichtigungen zu Bearbeitetem und zu einer abgelehnten Bitte.
final class CoreParityTests: XCTestCase {
    func testModeratorsRemoveOrdinaryMembersFromTheCommunity() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna"), ben = try await SocialPeer.make("Ben")
        let all = [me, anna, ben]
        await SocialPeer.befriend(all)
        let id = try await me.core.createCommunity(name: "Verein", description: "")
        let sport = try await me.core.createCommunityGroup(id, name: "Fußball", members: [anna.key, ben.key])
        try await SocialNet.settle(all)
        let a = try XCTUnwrap(me.core.store.community(id)?.announcement)
        var may = await anna.core.removableCommunityMembers(id)
        XCTAssertEqual(may, [], "gewöhnliches Mitglied")
        may = await me.core.removableCommunityMembers(id)
        XCTAssertEqual(may, [anna.key, ben.key])

        await me.core.setGroupModerator(a, key: anna.key, on: true)
        try await SocialNet.settle(all)
        may = await anna.core.removableCommunityMembers(id)
        XCTAssertEqual(may, [ben.key], "nie der Admin, nie ich")
        var groups = await anna.core.removableCommunityGroups(id, key: ben.key)
        XCTAssertEqual(groups, [], "in der Gruppe ist Anna keine Moderatorin")
        groups = await me.core.removableCommunityGroups(id, key: ben.key)
        XCTAssertEqual(groups, [sport])
        let refused = await anna.core.removeCommunityMember(id, key: me.key, alsoGroups: true, ban: false)
        XCTAssertFalse(refused)
        let removed = await anna.core.removeCommunityMember(id, key: ben.key, alsoGroups: true, ban: false)
        XCTAssertTrue(removed)
        try await SocialNet.settle(all)
        XCTAssertFalse(me.core.store.groupMembers(a).contains { $0.key == ben.key })
        XCTAssertTrue(me.core.store.groupMembers(sport).contains { $0.key == ben.key })
    }

    func testAuthorPictureTravelsWithTheFeed() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna"), ben = try await SocialPeer.make("Ben")
        await SocialPeer.befriend([me, anna])
        await SocialPeer.befriend([me, ben])
        _ = me.core.store.setAvatar(anna.key, try FetchVectorTests.jpeg(width: 512, height: 512))
        let post = try await me.core.postToFeed(text: "Beitrag")
        await anna.core.follow(me.key)
        await ben.core.follow(me.key)
        try await SocialNet.settle([me, anna, ben])
        try await anna.core.postToFeed(text: "Schön!", reply: FeedRef(author: me.key, id: post))
        try await SocialNet.settle([me, anna, ben])
        let person = await ben.core.feedPerson(anna.key)
        let avatar = try XCTUnwrap(person?.avatar, "Ben kennt Anna nicht")
        XCTAssertLessThanOrEqual(avatar.count, FeedRules.maxAuthorAvatar)
    }

    func testLiveLocationIsForwardedAsAPlace() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna")
        await SocialPeer.befriend([me, anna])
        let live = try await me.core.sendLocation(lat: 52.5, lon: 13.4, accuracy: 12, to: anna.key, liveForMs: 3_600_000)
        let m = try XCTUnwrap(me.core.store.message(live, chat: anna.key))
        XCTAssertEqual(m.media?.location?.isLive, true)
        let forwarded = try await me.core.forwardMedia(m, to: anna.key)
        let id = try XCTUnwrap(forwarded)
        let l = try XCTUnwrap(me.core.store.message(id, chat: anna.key)?.media?.location)
        XCTAssertFalse(l.isLive)
        XCTAssertEqual(l.lat, 52.5)
    }

    func testEditedMessageRefreshesItsNotification() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna")
        await SocialPeer.befriend([me, anna])
        let id = try await anna.core.sendText("Um 8", to: me.key)
        try await SocialNet.settle([me, anna])
        let shown = [ShownNotification(kind: .message(chat: anna.key, id: id))]
        let key = NotificationFacts.key(chat: anna.key, id: id)
        var facts = await me.core.notificationFacts(for: shown)
        XCTAssertNil(facts.messages[key]?.update(shown: "Um 8"))
        try await anna.core.edit(id, in: me.key, text: "Um 9")
        try await SocialNet.settle([me, anna])
        facts = await me.core.notificationFacts(for: shown)
        XCTAssertEqual(facts.messages[key]?.update(shown: "Um 8"), "Um 9")
        XCTAssertNil(facts.messages[key]?.update(shown: "Um 9"))
        // In Gruppen bleibt der Name vorn, wo er schon steht.
        let m = NotificationFacts.Message(edited: "neu", author: "Anna")
        XCTAssertEqual(m.update(shown: "Anna: alt"), "Anna: neu")
        XCTAssertEqual(m.update(shown: "alt"), "neu")
        XCTAssertNil(m.update(shown: "Anna: neu"))
    }

    func testDeclinedRequestIsToldQuietly() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna")
        await SocialPeer.befriend([me, anna])
        let log = EventLog(), events = me.core.events
        let listener = Task { for await e in events { await log.add(e) } }
        defer { listener.cancel() }
        let id = try await me.core.requestLiveLocation(in: anna.key)
        try await SocialNet.settle([me, anna])
        await anna.core.declineLocationRequest(id, in: me.key)
        try await SocialNet.settle([me, anna])
        try await eventually("Hinweis", timeout: 3) {
            await log.events.contains { if case .incoming(let chat, let e, _, _) = $0 { return LocationDeclinedNotice(chat: chat, eventId: e)?.requestId == id } else { return false } }
        }
        let kind = ShownNotification(identifier: "", userInfo: LocationDeclinedNotice(chat: anna.key, requestId: id).userInfo).kind
        XCTAssertEqual(kind, .locationDeclined(chat: anna.key))
        var facts = await me.core.notificationFacts(for: [ShownNotification(kind: kind)])
        XCTAssertEqual(NotificationRules.action(ShownNotification(kind: kind), facts: facts, prefs: NotificationPrefs()), .keep)
        facts.openChat = anna.key
        XCTAssertEqual(NotificationRules.action(ShownNotification(kind: kind), facts: facts, prefs: NotificationPrefs()), .remove)
    }
}
