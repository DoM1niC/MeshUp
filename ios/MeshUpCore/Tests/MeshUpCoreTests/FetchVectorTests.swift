import Foundation
import ImageIO
import UniformTypeIdentifiers
import XCTest
@testable import MeshUpCore

/// Nachladen in voller Größe gegen die App (IosFetchVectorsTest.kt → Vectors/kotlin-fetch.json): Grenzen, die Nachrichten von
/// MediaFetch und MediaServe Byte für Byte, welche Pfade als Foto bzw. Sprachnachricht in voller Größe gelten, media.json, und eine
/// Nachlade-Datei der App, die iOS öffnet und übernimmt (so, wie ein iOS-Zweitgerät sie von einem Android-Hauptgerät bekäme).
/// Umgekehrt schreibt [testIosFetchFileForAndroid] eine Nachlade-Datei des iOS-Cores, die der Kotlin-Test öffnet.
final class FetchVectorTests: XCTestCase {
    private var v: [String: Any] { get throws { try Repo.json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-fetch.json") } }

    private func fill(_ n: Int, _ b: UInt8) -> Data { Data(repeating: b, count: n) }

    private func tempDir() throws -> URL {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("fetch-vectors-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: d) }
        return d
    }

    func testLimits() throws {
        let v = try v
        XCTAssertEqual(PairProtocol.fetchMax, Int(v.int("fetchMax")))
        XCTAssertEqual(UnavailableMedia.retryMs, v.int("retryMs"))
        XCTAssertEqual(UnavailableMedia.maxEntries, Int(v.int("maxEntries")))
        XCTAssertEqual(Messenger.androidPreviewSuffix, v.str("previewSuffix"))
        XCTAssertEqual(PairContent.full.wire, Int(v.int("full")))
    }

    func testMessagesByteForByte() throws {
        let v = try v
        let fetch: PairMessage = {
            var m = PairMessage(PairProtocol.Kind.fetch)
            m.ids = (1...PairProtocol.fetchMax).map { "m\($0)" }
            return m
        }()
        let ours: [String: PairMessage] = [
            "fetch-max": fetch,
            "offer-fetch": PairMessage(PairProtocol.Kind.offer, size: 1_234_567, sid: fill(16, 4), at: 1_791_727_402_000,
                                       block: PairProtocol.blockSize(1_234_567), hashes: fill(64, 5), media: PairContent.full.wire),
            "accept-fetch": PairMessage(PairProtocol.Kind.accept, size: 0),
            "done": PairMessage(PairProtocol.Kind.done),
            "cancel-relay-only": PairMessage.cancel(PairProtocol.Reason.relayOnly),
            "cancel-failed": PairMessage.cancel(PairProtocol.Reason.failed),
            "cancel-cancelled": PairMessage.cancel(PairProtocol.Reason.cancelled),
        ]
        let theirs = v.list("messages")
        XCTAssertEqual(Set(theirs.map { $0.str("name") }), Set(ours.keys))
        for m in theirs {
            let name = m.str("name")
            let bytes = hex(m.str("hex"))
            XCTAssertEqual(PairProtocol.encode(try XCTUnwrap(ours[name])).hex, m.str("hex"), name)
            let decoded = try XCTUnwrap(PairProtocol.decode(bytes), name)
            XCTAssertEqual(PairProtocol.encode(decoded), bytes, name)
        }
        // Das Hauptgerät nimmt aus FETCH höchstens FETCH_MAX IDs, das Zweitgerät liest OFFER als Datei in voller Größe.
        let request = try XCTUnwrap(PairProtocol.decode(hex(try XCTUnwrap(theirs.first { $0.str("name") == "fetch-max" }).str("hex"))))
        XCTAssertEqual(MediaServe.requested(request), fetch.ids)
        var more = request
        more.ids = (request.ids ?? []) + ["m1", "zu viel"]
        XCTAssertEqual(MediaServe.requested(more).count, PairProtocol.fetchMax)
        let offer = try XCTUnwrap(PairOffer.of(try XCTUnwrap(PairProtocol.decode(hex(try XCTUnwrap(theirs.first { $0.str("name") == "offer-fetch" }).str("hex"))))))
        XCTAssertEqual(offer.size, 1_234_567)
        XCTAssertEqual(offer.media, PairContent.full.wire)
    }

    func testFullSizeEntries() throws {
        for c in try v.list("entries") {
            let entry = PairingMedia.fullMediaEntry(id: c.str("id"), kind: Int(c.int("kind")), relative: c.str("relative"))
            XCTAssertEqual(entry?.entry, c["entry"] as? String, c.str("relative"))
            if let entry { XCTAssertTrue(PairingMedia.readable(entry.entry), entry.entry) }
        }
        // Nie außerhalb der beiden Ordner und nie Schlüssel.
        for bad in ["keys/identity.key", "files/media/../x.jpg", "files/media//x.jpg", "files/stickers/x.webp", "media.json", "files/media"] {
            XCTAssertFalse(PairingMedia.readable(bad), bad)
        }
    }

    func testIndexReadsBothWays() throws {
        let v = try v
        let entries = try JSONDecoder().decode([PairingMedia.Entry].self, from: Data(v.str("index").utf8))
        XCTAssertEqual(entries, [PairingMedia.Entry(id: "m1", kind: GapRules.Kind.image, entry: "files/media/m1-ab12cd.jpg"),
                                 PairingMedia.Entry(id: "m2", kind: GapRules.Kind.voice, entry: "files/voice/m2-ef34ab.ogg")])
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.withoutEscapingSlashes]
        XCTAssertEqual(try JSONDecoder().decode([PairingMedia.Entry].self, from: try encoder.encode(entries)), entries)
    }

    /// Die Nachlade-Datei der App öffnet iOS mit dem Geräteschlüssel (readMedia) – mit einem anderen nicht.
    func testKotlinFileOpens() throws {
        let file = try v.dict("file")
        let dir = try tempDir()
        let url = dir.appendingPathComponent("in.meshup")
        try hex(file.str("file")).write(to: url)
        let read = try PairingMedia.read(url, privateKey: hex(file.str("devicePrivate")), into: dir.appendingPathComponent("out"))
        XCTAssertEqual(read.map(\.0.id), ["m1", "m2"])
        XCTAssertEqual(try Data(contentsOf: try XCTUnwrap(read.first?.1)), hex(file.str("photo")))
        XCTAssertEqual(try Data(contentsOf: try XCTUnwrap(read.last?.1)), hex(file.str("voice")))
        XCTAssertThrowsError(try PairingMedia.read(url, privateKey: fill(32, 0x77), into: dir.appendingPathComponent("other")))
    }

    /// iOS-Zweitgerät eines Android-Hauptgeräts: Die Datei der App ersetzt die Vorschau und gibt der Sprachnachricht ihren Ton –
    /// nur bei Nachrichten, die als fehlend gemerkt sind.
    func testKotlinFileAppliesToAnIosSecondary() throws {
        let file = try v.dict("file")
        let dir = try tempDir()
        let url = dir.appendingPathComponent("in.meshup")
        try hex(file.str("file")).write(to: url)
        let store = try Store(path: nil)
        let chat = KeyPair.generate().publicKey.hex
        let preview = try Self.jpeg(width: 8, height: 6)
        for id in ["m1", "m2"] {
            XCTAssertTrue(store.insert(ChatMessage(id: id, chat: chat, outgoing: false, kind: .text, text: "", sentAt: 1, receivedAt: 1,
                                                   status: .sent, read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false)))
        }
        store.setImage(chat: chat, id: "m1", data: preview, width: 40, height: 30)
        var media = MessageMedia()
        media.voice = MessageMedia.Voice(durationMs: 1200, waveform: Data([1, 2, 3]))
        store.setMedia(chat: chat, id: "m2", media)
        store.notePairMissing(chat: chat, id: "m1", kind: GapRules.Kind.image, at: 1)
        store.notePairMissing(chat: chat, id: "m2", kind: GapRules.Kind.voice, at: 1)

        let applied = try PairingMedia.apply(url, privateKey: hex(file.str("devicePrivate")), store: store)
        XCTAssertEqual(applied.map(\.id).sorted(), ["m1", "m2"])
        XCTAssertEqual(store.image(chat: chat, id: "m1"), hex(file.str("photo")))
        XCTAssertEqual(store.attachment(chat: chat, id: "m2", kind: "audio"), hex(file.str("voice")))
        XCTAssertEqual(store.pairMissingCount(), 0)
        // Ein zweites Mal ändert nichts (nichts fehlt mehr).
        store.setImage(chat: chat, id: "m1", data: preview, width: 40, height: 30)
        XCTAssertTrue(try PairingMedia.apply(url, privateKey: hex(file.str("devicePrivate")), store: store).isEmpty)
        XCTAssertEqual(store.image(chat: chat, id: "m1"), preview)
    }

    /// Schreibt Vectors/ios-fetch.json (MESHUP_WRITE_IOS_VECTORS=1): Nachlade-Datei des iOS-Cores (exportiert aus einem Store),
    /// die IosFetchVectorsTest.iosFetchFileOpensOnAndroid mit readMedia öffnet. Sonst prüft er die eingecheckte Datei mit dem Core.
    func testIosFetchFileForAndroid() throws {
        let url = Repo.root.appendingPathComponent("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/ios-fetch.json")
        let device = try KeyPair.fromPrivate(fill(32, 0x21))
        if ProcessInfo.processInfo.environment["MESHUP_WRITE_IOS_VECTORS"] == "1" {
            let store = try Store(path: nil)
            let chat = KeyPair.generate().publicKey.hex
            for id in ["p1", "v1", "t1"] {
                XCTAssertTrue(store.insert(ChatMessage(id: id, chat: chat, outgoing: true, kind: .text, text: "", sentAt: 1, receivedAt: 1,
                                                       status: .sent, read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false)))
            }
            let photo = try Self.jpeg(width: 40, height: 30)
            store.setImage(chat: chat, id: "p1", data: photo, width: 40, height: 30)
            var media = MessageMedia()
            media.voice = MessageMedia.Voice(durationMs: 800, waveform: Data([4, 5]))
            store.setMedia(chat: chat, id: "v1", media)
            let voice = Data((0..<3000).map { UInt8(truncatingIfNeeded: $0 * 7 + 3) })
            store.setAttachment(chat: chat, id: "v1", kind: "audio", voice)
            let target = try tempDir().appendingPathComponent("out.meshup")
            let count = try PairingMedia.export(store: store, device: device.publicKey, target: target, ids: ["p1", "v1", "t1", "unbekannt"]) { _ in false }
            XCTAssertEqual(count, 2)
            let json: [String: Any] = [
                "devicePrivate": device.privateKey.hex,
                "file": try Data(contentsOf: target).hex,
                "expected": ["p1": ["kind": GapRules.Kind.image, "bytes": photo.hex], "v1": ["kind": GapRules.Kind.voice, "bytes": voice.hex]],
            ]
            try JSONSerialization.data(withJSONObject: json, options: [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes]).write(to: url)
        }
        guard let data = try? Data(contentsOf: url) else { throw XCTSkip("Vectors/ios-fetch.json fehlt") }
        let o = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        let dir = try tempDir()
        let file = dir.appendingPathComponent("in.meshup")
        try hex(o.str("file")).write(to: file)
        // Erst das Verzeichnis, dann die Dateien ungepackt (wie writeMedia der App).
        let plain = try BackupFormat.open(data: hex(o.str("file"))).decrypt(privateKey: hex(o.str("devicePrivate")))
        let zip = ZipReader { try plain.read($0) }
        var names = [String]()
        while let e = try zip.next() { names.append(e.name) }
        XCTAssertEqual(names.first, PairingMedia.index)
        let read = try PairingMedia.read(file, privateKey: hex(o.str("devicePrivate")), into: dir.appendingPathComponent("out"))
        let expected = try XCTUnwrap(o["expected"] as? [String: [String: Any]])
        XCTAssertEqual(Set(read.map(\.0.id)), Set(expected.keys))
        for (entry, url) in read {
            let want = try XCTUnwrap(expected[entry.id])
            XCTAssertEqual(entry.kind, Int(want.int("kind")))
            XCTAssertEqual(try Data(contentsOf: url), hex(want.str("bytes")))
            XCTAssertNotNil(PairingMedia.fullMediaEntry(id: entry.id, kind: entry.kind, relative: String(entry.entry.dropFirst("files/".count))))
        }
    }

    static func jpeg(width: Int, height: Int) throws -> Data {
        let ctx = try XCTUnwrap(CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
                                          space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue))
        ctx.setFillColor(red: 0.2, green: 0.5, blue: 0.8, alpha: 1)
        ctx.fill(CGRect(x: 0, y: 0, width: width, height: height))
        let image = try XCTUnwrap(ctx.makeImage())
        let out = NSMutableData()
        let dest = try XCTUnwrap(CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil))
        CGImageDestinationAddImage(dest, image, [kCGImageDestinationLossyCompressionQuality: 0.9] as CFDictionary)
        XCTAssertTrue(CGImageDestinationFinalize(dest))
        return out as Data
    }
}
