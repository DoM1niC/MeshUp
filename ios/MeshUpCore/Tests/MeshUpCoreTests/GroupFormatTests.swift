import Foundation
import XCTest
@testable import MeshUpCore

// Formate 2 bis 4 des signierten Gruppenstands (GroupFormat2Test.kt, GroupFormat3Test.kt, GroupFormat4Test.kt): neue Felder
// sind mit eigenen Signaturen (sig2…sig4) geschützt – und Versionen, die nur ältere Formate kennen, nehmen den Stand weiter an.
//
// iOS kennt keine Communitys: Die Community-ID ist hier eine beliebige signierte ID (mehr prüft structureProblem nicht), der
// beigelegte Community-Stand fehlt. Den Abgleich eigener Geräte (GroupSync) gibt es nicht.

private struct Person {
    let keys: KeyPair
    init(_ keys: KeyPair = KeyPair.generate()) { self.keys = keys }
    var key: Data { keys.publicKey }
    var hex: String { keys.publicKey.hex }
}

private let now: Int64 = 1_800_000_000_000

private func sign(_ u: GroupUpdate, founder: Person, nonce: Data) throws -> GroupUpdate {
    try XCTUnwrap(try GroupAuth.sign(u, founder: founder.key, nonce: nonce, keys: founder.keys, known: [])).update
}

private func valid(_ u: GroupUpdate, file: StaticString = #filePath, line: UInt = #line) {
    let check = GroupAuth.verify(u, chain: true)
    XCTAssertTrue(check.isValid, "\(check)", file: file, line: line)
}

private func invalid(_ u: GroupUpdate, file: StaticString = #filePath, line: UInt = #line) {
    let check = GroupAuth.verify(u, chain: true)
    XCTAssertFalse(check.isValid, "\(check)", file: file, line: line)
}

private func encoded(_ u: GroupUpdate) throws -> String {
    try XCTUnwrap(String(data: try Payload.group(.update(u)).encode(), encoding: .isoLatin1))
}

private func roundTrip(_ u: GroupUpdate) throws -> GroupUpdate {
    guard case .group(.update(let decoded)) = try Payload.decode(try Payload.group(.update(u)).encode()) else {
        throw ProtocolError("kein Gruppenstand")
    }
    return decoded
}

/// Die ersten [count] Bytes als Text – das Etikett vor dem Body.
private func label(_ message: Data, _ count: Int) -> String {
    String(decoding: message.prefix(count), as: UTF8.self)
}

/// Format 2: Beschreibung, „nur Admins senden“ und Community sind mitsigniert (sig2).
final class GroupFormat2Tests: XCTestCase {
    private let anna = Person()
    private let bea = Person()
    private let mallory = Person()
    private let nonce = Data(repeating: 3, count: 16)
    private var groupId: String { GroupStateCodec.groupId(founder: anna.key, nonce: nonce) }
    private var communityId: String { GroupStateCodec.groupId(founder: anna.key, nonce: Data(repeating: 9, count: 16)) }

    private func state(description: String? = "Treffen jeden Dienstag", announce: Bool? = true, community: String?? = .none) -> GroupUpdate {
        var u = GroupUpdate(groupId: groupId, name: "Ankündigungen",
                            members: [GroupMember(key: anna.key, name: "Anna"), GroupMember(key: bea.key, name: "Bea"),
                                      GroupMember(key: mallory.key, name: "Mallory")],
                            admins: [anna.key], version: now)
        u.description = description
        u.announce = announce
        u.communityId = community ?? communityId
        return u
    }

    private func signed(_ u: GroupUpdate? = nil) throws -> GroupUpdate { try sign(u ?? state(), founder: anna, nonce: nonce) }

    func testSignsBothFormats() throws {
        let u = try signed()
        XCTAssertNotNil(u.auth?.sig)
        XCTAssertNotNil(u.auth?.sig2)
        valid(u)
    }

    func testNewFieldsCannotBeChanged() throws {
        let u = try signed()
        var c = u
        c.description = "Anders"
        invalid(c)
        c = u
        c.description = nil
        invalid(c)
        c = u
        c.announce = false
        invalid(c)
        c = u
        c.announce = nil
        invalid(c)
        c = u
        c.communityId = GroupStateCodec.groupId(founder: mallory.key, nonce: nonce)
        invalid(c)
        c = u
        c.communityId = nil
        invalid(c)
    }

    func testFormat1FieldsStillProtectedByBoth() throws {
        let u = try signed()
        var c = u
        c.name = "Gekapert"
        invalid(c)
        c = u
        c.admins = [anna.key, mallory.key]
        invalid(c)
    }

    func testStrippingTheSecondSignatureFails() throws {
        let u = try signed()
        var c = u
        c.auth?.sig2 = nil
        invalid(c)
        let other = try signed(state(description: "Andere"))
        c = u
        c.auth?.sig2 = other.auth?.sig2
        invalid(c)
    }

    func testOlderAdminWithoutFormat2IsAccepted() throws {
        // Eine Version ohne Communitys kennt die Felder nicht und signiert nur Format 1.
        var olderVersion = try signed(state(description: nil, announce: nil, community: .some(nil)))
        olderVersion.auth?.sig2 = nil
        valid(olderVersion)
        XCTAssertFalse(GroupStateCodec.needsFormat2(olderVersion))
    }

    func testOlderVersionVerifiesTheFormat1Signature() throws {
        // So prüft eine Version mit Signaturen, aber ohne Communitys: Sie liest die neuen Felder nicht und rechnet Format 1.
        let u = try signed()
        var seenByOlder = u
        seenByOlder.description = nil
        seenByOlder.announce = nil
        seenByOlder.communityId = nil
        seenByOlder.auth?.sig2 = nil
        seenByOlder.auth?.sig3 = nil
        seenByOlder.auth?.sig4 = nil
        XCTAssertTrue(XEdDSA.verify(publicKey: anna.key, message: GroupStateCodec.stateMessage(seenByOlder, by: anna.key, format: 1),
                                    signature: try XCTUnwrap(u.auth?.sig)))
        valid(seenByOlder)
    }

    func testWithoutNewFieldsNothingNewIsEncoded() throws {
        let text = try encoded(state(description: nil, announce: nil, community: .some(nil)))
        for field in ["description", "announce", "communityId", "community"] { XCTAssertFalse(text.contains(field), field) }
        let decoded = try roundTrip(try signed())
        XCTAssertEqual(decoded.description, "Treffen jeden Dienstag")
        XCTAssertEqual(decoded.announce, true)
        XCTAssertEqual(decoded.communityId, communityId)
        valid(decoded)
    }

    func testStructureLimits() throws {
        invalid(try signed(state(description: String(repeating: "x", count: GroupStateCodec.maxDescription + 1))))
        // Eine Gruppen-ID der Version 4 ist keine Community-ID.
        invalid(try signed(state(community: "0b6e1d0c-1c33-4f2b-9a77-2f3c1d4e5f60")))
    }

    func testLabelsAreDistinct() {
        let u = state()
        XCTAssertEqual(label(GroupStateCodec.stateMessage(u, by: anna.key, format: 1), 20), "MeshUp-group-state/1")
        XCTAssertEqual(label(GroupStateCodec.stateMessage(u, by: anna.key, format: 2), 20), "MeshUp-group-state/2")
    }
}

/// Format 3: `calls` (Gruppenanrufe ein/aus) ist mit einer dritten Signatur (sig3) geschützt.
final class GroupFormat3Tests: XCTestCase {
    private let anna = Person()
    private let bea = Person()
    private let mallory = Person()
    private let nonce = Data(repeating: 5, count: 16)
    private var groupId: String { GroupStateCodec.groupId(founder: anna.key, nonce: nonce) }
    private var communityId: String { GroupStateCodec.groupId(founder: anna.key, nonce: Data(repeating: 7, count: 16)) }

    private func state(calls: Bool? = false, announce: Bool? = true) -> GroupUpdate {
        var u = GroupUpdate(groupId: groupId, name: "Ankündigungen",
                            members: [GroupMember(key: anna.key, name: "Anna"), GroupMember(key: bea.key, name: "Bea"),
                                      GroupMember(key: mallory.key, name: "Mallory")],
                            admins: [anna.key], version: now)
        u.description = "Nur lesen"
        u.announce = announce
        u.communityId = communityId
        u.calls = calls
        return u
    }

    private func signed(_ u: GroupUpdate? = nil) throws -> GroupUpdate { try sign(u ?? state(), founder: anna, nonce: nonce) }

    func testSignsAllThreeFormats() throws {
        let u = try signed()
        XCTAssertNotNil(u.auth?.sig)
        XCTAssertNotNil(u.auth?.sig2)
        XCTAssertNotNil(u.auth?.sig3)
        valid(u)
        XCTAssertTrue(GroupStateCodec.needsFormat3(u))
    }

    func testCallsCannotBeChanged() throws {
        let u = try signed()
        // Ein Mitglied kann Gruppenanrufe weder ein- noch „unbekannt“ (nil) schalten.
        var c = u
        c.calls = true
        invalid(c)
        c = u
        c.calls = nil
        invalid(c)
        // Format-2-Felder sind weiter geschützt (sig2 und sig3).
        c = u
        c.announce = false
        invalid(c)
        c = u
        c.description = "Anders"
        invalid(c)
    }

    func testStrippingTheThirdSignatureFails() throws {
        let u = try signed()
        var c = u
        c.auth?.sig3 = nil
        invalid(c)
        let other = try signed(state(calls: true))
        c = u
        c.auth?.sig3 = other.auth?.sig3
        invalid(c)
        // Die dritte Signatur gilt nicht als zweite (eigene Etiketten).
        c = u
        c.auth?.sig2 = u.auth?.sig3
        invalid(c)
    }

    func testFormat2AdminWithoutCallsIsAccepted() throws {
        // Eine Version mit Communitys, aber ohne Format 3 kennt `calls` nicht und signiert nur Format 1 und 2.
        var format2Version = try signed(state(calls: nil))
        format2Version.auth?.sig3 = nil
        format2Version.auth?.sig4 = nil
        valid(format2Version)
        XCTAssertFalse(GroupStateCodec.needsFormat3(format2Version))
    }

    func testFormat2VersionVerifiesItsSignatures() throws {
        // So prüft eine Version mit Format 2: Sie liest `calls` und sig3 nicht und rechnet Format 1 und 2 – der Stand bleibt gültig.
        let u = try signed()
        var seenByFormat2 = u
        seenByFormat2.calls = nil
        seenByFormat2.auth?.sig3 = nil
        seenByFormat2.auth?.sig4 = nil
        XCTAssertTrue(XEdDSA.verify(publicKey: anna.key, message: GroupStateCodec.stateMessage(seenByFormat2, by: anna.key, format: 1),
                                    signature: try XCTUnwrap(u.auth?.sig)))
        XCTAssertTrue(XEdDSA.verify(publicKey: anna.key, message: GroupStateCodec.stateMessage(seenByFormat2, by: anna.key, format: 2),
                                    signature: try XCTUnwrap(u.auth?.sig2)))
        valid(seenByFormat2)
    }

    func testWithoutCallsNothingNewIsEncoded() throws {
        XCTAssertFalse(try encoded(state(calls: nil)).contains("calls"))
        let decoded = try roundTrip(try signed())
        XCTAssertEqual(decoded.calls, false)
        XCTAssertNotNil(decoded.auth?.sig3)
        valid(decoded)
        let on = try roundTrip(try signed(state(calls: true)))
        XCTAssertEqual(on.calls, true)
        valid(on)
    }

    func testLabelsAreDistinctAndNoPrefixOfEachOther() {
        let u = state()
        let labels = (1...3).map { label(GroupStateCodec.stateMessage(u, by: anna.key, format: $0), 20) }
        XCTAssertEqual(labels, ["MeshUp-group-state/1", "MeshUp-group-state/2", "MeshUp-group-state/3"])
    }
}

/// Format 4: Die Moderatoren sind mit einer vierten Signatur (sig4) geschützt.
final class GroupFormat4Tests: XCTestCase {
    private let anna = Person()
    private let mara = Person()
    private let tom = Person()
    private let nonce = Data(repeating: 9, count: 16)
    private var groupId: String { GroupStateCodec.groupId(founder: anna.key, nonce: nonce) }

    private func state(moderators: [Data]?? = .none) -> GroupUpdate {
        var u = GroupUpdate(groupId: groupId, name: "Lauftreff",
                            members: [GroupMember(key: anna.key, name: "Anna"), GroupMember(key: mara.key, name: "Mara"),
                                      GroupMember(key: tom.key, name: "Tom")],
                            admins: [anna.key], version: now)
        u.description = nil
        u.announce = false
        u.calls = true
        u.moderators = moderators ?? [mara.key]
        return u
    }

    private func signed(_ u: GroupUpdate? = nil) throws -> GroupUpdate { try sign(u ?? state(), founder: anna, nonce: nonce) }

    func testSignsAllFourFormats() throws {
        let u = try signed()
        XCTAssertNotNil(u.auth?.sig3)
        XCTAssertNotNil(u.auth?.sig4)
        valid(u)
        XCTAssertTrue(GroupStateCodec.needsFormat4(u))
        // Auch ohne Moderatoren (leere Liste) gilt Format 4.
        valid(try signed(state(moderators: [])))
    }

    func testModeratorsCannotBeChanged() throws {
        let u = try signed()
        // Ein Mitglied kann sich weder zum Moderator machen noch die Liste „unbekannt“ (nil) setzen.
        var c = u
        c.moderators = [mara.key, tom.key]
        invalid(c)
        c = u
        c.moderators = []
        invalid(c)
        c = u
        c.moderators = nil
        invalid(c)
        c = u
        c.auth?.sig4 = nil
        invalid(c)
        c = u
        c.auth?.sig4 = u.auth?.sig3
        invalid(c)
    }

    func testStructureOfModerators() throws {
        // Moderatoren sind Mitglieder, keine Admins, nicht doppelt.
        let outsider = try signed(state(moderators: [Person().key]))
        invalid(outsider)
        XCTAssertEqual(GroupAuth.structureProblem(outsider), "Moderator ohne Mitgliedschaft")
        let admin = try signed(state(moderators: [anna.key]))
        invalid(admin)
        XCTAssertEqual(GroupAuth.structureProblem(admin), "Moderator ist Admin")
        let twice = try signed(state(moderators: [mara.key, mara.key]))
        invalid(twice)
        XCTAssertEqual(GroupAuth.structureProblem(twice), "Moderator doppelt")
    }

    func testFormat3VersionStillAcceptsTheState() throws {
        // So prüft eine Version mit Format 3: Sie liest `moderators` und sig4 nicht – Format 1 bis 3 stimmen weiter.
        let u = try signed()
        var seenByFormat3 = u
        seenByFormat3.moderators = nil
        seenByFormat3.auth?.sig4 = nil
        XCTAssertTrue(XEdDSA.verify(publicKey: anna.key, message: GroupStateCodec.stateMessage(seenByFormat3, by: anna.key, format: 3),
                                    signature: try XCTUnwrap(u.auth?.sig3)))
        valid(seenByFormat3)
        // Und ein Stand einer Version mit Format 3 (ohne Moderatoren) gilt hier.
        var older = try signed(state(moderators: .some(nil)))
        older.auth?.sig4 = nil
        valid(older)
        XCTAssertFalse(GroupStateCodec.needsFormat4(older))
    }

    func testCodecKeepsModerators() throws {
        let decoded = try roundTrip(try signed())
        XCTAssertEqual(decoded.moderators?.map(\.hex), [mara.hex])
        valid(decoded)
    }

    func testLabelsAreDistinctAndNoPrefixOfEachOther() {
        let u = state()
        var m = GroupModeration(groupId: groupId, base: now, version: now + 1, by: mara.key, sig: Data(count: 64))
        m.remove = [tom.key]
        XCTAssertEqual(label(GroupStateCodec.stateMessage(u, by: anna.key, format: 4), 20), "MeshUp-group-state/4")
        XCTAssertEqual(label(GroupStateCodec.moderationMessage(m), 18), "MeshUp-group-mod/1")
        let all = ["MeshUp-group-state/1", "MeshUp-group-state/2", "MeshUp-group-state/3", "MeshUp-group-state/4", "MeshUp-group-mod/1",
                   "MeshUp-group-admin/1", "MeshUp-group-id/1"]
        // Dieselben Etiketten wie in GroupStateCodec.
        let used = (1...4).compactMap { GroupStateCodec.stateLabels[$0] } + [GroupStateCodec.modLabel, GroupStateCodec.adminLabel, GroupStateCodec.idLabel]
        XCTAssertEqual(used.map { String(decoding: $0, as: UTF8.self) }, all)
        for a in all {
            for b in all where a != b { XCTAssertFalse(b.hasPrefix(a), "\(a) ist Anfang von \(b)") }
        }
    }
}
