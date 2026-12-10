import Foundation
import XCTest
@testable import MeshUpCore

/// QR-Code des Konto-Umzugs (MoveCodeTest der App): hin und zurück, mit und ohne Hotspot, nie mit einem Kopplungscode verwechselt.
final class MoveCodeTests: XCTestCase {
    private let device = Crypto.randomBytes(32)
    private let secret = Crypto.randomBytes(16)

    func testRoundTripWithHotspot() throws {
        let code = MoveCode(device: device, secret: secret, addresses: ["192.168.49.1:47474", "10.0.0.5:47474"], name: "Pixel & Co 9",
                            kind: MoveCode.phone, hotspot: .init(ssid: "AndroidShare_1234", passphrase: "pass word+&=1", wpa3: true))
        let parsed = try XCTUnwrap(MoveCode.parse(code.toUri()))
        XCTAssertEqual(parsed.device, device)
        XCTAssertEqual(parsed.secret, secret)
        XCTAssertEqual(parsed.addresses, code.addresses)
        XCTAssertEqual(parsed.name, "Pixel & Co 9")
        XCTAssertEqual(parsed.hotspot, .init(ssid: "AndroidShare_1234", passphrase: "pass word+&=1", wpa3: true))
    }

    func testRoundTripWithoutHotspot() throws {
        let parsed = try XCTUnwrap(MoveCode.parse(MoveCode(device: device, secret: secret, addresses: [], name: "Neu", kind: MoveCode.tablet).toUri()))
        XCTAssertNil(parsed.hotspot)
        XCTAssertTrue(parsed.addresses.isEmpty)
        XCTAssertEqual(parsed.kind, MoveCode.tablet)
    }

    func testPairAndMoveCodesAreNeverMixedUp() {
        let move = MoveCode(device: device, secret: secret, addresses: [], name: "Neu").toUri()
        let pair = move.replacingOccurrences(of: "meshup://move?", with: "meshup://pair?")
        XCTAssertNil(MoveCode.parse(pair))
        XCTAssertFalse(MoveCode.looksLike(pair))
        XCTAssertTrue(MoveCode.looksLike(move))
        XCTAssertNil(ContactCard.parse(move))
    }

    func testRejectsBrokenCodes() throws {
        let good = MoveCode(device: device, secret: secret, addresses: [], name: "Neu").toUri()
        XCTAssertNil(MoveCode.parse(good.replacingOccurrences(of: "v=1", with: "v=2")))
        XCTAssertNil(MoveCode.parse(good.replacingOccurrences(of: "&n=Neu", with: "")))
        XCTAssertNil(MoveCode.parse("meshup://move?v=1&d=AAAA&s=BBBB&n=x"))
        // Zu kurzes Passwort: der Hotspot fällt weg, der Rest gilt.
        let shortPass = MoveCode(device: device, secret: secret, addresses: [], name: "Neu", hotspot: .init(ssid: "Netz", passphrase: "kurz")).toUri()
        XCTAssertNil(try XCTUnwrap(MoveCode.parse(shortPass)).hotspot)
    }

    func testAddressesAreCheckedAndDeduplicated() throws {
        let code = MoveCode(device: device, secret: secret, addresses: ["10.0.0.5:47474", "10.0.0.5:47474", "kaputt", "a b:1", "[fd00::1]:47474", "x:0"],
                            name: "  Neu\u{7}  ")
        let parsed = try XCTUnwrap(MoveCode.parse(code.toUri()))
        XCTAssertEqual(parsed.addresses, ["10.0.0.5:47474", "[fd00::1]:47474"])
        XCTAssertEqual(parsed.name, "Neu")
    }
}
