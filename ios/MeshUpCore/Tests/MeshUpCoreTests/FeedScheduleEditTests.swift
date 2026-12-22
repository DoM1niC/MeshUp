import Foundation
import XCTest
@testable import MeshUpCore

/// Geplante Beiträge bearbeiten: an Ort und Stelle (FeedSchedule.edited, Port von DesktopLevel66Test
/// editingInPlaceKeepsOrDropsTheCopies) bzw. mit neuen Medien als Ersatz (FeedRepository.schedule mit replaces).
final class FeedScheduleEditTests: XCTestCase {
    func testEditingInPlaceKeepsOrDropsTheCopies() {
        let old = FeedSchedule.Content(images: ["0.jpg", "1.jpg"], imageWidths: [64, 48], imageHeights: [48, 64], photos: ["hq-0.jpg", "hq-1.jpg"],
                                       pollOptions: ["Ja", "Nein"], pollDays: 3, mentions: "alt")
        // Behalten: die Kopien bleiben, Umfrage und Erwähnungen sind die neuen.
        let kept = FeedSchedule.edited(old, keepMedia: true, pollOptions: ["A", "B", "C"], pollDays: 7, pollMulti: true, mentions: nil)
        XCTAssertEqual(kept.images, ["0.jpg", "1.jpg"])
        XCTAssertEqual(kept.imageWidths, [64, 48])
        XCTAssertEqual(kept.photos, ["hq-0.jpg", "hq-1.jpg"])
        XCTAssertEqual(kept.pollOptions, ["A", "B", "C"])
        XCTAssertEqual(kept.pollDays, 7)
        XCTAssertTrue(kept.pollMulti)
        XCTAssertNil(kept.mentions)
        // Umfrage entfernt: keine Mehrfachauswahl ohne Antworten.
        let noPoll = FeedSchedule.edited(old, keepMedia: true, pollOptions: [], pollDays: 0, pollMulti: true, mentions: "neu")
        XCTAssertFalse(noPoll.hasPoll)
        XCTAssertFalse(noPoll.pollMulti)
        XCTAssertEqual(noPoll.mentions, "neu")
        // Entfernen: nur noch Text – der Inhalt ist dann leer (nil in der Datenbank).
        let dropped = FeedSchedule.edited(old, keepMedia: false, pollOptions: [], pollDays: 0, pollMulti: false, mentions: nil)
        XCTAssertFalse(dropped.hasMedia)
        XCTAssertTrue(dropped.photos.isEmpty)
        XCTAssertNil(FeedSchedule.encode(dropped))
        // Video: Kopie, Ausschnitt, Vorschau und Maße bleiben; ein GIF bleibt ein GIF.
        let video = FeedSchedule.Content(video: "video.mp4", clipStartMs: 1000, clipEndMs: 9000, thumb: "thumb.jpg", videoWidth: 640, videoHeight: 360,
                                         videoMs: 8000)
        let keptVideo = FeedSchedule.edited(video, keepMedia: true, pollOptions: [], pollDays: 0, pollMulti: false, mentions: nil)
        XCTAssertEqual(keptVideo.video, "video.mp4")
        XCTAssertEqual(keptVideo.clip?.startMs, 1000)
        XCTAssertEqual(keptVideo.clip?.endMs, 9000)
        XCTAssertEqual([keptVideo.videoWidth, keptVideo.videoHeight, keptVideo.videoMs], [640, 360, 8000])
        XCTAssertEqual(keptVideo.thumb, "thumb.jpg")
        let gif = FeedSchedule.edited(FeedSchedule.Content(video: "video.gif", gif: true), keepMedia: true, pollOptions: [], pollDays: 0,
                                      pollMulti: false, mentions: nil)
        XCTAssertTrue(gif.gif)
        let noVideo = FeedSchedule.edited(video, keepMedia: false, pollOptions: [], pollDays: 0, pollMulti: false, mentions: nil)
        XCTAssertNil(noVideo.video)
        XCTAssertNil(noVideo.clip)
        XCTAssertNil(noVideo.thumb)
        // Die Laufzeit bleibt im Rahmen.
        XCTAssertEqual(FeedSchedule.edited(old, keepMedia: true, pollOptions: ["A", "B"], pollDays: 99, pollMulti: false, mentions: nil).pollDays, 30)
    }

    private func tempFile(_ bytes: Int, ext: String) throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("feed-test-\(UUID().uuidString).\(ext)")
        try Crypto.randomBytes(bytes).write(to: url)
        return url
    }

    func testEditScheduledInPlaceAndWithNewMedia() async throws {
        let me = try await SocialPeer.make("Ich")
        let hour: Int64 = 3_600_000
        let previews = [(data: Data(repeating: 1, count: 2_000), width: 64, height: 48)]
        let hq = [FileDraft(url: try tempFile(9_000, ext: "jpg"), name: "a.jpg", mime: "image/jpeg")]
        let value = try await me.core.scheduleFeedPost(text: "Urlaub", at: Store.now() + hour, images: previews, photos: hq,
                                                       pollOptions: ["Ja", "Nein"], pollDays: 2)
        let id = try XCTUnwrap(value)
        try FileManager.default.removeItem(at: hq[0].url)
        // Ein „Nicht gepostet“ zählt nach dem Bearbeiten neu.
        try me.core.store.db.execute("UPDATE fd_scheduled SET attempts = ? WHERE id = ?", [.int(Int64(FeedSchedule.maxAttempts)), .text(id)])

        // Zum Bearbeiten: Text, Umfrage, das Foto in hoher Qualität als Kopie.
        let loaded = await me.core.scheduledFeedDraft(id)
        let draft = try XCTUnwrap(loaded)
        XCTAssertEqual(draft.post.text, "Urlaub")
        XCTAssertEqual(draft.post.content.pollOptions, ["Ja", "Nein"])
        XCTAssertEqual(draft.images.map(\.lastPathComponent), ["hq-0.jpg"])
        XCTAssertNil(draft.video)

        // An Ort und Stelle: neuer Text, Zeitpunkt und Erwähnung; das Foto bleibt.
        let mention = Mention(id: String(repeating: "ab", count: 32), start: 0, length: 4)
        let at = Store.now() + 2 * hour
        let updated = await me.core.updateScheduledFeedPost(id, text: "@Bea Urlaub!", at: at, mentions: [mention], pollOptions: [])
        XCTAssertTrue(updated)
        var rows = await me.core.scheduledFeedPosts()
        XCTAssertEqual(rows.map(\.id), [id])
        XCTAssertEqual(rows[0].text, "@Bea Urlaub!")
        XCTAssertEqual(rows[0].sendAt, at)
        XCTAssertEqual(rows[0].attempts, 0)
        XCTAssertFalse(rows[0].failed)
        XCTAssertFalse(rows[0].content.hasPoll)
        XCTAssertEqual(rows[0].content.images, ["0.jpg"])
        XCTAssertNotNil(rows[0].content.mentions)
        // Ungültig (Zeitpunkt vorbei): bleibt.
        let late = await me.core.updateScheduledFeedPost(id, text: "Zu spät", at: Store.now() - 1)
        XCTAssertFalse(late)

        // Neue Medien: ein Video ersetzt den Beitrag – die Kopien des alten dürfen die Quellen sein.
        let clip = FileDraft(url: try tempFile(20_000, ext: "mp4"), name: "clip.mp4", mime: "video/mp4", width: 640, height: 360, durationMs: 4_000)
        let replacedValue = try await me.core.scheduleFeedPost(text: "Mit Video", at: at, video: clip, replaces: id)
        let replaced = try XCTUnwrap(replacedValue)
        try FileManager.default.removeItem(at: clip.url)
        rows = await me.core.scheduledFeedPosts()
        XCTAssertEqual(rows.map(\.id), [replaced])
        XCTAssertEqual(rows[0].content.video, "video.mp4")
        let root = await me.core.feedScheduledRoot
        XCTAssertFalse(FileManager.default.fileExists(atPath: root.appendingPathComponent(id).path), "Kopien des alten sind weg")

        // Den gibt es nicht mehr: nichts Neues.
        let gone = try await me.core.scheduleFeedPost(text: "Doppelt", at: at, replaces: id)
        XCTAssertNil(gone)
        let goneUpdate = await me.core.updateScheduledFeedPost(id, text: "Doppelt", at: at)
        XCTAssertFalse(goneUpdate)
        rows = await me.core.scheduledFeedPosts()
        XCTAssertEqual(rows.map(\.id), [replaced])

        // Medien entfernen: nur noch Text, die Kopien fallen weg.
        let textOnly = await me.core.updateScheduledFeedPost(replaced, text: "Nur Text", at: at, keepMedia: false)
        XCTAssertTrue(textOnly)
        rows = await me.core.scheduledFeedPosts()
        XCTAssertNil(rows[0].content.video)
        XCTAssertFalse(FileManager.default.fileExists(atPath: root.appendingPathComponent(replaced).path))
        await me.core.cancelScheduledFeedPost(replaced)
    }
}
