import Foundation
import XCTest
@testable import MeshUpCore

/// Feed: Erwähnungen (gekürzt, beim Bearbeiten behalten), Einstellungen (automatisch folgen, wie lange behalten, Entwurf), Stimmen
/// einer Umfrage, Blockieren aus dem Feed, in Chats geteilte Beiträge (Karte folgt Bearbeiten und Löschen) und „Speicher verwalten“
/// (StorageItemsTest.kt, FeedsTest.kt) – mit mehreren Kernen durch den echten Code.
final class FeedExtrasTests: XCTestCase {
    private let jpeg = Data([0xFF, 0xD8, 1, 2, 3, 0xFF, 0xD9])

    func testMentionsAreTrimmedKeptOnEditAndOnlyForFollowers() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna"), ben = try await SocialPeer.make("Ben")
        await SocialPeer.befriend([me, anna, ben])
        await anna.core.follow(me.key)
        try await SocialNet.settle([me, anna, ben])

        // Leerraum vorn fällt weg, die Bereiche rücken mit; Ben folgt mir nicht – seine Erwähnung fällt weg.
        let id = try await me.core.postToFeed(text: "  @Anna und @Ben schaut mal ",
                                              mentions: [Mention(id: anna.key, start: 2, length: 5), Mention(id: ben.key, start: 12, length: 4)])
        try await SocialNet.settle([me, anna, ben])
        let ref = FeedRef(author: me.key, id: id)
        var atAnna = await anna.core.feedItem(ref)
        XCTAssertEqual(atAnna?.text, "@Anna und @Ben schaut mal")
        XCTAssertEqual(atAnna?.mentions, [Mention(id: anna.key, start: 0, length: 5)])

        // Bearbeiten behält die Erwähnung.
        let edited = await me.core.editFeedPost(id, text: "@Anna und alle schaut mal", mentions: [Mention(id: anna.key, start: 0, length: 5)])
        XCTAssertTrue(edited)
        try await SocialNet.settle([me, anna, ben])
        atAnna = await anna.core.feedItem(ref)
        XCTAssertEqual(atAnna?.text, "@Anna und alle schaut mal")
        XCTAssertEqual(atAnna?.mentions, [Mention(id: anna.key, start: 0, length: 5)])
        XCTAssertEqual(atAnna?.edited, true)

        // Nur die Erwähnung weg: auch das ist eine Änderung; danach ist nichts mehr zu ändern.
        let removed = await me.core.editFeedPost(id, text: "@Anna und alle schaut mal", mentions: [])
        XCTAssertTrue(removed)
        try await SocialNet.settle([me, anna, ben])
        atAnna = await anna.core.feedItem(ref)
        XCTAssertEqual(atAnna?.mentions, [])
        let unchanged = await me.core.editFeedPost(id, text: " @Anna und alle schaut mal", mentions: [])
        XCTAssertFalse(unchanged)
    }

    func testPrefsKeepDaysAutoFollowAndDraft() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna"), ben = try await SocialPeer.make("Ben")
        await SocialPeer.befriend([me, anna, ben])
        let defaults = await anna.core.feedPrefs
        XCTAssertEqual(defaults, FeedPrefs(autoFollowContacts: true, keepDays: 90))

        // Automatisch folgen aus: Kontakten wird nicht gefolgt; wieder an: sofort.
        await anna.core.setFeedPrefs(FeedPrefs(autoFollowContacts: false, keepDays: 0))
        await anna.core.autoFollowContacts()
        var benState = await anna.core.feedPerson(ben.key)?.following
        XCTAssertNotEqual(benState, .following)
        XCTAssertNotEqual(benState, .requested)
        await anna.core.follow(me.key)
        let post = try await me.core.postToFeed(text: "Alt")
        try await SocialNet.settle([me, anna, ben])
        try anna.core.store.db.execute("UPDATE fd_posts SET received_at = 1")

        // Für immer behalten: das Aufräumen lässt fremde Beiträge stehen; 30 Tage: weg.
        await anna.core.feedHousekeeping(tick: 0)
        var kept = await anna.core.feedItem(FeedRef(author: me.key, id: post))
        XCTAssertNotNil(kept)
        await anna.core.setFeedPrefs(FeedPrefs(autoFollowContacts: true, keepDays: 30))
        benState = await anna.core.feedPerson(ben.key)?.following
        XCTAssertEqual(benState, .requested)
        await anna.core.feedHousekeeping(tick: 0)
        kept = await anna.core.feedItem(FeedRef(author: me.key, id: post))
        XCTAssertNil(kept)
        let prefs = await anna.core.feedPrefs
        XCTAssertEqual(prefs.keepDays, 30)

        // Entwurf: bleibt, bis er leer gespeichert wird.
        await anna.core.saveFeedDraft("  Halb fertig")
        var draft = await anna.core.feedDraft()
        XCTAssertEqual(draft, "  Halb fertig")
        await anna.core.saveFeedDraft("   ")
        draft = await anna.core.feedDraft()
        XCTAssertEqual(draft, "")
    }

    func testVotersBlockSharedCardsAndStorage() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna"), ben = try await SocialPeer.make("Ben")
        await SocialPeer.befriend([me, anna, ben])
        await anna.core.follow(me.key)
        await ben.core.follow(me.key)
        try await SocialNet.settle([me, anna, ben])

        // Umfrage: nur ich sehe, wer wie gestimmt hat.
        let poll = try XCTUnwrap(FeedRules.newPoll(["Ja", "Nein"], days: 1, now: Store.now()))
        let pollId = try await me.core.postToFeed(text: "Frage?", poll: poll)
        try await SocialNet.settle([me, anna, ben])
        let ref = FeedRef(author: me.key, id: pollId)
        await anna.core.voteInFeed(ref, mask: 1)
        await ben.core.voteInFeed(ref, mask: 2)
        try await SocialNet.settle([me, anna, ben])
        // Reihenfolge: neueste Stimme zuerst – beide können dieselbe Millisekunde tragen, daher hier ohne Reihenfolge.
        let voters = await me.core.feedVoters(pollId)
        XCTAssertEqual(voters.count, 2)
        XCTAssertEqual(Dictionary(uniqueKeysWithValues: voters.map { ($0.key, $0.choice) }), [anna.key: 1, ben.key: 2])
        XCTAssertEqual(Set(voters.map(\.name)), ["Anna", "Ben"])
        let foreignVoters = await anna.core.feedVoters(pollId)
        XCTAssertTrue(foreignVoters.isEmpty)

        // Anna teilt den Beitrag im Chat mit Ben: nur der Link, die Karte trägt Verfasser und Text.
        let shared = await anna.core.feedItem(ref)
        let item = try XCTUnwrap(shared)
        let share = FeedRules.share(item, image: nil)
        XCTAssertEqual(share.text, FeedRules.shareUrl(author: me.key, id: pollId))
        XCTAssertEqual(share.link.title, "Ich")
        XCTAssertEqual(share.link.description, "Frage?")
        let sent = try await anna.core.send(OutgoingMessage(text: share.text, link: share.link), to: ben.key)
        try await SocialNet.settle([me, anna, ben])
        func card() -> LinkPreview? { ben.core.store.message(sent, chat: anna.key)?.link }
        XCTAssertEqual(card()?.url, share.text)
        XCTAssertEqual(FeedRules.parseShareUrl(card()?.url ?? ""), ref)

        // Ich bearbeite den Beitrag: Bens Karte zeigt den neuen Text; ich lösche ihn: die Karte ist leer.
        await me.core.editFeedPost(pollId, text: "Neue Frage?")
        try await SocialNet.settle([me, anna, ben])
        XCTAssertEqual(card()?.description, "Neue Frage?")
        XCTAssertEqual(card()?.title, "Ich")
        await me.core.deleteFeedPost(pollId)
        try await SocialNet.settle([me, anna, ben])
        XCTAssertEqual(card()?.title, "")
        XCTAssertNil(card()?.description)

        // Blockieren aus dem Feed: Annas Kommentar verschwindet, sie folgt mir nicht mehr, der Beitrag zählt neu.
        let second = try await me.core.postToFeed(text: "Mit Bild", images: [(jpeg, 4, 3)])
        try await SocialNet.settle([me, anna, ben])
        let secondRef = FeedRef(author: me.key, id: second)
        try await anna.core.postToFeed(text: "Kommentar", reply: secondRef)
        try await SocialNet.settle([me, anna, ben])
        var comments = await me.core.feedComments(secondRef)
        XCTAssertEqual(comments.count, 1)
        await me.core.blockFeedAuthor(anna.key)
        comments = await me.core.feedComments(secondRef)
        XCTAssertTrue(comments.isEmpty)
        let followers = await me.core.feedFollowers()
        XCTAssertEqual(followers, [ben.key])
        XCTAssertEqual(me.core.store.contact(anna.key)?.blocked, true)
        let recounted = await me.core.feedItem(secondRef)
        XCTAssertEqual(recounted?.replies, 0)

        // Speicher: Bei Ben ist mein Beitrag mit Bild fremd; Löschen entfernt ihn von seinem Gerät.
        let usage = await ben.core.feedStorage()
        XCTAssertEqual(usage.foreignPosts, 1)
        XCTAssertEqual(usage.bytes, Int64(jpeg.count))
        XCTAssertEqual(usage.foreignBytes, usage.bytes)
        let mine = await me.core.feedStorage()
        XCTAssertEqual(mine.foreignPosts, 0)
        XCTAssertEqual(mine.bytes, Int64(jpeg.count))
        let removed = await ben.core.deleteForeignFeedMedia()
        XCTAssertEqual(removed, 1)
        let after = await ben.core.feedItem(secondRef)
        XCTAssertNil(after)
        let empty = await ben.core.feedStorage()
        XCTAssertEqual(empty, FeedUsage())
    }

    func testStorageCountsEveryFileOnceAndKnowsWhatDeletingFrees() {
        typealias Row = FeedStorage.Row
        let rows = [
            Row(author: "me", mediaBytes: 100_000),
            // Fremder Beitrag mit drei Fotos und Linkbild.
            Row(author: "anna", mediaBytes: 405_000),
            // Fremdes Video, noch nicht geladen, und eines, das ganz hier liegt.
            Row(author: "anna", fileId: "f0"),
            Row(author: "anna", mediaBytes: 8_000, fileId: "f1", fileBytes: 9_000_000),
            // Dasselbe Video, von mir geteilt: Die Datei bleibt beim Löschen (das Abbild trägt eine eigene Vorschau).
            Row(author: "ben", mediaBytes: 8_000, fileId: "f2", fileBytes: 4_000_000),
            Row(author: "me", mediaBytes: 8_000, fileId: "f2", fileBytes: 4_000_000),
            // Kommentar unter einem eigenen Beitrag gehört zu den eigenen.
            Row(author: "anna", replyAuthor: "me", mediaBytes: 30_000),
            // Ohne Medien zählt nicht.
            Row(author: "anna"),
        ]
        let usage = FeedStorage.usage(rows, me: "me")
        XCTAssertEqual(usage.bytes, 100_000 + 405_000 + 8_000 + 9_000_000 + 8_000 + 4_000_000 + 8_000 + 30_000)
        XCTAssertEqual(usage.foreignBytes, 405_000 + 8_000 + 9_000_000 + 8_000)
        XCTAssertEqual(usage.foreignPosts, 4)
        XCTAssertEqual(FeedStorage.usage([], me: "me"), FeedUsage())
    }

    func testStorageCountsPhotoFilesInHighQuality() {
        let a = String(repeating: "0a", count: 16), b = String(repeating: "0b", count: 16), c = String(repeating: "0c", count: 16)
        let rows = [
            FeedStorage.Row(author: "anna", mediaBytes: 90_000, photoFiles: [a, b]),
            FeedStorage.Row(author: "ben", mediaBytes: 30_000, photoFiles: [c]),
            FeedStorage.Row(author: "me", mediaBytes: 30_000, photoFiles: [c]),
        ]
        let usage = FeedStorage.usage(rows, me: "me", photoBytes: [a: 400_000, b: 100_000, c: 300_000])
        XCTAssertEqual(usage.bytes, 90_000 + 500_000 + 30_000 + 300_000 + 30_000)
        XCTAssertEqual(usage.foreignBytes, 90_000 + 500_000 + 30_000)
        XCTAssertEqual(FeedStorage.usage(rows, me: "me").bytes, 150_000)
    }

    func testOwnPostsAndCommentsBelowThemAreNotForeign() {
        XCTAssertFalse(FeedStorage.foreign(author: "me", replyAuthor: nil, me: "me"))
        XCTAssertFalse(FeedStorage.foreign(author: "anna", replyAuthor: "me", me: "me"))
        XCTAssertFalse(FeedStorage.foreign(author: "me", replyAuthor: "anna", me: "me"))
        XCTAssertTrue(FeedStorage.foreign(author: "anna", replyAuthor: nil, me: "me"))
        XCTAssertTrue(FeedStorage.foreign(author: "ben", replyAuthor: "anna", me: "me"))
    }

    func testSharedPostsAreLinksWithACard() {
        let anna = String(repeating: "a", count: 64)
        let url = FeedRules.shareUrl(author: anna, id: "post-1")
        XCTAssertEqual(FeedRules.shareText(url), url)
        let preview = FeedRules.sharePreview(url: url, authorName: "Anna", text: " Hallo ", image: Data(count: StoryRules.maxLinkImage + 1))
        XCTAssertEqual(preview.title, "Anna")
        XCTAssertEqual(preview.description, "Hallo")
        XCTAssertNil(preview.image)
        // Die Karte bleibt an der Nachricht hängen: geprüft wie jede Linkvorschau.
        XCTAssertEqual(FeedRules.link(preview, text: FeedRules.shareText(url))?.url, url)
        XCTAssertNil(FeedRules.sharePreview(url: url, authorName: "Anna", text: "  ", image: nil).description)
    }
}
