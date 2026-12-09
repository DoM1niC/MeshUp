import XCTest
@testable import MeshUpCore

/// Abgleich mit dem Stand der App (Drift): Reaktionen, Erwähnungen ohne Überlauf, Grenze für eingehende Handshakes, Stücke je
/// Frame, Fortschritt großer Frames – und die neueren Vektoren aus relay/test/vectors/kotlin.json.
final class DriftTests: XCTestCase {

    func testReactionsLikeIncomingHandler() {
        XCTAssertTrue(ReactionRules.accepts(""))
        XCTAssertTrue(ReactionRules.accepts("👍"))
        XCTAssertTrue(ReactionRules.accepts("❤️"))
        XCTAssertTrue(ReactionRules.accepts("👨‍👩‍👧‍👦"))        // 11 UTF-16-Einheiten
        XCTAssertTrue(ReactionRules.accepts("1"))               // Ziffern sind keine Buchstaben
        XCTAssertFalse(ReactionRules.accepts("a"))
        XCTAssertFalse(ReactionRules.accepts("👍ok"))
        XCTAssertFalse(ReactionRules.accepts("ж"))
        XCTAssertFalse(ReactionRules.accepts("中"))
        XCTAssertFalse(ReactionRules.accepts(String(repeating: "👍", count: 9)))   // 18 Einheiten
        XCTAssertTrue(ReactionRules.accepts(String(repeating: "👍", count: 8)))    // 16 Einheiten
        // Außerhalb der BMP sieht Kotlin nur Ersatzzeichen – nie Buchstaben.
        XCTAssertTrue(ReactionRules.accepts("𝐀"))
    }

    func testMentionRangesNeverOverflow() {
        XCTAssertEqual(Mention(id: "x", start: Int.max, length: Int.max).end, Int(Int32.max))
        XCTAssertEqual(Mention(id: "x", start: Int(Int32.max), length: 5).end, Int(Int32.max))
        XCTAssertEqual(Mention(id: "x", start: Int.min, length: -1).end, Int(Int32.min))
        XCTAssertEqual(Mention(id: "x", start: 3, length: 5).end, 8)
        let text = "😀 @Anna und @Bea"
        let clean = Mention.clean([
            Mention(id: "b", start: 13, length: 4),
            Mention(id: "a", start: 3, length: 5),
            Mention(id: "big", start: Int(Int32.max), length: Int(Int32.max)),
            Mention(id: "neg", start: -1, length: 3),
            Mention(id: "overlap", start: 4, length: 3),
            Mention(id: "noat", start: 9, length: 3),
        ], text: text)
        XCTAssertEqual(clean.map(\.id), ["a", "b"])
        XCTAssertEqual(Mention.clean([Mention(id: "a", start: 0, length: 2)], text: nil), [])
    }

    func testHandshakeGateLikeApp() {
        var gate = HandshakeGate(max: 3, maxPerHost: 2)
        XCTAssertTrue(gate.enter("10.0.0.2"))
        XCTAssertTrue(gate.enter("10.0.0.2"))
        XCTAssertFalse(gate.enter("10.0.0.2"))
        XCTAssertTrue(gate.enter(nil))
        XCTAssertFalse(gate.enter("10.0.0.3"))
        gate.leave("10.0.0.2")
        XCTAssertTrue(gate.enter("10.0.0.3"))
        XCTAssertEqual(gate.total, 3)
        var real = HandshakeGate()
        for _ in 0..<6 { XCTAssertTrue(real.enter("h")) }
        XCTAssertFalse(real.enter("h"))
        for _ in 0..<26 { XCTAssertTrue(real.enter(nil)) }
        XCTAssertFalse(real.enter(nil))
    }

    func testWritingKeepsLinkAlive() {
        let now = Date()
        XCTAssertFalse(MeshEngine.writing(now, nil))
        XCTAssertTrue(MeshEngine.writing(now, now.addingTimeInterval(-4)))
        XCTAssertFalse(MeshEngine.writing(now, now.addingTimeInterval(-6)))
    }

    /// Ein Frame aus höchstens 1024 Stücken (MAX_PARTS); das 1025. trennt. Leere Stücke zählen mit.
    func testSecureLinkLimitsPartsPerFrame() async throws {
        for (parts, ok) in [(1024, true), (1025, false)] {
            let (a, b) = MemoryStream.pair()
            async let responder = SecureLink.handshake(stream: b, identity: KeyPair.generate(), hello: Hello(name: "B"), initiator: false)
            // Initiator von Hand, um beliebige Stücke schicken zu können.
            let hs = try HandshakeState(pattern: .xx, initiator: true, prologue: SecureLink.prologue, localStatic: KeyPair.generate())
            a.send(SecureLink.magic + SecureLink.frame(try hs.writeMessage()))
            _ = try hs.readMessage(try await SecureLink.readNoiseMessage(a))
            a.send(SecureLink.frame(try hs.writeMessage(Hello(name: "A").encode())))
            let (send, _) = try hs.split()
            let link = try await responder
            for i in 0..<parts {
                let last = i == parts - 1
                let plain = Data([last ? 1 : 0]) + (i == 0 ? Data([FrameType.ping]) : Data())
                a.send(SecureLink.frame(try send.encryptWithAd(Data(), plain)))
            }
            if ok {
                let frame = try await link.receive()
                XCTAssertEqual(frame.type, FrameType.ping)
                XCTAssertNotNil(link.lastChunkReceived)
            } else {
                do {
                    _ = try await link.receive()
                    XCTFail("\(parts) Stücke angenommen")
                } catch {}
            }
        }
    }

    /// Fortschritt großer Frames: Stücke vor dem letzten melden sich beim Sender und beim Empfänger.
    func testChunkProgressOfBigFrames() async throws {
        let (a, b) = MemoryStream.pair()
        async let responder = SecureLink.handshake(stream: b, identity: KeyPair.generate(), hello: Hello(name: "B"), initiator: false)
        let initiator = try await SecureLink.handshake(stream: a, identity: KeyPair.generate(), hello: Hello(name: "A"), initiator: true)
        let resp = try await responder
        try initiator.send(FrameType.ping)
        _ = try await resp.receive()
        XCTAssertNil(initiator.lastChunkSent)
        XCTAssertNil(resp.lastChunkReceived)
        try initiator.send(FrameType.envelope, Data(count: 130_000))
        let got = try await resp.receive()
        XCTAssertEqual(got.body.count, 130_000)
        XCTAssertNotNil(initiator.lastChunkSent)
        XCTAssertNotNil(resp.lastChunkReceived)
    }

    /// Die Vektoren, die seit dem Stand des MVP in relay/test/vectors/kotlin.json dazukamen: Netz-Chats sind unbekannt,
    /// eine Einladung in eine Gruppe eines Netzes bleibt eine Textnachricht, HD-Bearbeitungen bleiben Bearbeitungen.
    func testNewerKotlinVectors() throws {
        let all = try Repo.kotlinVectors.list("payloads")
        func vector(_ name: String) throws -> (Payload, [String: Any]) {
            let v = try XCTUnwrap(all.first { $0.str("name") == name }, name)
            return (try Payload.decode(hex(v.str("hex"))), v["json"] as? [String: Any] ?? [:])
        }
        // Verbundene Netze kennt der Kern (Networks/NetPayload.swift, alle Vektoren in NetVectorTests).
        for name in ["net-chat-blocked", "net-chat-readonly", "net-chat-readonly-admins", "net-chat-readonly-false", "net-chat-invite",
                     "net-chat-thread-replies"] {
            guard case .net(.chat(let c)) = try vector(name).0 else { return XCTFail(name) }
            XCTAssertEqual(c.chatId, try vector(name).1.str("chatId"), name)
        }
        let (invite, inviteJson) = try vector("msg-group-invite")
        guard case .message(let m) = invite else { return XCTFail("msg-group-invite: \(invite)") }
        XCTAssertEqual(m.id, inviteJson.str("id"))
        XCTAssertEqual(m.text, inviteJson.str("text"))
        XCTAssertNil(m.groupId)
        XCTAssertTrue(m.unsupported.isEmpty)
        for name in ["edit-net-hd-image", "edit-net-hd-file"] {
            let (p, json) = try vector(name)
            guard case .edit(let id, let text, let editedAt, let mentions) = p else { return XCTFail("\(name): \(p)") }
            XCTAssertEqual(id, json.str("id"), name)
            XCTAssertEqual(text, json.str("text"), name)
            XCTAssertEqual(editedAt, json.int("editedAt"), name)
            XCTAssertTrue(mentions.isEmpty, name)
        }
    }
}
