import Foundation
import XCTest
@testable import MeshUpCore

/// Wen man in einer Gruppe erwähnen kann – mit welchem Namen im Text, wie in den Vorschlägen, ohne Pseudonyme aufzudecken
/// (MentionPeopleTest.kt der App).
final class MentionPeopleTests: XCTestCase {
    func testNetGroupShowsTheNumberAndUsesTheNetId() throws {
        let x = "x:12345678:whatsapp:lid-111", nameless = "x:12345678:whatsapp:4917"
        let members = [NetMemberInfo(key: me, name: "", role: nil), NetMemberInfo(key: x, name: "Anna", role: nil), NetMemberInfo(key: nameless, name: "", role: nil)]
        var ghost = NetGhostInfo(id: x, bridge: "12345678ab", network: "whatsapp", remoteId: "@whatsapp_lid-111:bridge.meshup.invalid")
        ghost.name = "Anna B."
        ghost.identifiers = ["tel:+4915123"]
        let other = NetGhostInfo(id: nameless, bridge: "12345678ab", network: "whatsapp", remoteId: "@whatsapp_4917:bridge.meshup.invalid")
        let people = MentionPeople.of(net: members, ghosts: [x: ghost, nameless: other], isMine: { $0 == self.me })
        let a = try XCTUnwrap(people[x])
        XCTAssertEqual(a.label, "Anna")
        XCTAssertEqual(a.shown, "Anna B.")
        XCTAssertEqual(a.detail, "+4915123")
        XCTAssertTrue(a.openable)
        XCTAssertEqual(people[nameless]?.label, "4917")
        XCTAssertEqual(people[me]?.me, true)
        // Die Nummer findet sie auch.
        XCTAssertEqual(MentionPeople.suggestions(people.values, query: "15123", allLabel: "alle").compactMap { $0.person?.id }, [x])
    }

    private let me = String(repeating: "a", count: 64)
    private let anna = String(repeating: "b", count: 64)
    private let pseudonym = String(repeating: "c", count: 64)
    private let bea = String(repeating: "d", count: 64)

    private func member(_ key: String, _ name: String, anonymous: Bool = false) -> GroupMemberInfo {
        GroupMemberInfo(key: key, name: name, anonymous: anonymous)
    }

    private func contact(_ key: String, name: String, alias: String? = nil) -> Contact {
        var c = Contact(key: key, name: name, saved: true, createdAt: 1)
        c.alias = alias
        return c
    }

    func testMeshGroupUsesTheGroupNameInTheTextAndMyNameForDisplay() {
        let members = [member(me, "Dominic"), member(anna, "Anna Müller"), member(bea, "")]
        let contacts = [anna: contact(anna, name: "Anna Müller", alias: "Mama"), bea: contact(bea, name: "Bea")]
        let people = MentionPeople.of(members, contacts: contacts, isMine: { $0 == self.me })
        let a = people[anna]!
        XCTAssertEqual(a.label, "Anna Müller")
        XCTAssertEqual(a.known, "Mama")
        XCTAssertEqual(a.shown, "Mama")
        XCTAssertEqual(a.detail, "Anna Müller")
        XCTAssertTrue(a.showsAvatar)
        XCTAssertTrue(a.openable)
        // Ohne Namen im Gruppenstand: der Name aus dem Profil.
        XCTAssertEqual(people[bea]!.label, "Bea")
        XCTAssertNil(people[bea]!.known)
        XCTAssertTrue(people[me]!.me)
        XCTAssertFalse(people[me]!.openable)
    }

    func testPseudonymKeepsItsGroupNameAndNothingElse() {
        // Ein anonymes Mitglied: Schlüssel = Pseudonym, Name = Name in der Gruppe. Selbst wenn zufällig ein Kontakt mit dem
        // Schlüssel existiert, kommt von ihm nichts in Text, Anzeige oder Bild – und keine Kontakt-Info.
        let members = [member(pseudonym, "Fuchs", anonymous: true)]
        let contacts = [pseudonym: contact(pseudonym, name: "Echter Name", alias: "Geheim")]
        let p = MentionPeople.of(members, contacts: contacts, isMine: { _ in false })[pseudonym]!
        XCTAssertEqual(p.id, pseudonym)
        XCTAssertEqual(p.label, "Fuchs")
        XCTAssertNil(p.known)
        XCTAssertFalse(p.showsAvatar)
        XCTAssertNil(p.detail)
        XCTAssertFalse(p.openable)
        // Als mein eigenes Pseudonym: „ich“ – es taucht in den Vorschlägen nicht auf.
        let mine = MentionPeople.of(members, contacts: [:], isMine: { $0 == self.pseudonym })
        XCTAssertTrue(mine[pseudonym]!.me)
        XCTAssertEqual(MentionPeople.suggestions(mine.values, query: "", allLabel: "alle"), [])
    }

    func testSuggestionsStartWithEveryoneThenRankedMembersWithoutMe() {
        let members = [member(me, "Dominic"), member(anna, "Anna"), member(bea, "Bernd Albers"), member(pseudonym, "Alex")]
        let people = MentionPeople.of(members, contacts: [:], isMine: { $0 == self.me })
        let all = MentionPeople.suggestions(people.values, query: "", allLabel: "alle")
        XCTAssertNil(all.first?.person, "„alle“ zuerst")
        XCTAssertEqual(all.dropFirst().map { $0.person!.label }, ["Alex", "Anna", "Bernd Albers"])
        // „al“: „alle“ passt, dann Alex (Anfang), dann Bernd Albers (Wort).
        let al = MentionPeople.suggestions(people.values, query: "al", allLabel: "alle")
        XCTAssertNil(al.first?.person)
        XCTAssertEqual(al.dropFirst().map { $0.person!.label }, ["Alex", "Bernd Albers"])
        // „an“: „alle“ passt nicht mehr.
        XCTAssertEqual(MentionPeople.suggestions(people.values, query: "an", allLabel: "alle").map { $0.person?.label }, ["Anna"])
        XCTAssertTrue(MentionPeople.suggestions(people.values, query: "zz", allLabel: "alle").isEmpty)
        // Ohne „alle“ (Bildunterschrift im Status).
        XCTAssertEqual(MentionPeople.suggestions(people.values, query: "", allLabel: "alle", all: false).count, 3)
    }

    func testNoOneElseNoEveryone() {
        // Allein in der Gruppe: niemand zum Erwähnen, auch nicht „alle“.
        let people = MentionPeople.of([member(me, "Dominic")], contacts: [:], isMine: { $0 == self.me })
        XCTAssertTrue(MentionPeople.suggestions(people.values, query: "", allLabel: "alle").isEmpty)
    }
}
