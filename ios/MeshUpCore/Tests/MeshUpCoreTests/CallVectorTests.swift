import XCTest
@testable import MeshUpCore

/// Anrufe, Funkgerät und Notruf Byte für Byte wie die App (Vectors/kotlin-calls.json aus IosCallVectorsTest.kt).
final class CallVectorTests: XCTestCase {
    private let call = "3f2a9c1e-5b7d-4e21-9a0c-6d8e2f4b1a73"
    private let t0: Int64 = 1_791_090_200_000

    private func entries(_ key: String) throws -> [String: Data] {
        var out = [String: Data]()
        for v in try Repo.callVectors.list(key) { out[v.str("name")] = hex(v.str("hex")) }
        return out
    }

    func testCallSignalsBuiltInSwift() throws {
        let all = try entries("signals")
        let a = String(repeating: "aa", count: 32), b = String(repeating: "bb", count: 32), c = String(repeating: "cc", count: 32)
        let cases: [(String, CallSignal)] = [
            ("offer-voice", CallSignal(callId: call, type: CallSignal.offer, upgrade: true)),
            ("offer-video", CallSignal(callId: call, type: CallSignal.offer, video: true, upgrade: true)),
            ("offer-old", CallSignal(callId: call, type: CallSignal.offer)),
            ("ringing", CallSignal(callId: call, type: CallSignal.ringing)),
            ("accept-video", CallSignal(callId: call, type: CallSignal.accept, video: true, upgrade: true)),
            ("reject-declined", CallSignal(callId: call, type: CallSignal.reject, reason: CallSignal.reasonDeclined)),
            ("reject-busy", CallSignal(callId: call, type: CallSignal.reject, reason: CallSignal.reasonBusy)),
            ("end", CallSignal(callId: call, type: CallSignal.end)),
            ("video-on", CallSignal(callId: call, type: CallSignal.videoOn)),
            ("video-off-paused", CallSignal(callId: call, type: CallSignal.videoOff, reason: CallSignal.reasonPaused)),
            ("keyframe", CallSignal(callId: call, type: CallSignal.keyframe)),
            ("video-slow", CallSignal(callId: call, type: CallSignal.videoSlow)),
            ("resume-connected", CallSignal(callId: call, type: CallSignal.resume, reason: CallSignal.stateConnected, video: true, upgrade: true)),
            ("video-request", CallSignal(callId: call, type: CallSignal.videoRequest)),
            ("video-accept", CallSignal(callId: call, type: CallSignal.videoAccept, video: true)),
            ("video-decline-expired", CallSignal(callId: call, type: CallSignal.videoDecline, reason: CallSignal.upgradeExpired)),
            ("hold", CallSignal(callId: call, type: CallSignal.hold)),
            ("unhold", CallSignal(callId: call, type: CallSignal.unhold)),
            ("invite-group", CallSignal(callId: call, type: CallSignal.invite, video: true, groupId: "g-1", members: [a], invited: [b, c],
                                        again: true, upgrade: true)),
            ("join-camera", CallSignal(callId: call, type: CallSignal.join, groupId: "g-1", camera: true, upgrade: true)),
            ("present-empty", CallSignal(callId: call, type: CallSignal.present, groupId: "g-1", members: [], invited: [])),
            ("net-full", CallSignal(callId: call, type: CallSignal.end, reason: CallSignal.reasonElsewhere,
                                    net: NetCallRef(chatId: "!abc:bridge.meshup.invalid", callId: "n-1", login: "me", sender: "ghost", name: "Erika",
                                                    network: "whatsapp", error: "privacy", where: "phone", group: true),
                                    upgrade: true)),
            ("net-empty", CallSignal(callId: call, type: CallSignal.offer, net: NetCallRef())),
        ]
        XCTAssertEqual(Set(cases.map(\.0)), Set(all.keys))
        for (name, s) in cases {
            let bytes = try XCTUnwrap(all[name], name)
            XCTAssertEqual(s.encode().hex, bytes.hex, "\(name): schreiben")
            XCTAssertEqual(try CallSignal.decode(bytes), s, "\(name): lesen")
        }
        XCTAssertTrue(try CallSignal.decode(XCTUnwrap(all["join-camera"])).isGroup)
        XCTAssertFalse(try CallSignal.decode(XCTUnwrap(all["offer-video"])).isGroup)
    }

    func testAdpcmMatchesTheApp() throws {
        let v = try Repo.callVectors.dict("adpcm")
        let pcm = (v["pcm"] as! [NSNumber]).map { Int16($0.intValue) }
        let blocks = (v["blocks"] as! [String]).map(hex)
        let decoded = (v["decoded"] as! [[NSNumber]]).map { $0.map { Int16($0.intValue) } }
        var state = Adpcm.EncoderState()
        for i in 0..<3 {
            let block = Adpcm.encode(Array(pcm[(i * 320)..<(i * 320 + 320)]), state: &state)
            XCTAssertEqual(block.hex, blocks[i].hex, "Block \(i)")
            XCTAssertEqual(block.count, Adpcm.header + 160)
            XCTAssertEqual(Adpcm.decode(blocks[i], maxSamples: 320), decoded[i], "Dekodiert \(i)")
        }
        XCTAssertEqual("\(state.predictor) \(state.index)", v.str("state"))
        var fresh = Adpcm.EncoderState()
        XCTAssertEqual(Adpcm.encode(Array(pcm[0..<7]), state: &fresh).hex, v.str("odd"))
        // Paket: seq (u16 BE) | Block – auch mit dem Encoder des Anrufs.
        XCTAssertEqual(CallAudioFormat.packet(seq: 0xfffe, block: blocks[1]).hex, v.str("packet"))
        var encoder = CallAudioFormat.Encoder()
        let first = encoder.encode(Array(pcm[0..<320]))
        XCTAssertEqual(first.hex, "0000" + blocks[0].hex)
        XCTAssertEqual(first.count, CallAudioFormat.packetSize)
        XCTAssertEqual(encoder.encode(Array(pcm[320..<640])).hex, "0001" + blocks[1].hex)
    }

    func testVideoPacketsMatchTheApp() throws {
        for v in try Repo.callVectors.list("video") {
            let name = v.str("name")
            let frame = VideoFrame(
                seq: UInt32(v.int("seq")), timestampMs: UInt32(v.int("timestampMs")), keyframe: v["keyframe"] as! Bool,
                rotation: Int(v.int("rotation")), width: Int(v.int("width")), height: Int(v.int("height")),
                config: (v["config"] as? String).map(hex), data: hex(v.str("data")), screen: v["screen"] as! Bool
            )
            let expected = (v["packets"] as! [String]).map(hex)
            let packets = VideoPackets.split(frame, maxPacket: Int(v.int("maxPacket")))
            XCTAssertEqual(packets.map(\.hex), expected.map(\.hex), name)
            // Zusammensetzen – auch in falscher Reihenfolge. Ein Bild ohne Schlüssel kommt erst nach einem Schlüsselbild an.
            let r = VideoReassembler(now: { 1000 })
            var out: VideoFrame?
            for p in expected.reversed() { out = r.accept(p) ?? out }
            if frame.keyframe {
                var want = frame
                want.rotation = ((frame.rotation / 90) % 4 + 4) % 4 * 90
                XCTAssertEqual(out, want, name)
                XCTAssertFalse(r.takeKeyframeRequest(), name)
            } else {
                XCTAssertNil(out, name)
                XCTAssertTrue(r.takeKeyframeRequest(), name)
            }
        }
    }

    func testRadioMatchesTheApp() throws {
        let all = try entries("radioSignals")
        let txId = "0123456789abcdef"
        let cases: [(String, RadioSignal)] = [
            ("talk", RadioSignal(txId: txId, type: RadioSignal.talk, startedAt: t0, messageId: "m-1")),
            ("talk-group", RadioSignal(txId: txId, type: RadioSignal.talk, groupId: "g-1", startedAt: t0, messageId: "m-2")),
            ("end", RadioSignal(txId: txId, type: RadioSignal.end, durationMs: 4321)),
            ("end-discarded", RadioSignal(txId: txId, type: RadioSignal.end)),
        ]
        XCTAssertEqual(Set(cases.map(\.0)), Set(all.keys))
        for (name, s) in cases {
            let bytes = try XCTUnwrap(all[name], name)
            XCTAssertEqual(s.encode().hex, bytes.hex, name)
            XCTAssertEqual(try RadioSignal.decode(bytes), s, name)
        }
        let p = try Repo.callVectors.dict("radioPacket")
        XCTAssertEqual(RadioPackets.pack(txId: p.str("txId"), hex(p.str("call")))?.hex, p.str("hex"))
        let unpacked = try XCTUnwrap(RadioPackets.unpack(hex(p.str("hex"))))
        XCTAssertEqual(unpacked.txId, p.str("txId"))
        XCTAssertEqual(unpacked.call.hex, p.str("call"))
        XCTAssertTrue(RadioPackets.isTxId(txId))
        XCTAssertFalse(RadioPackets.isTxId("0123456789ABCDEF"))
    }

    func testSosPayloadsMatchTheApp() throws {
        let all = try entries("payloads")
        let id = "0f1e2d3c4b5a69788796a5b4c3d2e1f0"
        let cases: [(String, CallPayload)] = [
            ("sos-start", .sos(SosAlert(id: id, startedAt: t0, at: t0))),
            ("sos-full", .sos(SosAlert(id: id, startedAt: t0, seq: 3, at: t0 + 30_000, lat: 52.520008, lon: 13.404954, accuracy: 12.5,
                                       locatedAt: t0 + 29_000, text: "Bin gestürzt", nearby: true))),
            ("sos-ended", .sos(SosAlert(id: id, startedAt: t0, seq: 4, at: t0 + 60_000, ended: true))),
            ("sos-reply-seen", .sosReply(id: id, kind: CallPayload.sosSeen, at: t0 + 1000, name: "")),
            ("sos-reply-coming", .sosReply(id: id, kind: CallPayload.sosComing, at: t0 + 2000, name: "Bea")),
        ]
        XCTAssertEqual(Set(cases.map(\.0)), Set(all.keys))
        for (name, p) in cases {
            let bytes = try XCTUnwrap(all[name], name)
            XCTAssertEqual(try Payload.call(p).encode().hex, bytes.hex, "\(name): schreiben")
            XCTAssertEqual(try Payload.decode(bytes), .call(p), "\(name): lesen")
        }
    }

    func testSosBeaconsMatchTheApp() throws {
        let v = try Repo.callVectors.dict("sos")
        let keys = try keyPair(v.str("privateKey"))
        XCTAssertEqual(keys.publicKey.hex, v.str("publicKey"))
        let built: [String: SosBeacon] = [
            "beacon-minimal": SosBeacon(id: Data(repeating: 0x10, count: 16), key: keys.publicKey, startedAt: t0, sentAt: t0),
            "beacon-full": SosBeacon(id: Data((0..<16).map { UInt8(truncatingIfNeeded: $0 * 17) }), key: keys.publicKey, name: "Anna",
                                     startedAt: t0, seq: 2, sentAt: t0 + 10_000, lat: -33.8688, lon: 151.2093, accuracy: 8.25,
                                     locatedAt: t0 + 9_000, text: "Hilfe – Unfall", maxHops: 4, hops: 3),
            "beacon-ended": SosBeacon(id: Data(repeating: 0x10, count: 16), key: keys.publicKey, startedAt: t0, seq: 5, sentAt: t0 + 50_000,
                                      ended: true, maxHops: 300),
        ]
        let list = v.list("beacons")
        XCTAssertEqual(Set(list.map { $0.str("name") }), Set(built.keys))
        for e in list {
            let name = e.str("name")
            var b = try XCTUnwrap(built[name])
            XCTAssertEqual(b.signedBytes().hex, e.str("signed"), "\(name): signiert wird")
            XCTAssertEqual(b.encode().hex, e.str("unsigned"), "\(name): ohne Signatur")
            let sig = try XEdDSA.sign(privateKey: keys.privateKey, message: b.signedBytes(), random: hex(v.str("random")))
            XCTAssertEqual(sig.hex, e.str("sig"), "\(name): Signatur")
            b.sig = sig
            XCTAssertEqual(b.encode().hex, e.str("hex"), "\(name): mit Signatur")
            let decoded = try XCTUnwrap(SosBeacon.decode(hex(e.str("hex"))), name)
            XCTAssertEqual(decoded, b, name)
            XCTAssertTrue(decoded.verify(), name)
            XCTAssertEqual(decoded.isWellFormed, name != "beacon-ended", name)
            var forged = decoded
            forged.text = "anders"
            XCTAssertFalse(forged.verify(), name)
            // hops ist nicht signiert (Weiterleitende zählen hoch).
            var relayed = decoded
            relayed.hops += 1
            XCTAssertTrue(relayed.verify(), name)
        }
        let own = try SosBeacon(id: Crypto.randomBytes(16), key: keys.publicKey, startedAt: t0, sentAt: t0).signed(privateKey: keys.privateKey)
        XCTAssertTrue(own.verify())
        XCTAssertTrue(own.isWellFormed)
    }
}
