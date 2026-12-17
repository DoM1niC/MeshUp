import Foundation
import XCTest
@testable import MeshUpCore

/// Was ein Gerät über die Ernennungen einer Gruppe speichert (GroupTrustTest.kt): übernehmen, kürzen, kodieren – samt den
/// Gerätelisten, die Ernennungen durch Zweitgeräte brauchen. Gespeichert wird als JSON statt CBOR.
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

    /// Liste von Annas Konto (Version [version]) mit [devices] neben dem Hauptgerät.
    private func list(version: Int64, devices: [KeyPair] = []) throws -> SignedDeviceList {
        let now = Store.now()
        let body = DeviceListBody(account: anna.publicKey, version: version, issuedAt: now, devices: [
            .init(key: anna.publicKey, kind: DeviceListBody.phone, flags: DeviceListBody.primaryFlag, addedAt: now - 60_000),
        ] + (try devices.map { d in
            .init(key: d.publicKey, kind: DeviceListBody.tablet, addedAt: now - 1_000, proof: try DeviceListBody.proof(deviceKeys: d, account: anna.publicKey))
        })).encode()
        return SignedDeviceList(body: body, sig: try DeviceListBody.sign(body, accountKeys: anna))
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

    func testPrefersAccountSignedAppointmentsAndKeepsNeededLists() throws {
        let tablet = KeyPair.generate()
        let v1 = try list(version: 1, devices: [tablet])
        let v2 = try list(version: 2, devices: [tablet])
        let byTablet = try cert(bea, anna, keys: tablet)
        let byAccount = try cert(bea, anna)
        XCTAssertEqual(byTablet.signer, tablet.publicKey)
        XCTAssertNil(byAccount.signer)
        let t = GroupTrust(founder: anna.publicKey, nonce: nonce, certs: [byTablet, byAccount], lists: [v1, v2])
        // Dieselbe Ernennung zweimal: die vom Konto signierte genügt – Gerätelisten braucht es dann keine mehr.
        let pruned = t.pruned([bea.publicKey.hex])
        XCTAssertEqual(pruned.certs.count, 1)
        XCTAssertNil(pruned.certs.first?.signer)
        XCTAssertEqual(pruned.certs.first?.sig, byAccount.sig)
        XCTAssertTrue(pruned.lists.isEmpty)
        // Nur die Ernennung des Tablets: Kürzen prüft keine Signaturen, sie bleibt – und die Listen, die neueste zuerst.
        let onlyTablet = GroupTrust(founder: anna.publicKey, nonce: nonce, certs: [byTablet], lists: [v1, v2]).pruned([bea.publicKey.hex])
        XCTAssertEqual(onlyTablet.certs.map(\.sig), [byTablet.sig])
        XCTAssertEqual(onlyTablet.lists.map(\.sig), [v2.sig, v1.sig])
    }

    func testRoundTripsAndRemembersWarnings() throws {
        let t = GroupTrust(founder: anna.publicKey, nonce: nonce, certs: [try cert(bea, anna)], lists: [try list(version: 1)], lastBy: anna.publicKey.hex)
        let back = try XCTUnwrap(GroupTrust.decode(t.encode()))
        XCTAssertEqual(back.founder, t.founder)
        XCTAssertEqual(back.nonce, t.nonce)
        XCTAssertEqual(back.certs.map(\.sig), t.certs.map(\.sig))
        XCTAssertEqual(back.lists.map(\.body), t.lists.map(\.body))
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
