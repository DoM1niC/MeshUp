import XCTest
@testable import MeshUpCore

/// Schalter „WLAN & Hotspot“ (Transport/Messenger+Lan.swift): aus beendet WLAN-Verbindungen und schließt den Port, an öffnet ihn
/// wieder – zwei Kerne über die Loopback-Adresse.
final class LanSwitchTests: XCTestCase {
    private func peer(_ name: String) async throws -> Messenger {
        var config = MessengerConfiguration(databasePath: nil, nodes: [], allowLocalNodes: true, lanEnabled: true)
        config.lanPort = 0
        config.lanBonjour = false
        let m = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        await m.setProfileName(name)
        await m.start()
        return m
    }

    private func port(_ m: Messenger) async throws -> UInt16 {
        var port: UInt16?
        try await eventually("Port") {
            port = await m.lanPort()
            return port != nil
        }
        return try XCTUnwrap(port)
    }

    private func linked(_ a: Messenger, _ b: Messenger) async -> Bool {
        await a.connectionStatus().linked.contains(b.myKey)
    }

    func testSwitchingWifiOffEndsLanLinksAndOnOpensThePortAgain() async throws {
        let a = try await peer("A"), b = try await peer("B")
        try await a.addContact(ContactCard(key: b.myKey, name: "B"))
        try await b.addContact(ContactCard(key: a.myKey, name: "A"))
        let first = try await port(a)
        _ = try await port(b)
        let connected = await b.connect(address: "127.0.0.1:\(first)", remember: false)
        XCTAssertTrue(connected)
        try await eventually("verbunden") { await self.linked(a, b) }
        let on = await a.lanEnabled
        XCTAssertTrue(on)

        await a.setLanEnabled(false)
        let off = await a.lanEnabled
        XCTAssertFalse(off)
        let closedPort = await a.lanPort()
        XCTAssertNil(closedPort)
        try await eventually("getrennt") {
            let ab = await self.linked(a, b), ba = await self.linked(b, a)
            return !ab && !ba
        }
        let refused = await b.connect(address: "127.0.0.1:\(first)", remember: false)
        XCTAssertFalse(refused, "kein Port mehr offen")

        await a.setLanEnabled(true)
        let again = try await port(a)
        let reconnected = await b.connect(address: "127.0.0.1:\(again)", remember: false)
        XCTAssertTrue(reconnected)
        try await eventually("wieder verbunden") { await self.linked(a, b) }
        await a.stop()
        await b.stop()
    }

    /// Vor dem Start gesetzt gilt der Schalter für den Start (wie die Einstellung beim nächsten Öffnen der App).
    func testOffBeforeStartOpensNoPort() async throws {
        var config = MessengerConfiguration(databasePath: nil, nodes: [], allowLocalNodes: true, lanEnabled: true)
        config.lanPort = 0
        config.lanBonjour = false
        let m = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        await m.setLanEnabled(false)
        await m.start()
        try await Task.sleep(nanoseconds: 300_000_000)
        let port = await m.lanPort()
        XCTAssertNil(port)
        await m.stop()
    }
}
