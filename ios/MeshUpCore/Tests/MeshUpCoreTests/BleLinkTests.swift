import XCTest
@testable import MeshUpCore

/// Regeln des Bluetooth-Transports (wie BleTransport und ConnectSchedule der App).
final class BleLinkTests: XCTestCase {
    func testServiceDataLikeAndroid() throws {
        // ByteBuffer.allocate(10).put(shortId.hexToBytes()).putShort(psm.toShort()) der App.
        let data = Data([0x01, 0x23, 0x45, 0x67, 0x89, 0xab, 0xcd, 0xef, 0x00, 0xc1])
        let parsed = try XCTUnwrap(BleLink.parse(data))
        XCTAssertEqual(parsed.shortId, "0123456789abcdef")
        XCTAssertEqual(parsed.psm, 0xc1)
        XCTAssertEqual(BleLink.encode(shortId: "0123456789abcdef", psm: 0xc1), data)
        // PSM über 0x7fff (putShort schreibt das Bitmuster, die App liest es mit „and 0xffff“ zurück).
        XCTAssertEqual(BleLink.parse(Data(repeating: 0, count: 8) + Data([0x80, 0x25]))?.psm, 0x8025)
        XCTAssertNil(BleLink.parse(Data(repeating: 1, count: 9)))
        XCTAssertNil(BleLink.parse(Data(repeating: 1, count: 8) + Data([0, 0])))
        XCTAssertNil(BleLink.encode(shortId: "zz", psm: 1))
    }

    func testScheduleLikeConnectSchedule() {
        XCTAssertEqual(BleLink.backoff(0), 5_000)
        XCTAssertEqual(BleLink.backoff(1), 10_000)
        XCTAssertEqual(BleLink.backoff(4), 80_000)
        XCTAssertEqual(BleLink.backoff(5), 120_000)
        XCTAssertEqual(BleLink.backoff(50), 120_000)
        // Wer zuerst wählt, wartet nur die Frist; der andere ab dem Finden 6 s.
        XCTAssertEqual(BleLink.dueAt(lastAttempt: 0, failures: 0, firstSeen: 100_000, initiateFirst: true), 5_000)
        XCTAssertEqual(BleLink.dueAt(lastAttempt: 0, failures: 0, firstSeen: 100_000, initiateFirst: false), 106_000)
        XCTAssertEqual(BleLink.dueAt(lastAttempt: 200_000, failures: 2, firstSeen: 100_000, initiateFirst: false), 220_000)
        XCTAssertTrue(BleLink.initiatesFirst(my: "0123", other: "abcd"))
        XCTAssertFalse(BleLink.initiatesFirst(my: "abcd", other: "0123"))
    }
}
