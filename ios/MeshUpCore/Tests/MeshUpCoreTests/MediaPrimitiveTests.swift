import AVFoundation
import XCTest
@testable import MeshUpCore

/// Bausteine der Medien: Ogg Opus (gegen relay/src/gateway/oggopus.js), CAF mit Opus (gegen Core Audio), Wellenform (Vektoren aus
/// VoiceWaveformTest.kt) und die Blöcke der P2P-Dateien (Vektoren aus IosMediaVectorsTest.kt, Werte aus media.js).
final class MediaPrimitiveTests: XCTestCase {

    // ---------------------------------------------------------------- Opus-Aufnahmen mit Core Audio

    /// CAF mit Opus, wie AVAudioRecorder ihn schreibt: Rauschen mit Silben, [seconds] lang.
    private func recordCaf(seconds: Double, bitRate: Int = VoiceAudio.bitRate) throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("test-\(UUID().uuidString).caf")
        var settings = VoiceAudio.recorderSettings
        settings[AVEncoderBitRateKey] = bitRate
        try {
            let file = try AVAudioFile(forWriting: url, settings: settings, commonFormat: .pcmFormatFloat32, interleaved: false)
            let n = AVAudioFrameCount(seconds * 48_000)
            let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: n))
            buffer.frameLength = n
            var rng = SystemRandomNumberGenerator()
            for i in 0..<Int(n) {
                let syllable: Float = sinf(Float(i) / 2400) > 0 ? 0.6 : 0.02
                buffer.floatChannelData![0][i] = Float.random(in: -1...1, using: &rng) * syllable
            }
            try file.write(from: buffer)
        }()
        return url
    }

    private func pcm(_ url: URL) throws -> [Float] {
        let file = try AVAudioFile(forReading: url)
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: AVAudioFrameCount(file.length)))
        try file.read(into: buffer)
        return Array(UnsafeBufferPointer(start: buffer.floatChannelData![0], count: Int(buffer.frameLength)))
    }

    func testCafToOggAndBackKeepsEverySample() throws {
        for bitRate in [16_000, 64_000] {
            let url = try recordCaf(seconds: 1.3, bitRate: bitRate)
            defer { try? FileManager.default.removeItem(at: url) }
            let caf = try Data(contentsOf: url)
            let stream = try XCTUnwrap(CafOpus.parse(caf))
            XCTAssertEqual(stream.channels, 1)
            XCTAssertGreaterThan(stream.preSkip, 0)
            XCTAssertEqual(stream.endGranule - Int64(stream.preSkip), 62_400, "hörbare Samples")
            XCTAssertEqual(stream.durationMs, 1300)
            // Ogg schreiben, wieder lesen: dieselben Pakete, dasselbe Ende.
            let ogg = OggOpus.write(stream)
            let back = try XCTUnwrap(OggOpus.parse(ogg))
            XCTAssertEqual(back.packets, stream.packets)
            XCTAssertEqual(back.preSkip, stream.preSkip)
            XCTAssertEqual(back.endGranule, stream.endGranule)
            XCTAssertEqual(OggOpus.durationMs(ogg), 1300)
            // Zurück nach CAF: Core Audio dekodiert genau dieselben Samples.
            let replay = FileManager.default.temporaryDirectory.appendingPathComponent("replay-\(UUID().uuidString).caf")
            defer { try? FileManager.default.removeItem(at: replay) }
            XCTAssertTrue(VoiceAudio.writePlayable(ogg: ogg, to: replay))
            XCTAssertEqual(try pcm(replay), try pcm(url), "Bitrate \(bitRate)")
            XCTAssertEqual(try AVAudioPlayer(contentsOf: replay).duration, 1.3, accuracy: 0.01)
        }
    }

    func testRecordingBecomesOggWithWaveform() throws {
        let url = try recordCaf(seconds: 2)
        defer { try? FileManager.default.removeItem(at: url) }
        let r = try XCTUnwrap(VoiceAudio.finish(recording: url))
        XCTAssertEqual(r.durationMs, 2000)
        XCTAssertEqual(r.waveform.count, 64)
        XCTAssertFalse(VoiceWaveform.needsAnalysis(r.waveform))
        XCTAssertEqual(r.ogg.prefix(4), Data("OggS".utf8))
        // 16 kbit/s: zwei Sekunden sind gut 4 KB.
        XCTAssertLessThan(r.ogg.count, 8000)
        // Aus der Ogg-Datei nachgerechnet (wie der Empfänger ohne Wellenform) – dieselbe.
        XCTAssertEqual(VoiceAudio.waveform(ogg: r.ogg), r.waveform)
    }

    /// Wie Androids MediaRecorder: ein Paket je Seite, Granule-Position ein Paket zu früh, kein EOS.
    func testReadsAndroidStyleOgg() throws {
        let url = try recordCaf(seconds: 0.8)
        defer { try? FileManager.default.removeItem(at: url) }
        let stream = try XCTUnwrap(CafOpus.parse(try Data(contentsOf: url)))
        var android = Data()
        android.append(OggOpus.writePage([OggOpus.opusHead(channels: 1, preSkip: 312, inputSampleRate: 48_000)], serial: 7, seq: 0, granule: 0, flags: OggOpus.flagBOS))
        android.append(OggOpus.writePage([OggOpus.opusTags(vendor: "Android")], serial: 7, seq: 1, granule: 0, flags: 0))
        var done: Int64 = 0
        for (i, p) in stream.packets.enumerated() {
            android.append(OggOpus.writePage([p], serial: 7, seq: UInt32(i + 2), granule: done, flags: 0))
            done += Int64(OggOpus.packetSamples(p))
        }
        android.append(Data("Müll".utf8))
        let parsed = try XCTUnwrap(OggOpus.parse(android))
        XCTAssertEqual(parsed.packets, stream.packets)
        XCTAssertEqual(parsed.endGranule, parsed.totalSamples, "Granule ein Paket zu früh ist keine Kürzung")
        XCTAssertEqual(parsed.durationMs, Int((parsed.totalSamples - 312) * 1000 / 48_000))
        XCTAssertNotNil(CafOpus.fromOgg(android))
        XCTAssertNil(OggOpus.parse(Data("kein Ogg".utf8)))
    }

    func testPacketSamplesByToc() {
        XCTAssertEqual(OggOpus.packetSamples(Data([0x48])), 960) // SILK WB 20 ms
        XCTAssertEqual(OggOpus.packetSamples(Data([0x00])), 480) // SILK NB 10 ms
        XCTAssertEqual(OggOpus.packetSamples(Data([0x08])), 960) // SILK NB 20 ms
        XCTAssertEqual(OggOpus.packetSamples(Data([0x78])), 960) // Hybrid FB 20 ms
        XCTAssertEqual(OggOpus.packetSamples(Data([0xfc])), 960) // CELT FB 20 ms
        XCTAssertEqual(OggOpus.packetSamples(Data([0x49])), 1920) // zwei Frames
        XCTAssertEqual(OggOpus.packetSamples(Data([0x4b, 0x03])), 2880) // Code 3, drei Frames
        XCTAssertEqual(OggOpus.packetSamples(Data()), 0)
    }

    /// Das geschriebene Ogg liest relay/src/gateway/oggopus.js genauso – und sein remux ändert daran kein Byte.
    func testOggMatchesRelayRemux() throws {
        guard let node = JSPeer.nodeExecutable() else { throw XCTSkip("Node.js nicht gefunden") }
        let url = try recordCaf(seconds: 2.5)
        defer { try? FileManager.default.removeItem(at: url) }
        let ogg = try XCTUnwrap(CafOpus.toOgg(try Data(contentsOf: url)))
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("relay-\(UUID().uuidString).ogg")
        try ogg.write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }
        let script = """
            const o = require(process.argv[1]); const b = require('fs').readFileSync(process.argv[2]);
            console.log(JSON.stringify({ same: o.remux(b).equals(b), ms: o.durationMs(b) }));
            """
        let p = Process()
        p.executableURL = URL(fileURLWithPath: node)
        p.arguments = ["-e", script, Repo.root.appendingPathComponent("relay/src/gateway/oggopus.js").path, file.path]
        let out = Pipe()
        p.standardOutput = out
        try p.run()
        p.waitUntilExit()
        let result = try XCTUnwrap(JSONSerialization.jsonObject(with: out.fileHandleForReading.readDataToEndOfFile()) as? [String: Any])
        XCTAssertEqual(result["same"] as? Bool, true, "remux ändert nichts")
        // Das Relay rechnet ohne die Kürzung am Ende (alle Pakete minus pre-skip), wir mit ihr – höchstens ein Paket weniger.
        let stream = try XCTUnwrap(OggOpus.parse(ogg))
        let untrimmed = Double(stream.totalSamples - Int64(stream.preSkip)) * 1000 / 48_000
        XCTAssertEqual(result["ms"] as? Int, Int(untrimmed.rounded()))
        XCTAssertEqual(stream.durationMs, 2500)
    }

    func testOggCrcLikeOgg() {
        // Prüfsumme über eine Seite mit genullter CRC (Bytes 22…25) steht in der Seite.
        let page = OggOpus.writePage([Data([1, 2, 3])], serial: 1, seq: 0, granule: 0, flags: OggOpus.flagBOS)
        var zeroed = page
        for k in 22..<26 { zeroed[k] = 0 }
        let crc = OggOpus.crc32(zeroed)
        XCTAssertEqual(page[22..<26], Data((0..<4).map { UInt8((crc >> (8 * UInt32($0))) & 0xff) }))
        XCTAssertEqual(OggOpus.crc32(Data("123456789".utf8)), 0x89A1_897F, "CRC-32/MPEG-2 ohne Abschluss-XOR, Start 0")
    }

    // ---------------------------------------------------------------- Wellenform (VoiceWaveformTest.kt)

    func testWaveformMatchesKotlinVectors() {
        let long: [Int] = [
            410, 1149, 1661, 1843, 1661, 1149, 410, 25, 18, 23, 16, 20, 73, 204, 295, 328, 295, 204, 73, 23, 16, 20, 25, 18, 410,
            1149, 1661, 1843, 1661, 1149, 410, 20, 25, 18, 23, 16, 73, 204, 295, 328, 295, 204, 73, 18, 23, 16, 20, 25, 410, 1149,
            1661, 1843, 1661, 1149, 410, 16, 20, 25, 18, 23, 73, 204, 295, 328, 295, 204, 73, 25, 18, 23, 16, 20, 410, 1149, 1661,
            1843, 1661, 1149, 410, 23, 16, 20, 25, 18, 73, 204, 295, 328, 295, 204, 73, 20, 25, 18, 23, 16, 410, 1149, 1661, 1843,
        ]
        let longExpected: [UInt8] = [
            144, 232, 255, 232, 144, 2, 4, 0, 71, 123, 126, 100, 21, 0, 3, 53, 218, 251, 247, 180, 1, 2, 4, 15, 111, 130, 111, 45, 1, 0, 3, 180,
            247, 251, 218, 50, 1, 2, 4, 71, 126, 123, 71, 6, 1, 0, 55, 232, 255, 232, 144, 1, 1, 2, 45, 111, 126, 100, 18, 6, 1, 0, 180, 251,
        ]
        let short: [Int] = [1, 402, 760, 1034, 1194, 1223, 12, 12, 12, 173, 234, 616, 930, 1142, 1228, 12, 12, 12, 343, 62, 460, 807, 1066, 1207, 12, 12, 12, 506, 112, 294]
        let shortExpected: [UInt8] = [
            0, 0, 52, 178, 199, 220, 231, 242, 247, 253, 254, 255, 134, 20, 0, 0, 0, 0, 9, 60, 117, 126, 137, 168, 201, 216, 231, 240, 247, 252, 254, 163,
            37, 0, 0, 0, 0, 4, 67, 158, 106, 61, 104, 165, 196, 215, 229, 239, 247, 251, 193, 58, 0, 0, 0, 0, 0, 60, 167, 146, 101, 108, 136, 150,
        ]
        XCTAssertEqual([UInt8](VoiceWaveform.fromFrames(long.map { Float($0) / 4096 })), longExpected)
        XCTAssertEqual([UInt8](VoiceWaveform.fromFrames(short.map { Float($0) / 4096 })), shortExpected)
    }

    func testLegacyWaveformAndAnalysisRules() {
        let p: [UInt8] = [0, 0, 120, 200, 230, 250, 255, 240, 180, 60, 0, 0]
        let legacy = Data((0..<48).map { p[$0 % p.count] })
        let expected: [UInt8] = [
            0, 0, 0, 72, 152, 196, 226, 249, 255, 240, 194, 117, 18, 0, 0, 0, 0, 0, 0, 72, 152, 196, 226, 249, 255, 240, 194, 117, 18, 0, 0, 0,
            0, 0, 0, 72, 152, 196, 226, 249, 255, 240, 194, 117, 18, 0, 0, 0, 0, 0, 0, 72, 152, 196, 226, 249, 255, 240, 194, 117, 18, 0, 0, 0,
        ]
        XCTAssertEqual([UInt8](VoiceWaveform.fromLegacy(legacy)), expected)
        XCTAssertEqual(VoiceWaveform.fromLegacy(Data(count: 48)), Data(count: 64))
        XCTAssertTrue(VoiceWaveform.needsAnalysis(nil))
        XCTAssertTrue(VoiceWaveform.needsAnalysis(Data()))
        XCTAssertTrue(VoiceWaveform.needsAnalysis(Data(count: 64)))
        XCTAssertTrue(VoiceWaveform.needsAnalysis(Data((0..<48).map { UInt8(100 + $0) })))
        XCTAssertFalse(VoiceWaveform.needsAnalysis(Data((0..<64).map { UInt8(truncatingIfNeeded: $0 * 3) })))
        XCTAssertFalse(VoiceWaveform.needsAnalysis(Data(repeating: 255, count: 64)))
        XCTAssertEqual(VoiceWaveform.forDisplay(Data([0, 64, 128])), [0, 0.5, 1])
        XCTAssertEqual(VoiceWaveform.resample([0, 1], to: 4).count, 4)
        XCTAssertEqual(VoiceWaveform.resample([1, 1, 0, 0], to: 2), [1, 0])
    }

    func testFrameMeterCountsHalfFrames() {
        var m = VoiceWaveform.FrameMeter(sampleRate: 1000)
        m.add((0..<50).map { _ in Float(0.5) })
        m.add((0..<25).map { _ in Float(-0.25) })
        XCTAssertEqual(m.result, [0.5, 0.25])
        var n = VoiceWaveform.FrameMeter(sampleRate: 1000, channels: 2)
        n.add((0..<48).map { $0 == 7 ? Float(-0.9) : 0.1 })
        XCTAssertEqual(n.result, [])
    }

    // ---------------------------------------------------------------- Blöcke der P2P-Dateien

    func testChunkCryptoLikeKotlin() throws {
        let v = try Repo.mediaVectors
        for c in v.list("chunkSizes") {
            XCTAssertEqual(FileCrypto.chunkSize(for: c.int("size")), Int(c.int("chunkSize")), "Größe \(c.int("size"))")
        }
        for c in v.list("chunks") {
            let index = Int(c.int("index"))
            XCTAssertEqual(FileCrypto.nonce(index).hex, c.str("nonce"))
            let sealed = try FileCrypto.seal(key: hex(c.str("key")), fileId: hex(c.str("fileId")), index: index, plain: hex(c.str("plain")))
            XCTAssertEqual(sealed.hex, c.str("enc"))
            XCTAssertEqual(Crypto.sha256(sealed).hex, c.str("sha256"))
            XCTAssertEqual(try FileCrypto.open(key: hex(c.str("key")), fileId: hex(c.str("fileId")), index: index, sealed: sealed).hex, c.str("plain"))
            var bad = sealed
            bad[bad.startIndex + 3] ^= 1
            XCTAssertThrowsError(try FileCrypto.open(key: hex(c.str("key")), fileId: hex(c.str("fileId")), index: index, sealed: bad))
            XCTAssertThrowsError(try FileCrypto.open(key: hex(c.str("key")), fileId: hex(c.str("fileId")), index: index + 1, sealed: sealed))
        }
        for c in v.list("names") { XCTAssertEqual(FileCrypto.sanitizeName(c.str("name")), c.str("clean")) }
        // Von Hand (spec, media.js).
        XCTAssertEqual(FileCrypto.nonce(1).hex, "000000000100000000000000")
        XCTAssertEqual(FileCrypto.nonce(0x0102_0304).hex, "000000000403020100000000")
        XCTAssertEqual(FileCrypto.chunkSize(for: 1), 262_144)
        XCTAssertEqual(FileCrypto.chunkSize(for: FileCrypto.maxSize), 524_288)
        XCTAssertEqual(FileCrypto.chunkCount(size: 262_145, chunkSize: 262_144), 2)
        XCTAssertEqual(FileCrypto.plainLength(index: 1, size: 262_145, chunkSize: 262_144), 1)
    }

    func testChunkBitsLikeJavaBitSet() {
        var b = ChunkBits(count: 20)
        XCTAssertEqual(b.packed, Data())
        b.set(0)
        b.set(9)
        XCTAssertEqual(b.packed, Data([0x01, 0x02]))
        XCTAssertEqual(b.cardinality, 2)
        XCTAssertEqual(b.nextClear(0), 1)
        XCTAssertTrue(ChunkBits(packed: Data([0x01, 0x02]))[9])
        XCTAssertFalse(ChunkBits(packed: Data([0x01]))[200])
        XCTAssertEqual(ChunkBits.full(10).packed, Data([0xff, 0x03]))
    }
}
