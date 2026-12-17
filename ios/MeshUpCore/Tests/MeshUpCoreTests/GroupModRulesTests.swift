import Foundation
import XCTest
@testable import MeshUpCore

/// Moderations-Aktionen (GroupModRulesTest.kt, docs/gruppen-moderatoren.md): Moderatoren entfernen, sperren, entsperren und
/// nehmen normale Mitglieder auf – signiert, geprüft gegen den eigenen Stand; alles andere wird abgelehnt.
final class GroupModRulesTests: XCTestCase {
    private struct Person {
        let keys: KeyPair
        init(_ keys: KeyPair = KeyPair.generate()) { self.keys = keys }
        var key: Data { keys.publicKey }
        var hex: String { keys.publicKey.hex }
    }

    private let now: Int64 = 1_800_000_000_000
    private let anna = Person() // Admin
    private let mara = Person() // Moderatorin
    private let otto = Person() // zweiter Moderator
    private let tom = Person()
    private let lea = Person()
    private let neu = Person()
    private let nonce = Data(repeating: 3, count: 16)
    private var groupId: String { GroupStateCodec.groupId(founder: anna.key, nonce: nonce) }

    private var known: GroupModRules.Known {
        GroupModRules.Known(version: now, members: [anna.hex, mara.hex, otto.hex, tom.hex, lea.hex], admins: [anna.hex],
                            moderators: [mara.hex, otto.hex], banned: [neu.hex])
    }

    private func unsigned(by: Person, version: Int64) -> GroupModeration {
        GroupModeration(groupId: groupId, base: now, version: version, by: by.key, sig: Data(count: 64))
    }

    private func action(by: Person? = nil, remove: [Person] = [], ban: [Person] = [], unban: [Person] = [], add: [Person] = [],
                        version: Int64? = nil) throws -> GroupModeration {
        let by = by ?? mara
        var m = unsigned(by: by, version: version ?? now + 10)
        m.remove = remove.map(\.key)
        m.ban = ban.map { GroupMember(key: $0.key, name: "x") }
        m.unban = unban.map(\.key)
        m.add = add.map { GroupMember(key: $0.key, name: "Neu") }
        return try XCTUnwrap(try GroupAuth.signModeration(m, keys: by.keys))
    }

    private func accept(_ m: GroupModeration, sender: String? = nil, file: StaticString = #filePath, line: UInt = #line) -> GroupModRules.Changes? {
        let d = GroupModRules.decide(m, senderKey: sender ?? m.by.hex, known: known, now: now)
        guard case .accept(let changes) = d else {
            XCTFail("\(d)", file: file, line: line)
            return nil
        }
        return changes
    }

    /// Abgelehnt? Liefert [suspicious].
    @discardableResult
    private func reject(_ m: GroupModeration, sender: String? = nil, known k: GroupModRules.Known? = nil,
                        file: StaticString = #filePath, line: UInt = #line) -> Bool? {
        let d = GroupModRules.decide(m, senderKey: sender ?? m.by.hex, known: k ?? known, now: now)
        guard case .reject(_, let suspicious) = d else {
            XCTFail("\(d)", file: file, line: line)
            return nil
        }
        return suspicious
    }

    func testModeratorRemovesBansUnbansAndAdds() throws {
        XCTAssertEqual(accept(try action(remove: [tom]))?.removed, [tom.hex])
        let banned = accept(try action(ban: [lea]))
        XCTAssertEqual(banned?.removed, [lea.hex])
        XCTAssertEqual(banned?.banned.map(\.key.hex), [lea.hex])
        XCTAssertEqual(accept(try action(unban: [neu]))?.unbanned, [neu.hex])
        // Gesperrte aufnehmen nur zusammen mit dem Entsperren.
        let readd = accept(try action(unban: [neu], add: [neu]))
        XCTAssertEqual(readd?.added.map(\.key.hex), [neu.hex])
    }

    func testNeverAdminsModeratorsOrThemselves() throws {
        XCTAssertEqual(reject(try action(remove: [anna])), true)
        reject(try action(remove: [otto]))
        reject(try action(ban: [anna]))
        reject(try action(ban: [otto]))
        reject(try action(remove: [mara]))
        // Aufnehmen: niemanden, der schon drin ist, keinen Gesperrten ohne Entsperren.
        reject(try action(add: [tom]))
        reject(try action(add: [neu]))
        // Entsperren nur Gesperrte; leere Aktion gilt nicht.
        reject(try action(unban: [tom]))
        reject(try action())
    }

    func testOnlyModeratorsAndOnlyThemselves() throws {
        // Ein normales Mitglied bzw. ein Admin ist kein Moderator (Admins setzen Stände).
        reject(try action(by: tom, remove: [lea]))
        reject(try action(by: anna, remove: [lea]))
        // Zugestellt von jemand anderem.
        XCTAssertEqual(reject(try action(remove: [tom]), sender: otto.hex), true)
        // Abgesetzter Moderator laut eigenem Stand.
        var deposed = known
        deposed.moderators = [otto.hex]
        reject(try action(remove: [tom]), known: deposed)
    }

    func testVersionMustBeNewer() throws {
        reject(try action(remove: [tom], version: now))
        reject(try action(remove: [tom], version: now + GroupStateRules.maxVersionSkewMs + 60_000))
    }

    func testForgedOrTamperedFails() throws {
        let m = try action(remove: [tom])
        // Geändert nach dem Signieren: Lea statt Tom bzw. Version hochgesetzt.
        var otherTarget = m
        otherTarget.remove = [lea.key]
        XCTAssertEqual(reject(otherTarget), true)
        var bumped = m
        bumped.version += 1
        XCTAssertEqual(reject(bumped), true)
        // Von Tom signiert, als Mara ausgegeben.
        var forged = unsigned(by: mara, version: now + 10)
        forged.remove = [lea.key]
        forged.sig = try XEdDSA.sign(privateKey: tom.keys.privateKey, message: GroupStateCodec.moderationMessage(forged))
        XCTAssertEqual(reject(forged), true)
        // Als Gerät von Mara ausgegeben, ohne ihre Geräteliste.
        var asDevice = forged
        asDevice.signer = tom.key
        XCTAssertEqual(reject(asDevice), true)
    }

    func testSignedByADeviceOfTheModerator() throws {
        let device = KeyPair.generate()
        let body = DeviceListBody(account: mara.key, version: 1, issuedAt: now, devices: [
            .init(key: mara.key, kind: DeviceListBody.phone, flags: DeviceListBody.primaryFlag, addedAt: now - 60_000),
            .init(key: device.publicKey, kind: DeviceListBody.tablet, addedAt: now - 1_000, proof: try DeviceListBody.proof(deviceKeys: device, account: mara.key)),
        ]).encode()
        let list = SignedDeviceList(body: body, sig: try DeviceListBody.sign(body, accountKeys: mara.keys))
        var unsigned = unsigned(by: mara, version: now + 5)
        unsigned.remove = [tom.key]
        let m = try XCTUnwrap(try GroupAuth.signModeration(unsigned, keys: device, deviceList: list))
        XCTAssertNotNil(accept(m))
        // Ohne Geräteliste geht es nicht; mit widerrufenem Gerät auch nicht.
        XCTAssertNil(try GroupAuth.signModeration(unsigned, keys: device))
        var withoutList = m
        withoutList.lists = []
        XCTAssertEqual(GroupAuth.verifyModeration(withoutList), .invalid("Gerät gehört nicht zum Moderator"))
        XCTAssertEqual(reject(withoutList, sender: mara.hex), true)
        guard case .reject = GroupModRules.decide(m, senderKey: mara.hex, known: known, now: now, isRevokedDevice: { $0 == device.publicKey.hex }) else {
            return XCTFail("widerrufenes Gerät angenommen")
        }
    }

    func testAnonymousOnlyForNewMembers() throws {
        var m = unsigned(by: mara, version: now + 5)
        m.add = [GroupMember(key: lea.key, name: "x")]
        m.anonymous = [tom.key]
        var withoutLea = known
        withoutLea.members.remove(lea.hex)
        XCTAssertEqual(GroupModRules.problem(m, known: withoutLea), "anonym ohne Aufnahme")
        m.anonymous = [lea.key]
        XCTAssertNil(GroupModRules.problem(m, known: withoutLea))
    }

    func testNewMembersApplyTheBaseStatePlusTheAction() throws {
        var base = GroupUpdate(groupId: groupId, name: "Lauftreff",
                               members: [GroupMember(key: anna.key, name: "Anna"), GroupMember(key: mara.key, name: "Mara"), GroupMember(key: tom.key, name: "Tom")],
                               admins: [anna.key], version: now)
        base.banned = [GroupMember(key: neu.key, name: "Neu")]
        base.moderators = [mara.key]
        let m = try action(remove: [tom], add: [lea])
        let k = GroupModRules.Known.of(base)
        let d = GroupModRules.decide(m, senderKey: mara.hex, known: k, now: now)
        guard case .accept(let changes) = d else { return XCTFail("\(d)") }
        let merged = GroupModRules.applied(base, changes, version: m.version)
        XCTAssertEqual(Set(merged.members.map(\.key.hex)), [anna.hex, mara.hex, lea.hex])
        XCTAssertEqual(merged.version, m.version)
        XCTAssertEqual(merged.banned.map(\.key.hex), [neu.hex])
        // Name, Admins und Moderatoren bleiben wie im Admin-Stand.
        XCTAssertEqual(merged.name, base.name)
        XCTAssertEqual(merged.admins.map(\.hex), [anna.hex])
        XCTAssertEqual(merged.moderators?.map(\.hex), [mara.hex])
    }

    func testCodecRoundTrip() throws {
        let m = try action(ban: [lea], add: [Person()])
        guard case .group(.moderation(let decoded)) = try Payload.decode(try Payload.group(.moderation(m)).encode()) else {
            return XCTFail("keine Moderation")
        }
        XCTAssertEqual(decoded, m)
        XCTAssertTrue(GroupAuth.verifyModeration(decoded).isValid)
        XCTAssertTrue(decoded.lists.isEmpty)
    }

    func testAdminAnswersTheNewMembersQuestion() {
        // Schon Mitglied beim Admin: der geltende Stand.
        XCTAssertEqual(GroupModRules.confirm(known, requester: tom.hex, via: mara.hex), .state)
        // Noch nicht angekommen, aber von einer Moderatorin (bzw. dem Admin) aufgenommen: abwarten.
        let fresh = Person()
        XCTAssertEqual(GroupModRules.confirm(known, requester: fresh.hex, via: mara.hex), .wait)
        XCTAssertEqual(GroupModRules.confirm(known, requester: fresh.hex, via: anna.hex), .wait)
        // Von jemandem, der hier (nicht mehr) Moderator ist – etwa mit einem alten Stand, in dem er es noch war: Absage.
        XCTAssertEqual(GroupModRules.confirm(known, requester: fresh.hex, via: tom.hex), .deny)
        var deposed = known
        deposed.moderators = [otto.hex]
        XCTAssertEqual(GroupModRules.confirm(deposed, requester: fresh.hex, via: mara.hex), .deny)
        // Gesperrte nie, auch nicht über eine Moderatorin.
        XCTAssertEqual(GroupModRules.confirm(known, requester: neu.hex, via: mara.hex), .deny)
    }

    func testAdmissionStaysOpenUntilAnAdminStateIsNewer() throws {
        var admitted = GroupTrust()
        admitted.admittedBy = mara.hex
        admitted.admittedVersion = now
        // Nur der beigelegte (ältere) Stand bzw. gar keiner: noch unbestätigt – auch nach einem Neustart (steht in den
        // Vertrauensdaten).
        XCTAssertTrue(admitted.admissionOpen(adminStateVersion: now - 1))
        XCTAssertTrue(admitted.admissionOpen(adminStateVersion: nil))
        XCTAssertEqual(GroupTrust.decode(admitted.encode())?.admissionOpen(adminStateVersion: now - 1), true)
        // Ein Stand eines Admins seit der Aufnahme: entschieden.
        XCTAssertFalse(admitted.admissionOpen(adminStateVersion: now))
        XCTAssertFalse(admitted.admissionOpen(adminStateVersion: now + 1))
        // Nicht von einem Moderator aufgenommen: nie offen.
        XCTAssertFalse(GroupTrust().admissionOpen(adminStateVersion: nil))
    }
}
