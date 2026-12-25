import XCTest
@testable import MeshUpCore

/// Eigene Push-Adresse (Transport/PushAddress.swift): wann sie bleibt, wechselt oder wegfällt.
final class PushAddressTests: XCTestCase {
    private let token = String(repeating: "ab", count: 32)
    private let fresh = String(repeating: "cd", count: 32)

    private func address(_ host: String, _ token: String) -> String { "https://\(host)/apns/\(token)" }

    func testFirstAddressComesWithTheNode() {
        XCTAssertNil(PushAddress.next(current: nil, token: token, offered: [], allConnected: false))
        XCTAssertEqual(PushAddress.next(current: nil, token: token, offered: ["a.test"], allConnected: true), address("a.test", token))
        // Ein zweiter Node fehlt noch: Die erste Adresse gilt trotzdem gleich.
        XCTAssertEqual(PushAddress.next(current: nil, token: token, offered: ["a.test"], allConnected: false), address("a.test", token))
    }

    func testKnownAddressStaysUntilNodesAreConnected() {
        let known = address("a.test", token)
        XCTAssertEqual(PushAddress.next(current: known, token: token, offered: [], allConnected: false), known)
        XCTAssertEqual(PushAddress.next(current: known, token: token, offered: ["a.test"], allConnected: true), known)
    }

    func testAddressDoesNotJumpBetweenNodes() {
        let known = address("b.test", token)
        XCTAssertEqual(PushAddress.next(current: known, token: token, offered: ["a.test"], allConnected: false), known)
        XCTAssertEqual(PushAddress.next(current: known, token: token, offered: ["a.test", "b.test"], allConnected: true), known)
    }

    func testNewTokenReplacesTheAddress() {
        let known = address("a.test", token)
        XCTAssertEqual(PushAddress.next(current: known, token: fresh, offered: [], allConnected: false), known, "erst mit dem Node")
        XCTAssertEqual(PushAddress.next(current: known, token: fresh, offered: ["a.test"], allConnected: true), address("a.test", fresh))
    }

    func testAddressEndsWithoutApnsOrToken() {
        let known = address("a.test", token)
        XCTAssertNil(PushAddress.next(current: known, token: token, offered: [], allConnected: true), "kein Node bietet APNs an")
        XCTAssertEqual(PushAddress.next(current: known, token: token, offered: ["b.test"], allConnected: true), address("b.test", token))
        XCTAssertNil(PushAddress.next(current: known, token: nil, offered: ["a.test"], allConnected: true))
    }
}
