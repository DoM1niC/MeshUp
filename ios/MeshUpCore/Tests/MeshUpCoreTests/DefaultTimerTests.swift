import Foundation
import XCTest
@testable import MeshUpCore

/// Standard-Nachrichtendauer (Privacy/Messenger+DefaultTimer.swift, ChatRepository.applyDefaultTimer der App): neue Chats und
/// Gruppen beginnen mit ihr, bestehende bleiben; die Gegenseite bekommt die Dauer; Abgleich und Koppeln mit den Namen der App.
final class DefaultTimerTests: XCTestCase {
    private let week: Int64 = 7 * 24 * 3_600_000

    func testSettingIsStoredClampedAndSynced() async throws {
        let alice = try await SocialPeer.make("Alice")
        let off = await alice.core.privacy.defaultTimerMs
        XCTAssertEqual(off, 0)
        XCTAssertEqual(AccountSync.encode(alice.core.store, AccountSync.defaultTimer), "0")
        var p = await alice.core.privacy
        p.defaultTimerMs = week
        await alice.core.setPrivacy(p)
        let set = await alice.core.privacy.defaultTimerMs
        XCTAssertEqual(set, week)
        XCTAssertEqual(AccountSync.encode(alice.core.store, AccountSync.defaultTimer), String(week))
        // Mehr als 90 Tage nimmt weder die App noch iOS an.
        XCTAssertFalse(AccountSync.decode(alice.core.store, AccountSync.defaultTimer, String(DefaultTimer.maxMs + 1)))
        XCTAssertFalse(AccountSync.decode(alice.core.store, AccountSync.defaultTimer, "-1"))
        XCTAssertTrue(AccountSync.decode(alice.core.store, AccountSync.defaultTimer, "0"))
        XCTAssertNil(alice.core.store.setting(DefaultTimer.setting), "0 = kein Eintrag")
        XCTAssertTrue(AccountSync.isSynced(AccountSync.defaultTimer))
        XCTAssertEqual(DefaultTimer.clamp(DefaultTimer.maxMs + 1), 0)
        XCTAssertEqual(DefaultTimer.options, [0, 86_400_000, week, 90 * 86_400_000])
    }

    func testNewContactAndGroupStartWithDefaultTimerButExistingChatsStay() async throws {
        let alice = try await SocialPeer.make("Alice"), bob = try await SocialPeer.make("Bob"), carol = try await SocialPeer.make("Carol")
        // Carol schreibt Alice vorher: Dieser Chat besteht schon, die Vorgabe gilt für ihn nicht.
        _ = await carol.core.ensureContact(alice.key, name: "Alice")
        carol.core.store.saveContactFlag(alice.key)
        _ = try await carol.core.send(OutgoingMessage(text: "Hallo"), to: alice.key)
        try await SocialNet.deliver(carol, alice)

        var p = await alice.core.privacy
        p.defaultTimerMs = week
        await alice.core.setPrivacy(p)

        try await alice.core.addContact(ContactCard(key: bob.key, name: "Bob"))
        XCTAssertEqual(alice.core.store.chatSettings(bob.key).disappearingMs, week)
        XCTAssertEqual(alice.core.store.messages(chat: bob.key).filter { $0.kind == .system }.map(\.text), ["timer:\(week)"])
        // Die Gegenseite übernimmt die Dauer.
        try await SocialNet.deliver(alice, bob)
        XCTAssertEqual(bob.core.store.chatSettings(alice.key).disappearingMs, week)

        try await alice.core.addContact(ContactCard(key: carol.key, name: "Carol"))
        XCTAssertEqual(alice.core.store.chatSettings(carol.key).disappearingMs, 0)

        // Noch einmal hinzufügen (schon gespeichert, Chat besteht): nichts Neues.
        try await alice.core.addContact(ContactCard(key: bob.key, name: "Bob"))
        XCTAssertEqual(alice.core.store.messages(chat: bob.key).filter { $0.kind == .system }.count, 1)

        let group = try await alice.core.createGroup(name: "Team", members: [bob.key])
        XCTAssertEqual(alice.core.store.chatSettings(group).disappearingMs, week)
        try await SocialNet.settle([alice, bob])
        XCTAssertEqual(bob.core.store.chatSettings(group).disappearingMs, week)
    }

    func testMessageToGroupMemberStartsWithDefaultTimer() async throws {
        let alice = try await SocialPeer.make("Alice"), bob = try await SocialPeer.make("Bob"), dave = try await SocialPeer.make("Dave")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        _ = await alice.core.ensureContact(dave.key, name: "Dave")
        let group = try await alice.core.createGroup(name: "Verein", members: [bob.key, dave.key])
        try await SocialNet.settle([alice, bob, dave])
        var p = await bob.core.privacy
        p.defaultTimerMs = 86_400_000
        await bob.core.setPrivacy(p)
        await bob.core.startChat(withMember: dave.key, in: group)
        for _ in 0..<50 where bob.core.store.chatSettings(dave.key).disappearingMs == 0 { try await Task.sleep(nanoseconds: 20_000_000) }
        XCTAssertEqual(bob.core.store.chatSettings(dave.key).disappearingMs, 86_400_000)
    }

    func testPairingAndMoveCarryTheDefaultTimer() async throws {
        // iPhone → Android: account/settings.json und DataStore mit dem Namen der App, nur wenn gesetzt.
        var a = RoomAccount()
        XCTAssertFalse(a.json.contains("defaultDisappearingMs"))
        XCTAssertFalse(a.preferences.contains { $0.0 == RoomAccount.Key.defaultTimer })
        a.defaultDisappearingMs = week
        a.silenceUnknownCallers = true
        XCTAssertTrue(a.json.contains("\"silenceUnknownCallers\":true,\"defaultDisappearingMs\":\(week)"), a.json)
        XCTAssertTrue(a.preferences.contains { $0.0 == "privacy_default_timer" && $0.1 == .long(week) })
        // Android → iPhone: aus dem DataStore der App.
        let read = AndroidPairSource.AccountSettings(preferences: ["privacy_default_timer": .long(week)])
        XCTAssertEqual(read.defaultDisappearingMs, week)
        let json = try JSONDecoder().decode(AndroidPairSource.AccountSettings.self, from: Data(#"{"defaultDisappearingMs":86400000}"#.utf8))
        XCTAssertEqual(json.defaultDisappearingMs, 86_400_000)
    }
}
