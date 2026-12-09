import Foundation
import XCTest
@testable import MeshUpCore

/// Was ein Gerät über die Ernennungen einer Gruppe speichert (GroupTrustTest.kt): übernehmen, kürzen, kodieren.
///
/// iOS merkt sich keine Gerätelisten und kennt kein `info()` (Vertrauensdaten für eigene Geräte) – diese Teile fehlen; gespeichert
/// wird als JSON statt CBOR.
final class GroupTrustTests: XCTestCase {
    private let anna = KeyPair.generate()
    private let bea = KeyPair.generate()
    private let carl = KeyPair.generate()
    private let dora = KeyPair.generate()
    private let nonce = Data(repeating: 3, count: 16)
    private var groupId: String { GroupStateCodec.groupId(founder: anna.publicKey, nonce: nonce) }

    private func cert(_ admin: KeyPair, _ by: KeyPair, keys: KeyPair? = nil) throws -> AdminCert {
        try GroupStateCodec.cert(groupId, admin: admin.publicKey, by: by.publicKey, keys: keys ?? by)
    }

    func testAdoptsAnchorOnlyIfItMatchesTheGroupId() throws {
        let auth = GroupAuthInfo(founder: anna.publicKey, nonce: nonce, certs: [try cert(bea, anna)])
        let t = GroupTrust().adopt(groupId, auth: auth, admins: [anna.publicKey.hex, bea.publicKey.hex])
        XCTAssertTrue(t.anchored(groupId))
        XCTAssertEqual(t.certs.count, 1)
        // Falscher Gründer: nichts davon übernehmen.
        var wrongAuth = auth
        wrongAuth.founder = bea.publicKey
        let wrong = GroupTrust().adopt(groupId, auth: wrongAuth, admins: [bea.publicKey.hex])
        XCTAssertNil(wrong.founder)
        XCTAssertTrue(wrong.certs.isEmpty)
        // Einmal verankert, bleibt der Anker.
        XCTAssertEqual(t.adopt(groupId, auth: nil, admins: [anna.publicKey.hex]).founder, anna.publicKey)
    }

    func testKeepsOnlyWhatChainsOfCurrentAdminsNeed() throws {
        let beaByAnna = try cert(bea, anna)
        let carlByBea = try cert(carl, bea)
        let doraByAnna = try cert(dora, anna)
        let t = GroupTrust(founder: anna.publicKey, nonce: nonce, certs: [beaByAnna, carlByBea, doraByAnna, carlByBea])
        // Carl ist Admin, Bea nicht mehr: Carls Kette über Bea bleibt, Dora fällt weg, Doppeltes auch.
        let pruned = t.pruned([anna.publicKey.hex, carl.publicKey.hex])
        XCTAssertEqual(Set(pruned.certs.map(\.sig.hex)), [beaByAnna.sig.hex, carlByBea.sig.hex])
        XCTAssertEqual(pruned.certs.count, 2)
    }

    /// Angepasst (prefersAccountSignedAppointmentsAndKeepsNeededLists): ohne Gerätelisten.
    func testPrefersAccountSignedAppointments() throws {
        let tablet = KeyPair.generate()
        let byTablet = try cert(bea, anna, keys: tablet)
        let byAccount = try cert(bea, anna)
        XCTAssertEqual(byTablet.signer, tablet.publicKey)
        XCTAssertNil(byAccount.signer)
        let t = GroupTrust(founder: anna.publicKey, nonce: nonce, certs: [byTablet, byAccount])
        // Dieselbe Ernennung zweimal: die vom Konto signierte genügt.
        let pruned = t.pruned([bea.publicKey.hex])
        XCTAssertEqual(pruned.certs.count, 1)
        XCTAssertNil(pruned.certs.first?.signer)
        XCTAssertEqual(pruned.certs.first?.sig, byAccount.sig)
        // Nur die Ernennung des Tablets: Kürzen prüft keine Signaturen, sie bleibt.
        let onlyTablet = GroupTrust(founder: anna.publicKey, nonce: nonce, certs: [byTablet]).pruned([bea.publicKey.hex])
        XCTAssertEqual(onlyTablet.certs.map(\.sig), [byTablet.sig])
    }

    func testRoundTripsAndRemembersWarnings() throws {
        let t = GroupTrust(founder: anna.publicKey, nonce: nonce, certs: [try cert(bea, anna)], lastBy: anna.publicKey.hex)
        let back = try XCTUnwrap(GroupTrust.decode(t.encode()))
        XCTAssertEqual(back.founder, t.founder)
        XCTAssertEqual(back.nonce, t.nonce)
        XCTAssertEqual(back.certs.map(\.sig), t.certs.map(\.sig))
        XCTAssertEqual(back.lastBy, t.lastBy)
        XCTAssertEqual(back, t)
        XCTAssertNil(GroupTrust.decode(Data([1, 2, 3])))
        XCTAssertNil(GroupTrust.decode(Data()))
        XCTAssertNil(GroupTrust.decode(nil))
        // Warnungen: je Absender einmal, höchstens MAX_WARNED.
        var w = GroupTrust()
        for i in 0..<(GroupTrust.maxWarned + 5) { w = w.warnedAbout("k\(i)") }
        w = w.warnedAbout("k\(GroupTrust.maxWarned + 4)")
        XCTAssertEqual(w.warned.count, GroupTrust.maxWarned)
        XCTAssertEqual(w.warned.last, "k\(GroupTrust.maxWarned + 4)")
    }
}
