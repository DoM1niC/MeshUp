import Foundation
import XCTest
@testable import MeshUpCore

/// Kontakte finden Ende zu Ende gegen einen lokal gestarteten Mesh-Node aus relay/ (Verzeichnis „dir“ an): eintragen,
/// nachschlagen, Anfrage über das Verzeichnis, austragen. Nie gegen einen öffentlichen Node.
final class DiscoveryInteropTests: XCTestCase {
    func testRegisterLookupAndRemoveAtLocalNode() async throws {
        let peer = try JSPeer.start()
        defer { peer.stop() }
        let ready = try await peer.waitFor("Node bereit") { $0.event == "ready" }
        let node = "127.0.0.1:\(ready.int("port"))"
        let config = MessengerConfiguration(databasePath: nil, nodes: [node], allowLocalNodes: true)
        let anna = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        let bea = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        await anna.setProfileName("Anna")
        await bea.setProfileName("Bea")
        await anna.start()
        await bea.start()
        defer { Task { await anna.stop(); await bea.stop() } }
        try await eventually("Verzeichnis-Node") {
            let a = await anna.directoryNodes()
            let b = await bea.directoryNodes()
            return a == [node] && b == [node]
        }

        // Anna trägt ihre Nummer ein (roh, wie getippt).
        let status = await anna.setDiscovery(phone: "0151 23456789", email: nil, discoverable: true, countryIso: "de")
        XCTAssertEqual(status[node]?.registered.count, 1, "\(status)")
        let settings = await anna.discoverySettings
        XCTAssertEqual(settings.phone, "+4915123456789")

        // Bea findet sie über ihr Adressbuch.
        let book = [AddressEntry(name: "Anna Beispiel", phones: ["+49 151 23456789"]), AddressEntry(name: "Niemand", emails: ["niemand@example.org"])]
        let sync = await bea.syncAddressBook(book, countryIso: "de")
        XCTAssertTrue(sync.answered)
        XCTAssertEqual(sync.matches.map(\.key), [anna.myKey])
        XCTAssertEqual(sync.matches.first?.name, "Anna Beispiel")
        XCTAssertEqual(sync.matches.first?.node, node)
        let stored = await bea.directoryMatches()
        XCTAssertEqual(stored.map(\.key), [anna.myKey])
        let key = try await bea.addDirectoryMatch(try XCTUnwrap(sync.matches.first))
        XCTAssertEqual(key, anna.myKey)
        let left = await bea.directoryMatches()
        XCTAssertTrue(left.isEmpty, "schon Kontakt")

        // Anna will nicht mehr auffindbar sein: ausgetragen, Bea findet nichts mehr.
        let removed = await anna.setDiscovery(phone: "0151 23456789", email: nil, discoverable: false, countryIso: "de")
        XCTAssertEqual(removed[node]?.removed, true, "\(removed)")
        let again = await bea.syncAddressBook(book, countryIso: "de")
        XCTAssertTrue(again.matches.isEmpty)
    }
}
