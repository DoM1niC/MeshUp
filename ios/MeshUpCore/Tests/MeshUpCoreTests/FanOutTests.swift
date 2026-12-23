import Foundation
import XCTest
@testable import MeshUpCore

extension Repo {
    /// Sammel-Ablage (IosSharedVectorsTest.kt): Payload.Shared, Hinweise mit „shared“, Blob mit festem Schlüssel.
    static var sharedVectors: [String: Any] {
        get throws { try json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-shared.json") }
    }
}

/// Sammel-Ablage (docs/plan-sender-keys.md Etappe 1): Format und Blob gegen die App und den Node (SharedContentTest.kt,
/// relay/test/mailbox-fan.test.js), Speicher und Plan beim Absender (FanOutTest.kt), Regeln des Postfachs.
final class FanOutTests: XCTestCase {
    private let text = Payload.message(MessagePayload(id: "m-1", sentAt: 1, text: "Ankündigung", groupId: "g-1"))

    // ---------------------------------------------------------------- Format und Blob

    func testPayloadsSurviveByteForByte() throws {
        for p in try Repo.sharedVectors.list("payloads") {
            let name = p.str("name")
            let decoded = try Payload.decode(hex(p.str("hex")))
            XCTAssertEqual(try decoded.encode().hex, p.str("hex"), name)
            switch decoded {
            case .shared(let s):
                XCTAssertTrue(name.hasPrefix("shared"), name)
                XCTAssertEqual(s.blob.count, 16)
                XCTAssertEqual(s.key.count, 32)
                XCTAssertEqual(name == "shared-pointer", s.replaces != nil && s.ack != nil, name)
            case .nodes(let n):
                XCTAssertEqual(name, "nodes-mailbox-shared")
                XCTAssertEqual(n.mailboxes?.map(\.shared), [true])
            case .profile(let pr):
                XCTAssertEqual(name, "profile-mailbox-shared")
                XCTAssertEqual(pr.mailboxes?.map(\.shared), [true, false])
            default: XCTFail("\(name): unerwarteter Typ \(decoded.typeName)")
            }
        }
    }

    func testBlobAndPointerLikeTheApp() throws {
        let v = try Repo.sharedVectors.dict("blob")
        let blob = try SharedContent.seal(hex(v.str("inner")), key: hex(v.str("key")))
        XCTAssertEqual(blob.data.hex, v.str("data"))
        XCTAssertEqual(blob.id.hex, v.str("id"))
        let pointer = SharedContent.pointer(blob, replaces: Data(repeating: 7, count: 16), ack: Data(repeating: 9, count: 32))
        XCTAssertEqual(try Payload.shared(pointer).encode().hex, v.str("pointer"))
        let opened = try XCTUnwrap(SharedContent.open(pointer, blob.data))
        guard case .message(let m) = try XCTUnwrap(SharedContent.innerOf(opened)) else { return XCTFail("Nachricht") }
        XCTAssertEqual(m.text, "Ankündigung")
    }

    func testBlobIdVectorSharedWithNode() throws {
        // Gleicher Vektor in relay/test/mailbox-fan.test.js und SharedContentTest.kt: der Node rechnet die Blob-ID genauso.
        let blob = try SharedContent.seal(Data("MeshUp-shared-vector".utf8), key: Data(repeating: 1, count: 32))
        XCTAssertEqual(blob.data.hex, "4c423eb9bb223bb16c9a1be8ca892d378aff007d7dc5e2d071beeabf1cf025177d8910bb")
        XCTAssertEqual(blob.id.hex, "136331057c609e3ef21db49e4a1d706e")
    }

    func testRejectsTamperedWrongKeyAndWrongSize() throws {
        let blob = try SharedContent.seal(try text.encode())
        let pointer = SharedContent.pointer(blob, replaces: Data(count: 16), ack: Data(count: 32))
        var tampered = blob.data
        tampered[tampered.startIndex + 3] ^= 1
        XCTAssertNil(SharedContent.open(pointer, tampered))
        var wrongKey = pointer
        wrongKey.key = Crypto.randomBytes(32)
        XCTAssertNil(SharedContent.open(wrongKey, blob.data))
        var wrongSize = pointer
        wrongSize.size += 1
        XCTAssertNil(SharedContent.open(wrongSize, blob.data))
        var wrongId = pointer
        wrongId.blob = Data(count: 16)
        XCTAssertNil(SharedContent.open(wrongId, blob.data))
        XCTAssertNotNil(SharedContent.open(pointer, blob.data))
    }

    func testNeverNested() throws {
        let nested = Payload.shared(SharedContent.pointer(try SharedContent.seal(Data(count: 10)), replaces: Data(count: 16), ack: Data(count: 32)))
        XCTAssertNil(SharedContent.innerOf(try nested.encode()))
        XCTAssertNil(SharedContent.innerOf(try Payload.multiDevice(listVersion: 1, inner: try text.encode(), features: 0).encode()))
        XCTAssertNil(SharedContent.innerOf(Data([1, 2, 3])))
        XCTAssertNotNil(SharedContent.innerOf(try text.encode()))
    }

    func testSmallEnvelopeStaysSmallEvenForAPhoto() throws {
        // Foto an 255: bisher je Empfänger ein Umschlag mit dem ganzen Foto, jetzt je Empfänger nur der Verweis.
        var photo = MessagePayload(id: "m-2", sentAt: 1, text: nil, groupId: "g-1")
        photo.image = Data((0..<(250 * 1024)).map { UInt8(truncatingIfNeeded: $0) })
        let inner = try Payload.message(photo).encode()
        let blob = try SharedContent.seal(inner)
        let pointer = try Payload.shared(SharedContent.pointer(blob, replaces: Crypto.randomBytes(16), ack: Crypto.randomBytes(32))).encode()
        let small = EnvelopeCrypto.sealedSize(pointer.count)
        let full = EnvelopeCrypto.sealedSize(inner.count)
        XCTAssertLessThanOrEqual(small, 512)
        XCTAssertLessThan(255 * small + blob.data.count, 255 * full / 100)
        // Der kleine Umschlag ist ein gewöhnlicher (Noise_X an das Gerät, Kopf Version 1).
        let device = KeyPair.generate()
        let env = try EnvelopeCrypto.seal(sender: KeyPair.generate(), recipientKey: device.publicKey, payload: pointer, createdAt: Store.now(), ttlMs: 3_600_000).envelope
        XCTAssertTrue(EnvelopeCrypto.hasValidId(try Envelope.decode(env.encode())))
        XCTAssertEqual(try EnvelopeCrypto.open(device, env).payload, pointer)
    }

    func testHintsCarryTheSharedFlagOnlyFromNewVersions() throws {
        let v = try Repo.sharedVectors.dict("hint")
        let hint = MailboxKeys.hint(master: Data(repeating: 1, count: 32), node: v.str("node"), nodeKey: Data(repeating: 2, count: 32), contact: Data(repeating: 3, count: 32))
        XCTAssertTrue(hint.shared)
        XCTAssertEqual(v["shared"] as? Bool, true)
        XCTAssertEqual([hint.id.hex, hint.label.hex, hint.token.hex], [v.str("id"), v.str("label"), v.str("token")])
        // Gleiches Label und Token wie bisher (SharedContentTest.kt) – nur das Feld kommt dazu.
        let same = MailboxKeys.hint(master: Data(repeating: 1, count: 32), node: "node.example:47480", nodeKey: Data(repeating: 2, count: 32), contact: Data(repeating: 3, count: 32))
        XCTAssertEqual(same.label.hex, "16d26e9bd3dd745f8fbd31bba8d67ce3")
        XCTAssertEqual(same.token.hex, "3a04e2cd2928c53eac8c84473e62ceef")
        // Gespeicherte Hinweise älterer Versionen (ohne „shared“) gelten als false; neue überstehen Speichern und Laden.
        var old = hint
        old.shared = false
        var fields = try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(old)) as? [String: Any])
        fields["shared"] = nil
        let stripped = try JSONSerialization.data(withJSONObject: [fields])
        XCTAssertFalse(String(decoding: stripped, as: UTF8.self).contains("shared"))
        XCTAssertEqual(try JSONDecoder().decode([MailboxHint].self, from: stripped).first?.shared, false)
        XCTAssertEqual(try JSONDecoder().decode([MailboxHint].self, from: JSONEncoder().encode([hint])).first?.shared, true)
        // Android-Backup (MailboxRules.encodeHints) samt „shared“.
        let android = #"[{"node":"a.example:1","id":"\#(String(repeating: "11", count: 16))","label":"\#(String(repeating: "22", count: 16))","token":"\#(String(repeating: "33", count: 16))","shared":true}]"#
        XCTAssertEqual(AndroidJSON.mailboxHints(android).first?.shared, true)
    }

    func testNodeLimitsFromHandshake() {
        XCTAssertNil(FanLimits(nil))
        XCTAssertNil(FanLimits(["v": 1, "items": 0, "blob": 786_432, "message": 2_097_152]))
        let f = FanLimits(["v": 1, "items": 1024, "blob": 9_999_999, "env": 16_384, "message": 2_097_152])
        XCTAssertEqual(f, FanLimits(items: 1024, blob: Envelope.maxSize, env: 16_384, message: 2_097_152))
    }

    // ---------------------------------------------------------------- Speicher beim Absender (FanOutTest.kt)

    private final class Clock: @unchecked Sendable {
        var now: Int64 = 1_000_000
    }

    private func ref(_ id: String, _ content: String, _ device: String, expiresAt: Int64) -> FanStore.Ref {
        FanStore.Ref(envelopeId: id, content: content, device: device, payload: Data(count: 200), expiresAt: expiresAt)
    }

    func testSameContentIsEncryptedOnce() throws {
        let clock = Clock()
        let s = FanStore(clock: { clock.now })
        let a = try XCTUnwrap(s.content(for: Data("Stand der Gruppe".utf8)))
        let b = try XCTUnwrap(s.content(for: Data("Stand der Gruppe".utf8)))
        XCTAssertEqual(a.blob, b.blob)
        let other = try XCTUnwrap(s.content(for: Data("anderer Stand".utf8)))
        XCTAssertNotEqual(a.key, other.key)
        s.add(ref("e1", a.key, "d1", expiresAt: clock.now + 3_600_000))
        s.add(ref("e2", "unbekannt", "d2", expiresAt: clock.now + 3_600_000))
        XCTAssertNotNil(s.ref("e1"))
        XCTAssertNil(s.ref("e2"), "ohne Inhalt kein Verweis")
        XCTAssertEqual(s.liveRefs().map(\.envelopeId), ["e1"])
    }

    func testDoneAndGracePeriod() throws {
        let clock = Clock()
        let s = FanStore(clock: { clock.now })
        let c = try XCTUnwrap(s.content(for: Data(count: 100)))
        s.add(ref("e1", c.key, "d1", expiresAt: clock.now + 3_600_000))
        s.add(ref("e2", c.key, "d2", expiresAt: clock.now + 3_600_000))
        s.done("e1", viaFan: true)
        s.done("e2", viaFan: false)
        XCTAssertNil(s.ref("e1"))
        XCTAssertTrue(s.recentlyFanned("e1"))
        XCTAssertFalse(s.recentlyFanned("e2"))
        // Nach der Schonfrist geht der gewöhnliche Umschlag wieder über Tunnel (falls der Empfänger nicht abholte).
        clock.now += FanStore.graceMs
        XCTAssertFalse(s.recentlyFanned("e1"))
        // Blob am Node: weitere Anfragen nennen dort nur die ID.
        XCTAssertFalse(s.hasBlob(c.key, on: "a:1"))
        s.markBlob(c.key, on: "a:1")
        XCTAssertTrue(s.hasBlob(c.key, on: "a:1"))
    }

    func testBoundedByBytesAgeAndExpiry() throws {
        let clock = Clock()
        let s = FanStore(clock: { clock.now }, maxBytes: 3_000)
        let first = try XCTUnwrap(s.content(for: Data(repeating: 1, count: 1_000)))
        s.add(ref("e1", first.key, "d1", expiresAt: clock.now + 3_600_000))
        _ = s.content(for: Data(repeating: 2, count: 1_000))
        _ = s.content(for: Data(repeating: 3, count: 1_500))
        // Zu viel: der älteste fällt samt Verweis weg – der Umschlag geht dann eben einzeln (wie bisher).
        XCTAssertNil(s.content(first.key))
        XCTAssertNil(s.ref("e1"))
        let fresh = FanStore(clock: { clock.now })
        let c = try XCTUnwrap(fresh.content(for: Data(count: 10)))
        fresh.add(ref("e3", c.key, "d3", expiresAt: clock.now + 1_000))
        clock.now += 2_000
        XCTAssertNil(fresh.ref("e3"), "abgelaufen")
        clock.now += FanStore.maxAgeMs
        _ = fresh.content(for: Data(count: 11))
        XCTAssertNil(fresh.content(c.key))
    }

    // ---------------------------------------------------------------- Plan

    private func hint(_ node: String, shared: Bool = true) -> MailboxHint {
        MailboxHint(node: node, id: Data(repeating: 0x11, count: 16), label: Data(repeating: 0x22, count: 16), token: Data(repeating: 0x33, count: 16), shared: shared)
    }

    func testPickOnlyWithSharedHintFanNodeAndOwnRef() {
        let r = ref("e1", "c", "d1", expiresAt: .max)
        XCTAssertEqual(FanPlan.pick(envelopeId: "e1", device: "d1", ref: r, hints: [hint("node-a")], fanNodes: ["node-a"])?.hint.node, "node-a")
        // Kein Verweis (Einzelnachricht, Neustart): einzeln wie bisher.
        XCTAssertNil(FanPlan.pick(envelopeId: "e1", device: "d1", ref: nil, hints: [hint("node-a")], fanNodes: ["node-a"]))
        // Ältere Version beim Empfänger (Hinweis ohne shared): nie Payload.Shared – sie verwürfe ihn und quittierte trotzdem.
        XCTAssertNil(FanPlan.pick(envelopeId: "e1", device: "d1", ref: r, hints: [hint("node-a", shared: false)], fanNodes: ["node-a"]))
        // Node ohne fan bzw. nicht verbunden.
        XCTAssertNil(FanPlan.pick(envelopeId: "e1", device: "d1", ref: r, hints: [hint("node-a")], fanNodes: ["node-b"]))
        // Der Verweis gehört zu einem anderen Empfänger.
        XCTAssertNil(FanPlan.pick(envelopeId: "e1", device: "d2", ref: r, hints: [hint("node-a")], fanNodes: ["node-a"]))
        // Zwei Postfächer: das erste mit „shared“ an einem Node mit fan.
        XCTAssertEqual(FanPlan.pick(envelopeId: "e1", device: "d1", ref: r, hints: [hint("node-a", shared: false), hint("node-b")],
                                    fanNodes: ["node-a", "node-b"])?.hint.node, "node-b")
    }

    func testGroupsPerContentAndNodeFromTwoRecipients() {
        let picks = [
            FanPlan.Pick(envelopeId: "e1", device: "d1", content: "c1", hint: hint("a")),
            FanPlan.Pick(envelopeId: "e2", device: "d2", content: "c1", hint: hint("a")),
            FanPlan.Pick(envelopeId: "e3", device: "d3", content: "c1", hint: hint("b")), // anderer Node, allein: einzeln
            FanPlan.Pick(envelopeId: "e4", device: "d4", content: "c2", hint: hint("a")), // anderer Inhalt, allein: einzeln
        ]
        let groups = FanPlan.groups(picks)
        XCTAssertEqual(groups.map { $0.map(\.envelopeId) }, [["e1", "e2"]])
    }

    func testAnnouncementTo255FitsOneRequest() {
        // Foto (250 KB, als Base64 ~341 000 Zeichen) an 255 Empfänger, je Eintrag ~760 Zeichen JSON: eine Anfrage bis 2 MiB.
        XCTAssertEqual(FanPlan.chunks(sizes: Array(repeating: 760, count: 255), blobChars: 341_400, limit: 2 * 1024 * 1024, maxItems: 1024), [0..<255])
        // Großer Blob: mehrere Anfragen, jede passt auch mit dem Blob (falls der Node ihn nicht mehr hat).
        let big = FanPlan.chunks(sizes: Array(repeating: 760, count: 1500), blobChars: 1_048_600, limit: 2 * 1024 * 1024, maxItems: 1024)
        XCTAssertGreaterThan(big.count, 1)
        XCTAssertEqual(big.reduce(0) { $0 + $1.count }, 1500)
        for r in big { XCTAssertLessThanOrEqual(1_048_600 + r.count * 761 + 4096, 2 * 1024 * 1024) }
        // Höchstens items je Anfrage.
        XCTAssertEqual(FanPlan.chunks(sizes: Array(repeating: 10, count: 1500), blobChars: 100, limit: 2 * 1024 * 1024, maxItems: 1024), [0..<1024, 1024..<1500])
        // Passt der Blob gar nicht: keine Sammel-Ablage.
        XCTAssertTrue(FanPlan.chunks(sizes: [10, 10, 10], blobChars: 3_000_000, limit: 2 * 1024 * 1024, maxItems: 1024).isEmpty)
        // Ein einzelner Eintrag zu groß: davor gesammelt, der Rest einzeln.
        XCTAssertEqual(FanPlan.chunks(sizes: [10, 10, 5_000_000, 10], blobChars: 100, limit: 2 * 1024 * 1024, maxItems: 1024), [0..<2])
    }

    func testOutcomesAndFingerprint() {
        let now = Date(timeIntervalSince1970: 1_000)
        XCTAssertEqual(FanRules.outcome("stored", wake: true, now: now), .deposited(MailboxState.deposited))
        XCTAssertEqual(FanRules.outcome("duplicate", wake: false, now: now), .deposited(MailboxState.depositedSelfWake))
        XCTAssertEqual(FanRules.outcome("denied", wake: false, now: now), .forget)
        XCTAssertEqual(FanRules.outcome("gone", wake: false, now: now), .forget)
        XCTAssertEqual(FanRules.outcome("too-large", wake: false, now: now), .retry(.distantFuture))
        XCTAssertEqual(FanRules.outcome("full", wake: false, now: now), .retry(now.addingTimeInterval(1800)))
        XCTAssertEqual(FanRules.outcome("limited", wake: false, now: now, retryAfter: 5), .pause(now.addingTimeInterval(5)))
        XCTAssertEqual(FanRules.outcome(nil, wake: false, now: now), .pause(now.addingTimeInterval(60)))
        // Seit „shared“ ändert sich der Fingerabdruck einmal: Kontakte (und Admins) bekommen den neuen Hinweis.
        XCTAssertEqual(FanRules.fingerprint(["a:1": "11"]), "shared;a:1=11")
        XCTAssertEqual(FanRules.fingerprint(["b:1": "22", "a:1": "11"]), "shared;a:1=11,b:1=22")
        XCTAssertEqual(FanRules.fingerprint([:]), "")
        XCTAssertFalse(FanRules.wakes(receiptTag))
        XCTAssertTrue(FanRules.wakes(nil))
        XCTAssertFalse(FanRules.wakes(seenTag))
        XCTAssertFalse(FanRules.wakes(FeedRules.envelopeTag("p")), "ein Beitrag weckt nicht alle Follower")
        XCTAssertTrue(FanRules.wakes(FeedRules.noticeTag("p")))
    }

    func testHelloDeclaresSharedContent() {
        XCTAssertEqual(Messenger.featureSharedContent, 2048)
        XCTAssertEqual(Messenger.helloFeatures & 2048, 2048)
    }
}
