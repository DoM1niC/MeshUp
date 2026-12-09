import XCTest
@testable import MeshUpCore

/// Bausteine der Anrufe wie in der App: Jitterpuffer, Zusammensetzen der Videobilder, Stau-Erkennung, Bitraten-Regelung und
/// die Kanalvergabe des Funkgeräts (JitterControlTest, AudioStreamTest, VideoReassemblerTest, RadioChannelTest der App).
final class CallPrimitiveTests: XCTestCase {
    private final class Clock: @unchecked Sendable {
        var ms: Int64 = 1_000_000
    }

    private func frame(_ level: Int16) -> [Int16] { [Int16](repeating: level, count: CallAudioFormat.frame) }

    func testAudioStreamPrimesConcealsAndUnprimes() {
        let clock = Clock()
        let stream = AudioStream(clock: { clock.ms })
        XCTAssertNil(stream.next(), "leer: noch vorpuffern")
        stream.offer(frame(1000))
        stream.offer(frame(1000))
        XCTAssertNil(stream.next(), "zwei Blöcke reichen nicht (Vorlauf 3)")
        stream.offer(frame(1000))
        XCTAssertEqual(stream.next(), frame(1000))
        XCTAssertTrue(stream.isPrimed)
        XCTAssertEqual(stream.next(), frame(1000))
        XCTAssertEqual(stream.next(), frame(1000))
        // Lücke: erst der letzte Block halb so laut, dann Stille; nach mehr als drei Fehlschlägen neu vorpuffern.
        XCTAssertEqual(stream.next(), frame(500))
        XCTAssertEqual(stream.next(), frame(0))
        XCTAssertEqual(stream.next(), frame(0))
        XCTAssertEqual(stream.next(), frame(0))
        XCTAssertFalse(stream.isPrimed)
        XCTAssertEqual(stream.concealed, 4)
        // Kurzer Abriss: Danach braucht es mehr Vorlauf.
        clock.ms += 100
        for _ in 0..<4 { stream.offer(frame(1000)) }
        XCTAssertNil(stream.next(), "Vorlauf jetzt 5")
        stream.offer(frame(1000))
        XCTAssertEqual(stream.next(), frame(1000))
        XCTAssertEqual(stream.bufferMs, 100)
    }

    func testAudioStreamDropsOldSequenceNumbers() {
        let stream = AudioStream()
        var enc = CallAudioFormat.Encoder()
        let packets = (0..<4).map { _ in enc.encode(frame(2000)) }
        stream.receive(packets[2])
        stream.receive(packets[1])
        stream.receive(packets[3])
        stream.receive(packets[0])
        XCTAssertEqual(stream.received, 2, "nur 2 und 3 – ältere fallen weg")
        // Nach einem Überlauf geht es weiter.
        let block = packets[0].bytes(2..<packets[0].count)
        let fresh = AudioStream()
        fresh.receive(CallAudioFormat.packet(seq: 0xfffe, block: block))
        fresh.receive(CallAudioFormat.packet(seq: 0x0001, block: block))
        fresh.receive(CallAudioFormat.packet(seq: 0xffff, block: block))
        XCTAssertEqual(fresh.received, 2)
    }

    func testJitterControlGrowsShrinksAndSkips() {
        var j = JitterControl()
        XCTAssertEqual(j.target, 3)
        j.onUnderrun(gapMs: 200, refilled: true)
        XCTAssertEqual(j.target, 5)
        j.onUnderrun(gapMs: 5000, refilled: true)
        XCTAssertEqual(j.target, 5, "lange Lücken ändern nichts")
        for _ in 0..<JitterControl.calmFrames { j.onPlayed(queued: 3) }
        XCTAssertEqual(j.target, 4)
        // Überschuss: in Pausen nach 50 Blöcken, im Satz erst nach 150.
        var skips = 0
        for _ in 0..<60 where j.skip(queued: 20, quiet: false) { skips += 1 }
        XCTAssertEqual(skips, 0)
        var quiet = JitterControl()
        for _ in 0..<49 { XCTAssertFalse(quiet.skip(queued: 20, quiet: true)) }
        XCTAssertTrue(quiet.skip(queued: 20, quiet: true))
        for _ in 0..<9 { XCTAssertFalse(quiet.skip(queued: 20, quiet: true)) }
        XCTAssertTrue(quiet.skip(queued: 20, quiet: true))
    }

    private func frame(seq: UInt32, key: Bool, size: Int = 100) -> VideoFrame {
        VideoFrame(seq: seq, timestampMs: seq &* 40, keyframe: key, rotation: 0, width: 640, height: 480,
                   config: key ? Data([0, 0, 0, 1, 0x67, 1, 0, 0, 0, 1, 0x68, 2]) : nil, data: Data(repeating: UInt8(seq & 0xff), count: size))
    }

    func testReassemblerWaitsForKeyframeAfterGap() {
        let clock = Clock()
        let r = VideoReassembler(now: { clock.ms })
        XCTAssertNil(r.accept(VideoPackets.split(frame(seq: 1, key: false))[0]), "Anfang ohne Schlüsselbild")
        XCTAssertTrue(r.takeKeyframeRequest())
        XCTAssertFalse(r.takeKeyframeRequest(), "höchstens einmal pro Sekunde")
        XCTAssertNotNil(r.accept(VideoPackets.split(frame(seq: 2, key: true))[0]))
        XCTAssertNotNil(r.accept(VideoPackets.split(frame(seq: 3, key: false))[0]))
        // Bild 4 fehlt: 5 ist Bildsalat.
        XCTAssertNil(r.accept(VideoPackets.split(frame(seq: 5, key: false))[0]))
        XCTAssertNil(r.accept(VideoPackets.split(frame(seq: 3, key: false))[0]), "schon geliefert")
        clock.ms += 1000
        XCTAssertTrue(r.takeKeyframeRequest())
        XCTAssertNotNil(r.accept(VideoPackets.split(frame(seq: 6, key: true))[0]))
        // Überlauf der Bildnummer.
        let wrap = VideoReassembler(now: { clock.ms })
        XCTAssertNotNil(wrap.accept(VideoPackets.split(frame(seq: 0xffff_ffff, key: true))[0]))
        XCTAssertNotNil(wrap.accept(VideoPackets.split(frame(seq: 0, key: false))[0]))
    }

    func testReassemblerDropsStaleAndOlderPartials() {
        let clock = Clock()
        let r = VideoReassembler(now: { clock.ms })
        let big = VideoPackets.split(frame(seq: 10, key: true, size: 40_000), maxPacket: 16 * 1024)
        XCTAssertEqual(big.count, 3)
        XCTAssertNil(r.accept(big[0]))
        clock.ms += VideoReassembler.staleMs + 1
        XCTAssertNil(r.accept(big[1]))
        XCTAssertNil(r.accept(big[2]), "das erste Stück ist verfallen")
        let next = VideoPackets.split(frame(seq: 11, key: true, size: 40_000), maxPacket: 16 * 1024)
        for p in next.dropLast() { XCTAssertNil(r.accept(p)) }
        XCTAssertEqual(r.accept(next.last!)?.seq, 11)
        // Ungültige Köpfe.
        var bad = next[0]
        bad[12] = 0
        bad[13] = 0
        XCTAssertNil(VideoPackets.parse(bad))
        XCTAssertTrue(VideoPackets.split(frame(seq: 1, key: false, size: 70 * 1024), maxPacket: 1024).isEmpty, "zu viele Fragmente")
    }

    func testDelayMonitorReportsSustainedCongestion() {
        let clock = Clock()
        let m = VideoDelayMonitor(now: { clock.ms })
        var ts: Int64 = 0
        for _ in 0..<10 {
            XCTAssertFalse(m.onFrame(timestampMs: ts))
            clock.ms += 40
            ts += 40
        }
        // Ab jetzt kommt jedes Bild 500 ms später an.
        clock.ms += 500
        XCTAssertFalse(m.onFrame(timestampMs: ts))
        var reported = false
        for _ in 0..<20 {
            clock.ms += 40
            ts += 40
            if m.onFrame(timestampMs: ts) { reported = true }
        }
        XCTAssertTrue(reported)
    }

    func testRateControlLowersRaisesAndForcesKeyframes() {
        var c = VideoRateControl()
        let p = VideoProfile.forTransport(.relay)!
        c.setProfile(p)
        XCTAssertEqual(c.bitrate, 600_000)
        c.onRemoteSlow()
        var now: Int64 = 10_000
        XCTAssertEqual(c.adapt(now: now).bitrate, 420_000)
        c.onRemoteSlow()
        XCTAssertNil(c.adapt(now: now + 100).bitrate, "höchstens alle 500 ms")
        // Verworfenes Bild: tiefer, weiter nur mit einem Schlüsselbild.
        now += 600
        XCTAssertEqual(c.delivered(keyframe: false, sent: false, now: now), 294_000)
        XCTAssertFalse(c.shouldSend(keyframe: false))
        XCTAssertTrue(c.adapt(now: now + 1).forceKeyframe)
        XCTAssertNil(c.delivered(keyframe: true, sent: true, now: now + 2))
        XCTAssertTrue(c.shouldSend(keyframe: false))
        // Nach 4 s ohne Stau um 15 % hoch.
        XCTAssertEqual(c.adapt(now: now + 4001).bitrate, 338_100)
        XCTAssertNil(c.adapt(now: now + 5000).bitrate)
        XCTAssertEqual(VideoProfile.forTransport(.lan)?.width, 960)
        XCTAssertNil(VideoProfile.forTransport(nil))
        XCTAssertEqual(VideoProfile.forGroup([.lan, .relay])?.maxPacket, 16 * 1024)
    }

    func testRadioChannelRanksSimultaneousTalkers() {
        let clock = Clock()
        let me = String(repeating: "b", count: 64)
        let a = String(repeating: "a", count: 64)
        let c = String(repeating: "c", count: 64)
        let ch = RadioChannel(myKey: me, clock: { clock.ms })
        guard case .taken = ch.talk(txId: "1111111111111111", startedAt: 5_000_400, messageId: "m") else { return XCTFail() }
        // Gleiche Sekunde, kleinerer Schlüssel: gewinnt.
        guard case .taken(_, let preempted) = ch.onTalk(key: a, txId: "2222222222222222", startedAt: 5_000_900, messageId: nil) else { return XCTFail() }
        XCTAssertEqual(preempted?.key, me)
        XCTAssertFalse(ch.mine)
        // Später gedrückt: belegt.
        guard case .busy = ch.onTalk(key: c, txId: "3333333333333333", startedAt: 5_001_000, messageId: nil) else { return XCTFail() }
        XCTAssertEqual(ch.onTalk(key: a, txId: "2222222222222222", startedAt: 5_000_900, messageId: nil), .refreshed)
        XCTAssertTrue(ch.onAudio(key: a, txId: "2222222222222222"))
        clock.ms += RadioChannel.silenceTimeoutMs + 1
        XCTAssertEqual(ch.expire()?.key, a)
        guard case .taken = ch.talk(txId: "4444444444444444", startedAt: 6_000_000, messageId: nil) else { return XCTFail() }
        XCTAssertTrue(ch.release(txId: "4444444444444444"))
        XCTAssertNil(ch.holder)
        // Negative Zeiten runden wie floorDiv ab.
        let t = RadioChannel.Talker(key: a, txId: "x", startedAt: -1, messageId: nil, since: 0, lastHeard: 0)
        XCTAssertEqual(t.rank, -1)
    }
}
