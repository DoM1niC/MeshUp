import Foundation
import XCTest
@testable import MeshUpCore

/// Signierte Gruppenstände (GroupStateRulesTest.kt): wer einen Stand fälschen kann und wer nicht. Anna gründet die Gruppe (die
/// ID bindet sie), Bea und Carl sind Mitglieder, Nele kommt neu dazu und kennt die Gruppe noch nicht; Mallory ist Mitglied ohne
/// Admin-Rechte und will Nele eine falsche Gruppe unterschieben (mit Spion Sam).
///
/// Zweitgeräte signieren mit ihrem Geräteschlüssel samt Liste des Kontos (secondaryDeviceOfAnAdminSignsValidly,
/// devicesOutsideTheAdminsListAreRejected). Den Abgleich eigener Geräte (ownDevicesNeedNoSignature, `own = true` in
/// replayedOlderStatesAreRejected) prüft iOS nicht über decide – er läuft über GroupSync (Devices/Messenger+OwnSyncLists.swift).
final class GroupStateRulesTests: XCTestCase {
    private struct Person {
        let keys: KeyPair
        init(_ keys: KeyPair = KeyPair.generate()) { self.keys = keys }
        var key: Data { keys.publicKey }
        var hex: String { keys.publicKey.hex }
    }

    private struct Rejection {
        let reason: String
        let suspicious: Bool
        let conflict: Bool
        let chained: Bool
    }

    private typealias Decision = GroupStateRules.Decision

    private let now: Int64 = 1_800_000_000_000
    private let anna = Person()
    private let bea = Person()
    private let carl = Person()
    private let nele = Person()
    private let mallory = Person()
    private let sam = Person()
    private let nonce = Data(repeating: 7, count: 16)
    private var groupId: String { GroupStateCodec.groupId(founder: anna.key, nonce: nonce) }

    private func state(_ version: Int64, _ members: [Person], admins: [Person], anonymous: [Person] = [], id: String? = nil,
                       name: String = "Wandern") -> GroupUpdate {
        var u = GroupUpdate(groupId: id ?? groupId, name: name, members: members.map { GroupMember(key: $0.key, name: String($0.hex.prefix(6))) },
                            admins: admins.map(\.key), version: version)
        u.anonymous = anonymous.map(\.key)
        return u
    }

    /// Signiert wie die App: als [by] (mit [keys] – by selbst oder ein Gerät von by samt [list]) mit den Ernennungen, die es kennt.
    private func sign(_ u: GroupUpdate, _ by: Person, known: [AdminCert] = [], keys: KeyPair? = nil, list: SignedDeviceList? = nil,
                      lists: [SignedDeviceList] = []) throws -> GroupAuth.Signed {
        let signer = GroupAuth.Signer(by: by.key, keys: keys ?? by.keys, deviceList: list)
        return try XCTUnwrap(try GroupAuth.sign(u, founder: anna.key, nonce: nonce, signer: signer, known: known, lists: lists), "nicht signiert")
    }

    /// Vom Konto [account] signierte Liste (Version [version]) mit dem Hauptgerät und [devices] (mit deren Zustimmung).
    private func list(_ account: Person, version: Int64 = 2, devices: [KeyPair] = []) throws -> SignedDeviceList {
        let body = DeviceListBody(account: account.key, version: version, issuedAt: now, devices: [
            .init(key: account.key, kind: DeviceListBody.phone, flags: DeviceListBody.primaryFlag, addedAt: now - 60_000),
        ] + (try devices.map { d in
            .init(key: d.publicKey, kind: DeviceListBody.tablet, addedAt: now - 1_000, proof: try DeviceListBody.proof(deviceKeys: d, account: account.key))
        })).encode()
        return SignedDeviceList(body: body, sig: try DeviceListBody.sign(body, accountKeys: account.keys))
    }

    /// Was ein Gerät nach dem Stand [u] über die Ernennungen weiß (GroupTrust, wie beim Empfang gespeichert).
    private func trustAfter(_ u: GroupUpdate, _ before: GroupTrust = GroupTrust()) -> GroupTrust {
        before.adopt(u.groupId, auth: u.auth, admins: Set(u.admins.map(\.hex)))
    }

    private func newcomer(_ u: GroupUpdate, _ sender: Person, me: Person? = nil, mayAdd: Bool = true,
                          revoked: @escaping (String) -> Bool = { _ in false }) -> Decision {
        GroupStateRules.decide(u, senderKey: sender.hex, me: (me ?? nele).hex, known: nil, mayAdd: mayAdd, now: now, isRevokedDevice: revoked)
    }

    private func member(_ u: GroupUpdate, _ sender: Person, _ known: GroupStateRules.Known, me: Person? = nil) -> Decision {
        GroupStateRules.decide(u, senderKey: sender.hex, me: (me ?? carl).hex, known: known, mayAdd: false, now: now)
    }

    private func known(_ version: Int64, _ admins: [Person], lastBy: Person? = nil, warned: [Person] = []) -> GroupStateRules.Known {
        GroupStateRules.Known(version: version, admins: Set(admins.map(\.hex)), lastBy: lastBy?.hex, warned: Set(warned.map(\.hex)))
    }

    private func accepted(_ d: Decision, file: StaticString = #filePath, line: UInt = #line) {
        guard case .accept = d else { return XCTFail("\(d)", file: file, line: line) }
    }

    @discardableResult
    private func rejected(_ d: Decision, conflict: Bool = false, file: StaticString = #filePath, line: UInt = #line) -> Rejection? {
        guard case .reject(let reason, let suspicious, let c, let chained) = d else {
            XCTFail("\(d)", file: file, line: line)
            return nil
        }
        XCTAssertEqual(c, conflict, "\(d)", file: file, line: line)
        return Rejection(reason: reason, suspicious: suspicious, conflict: c, chained: chained)
    }

    /// [u] mit anderen Ernennungen, neu signiert von [by] – so prüft der Test nur die Kette, nicht die Signatur des Stands.
    private func withCerts(_ u: GroupUpdate, _ by: Person, _ certs: [AdminCert]) throws -> GroupUpdate {
        var plain = u
        plain.auth = nil
        let sig = try GroupStateCodec.signState(plain, by: by.key, keys: by.keys, format: 1)
        plain.auth = GroupAuthInfo(founder: anna.key, nonce: nonce, by: by.key, sig: sig, certs: certs)
        return plain
    }

    // ---------------------------------------------------------------- Neuling, gefälschter erster Stand

    func testFoundersStateIsAccepted() throws {
        let u = try sign(state(1, [anna, bea, nele], admins: [anna]), anna).update
        XCTAssertEqual(newcomer(u, anna), .accept(first: true))
        // Der Gründer braucht keine Ernennung.
        XCTAssertEqual(u.auth?.certs.isEmpty, true)
        XCTAssertEqual(GroupAuth.verify(u, chain: true), .valid(by: anna.hex, chained: true))
    }

    func testMemberWithoutAdminRightsCannotForgeTheFirstState() throws {
        // Mallory gibt sich im eigenen Stand als Admin aus und nimmt Spion Sam auf – signiert, aber ohne Ernennung.
        let forged = state(5, [anna, mallory, nele, sam], admins: [mallory])
        let unchained = try sign(forged, mallory)
        XCTAssertEqual(unchained.unchained, [mallory.hex])
        XCTAssertEqual(rejected(newcomer(unchained.update, mallory))?.suspicious, true)

        // Eine selbst ausgestellte Ernennung „Anna ernennt Mallory“ – mit Mallorys statt Annas Schlüssel.
        let fakeCert = AdminCert(admin: mallory.key, by: anna.key, signer: nil,
                                 sig: try XEdDSA.sign(privateKey: mallory.keys.privateKey,
                                                      message: GroupStateCodec.certMessage(groupId, admin: mallory.key, by: anna.key)))
        rejected(newcomer(try withCerts(unchained.update, mallory, [fakeCert]), mallory))
        // Als „Gerät von Anna“ ausgegeben – ohne Annas Geräteliste (iOS erkennt Geräte ohnehin nie an).
        var asDevice = fakeCert
        asDevice.signer = mallory.key
        rejected(newcomer(try withCerts(unchained.update, mallory, [asDevice]), mallory))
        // Mallory ernennt sich selbst, bzw. zwei Komplizen einander: keine Kette zum Gründer.
        let selfCert = try GroupStateCodec.cert(groupId, admin: mallory.key, by: mallory.key, keys: mallory.keys)
        let loopA = try GroupStateCodec.cert(groupId, admin: mallory.key, by: sam.key, keys: sam.keys)
        let loopB = try GroupStateCodec.cert(groupId, admin: sam.key, by: mallory.key, keys: mallory.keys)
        rejected(newcomer(try withCerts(unchained.update, mallory, [selfCert, loopA, loopB]), mallory))
        // Eine echte Ernennung aus einer anderen Gruppe (andere ID) zählt nicht.
        let otherGroup = GroupStateCodec.groupId(founder: anna.key, nonce: Data(repeating: 9, count: 16))
        let foreign = try GroupStateCodec.cert(otherGroup, admin: mallory.key, by: anna.key, keys: anna.keys)
        rejected(newcomer(try withCerts(unchained.update, mallory, [foreign]), mallory))
    }

    func testForgedFounderUnsignedStateOrTamperedStateIsRejected() throws {
        // Eigener Gründer mit eigenem Zufall: Die ID gehört zu Anna, nicht zu Mallory.
        let forged = state(5, [anna, mallory, nele, sam], admins: [mallory])
        var ownId = forged
        ownId.groupId = GroupStateCodec.groupId(founder: mallory.key, nonce: nonce)
        var ownFounder = try XCTUnwrap(try GroupAuth.sign(ownId, founder: mallory.key, nonce: nonce, keys: mallory.keys, known: [])).update
        ownFounder.groupId = groupId
        XCTAssertEqual(rejected(newcomer(ownFounder, mallory))?.reason, "Gründer passt nicht zur Gruppen-ID")
        // Ohne Signatur: In einer Gruppe mit signierter ID gibt es kein Zurück zu unsignierten Ständen.
        XCTAssertEqual(rejected(newcomer(forged, mallory))?.reason, "unsigniert")
        rejected(member(forged, mallory, known(4, [anna, mallory])))
        // Nur die Vertrauensdaten ohne Signatur (wie an eigene Geräte) gelten ebenso wenig.
        var bare = forged
        bare.auth = GroupAuthInfo(founder: anna.key, nonce: nonce)
        rejected(newcomer(bare, mallory))

        // Echter Stand von Anna, Mitglieder nachträglich geändert: Die Signatur passt nicht mehr.
        let genuine = try sign(state(5, [anna, bea, nele], admins: [anna]), anna).update
        let auth = try XCTUnwrap(genuine.auth)
        var tampered = genuine
        tampered.members.append(GroupMember(key: sam.key, name: "Sam"))
        XCTAssertEqual(rejected(newcomer(tampered, anna))?.reason, "Signatur ungültig")
        var renamed = genuine
        renamed.name = "Andere"
        rejected(newcomer(renamed, anna))
        var bumped = genuine
        bumped.version = 6
        rejected(newcomer(bumped, anna))
        // Anderer Admin eingetragen als der, der signiert hat.
        var otherBy = genuine
        otherBy.auth?.by = bea.key
        rejected(newcomer(otherBy, anna))
        // Kaputte Längen.
        var shortSig = genuine
        shortSig.auth?.sig = try XCTUnwrap(auth.sig).prefix(63)
        rejected(newcomer(shortSig, anna))
        var shortNonce = genuine
        shortNonce.auth?.nonce = nonce.prefix(15)
        rejected(newcomer(shortNonce, anna))
    }

    func testSignedStatesMustComeFromTheirAdmin() throws {
        let both = try sign(state(2, [anna, bea, carl], admins: [anna, bea]), anna)
        let u = try sign(state(3, [anna, bea, carl, nele], admins: [anna, bea]), anna, known: both.certs).update
        // Bea ist selbst Admin, reicht aber Annas Stand weiter: Er gilt nur von Anna (Umschlag = Unterzeichner).
        XCTAssertEqual(rejected(newcomer(u, bea))?.reason, "nicht vom Admin selbst zugestellt")
        accepted(newcomer(u, anna))
        // Ein Mitglied ohne Admin-Rechte reicht ihn weiter: Es ist nicht einmal laut Stand Admin.
        rejected(newcomer(u, carl))
    }

    // ---------------------------------------------------------------- Ernennungen

    func testAppointedAdminSignsValidly() throws {
        let s2 = try sign(state(2, [anna, bea, carl], admins: [anna, bea]), anna)
        // Anna hat Bea ernannt – die Ernennung steht im Stand.
        XCTAssertEqual(s2.update.auth?.certs.count, 1)
        XCTAssertEqual(s2.update.auth?.certs.first?.admin, bea.key)
        let beas = trustAfter(s2.update)
        let s3 = try sign(state(3, [anna, bea, carl, nele], admins: [anna, bea]), bea, known: beas.certs).update
        XCTAssertEqual(s3.auth?.certs.isEmpty, false)
        accepted(newcomer(s3, bea))
        // Carl kennt die Gruppe: Bea ist laut seinem Stand Admin.
        accepted(member(s3, bea, known(2, [anna, bea], lastBy: anna)))
    }

    func testAdminAppointedByAnAdminSignsValidly() throws {
        let s2 = try sign(state(2, [anna, bea, carl], admins: [anna, bea]), anna)
        let beas = trustAfter(s2.update)
        // Bea ernennt Carl.
        let s3 = try sign(state(3, [anna, bea, carl], admins: [anna, bea, carl]), bea, known: beas.certs)
        let carls = trustAfter(s3.update)
        let s4 = try sign(state(4, [anna, bea, carl, nele], admins: [anna, bea, carl]), carl, known: carls.certs).update
        accepted(newcomer(s4, carl))
        let chain = try XCTUnwrap(GroupAuth.chainOf(groupId, admin: carl.key, founder: anna.key, certs: s4.auth?.certs ?? []))
        XCTAssertEqual(chain.map { "\($0.admin.hex)<\($0.by.hex)" }, ["\(carl.hex)<\(bea.hex)", "\(bea.hex)<\(anna.hex)"])

        // Anna setzt Bea ab: Carls Ernennung durch Bea bleibt gültig – Bea war damals Admin.
        let annas = trustAfter(s3.update, trustAfter(s2.update))
        let s5 = try sign(state(5, [anna, bea, carl], admins: [anna, carl]), anna, known: annas.certs)
        XCTAssertTrue(s5.unchained.isEmpty)
        let s6 = try sign(state(6, [anna, bea, carl, nele], admins: [anna, carl]), carl, known: trustAfter(s5.update, carls).certs).update
        accepted(newcomer(s6, carl))
    }

    func testSigningGivesEveryAdminAChain() throws {
        // Etwa wenn der letzte Admin geht und vorher alle zu Admins macht.
        let everyone = [anna, bea, carl, mallory]
        let s = try sign(state(2, everyone, admins: everyone), anna)
        XCTAssertTrue(s.unchained.isEmpty)
        for p in everyone {
            XCTAssertNotNil(GroupAuth.chainOf(groupId, admin: p.key, founder: anna.key, certs: s.update.auth?.certs ?? []), p.hex)
        }
        // Ohne eigene Kette ernennt niemand andere: Mallory (laut eigenem Stand Admin, ohne Ernennung) bringt nichts mit.
        let forged = try sign(state(3, everyone, admins: [mallory]), mallory)
        XCTAssertEqual(forged.unchained, [mallory.hex])
        XCTAssertEqual(forged.update.auth?.certs.isEmpty, true)
        // Ein Admin, der im Stand kein Admin ist, signiert nicht.
        XCTAssertNil(try GroupAuth.sign(state(3, everyone, admins: [anna]), founder: anna.key, nonce: nonce, keys: bea.keys, known: s.certs))
    }

    func testLastAdminHandsOverEvenIfTheLeaveArrivesFirst() throws {
        // Anna (einziger Admin) geht und macht vorher alle zu Admins …
        let handover = try sign(state(3, [anna, bea, carl], admins: [anna, bea, carl]), anna).update
        // … bei Carl kommt ihr Weggang zuerst an: Er hat alle Übrigen schon selbst zu Admins gemacht, Anna ist keiner mehr. Den
        // Stand übernimmt er nicht, aber die Ernennungen taugen für seine Admins.
        let carlKnows = known(2, [bea, carl], lastBy: anna)
        XCTAssertEqual(rejected(member(handover, anna, carlKnows))?.chained, true)
        let carls = GroupTrust(founder: anna.key, nonce: nonce).adopt(groupId, auth: handover.auth, admins: carlKnows.admins)
        let byCarl = try sign(state(4, [bea, carl, nele], admins: [bea, carl]), carl, known: carls.certs)
        XCTAssertTrue(byCarl.unchained.isEmpty)
        accepted(newcomer(byCarl.update, carl))
        // Unsigniert oder ohne Kette steuert ein abgelehnter Stand nichts bei.
        XCTAssertEqual(rejected(member(state(4, [bea, carl, sam], admins: [bea, carl, sam]), sam, carlKnows))?.chained, false)
        let unchained = try sign(state(4, [bea, carl, sam], admins: [sam]), sam)
        XCTAssertEqual(rejected(member(unchained.update, sam, carlKnows))?.chained, false)
    }

    // ---------------------------------------------------------------- Abgesetzte Admins, Wiederholungen, Widersprüche

    func testRemovedAdminCannotSignAnymore() throws {
        let s2 = try sign(state(2, [anna, bea, carl], admins: [anna, bea]), anna)
        let beas = trustAfter(s2.update)
        // Anna setzt Bea ab (Version 3); Carl hat den Stand.
        let carlKnows = known(3, [anna], lastBy: anna)
        // Bea signiert mit ihrer alten Ernennung weiter und setzt Anna ab: Carl nimmt es nicht an und wird gewarnt.
        let coup = try sign(state(4, [anna, bea, carl, sam], admins: [bea]), bea, known: beas.certs).update
        XCTAssertEqual(GroupAuth.verify(coup, chain: true), .valid(by: bea.hex, chained: true))
        rejected(member(coup, bea, carlKnows), conflict: true)
        // Schon gewarnt: kein zweites Mal.
        rejected(member(coup, bea, known(3, [anna], lastBy: anna, warned: [bea])), conflict: false)
        // Lässt sie Anna Admin, ist es kein Widerspruch – aber übernommen wird es trotzdem nicht.
        let quiet = try sign(state(4, [anna, bea, carl, sam], admins: [anna, bea]), bea, known: beas.certs).update
        rejected(member(quiet, bea, carlKnows), conflict: false)
        // Ein älterer Stand von Bea aus ihrer Zeit als Admin, verspätet zugestellt: kein Widerspruch.
        rejected(member(try sign(state(2, [anna, bea], admins: [bea]), bea, known: beas.certs).update, bea, carlKnows), conflict: false)
        // Bea ist im eigenen neuen Stand nicht Admin: Dann signiert sie gar nicht erst.
        XCTAssertNil(try GroupAuth.sign(state(4, [anna, bea, carl], admins: [anna]), founder: anna.key, nonce: nonce, keys: bea.keys, known: beas.certs))
    }

    func testCapturedNewcomerIsWarnedByTheRealState() throws {
        // Restgrenze: Ein abgesetzter Admin mit alter Ernennung könnte einen Neuling als Erster erreichen …
        let s2 = try sign(state(2, [anna, bea, carl], admins: [anna, bea]), anna)
        let fork = try sign(state(4, [bea, nele, sam], admins: [bea]), bea, known: trustAfter(s2.update).certs).update
        accepted(newcomer(fork, bea))
        // … sobald ein neuerer echter Stand kommt, warnt Nele: Bea ist darin kein Admin, Anna in Beas keiner.
        let real = try sign(state(5, [anna, carl, nele], admins: [anna]), anna).update
        rejected(member(real, anna, known(4, [bea], lastBy: bea), me: nele), conflict: true)
    }

    func testReplayedOlderStatesAreRejected() throws {
        let v4 = try sign(state(4, [anna, bea, carl], admins: [anna]), anna).update
        let v5 = try sign(state(5, [anna, carl], admins: [anna]), anna).update
        let v6 = try sign(state(6, [anna, carl, nele], admins: [anna]), anna).update
        let carlKnows = known(5, [anna], lastBy: anna)
        XCTAssertEqual(rejected(member(v4, anna, carlKnows))?.reason, "nicht neuer")
        XCTAssertEqual(rejected(member(v5, anna, carlKnows))?.reason, "nicht neuer")
        accepted(member(v6, anna, carlKnows))
        // Keine Versionen weit in der Zukunft (sie blockierten alles Spätere).
        let future = try sign(state(now + GroupStateRules.maxVersionSkewMs + 1, [anna, carl], admins: [anna]), anna).update
        XCTAssertEqual(rejected(member(future, anna, carlKnows))?.reason, "Version in der Zukunft")
    }

    // ---------------------------------------------------------------- Mehrgeräte

    func testSecondaryDeviceOfAnAdminSignsValidly() throws {
        let tablet = KeyPair.generate()
        let annas = try list(anna, devices: [tablet])
        // Annas Tablet setzt den Stand – mit Geräteschlüssel und Annas Liste.
        let s = try sign(state(2, [anna, bea, nele], admins: [anna, bea]), anna, keys: tablet, list: annas).update
        XCTAssertEqual(s.auth?.signer, tablet.publicKey)
        XCTAssertEqual(s.auth?.lists.count, 1)
        accepted(newcomer(s, anna))
        // Die Ernennung von Bea hat ebenfalls das Tablet signiert; Bea signiert danach selbst – die Liste geht mit.
        XCTAssertEqual(s.auth?.certs.count, 1)
        XCTAssertEqual(s.auth?.certs.first?.signer, tablet.publicKey)
        let beas = trustAfter(s)
        XCTAssertEqual(beas.lists.count, 1)
        let byBea = try sign(state(3, [anna, bea, nele, carl], admins: [anna, bea]), bea, known: beas.certs, lists: beas.lists).update
        XCTAssertEqual(byBea.auth?.lists.count, 1)
        accepted(newcomer(byBea, bea, me: carl))

        // Signiert Anna später als Konto (Hauptgerät), ersetzt sie die Ernennungen ihres Tablets durch eigene.
        let annasTrust = trustAfter(s)
        let byAnna = try sign(state(4, [anna, bea, nele, carl], admins: [anna, bea]), anna, known: annasTrust.certs, lists: annasTrust.lists)
        XCTAssertEqual(byAnna.update.auth?.certs.count, 1)
        XCTAssertNil(byAnna.update.auth?.certs.first?.signer)
        XCTAssertEqual(byAnna.update.auth?.lists.isEmpty, true)
        accepted(newcomer(byAnna.update, anna, me: carl))
    }

    func testDevicesOutsideTheAdminsListAreRejected() throws {
        let tablet = KeyPair.generate()
        let u = state(2, [anna, bea, nele], admins: [anna])
        // Liste ohne das Gerät.
        let without = try list(anna)
        XCTAssertEqual(rejected(newcomer(try sign(u, anna, keys: tablet, list: without).update, anna))?.reason, "Gerät gehört nicht zum Admin")
        // Liste eines anderen Kontos, die das Gerät nennt (Mallory gibt ihr Gerät als Annas aus).
        let mallorys = try list(mallory, devices: [tablet])
        rejected(newcomer(try sign(u, anna, keys: tablet, list: mallorys).update, anna))
        // Gültige Liste, aber hier ist das Gerät inzwischen als widerrufen bekannt.
        let annas = try list(anna, devices: [tablet])
        let byTablet = try sign(u, anna, keys: tablet, list: annas).update
        accepted(newcomer(byTablet, anna))
        rejected(newcomer(byTablet, anna, revoked: { $0 == tablet.publicKey.hex }))
        // Liste mit verfälschter Signatur.
        var forged = byTablet
        forged.auth?.lists = [SignedDeviceList(body: annas.body, sig: Data(count: 64))]
        rejected(newcomer(forged, anna))
        // Ohne Liste signiert ein Gerät gar nicht.
        XCTAssertNil(try GroupAuth.sign(u, founder: anna.key, nonce: nonce, signer: GroupAuth.Signer(by: anna.key, keys: tablet, deviceList: nil),
                                        known: [], lists: []))
    }

    // ---------------------------------------------------------------- Anonyme Gruppen, alte Gruppen

    func testPseudonymAdminInAnonymousGroup() throws {
        let pseudonym = Person()
        // Anna ernennt das Pseudonym P (anonymes Mitglied) zum Admin; P nimmt Nele auf.
        let s2 = try sign(state(2, [anna, pseudonym, carl], admins: [anna, pseudonym], anonymous: [pseudonym]), anna)
        let ps = trustAfter(s2.update)
        let s3 = try sign(state(3, [anna, pseudonym, carl, nele], admins: [anna, pseudonym], anonymous: [pseudonym]), pseudonym,
                          known: ps.certs).update
        accepted(newcomer(s3, pseudonym))
        // P signiert mit seinem eigenen Schlüssel – kein Gerät, keine Geräteliste, nichts verbindet es mit einem Konto.
        XCTAssertNil(s3.auth?.signer)
        XCTAssertEqual(s3.auth?.lists.isEmpty, true)
        accepted(member(s3, pseudonym, known(2, [anna, pseudonym], lastBy: anna)))
    }

    func testOlderUnsignedGroupsWorkAsBefore() throws {
        let old = UUID().uuidString.lowercased()
        let u = state(2, [anna, bea, nele], admins: [anna], id: old)
        XCTAssertFalse(GroupStateCodec.isSignedId(old))
        accepted(newcomer(u, anna))
        var v3 = u
        v3.version = 3
        accepted(member(v3, anna, known(2, [anna], lastBy: anna)))
        // Wie bisher: nur von Admins laut eigenem Stand, nur Neueres, nur wer einen hinzufügen darf.
        rejected(member(v3, bea, known(2, [anna])))
        rejected(member(u, anna, known(2, [anna])))
        rejected(newcomer(u, anna, mayAdd: false))
        rejected(newcomer(u, anna, me: sam))
        // Vertrauen beim ersten Mal (Restgrenze): Mallory erreicht Nele als Erste …
        let forged = state(3, [mallory, nele, sam], admins: [mallory], id: old)
        accepted(newcomer(forged, mallory))
        // … der echte, neuere Stand von Anna zeigt dann den Widerspruch.
        var v4 = u
        v4.version = 4
        rejected(member(v4, anna, known(3, [mallory], lastBy: mallory), me: nele), conflict: true)
        // Eine Signatur ändert in alten Gruppen nichts (sie bindet dort keinen Gründer).
        var withAuth = u
        withAuth.auth = GroupAuthInfo(founder: anna.key, nonce: nonce, by: anna.key, sig: Data(count: 64))
        accepted(newcomer(withAuth, anna))
    }

    // ---------------------------------------------------------------- Grenzen

    func testChainsAreBoundedAndChecked() throws {
        // Kette Anna → a1 → … → aN, jede Ernennung echt. Die gültige Kette (MAX_CHAIN) ist der Anfang der zu langen – das spart
        // Signaturen, ohne etwas zu ändern.
        let long = (0...GroupAuth.maxChain).map { _ in Person() }
        var by = anna
        var longCerts = [AdminCert]()
        for p in long {
            longCerts.append(try GroupStateCodec.cert(groupId, admin: p.key, by: by.key, keys: by.keys))
            by = p
        }
        XCTAssertEqual(long.count, GroupAuth.maxChain + 1)
        let last = try XCTUnwrap(long.last)
        let tooLong = try sign(state(9, [anna, last, nele], admins: [anna, last]), last, known: longCerts)
        // Die Kette ist echt, aber zu lang: Neulinge nehmen nicht an, beim Signieren gilt last als ohne Kette.
        XCTAssertEqual(tooLong.unchained, [last.hex])
        rejected(newcomer(tooLong.update, last))
        let okLast = long[GroupAuth.maxChain - 1]
        let okCerts = Array(longCerts.prefix(GroupAuth.maxChain))
        accepted(newcomer(try sign(state(9, [anna, okLast, nele], admins: [anna, okLast]), okLast, known: okCerts).update, okLast))
        // Zu viele Ernennungen im Stand (gezählt wird vor jeder Signaturprüfung).
        let u = try sign(state(9, [anna, nele], admins: [anna]), anna).update
        let junk = try GroupStateCodec.cert(groupId, admin: sam.key, by: mallory.key, keys: mallory.keys)
        var crowded = u
        crowded.auth?.certs = Array(repeating: junk, count: GroupAuth.maxCerts + 1)
        XCTAssertEqual(rejected(newcomer(crowded, anna))?.reason, "zu viele Ernennungen")
    }

    func testMalformedSignedStatesAreRejected() throws {
        var duplicate = state(2, [anna, bea, nele], admins: [anna])
        duplicate.members.append(GroupMember(key: bea.key, name: "Bea2"))
        XCTAssertEqual(rejected(newcomer(try sign(duplicate, anna).update, anna))?.reason, "Mitglied doppelt")
        let adminOutside = state(2, [anna, nele], admins: [anna, sam])
        XCTAssertEqual(rejected(newcomer(try sign(adminOutside, anna).update, anna))?.reason, "Admin ohne Mitgliedschaft")
        var shortKey = state(2, [anna, nele], admins: [anna])
        shortKey.members.append(GroupMember(key: Data(count: 31), name: "x"))
        XCTAssertEqual(rejected(newcomer(try sign(shortKey, anna).update, anna))?.reason, "Schlüssellänge")
    }
}
