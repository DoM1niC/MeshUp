import Foundation
import XCTest
@testable import MeshUpCore

/// Feed-Signaturen eines Zweitgeräts (IosFeedDeviceVectorsTest.kt → Vectors/kotlin-feed-device.json): iOS signiert als Zweitgerät
/// Byte für Byte wie die App (Geräteschlüssel, signer, eigene Liste) und erkennt solche Signaturen an – nur, wenn das Gerät in der
/// gültigen Liste des Kontos steht und nicht widerrufen ist.
final class FeedDeviceSignatureTests: XCTestCase {
    private var v: [String: Any] { get throws { try Repo.json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-feed-device.json") } }

    private func fill(_ n: Int, _ b: UInt8) -> Data { Data(repeating: b, count: n) }

    func testSecondarySignsAndVerifiesLikeTheApp() throws {
        let v = try v
        let a = v.str("account")
        let device = try KeyPair.fromPrivate(fill(32, 0x21))
        XCTAssertEqual(device.publicKey.hex, v.str("device"))
        let list = SignedDeviceList(body: hex(v.dict("list").str("body")), sig: hex(v.dict("list").str("sig")))
        let at = v.int("at")
        let post = FeedAuth.message(author: a, id: "p-d1", sentAt: at, text: "Vom Tablet", images: [], file: nil, reply: nil, quote: nil, poll: nil)
        XCTAssertEqual(post.hex, v.str("postMessage"))
        let comment = FeedAuth.message(author: a, id: "c-d1", sentAt: at + 1_000, text: "Antwort vom Tablet", images: [], file: nil,
                                       reply: FeedRef(author: v.str("other"), id: "p-x"), quote: nil, poll: nil)
        XCTAssertEqual(comment.hex, v.str("commentMessage"))
        // Signieren wie die App (fester Zufall): dieselben Bytes.
        let postAuth = try XCTUnwrap(try FeedAuth.sign(author: a, message: post, keys: device, ownList: list, random: fill(64, 0x51)))
        XCTAssertEqual(postAuth.encoded.hex, v.str("postAuth"))
        let commentAuth = try XCTUnwrap(try FeedAuth.sign(author: a, message: comment, keys: device, ownList: list, random: fill(64, 0x52)))
        XCTAssertEqual(commentAuth.encoded.hex, v.str("commentAuth"))
        XCTAssertNil(try FeedAuth.sign(author: a, message: post, keys: device), "ohne Liste signiert ein Gerät nicht")
        // Prüfen: gilt, aber nicht für ein widerrufenes Gerät.
        XCTAssertTrue(FeedAuth.verify(author: a, auth: FeedSignature.decode(hex(v.str("postAuth"))), message: post))
        XCTAssertTrue(FeedAuth.verify(author: a, auth: FeedSignature.decode(hex(v.str("commentAuth"))), message: comment))
        XCTAssertFalse(FeedAuth.verify(author: a, auth: postAuth, message: post, isRevokedDevice: { $0 == device.publicKey.hex }))
        XCTAssertFalse(FeedAuth.verify(author: a, auth: postAuth, message: comment))
        for bad in v.list("invalid") {
            XCTAssertFalse(FeedAuth.verify(author: a, auth: FeedSignature.decode(hex(bad.str("auth"))), message: post), bad.str("name"))
        }
    }

    /// Ein Zweitgerät postet: signiert mit dem Geräteschlüssel samt Liste; ein Kontakt erkennt den Beitrag als signiert an.
    func testSecondaryPostIsSignedWithDeviceAndList() async throws {
        let accountKeys = KeyPair.generate()
        let device = KeyPair.generate()
        let main = try Messenger(identity: accountKeys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await main.ensureOwnList()
        let proof = try DeviceListBody.proof(deviceKeys: device, account: accountKeys.publicKey)
        let added = await main.addOwnDevice(key: device.publicKey, kind: DeviceListBody.tablet, proof: proof)
        let list = try XCTUnwrap(added)
        let sec = try Messenger(identity: device, account: accountKeys.publicKey.hex, mailboxSecret: Crypto.randomBytes(32),
                                configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        sec.store.applyDeviceList(list, devices: list.devices, newlyRevoked: [], wasDevice: [])
        let primary = await sec.isPrimary
        XCTAssertFalse(primary)
        let id = try await sec.postToFeed(text: "Vom Tablet")
        let row = try XCTUnwrap(sec.store.feedRow(accountKeys.publicKey.hex, id))
        let auth = try XCTUnwrap(row.post.auth)
        XCTAssertEqual(auth.signer, device.publicKey)
        XCTAssertEqual(auth.list, SignedDeviceList(body: list.body, sig: list.sig))
        XCTAssertTrue(FeedAuth.verify(author: accountKeys.publicKey.hex, auth: auth, message: FeedAuth.message(author: accountKeys.publicKey.hex, of: row.post)))
    }
}
