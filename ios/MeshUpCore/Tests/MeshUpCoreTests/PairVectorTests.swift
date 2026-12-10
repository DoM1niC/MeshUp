import Foundation
import XCTest
@testable import MeshUpCore

/// Koppeln gegen die App (IosPairVectorsTest.kt → Vectors/kotlin-pair.json): mac von HELLO, Gerätenachweis, Code als Link und wie
/// er gelesen wird, Steuernachrichten Byte für Byte (samt HELLO mit Liste, die das neue Gerät prüft), PairContent und ein Manifest
/// im Modus „pair“.
final class PairVectorTests: XCTestCase {
    private var v: [String: Any] { get throws { try Repo.json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-pair.json") } }

    private func fill(_ n: Int, _ b: UInt8) -> Data { Data(repeating: b, count: n) }

    func testMacProofAndList() throws {
        let v = try v
        let account = hex(v.str("account"))
        let device = hex(v.str("device"))
        XCTAssertEqual(try KeyPair.fromPrivate(fill(32, 0x11)).publicKey, account)
        XCTAssertEqual(try KeyPair.fromPrivate(fill(32, 0x21)).publicKey, device)
        let secret = hex(v.str("secret"))
        // Am Android-Hauptgerät ist das Hauptgerät das Konto (D0 = A).
        XCTAssertEqual(PairProtocol.mac(secret: secret, account: account, primary: account, device: device).hex, v.str("mac"))
        XCTAssertTrue(DeviceListRules.verifyProof(device: device, account: account, proof: hex(v.str("proof"))))
        guard case .success(let list) = DeviceListRules.check(account: account.hex, body: hex(v.str("listBody")), sig: hex(v.str("listSig"))) else {
            return XCTFail("Liste ungültig")
        }
        XCTAssertTrue(list.devices.contains { $0.key == device.hex && !$0.primary && $0.kind == DeviceListBody.tablet })
        XCTAssertTrue(list.devices.contains { $0.key == account.hex && $0.primary })
    }

    func testCodesAsLinksAndParsed() throws {
        let v = try v
        for c in v.list("codes") {
            let code = PairCode(device: hex(c.str("device")), secret: hex(c.str("secret")), addresses: c["addresses"] as? [String] ?? [],
                                name: c.str("name"), kind: Int(c.int("kind")))
            XCTAssertEqual(code.toUri(), c.str("uri"))
            XCTAssertEqual(PairCode.parse(c.str("uri")), code)
            XCTAssertTrue(PairCode.looksLike(c.str("uri")))
        }
        for p in v.list("parsed") {
            let parsed = PairCode.parse(p.str("uri"))
            XCTAssertEqual(parsed != nil, p["valid"] as? Bool, p.str("uri"))
            guard let parsed else { continue }
            XCTAssertEqual(parsed.addresses, p["addresses"] as? [String], p.str("uri"))
            XCTAssertEqual(parsed.name, p.str("name"), p.str("uri"))
            XCTAssertEqual(parsed.kind, Int(p.int("kind")), p.str("uri"))
        }
    }

    func testContentWireValues() throws {
        let v = try v
        let wire = Dictionary(uniqueKeysWithValues: v.list("content").map { ($0.str("name"), Int($0.int("wire"))) })
        XCTAssertEqual(wire, ["PREVIEWS": PairContent.previews.wire, "FULL": PairContent.full.wire])
        XCTAssertEqual(PairContent.of(7), .previews, "Unbekanntes heißt Vorschaubilder")
    }

    func testMessagesByteForByte() throws {
        let v = try v
        let account = hex(v.str("account"))
        let device = hex(v.str("device"))
        let secret = hex(v.str("secret"))
        let proof = hex(v.str("proof"))
        let body = hex(v.str("listBody"))
        let sig = hex(v.str("listSig"))
        let at: Int64 = 1_791_727_402_000
        var hello = PairMessage(PairProtocol.Kind.hello, mac: PairProtocol.mac(secret: secret, account: account, primary: account, device: device),
                                name: "Anna", app: "ios-1.0")
        hello.listBody = body
        hello.listSig = sig
        var info = PairMessage(PairProtocol.Kind.info, name: "iPad", kind: DeviceListBody.tablet, app: "ios-1.0")
        info.proof = proof
        var partial = PairMessage(PairProtocol.Kind.info, name: "iPad", kind: DeviceListBody.tablet, size: 3 * 1024 * 1024, sid: fill(16, 9))
        partial.proof = proof
        var list = PairMessage(PairProtocol.Kind.list)
        list.listBody = body
        list.listSig = sig
        var fetch = PairMessage(PairProtocol.Kind.fetch)
        fetch.ids = ["m1", "m2", "m3"]
        let mine: [String: PairMessage] = [
            "hello": hello,
            "info": info,
            "info-partial": partial,
            "offer-previews": PairMessage(PairProtocol.Kind.offer, size: 12_345_678, sid: fill(16, 1), at: at, block: PairProtocol.minBlock,
                                          hashes: fill(64, 2), media: PairContent.previews.wire),
            "offer-full": PairMessage(PairProtocol.Kind.offer, size: 1_000_000_000, sid: fill(16, 1), at: at, block: PairProtocol.minBlock * 4,
                                      hashes: fill(32, 3), media: PairContent.full.wire),
            "staged": PairMessage(PairProtocol.Kind.staged),
            "list": list,
            "done": PairMessage(PairProtocol.Kind.done),
            "fetch": fetch,
            "cancel-declined": .cancel(PairProtocol.Reason.declined),
            "cancel-limit": .cancel(PairProtocol.Reason.limit),
            "cancel-bad-list": .cancel(PairProtocol.Reason.badList),
            "cancel-relay-only": .cancel(PairProtocol.Reason.relayOnly),
            "cancel-paused": .cancel(PairProtocol.Reason.paused),
        ]
        let entries = v.list("messages")
        XCTAssertEqual(Set(entries.map { $0.str("name") }), Set(mine.keys))
        for entry in entries {
            let name = entry.str("name")
            let m = try XCTUnwrap(mine[name], name)
            XCTAssertEqual(PairProtocol.encode(m).hex, entry.str("hex"), name)
            let decoded = try XCTUnwrap(PairProtocol.decode(hex(entry.str("hex"))), name)
            XCTAssertEqual(PairProtocol.encode(decoded).hex, entry.str("hex"), name)
        }
        // OFFER nennt den Inhalt.
        let offer = try XCTUnwrap(PairProtocol.decode(hex(try XCTUnwrap(entries.first { $0.str("name") == "offer-full" }).str("hex"))))
        XCTAssertEqual(PairContent.of(offer.media), .full)
    }

    /// Manifest einer Kopplungsdatei der App (Modus „pair“) – iOS liest es; die ganze Datei samt Room-Datenbank übernimmt
    /// AndroidPairImportTests (Vectors/kotlin-pair-room.json).
    func testPairManifestReads() throws {
        let v = try v
        let m = try JSONDecoder().decode(BackupManifest.self, from: Data(v.str("manifest").utf8))
        XCTAssertEqual(m.mode, PairingArchive.mode)
        XCTAssertEqual(m.publicKey, v.str("account"))
        XCTAssertFalse(m.media)
        XCTAssertFalse(m.isIOS)
    }
}
