import XCTest
@testable import MeshUpCore

/// Verbundene Netze (Networks/): alle net-*-Vektoren der App (relay/test/vectors/kotlin.json, GatewayVectorsTest.kt) lesen und
/// Byte für Byte gleich wieder schreiben – Payloads, NetBatch und die Frames zur Bridge.
final class NetVectorTests: XCTestCase {
    private var payloads: [[String: Any]] { (try? Repo.kotlinVectors.list("payloads")) ?? [] }

    func testAllNetPayloadsRoundTrip() throws {
        let net = payloads.filter { $0.str("name").hasPrefix("net-") }
        XCTAssertGreaterThanOrEqual(net.count, 50)
        for v in net {
            let name = v.str("name")
            let bytes = hex(v.str("hex"))
            let p = try Payload.decode(bytes)
            guard case .net = p else { return XCTFail("\(name): \(p)") }
            XCTAssertEqual(p.typeName, (v["json"] as? [String: Any])?["#type"] as? String, name)
            XCTAssertEqual(try p.encode(), bytes, name)
        }
    }

    func testBatchUnpacksIntoPayloads() throws {
        let v = try XCTUnwrap(payloads.first { $0.str("name") == "net-batch" })
        guard case .net(.batch(let items)) = try Payload.decode(hex(v.str("hex"))) else { return XCTFail("net-batch") }
        let parts = NetPayload.unpack(items)
        XCTAssertEqual(parts.count, 2)
        guard case .net(.state(let s)) = try Payload.decode(parts[0]) else { return XCTFail("net-batch[0]") }
        XCTAssertEqual(s.state, "CONNECTED")
        guard case .net(.chatGone(let chatId, _)) = try Payload.decode(parts[1]) else { return XCTFail("net-batch[1]") }
        XCTAssertEqual(chatId, "x:6f968465:chat1")
        XCTAssertEqual(NetPayload.pack(parts), items)
        // Abgeschnittenes am Ende fällt weg.
        XCTAssertEqual(NetPayload.unpack(items.dropLast(3)).count, 1)
        XCTAssertEqual(NetPayload.unpack(Data([0, 0])).count, 0)
    }

    func testEventInnerAndSendInner() throws {
        let ev = try XCTUnwrap(payloads.first { $0.str("name") == "net-ev" })
        guard case .net(.event(let e)) = try Payload.decode(hex(ev.str("hex"))), let inner = e.inner else { return XCTFail("net-ev") }
        guard case .message(let m) = try Payload.decode(inner) else { return XCTFail("net-ev.inner") }
        XCTAssertEqual(m.id, e.eventId)
        XCTAssertEqual(m.text, "Hallo 👋 – Grüße")
        let send = try XCTUnwrap(payloads.first { $0.str("name") == "net-send" })
        guard case .net(.send(let s)) = try Payload.decode(hex(send.str("hex"))) else { return XCTFail("net-send") }
        guard case .message(let sm) = try Payload.decode(s.inner) else { return XCTFail("net-send.inner") }
        XCTAssertEqual(sm.id, s.txn)
        XCTAssertEqual(sm.replyTo, e.eventId)
    }

    func testGroupInviteFromInner() throws {
        let v = try XCTUnwrap(payloads.first { $0.str("name") == "msg-group-invite" })
        let invite = try XCTUnwrap(NetGroupInvite.from(inner: hex(v.str("hex"))))
        let json = try XCTUnwrap((v["json"] as? [String: Any])?["groupInvite"] as? [String: Any])
        XCTAssertEqual(invite.jid, json.str("jid"))
        XCTAssertEqual(invite.code, json.str("code"))
        XCTAssertEqual(invite.name, json["name"] as? String)
    }

    func testFramesRoundTrip() throws {
        let frames = try Repo.kotlinVectors.list("frames").filter { $0.str("name").hasPrefix("net-") }
        XCTAssertEqual(frames.count, 6)
        for f in frames {
            let name = f.str("name")
            let bytes = hex(f.str("hex"))
            switch name {
            case "net-signal":
                let s = try NetSignal.decode(bytes)
                XCTAssertTrue(s.typing)
                XCTAssertEqual(s.timeoutMs, 6000)
                XCTAssertEqual(s.encode(), bytes, name)
            case let n where n.hasPrefix("net-presence"):
                XCTAssertEqual(try NetPresence.decode(bytes).encode(), bytes, name)
            case let n where n.hasPrefix("net-watch"):
                let w = try NetWatch.decode(bytes)
                XCTAssertEqual(w.watching, name == "net-watch-on")
                XCTAssertEqual(w.encode(), bytes, name)
            default:
                XCTFail(name)
            }
        }
    }
}
