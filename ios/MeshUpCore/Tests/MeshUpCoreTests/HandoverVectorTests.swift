import Foundation
import XCTest
@testable import MeshUpCore

/// Hauptgerät übertragen und übernehmen gegen die App (IosHandoverVectorsTest.kt → Vectors/kotlin-handover.json): Listen der
/// Übertragung und der Übernahme Byte für Byte (auch die Fälle, die nicht passen), Version einer Übernahme, die Nachrichten
/// HANDOVER_*, HandoverExtras als JSON, Namen nach einer Übertragung und die Antworten beim Klären abgebrochener Versuche.
final class HandoverVectorTests: XCTestCase {
    private var v: [String: Any] { get throws { try Repo.json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-handover.json") } }

    private func fill(_ n: Int, _ b: UInt8) -> Data { Data(repeating: b, count: n) }

    func testKeys() throws {
        let v = try v
        XCTAssertEqual(try KeyPair.fromPrivate(fill(32, 0x11)).publicKey.hex, v.str("account"))
        XCTAssertEqual(try KeyPair.fromPrivate(fill(32, 0x12)).publicKey.hex, v.str("tablet"))
        XCTAssertEqual(try KeyPair.fromPrivate(fill(32, 0x13)).publicKey.hex, v.str("laptop"))
        XCTAssertEqual(try KeyPair.fromPrivate(fill(32, 0x14)).publicKey.hex, v.str("fresh"))
        // Die Grundlage liest und schreibt der iOS-Core gleich.
        XCTAssertEqual(try DeviceListBody.decode(hex(v.str("current"))).encode().hex, v.str("current"))
    }

    func testTransferBodies() throws {
        let v = try v
        let proof = hex(v.str("proof"))
        let at = v.int("at")
        let cases = v.list("transfer")
        XCTAssertEqual(cases.count, 8)
        for c in cases {
            let name = c.str("name")
            let base = try DeviceListBody.decode(hex(c.str("base")))
            let known = (c["knownRevoked"] as? [String] ?? []).map(hex)
            let body = Handover.transferBody(base, target: hex(c.str("target")), newKey: hex(c.str("newKey")), newProof: proof, now: at,
                                             knownRevoked: known)
            XCTAssertEqual(body?.encode().hex, c["body"] as? String, name)
        }
        // Der Fall mit Inhalt: A wechselt aufs Tablet, das bisherige Hauptgerät heißt frisch, das Tablet ist widerrufen.
        let main = try XCTUnwrap(cases.first { $0.str("name") == "transfer" })
        let body = try DeviceListBody.decode(hex(main.str("body")))
        XCTAssertEqual(body.version, 8)
        XCTAssertTrue(body.revoked.contains(hex(v.str("tablet"))))
        XCTAssertEqual(body.devices.first { $0.primary }?.kind, DeviceListBody.tablet)
        XCTAssertEqual(body.devices.first { $0.key == hex(v.str("fresh")) }?.kind, DeviceListBody.phone)
        let capped = try XCTUnwrap(cases.first { $0.str("name") == "revoked-capped" })
        XCTAssertEqual(try DeviceListBody.decode(hex(capped.str("body"))).revoked.count, DeviceListRules.maxRevoked)
    }

    func testBecomePrimaryBodies() throws {
        let v = try v
        let account = hex(v.str("account"))
        let at = v.int("at")
        let cases = v.list("becomePrimary")
        XCTAssertEqual(cases.count, 4)
        for c in cases {
            let name = c.str("name")
            let base = try (c["base"] as? String).map { try DeviceListBody.decode(hex($0)) }
            let version = c.int("version")
            XCTAssertEqual(Handover.takeoverVersion(known: base?.version ?? 0, now: at), version, name)
            let body = Handover.becomePrimaryBody(base: base, account: account, kind: Int(c.int("kind")), addedAt: c.int("addedAt"),
                                                  previous: (c["previous"] as? String).map(hex), version: version, now: at)
            XCTAssertEqual(body.encode().hex, c.str("body"), name)
        }
    }

    func testTakeoverVersion() throws {
        for c in try v.list("takeoverVersion") {
            XCTAssertEqual(Handover.takeoverVersion(known: c.int("known"), now: c.int("now")), c.int("version"), "\(c)")
        }
    }

    func testMessagesByteForByte() throws {
        let v = try v
        let sid = fill(16, 0x0d)
        let body = hex(v.str("current"))
        let sig = fill(64, 0x5e)
        func message(_ t: Int, list: Bool = false, key: Bool = false, push: String? = nil, extra: String? = nil) -> PairMessage {
            var m = PairMessage(t, sid: sid, extra: extra)
            if list {
                m.listBody = body
                m.listSig = sig
            }
            if key { m.key = fill(32, 0x11) }
            m.push = push
            return m
        }
        let full = try XCTUnwrap(v.list("extras").first { $0.str("name") == "full" }).str("json")
        let mine: [String: PairMessage] = [
            "handover-offer": message(Handover.Kind.offer, list: true),
            "handover-accept": message(Handover.Kind.accept),
            "handover-key": message(Handover.Kind.key, list: true, key: true, push: "https://push.example/up/abc", extra: full),
            "handover-key-minimal": message(Handover.Kind.key, list: true, key: true),
            "handover-staged": message(Handover.Kind.staged, push: "https://push.example/up/def"),
            "handover-staged-minimal": message(Handover.Kind.staged),
            "handover-done": message(Handover.Kind.done),
            "handover-abort": message(Handover.Kind.abort),
            "handover-query": message(Handover.Kind.query),
        ]
        let list = v.list("messages")
        XCTAssertEqual(Set(list.map { $0.str("name") }), Set(mine.keys))
        for entry in list {
            let name = entry.str("name")
            let m = try XCTUnwrap(mine[name], name)
            XCTAssertEqual(PairProtocol.encode(m).hex, entry.str("hex"), name)
            let decoded = try XCTUnwrap(PairProtocol.decode(hex(entry.str("hex"))), name)
            XCTAssertEqual(decoded, m, name)
            XCTAssertTrue(Handover.isHandover(decoded.t), name)
        }
    }

    /// JSON gleicher Bedeutung (die Reihenfolge der Felder ist beiden Seiten egal).
    private func sameJson(_ a: String, _ b: String, _ name: String) throws {
        let x = try JSONSerialization.jsonObject(with: Data(a.utf8)) as? NSDictionary
        let y = try JSONSerialization.jsonObject(with: Data(b.utf8)) as? NSDictionary
        XCTAssertEqual(x, y, name)
    }

    func testExtras() throws {
        let v = try v
        let tablet = v.str("tablet")
        let laptop = v.str("laptop")
        let mine: [String: HandoverExtras] = [
            "default": HandoverExtras(),
            "full": HandoverExtras(discoverable: false, discoveryPhone: "+491701234567", discoveryEmail: "anna@example.org",
                                   discoveryPhoneId: "p-1", discoveryEmailId: "e-2", discoveryNodes: ["node-a", "node-b"],
                                   names: [tablet: "Tablet – ä", laptop: "Laptop"]),
            "names-only": HandoverExtras(names: [tablet: "iPad"]),
            "phone-only": HandoverExtras(discoveryPhone: "+4930123"),
        ]
        let list = v.list("extras")
        XCTAssertEqual(Set(list.map { $0.str("name") }), Set(mine.keys))
        for e in list {
            let name = e.str("name")
            let extras = try XCTUnwrap(mine[name], name)
            try sameJson(extras.json(), e.str("json"), name)
            XCTAssertEqual(HandoverExtras.parse(e.str("json")), extras, name)
        }
        for p in v.list("extrasParsed") {
            let text = p.str("json")
            let parsed = HandoverExtras.parse(text)
            XCTAssertEqual(parsed != nil, p["valid"] as? Bool, text)
            if let parsed, let again = p["again"] as? String { try sameJson(parsed.json(), again, text) }
        }
    }

    func testNamesAfterTransfer() throws {
        let v = try v
        let names = v.dict("names")
        let before = try XCTUnwrap(names["before"] as? [String: String])
        let account = v.str("account")
        let tablet = v.str("tablet")
        let fresh = v.str("fresh")
        XCTAssertEqual(Handover.rekeyNames(before, account: account, moved: tablet, newKey: fresh, this: account, selfName: "Tablet neu"),
                       names["onTarget"] as? [String: String])
        var old = before
        old[account] = nil
        XCTAssertEqual(Handover.rekeyNames(old, account: account, moved: tablet, newKey: fresh, this: fresh, selfName: "Pixel 9"),
                       names["onOld"] as? [String: String])
    }

    func testRepliesWhenSettlingAborts() throws {
        let replies: [String: Handover.Reply] = [
            "NONE": .none, "COMMIT_AND_DONE": .commitAndDone, "DONE": .done, "ABORT": .abort, "FORGET": .forget, "LOST": .lost,
            "COMMIT": .commit, "DISCARD_AND_ABORT": .discardAndAbort, "STAGED": .staged,
        ]
        let list = try v.list("replies")
        XCTAssertEqual(list.count, 5 * 2 * 6)
        for r in list {
            let type = Int(r.int("type"))
            let matches = r["matches"] as? Bool ?? false
            let expected = try XCTUnwrap(replies[r.str("reply")], r.str("reply"))
            if r.str("side") == "old" {
                let phase = r.str("phase").isEmpty ? nil : try XCTUnwrap(Handover.OldPhase(rawValue: r.str("phase")))
                XCTAssertEqual(Handover.oldReply(phase, matches: matches, type: type), expected, "\(r)")
            } else {
                XCTAssertEqual(Handover.newReply(staged: r["staged"] as? Bool ?? false, matches: matches, type: type), expected, "\(r)")
            }
        }
    }
}
