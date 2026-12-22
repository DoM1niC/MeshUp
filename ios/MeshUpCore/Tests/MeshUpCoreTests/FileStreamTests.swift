import AVFoundation
import Foundation
import XCTest
@testable import MeshUpCore

/// Steht beim Absender vor der Dateiübertragung: merkt sich, was verlangt wird, hält Blöcke zurück, bremst oder verfälscht sie.
private actor Gate {
    let core: Messenger
    private(set) var asked = [Int]()
    private var allowed: Set<Int>?
    private var held = [(peer: String, id: Data, index: Int)]()
    private var corrupt: Set<Int>
    private let pace: UInt64
    private let block: Int

    /// [allowed] nil = alles; [corrupt]: diese Blöcke kommen beim ersten Mal falsch an.
    init(_ core: Messenger, allowed: Set<Int>? = nil, corrupt: Set<Int> = [], paceMs: UInt64 = 0, block: Int = 262_144) {
        self.core = core
        self.allowed = allowed
        self.corrupt = corrupt
        pace = paceMs * 1_000_000
        self.block = block
    }

    func install() async {
        await core.engine.setFileFrames { peer, type, body in await self.frame(peer, type, body) }
    }

    private func frame(_ peer: String, _ type: UInt8, _ body: Data) async {
        guard type == FrameType.fileRequest, let (id, indices) = FileFrames.unpackRequest(body) else {
            return await core.files.frame(from: peer, type: type, body: body)
        }
        for i in indices {
            asked.append(i)
            if corrupt.remove(i) != nil {
                _ = await core.engine.sendFrame(to: peer, FrameType.fileChunk, FileFrames.packChunk(id, index: i, Crypto.randomBytes(block + FileCrypto.tagSize)))
            } else if allowed?.contains(i) ?? true {
                if pace > 0 { try? await Task.sleep(nanoseconds: pace) }
                await serve(peer, id, i)
            } else {
                held.append((peer, id, i))
            }
        }
    }

    private func serve(_ peer: String, _ id: Data, _ index: Int) async {
        await core.files.frame(from: peer, type: FrameType.fileRequest, body: FileFrames.packRequest(id, [index]))
    }

    /// Ab jetzt alles liefern, Zurückgehaltenes sofort.
    func release() async {
        allowed = nil
        let waiting = held
        held = []
        for h in waiting { await serve(h.peer, h.id, h.index) }
    }
}

/// Zwei Kerne samt Datei, die Ada an Bob gibt. Je Test nacheinander benutzt.
private final class Rig: @unchecked Sendable {
    var a: Messenger
    var b: Messenger
    private(set) var links = [MemoryStream]()
    var folders = [URL]()

    static func core(metered: Bool = false, path: String? = nil, keys: KeyPair = KeyPair.generate()) throws -> Messenger {
        var config = MessengerConfiguration(databasePath: path, nodes: [])
        config.metered = metered
        return try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: config)
    }

    init() throws {
        a = try Rig.core()
        b = try Rig.core()
    }

    func stop() async {
        await a.stop()
        await b.stop()
        for f in folders { try? FileManager.default.removeItem(at: f) }
    }

    func link() async {
        let (x, y) = MemoryStream.pair()
        links = [x, y]
        let ea = await a.engine
        let eb = await b.engine
        async let one = ea.accept(stream: x, kind: .lan, initiator: true)
        async let two = eb.accept(stream: y, kind: .lan, initiator: false)
        _ = await (one, two)
    }

    func startLinked(_ gate: Gate) async {
        await a.start()
        await b.start()
        await gate.install()
        await link()
    }

    /// Datei bei Ada anmelden und bei Bob als Angebot übernehmen.
    func share(_ content: Data, name: String = "film.mp4", mime: String = "video/mp4", auto: Bool = true, hashes: Bool = true,
                       chat: String? = nil, messageId: String = "m1") async throws -> FileOffer {
        let source = FileManager.default.temporaryDirectory.appendingPathComponent("stream-\(UUID().uuidString)")
        try content.write(to: source)
        defer { try? FileManager.default.removeItem(at: source) }
        let files = await a.files
        let prepared = try files.prepareOutgoing(source: source, name: name, mime: mime)
        await files.registerOwn(prepared.row, chat: b.myKey, messageId: messageId)
        var offer = prepared.offer
        if !hashes { offer.hashes = Data() }
        let id = await b.files.registerIncoming(offer, chat: chat ?? a.myKey, messageId: messageId, autoDownload: auto, verifyByKey: !hashes)
        XCTAssertEqual(id, offer.idHex)
        return offer
    }

    func have(_ id: String) async -> Int { await b.files.progress(id)?.have ?? -1 }

    /// WAV mit Stille: 176400 Byte je Sekunde – 30 s sind 21 Blöcke.
    func wav(seconds: Int) -> Data {
        let rate = 44_100, n = seconds * rate * 4
        var d = Data()
        func u32(_ v: Int) { withUnsafeBytes(of: UInt32(v).littleEndian) { d.append(contentsOf: $0) } }
        func u16(_ v: Int) { withUnsafeBytes(of: UInt16(v).littleEndian) { d.append(contentsOf: $0) } }
        d.append(contentsOf: "RIFF".utf8); u32(36 + n)
        d.append(contentsOf: "WAVEfmt ".utf8); u32(16); u16(1); u16(2); u32(rate); u32(rate * 4); u16(4); u16(16)
        d.append(contentsOf: "data".utf8); u32(n)
        d.append(Data(count: n))
        return d
    }

    /// MOV mit Ton, das Inhaltsverzeichnis („moov“) steht wie bei AVAssetWriter üblich am Ende.
    func movie(seconds: Int) async throws -> Data {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("stream-\(UUID().uuidString).mov")
        defer { try? FileManager.default.removeItem(at: url) }
        let writer = try AVAssetWriter(outputURL: url, fileType: .mov)
        let input = AVAssetWriterInput(mediaType: .audio, outputSettings: [
            AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: 44_100, AVNumberOfChannelsKey: 2, AVLinearPCMBitDepthKey: 16,
            AVLinearPCMIsFloatKey: false, AVLinearPCMIsBigEndianKey: false, AVLinearPCMIsNonInterleaved: false,
        ])
        writer.add(input)
        writer.startWriting()
        writer.startSession(atSourceTime: .zero)
        var asbd = AudioStreamBasicDescription(mSampleRate: 44_100, mFormatID: kAudioFormatLinearPCM,
                                               mFormatFlags: kAudioFormatFlagIsSignedInteger | kAudioFormatFlagIsPacked, mBytesPerPacket: 4,
                                               mFramesPerPacket: 1, mBytesPerFrame: 4, mChannelsPerFrame: 2, mBitsPerChannel: 16, mReserved: 0)
        var format: CMAudioFormatDescription?
        CMAudioFormatDescriptionCreate(allocator: nil, asbd: &asbd, layoutSize: 0, layout: nil, magicCookieSize: 0, magicCookie: nil, extensions: nil,
                                       formatDescriptionOut: &format)
        for s in 0..<seconds {
            while !input.isReadyForMoreMediaData { try await Task.sleep(nanoseconds: 2_000_000) }
            var block: CMBlockBuffer?
            let n = 44_100 * 4
            CMBlockBufferCreateWithMemoryBlock(allocator: nil, memoryBlock: nil, blockLength: n, blockAllocator: nil, customBlockSource: nil,
                                               offsetToData: 0, dataLength: n, flags: kCMBlockBufferAssureMemoryNowFlag, blockBufferOut: &block)
            CMBlockBufferFillDataBytes(with: 0, blockBuffer: try XCTUnwrap(block), offsetIntoDestination: 0, dataLength: n)
            var sample: CMSampleBuffer?
            CMAudioSampleBufferCreateReadyWithPacketDescriptions(allocator: nil, dataBuffer: try XCTUnwrap(block), formatDescription: try XCTUnwrap(format),
                                                                 sampleCount: 44_100, presentationTimeStamp: CMTime(value: Int64(s) * 44_100, timescale: 44_100),
                                                                 packetDescriptions: nil, sampleBufferOut: &sample)
            XCTAssertTrue(input.append(try XCTUnwrap(sample)))
        }
        input.markAsFinished()
        await writer.finishWriting()
        return try Data(contentsOf: url)
    }
}

private func until(_ what: String, timeout: TimeInterval = 15, isolation: isolated (any Actor)? = #isolation, _ condition: () async -> Bool) async throws {
    let deadline = Date().addingTimeInterval(timeout)
    while Date() < deadline {
        if await condition() { return }
        try await Task.sleep(nanoseconds: 20_000_000)
    }
    XCTFail("Zeitüberschreitung: \(what)")
    throw CancellationError()
}

/// Abspielen, während die Datei noch lädt (P2PDataSource der App): zwei echte Kerne über einen Speicher-Strom, der Absender liefert
/// nur die Blöcke, die der Test freigibt. Geprüft wird das Lesen ([FileStream]) und mit dem echten AVPlayer (stumm) das Abspielen
/// ([FilePlayer]): Anfang vor dem Ende des Downloads, Inhaltsverzeichnis hinten, Vorspulen, Abbruch und Fortsetzen, falsche Blöcke.
final class FileStreamTests: XCTestCase {
    private var rig: Rig!

    override func setUp() async throws { rig = try Rig() }

    override func tearDown() async throws { await rig?.stop() }

    // ---------------------------------------------------------------- Planung

    func testPicksStartAtThePlayerAndWrapAround() {
        func picks(_ present: Set<Int>, heads: [Int], slots: Int = 4, pending: Set<Int> = [], missing: Set<Int> = []) -> [Int] {
            var have = ChunkBits(count: 10), offered = ChunkBits(count: 10)
            for i in 0..<10 {
                if present.contains(i) { have.set(i) }
                if !missing.contains(i) { offered.set(i) }
            }
            return FileTransfers.picks(have: have, offered: offered, count: 10, heads: heads, slots: slots) { pending.contains($0) }
        }
        XCTAssertEqual(picks([0, 1], heads: []), [2, 3, 4, 5], "ohne Player von vorn")
        XCTAssertEqual(picks([0, 1], heads: [7]), [7, 8, 9, 2], "ab der Abspielstelle, dann von vorn")
        XCTAssertEqual(picks([0, 1], heads: [6, 9]), [6, 9, 7, 8], "jede offene Anfrage bekommt zuerst ihren Block")
        XCTAssertEqual(picks([0, 1, 7], heads: [7], pending: [8]), [9, 2, 3, 4], "was unterwegs ist, nicht doppelt")
        XCTAssertEqual(picks([], heads: [3], missing: [3, 4]), [5, 6, 7, 8], "nur, was das Gerät hat")
        XCTAssertEqual(picks(Set(0..<10), heads: [3]), [])
        XCTAssertEqual(picks([0], heads: [9], slots: 1), [9])
    }

    // ---------------------------------------------------------------- Lesen

    func testReadsBlocksWhileTheRestIsStillMissing() async throws {
        let gate = Gate(rig.a, allowed: [0, 1])
        await rig.startLinked(gate)
        let content = Crypto.randomBytes(2_600_000)
        let offer = try await rig.share(content)
        let found = await rig.b.files.stream(offer.idHex)
        let stream = try XCTUnwrap(found)
        XCTAssertEqual(stream.size, 2_600_000)
        let read = UUID()
        let head = try await stream.read(at: 0, max: 1000, read: read)
        XCTAssertEqual(head, content.prefix(1000))
        let middle = try await stream.read(at: 262_100, max: 1_000_000, read: read)
        XCTAssertEqual(middle, content[262_100..<262_144], "höchstens bis zum Ende des Blocks")
        var progress = await rig.b.files.progress(offer.idHex)
        XCTAssertEqual(progress?.complete, false)
        let url = await rig.b.files.localURL(offer.idHex)
        XCTAssertNil(url, "als Datei erst, wenn sie ganz da ist")
        // Auf der Platte liegt bis dahin nichts Lesbares.
        let part = try await Data(contentsOf: rig.b.files.partURL(offer.idHex))
        XCTAssertNil(part.range(of: content.prefix(64)))

        let last = Task { try await stream.read(at: 2_599_000, max: 5000, read: UUID()) }
        try await until("letzter Block verlangt") { await gate.asked.contains(9) }
        try await Task.sleep(nanoseconds: 300_000_000)
        progress = await rig.b.files.progress(offer.idHex)
        XCTAssertEqual(progress?.have, 2)
        await gate.release()
        let tail = try await last.value
        XCTAssertEqual(tail, content.suffix(1000))
        try await until("fertig") { await rig.b.files.localURL(offer.idHex) != nil }
        // Derselbe Strom liest danach aus der fertigen Datei.
        var all = Data()
        while true {
            let d = try await stream.read(at: Int64(all.count), max: .max, read: read)
            if d.isEmpty { break }
            all.append(d)
        }
        XCTAssertEqual(all, content)
    }

    func testSeekingAheadIsAskedForFirst() async throws {
        let gate = Gate(rig.a, paceMs: 25)
        await rig.startLinked(gate)
        let content = Crypto.randomBytes(80 * 262_144)
        let offer = try await rig.share(content)
        let found = await rig.b.files.stream(offer.idHex)
        let stream = try XCTUnwrap(found)
        try await until("fängt an") { await rig.have(offer.idHex) >= 3 }
        let read = UUID()
        let there = try await stream.read(at: 60 * 262_144 + 5, max: 100, read: read)
        XCTAssertEqual(there, content[(60 * 262_144 + 5)..<(60 * 262_144 + 105)])
        let had = await rig.have(offer.idHex)
        XCTAssertLessThan(had, 50, "lange bevor alles davor da ist")
        await stream.end(read)
        // Danach geht es hinter der Stelle weiter, erst dann von vorn.
        try await until("fertig") { await rig.b.files.localURL(offer.idHex) != nil }
        let asked = await gate.asked
        let jump = try XCTUnwrap(asked.firstIndex(of: 60))
        XCTAssertLessThan(try XCTUnwrap(asked.firstIndex(of: 70)), try XCTUnwrap(asked.firstIndex(of: 40)))
        XCTAssertLessThan(jump, 40)
        let url = await rig.b.files.localURL(offer.idHex)
        XCTAssertEqual(try Data(contentsOf: XCTUnwrap(url)), content)
    }

    func testInterruptedTransferResumesWhereThePlayerWaits() async throws {
        let gate = Gate(rig.a, allowed: [0, 1, 2])
        await rig.startLinked(gate)
        let content = Crypto.randomBytes(9 * 262_144)
        let offer = try await rig.share(content)
        let found = await rig.b.files.stream(offer.idHex)
        let stream = try XCTUnwrap(found)
        let pending = Task { try await stream.read(at: 6 * 262_144, max: 50, read: UUID()) }
        try await until("drei Blöcke") { await rig.have(offer.idHex) == 3 }
        for l in rig.links { l.close() }
        try await until("getrennt") { await rig.b.files.progress(offer.idHex)?.sources == 0 }
        // Was da ist, lässt sich weiter lesen; der Rest wartet.
        let head = try await stream.read(at: 2 * 262_144, max: 50, read: UUID())
        XCTAssertEqual(head, content[(2 * 262_144)..<(2 * 262_144 + 50)])
        let still = await rig.have(offer.idHex)
        XCTAssertEqual(still, 3)
        await gate.release()
        await rig.link()
        let resumed = try await pending.value
        XCTAssertEqual(resumed, content[(6 * 262_144)..<(6 * 262_144 + 50)])
        try await until("fertig") { await rig.b.files.localURL(offer.idHex) != nil }
        let url = await rig.b.files.localURL(offer.idHex)
        XCTAssertEqual(try Data(contentsOf: XCTUnwrap(url)), content)
    }

    /// App neu gestartet: die schon geladenen Blöcke sind ohne Verbindung lesbar.
    func testReadsWhatWasLoadedBeforeARestart() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("stream-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        rig.folders.append(folder)
        let path = folder.appendingPathComponent("db.sqlite").path
        let keys = KeyPair.generate()
        rig.b = try Rig.core(path: path, keys: keys)
        await rig.startLinked(Gate(rig.a, allowed: [0, 1]))
        let content = Crypto.randomBytes(5 * 262_144)
        // Ohne Nachricht dazu räumte der Neustart die Datei als verwaist auf.
        var message = ChatMessage(id: "m1", chat: rig.a.myKey, outgoing: false, kind: .text, text: "", sentAt: 1, receivedAt: 1, status: .sent, read: true,
                                  replyTo: nil, expiresAt: 0, edited: false, deleted: false)
        let offer = try await rig.share(content)
        message.media = nil
        rig.b.store.insert(message)
        var media = MessageMedia()
        media.file = MessageMedia.FileRef(offer, thumbnail: false)
        rig.b.store.setMedia(chat: rig.a.myKey, id: "m1", media)
        try await until("zwei Blöcke") { await rig.have(offer.idHex) == 2 }
        await rig.b.stop()
        rig.b = try Rig.core(path: path, keys: keys)
        await rig.b.start()
        let found = await rig.b.mediaStream(of: message)
        let stream = try XCTUnwrap(found)
        let block = try await stream.read(at: 262_144, max: 100, read: UUID())
        XCTAssertEqual(block, content[262_144..<262_244])
    }

    func testCorruptedBlocksNeverReachThePlayer() async throws {
        // Mit Prüfsummen und – Angebot der eigenen Bridge – nur mit dem Schlüssel geprüft.
        for hashes in [true, false] {
            let gate = Gate(rig.a, corrupt: [0, 1, 3])
            if hashes { await rig.startLinked(gate) } else { await gate.install() }
            let content = Crypto.randomBytes(5 * 262_144)
            let offer = try await rig.share(content, hashes: hashes, messageId: hashes ? "m1" : "m2")
            let found = await rig.b.files.stream(offer.idHex)
            let stream = try XCTUnwrap(found)
            let read = UUID()
            for i in 0..<5 {
                let block = try await stream.read(at: Int64(i) * 262_144, max: 262_144, read: read)
                XCTAssertEqual(block, content[(i * 262_144)..<((i + 1) * 262_144)], "Block \(i), Prüfsummen \(hashes)")
            }
            let asked = await gate.asked
            for i in [0, 1, 3] { XCTAssertGreaterThanOrEqual(asked.filter { $0 == i }.count, 2, "verworfen und erneut verlangt: \(i)") }
        }
    }

    /// Nicht von selbst geladen (Mobilfunk): Abspielen ist der Tipp. Schließt der Player, lädt sie weiter.
    func testPlayingStartsTheDownload() async throws {
        let gate = Gate(rig.a)
        await rig.startLinked(gate)
        let content = Crypto.randomBytes(4 * 262_144)
        let offer = try await rig.share(content, auto: false)
        try await Task.sleep(nanoseconds: 400_000_000)
        var asked = await gate.asked
        XCTAssertEqual(asked, [])
        let found = await rig.b.files.stream(offer.idHex)
        let stream = try XCTUnwrap(found)
        asked = await gate.asked
        XCTAssertEqual(asked, [], "Öffnen allein lädt nichts")
        _ = try await stream.read(at: 3 * 262_144, max: 10, read: UUID())
        asked = await gate.asked
        XCTAssertEqual(asked.first, 3)
        XCTAssertEqual(rig.b.store.file(offer.idHex)?.wanted, true)
        await stream.close()
        try await until("lädt weiter") { await rig.b.files.localURL(offer.idHex) != nil }
    }

    func testDeletingEndsTheWait() async throws {
        await rig.startLinked(Gate(rig.a, allowed: []))
        let offer = try await rig.share(Crypto.randomBytes(3 * 262_144))
        let found = await rig.b.files.stream(offer.idHex)
        let stream = try XCTUnwrap(found)
        let pending = Task { try await stream.read(at: 0, max: 10, read: UUID()) }
        let cancelled = Task { try await stream.read(at: 0, max: 10, read: UUID()) }
        try await Task.sleep(nanoseconds: 300_000_000)
        cancelled.cancel()
        do {
            _ = try await cancelled.value
            XCTFail("abgebrochen")
        } catch { XCTAssertTrue(error is CancellationError) }
        await rig.b.files.delete(offer.idHex)
        do {
            _ = try await pending.value
            XCTFail("gelöscht")
        } catch { XCTAssertEqual(error as? FileStreamError, .gone) }
        let after = await rig.b.files.stream(offer.idHex)
        XCTAssertNil(after)
    }

    /// „Einmal ansehen“, Sprachnachrichten, Videonotizen und Gelöschtes gibt es nicht als Strom – auch nicht, wenn die Oberfläche eine
    /// veraltete oder veränderte Nachricht übergibt.
    func testOnlyPlainVideosAndMusicCanBeStreamed() async throws {
        func arrives(_ id: String, mime: String, _ change: (inout MessageMedia) -> Void = { _ in }) async throws -> ChatMessage {
            let offer = try await rig.share(Crypto.randomBytes(1000), mime: mime, auto: false, messageId: id)
            rig.b.store.insert(ChatMessage(id: id, chat: rig.a.myKey, outgoing: false, kind: .text, text: "", sentAt: 1, receivedAt: 1, status: .sent, read: true,
                                       replyTo: nil, expiresAt: 0, edited: false, deleted: false))
            var media = MessageMedia()
            media.file = MessageMedia.FileRef(offer, thumbnail: false)
            change(&media)
            rig.b.store.setMedia(chat: rig.a.myKey, id: id, media)
            return try XCTUnwrap(rig.b.store.message(id, chat: rig.a.myKey))
        }
        func streams(_ m: ChatMessage) async -> Bool { await rig.b.mediaStream(of: m) != nil }
        var ok = await streams(try await arrives("video", mime: "video/mp4"))
        XCTAssertTrue(ok)
        ok = await streams(try await arrives("musik", mime: "audio/mpeg"))
        XCTAssertTrue(ok)
        ok = await streams(try await arrives("pdf", mime: "application/pdf"))
        XCTAssertFalse(ok)
        ok = await streams(try await arrives("notiz", mime: "video/mp4") { $0.file?.videoNote = true })
        XCTAssertFalse(ok)
        ok = await streams(try await arrives("sprache", mime: "audio/ogg") { $0.voice = .init(durationMs: 1000, waveform: Data()) })
        XCTAssertFalse(ok)
        var once = try await arrives("einmal", mime: "video/mp4") { $0.viewOnce = .init(kind: .video, width: 1, height: 1, durationMs: 1) }
        ok = await streams(once)
        XCTAssertFalse(ok)
        once.media?.viewOnce = nil
        ok = await streams(once)
        XCTAssertFalse(ok, "es zählt die gespeicherte Nachricht")
    }

    // ---------------------------------------------------------------- Player

    @MainActor
    func testPlayerStartsBeforeTheFileIsCompleteAndWaitsForTheRest() async throws {
        let gate = Gate(rig.a, allowed: Set(0...4))
        await rig.startLinked(gate)
        let offer = try await rig.share(rig.wav(seconds: 30), name: "lied.wav", mime: "audio/x-wav")
        let found = await rig.b.files.stream(offer.idHex)
        let player = FilePlayer(stream: try XCTUnwrap(found))
        defer { player.close() }
        player.player.isMuted = true
        player.play()
        try await until("läuft") { player.position > 0.3 }
        XCTAssertEqual(player.duration, 30, accuracy: 0.1)
        var progress = await rig.b.files.progress(offer.idHex)
        XCTAssertEqual(progress?.complete, false)
        // Am Ende des Geladenen (7,4 s) hält sie an, ohne Fehler und ohne stumm über die Lücke zu laufen.
        player.rate = 2
        try await until("wartet") { player.buffering && player.position > 6 }
        try await Task.sleep(nanoseconds: 2_000_000_000)
        XCTAssertGreaterThan(player.position, 6)
        XCTAssertLessThan(player.position, 7.5)
        XCTAssertNil(player.problem)
        XCTAssertTrue(player.playing, "will weiterspielen")
        progress = await rig.b.files.progress(offer.idHex)
        XCTAssertEqual(progress?.have, 5)
        await gate.release()
        try await until("läuft weiter") { player.position > 7.9 && !player.buffering }
        player.pause()
        try await until("angehalten") { !player.playing }
    }

    /// Spulen hinter das Geladene: Die Oberfläche bleibt bedienbar (mit der WAV-Datei selbst stünde der Hauptthread neun Sekunden), und
    /// sobald die Stelle da ist, geht es dort weiter – geladen vor allem, was davor noch fehlt.
    @MainActor
    func testSeekingBehindTheLoadedPartWaitsThere() async throws {
        let gate = Gate(rig.a, allowed: Set(0...4))
        await rig.startLinked(gate)
        let offer = try await rig.share(rig.wav(seconds: 60), name: "lied.wav", mime: "audio/x-wav")
        let found = await rig.b.files.stream(offer.idHex)
        let player = FilePlayer(stream: try XCTUnwrap(found))
        defer { player.close() }
        player.player.isMuted = true
        player.play()
        try await until("läuft") { player.position > 0.3 }
        player.seek(to: 40)
        XCTAssertEqual(player.position, 40)
        XCTAssertTrue(player.buffering)
        var longest = 0.0
        for _ in 0..<40 {
            let before = Date()
            try await Task.sleep(nanoseconds: 50_000_000)
            longest = max(longest, Date().timeIntervalSince(before))
        }
        XCTAssertLessThan(longest, 1, "Hauptthread frei")
        XCTAssertEqual(player.position, 40, accuracy: 0.05)
        XCTAssertTrue(player.buffering)
        // Die acht Blöcke 5 bis 12 waren schon verlangt; danach kommt die Stelle (40 s = Block 26) vor dem Rest.
        await gate.release()
        try await until("läuft dort weiter") { player.position > 40.3 && !player.buffering }
        XCTAssertNil(player.problem)
        let asked = await gate.asked
        XCTAssertLessThan(try XCTUnwrap(asked.firstIndex(of: 26)), asked.firstIndex(of: 14) ?? .max)
    }

    /// Das erzeugte Inhaltsverzeichnis: AVFoundation liest daraus genau den Ton der WAV-Datei.
    func testWavAsMovieKeepsEverySample() async throws {
        func le(_ v: Int, _ n: Int) -> Data { Data((0..<n).map { UInt8(truncatingIfNeeded: v >> ($0 * 8)) }) }
        func wav(_ tag: Int, channels: Int, rate: Int, bits: Int, pcm: Data, extensible: Bool = false, size: Int? = nil) -> Data {
            let align = channels * bits / 8
            var fmt = le(extensible ? 0xFFFE : tag, 2) + le(channels, 2) + le(rate, 4) + le(rate * align, 4) + le(align, 2) + le(bits, 2)
            if extensible { fmt += le(22, 2) + le(bits, 2) + le(3, 4) + le(tag, 2) + Data(count: 14) }
            let list = Data("LIST".utf8) + le(5, 4) + Data([1, 2, 3, 4, 5, 0])
            return Data("RIFF".utf8) + le(0, 4) + Data("WAVEfmt ".utf8) + le(fmt.count, 4) + fmt + list + Data("data".utf8) + le(size ?? pcm.count, 4) + pcm
        }
        let cases: [(tag: Int, channels: Int, rate: Int, bits: Int, extensible: Bool, size: Int?)] = [
            (1, 2, 44_100, 16, false, nil), (1, 1, 8000, 16, false, 0), (1, 2, 48_000, 24, true, nil), (3, 2, 48_000, 32, false, 0xFFFF_FFFF), (1, 1, 11_025, 8, false, nil),
        ]
        for c in cases {
            let align = c.channels * c.bits / 8
            var pcm = Data((0..<(c.rate * 5 / 4 * align)).map { UInt8(truncatingIfNeeded: $0 &* 31 >> 3) })
            if c.tag == 3 {
                pcm = Data()
                for i in 0..<(c.rate * 5 / 4 * c.channels) { withUnsafeBytes(of: Float(i % 1000) / 1000) { pcm.append(contentsOf: $0) } }
            }
            let file = wav(c.tag, channels: c.channels, rate: c.rate, bits: c.bits, pcm: pcm, extensible: c.extensible, size: c.size)
            let movie = try XCTUnwrap(WavMovie(head: file.prefix(65_536), fileSize: Int64(file.count)), "\(c)")
            XCTAssertEqual(file.dropFirst(Int(movie.dataStart)).prefix(Int(movie.dataSize)), pcm, "\(c)")
            var whole = Data()
            while Int64(whole.count) < movie.size {
                let part = movie.locate(Int64(whole.count), max: 100_000)
                whole += part.ready ?? file[Int(part.file.lowerBound)..<Int(part.file.upperBound)]
            }
            let url = FileManager.default.temporaryDirectory.appendingPathComponent("wav-\(UUID().uuidString).mov")
            try whole.write(to: url)
            defer { try? FileManager.default.removeItem(at: url) }
            let asset = AVURLAsset(url: url)
            let length = try await asset.load(.duration)
            XCTAssertEqual(length.seconds, 1.25, accuracy: 0.001, "\(c)")
            let tracks = try await asset.loadTracks(withMediaType: .audio)
            let reader = try AVAssetReader(asset: asset)
            let output = AVAssetReaderTrackOutput(track: try XCTUnwrap(tracks.first), outputSettings: nil)
            reader.add(output)
            XCTAssertTrue(reader.startReading())
            var samples = Data()
            while let b = output.copyNextSampleBuffer() {
                guard let block = CMSampleBufferGetDataBuffer(b) else { continue }
                samples += try block.dataBytes()
            }
            XCTAssertEqual(reader.status, .completed, "\(c)")
            XCTAssertEqual(samples, pcm, "\(c)")
        }
        let pcm = Data(count: 6000)
        XCTAssertNil(WavMovie(head: wav(1, channels: 6, rate: 48_000, bits: 16, pcm: pcm), fileSize: 7000), "mehr als zwei Kanäle")
        XCTAssertNil(WavMovie(head: wav(85, channels: 2, rate: 48_000, bits: 16, pcm: pcm), fileSize: 7000), "MP3 in WAV")
        XCTAssertNil(WavMovie(head: Data("RIFF1234WAVEfmt ".utf8), fileSize: 7000))
        XCTAssertNil(WavMovie(head: Crypto.randomBytes(500), fileSize: 7000))
    }

    /// Unkomprimierter Ton, der sich nicht als Film ausgeben lässt (hier sechs Kanäle): spielt erst, wenn alles da ist.
    @MainActor
    func testOtherUncompressedSoundWaitsForTheWholeFile() async throws {
        let last = 10
        let gate = Gate(rig.a, allowed: Set(0..<last))
        await rig.startLinked(gate)
        var content = rig.wav(seconds: 15)
        // 6 Kanäle, 12 Byte je Rahmen: 5 s.
        content.replaceSubrange(22..<24, with: [6, 0])
        content.replaceSubrange(28..<34, with: withUnsafeBytes(of: UInt32(44_100 * 12).littleEndian) { Array($0) } + [12, 0])
        let offer = try await rig.share(content, name: "raum.wav", mime: "audio/wav")
        let found = await rig.b.files.stream(offer.idHex)
        let player = FilePlayer(stream: try XCTUnwrap(found))
        defer { player.close() }
        player.player.isMuted = true
        player.play()
        try await until("letzter Block fehlt") { await rig.have(offer.idHex) == last }
        try await Task.sleep(nanoseconds: 1_000_000_000)
        XCTAssertEqual(player.position, 0)
        XCTAssertTrue(player.buffering)
        await gate.release()
        try await until("läuft") { player.position > 0.3 }
        XCTAssertEqual(player.duration, 5, accuracy: 0.1)
    }

    @MainActor
    func testMovieWithItsIndexAtTheEnd() async throws {
        let content = try await rig.movie(seconds: 30)
        let moov = try XCTUnwrap(content.range(of: Data("moov".utf8), options: .backwards)).lowerBound
        XCTAssertGreaterThan(moov, content.count - 262_144)
        let last = (content.count - 1) / 262_144
        // Nur Anfang und Ende: genug, um Länge und Aufbau zu kennen.
        let gate = Gate(rig.a, allowed: [0, last])
        await rig.startLinked(gate)
        let offer = try await rig.share(content, name: "film.mov", mime: "video/quicktime")
        let found = await rig.b.files.stream(offer.idHex)
        let player = FilePlayer(stream: try XCTUnwrap(found))
        defer { player.close() }
        player.player.isMuted = true
        player.play()
        try await until("Länge bekannt") { player.duration > 29 }
        let had = await rig.have(offer.idHex)
        XCTAssertLessThanOrEqual(had, 2)
        await gate.release()
        try await until("läuft") { player.position > 0.3 }
        // Vorspulen.
        player.seek(to: 25)
        try await until("läuft dort weiter") { player.position > 25.3 && player.playing && !player.buffering }
        XCTAssertNil(player.problem)
    }

    /// Lange kein Gerät mit der Datei: AVPlayer gibt nach etwa 17 s auf – hier wird weiter gewartet wie in der App.
    @MainActor
    func testWaitsLongerThanAVPlayerDoes() async throws {
        let gate = Gate(rig.a, allowed: [])
        await rig.startLinked(gate)
        let offer = try await rig.share(rig.wav(seconds: 10), name: "lied.wav", mime: "audio/wav")
        let found = await rig.b.files.stream(offer.idHex)
        let player = FilePlayer(stream: try XCTUnwrap(found))
        defer { player.close() }
        player.player.isMuted = true
        player.play()
        try await Task.sleep(nanoseconds: 19_000_000_000)
        XCTAssertNil(player.problem)
        XCTAssertTrue(player.playing)
        XCTAssertTrue(player.buffering)
        await gate.release()
        try await until("läuft") { player.position > 0.3 }
    }

    @MainActor
    func testPlayerReportsWhatItCannotPlay() async throws {
        await rig.startLinked(Gate(rig.a))
        let offer = try await rig.share(Crypto.randomBytes(600_000), name: "film.mp4")
        var found = await rig.b.files.stream(offer.idHex)
        let broken = FilePlayer(stream: try XCTUnwrap(found))
        defer { broken.close() }
        broken.play()
        try await until("Fehler") { broken.problem != nil }
        XCTAssertEqual(broken.problem, .unsupported)
        XCTAssertFalse(broken.playing)

        await Gate(rig.a, allowed: []).install()
        let waiting = try await rig.share(rig.wav(seconds: 10), name: "lied.wav", mime: "audio/wav", messageId: "m2")
        found = await rig.b.files.stream(waiting.idHex)
        let deleted = FilePlayer(stream: try XCTUnwrap(found))
        defer { deleted.close() }
        deleted.play()
        try await Task.sleep(nanoseconds: 500_000_000)
        await rig.b.files.delete(waiting.idHex)
        try await until("gelöscht") { deleted.problem == .gone }
    }

    func testFormatIsRecognisedByContent() {
        func type(_ bytes: [UInt8], mime: String = "", name: String = "x") -> String { StreamType.identifier(head: Data(bytes), mime: mime, name: name) }
        XCTAssertEqual(type([0, 0, 0, 32] + Array("ftypisom".utf8), mime: "video/quicktime"), "public.mpeg-4")
        XCTAssertEqual(type([0, 0, 0, 32] + Array("ftypqt  ".utf8), mime: "video/mp4"), "com.apple.quicktime-movie")
        XCTAssertEqual(type([0, 0, 0, 32] + Array("ftypM4A ".utf8)), "public.mpeg-4-audio")
        XCTAssertEqual(type(Array("RIFF1234WAVE".utf8)), "com.microsoft.waveform-audio")
        XCTAssertEqual(type(Array("ID3".utf8), mime: "application/octet-stream"), "public.mp3")
        XCTAssertEqual(type([0xFF, 0xFB, 0x90, 0x64]), "public.mp3")
        XCTAssertEqual(type([0xFF, 0xF1, 0x50, 0x80]), "public.aac-audio")
        XCTAssertEqual(type(Array("fLaC".utf8)), "org.xiph.flac")
        XCTAssertEqual(type([1, 2, 3], mime: "audio/mpeg; charset=x"), "public.mp3")
        XCTAssertEqual(type([1, 2, 3], mime: "application/octet-stream", name: "Lied.MP3"), "public.mp3")
        XCTAssertEqual(type([1, 2, 3], mime: "audio/unbekannt"), "public.audio")
        XCTAssertEqual(type([], mime: ""), "public.movie")
    }
}
