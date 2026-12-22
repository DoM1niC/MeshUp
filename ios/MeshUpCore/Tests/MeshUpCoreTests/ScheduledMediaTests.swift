import Foundation
import XCTest
@testable import MeshUpCore

/// Geplante Fotos, Videos und Dateien (Port von ScheduledMediaTest und SchedulingTest der App, angepasst an das Vorbereiten
/// beim Planen) und der Ablauf über zwei Kerne: planen, zum Zeitpunkt senden, ankommen.
final class ScheduledMediaTests: XCTestCase {
    private func image(_ i: Int, _ caption: String? = nil, inline: Bool = true) -> ScheduledMedia.Part {
        ScheduledMedia.Part(file: "\(i).jpg", kind: ScheduledMedia.image, name: "IMG_\(i).jpg", mime: "image/jpeg", size: 1000, caption: caption,
                            inline: inline)
    }

    private func video(_ i: Int, _ caption: String? = nil) -> ScheduledMedia.Part {
        ScheduledMedia.Part(file: "\(i).mp4", kind: ScheduledMedia.video, name: "VID_\(i).mp4", mime: "video/mp4", size: 5000, caption: caption)
    }

    private func file(_ i: Int, _ caption: String? = nil) -> ScheduledMedia.Part {
        ScheduledMedia.Part(file: "\(i).pdf", kind: ScheduledMedia.file, name: "Rechnung.pdf", mime: "application/pdf", size: 300, caption: caption)
    }

    func testAlbumLikeSendingNow() {
        let media = ScheduledMedia(quality: "high", parts: [image(0, "Erstes"), video(1), image(2)])
        let steps = media.steps(replyTo: "r1", albumId: "a", start: 100)
        XCTAssertEqual(steps.map(\.way), [.image, .video, .image])
        XCTAssertEqual(steps.map(\.album), [AlbumInfo(id: "a", index: 0, count: 3, videos: 1), AlbumInfo(id: "a", index: 1, count: 3, videos: 1),
                                            AlbumInfo(id: "a", index: 2, count: 3, videos: 1)])
        XCTAssertEqual(steps.map(\.timestamp), [100, 101, 102])
        XCTAssertEqual(steps.map(\.replyTo), ["r1", nil, nil])
        XCTAssertEqual(steps.map(\.caption), ["Erstes", nil, nil])
    }

    func testOriginalPhotosGoAsFilesAndSingleIsNoAlbum() {
        let original = ScheduledMedia(quality: "original", parts: [image(0, inline: false)])
        let step = original.steps(replyTo: nil, albumId: "a", start: 0)[0]
        XCTAssertEqual(step.way, .file)
        XCTAssertNil(step.album)
        XCTAssertNil(step.timestamp)
    }

    func testViewOnceIsNeverAFileAndHasNoCaption() {
        let media = ScheduledMedia(quality: "original", viewOnce: true, parts: [image(0, "geheim", inline: false)])
        let step = media.steps(replyTo: nil, albumId: "a", start: 0)[0]
        XCTAssertEqual(step.way, .image)
        XCTAssertNil(step.caption)
        XCTAssertEqual(ScheduledMedia(viewOnce: true, parts: [video(0)]).steps(replyTo: nil, albumId: "a", start: 0)[0].way, .video)
    }

    func testFilesAfterPhotosWithoutAlbum() {
        let media = ScheduledMedia(quality: "low", parts: [file(0, "Bitte ansehen"), image(1), image(2)])
        let steps = media.steps(replyTo: "r", albumId: "a", start: 50)
        XCTAssertEqual(steps.map(\.part.file), ["1.jpg", "2.jpg", "0.pdf"])
        XCTAssertEqual(steps.map(\.way), [.image, .image, .file])
        XCTAssertEqual(steps.map(\.album), [AlbumInfo(id: "a", index: 0, count: 2, videos: 0), AlbumInfo(id: "a", index: 1, count: 2, videos: 0), nil])
        XCTAssertEqual(steps.map(\.timestamp), [50, 51, nil])
        XCTAssertEqual(steps[2].caption, "Bitte ansehen")
        XCTAssertEqual(steps[0].replyTo, "r")
        let docs = ScheduledMedia(parts: [file(0), file(1)]).steps(replyTo: nil, albumId: "a", start: 0)
        XCTAssertTrue(docs.allSatisfy { $0.album == nil && $0.timestamp == nil && $0.way == .file })
    }

    func testStoredAsJson() {
        let media = ScheduledMedia(quality: "medium", parts: [image(0, "Hallo"), video(1)])
        XCTAssertEqual(ScheduledMedia.decode(ScheduledMedia.encode(media)), media)
        XCTAssertNil(ScheduledMedia.decode(nil))
        XCTAssertNil(ScheduledMedia.decode(""))
        XCTAssertNil(ScheduledMedia.decode("{kaputt"))
        XCTAssertNil(ScheduledMedia.decode(ScheduledMedia.encode(ScheduledMedia())))
        // Unbekannte Felder (neuere Version) schaden nicht.
        let newer = ScheduledMedia.decode(#"{"quality":"ULTRA","parts":[{"file":"0.jpg","kind":"image","future":1}]}"#)
        XCTAssertEqual(newer?.parts.first?.file, "0.jpg")
        // Feste Reihenfolge: dasselbe ergibt denselben Text (der Vergleich beim Austragen braucht das).
        XCTAssertEqual(ScheduledMedia.encode(media), ScheduledMedia.encode(ScheduledMedia.decode(ScheduledMedia.encode(media))!))
    }

    func testCaptionsCanBeEdited() {
        let ben = String(repeating: "b", count: 64)
        var first = image(0, "Für @Ben")
        first.mentions = [Mention(id: ben, start: 4, length: 4)]
        let media = ScheduledMedia(parts: [first, image(1, "alt"), video(2)])
        let edited = media.withCaptions(["Schön für @Ben", "  ", nil])
        XCTAssertEqual(edited.parts[0].caption, "Schön für @Ben")
        XCTAssertEqual(edited.parts[0].mentions, [Mention(id: ben, start: 10, length: 4)])
        XCTAssertNil(edited.parts[1].caption)
        XCTAssertNil(edited.parts[2].caption)
        XCTAssertEqual(edited.firstCaption, "Schön für @Ben")
        XCTAssertEqual(media.withCaptions(["Für @Bxn"]).parts[0].mentions, [])
        XCTAssertEqual(media.withCaptions([String(repeating: "x", count: 20)], maxLength: 10).parts[0].caption?.count, 10)
        // Erwähnungen gehen mit der Bildunterschrift hinaus.
        XCTAssertEqual(edited.steps(replyTo: nil, albumId: "a", start: 0)[0].mentions, [Mention(id: ben, start: 10, length: 4)])
    }

    func testCopiesKeepTheirExtension() {
        XCTAssertEqual(ScheduledMedia.fileName(0, name: "IMG_1.JPG", mime: "image/jpeg"), "0.jpg")
        XCTAssertEqual(ScheduledMedia.fileName(3, name: "197", mime: "video/mp4"), "3.mp4")
        XCTAssertEqual(ScheduledMedia.fileName(1, name: nil, mime: "application/pdf"), "1.pdf")
        XCTAssertEqual(ScheduledMedia.fileName(2, name: "datei", mime: "application/octet-stream"), "2")
        XCTAssertEqual(ScheduledMedia.fileName(4, name: "a.b/../x", mime: nil), "4")
    }

    func testOrphanedCopiesOnlyWhenOldAndUnknown() {
        let hour: Int64 = 3_600_000
        let now = 10 * hour
        let dirs: [(name: String, modified: Int64)] = [("geplant", now - 5 * hour), ("verwaist", now - 2 * hour), ("frisch", now - 60_000), ("unbekannte-zeit", 0)]
        XCTAssertEqual(ScheduledMedia.orphans(dirs, known: ["geplant"], now: now), ["verwaist"])
    }

    func testRowStaysUntilSentAndRemembersAttempts() {
        let media = ScheduledMedia(quality: "high", parts: [image(0, "Erstes"), video(1), file(2)])
        XCTAssertEqual(media.attempts, 0)
        XCTAssertTrue(media.retryable)
        XCTAssertFalse(ScheduledMedia.encode(media).contains("attempts"))
        XCTAssertEqual(ScheduledMedia.decode(#"{"quality":"high","parts":[{"file":"0.jpg","kind":"image"}]}"#)?.attempts, 0)
        var once = media
        once.attempts = 1
        let first = ScheduledMedia.decode(ScheduledMedia.encode(once))!
        XCTAssertEqual(first.attempts, 1)
        XCTAssertTrue(first.retryable)
        var twice = first
        twice.attempts = ScheduledMedia.maxAttempts
        XCTAssertFalse(twice.retryable)
        let rest = first.without(["0.jpg"])
        XCTAssertEqual(rest.parts.map(\.file), ["1.mp4", "2.pdf"])
        XCTAssertEqual(rest.attempts, 1)
        XCTAssertEqual(first.without([]), first)
    }

    // ---------------------------------------------------------------- Scheduling (SchedulingTest)

    private func at(_ text: String) -> Int64 {
        let f = ISO8601DateFormatter()
        return Int64(f.date(from: text)!.timeIntervalSince1970 * 1000)
    }

    func testOnlyFutureTimesUpToAYear() {
        let now = at("2026-10-03T18:00:00+02:00")
        XCTAssertFalse(Scheduling.isValid(now, now: now))
        XCTAssertFalse(Scheduling.isValid(now - 60_000, now: now))
        XCTAssertTrue(Scheduling.isValid(now + 60_000, now: now))
        XCTAssertTrue(Scheduling.isValid(now + Scheduling.maxAheadMs, now: now))
        XCTAssertFalse(Scheduling.isValid(now + Scheduling.maxAheadMs + 1, now: now))
    }

    func testSuggestionLeavesAtLeastHalfAnHourAndDays() {
        let berlin = TimeZone(identifier: "Europe/Berlin")!
        XCTAssertEqual(Scheduling.suggestion(now: at("2026-10-03T18:10:00+02:00"), timeZone: berlin), at("2026-10-03T19:00:00+02:00"))
        XCTAssertEqual(Scheduling.suggestion(now: at("2026-10-03T18:40:00+02:00"), timeZone: berlin), at("2026-10-03T20:00:00+02:00"))
        let now = at("2026-10-03T22:00:00+02:00")
        XCTAssertEqual(Scheduling.daysFromToday(at("2026-10-03T23:59:00+02:00"), now: now, timeZone: berlin), 0)
        XCTAssertEqual(Scheduling.daysFromToday(at("2026-10-04T08:00:00+02:00"), now: now, timeZone: berlin), 1)
        XCTAssertEqual(Scheduling.daysFromToday(at("2026-10-10T08:00:00+02:00"), now: now, timeZone: berlin), 7)
    }

    // ---------------------------------------------------------------- Ablauf über zwei Kerne

    private struct Peer {
        let keys: KeyPair
        let core: Messenger
        var key: String { core.myKey }
    }

    private func peer(_ name: String) async throws -> Peer {
        let keys = KeyPair.generate()
        let core = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []).unmetered())
        await core.setProfileName(name)
        return Peer(keys: keys, core: core)
    }

    @discardableResult
    private func deliver(_ from: Peer, _ to: Peer) async throws -> Int {
        let pending = from.core.store.mailboxCandidates(recipient: to.key, now: Store.now())
        for e in pending {
            let opened = try EnvelopeCrypto.open(to.keys, try Envelope.decode(e.data))
            let arrival = EnvelopeArrival(envelopeId: e.id, via: .relay, fromSender: true, hops: 1, expiresAt: e.expiresAt, mailbox: false, ack: nil)
            try await to.core.envelopeOpened(sender: from.key, payload: opened.payload, arrival: arrival)
            await from.core.envelopeDelivered(e)
            from.core.store.deleteEnvelope(e.id)
        }
        return pending.count
    }

    /// Zeitpunkt in die Vergangenheit legen (planen geht nur für die Zukunft).
    private func makeDue(_ p: Peer, _ id: String) {
        guard var s = p.core.store.scheduledMessage(id) else { return XCTFail("geplant") }
        s.sendAt = Store.now() - 1
        p.core.store.saveScheduled(s)
    }

    func testScheduledTextWithMentionsAndMediaArriveInGroup() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        let group = try await alice.core.createGroup(name: "Team", members: [bob.key])
        try await deliver(alice, bob)
        let soon = Store.now() + 60_000

        // Ungültige Zeitpunkte nicht.
        let past = await alice.core.scheduleText("zu spät", to: group, at: Store.now() - 1)
        XCTAssertNil(past)

        // Text samt Erwähnung, außen Leerraum.
        let plannedText = await alice.core.scheduleText(" Hallo @Bob", mentions: [Mention(id: bob.key, start: 7, length: 4)], to: group, at: soon)
        let textId = try XCTUnwrap(plannedText)
        XCTAssertEqual(alice.core.store.scheduledMessage(textId)?.mentions, [Mention(id: bob.key, start: 6, length: 4)])

        // Album aus zwei Fotos mit Bildunterschrift und Erwähnung, dazu eine Datei.
        let jpeg = Data([0xff, 0xd8, 0xff, 0xe0, 0, 16, 74, 70, 73, 70])
        let plannedMedia = try await alice.core.scheduleMedia([.photo(jpeg: jpeg, width: 4, height: 3, caption: "Für @Bob"),
                                                               .photo(jpeg: jpeg, width: 3, height: 4, caption: "")],
                                                              mentions: [[Mention(id: bob.key, start: 4, length: 4)], []], to: group, at: soon)
        let mediaId = try XCTUnwrap(plannedMedia)
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("doc-\(UUID().uuidString).pdf")
        try Data(repeating: 1, count: 2000).write(to: url)
        let plannedDoc = try await alice.core.scheduleMedia([.file(FileDraft(url: url, name: "Plan.pdf", mime: "application/pdf", caption: "Plan"))],
                                                            documents: true, to: group, at: soon)
        let docId = try XCTUnwrap(plannedDoc)
        // Die Quelle darf weg sein.
        try FileManager.default.removeItem(at: url)
        let planned = await alice.core.scheduled(chat: group)
        XCTAssertEqual(planned.count, 3)
        let thumb = await alice.core.scheduledThumbnail(planned.first { $0.id == mediaId }!)
        XCTAssertNotNil(thumb)

        // Bildunterschrift bis dahin ändern: die Erwähnung wandert mit.
        await alice.core.updateScheduled(mediaId, captions: ["Schön für @Bob", nil], at: soon)
        XCTAssertEqual(alice.core.store.scheduledMessage(mediaId)?.media?.parts.first?.mentions, [Mention(id: bob.key, start: 10, length: 4)])

        // Noch nicht fällig: nichts geht hinaus.
        await alice.core.sendDueScheduled()
        let stillPlanned = await alice.core.scheduled(chat: group)
        XCTAssertEqual(stillPlanned.count, 3)

        for id in [textId, mediaId, docId] { makeDue(alice, id) }
        // Zwei Durchläufe zugleich senden nichts doppelt.
        async let one: Void = alice.core.sendDueScheduled()
        async let two: Void = alice.core.sendDueScheduled()
        _ = await (one, two)
        let left = await alice.core.scheduled(chat: group)
        XCTAssertTrue(left.isEmpty)
        let mediaDir = await alice.core.scheduledDir(mediaId)
        XCTAssertFalse(FileManager.default.fileExists(atPath: mediaDir.path))
        try await deliver(alice, bob)

        let got = bob.core.store.messages(chat: group).filter { $0.kind != .system }
        XCTAssertEqual(got.count, 4)
        let text = try XCTUnwrap(got.first { $0.text == "Hallo @Bob" })
        XCTAssertEqual(text.mentions, [Mention(id: bob.key, start: 6, length: 4)])
        let photos = got.filter(\.hasImage).sorted { ($0.media?.album?.index ?? 0) < ($1.media?.album?.index ?? 0) }
        XCTAssertEqual(photos.count, 2)
        XCTAssertEqual(photos[0].text, "Schön für @Bob")
        XCTAssertEqual(photos[0].mentions, [Mention(id: bob.key, start: 10, length: 4)])
        XCTAssertEqual(photos[0].media?.album?.id, photos[1].media?.album?.id)
        let doc = try XCTUnwrap(got.first { $0.media?.file != nil })
        XCTAssertEqual(doc.media?.file?.name, "Plan.pdf")
        XCTAssertEqual(doc.text, "Plan")
    }

    func testFailedMediaStopsAfterTwoAttemptsAndCanBeSentNow() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        // Zu groß für den Umschlag: das Foto scheitert bei jedem Versuch.
        let big = Data(repeating: 0xAB, count: 900 * 1024)
        let planned = try await alice.core.scheduleMedia([.photo(jpeg: big, width: 10, height: 10, caption: "")], to: bob.key, at: Store.now() + 60_000)
        let id = try XCTUnwrap(planned)
        makeDue(alice, id)
        await alice.core.sendDueScheduled()
        await alice.core.sendDueScheduled()
        await alice.core.sendDueScheduled()
        let row = try XCTUnwrap(alice.core.store.scheduledMessage(id))
        XCTAssertEqual(row.media?.attempts, ScheduledMedia.maxAttempts)
        // Löschen nimmt die Kopien mit.
        await alice.core.cancelScheduled(id)
        XCTAssertNil(alice.core.store.scheduledMessage(id))
        let dir = await alice.core.scheduledDir(id)
        XCTAssertFalse(FileManager.default.fileExists(atPath: dir.path))
    }
}
