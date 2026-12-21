import Foundation
import XCTest
@testable import MeshUpCore

/// „In MeshUp schreiben“ an einer Visitenkarte (Discovery/Messenger+CardLookup.swift, Discovery.lookup der App): nur mit
/// Abgleich, höchstens zwölf Angaben, nur ein eindeutiger Treffer – Ende zu Ende gegen einen lokal gestarteten Mesh-Node aus
/// relay/ (Verzeichnis „dir“ an), nie gegen einen öffentlichen Node.
final class CardLookupTests: XCTestCase {
    func testSingleMatchOnly() {
        let a = DirectoryMatch(key: "a", name: "Anna"), b = DirectoryMatch(key: "b", name: "Bea")
        XCTAssertEqual(CardLookupRules.single([a]), a)
        XCTAssertNil(CardLookupRules.single([a, b]), "mehrere Konten auf einer Karte: keiner")
        XCTAssertNil(CardLookupRules.single([DirectoryMatch(key: "a", name: "Anna", ambiguous: true)]))
        XCTAssertNil(CardLookupRules.single([]))
        XCTAssertEqual(CardLookupRules.maxInputs, 12)
    }

    func testLookupAndWriteAtLocalNode() async throws {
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
        let status = await anna.setDiscovery(phone: "0151 23456789", email: nil, discoverable: true, countryIso: "de")
        XCTAssertEqual(status[node]?.registered.count, 1, "\(status)")

        let card = AddressEntry(name: " Anna Beispiel ", phones: ["0151 23456789"], emails: ["anna@example.org"])
        // Ohne Abgleich (Einwilligung): nicht nachschlagen.
        let off = await bea.lookupCard(card, countryIso: "de")
        XCTAssertNil(off)
        await bea.setContactSync(true)
        let found = await bea.lookupCard(card, countryIso: "de")
        XCTAssertEqual(found?.key, anna.myKey)
        XCTAssertEqual(found?.node, node)
        // Zu viele Angaben: nicht nachschlagen.
        let many = AddressEntry(name: "Viele", phones: (10...22).map { "0151 234567\($0)" })
        let tooMany = await bea.lookupCard(many, countryIso: "de")
        XCTAssertNil(tooMany)
        // Niemand auf der Karte bei MeshUp.
        let nobody = await bea.lookupCard(AddressEntry(name: "Niemand", emails: ["niemand@example.org"]), countryIso: "de")
        XCTAssertNil(nobody)

        // Schreiben: Kontaktanfrage mit dem Namen von der Karte; danach einfach der Chat.
        let chat = try await bea.writeFromCard(try XCTUnwrap(found), name: card.name)
        XCTAssertEqual(chat, anna.myKey)
        let contact = await bea.contact(anna.myKey)
        XCTAssertEqual(contact?.name, "Anna Beispiel")
        XCTAssertEqual(contact?.saved, true)
        let again = try await bea.writeFromCard(try XCTUnwrap(found), name: "Anders")
        XCTAssertEqual(again, anna.myKey)
        let unchanged = await bea.contact(anna.myKey)
        XCTAssertEqual(unchanged?.name, "Anna Beispiel")
    }
}
