import Foundation
import XCTest
@testable import MeshUpCore

/// QR-Code „Mit bestehendem Konto verknüpfen“: meshup://pair?v=1&d=…&s=…&a=…&n=…&k=… (PairCodeTest der App).
final class PairCodeTests: XCTestCase {
    private let device = Data((0..<32).map { UInt8(truncatingIfNeeded: $0 * 7 + 1) })
    private let secret = Data((0..<16).map { UInt8(truncatingIfNeeded: 200 + $0) })

    private func b64(_ data: Data) -> String { MoveCode.encode(data) }

    func testRoundTrip() throws {
        let code = PairCode(device: device, secret: secret, addresses: ["192.168.1.20:7470", "[fe80::1]:7470"], name: "Pixel 8 – Küche",
                            kind: DeviceListBody.tablet)
        let uri = code.toUri()
        XCTAssertTrue(uri.hasPrefix("meshup://pair?v=1&d="))
        XCTAssertTrue(PairCode.looksLike(uri))
        let back = try XCTUnwrap(PairCode.parse(uri))
        XCTAssertEqual(back.device, device)
        XCTAssertEqual(back.secret, secret)
        XCTAssertEqual(back.addresses, code.addresses)
        XCTAssertEqual(back.name, "Pixel 8 – Küche")
        XCTAssertEqual(back.kind, DeviceListBody.tablet)
        XCTAssertEqual(back.deviceKey, code.deviceKey)
    }

    func testWithoutAddressesForBluetoothAndMeshNode() throws {
        let back = try XCTUnwrap(PairCode.parse(PairCode(device: device, secret: secret, addresses: [], name: "Tablet").toUri()))
        XCTAssertTrue(back.addresses.isEmpty)
        XCTAssertEqual(back.kind, DeviceListBody.phone)
    }

    func testHandWrittenCode() throws {
        let text = "meshup://pair?v=1&d=\(b64(device))&s=\(b64(secret))&a=10.0.2.15:7470,bad,10.0.2.15:7470,host:99999&n=Handy%20B"
        let code = try XCTUnwrap(PairCode.parse(text))
        // Ungültige und doppelte Adressen fallen weg, unbekannte Art heißt Handy.
        XCTAssertEqual(code.addresses, ["10.0.2.15:7470"])
        XCTAssertEqual(code.name, "Handy B")
        XCTAssertEqual(code.kind, DeviceListBody.phone)
    }

    func testRejectsWhatIsNoPairCode() {
        let ok = "v=1&d=\(b64(device))&s=\(b64(secret))&n=X"
        XCTAssertNotNil(PairCode.parse("meshup://pair?\(ok)"))
        // Andere Links, andere Version, falsche Längen, fehlender Name.
        XCTAssertNil(PairCode.parse("meshup://link?\(ok)"))
        XCTAssertNil(PairCode.parse("https://pair?\(ok)"))
        XCTAssertNil(PairCode.parse("meshup://pair?v=2&d=\(b64(device))&s=\(b64(secret))&n=X"))
        XCTAssertNil(PairCode.parse("meshup://pair?d=\(b64(device))&s=\(b64(secret))&n=X"))
        XCTAssertNil(PairCode.parse("meshup://pair?v=1&d=\(b64(device.prefix(31)))&s=\(b64(secret))&n=X"))
        XCTAssertNil(PairCode.parse("meshup://pair?v=1&d=\(b64(device))&s=\(b64(secret.prefix(15)))&n=X"))
        XCTAssertNil(PairCode.parse("meshup://pair?v=1&d=\(b64(device))&s=\(b64(secret))"))
        XCTAssertNil(PairCode.parse("meshup://pair?v=1&d=%%%&s=\(b64(secret))&n=X"))
        XCTAssertFalse(PairCode.looksLike("meshup://link?k=1"))
    }

    func testNamesAreCleanedAndShortened() throws {
        let long = String(repeating: "A", count: 100) + "\n\u{07}"
        let code = try XCTUnwrap(PairCode.parse(PairCode(device: device, secret: secret, addresses: [], name: long).toUri()))
        XCTAssertEqual(code.name.count, PairCode.maxName)
        XCTAssertTrue(code.name.allSatisfy { $0 == "A" })
        XCTAssertEqual(PairCode.clean("  Neu\r\n"), "Neu")
    }

    func testAtMostEightAddresses() throws {
        let many = (1...12).map { "10.0.0.\($0):7470" }
        let code = try XCTUnwrap(PairCode.parse(PairCode(device: device, secret: secret, addresses: many, name: "X").toUri()))
        XCTAssertEqual(code.addresses.count, PairCode.maxAddresses)
        XCTAssertTrue(PairCode.validAddress("mesh-node1.3xd.eu:47480"))
        XCTAssertFalse(PairCode.validAddress(":7470"))
        XCTAssertFalse(PairCode.validAddress("host:"))
        XCTAssertFalse(PairCode.validAddress("a b:1"))
    }

    /// HELLO beweist das Geheimnis: HMAC über Konto, Hauptgerät und neues Gerät – jedes andere Byte ändert ihn.
    func testMacBindsAccountPrimaryAndDevice() {
        let account = Data(repeating: 1, count: 32)
        let primary = Data(repeating: 2, count: 32)
        let mac = PairProtocol.mac(secret: secret, account: account, primary: primary, device: device)
        XCTAssertEqual(mac.count, 32)
        XCTAssertTrue(PairProtocol.verifyMac(secret: secret, account: account, primary: primary, device: device, mac: mac))
        XCTAssertFalse(PairProtocol.verifyMac(secret: secret, account: primary, primary: account, device: device, mac: mac))
        XCTAssertFalse(PairProtocol.verifyMac(secret: Data(repeating: 9, count: 16), account: account, primary: primary, device: device, mac: mac))
        XCTAssertFalse(PairProtocol.verifyMac(secret: secret, account: account, primary: primary, device: device, mac: nil))
    }
}
