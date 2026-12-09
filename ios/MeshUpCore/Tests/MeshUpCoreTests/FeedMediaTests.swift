import Foundation
import XCTest
@testable import MeshUpCore

/// Videos, GIFs und Fotos in hoher Qualität im Feed: Regeln (portiert aus FeedExtrasTest.kt der App), Anmelden der Dateien beim
/// Empfänger, Teilen erst mit ganz geladenen Dateien, Aufräumen – über mehrere Kerne (die Blöcke selbst reisen P2P, das prüft
/// MediaMessengerTests; hier wird „ganz geladen“ nachgestellt).
final class FeedMediaTests: XCTestCase {
    private func offer(_ seed: UInt8, mime: String = "image/jpeg", size: Int64 = 300_000) -> FileOffer {
        FileOffer(fileId: Data(repeating: seed, count: 16), name: "Feed_\(seed).jpg", mime: mime, size: size, chunkSize: 256 * 1024,
                  key: Data(repeating: seed &+ 1, count: 32), hashes: Data(repeating: seed &+ 2, count: 64))
    }

    func testOnePhotoFilePerPhoto() {
        XCTAssertTrue(FeedRules.photoOffersFit([offer(1), offer(2)], images: 2))
        // Nicht genau eins je Foto, kein Bild, zu groß, zweimal dieselbe Datei: dann bleiben die Fotos im Umschlag alles.
        XCTAssertFalse(FeedRules.photoOffersFit([], images: 0))
        XCTAssertFalse(FeedRules.photoOffersFit([offer(1)], images: 2))
        XCTAssertFalse(FeedRules.photoOffersFit([offer(1), offer(2)], images: 1))
        XCTAssertFalse(FeedRules.photoOffersFit([offer(1, mime: "video/mp4")], images: 1))
        XCTAssertFalse(FeedRules.photoOffersFit([offer(1, size: FeedRules.maxPhotoFileBytes + 1)], images: 1))
        XCTAssertFalse(FeedRules.photoOffersFit([offer(1, size: 0)], images: 1))
        XCTAssertFalse(FeedRules.photoOffersFit([offer(1), offer(1)], images: 2))
        XCTAssertFalse(FeedRules.photoOffersFit((0..<5).map { offer(UInt8($0)) }, images: 5))
        // Vier Vorschauen passen bequem in einen Umschlag.
        XCTAssertLessThan(FeedRules.previewLimit * FeedRules.maxImages, FeedRules.imageBudget)
    }

    func testVideosAndGifs() {
        XCTAssertTrue(FeedRules.isVideoOffer(offer(1, mime: "video/mp4")))
        XCTAssertTrue(FeedRules.isVideoOffer(offer(1, mime: "image/gif")))
        var clip = offer(1, mime: "video/mp4")
        clip.gif = true
        XCTAssertTrue(FeedRules.isGif(clip))
        XCTAssertTrue(FeedRules.isGif(offer(1, mime: "image/gif")))
        XCTAssertFalse(FeedRules.isGif(offer(1, mime: "video/mp4")))
        XCTAssertFalse(FeedRules.isVideoOffer(offer(1)))
        XCTAssertFalse(FeedRules.isVideoOffer(offer(1, mime: "application/pdf")))
    }

    func testPhotoFilesAreSigned() throws {
        let anna = KeyPair.generate()
        let key = anna.publicKey.hex
        let images = [Data([1, 2, 3])]
        func message(_ photos: [FileOffer]) -> Data {
            FeedAuth.message(author: key, id: "p1", sentAt: 1_800_000_000_000, text: "Hallo", images: images, file: nil, reply: nil, quote: nil, photos: photos)
        }
        let auth = try FeedAuth.sign(author: key, message: message([offer(1), offer(2)]), keys: anna)
        XCTAssertTrue(FeedAuth.verify(author: key, auth: auth, message: message([offer(1), offer(2)])))
        // Weglassen, eine andere Datei, eine andere Reihenfolge: bricht die Signatur. Name und Maße sind nicht signiert.
        XCTAssertFalse(FeedAuth.verify(author: key, auth: auth, message: message([])))
        XCTAssertFalse(FeedAuth.verify(author: key, auth: auth, message: message([offer(1), offer(3)])))
        XCTAssertFalse(FeedAuth.verify(author: key, auth: auth, message: message([offer(2), offer(1)])))
        var renamed = offer(1)
        renamed.name = "anders.jpg"
        renamed.width = 9
        XCTAssertTrue(FeedAuth.verify(author: key, auth: auth, message: message([renamed, offer(2)])))
    }

    // ---------------------------------------------------------------- Über mehrere Kerne

    private func tempFile(_ bytes: Int, ext: String) throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("feed-test-\(UUID().uuidString).\(ext)")
        try Crypto.randomBytes(bytes).write(to: url)
        return url
    }

    /// „Ganz geladen“ nachstellen: die Datei des Absenders beim Empfänger ablegen und als vollständig markieren.
    private func complete(_ fileId: String, from: SocialPeer, at: SocialPeer) async throws {
        let sourceValue = await from.core.feedFileURL(fileId)
        let source = try XCTUnwrap(sourceValue)
        let row = try XCTUnwrap(at.core.store.file(fileId))
        let files = await at.core.files
        let target = files.plainURL(fileId: fileId, name: row.name)
        try FileManager.default.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
        try FileManager.default.copyItem(at: source, to: target)
        at.core.store.updateFileHave(fileId, have: ChunkBits.full(row.chunkCount).packed, count: row.chunkCount, complete: true)
        await files.forget(fileId)
    }

    func testVideoIsOfferedRegisteredAndBoostedWhenComplete() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna"), ben = try await SocialPeer.make("Ben")
        await SocialPeer.befriend([me, anna, ben])
        await anna.core.follow(me.key)
        await ben.core.follow(anna.key)
        try await SocialNet.settle([me, anna, ben])

        // Video posten: Manifest mit Vorschaubild, Maßen und Dauer am Beitrag; die Datei liefert dieses Gerät.
        let url = try tempFile(150_000, ext: "mp4")
        let draft = FileDraft(url: url, name: "clip.mp4", mime: "video/mp4", thumbnail: Data([0xFF, 0xD8, 9, 0xFF, 0xD9]), width: 640, height: 360,
                              durationMs: 12_000)
        let id = try await me.core.postVideoToFeed(text: "Seht mal", video: draft)
        let mineValue = await me.core.feedItem(FeedRef(author: me.key, id: id))
        let mine = try XCTUnwrap(mineValue)
        let fileId = try XCTUnwrap(mine.videoFile)
        XCTAssertEqual(mine.video?.durationMs, 12_000)
        XCTAssertFalse(mine.gif)
        let own = await me.core.feedFileProgress(fileId)
        XCTAssertEqual(own?.complete, true)
        XCTAssertEqual(own?.own, true)

        // Anna bekommt den Beitrag: Datei angemeldet (klein: lädt von selbst), Vorschaubild und Dauer wie gesendet.
        try await SocialNet.settle([me, anna, ben])
        let atAnnaValue = await anna.core.feedItem(FeedRef(author: me.key, id: id))
        let atAnna = try XCTUnwrap(atAnnaValue)
        XCTAssertEqual(atAnna.videoFile, fileId)
        XCTAssertEqual(atAnna.video?.width, 640)
        XCTAssertEqual(atAnna.video?.thumbnail, Data([0xFF, 0xD8, 9, 0xFF, 0xD9]))
        XCTAssertTrue(atAnna.canBoost)
        let loading = await anna.core.feedFileProgress(fileId)
        XCTAssertEqual(loading?.wanted, true)
        XCTAssertEqual(loading?.complete, false)
        XCTAssertEqual(anna.core.store.file(fileId)?.chat, me.key, "Die Blöcke holt Anna bei mir")
        // Aufräumen im Chat lässt Feed-Dateien in Ruhe.
        await anna.core.cleanupMedia()
        XCTAssertNotNil(anna.core.store.file(fileId))

        // Teilen erst, wenn das Video hier ganz liegt.
        let early = await anna.core.boostInFeed(FeedRef(author: me.key, id: id))
        XCTAssertNil(early)
        try await complete(fileId, from: me, at: anna)
        let boostedValue = await anna.core.boostInFeed(FeedRef(author: me.key, id: id))
        let boosted = try XCTUnwrap(boostedValue)
        try await SocialNet.settle([me, anna, ben])
        let atBenValue = await ben.core.feedItem(FeedRef(author: anna.key, id: boosted))
        let atBen = try XCTUnwrap(atBenValue)
        XCTAssertEqual(atBen.boost?.author, me.key)
        XCTAssertEqual(atBen.videoFile, fileId)
        XCTAssertEqual(ben.core.store.file(fileId)?.chat, anna.key, "Wer teilt, hält das Video bereit")

        // Gelöscht: Die Datei geht mit dem letzten Beitrag, der sie zeigt.
        await me.core.deleteFeedPost(id)
        try await SocialNet.settle([me, anna, ben])
        XCTAssertTrue(me.core.store.orphanedFeedFiles(before: Int64.max).contains(fileId))
        XCTAssertFalse(anna.core.store.orphanedFeedFiles(before: Int64.max).contains(fileId), "Annas geteiltes Abbild zeigt es noch")
        XCTAssertFalse(me.core.store.orphanedFeedFiles(before: Store.now() - Messenger.feedFileGraceMs).contains(fileId), "Schonfrist")
        await me.core.releaseFeedFiles([fileId])
        let gone = await me.core.feedFileProgress(fileId)
        XCTAssertNil(gone)
    }

    func testHighQualityPhotosTravelAsFiles() async throws {
        let me = try await SocialPeer.make("Ich"), anna = try await SocialPeer.make("Anna")
        await SocialPeer.befriend([me, anna])
        await anna.core.follow(me.key)
        try await SocialNet.settle([me, anna])
        let previews = [(data: Data(repeating: 1, count: 2_000), width: 64, height: 48), (data: Data(repeating: 2, count: 2_000), width: 48, height: 64)]
        let drafts = try [FileDraft(url: tempFile(90_000, ext: "jpg"), name: "a.jpg", mime: "image/jpeg", width: 2560, height: 1920),
                          FileDraft(url: tempFile(80_000, ext: "jpg"), name: "b.jpg", mime: "image/jpeg", width: 1920, height: 2560)]
        // Zu große Vorschau: nicht gesendet.
        do {
            _ = try await me.core.postToFeed(text: nil, images: [(Data(count: FeedRules.previewLimit + 1), 1, 1)], photos: [drafts[0]])
            XCTFail("Vorschau zu groß")
        } catch {}
        let id = try await me.core.postToFeed(text: "Urlaub", images: previews, photos: drafts)
        let mineValue = await me.core.feedItem(FeedRef(author: me.key, id: id))
        let mine = try XCTUnwrap(mineValue)
        XCTAssertEqual(mine.photoFiles.count, 2)
        XCTAssertEqual(mine.imageCount, 2)
        try await SocialNet.settle([me, anna])
        let atAnnaValue = await anna.core.feedItem(FeedRef(author: me.key, id: id))
        let atAnna = try XCTUnwrap(atAnnaValue)
        XCTAssertEqual(atAnna.photoFiles, mine.photoFiles)
        XCTAssertEqual(atAnna.imageCount, 2)
        XCTAssertTrue(atAnna.signed)
        for f in atAnna.photoFiles {
            let p = await anna.core.feedFileProgress(f)
            XCTAssertEqual(p?.wanted, true, "Fotos laden von selbst")
            XCTAssertEqual(anna.core.store.file(f)?.mime, "image/jpeg")
        }
        let early = await anna.core.boostInFeed(FeedRef(author: me.key, id: id))
        XCTAssertNil(early, "Teilen erst mit ganz geladenen Fotos")
    }
}
