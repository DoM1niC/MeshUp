import Foundation
import XCTest
@testable import MeshUpCore

/// Benachrichtigungen zu Feed und Community-Einladungen (Notifier.notifyFeed / notifyCommunityInvite der App): welche Hinweise
/// über mehrere Kerne entstehen, mit welchen Texten, Ausgeblendete und abgeschaltete Arten ohne Hinweis, und die Knöpfe
/// „Gefällt mir“/„Antworten“ – durch den echten Code.
final class SocialNoticeTests: XCTestCase {
    /// Gesammelte Hinweise eines Kerns (aus MessengerEvent.incoming).
    actor Notices {
        struct Entry: Sendable {
            var notice: SocialNotice
            var title: String
            var body: String
        }

        private(set) var entries: [Entry] = []
        func add(_ e: Entry) { entries.append(e) }
        func clear() { entries = [] }
    }

    private func watch(_ p: SocialPeer) -> Notices {
        let log = Notices()
        Task {
            for await event in p.core.events {
                if case .incoming(let chat, let messageId, let sender, let preview) = event, let n = SocialNotice(messageId: messageId) {
                    XCTAssertEqual(chat, n.chat)
                    await log.add(.init(notice: n, title: sender, body: preview))
                }
            }
        }
        return log
    }

    /// Wartet kurz, bis die Ereignisse angekommen sind, und liefert sie (danach leer).
    private func take(_ log: Notices, count: Int) async throws -> [Notices.Entry] {
        for _ in 0..<50 {
            if await log.entries.count >= count { break }
            try await Task.sleep(nanoseconds: 20_000_000)
        }
        try await Task.sleep(nanoseconds: 50_000_000)
        let out = await log.entries
        await log.clear()
        return out
    }

    func testNoticeCodingAndRules() {
        let key = String(repeating: "ab", count: 32)
        let comment = SocialNotice(kind: .comment, actor: key, postAuthor: key, postId: "p-1", itemId: "c-1")
        XCTAssertEqual(SocialNotice(messageId: comment.messageId), comment)
        XCTAssertEqual(comment.notificationId, "feed:1:p-1")
        XCTAssertTrue(comment.answerable)
        XCTAssertEqual(comment.category, SocialNotice.feedCategory)
        XCTAssertEqual(comment.chat, Messenger.feedEventChat)
        let follow = SocialNotice(kind: .follow, actor: key)
        XCTAssertEqual(SocialNotice(messageId: follow.messageId), follow)
        XCTAssertEqual(follow.notificationId, "feed:0:" + key)
        XCTAssertNil(follow.category)
        let reaction = SocialNotice(kind: .reaction, actor: key, postAuthor: key, postId: "p-1")
        XCTAssertFalse(reaction.answerable, "Reaktionen ohne Knöpfe")
        let invite = SocialNotice(kind: .invite, actor: key, inviteId: "inv-1")
        XCTAssertEqual(SocialNotice(messageId: invite.messageId), invite)
        XCTAssertEqual(invite.notificationId, "invite:inv-1")
        XCTAssertEqual(invite.category, SocialNotice.inviteCategory)
        XCTAssertEqual(invite.chat, Messenger.communityEventChat)
        // Gewöhnliche Nachrichten und Status-Erwähnungen sind keine Hinweise.
        XCTAssertNil(SocialNotice(messageId: "3f2a-uuid"))
        XCTAssertNil(SocialNotice(messageId: "story:abc"))
        XCTAssertNil(SocialNotice(messageId: "social:99:\(key)::::"))

        var prefs = FeedNotifySettings()
        XCTAssertTrue(SocialNotice.Kind.allCases.allSatisfy(prefs.wants))
        prefs.followers = false
        prefs.comments = false
        XCTAssertFalse(prefs.wants(.follow))
        XCTAssertFalse(prefs.wants(.request))
        XCTAssertFalse(prefs.wants(.accepted))
        XCTAssertFalse(prefs.wants(.comment))
        XCTAssertFalse(prefs.wants(.answer))
        XCTAssertTrue(prefs.wants(.reaction))
        XCTAssertTrue(prefs.wants(.mention))
    }

    func testFeedNotices() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna")
        let carl = try await SocialPeer.make("Carl"), dora = try await SocialPeer.make("Dora")
        await SocialPeer.befriend([me, anna])
        let all = [me, anna, carl, dora]
        let mine = watch(me), annas = watch(anna), doras = watch(dora)

        // Anna (Kontakt) folgt von selbst – keine Neuigkeit; Carl (fremd) folgt – „Carl folgt dir jetzt“.
        await anna.core.autoFollowContacts()
        await carl.core.follow(me.key)
        try await SocialNet.settle(all)
        var got = try await take(mine, count: 1)
        XCTAssertEqual(got.map(\.notice.kind), [.follow])
        XCTAssertEqual(got.first?.notice.actor, carl.key)
        // Fremde ohne bekannten Namen heißen wie im Feed (Anfang des Schlüssels).
        let carlName = await me.core.feedName(carl.key)
        XCTAssertEqual(got.first?.title, "\(carlName) folgt dir jetzt")

        // Beitrag mit Erwähnung: Anna bekommt „… hat dich in einem Beitrag erwähnt“ mit dem Text.
        let post = try await me.core.postToFeed(text: "Hallo @Anna", mentions: [Mention(id: anna.key, start: 6, length: 5)])
        try await SocialNet.settle(all)
        got = try await take(annas, count: 1)
        XCTAssertEqual(got.map(\.notice.kind), [.mention])
        XCTAssertEqual(got.first?.title, "Ich hat dich in einem Beitrag erwähnt")
        XCTAssertEqual(got.first?.body, "Hallo @Anna")
        XCTAssertEqual(got.first?.notice.postId, post)
        XCTAssertEqual(got.first?.notice.itemId, post)

        // Anna kommentiert: ich bekomme „Anna hat deinen Beitrag kommentiert“ mit Knöpfen am Kommentar.
        let comment = try await anna.core.postToFeed(text: "Schön!", reply: FeedRef(author: me.key, id: post))
        try await SocialNet.settle(all)
        got = try await take(mine, count: 1)
        let commented = try XCTUnwrap(got.first)
        XCTAssertEqual(got.count, 1)
        XCTAssertEqual(commented.notice, SocialNotice(kind: .comment, actor: anna.key, postAuthor: me.key, postId: post, itemId: comment))
        XCTAssertEqual(commented.title, "Anna hat deinen Beitrag kommentiert")
        XCTAssertEqual(commented.body, "Schön!")
        XCTAssertTrue(commented.notice.answerable)

        // „Gefällt mir“ und „Antworten“ aus der Benachrichtigung: Herz an Annas Kommentar („Ich reagiert mit ❤️“), Antwort
        // darauf – Anna bekommt „… hat auf deinen Kommentar geantwortet“ (nicht zusätzlich „erwähnt“).
        let liked = await me.core.likeFromNotice(author: anna.key, id: comment)
        XCTAssertTrue(liked)
        let likedItem = await me.core.feedItem(FeedRef(author: anna.key, id: comment))
        XCTAssertEqual(likedItem?.myReaction, FeedRules.defaultReaction)
        let answered = await me.core.answerFromNotice(author: anna.key, id: comment, text: "Danke!")
        XCTAssertTrue(answered)
        try await SocialNet.settle(all)
        got = try await take(annas, count: 2)
        XCTAssertEqual(got.map(\.notice.kind), [.reaction, .answer])
        XCTAssertEqual(got.first?.title, "Ich reagiert mit ❤️")
        XCTAssertEqual(got.first?.notice.postId, comment)
        XCTAssertEqual(got.last?.title, "Ich hat auf deinen Kommentar geantwortet")
        XCTAssertEqual(got.last?.body, "Danke!")
        XCTAssertEqual(got.last?.notice.postId, post)
        let thread = await me.core.feedComments(FeedRef(author: me.key, id: post))
        XCTAssertEqual(thread.last?.quote, FeedRef(author: anna.key, id: comment))
        let gone = await me.core.answerFromNotice(author: anna.key, id: "weg", text: "?")
        XCTAssertFalse(gone, "Den Beitrag gibt es nicht")

        // Reaktionen: erst Carl, dann Anna – zusammengefasst je Beitrag.
        await carl.core.reactInFeed(FeedRef(author: me.key, id: post), emoji: "👍")
        try await SocialNet.settle(all)
        got = try await take(mine, count: 1)
        XCTAssertEqual(got.map(\.title), ["\(carlName) reagiert mit 👍"])
        XCTAssertEqual(got.first?.notice.notificationId, "feed:3:" + post)
        await anna.core.reactInFeed(FeedRef(author: me.key, id: post), emoji: nil)
        await anna.core.reactInFeed(FeedRef(author: me.key, id: post), emoji: FeedRules.defaultReaction)
        try await SocialNet.settle(all)
        got = try await take(mine, count: 1)
        XCTAssertEqual(got.map(\.title), ["Anna und 1 weitere haben reagiert"])

        // Ausgeblendet (stumm im Feed): kein Hinweis. Kommentare abgeschaltet: auch keiner.
        await me.core.setFeedMuted(carl.key, true)
        try await carl.core.postToFeed(text: "Hm", reply: FeedRef(author: me.key, id: post))
        await me.core.setFeedNotifySettings(FeedNotifySettings(comments: false))
        try await anna.core.postToFeed(text: "Noch was", reply: FeedRef(author: me.key, id: post))
        try await SocialNet.settle(all)
        got = try await take(mine, count: 1)
        XCTAssertTrue(got.isEmpty, "\(got.map(\.title))")
        let prefs = await me.core.feedNotifySettings
        XCTAssertEqual(prefs, FeedNotifySettings(comments: false))

        // Folgen nur nach Bestätigung: Dora (fremd) fragt an – „möchte dir folgen“; angenommen – bei Dora „angenommen“.
        await me.core.setFeedFollowPolicy(.approve)
        await dora.core.follow(me.key)
        try await SocialNet.settle(all)
        got = try await take(mine, count: 1)
        let doraName = await me.core.feedName(dora.key)
        XCTAssertEqual(got.map(\.title), ["\(doraName) möchte dir folgen"])
        await me.core.answerFollowRequest(dora.key, accept: true)
        try await SocialNet.settle(all)
        got = try await take(doras, count: 1)
        XCTAssertEqual(got.map(\.notice.kind), [.accepted])
        let myName = await dora.core.feedName(me.key)
        XCTAssertEqual(got.first?.title, "\(myName) hat deine Folge-Anfrage angenommen")
    }

    func testCommunityInviteNotice() async throws {
        let me = try await SocialPeer.make("Ich"), ben = try await SocialPeer.make("Ben")
        await SocialPeer.befriend([me, ben])
        let bens = watch(ben)
        let id = try await me.core.createCommunity(name: "Verein")
        let sent = await me.core.inviteToCommunity(id, keys: [ben.key])
        XCTAssertEqual(sent, 1)
        try await SocialNet.settle([me, ben])
        let got = try await take(bens, count: 1)
        XCTAssertEqual(got.count, 1)
        let shown = await ben.core.communityInvitesShown()
        let invite = try XCTUnwrap(shown.first)
        XCTAssertEqual(got.first?.notice, SocialNotice(kind: .invite, actor: me.key, inviteId: invite.id))
        XCTAssertEqual(got.first?.title, "Einladung zu Verein")
        XCTAssertEqual(got.first?.body, "Ich lädt dich ein")
    }
}
