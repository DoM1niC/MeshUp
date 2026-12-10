import Foundation
import XCTest
@testable import MeshUpCore

/// Communitys und Feed gegen Vectors/kotlin-social.json (IosSocialVectorsTest.kt): alle Inhalte lesen und Byte für Byte wieder
/// schreiben, Community-ID, kanonische Bodies, Ernennungen und Signaturen, dieselben Stände mit festem Zufall selbst signieren,
/// Community-Link, Feed-Signaturen.
final class SocialVectorTests: XCTestCase {
    private func vectors() throws -> [String: Any] { try Repo.socialVectors }

    private func community(_ hexString: String) throws -> CommunityUpdate {
        guard case .community(.update(let c)) = try Payload.decode(hex(hexString)) else { throw ProtocolError("kein Community-Stand") }
        return c
    }

    private func bytes(_ n: Int, _ f: (Int) -> Int) -> Data { Data((0..<n).map { UInt8(truncatingIfNeeded: f($0)) }) }

    func testAllPayloadsSurviveByteForByte() throws {
        for p in try vectors().list("payloads") {
            let name = p.str("name")
            let decoded = try Payload.decode(hex(p.str("hex")))
            XCTAssertEqual(try decoded.encode().hex, p.str("hex"), name)
            switch decoded {
            case .community: XCTAssertTrue(name.hasPrefix("community") || name.hasPrefix("tally"), name)
            case .feed: XCTAssertTrue(name.hasPrefix("feed"), name)
            case .message(let m):
                XCTAssertTrue(name.hasPrefix("msg"), name)
                if name == "msg-tally" { XCTAssertTrue(m.tally) }
                if name.hasPrefix("msg-community-invite") { XCTAssertNotNil(m.communityInvite) }
            case .group(.update(let u)):
                XCTAssertEqual(name, "group-with-community")
                XCTAssertEqual(u.community?.name, "Nachbarschaft Süd")
            case .group(.join(let r)):
                XCTAssertEqual(name, "join-community")
                XCTAssertNotNil(r.community)
                XCTAssertNotNil(r.proof)
            default: XCTFail("\(name): unerwarteter Typ \(decoded.typeName)")
            }
        }
    }

    func testDecodedFieldsOfFeedPayloads() throws {
        let all = Dictionary(uniqueKeysWithValues: try vectors().list("payloads").map { ($0.str("name"), $0.str("hex")) })
        guard case .feed(.post(let post)) = try Payload.decode(hex(all["feed-post"]!)) else { return XCTFail("feed-post") }
        XCTAssertEqual(post.text, "Hallo #Welt")
        XCTAssertEqual(post.images.count, 1)
        XCTAssertEqual(post.poll?.options.count, 3)
        XCTAssertEqual(post.poll?.multi, true)
        XCTAssertEqual(post.photos.count, 2)
        XCTAssertEqual(post.allImages.count, 2)
        guard case .feed(.post(let comment)) = try Payload.decode(hex(all["feed-post-comment-relayed"]!)) else { return XCTFail("Kommentar") }
        XCTAssertEqual(comment.author?.name, "Bea")
        XCTAssertNotNil(comment.auth?.list)
        XCTAssertNotNil(comment.quote)
        guard case .feed(.vote(_, _, let option, _, let options)) = try Payload.decode(hex(all["feed-vote"]!)) else { return XCTFail("Stimme") }
        XCTAssertEqual(option, 0)
        XCTAssertEqual(options, [0, 2])
        guard case .feed(.own(let muted, let seenAt, let follower)) = try Payload.decode(hex(all["feed-own-minimal"]!)) else { return XCTFail("own") }
        XCTAssertNil(muted)
        XCTAssertEqual(seenAt, 0)
        XCTAssertNil(follower)
        guard case .community(.tally(let t)) = try Payload.decode(hex(all["tally"]!)) else { return XCTFail("tally") }
        XCTAssertEqual(t.reactions.map(\.n), [12, 3])
        XCTAssertEqual(t.votes, [4, 0, 9])
        XCTAssertEqual(t.voters, 11)
    }

    func testCommunityIdCertsAndSignatures() throws {
        let v = try vectors()
        let keys = v.dict("keys"), c = v.dict("community")
        let anna = try keyPair(keys.str("anna")), bea = try keyPair(keys.str("bea"))
        let nonce = hex(keys.str("nonce")), random = hex(keys.str("random"))
        let cid = CommunityCodec.communityId(founder: anna.publicKey, nonce: nonce)
        XCTAssertEqual(cid, c.str("communityId"))
        XCTAssertEqual(GroupStateCodec.idBytes(cid).hex, c.str("idBytes"))
        XCTAssertTrue(CommunityCodec.binds(cid, founder: anna.publicKey, nonce: nonce))
        XCTAssertFalse(CommunityCodec.binds(cid, founder: bea.publicKey, nonce: nonce))
        // Eine Community-ID ist nie die Gruppen-ID desselben Gründers mit demselben Zufall (eigenes Etikett).
        XCTAssertNotEqual(cid, GroupStateCodec.groupId(founder: anna.publicKey, nonce: nonce))
        XCTAssertEqual(CommunityCodec.certMessage(cid, admin: bea.publicKey, by: anna.publicKey).hex, c.str("certMessage"))
        XCTAssertEqual(try CommunityCodec.cert(cid, admin: bea.publicKey, by: anna.publicKey, keys: anna, random: random).sig.hex, c.str("certSig"))
        let first = try community(try XCTUnwrap(c.list("bodies").first { $0.str("name") == "first" }).str("payload"))
        XCTAssertEqual(try CommunityCodec.signState(first, by: anna.publicKey, keys: anna, format: 1, random: random).hex, c.str("stateSig"))
        XCTAssertEqual(try CommunityCodec.signState(first, by: anna.publicKey, keys: anna, format: 2, random: random).hex, c.str("stateSig2"))
    }

    func testCanonicalBodiesOfBothFormats() throws {
        for b in try vectors().dict("community").list("bodies") {
            let name = b.str("name")
            let c = try community(b.str("payload"))
            let by = hex(b.str("by"))
            XCTAssertEqual(CommunityCodec.body(c, by: by, format: 1).hex, b.str("body1"), "\(name): Body 1")
            XCTAssertEqual(CommunityCodec.body(c, by: by, format: 2).hex, b.str("body2"), "\(name): Body 2")
            XCTAssertEqual(CommunityCodec.stateMessage(c, by: by, format: 1).hex, b.str("message1"), "\(name): Nachricht 1")
            XCTAssertEqual(CommunityCodec.stateMessage(c, by: by, format: 2).hex, b.str("message2"), "\(name): Nachricht 2")
            XCTAssertEqual(CommunityCodec.needsFormat2(c), b["needsFormat2"] as? Bool, name)
            XCTAssertEqual(try Payload.community(.update(c.bare)).encode().hex, b.str("bare"), "\(name): ohne Bilder")
        }
    }

    /// Dieselben Stände mit festem Zufall selbst signiert – Byte für Byte wie die App, dazu die Prüfung samt Kette.
    func testSignedStatesMatchAndVerify() throws {
        let v = try vectors()
        let keys = v.dict("keys")
        let anna = try keyPair(keys.str("anna")), bea = try keyPair(keys.str("bea"))
        let nonce = hex(keys.str("nonce")), random = hex(keys.str("random"))
        let signed = Dictionary(uniqueKeysWithValues: v.dict("community").list("signed").map { ($0.str("name"), $0) })
        func unsigned(_ name: String) throws -> CommunityUpdate { try community(signed[name]!.str("unsigned")) }
        func check(_ name: String, _ s: CommunityAuth.Signed?) throws {
            let s = try XCTUnwrap(s, name)
            XCTAssertEqual(try Payload.community(.update(s.update)).encode().hex, signed[name]!.str("signed"), "Stand \(name)")
            XCTAssertEqual(s.update.auth?.by?.hex, signed[name]!.str("by"))
            XCTAssertEqual(CommunityAuth.verify(s.update, chain: true), .valid(by: signed[name]!.str("by"), chained: true), name)
        }
        let s1 = try CommunityAuth.sign(unsigned("1"), founder: anna.publicKey, nonce: nonce, keys: anna, known: [], random: { random })
        try check("1", s1)
        let s2 = try CommunityAuth.sign(unsigned("2"), founder: anna.publicKey, nonce: nonce, keys: anna, known: s1!.certs, random: { random })
        try check("2", s2)
        let s3 = try CommunityAuth.sign(unsigned("3"), founder: anna.publicKey, nonce: nonce, keys: bea, known: s2!.certs, random: { random })
        try check("3", s3)
        let sd = try CommunityAuth.sign(unsigned("dissolved"), founder: anna.publicKey, nonce: nonce, keys: anna, known: s2!.certs, random: { random })
        try check("dissolved", sd)
        // Verändert, ohne Kette bzw. von jemandem, der kein Admin ist: nicht gültig.
        var forged = s3!.update
        forged.name = "Fremd"
        XCTAssertFalse(CommunityAuth.verify(forged, chain: false).isValid)
        var noChain = s3!.update
        noChain.auth?.certs = []
        XCTAssertTrue(CommunityAuth.verify(noChain, chain: false).isValid)
        XCTAssertFalse(CommunityAuth.verify(noChain, chain: true).isValid)
        XCTAssertNil(try CommunityAuth.sign(unsigned("1"), founder: anna.publicKey, nonce: nonce, keys: bea, known: [], random: { random }))
        // Eine Ernennung aus einer Gruppe taugt nicht für die Community (anderes Etikett).
        var groupCert = s3!.update
        groupCert.auth?.certs = [try GroupStateCodec.cert(groupCert.communityId, admin: bea.publicKey, by: anna.publicKey, keys: anna, random: random)]
        XCTAssertFalse(CommunityAuth.verify(groupCert, chain: true).isValid)
    }

    func testCommunityLink() throws {
        let l = try vectors().dict("community").dict("link")
        let link = try XCTUnwrap(CommunityLink.parse(l.str("uri")))
        XCTAssertEqual(link.communityId, l.str("communityId"))
        XCTAssertEqual(link.groupId, l.str("groupId"))
        XCTAssertEqual(link.secret, l.str("secret"))
        XCTAssertEqual(link.adminKey, l.str("adminKey"))
        XCTAssertEqual(link.name, l.str("name"))
        XCTAssertEqual(link.toUri(), l.str("uri"))
        XCTAssertEqual(CommunityLink.find(l.str("inviteText")), link)
        XCTAssertEqual(CommunityLink.parse(l.str("uri").replacingOccurrences(of: "meshup://community", with: "MESHUP://Community")), link)
        XCTAssertEqual(link.group.groupId, l.str("groupId"))
        // Gruppenlink ist kein Community-Link und umgekehrt; dieselbe ID für Community und Gruppe taugt nicht.
        XCTAssertNil(CommunityLink.parse(link.group.toUri()))
        XCTAssertNil(GroupInvite.parse(link.toUri()))
        var same = link
        same.groupId = same.communityId
        XCTAssertNil(CommunityLink.parse(same.toUri()))
        XCTAssertNil(CommunityLink.parse(l.str("uri").replacingOccurrences(of: "&s=", with: "&s=AA")))
    }

    func testFeedSignatures() throws {
        let v = try vectors()
        let keys = v.dict("keys"), f = v.dict("feed")
        let anna = try keyPair(keys.str("anna")), bea = try keyPair(keys.str("bea")), carl = try keyPair(keys.str("carl"))
        let random = hex(keys.str("random"))
        let annaHex = anna.publicKey.hex, beaHex = bea.publicKey.hex
        let v0: Int64 = 1_700_000_000_000
        let jpeg = Data([0xFF, 0xD8, 0xFF, 0xE0, 0, 16, 74, 70, 73, 70, 0, 1, 0xFF, 0xD9])
        let image2 = Data([0xFF, 0xD8, 1, 2, 3, 0xFF, 0xD9])
        let offer = FileOffer(fileId: bytes(16) { $0 * 7 - 60 }, name: "Feed_7d4b.mp4", mime: "video/mp4", size: 4_718_592, chunkSize: 262_144,
                              key: bytes(32) { $0 * 3 }, hashes: bytes(64) { $0 + 100 }, thumbnail: jpeg)
        var photo = offer
        photo.fileId = Data(repeating: 0x41, count: 16)
        let poll = FeedPoll(options: ["Ja", "Nein", "Vielleicht 🤔"], endsAt: v0 + 86_400_000, multi: true)
        let messages: [String: Data] = [
            "plain": FeedAuth.message(author: annaHex.uppercased(), id: "p-1", sentAt: v0, text: "Hallo #Welt", images: [], file: nil, reply: nil, quote: nil),
            "no-text": FeedAuth.message(author: annaHex, id: "p-2", sentAt: v0 + 1, text: nil, images: [jpeg, image2], file: nil, reply: nil, quote: nil),
            "video": FeedAuth.message(author: annaHex, id: "p-3", sentAt: v0 + 2, text: "Clip", images: [], file: offer, reply: nil, quote: nil),
            "comment": FeedAuth.message(author: beaHex, id: "c-1", sentAt: v0 + 3, text: "Schön 😀", images: [], file: nil,
                                        reply: FeedRef(author: annaHex, id: "p-1"), quote: FeedRef(author: carl.publicKey.hex, id: "c-0")),
            "poll": FeedAuth.message(author: annaHex, id: "p-4", sentAt: v0 + 4, text: "Grillen?", images: [], file: nil, reply: nil, quote: nil, poll: poll),
            "poll-single": FeedAuth.message(author: annaHex, id: "p-5", sentAt: v0 + 5, text: "Wann?", images: [], file: nil, reply: nil, quote: nil,
                                            poll: FeedPoll(options: ["Sa", "So"], endsAt: 0, multi: false, closedAt: v0 + 9)),
            "photos": FeedAuth.message(author: annaHex, id: "p-6", sentAt: v0 + 6, text: nil, images: [jpeg], file: nil, reply: nil, quote: nil, photos: [photo]),
        ]
        for a in f.list("auth") { XCTAssertEqual(messages[a.str("name")]?.hex, a.str("message"), a.str("name")) }
        let postMessage = FeedAuth.message(author: annaHex, id: "p-1", sentAt: v0, text: "Hallo #Welt", images: [jpeg, image2], file: nil,
                                           reply: nil, quote: nil, poll: poll)
        XCTAssertEqual(postMessage.hex, f.str("postMessage"))
        let auth = try XCTUnwrap(try FeedAuth.sign(author: annaHex, message: postMessage, keys: anna, random: random))
        XCTAssertEqual(auth.sig.hex, f.str("postSig"))
        XCTAssertTrue(FeedAuth.verify(author: annaHex, auth: auth, message: postMessage))
        XCTAssertTrue(FeedAuth.verify(author: annaHex.uppercased(), auth: FeedSignature.decode(auth.encoded), message: postMessage))
        XCTAssertFalse(FeedAuth.verify(author: beaHex, auth: auth, message: postMessage))
        XCTAssertNil(try FeedAuth.sign(author: annaHex, message: postMessage, keys: bea))
        // Die Signatur des Beitrags im Umschlag passt zu seinen Feldern; das Abbild im geteilten Beitrag auch.
        let all = Dictionary(uniqueKeysWithValues: v.list("payloads").map { ($0.str("name"), $0.str("hex")) })
        guard case .feed(.post(let post)) = try Payload.decode(hex(all["feed-post"]!)),
              case .feed(.post(let boost)) = try Payload.decode(hex(all["feed-post-boost"]!)) else { return XCTFail("Beiträge") }
        XCTAssertEqual(post.auth?.sig.hex, f.str("postSig"))
        XCTAssertFalse(FeedAuth.verify(author: annaHex, auth: post.auth, message: FeedAuth.message(author: annaHex, of: post)), "Fotos signiert")
        var unsignedPhotos = post
        unsignedPhotos.photos = []
        XCTAssertTrue(FeedAuth.verify(author: annaHex, auth: post.auth, message: FeedAuth.message(author: annaHex, of: unsignedPhotos)))
        var original = try XCTUnwrap(boost.boost)
        original.photos = []
        XCTAssertTrue(FeedAuth.verify(author: annaHex, auth: original.auth, message: FeedAuth.message(of: original)), "vorzeitiges Ende nicht signiert")
        // Kommentar mit fremdem signer, signiert vom Konto: Die Signatur gilt nur für den genannten signer (siehe
        // FeedDeviceSignatureTests für echte Gerätesignaturen).
        guard case .feed(.post(let comment)) = try Payload.decode(hex(all["feed-post-comment-relayed"]!)) else { return XCTFail("Kommentar") }
        XCTAssertEqual(comment.auth?.sig.hex, f.str("commentSig"))
        XCTAssertFalse(FeedAuth.verify(author: beaHex, auth: comment.auth, message: FeedAuth.message(author: beaHex, of: comment)))
        var own = comment.auth!
        own.signer = nil
        own.list = nil
        XCTAssertTrue(FeedAuth.verify(author: beaHex, auth: own, message: FeedAuth.message(author: beaHex, of: comment)))
    }
}
