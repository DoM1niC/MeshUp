import XCTest
@testable import MeshUpCore

/// Medien Byte für Byte wie kotlinx: jede Nachricht aus Vectors/kotlin-media.json (IosMediaVectorsTest.kt) und die Medien aus
/// relay/test/vectors/kotlin.json (GatewayVectorsTest.kt) lesen und wieder schreiben – dieselben Bytes; einige auch von Grund
/// auf in Swift gebaut.
final class MediaVectorTests: XCTestCase {
    private let t0: Int64 = 1_791_090_200_000

    private func ramp(_ n: Int, _ step: Int = 37) -> Data { Data((0..<n).map { UInt8(truncatingIfNeeded: $0 * step) }) }

    private func offer(_ name: String, _ mime: String, size: Int64 = 3_158_073, chunkSize: Int = 262_144, hashes: Data? = nil, thumbnail: Data? = nil,
                       width: Int = 0, height: Int = 0, durationMs: Int = 0, videoNote: Bool = false, gif: Bool = false) -> FileOffer {
        FileOffer(fileId: ramp(16, 7), name: name, mime: mime, size: size, chunkSize: chunkSize, key: ramp(32, 11), hashes: hashes ?? ramp(13 * 32, 11),
                  thumbnail: thumbnail, width: width, height: height, durationMs: durationMs, videoNote: videoNote, gif: gif)
    }

    private func payloads() throws -> [String: Data] {
        var out = [String: Data]()
        for v in try Repo.mediaVectors.list("payloads") { out[v.str("name")] = hex(v.str("hex")) }
        return out
    }

    /// Lesen und wieder schreiben ergibt dieselben Bytes; nichts davon gilt als „nicht unterstützt“.
    private func assertRoundTrip(_ bytes: Data, _ name: String, file: StaticString = #filePath, line: UInt = #line) throws {
        let decoded = try Payload.decode(bytes)
        XCTAssertEqual(try decoded.encode().hex, bytes.hex, "\(name): wieder geschrieben", file: file, line: line)
        if case .message(let m) = decoded { XCTAssertEqual(m.unsupported, [], name, file: file, line: line) }
    }

    func testEveryMediaVectorRoundTrips() throws {
        for (name, bytes) in try payloads() { try assertRoundTrip(bytes, name) }
    }

    func testMediaPayloadsBuiltInSwift() throws {
        let all = try payloads()
        func check(_ name: String, _ payload: Payload) throws {
            XCTAssertEqual(try payload.encode().hex, try XCTUnwrap(all[name], name).hex, "\(name): schreiben")
            XCTAssertEqual(try Payload.decode(XCTUnwrap(all[name])), payload, "\(name): lesen")
        }
        let ogg = Data("OggS".utf8) + ramp(60, 29)
        let wave = ramp(64, 4)
        let jpeg = Data([0xff, 0xd8, 0xff, 0xe0, 0, 16, 74, 70, 73, 70])
        let album = "5f0c2a9e-7d4b-41e3-a8c6-b0d2e9f17a35"

        var voice = MessagePayload(id: "v1", sentAt: t0, text: nil)
        voice.audio = ogg
        voice.audioDurationMs = 3006
        voice.waveform = wave
        try check("msg-voice", .message(voice))

        var voiceFile = MessagePayload(id: "v4", sentAt: t0 + 3, text: nil)
        voiceFile.audioDurationMs = 245_000
        voiceFile.waveform = wave
        voiceFile.file = offer("Sprachnachricht_20261010_1600.ogg", "audio/ogg", size: 512_000, hashes: ramp(64, 11), durationMs: 245_000)
        try check("msg-voice-file", .message(voiceFile))

        var radio = MessagePayload(id: "v3", sentAt: t0 + 2, text: nil)
        radio.audio = ogg
        radio.audioDurationMs = 1500
        radio.waveform = wave
        radio.radio = true
        try check("msg-voice-radio", .message(radio))

        var video = MessagePayload(id: "f4", sentAt: t0 + 7, text: "Urlaub")
        video.file = offer("video.mp4", "video/mp4", thumbnail: jpeg, width: 1280, height: 720, durationMs: 61_000)
        try check("msg-video", .message(video))

        var note = MessagePayload(id: "f5", sentAt: t0 + 8, text: nil)
        note.file = offer("videonotiz.mp4", "video/mp4", thumbnail: jpeg, width: 480, height: 480, durationMs: 12_345, videoNote: true)
        try check("msg-video-note", .message(note))

        var gif = MessagePayload(id: "f6", sentAt: t0 + 9, text: nil)
        gif.file = offer("gif.mp4", "video/mp4", thumbnail: jpeg, width: 320, height: 240, durationMs: 2_000, gif: true)
        try check("msg-gif", .message(gif))

        var empty = MessagePayload(id: "f2", sentAt: t0 + 5, text: nil)
        empty.file = offer("a.bin", "application/octet-stream", size: 1, hashes: Data())
        try check("msg-file-empty-hashes", .message(empty))

        var big = MessagePayload(id: "f3", sentAt: t0 + 6, text: nil)
        big.file = offer("film.mkv", "video/x-matroska", size: 2 * 1024 * 1024 * 1024, chunkSize: 524_288, hashes: ramp(32, 3))
        try check("msg-file-big", .message(big))

        var first = MessagePayload(id: "a1", sentAt: t0 + 11, text: "Erstes", replyTo: "m-1")
        first.image = jpeg
        first.imageWidth = 640
        first.imageHeight = 480
        first.album = AlbumInfo(id: album, index: 0, count: 3, videos: 1)
        try check("msg-album-first", .message(first))

        var index0 = MessagePayload(id: "a4", sentAt: t0 + 14, text: nil)
        index0.image = jpeg
        index0.album = AlbumInfo(id: album, index: 0)
        try check("msg-album-index0", .message(index0))

        var once = MessagePayload(id: "o1", sentAt: t0 + 15, text: "📷 Foto zum einmaligen Ansehen – zum Öffnen MeshUp aktualisieren.")
        once.viewOnce = ViewOnceMedia(image: jpeg, width: 1200, height: 1600)
        try check("msg-viewonce-photo", .message(once))

        var onceVideo = MessagePayload(id: "o3", sentAt: t0 + 17, text: "🎬 Video zum einmaligen Ansehen – zum Öffnen MeshUp aktualisieren.")
        onceVideo.viewOnce = ViewOnceMedia(file: offer("video.mp4", "video/mp4", width: 1080, height: 1920, durationMs: 9_000))
        try check("msg-viewonce-video", .message(onceVideo))

        try check("opened", .media(.opened(ids: ["o1", "o2"], at: t0 + 19)))

        var location = MessagePayload(id: "l1", sentAt: t0 + 20, text: nil)
        location.location = LocationInfo(lat: 51.0504, lon: 13.7373, accuracy: 12.5)
        try check("msg-location", .message(location))

        var live = MessagePayload(id: "l3", sentAt: t0 + 22, text: nil)
        live.location = LocationInfo(lat: 52.52, lon: 13.405, accuracy: 4.5, liveUntil: t0 + 22 + 900_000, requestId: "r1")
        try check("msg-live", .message(live))

        try check("loc", .media(.locationUpdate(LocationUpdate(messageId: "l3", lat: 52.5201, lon: 13.4051, accuracy: 8, at: t0 + 60_000, liveUntil: t0 + 22 + 900_000))))
        try check("loc-noaccuracy", .media(.locationUpdate(LocationUpdate(messageId: "l3", lat: 52.5202, lon: 13.4052, at: t0 + 120_000, liveUntil: t0 + 22 + 900_000))))
        try check("loc-end", .media(.locationUpdate(LocationUpdate(messageId: "l3", lat: 52.5202, lon: 13.4052, accuracy: 3, at: t0 + 180_000, liveUntil: t0 + 180_000))))

        var request = MessagePayload(id: "r1", sentAt: t0 + 23, text: "📍 Bitte teile deinen Live-Standort mit mir (Anhang → Standort → Live-Standort teilen).")
        request.locationRequest = LocationRequestInfo(until: t0 + 23 + 86_400_000)
        try check("msg-location-request", .message(request))
        try check("loc-answer", .media(.locationAnswer(requestId: "r1", answer: MediaPayload.declined, at: t0 + 24)))

        var sticker = MessagePayload(id: "s2", sentAt: t0 + 28, text: nil)
        sticker.file = offer("sticker.webp", "image/webp", size: 300_000, hashes: ramp(32, 3), thumbnail: jpeg)
        sticker.sticker = StickerInfo(emoji: "🎉", animated: true)
        try check("msg-sticker-file", .message(sticker))
    }

    func testStickerPackFileAndTypingRecording() throws {
        let classes = try Repo.mediaVectors.list("classes")
        func bytes(_ name: String) throws -> Data { hex(try XCTUnwrap(classes.first { $0.str("name") == name }, name).str("hex")) }
        let pack = try StickerPackFile.decode(bytes("sticker-pack-file"))
        XCTAssertEqual(pack.name, "Meine Sticker")
        XCTAssertEqual(pack.stickers.count, 2)
        XCTAssertEqual(pack.stickers[1].deflated, true)
        XCTAssertEqual(pack.stickers[1].still, ramp(6, 9))
        XCTAssertEqual(pack.encode(), try bytes("sticker-pack-file"))
        let preview = try StickerPackFile.decode(bytes("sticker-pack-preview"))
        XCTAssertTrue(preview.preview)
        XCTAssertEqual(preview.count, 40)
        XCTAssertEqual(preview.encode(), try bytes("sticker-pack-preview"))
        // Im Umschlag steckt dieselbe Paketdatei als echter Byte-String.
        guard case .message(let m) = try Payload.decode(XCTUnwrap(payloads()["msg-sticker-pack"])) else { return XCTFail() }
        XCTAssertEqual(m.stickerPack?.data, try bytes("sticker-pack-file"))
        XCTAssertEqual(TypingSignal(typing: true, recording: true).encode(), try bytes("typing-recording"))
    }

    /// Die Medien aus GatewayVectorsTest.kt: Nachrichten direkt bzw. als innerer Inhalt (net-ev/net-send) – lesen und schreiben.
    func testKotlinGatewayMediaVectorsRoundTrip() throws {
        let all = try Repo.kotlinVectors.list("payloads")
        func vector(_ name: String) throws -> [String: Any] { try XCTUnwrap(all.first { $0.str("name") == name }, name) }
        for name in ["msg-full", "msg-net-location", "msg-net-live", "msg-net-vcard", "msg-net-ics", "msg-net-album", "msg-sticker",
                     "msg-net-sticker-lottie", "msg-net-emojis"] {
            try assertRoundTrip(hex(try vector(name).str("hex")), name)
        }
        for name in ["net-ev-voice", "net-ev-video-offer", "net-send-photo", "net-send-album-photo", "net-send-sticker", "net-ev", "net-send"] {
            let json = try XCTUnwrap(try vector(name)["json"] as? [String: Any], name)
            let inner = try XCTUnwrap(json["inner"] as? [Int], name)
            try assertRoundTrip(Data(inner.map { UInt8(truncatingIfNeeded: $0) }), "\(name).inner")
        }
        // Einzelne Werte stimmen.
        guard case .message(let full) = try Payload.decode(hex(try vector("msg-full").str("hex"))) else { return XCTFail() }
        XCTAssertEqual(full.audioDurationMs, 3006)
        XCTAssertEqual(full.waveform, Data([0, 64, 0xff]))
        XCTAssertEqual(full.location, LocationInfo(lat: 52.5200066, lon: 13.404954, accuracy: 4.5))
        guard case .message(let album) = try Payload.decode(hex(try vector("msg-net-album").str("hex"))) else { return XCTFail() }
        XCTAssertEqual(album.album, AlbumInfo(id: "5f0c2a9e7d4b41e3a8c6b0d2e9f17a35", index: 1, count: 2))
        XCTAssertEqual(album.file?.fileId.count, 16)
        XCTAssertEqual(album.file?.hashes, Data())
        XCTAssertEqual(album.file?.durationMs, 61_000)
        let voiceJson = try XCTUnwrap(try vector("net-ev-voice")["json"] as? [String: Any])
        guard case .message(let voice) = try Payload.decode(Data((voiceJson["inner"] as! [Int]).map { UInt8(truncatingIfNeeded: $0) })) else { return XCTFail() }
        XCTAssertEqual(voice.audio?.prefix(4), Data("OggS".utf8))
        XCTAssertEqual(voice.audioDurationMs, 3006)
        XCTAssertEqual(voice.waveform?.count, 64)
        guard case .message(let lottie) = try Payload.decode(hex(try vector("msg-net-sticker-lottie").str("hex"))) else { return XCTFail() }
        XCTAssertEqual(lottie.sticker?.lottie, true)
        XCTAssertEqual(lottie.file?.mime, "application/x-lottie+json")
    }

    /// Feldarten, die kotlinx sonst zum Werfen brächten: Datei-ID und Schlüssel als Zahlenliste, Paketdatei als Byte-String,
    /// Genauigkeit als Float (0xFA), Koordinaten als Double (0xFB).
    func testByteAndNumberEncodings() throws {
        var m = MessagePayload(id: "x", sentAt: 1, text: nil)
        m.file = FileOffer(fileId: Data([0x84] + [UInt8](repeating: 0, count: 15)), name: "n", mime: "m", size: 1, chunkSize: 65_536, key: Data(count: 32), hashes: Data())
        m.location = LocationInfo(lat: 1, lon: 2, accuracy: 12)
        m.stickerPack = StickerPackShare(data: Data([1, 2]))
        let hexString = try Payload.message(m).encode().hex
        XCTAssertTrue(hexString.contains("6666696c6549649f387b"), "fileId: 9f, dann −124 als 38 7b")
        XCTAssertTrue(hexString.contains("666861736865739fff"), "leere Prüfsummen als 9f ff")
        XCTAssertTrue(hexString.contains("686163637572616379fa41400000"), "accuracy 12.0 als fa 41400000")
        XCTAssertTrue(hexString.contains("636c6174fb3ff0000000000000"), "lat 1.0 als fb")
        XCTAssertTrue(hexString.contains("6464617461420102"), "Paketdatei als Byte-String 42 01 02")
    }
}
