import Foundation
import XCTest
@testable import MeshUpCore

/// Gruppen gegen Vectors/kotlin-groups.json (IosGroupVectorsTest.kt): lesen, Byte für Byte wieder schreiben, kanonische Bodies,
/// Signaturen prüfen – und dieselben Stände mit festem Zufall selbst signieren.
final class GroupVectorTests: XCTestCase {
    private func vectors() throws -> [String: Any] { try Repo.groupVectors }

    private func update(_ hexString: String) throws -> GroupUpdate {
        guard case .group(.update(let u)) = try Payload.decode(hex(hexString)) else { throw ProtocolError("kein Gruppenstand") }
        return u
    }

    private func moderation(_ hexString: String) throws -> GroupModeration {
        guard case .group(.moderation(let m)) = try Payload.decode(hex(hexString)) else { throw ProtocolError("keine Moderation") }
        return m
    }

    func testGroupIdBindsFounderAndNonce() throws {
        let id = try vectors().dict("id")
        let groupId = GroupStateCodec.groupId(founder: hex(id.str("founder")), nonce: hex(id.str("nonce")))
        XCTAssertEqual(groupId, id.str("groupId"))
        XCTAssertEqual(groupId, "4bc359b7-7a3d-8b54-a98a-42da87148a3e")
        XCTAssertEqual(GroupStateCodec.idBytes(groupId).hex, id.str("idBytes"))
        XCTAssertTrue(GroupStateCodec.isSignedId(groupId))
        XCTAssertTrue(GroupStateCodec.binds(groupId, founder: hex(id.str("founder")), nonce: hex(id.str("nonce"))))
        XCTAssertFalse(GroupStateCodec.binds(groupId, founder: Data(repeating: 0x12, count: 32), nonce: hex(id.str("nonce"))))
        XCTAssertFalse(GroupStateCodec.isSignedId("6f1c3c1e-0000-4000-8000-000000000001"))
        let keys = try vectors().dict("keys")
        let anna = try keyPair(keys.str("anna"))
        XCTAssertEqual(GroupStateCodec.groupId(founder: anna.publicKey, nonce: hex(keys.str("nonce"))), keys.str("groupId"))
    }

    func testGoldenMessagesAndSignatures() throws {
        let v = try vectors()
        let golden = v.dict("golden")
        let keys = v.dict("keys")
        let anna = try keyPair(keys.str("anna"))
        let random = hex(keys.str("random"))
        let body = try XCTUnwrap(v.list("bodies").first { $0.str("name") == "golden" })
        let u = try update(body.str("payload"))
        let by = hex(body.str("by"))
        let goldenAnna = Data(repeating: 0x11, count: 32)
        let goldenBea = Data(repeating: 0x33, count: 32)
        XCTAssertEqual(GroupStateCodec.certMessage(u.groupId, admin: goldenBea, by: goldenAnna).hex, golden.str("certMessage"))
        for format in 1...4 {
            XCTAssertEqual(GroupStateCodec.stateMessage(u, by: by, format: format).hex, golden.str("stateMessage\(format)"), "Format \(format)")
        }
        XCTAssertEqual(try GroupStateCodec.signState(u, by: goldenAnna, keys: anna, format: 1, random: random).hex, golden.str("stateSig"))
        XCTAssertEqual(try GroupStateCodec.cert(u.groupId, admin: goldenBea, by: goldenAnna, keys: anna, random: random).sig.hex, golden.str("certSig"))
    }

    func testCanonicalBodiesOfAllFormats() throws {
        for b in try vectors().list("bodies") {
            let name = b.str("name")
            let u = try update(b.str("payload"))
            XCTAssertEqual(try Payload.group(.update(u)).encode().hex, b.str("payload"), "\(name): schreiben")
            let by = hex(b.str("by"))
            for format in 1...4 {
                XCTAssertEqual(GroupStateCodec.body(u, by: by, format: format).hex, b.str("body\(format)"), "\(name): Body \(format)")
            }
        }
    }

    func testModerationBodiesAndSignatures() throws {
        let carl = try keyPair(try vectors().dict("keys").str("carl"))
        for m in try vectors().list("moderation") {
            let name = m.str("name")
            let mod = try moderation(m.str("payload"))
            XCTAssertEqual(try Payload.group(.moderation(mod)).encode().hex, m.str("payload"), "\(name): schreiben")
            XCTAssertEqual(GroupStateCodec.moderationBody(mod).hex, m.str("body"), "\(name): Body")
            XCTAssertEqual(GroupStateCodec.moderationMessage(mod).hex, m.str("message"), "\(name): Nachricht")
            XCTAssertEqual(GroupAuth.verifyModeration(mod), .valid(by: carl.publicKey.hex, chained: false), name)
            var forged = mod
            forged.version += 1
            XCTAssertFalse(GroupAuth.verifyModeration(forged).isValid, "\(name): verändert")
        }
    }

    func testModerationSignsByteForByte() throws {
        let v = try vectors()
        let keys = v.dict("keys")
        let carl = try keyPair(keys.str("carl"))
        let random = hex(keys.str("random"))
        for m in v.list("moderation") where m.str("name") != "add-state" {
            let mod = try moderation(m.str("payload"))
            var unsigned = mod
            unsigned.sig = Data()
            let signed = try XCTUnwrap(try GroupAuth.signModeration(unsigned, keys: carl, random: random))
            XCTAssertEqual(try Payload.group(.moderation(signed)).encode().hex, m.str("payload"), m.str("name"))
        }
    }

    func testAllPayloadsRoundTrip() throws {
        for p in try vectors().list("payloads") {
            let bytes = hex(p.str("hex"))
            let decoded = try Payload.decode(bytes)
            if case .unknown = decoded { XCTFail("\(p.str("name")): unbekannt") }
            XCTAssertEqual(try decoded.encode().hex, bytes.hex, p.str("name"))
        }
    }

    func testPayloadFieldsAreRead() throws {
        let v = try vectors()
        func payload(_ name: String) throws -> Payload {
            try Payload.decode(hex(try XCTUnwrap(v.list("payloads").first { $0.str("name") == name }).str("hex")))
        }
        let gid = v.dict("keys").str("groupId")
        let carl = try keyPair(v.dict("keys").str("carl"))
        guard case .group(.join(let via)) = try payload("join-via") else { return XCTFail("join-via") }
        XCTAssertEqual(via.groupId, gid)
        XCTAssertTrue(via.secret.isEmpty)
        XCTAssertEqual(via.via, carl.publicKey)
        guard case .group(.join(let invite)) = try payload("join-invite") else { return XCTFail("join-invite") }
        XCTAssertEqual(invite.name, "Ëmil")
        XCTAssertTrue(invite.anonymous)
        XCTAssertEqual(invite.invite, "inv-1")
        guard case .group(.joinRejected(_, let reason)) = try payload("join-rejected-confirm") else { return XCTFail("join-rejected") }
        XCTAssertEqual(reason, JoinRejection.notConfirmed)
        guard case .group(.leave(let leaveId, let at)) = try payload("leave") else { return XCTFail("leave") }
        XCTAssertEqual(leaveId, gid)
        XCTAssertEqual(at, 1_700_000_000_005)
        guard case .message(let m) = try payload("msg-group-full") else { return XCTFail("msg") }
        XCTAssertEqual(m.groupId, gid)
        XCTAssertEqual(m.mentions.count, 2)
        XCTAssertEqual(m.thread, "g-0")
        // „*“ mit Länge 0 taugt nicht (Mentions.clean), die Erwähnung von Bea schon.
        XCTAssertEqual(Mention.clean(m.mentions, text: m.text).map(\.length), [4])
        guard case .group(.moderation(let withState)) = try payload("groupmod-add-state") else { return XCTFail("groupmod") }
        XCTAssertEqual(withState.state?.version, 1_700_000_000_002)
        XCTAssertNil(withState.state?.invite)
        XCTAssertEqual(withState.invite, Data(repeating: 0x0b, count: 16))
    }

    /// GroupAuth.sign mit festem Zufall: dieselben Bytes wie die App – und die Stände prüfen mit Kette bis zur Gründerin.
    func testSignedStatesMatchKotlinAndVerify() throws {
        let v = try vectors()
        let keys = v.dict("keys")
        let anna = try keyPair(keys.str("anna"))
        let bea = try keyPair(keys.str("bea"))
        let nonce = hex(keys.str("nonce"))
        let random = hex(keys.str("random"))
        let signedList = v.list("signed")
        var known = [AdminCert]()
        for (entry, signer) in zip(signedList, [anna, anna, bea]) {
            let name = entry.str("name")
            let unsigned = try update(entry.str("unsigned"))
            let result = try XCTUnwrap(try GroupAuth.sign(unsigned, founder: anna.publicKey, nonce: nonce, keys: signer, known: known, random: { random }), name)
            XCTAssertEqual(try Payload.group(.update(result.update)).encode().hex, entry.str("signed"), "Stand \(name)")
            XCTAssertTrue(result.unchained.isEmpty, name)
            known = result.certs
            let received = try update(entry.str("signed"))
            XCTAssertEqual(received.auth?.by?.hex, entry.str("by"))
            XCTAssertEqual(GroupAuth.verify(received, chain: true), .valid(by: entry.str("by"), chained: true), "prüfen \(name)")
            var forged = received
            forged.name += "!"
            XCTAssertFalse(GroupAuth.verify(forged, chain: false).isValid, "verändert \(name)")
        }
        // Bea ist im dritten Stand Admin über die Ernennung durch Anna.
        let third = try update(signedList[2].str("signed"))
        XCTAssertEqual(GroupAuth.chainOf(third.groupId, admin: bea.publicKey, founder: anna.publicKey, certs: third.auth?.certs ?? [])?.count, 1)
        // Ohne die Ernennung fehlt die Kette – nur wer die Gruppe schon kennt (ohne Kette), nimmt ihn an.
        var noCerts = third
        noCerts.auth?.certs = []
        XCTAssertFalse(GroupAuth.verify(noCerts, chain: true).isValid)
        XCTAssertTrue(GroupAuth.verify(noCerts, chain: false).isValid)
    }

    func testInviteLinkLikeGroupInviteKt() throws {
        let i = try vectors().dict("invite")
        let invite = GroupInvite(groupId: i.str("groupId"), secret: i.str("secret"), adminKey: i.str("adminKey"), name: i.str("name"))
        XCTAssertEqual(invite.toUri(), i.str("uri"))
        XCTAssertEqual(GroupInvite.parse(i.str("uri")), invite)
        XCTAssertEqual(GroupInvite.find("Komm dazu: \(i.str("uri")) bis bald"), invite)
        XCTAssertNil(GroupInvite.parse("meshup://join?g=kaputt&s=CwsLCwsLCwsLCwsLCwsLCw&a=B6N8"))
        XCTAssertNil(GroupInvite.parse("https://example.org"))
    }
}
