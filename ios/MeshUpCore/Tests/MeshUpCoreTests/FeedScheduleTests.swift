import Foundation
import XCTest
@testable import MeshUpCore

/// Geplante Feed-Beiträge: Regeln (portiert aus FeedExtrasTest.kt der App) und über mehrere Kerne planen, auflisten, löschen,
/// „Jetzt posten“, fällig posten und aufgeben nach zwei Versuchen.
final class FeedScheduleTests: XCTestCase {
    private let now: Int64 = 1_800_000_000_000
    private let day: Int64 = 24 * 3_600_000

    func testWhatCanBeScheduled() {
        let at = now + 3_600_000
        XCTAssertTrue(FeedSchedule.valid("Text", images: 0, video: false, pollOptions: [], at: at, now: now))
        XCTAssertTrue(FeedSchedule.valid("", images: 4, video: false, pollOptions: [], at: at, now: now))
        XCTAssertTrue(FeedSchedule.valid("", images: 0, video: true, pollOptions: [], at: at, now: now))
        XCTAssertTrue(FeedSchedule.valid("Frage?", images: 2, video: false, pollOptions: ["Ja", "Nein"], at: at, now: now))
        // Nichts zu posten, zu viele Fotos, Fotos und Video zugleich.
        XCTAssertFalse(FeedSchedule.valid(" ", images: 0, video: false, pollOptions: [], at: at, now: now))
        XCTAssertFalse(FeedSchedule.valid("Text", images: 5, video: false, pollOptions: [], at: at, now: now))
        XCTAssertFalse(FeedSchedule.valid("Text", images: 1, video: true, pollOptions: [], at: at, now: now))
        // Eine Umfrage braucht ihre Frage und mindestens zwei Antworten.
        XCTAssertFalse(FeedSchedule.valid("", images: 1, video: false, pollOptions: ["Ja", "Nein"], at: at, now: now))
        XCTAssertFalse(FeedSchedule.valid("Frage?", images: 0, video: false, pollOptions: ["Ja"], at: at, now: now))
        // Zeitpunkt vorbei bzw. mehr als ein Jahr hin – wie bei geplanten Nachrichten.
        XCTAssertFalse(FeedSchedule.valid("Text", images: 0, video: false, pollOptions: [], at: now, now: now))
        XCTAssertFalse(FeedSchedule.valid("Text", images: 0, video: false, pollOptions: [], at: now - 1, now: now))
        XCTAssertFalse(FeedSchedule.valid("Text", images: 0, video: false, pollOptions: [], at: now + FeedSchedule.maxAheadMs + 1, now: now))
        XCTAssertTrue(FeedSchedule.valid("Text", images: 0, video: false, pollOptions: [], at: now + FeedSchedule.maxAheadMs, now: now))
    }

    func testScheduledContentSurvivesTheDatabase() {
        // Nur Text: keine Spalte nötig.
        XCTAssertNil(FeedSchedule.encode(FeedSchedule.Content()))
        XCTAssertEqual(FeedSchedule.decode(nil), FeedSchedule.Content())
        XCTAssertEqual(FeedSchedule.decode("kein json"), FeedSchedule.Content())
        let photos = FeedSchedule.Content(images: ["0.jpg", "1.png"], pollOptions: ["Ja", "Nein"], pollDays: 3, mentions: "[]")
        XCTAssertEqual(FeedSchedule.decode(FeedSchedule.encode(photos)), photos)
        XCTAssertTrue(photos.hasMedia && photos.hasPoll)
        let video = FeedSchedule.Content(video: "0.mp4", clipStartMs: 1000, clipEndMs: 5000)
        let back = FeedSchedule.decode(FeedSchedule.encode(video))
        XCTAssertEqual(back.video, "0.mp4")
        XCTAssertEqual(back.clip?.startMs, 1000)
        XCTAssertEqual(back.clip?.endMs, 5000)
        // Kein Ausschnitt ohne Ende nach dem Anfang; Unbekanntes aus einer späteren Version wird überlesen.
        XCTAssertNil(FeedSchedule.Content(video: "0.mp4", clipStartMs: 5000, clipEndMs: 1000).clip)
        XCTAssertEqual(FeedSchedule.decode(#"{"images":["0.jpg"],"spaeter":true}"#).images, ["0.jpg"])
        // Was iOS dazu ablegt (Maße, Dateien in voller Qualität, Video), übersteht die Datenbank ebenso.
        let ios = FeedSchedule.Content(images: ["0.jpg"], imageWidths: [640], imageHeights: [480], photos: ["hq-0.jpg"])
        XCTAssertEqual(FeedSchedule.decode(FeedSchedule.encode(ios)), ios)
        let clip = FeedSchedule.Content(video: "video.mp4", thumb: "thumb.jpg", videoWidth: 1280, videoHeight: 720, videoMs: 12_000)
        XCTAssertEqual(FeedSchedule.decode(FeedSchedule.encode(clip)), clip)
    }

    func testDueWhenTheTimeHasComeAndNotGivenUp() {
        let post = FeedScheduledPost(id: "s1", sendAt: now, createdAt: now - 1000, text: "Text")
        XCTAssertFalse(FeedSchedule.due(post, now: now - 1))
        XCTAssertTrue(FeedSchedule.due(post, now: now))
        XCTAssertTrue(FeedSchedule.due(post, now: now + day))
        // Ein begonnener Versuch (App endete mittendrin): einmal von selbst erneut, danach bleibt er mit „Jetzt posten“ stehen.
        var again = post
        again.attempts = 1
        XCTAssertTrue(FeedSchedule.due(again, now: now))
        XCTAssertFalse(FeedSchedule.failed(again))
        var given = post
        given.attempts = FeedSchedule.maxAttempts
        XCTAssertFalse(FeedSchedule.due(given, now: now + day))
        XCTAssertTrue(FeedSchedule.failed(given))
    }

    // ---------------------------------------------------------------- Über mehrere Kerne

    private func tempFile(_ bytes: Int, ext: String) throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("feed-test-\(UUID().uuidString).\(ext)")
        try Crypto.randomBytes(bytes).write(to: url)
        return url
    }

    /// Zeitpunkt in die Vergangenheit legen (wie nach dem Warten).
    private func makeDue(_ id: String, _ peer: SocialPeer) throws {
        try peer.core.store.db.execute("UPDATE fd_scheduled SET send_at = ? WHERE id = ?", [.int(Store.now() - 1), .text(id)])
    }

    private func folders(_ peer: SocialPeer) async -> [String] {
        let root = await peer.core.feedScheduledRoot
        return ((try? FileManager.default.contentsOfDirectory(atPath: root.path)) ?? []).sorted()
    }

    func testScheduledPostsGoOutWhenDue() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna")
        await SocialPeer.befriend([me, anna])
        await anna.core.follow(me.key)
        try await SocialNet.settle([me, anna])
        let hour: Int64 = 3_600_000

        // Nicht planbar: Zeitpunkt vorbei, nichts zu posten.
        let late = try await me.core.scheduleFeedPost(text: "Zu spät", at: Store.now() - 1)
        XCTAssertNil(late)
        let empty = try await me.core.scheduleFeedPost(text: "  ", at: Store.now() + hour)
        XCTAssertNil(empty)

        // Umfrage, Fotos (mit Dateien in voller Qualität) und Video planen; die Quellen dürfen danach weg.
        let pollValue = try await me.core.scheduleFeedPost(text: "Frage?", at: Store.now() + 3 * hour, pollOptions: ["Ja", "Nein", " "], pollDays: 3)
        let pollId = try XCTUnwrap(pollValue)
        let previews = [(data: Data(repeating: 1, count: 2_000), width: 64, height: 48), (data: Data(repeating: 2, count: 2_000), width: 48, height: 64)]
        let drafts = try [FileDraft(url: tempFile(90_000, ext: "jpg"), name: "a.jpg", mime: "image/jpeg", width: 2560, height: 1920),
                          FileDraft(url: tempFile(80_000, ext: "jpg"), name: "b.jpg", mime: "image/jpeg", width: 1920, height: 2560)]
        let photoValue = try await me.core.scheduleFeedPost(text: "Urlaub", at: Store.now() + hour, images: previews, photos: drafts)
        let photoId = try XCTUnwrap(photoValue)
        let clip = FileDraft(url: try tempFile(150_000, ext: "mp4"), name: "clip.mp4", mime: "video/mp4", thumbnail: Data([0xFF, 0xD8, 7, 0xFF, 0xD9]),
                             width: 640, height: 360, durationMs: 9_000)
        let videoValue = try await me.core.scheduleFeedPost(text: "", at: Store.now() + 2 * hour, video: clip)
        let videoId = try XCTUnwrap(videoValue)
        for url in drafts.map(\.url) + [clip.url] { try FileManager.default.removeItem(at: url) }

        let planned = await me.core.scheduledFeedPosts()
        XCTAssertEqual(planned.map(\.id), [photoId, videoId, pollId], "Der nächste zuerst")
        XCTAssertEqual(planned[0].content.images.count, 2)
        XCTAssertEqual(planned[0].content.photos.count, 2)
        XCTAssertEqual(planned[0].content.imageWidths, [64, 48])
        XCTAssertNotNil(planned[0].thumbnail)
        XCTAssertEqual(planned[1].content.video, "video.mp4")
        XCTAssertNotNil(planned[1].thumbnail, "Vorschaubild des Videos")
        XCTAssertEqual(planned[2].content.pollOptions, ["Ja", "Nein"])
        XCTAssertNil(planned[2].thumbnail)
        let dirs = await folders(me)
        XCTAssertEqual(dirs, [photoId, videoId].sorted(), "Kopien nur für Fotos und Video")

        // Noch nicht fällig: nichts geht hinaus.
        await me.core.postDueScheduledFeed()
        let none = await me.core.feedPosts(of: me.key)
        XCTAssertTrue(none.isEmpty)

        // „Jetzt posten“: die Laufzeit der Umfrage zählt ab jetzt.
        let before = Store.now()
        let posted = await me.core.postScheduledFeedNow(pollId)
        XCTAssertTrue(posted)
        let first = await me.core.feedPosts(of: me.key)
        XCTAssertEqual(first.count, 1)
        XCTAssertEqual(first.first?.text, "Frage?")
        XCTAssertEqual(first.first?.poll?.options, ["Ja", "Nein"])
        let endsAt = try XCTUnwrap(first.first?.poll?.endsAt)
        XCTAssertGreaterThanOrEqual(endsAt, before + 3 * day)
        XCTAssertLessThanOrEqual(endsAt, Store.now() + 3 * day)
        let afterPoll = await me.core.scheduledFeedPosts()
        XCTAssertEqual(afterPoll.map(\.id), [photoId, videoId])

        // Fällig: Fotos und Video gehen im Takt hinaus, Zeilen und Kopien sind danach weg.
        try makeDue(photoId, me)
        try makeDue(videoId, me)
        await me.core.postDueScheduledFeed()
        let left = await me.core.scheduledFeedPosts()
        XCTAssertTrue(left.isEmpty)
        let gone = await folders(me)
        XCTAssertTrue(gone.isEmpty)
        let mine = await me.core.feedPosts(of: me.key)
        XCTAssertEqual(mine.count, 3)
        let photos = try XCTUnwrap(mine.first { $0.text == "Urlaub" })
        XCTAssertEqual(photos.imageCount, 2)
        XCTAssertEqual(photos.photoFiles.count, 2)
        XCTAssertEqual(photos.width, 64)
        let video = try XCTUnwrap(mine.first { $0.videoFile != nil })
        XCTAssertEqual(video.video?.durationMs, 9_000)
        XCTAssertEqual(video.video?.thumbnail, Data([0xFF, 0xD8, 7, 0xFF, 0xD9]))
        let videoFile = try XCTUnwrap(video.videoFile)
        let own = await me.core.feedFileProgress(videoFile)
        XCTAssertEqual(own?.complete, true, "Die Datei liefert dieses Gerät")

        // Anna bekommt alle drei, signiert.
        try await SocialNet.settle([me, anna])
        let atAnna = await anna.core.feedPosts(of: me.key)
        XCTAssertEqual(Set(atAnna.map(\.postId)), Set(mine.map(\.postId)))
        XCTAssertTrue(atAnna.allSatisfy(\.signed))
    }

    func testFailedPostIsTriedTwiceThenKeptUntilDeleted() async throws {
        let me = try await SocialPeer.make("Ich")
        let previews = [(data: Data(repeating: 3, count: 1_000), width: 32, height: 32)]
        let value = try await me.core.scheduleFeedPost(text: "", at: Store.now() + 3_600_000, images: previews)
        let id = try XCTUnwrap(value)
        // Die Kopie fehlt (etwa nach dem Wiederherstellen einer Sicherung) – ohne Text bleibt nichts zu posten.
        let dir = await me.core.feedScheduledDir(id)
        try FileManager.default.removeItem(at: dir.appendingPathComponent("0.jpg"))
        try makeDue(id, me)

        await me.core.postDueScheduledFeed()
        var list = await me.core.scheduledFeedPosts()
        XCTAssertEqual(list.first?.attempts, 1)
        XCTAssertEqual(list.first?.failed, false)
        await me.core.postDueScheduledFeed()
        list = await me.core.scheduledFeedPosts()
        XCTAssertEqual(list.first?.attempts, FeedSchedule.maxAttempts)
        XCTAssertEqual(list.first?.failed, true, "Nicht gepostet")
        // Von selbst nicht mehr; „Jetzt posten“ versucht es wieder.
        await me.core.postDueScheduledFeed()
        list = await me.core.scheduledFeedPosts()
        XCTAssertEqual(list.first?.attempts, FeedSchedule.maxAttempts)
        let retried = await me.core.postScheduledFeedNow(id)
        XCTAssertFalse(retried)
        list = await me.core.scheduledFeedPosts()
        XCTAssertEqual(list.first?.attempts, FeedSchedule.maxAttempts + 1)
        let posts = await me.core.feedPosts(of: me.key)
        XCTAssertTrue(posts.isEmpty)

        // Löschen nimmt die Kopien mit; Ordner ohne Zeile räumt der Takt weg.
        await me.core.cancelScheduledFeedPost(id)
        list = await me.core.scheduledFeedPosts()
        XCTAssertTrue(list.isEmpty)
        XCTAssertFalse(FileManager.default.fileExists(atPath: dir.path))
        let stray = await me.core.feedScheduledDir("verwaist")
        try FileManager.default.createDirectory(at: stray, withIntermediateDirectories: true)
        await me.core.sweepFeedScheduledFiles()
        XCTAssertFalse(FileManager.default.fileExists(atPath: stray.path))
    }
}
