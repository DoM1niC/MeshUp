import XCTest
@testable import MeshUpCore

/// Anrufe auf allen Geräten eines Kontos und Pseudonyme auf allen eigenen Geräten Byte für Byte wie die App
/// (Vectors/kotlin-multidevice.json aus IosMultiDeviceVectorsTest.kt).
final class MultiDeviceVectorTests: XCTestCase {
    private let call = "3f2a9c1e-5b7d-4e21-9a0c-6d8e2f4b1a73"
    private let gid = "0b8a9c1e-1111-4222-8333-944445555666"

    private func entries(_ key: String) throws -> [String: Data] {
        var out = [String: Data]()
        for v in try Repo.json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-multidevice.json").list(key) { out[v.str("name")] = hex(v.str("hex")) }
        return out
    }

    private var devices: [PseudonymDevice] {
        [PseudonymDevice(delivery: Data(repeating: 0x61, count: 32), device: Data(repeating: 0x71, count: 32)),
         PseudonymDevice(delivery: Data(repeating: 0x62, count: 32), device: Data(repeating: 0x72, count: 32))]
    }

    func testDeviceCallSignals() throws {
        let all = try entries("signals")
        let cases: [(String, CallSignal)] = [
            ("device-idle", CallSignal(callId: call, type: CallSignal.deviceState, reason: CallSignal.deviceIdle)),
            ("device-busy", CallSignal(callId: call, type: CallSignal.deviceState, reason: CallSignal.deviceBusy)),
            ("device-declined", CallSignal(callId: call, type: CallSignal.deviceState, reason: CallSignal.deviceDeclined)),
            ("device-busy-group", CallSignal(callId: call, type: CallSignal.deviceState, reason: CallSignal.deviceBusy, groupId: gid)),
            ("end-elsewhere", CallSignal(callId: call, type: CallSignal.end, reason: CallSignal.reasonElsewhere)),
            ("end-declined-elsewhere", CallSignal(callId: call, type: CallSignal.end, reason: CallSignal.reasonDeclinedElsewhere)),
            ("end-busy", CallSignal(callId: call, type: CallSignal.end, reason: CallSignal.reasonBusy)),
            ("end-elsewhere-group", CallSignal(callId: call, type: CallSignal.end, reason: CallSignal.reasonElsewhere, groupId: gid)),
        ]
        XCTAssertEqual(Set(cases.map(\.0)), Set(all.keys))
        for (name, s) in cases {
            let bytes = try XCTUnwrap(all[name], name)
            XCTAssertEqual(s.encode().hex, bytes.hex, "\(name): schreiben")
            XCTAssertEqual(try CallSignal.decode(bytes), s, "\(name): lesen")
        }
    }

    func testPseudonymSync() throws {
        let all = try entries("syncs")
        let carl = try KeyPair.fromPrivate(Data(repeating: 0x52, count: 32))
        // Die Inhalte der Einträge, wie die App sie kodiert – geprüft wird hier die Hülle „pseudo“.
        guard case .device(.pseudonymSync(let items))? = try? Payload.decode(try XCTUnwrap(all["sync-items"])), items.items.count == 2 else {
            return XCTFail("sync-items")
        }
        let message = items.items[0].inner
        let reaction = items.items[1].inner
        guard case .message(let m) = try Payload.decode(message) else { return XCTFail("Nachricht") }
        XCTAssertEqual(m.text, "Hallo Wanderer")
        XCTAssertEqual(m.groupId, gid)
        guard case .reaction(let messageId, let emoji, let groupId, _) = try Payload.decode(reaction) else { return XCTFail("Reaktion") }
        XCTAssertEqual([messageId, emoji, groupId], ["m1", "👍", gid])
        let cases: [(String, PseudonymSync)] = [
            ("sync-items", PseudonymSync(items: [PseudonymItem(chat: gid, inner: message, from: carl.publicKey.hex), PseudonymItem(chat: gid, inner: reaction)],
                                         devices: devices)),
            ("sync-own", PseudonymSync(items: [PseudonymItem(chat: gid, inner: reaction)])),
            ("sync-devices", PseudonymSync(devices: devices)),
            ("sync-empty", PseudonymSync()),
        ]
        XCTAssertEqual(Set(cases.map(\.0)), Set(all.keys))
        for (name, s) in cases {
            let bytes = try XCTUnwrap(all[name], name)
            let payload = Payload.device(.pseudonymSync(s))
            XCTAssertEqual(try payload.encode().hex, bytes.hex, "\(name): schreiben")
            XCTAssertEqual(try Payload.decode(bytes), payload, "\(name): lesen")
            XCTAssertTrue(Messenger.ownOnly(payload), name)
        }
    }

    func testPseudonymTransfer() throws {
        let all = try entries("transfers")
        let pseudonym = try KeyPair.fromPrivate(Data(repeating: 0x51, count: 32))
        let group = try XCTUnwrap(all["group"])
        guard case .group(.update(let u)) = try Payload.decode(group) else { return XCTFail("Gruppenstand") }
        XCTAssertEqual(u.groupId, gid)
        XCTAssertEqual(u.name, "Wanderfreunde")
        XCTAssertEqual(u.anonymous, [pseudonym.publicKey])
        XCTAssertEqual(try Payload.group(.update(u)).encode().hex, group.hex)
        let cases: [(String, PseudonymTransfer)] = [
            ("offer", PseudonymTransfer(kind: PseudonymTransfer.offer, pseudonym: pseudonym.publicKey, privateKey: pseudonym.privateKey, name: "Wanderer",
                                        groupId: gid, createdAt: 1_791_727_400_000, group: group, disappearingMs: 86_400_000, devices: Array(devices.prefix(1)))),
            ("offer-plain", PseudonymTransfer(kind: PseudonymTransfer.offer, pseudonym: pseudonym.publicKey, privateKey: pseudonym.privateKey, groupId: gid,
                                              group: group)),
            ("accept", PseudonymTransfer(kind: PseudonymTransfer.accept, pseudonym: pseudonym.publicKey, delivery: Data(repeating: 0x62, count: 32))),
        ]
        XCTAssertEqual(Set(cases.map(\.0) + ["group"]), Set(all.keys))
        for (name, t) in cases {
            let bytes = try XCTUnwrap(all[name], name)
            XCTAssertEqual(t.encode().hex, bytes.hex, "\(name): schreiben")
            XCTAssertEqual(try PseudonymTransfer.decode(bytes), t, "\(name): lesen")
        }
    }
}
