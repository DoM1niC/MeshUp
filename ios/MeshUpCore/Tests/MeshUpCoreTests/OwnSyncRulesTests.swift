import Foundation
import XCTest
@testable import MeshUpCore

/// Uhren im RAM – wie own_clocks (MemoryClocks der App-Tests).
final class MemoryClocks: OwnClocks {
    var map = [String: Int64]()
    var writes = 0
    func clock(_ item: String) -> Int64? { map[item] }
    func setClocks(_ items: [String], at: Int64) {
        writes += 1
        for i in items { map[i] = at }
    }
}

/// Zustandsabgleich der eigenen Geräte (OwnStateRulesTest, GroupSyncTest, BroadcastSyncTest, ChatListSyncTest der App): je Wert
/// gewinnt die letzte Änderung nach der logischen Uhr, auch bei falsch gehenden Geräteuhren; derselbe Abgleich zweimal ändert
/// nichts; ohne weitere Geräte entsteht nichts.
final class OwnSyncRulesTests: XCTestCase {
    private let key = KeyPair.generate().publicKey.hex
    private func contact(saved: Bool = false) -> Contact { Contact(key: key, name: "Max", saved: saved, createdAt: 1) }

    // ---------------------------------------------------------------- Kontakte

    func testAContactSavedOnOneDeviceIsSavedOnTheOther() throws {
        let clocks = MemoryClocks()
        let e = OwnContact(key: key, at: 100, saved: true, name: "Max Muster")
        // Unbekannt: neu mit dem Namen aus dem Abgleich, gespeichert.
        let update = try XCTUnwrap(OwnStateRules.applyContact(key, current: nil, e, clocks: clocks, now: 5, maxName: 64))
        XCTAssertTrue(update.contact.saved)
        XCTAssertEqual(update.contact.name, "Max Muster")
        XCTAssertEqual(update.items, [OwnStateRules.contactItem(key, OwnStateRules.saved)])
        // Bekannt („Nicht in deinen Kontakten“): gespeichert, der eigene Name bleibt.
        let known = try XCTUnwrap(OwnStateRules.applyContact(key, current: contact(), e, clocks: clocks, now: 5, maxName: 64))
        XCTAssertTrue(known.contact.saved)
        XCTAssertEqual(known.contact.name, "Max")
    }

    func testTheSameContactEventTwiceChangesNothing() throws {
        let clocks = MemoryClocks()
        let e = OwnContact(key: key, at: 100, alias: "Chef", blocked: true)
        let first = try XCTUnwrap(OwnStateRules.applyContact(key, current: contact(saved: true), e, clocks: clocks, now: 5, maxName: 64))
        clocks.setClocks(Array(first.items), at: e.at)
        XCTAssertEqual(first.contact.alias, "Chef")
        XCTAssertTrue(first.contact.blocked)
        XCTAssertNil(OwnStateRules.applyContact(key, current: first.contact, e, clocks: clocks, now: 5, maxName: 64))
    }

    func testAnOlderChangeNeverOvertakesANewerOne() throws {
        let clocks = MemoryClocks()
        let newer = OwnContact(key: key, at: 200, alias: "Neu")
        let applied = try XCTUnwrap(OwnStateRules.applyContact(key, current: contact(saved: true), newer, clocks: clocks, now: 5, maxName: 64))
        clocks.setClocks(Array(applied.items), at: newer.at)
        // Kommt die ältere Umbenennung danach an, bleibt die neuere.
        XCTAssertNil(OwnStateRules.applyContact(key, current: applied.contact, OwnContact(key: key, at: 150, alias: "Alt"), clocks: clocks, now: 5, maxName: 64))
        // Gleichzeitige Änderungen an verschiedenen Feldern gelten beide.
        let blocked = try XCTUnwrap(OwnStateRules.applyContact(key, current: applied.contact, OwnContact(key: key, at: 150, blocked: true), clocks: clocks, now: 5, maxName: 64))
        XCTAssertTrue(blocked.contact.blocked)
        XCTAssertEqual(blocked.contact.alias, "Neu")
        // Alias "" = entfernt.
        let cleared = try XCTUnwrap(OwnStateRules.applyContact(key, current: blocked.contact, OwnContact(key: key, at: 300, alias: ""), clocks: clocks, now: 5, maxName: 64))
        XCTAssertNil(cleared.contact.alias)
    }

    func testADeviceWhoseClockIsBehindStillWinsWithItsLaterChange() throws {
        // A (Uhr richtig) benennt um; B (Uhr eine Stunde nach) hat das übernommen und benennt danach um.
        let a = MemoryClocks(), b = MemoryClocks()
        let eventsA = OwnEvents(clocks: a, hasOthers: { true }, now: { 1_000_000 })
        let eventsB = OwnEvents(clocks: b, hasOthers: { true }, now: { 1_000_000 - 3_600_000 })
        let first = try XCTUnwrap(eventsA.contact(key, name: "Max", alias: "Erst"))
        let onB = try XCTUnwrap(OwnStateRules.applyContact(key, current: contact(saved: true), first, clocks: b, now: 0, maxName: 64))
        b.setClocks(Array(onB.items), at: first.at)
        let second = try XCTUnwrap(eventsB.contact(key, name: "Max", alias: "Danach"))
        XCTAssertGreaterThan(second.at, first.at)
        var known = contact(saved: true)
        known.alias = "Erst"
        XCTAssertEqual(OwnStateRules.applyContact(key, current: known, second, clocks: a, now: 0, maxName: 64)?.contact.alias, "Danach")
    }

    // ---------------------------------------------------------------- Chats

    func testChatSwitchesFollowTheLatestChange() throws {
        let clocks = MemoryClocks()
        let muted = OwnChat(chat: key, at: 10, pinned: true, muted: true)
        let u = try XCTUnwrap(OwnStateRules.chatUpdate(muted, clocks: clocks))
        XCTAssertEqual(u.muted, true)
        XCTAssertEqual(u.pinned, true)
        XCTAssertNil(u.favorite)
        XCTAssertFalse(u.clear)
        clocks.setClocks(Array(u.items), at: muted.at)
        // Doppelt: nichts. Älteres „nicht stumm“: nichts. Neueres: gilt.
        XCTAssertNil(OwnStateRules.chatUpdate(muted, clocks: clocks))
        XCTAssertNil(OwnStateRules.chatUpdate(OwnChat(chat: key, at: 9, muted: false), clocks: clocks))
        XCTAssertEqual(OwnStateRules.chatUpdate(OwnChat(chat: key, at: 11, muted: false), clocks: clocks)?.muted, false)
        // Gesperrt und archiviert gehen wie die anderen Schalter.
        let locked = try XCTUnwrap(OwnStateRules.chatUpdate(OwnChat(chat: key, at: 12, locked: true, archived: true), clocks: clocks))
        XCTAssertEqual(locked.locked, true)
        XCTAssertEqual(locked.archived, true)
    }

    func testClearingIsAppliedOnceAndKeepsWhatCameLater() throws {
        let clocks = MemoryClocks()
        let clear = OwnChat(chat: key, at: 50, cleared: 50, upTo: "m9")
        let u = try XCTUnwrap(OwnStateRules.chatUpdate(clear, clocks: clocks))
        XCTAssertTrue(u.clear)
        XCTAssertFalse(u.delete)
        clocks.setClocks(Array(u.items), at: clear.at)
        XCTAssertNil(OwnStateRules.chatUpdate(clear, clocks: clocks))
        // Gelöscht heißt zugleich geleert.
        XCTAssertEqual(OwnStateRules.chatUpdate(OwnChat(chat: key, at: 60, cleared: 60, deleted: true), clocks: clocks)?.delete, true)
        // Bis zur letzten Nachricht, wie sie hier steht – sonst bis zum Zeitpunkt des Leerens, nie in die Zukunft.
        XCTAssertEqual(OwnStateRules.clearCutoff(upToTimestamp: 700, cleared: 900, now: 1000), 700)
        XCTAssertEqual(OwnStateRules.clearCutoff(upToTimestamp: nil, cleared: 900, now: 1000), 900)
        XCTAssertEqual(OwnStateRules.clearCutoff(upToTimestamp: nil, cleared: 5000, now: 1000), 1000)
    }

    // ---------------------------------------------------------------- Reihenfolge: Abgleich vor der Nachricht

    func testReadBeforeTheMessageArrivedMeansNoNotification() {
        XCTAssertEqual(OwnPending.arrival([]), OwnPending.none)
        let read = OwnPending.arrival([OwnPending.read])
        XCTAssertTrue(read.read)
        XCTAssertFalse(read.drop)
        XCTAssertFalse(read.opened)
        // Abgespielt bzw. geöffnet heißt auch gelesen.
        let opened = OwnPending.arrival([OwnPending.opened])
        XCTAssertTrue(opened.read && opened.opened)
        // Für mich gelöscht: kommt gar nicht erst dazu.
        XCTAssertTrue(OwnPending.arrival([OwnPending.read, OwnPending.deleted]).drop)
    }

    // ---------------------------------------------------------------- Häkchen

    func testDeliveryReceiptsAreCollectedPerRecipient() {
        let batch = OwnReceiptBatch(maxIds: 2, maxRecipients: 2)
        let anna = KeyPair.generate().publicKey.hex, ben = KeyPair.generate().publicKey.hex, carl = KeyPair.generate().publicKey.hex
        XCTAssertTrue(batch.add("m1", recipient: anna))
        XCTAssertFalse(batch.add("m1", recipient: ben))
        batch.add("m2", recipient: anna)
        batch.add("m3", recipient: anna)
        batch.add("m1", recipient: carl)
        batch.add("m1", recipient: anna) // doppelt
        let first = batch.drain(at: 7)
        // Höchstens zwei Empfänger mit je zwei Nachrichten je Umschlag – der Rest kommt mit dem nächsten.
        XCTAssertEqual(first.map(\.recipient), [anna, ben])
        XCTAssertEqual(first[0].ids, ["m1", "m2"])
        XCTAssertTrue(first.allSatisfy { $0.delivered == 7 && $0.read == 0 })
        XCTAssertFalse(batch.isEmpty)
        let second = batch.drain(at: 8)
        XCTAssertEqual(Set(second.map { "\($0.recipient):\($0.ids.joined(separator: ","))" }), ["\(anna):m3", "\(carl):m1"])
        XCTAssertTrue(batch.isEmpty)
        XCTAssertTrue(batch.add("m4", recipient: ben))
    }

    // ---------------------------------------------------------------- Ein Gerät: kein Verkehr

    func testSingleDeviceUsersSendNothingAndStoreNoClock() throws {
        let clocks = MemoryClocks()
        var others = false
        let events = OwnEvents(clocks: clocks, hasOthers: { others })
        XCTAssertNil(events.contact(key, name: "Max", saved: true))
        XCTAssertNil(events.chat(key, muted: true))
        XCTAssertNil(events.cleared(key, upTo: "m1", deleted: false))
        XCTAssertNil(events.settings([AccountSync.readReceipts]) { _ in "0" })
        XCTAssertNil(events.profile())
        // Nachrichtendauer: dieselben Bytes wie bisher (die Zeit wie ohne Abgleich).
        XCTAssertEqual(events.timer(key, fallback: 0), 0)
        XCTAssertEqual(clocks.writes, 0)
        // Mit einem zweiten Gerät gehen die Ereignisse raus.
        others = true
        XCTAssertNotNil(events.contact(key, name: "Max", saved: true))
        XCTAssertGreaterThan(clocks.writes, 0)
    }

    func testEventsCarryAClockThatNeverGoesBack() throws {
        let clocks = MemoryClocks()
        var now: Int64 = 1000
        let events = OwnEvents(clocks: clocks, hasOthers: { true }, now: { now })
        XCTAssertEqual(events.chat(key, pinned: true)?.at, 1000)
        // Die Uhr springt zurück: trotzdem ein späterer Zeitstempel.
        now = 500
        XCTAssertEqual(events.chat(key, pinned: false)?.at, 1001)
        // Felder ohne Wert ändern nichts.
        XCTAssertNil(events.chat(key))
        XCTAssertNil(events.contact(key, name: "Max"))
        // Leeren und Löschen: eine Uhr, mit der letzten Nachricht.
        let cleared = try XCTUnwrap(events.cleared(key, upTo: "m7", deleted: true))
        XCTAssertEqual(cleared.upTo, "m7")
        XCTAssertTrue(cleared.deleted)
        XCTAssertEqual(cleared.at, cleared.cleared)
    }

    func testDeviceOnlySettingsAreNeverSent() throws {
        let events = OwnEvents(clocks: MemoryClocks(), hasOthers: { true })
        // Design, Transporte, Push, App-Sperre, Medienqualität: kein Abgleich.
        XCTAssertNil(events.settings(["theme", "lanEnabled", "pushEnabled", "appLock", "mediaQuality", "wallpaperPath", "notifications"]) { _ in "1" })
        let sent = try XCTUnwrap(events.settings(["theme", AccountSync.readReceipts]) { _ in "0" })
        XCTAssertEqual(sent.map(\.key), [AccountSync.readReceipts])
        XCTAssertEqual(sent.single?.value, "0")
    }

    // ---------------------------------------------------------------- Konto-Einstellungen

    func testAccountSettingsRoundTripThroughTheStore() throws {
        let store = try Store(path: nil)
        // Vorgaben wie die App: Lesebestätigungen an, Sichtbarkeit „Alle“, Status für Kontakte.
        XCTAssertEqual(AccountSync.encode(store, AccountSync.readReceipts), "1")
        XCTAssertEqual(AccountSync.encode(store, AccountSync.photoVisibility), "0")
        XCTAssertEqual(AccountSync.encode(store, AccountSync.storyExcept), "")
        let anna = KeyPair.generate().publicKey.hex, ben = KeyPair.generate().publicKey.hex
        var clocks = [String: Int64]()
        let won = AccountSync.apply(store, [
            OwnSetting(key: AccountSync.readReceipts, value: "0", at: 10),
            OwnSetting(key: AccountSync.photoVisibility, value: "2", at: 10),
            OwnSetting(key: AccountSync.groupsAdd, value: "1", at: 10),
            OwnSetting(key: AccountSync.storyExcept, value: "\(ben),\(anna)", at: 10),
            OwnSetting(key: AccountSync.storyMutedPrefix + anna, value: "1", at: 10),
            // Unbekannt bzw. ungültig: überlesen, wie eine ältere App-Version.
            OwnSetting(key: "defaultDisappearingMs", value: "86400000", at: 10),
            OwnSetting(key: AccountSync.lastSeenVisibility, value: "7", at: 10),
        ]) { clocks[$0] }
        XCTAssertEqual(Set(won.keys), [AccountSync.readReceipts, AccountSync.photoVisibility, AccountSync.groupsAdd, AccountSync.storyExcept,
                                       AccountSync.storyMutedPrefix + anna])
        XCTAssertEqual(store.setting("privacy.readReceipts"), "0")
        XCTAssertEqual(store.setting("privacy.photo"), "2")
        XCTAssertEqual(store.setting("privacy.groupsAdd"), "1")
        XCTAssertEqual(AccountSync.encode(store, AccountSync.storyExcept), [anna, ben].sorted().joined(separator: ","))
        XCTAssertTrue(store.mutedStoryAuthors().contains(anna))
        XCTAssertNil(store.setting("privacy.lastSeen"))
        clocks = won
        // Älter als das Gespeicherte: bleibt.
        XCTAssertTrue(AccountSync.apply(store, [OwnSetting(key: AccountSync.readReceipts, value: "1", at: 9)]) { clocks[$0] }.isEmpty)
        XCTAssertEqual(store.setting("privacy.readReceipts"), "0")
        // Neuer: gilt; „an“ heißt bei den Lesebestätigungen kein Eintrag.
        XCTAssertEqual(AccountSync.apply(store, [OwnSetting(key: AccountSync.readReceipts, value: "1", at: 11)]) { clocks[$0] }.keys.first, AccountSync.readReceipts)
        XCTAssertNil(store.setting("privacy.readReceipts"))
        // Filter-Chips gleicht iOS inzwischen ab (ChatFilterOrderTests).
        XCTAssertTrue(AccountSync.isSynced("chatFilterPos:@unread"))
        XCTAssertTrue(AccountSync.isSynced("storyMuted:x:ab12cd34:telegram:12345"))
    }

    // ---------------------------------------------------------------- Gruppen (GroupSyncTest)

    private let anna = String(repeating: "a", count: 64)
    private let carl = String(repeating: "c", count: 64)
    private let dave = String(repeating: "d", count: 64)
    private let eve = String(repeating: "e", count: 64)
    private let xena = String(repeating: "f", count: 64)

    private func member(admin: Bool = false) -> GroupSync.Member { GroupSync.Member(name: "", admin: admin, anonymous: false) }

    private func base() -> GroupSync.State {
        GroupSync.State(name: "Wandern", invite: String(repeating: "11", count: 16), members: [anna: member(admin: true), carl: member()])
    }

    /// Ein eigenes Gerät im Modell: Stand, Uhren und Version. [act] = Admin-Aktion hier, [receive] = Abgleich eines anderen.
    private final class GroupDevice {
        let primary: Bool
        var state: GroupSync.State?
        var version: Int64
        var clocks: [String: Int64]
        var sent = [(GroupSync.State, Int64)]()

        init(primary: Bool, state: GroupSync.State?, version: Int64, clocks: [String: Int64] = [:]) {
            self.primary = primary
            self.state = state
            self.version = version
            self.clocks = clocks
        }

        typealias Snapshot = (state: GroupSync.State, clocks: [String: Int64], version: Int64)

        func act(_ now: Int64, _ change: (GroupSync.State) -> GroupSync.State) -> Snapshot {
            let before = state!
            let after = change(before)
            version = max(now, version + 1)
            let items = GroupSync.changedItems(before, after)
            let at = max(version, LogicalClock.next(now, previous: items.compactMap { clocks[$0] }.max()))
            for i in items { clocks[i] = at }
            state = after
            sent.append((after, version))
            return (after, clocks, version)
        }

        @discardableResult
        func receive(_ remote: Snapshot, _ now: Int64) -> Bool {
            let merge = GroupSync.merge(local: state, localClocks: clocks, localVersion: version, remote: remote.state, remoteClocks: remote.clocks,
                                        remoteVersion: remote.version)
            let rebroadcast = GroupSync.needsRebroadcast(primary: primary, merged: merge.state, local: state, localVersion: version,
                                                         remote: remote.state, remoteVersion: remote.version)
            state = merge.state
            clocks = merge.clocks
            version = max(version, remote.version)
            if rebroadcast {
                version = max(now, version + 1)
                sent.append((merge.state, version))
            }
            return rebroadcast
        }

        var snapshot: Snapshot { (state!, clocks, version) }
    }

    /// Was bei den Mitgliedern gilt: der Stand mit der höchsten Version.
    private func membersSee(_ devices: GroupDevice...) -> GroupSync.State { devices.flatMap(\.sent).max { $0.1 < $1.1 }!.0 }

    func testConcurrentGroupAdditionsOnBothDevicesBothSurvive() {
        let a = GroupDevice(primary: true, state: base(), version: 100)
        let b = GroupDevice(primary: false, state: base(), version: 100)
        let fromA = a.act(1_000) { var s = $0; s.members[self.dave] = self.member(); return s }
        let fromB = b.act(1_001) { var s = $0; s.members[self.eve] = self.member(); return s }
        XCTAssertNil(membersSee(a, b).members[dave])
        XCTAssertTrue(a.receive(fromB, 2_000)) // Hauptgerät: dem geltenden Stand fehlt Dave → neu an die Mitglieder
        XCTAssertFalse(b.receive(fromA, 2_000)) // Zweitgerät schickt nie neu
        XCTAssertEqual(Set(a.state!.members.keys), [anna, carl, dave, eve])
        XCTAssertTrue(a.state!.sameAs(b.state!))
        XCTAssertEqual(Set(membersSee(a, b).members.keys), [anna, carl, dave, eve])
        XCTAssertFalse(b.receive(a.snapshot, 3_000))
        XCTAssertTrue(a.state!.sameAs(b.state!))
    }

    func testTheSameGroupItemChangedOnBothDevicesTheLaterChangeWins() {
        let a = GroupDevice(primary: true, state: base(), version: 100)
        let b = GroupDevice(primary: false, state: base(), version: 100)
        let fromA = a.act(1_000) { var s = $0; s.name = "Wandern 2026"; return s }
        let fromB = b.act(1_500) { var s = $0; s.name = "Bergtour"; return s }
        a.receive(fromB, 2_000)
        b.receive(fromA, 2_000)
        XCTAssertEqual(a.state!.name, "Bergtour")
        XCTAssertEqual(b.state!.name, "Bergtour")
        XCTAssertEqual(membersSee(a, b).name, "Bergtour")
    }

    func testAWrongClockOnOneDeviceDoesNotReorderGroupChanges() {
        let a = GroupDevice(primary: true, state: base(), version: 100)
        let b = GroupDevice(primary: false, state: base(), version: 100)
        let fromA = a.act(10_000_000) { var s = $0; s.name = "Erst"; return s }
        b.receive(fromA, 6_400_000)
        let fromB = b.act(6_400_001) { var s = $0; s.name = "Danach"; return s }
        a.receive(fromB, 10_000_100)
        XCTAssertEqual(a.state!.name, "Danach")
        XCTAssertEqual(b.state!.name, "Danach")
    }

    func testGroupMergingIsIdempotentAndOrderIndependent() {
        let a = GroupDevice(primary: true, state: base(), version: 100)
        let b = GroupDevice(primary: false, state: base(), version: 100)
        let c = GroupDevice(primary: false, state: base(), version: 100)
        let fromB = b.act(1_000) { var s = $0; s.members[self.carl] = nil; s.bans = [self.carl: "Carl"]; return s }
        let fromC = c.act(1_100) { var s = $0; s.name = "Neu"; s.members[self.dave] = self.member(); return s }
        a.receive(fromC, 2_000)
        a.receive(fromB, 2_001)
        let afterFirst = a.state
        a.receive(fromB, 2_002)
        a.receive(fromC, 2_003)
        XCTAssertEqual(a.state, afterFirst)
        c.receive(fromB, 2_000)
        c.receive(fromB, 2_001)
        XCTAssertTrue(a.state!.sameAs(c.state!))
        XCTAssertEqual(Set(a.state!.members.keys), [anna, dave])
        XCTAssertEqual(Set(a.state!.bans.keys), [carl])
        XCTAssertEqual(a.state!.name, "Neu")
    }

    func testADelayedOwnChangeDoesNotOverrideALaterChangeOfAnotherAdmin() {
        let a = GroupDevice(primary: true, state: base(), version: 100)
        let b = GroupDevice(primary: false, state: base(), version: 100)
        let fromB = b.act(1_000) { var s = $0; s.members[self.carl] = nil; return s }
        var xenas = base()
        xenas.members[xena] = member(admin: true)
        let changed = GroupSync.changedItems(a.state, xenas).union([GroupSync.member(carl)])
        a.state = xenas
        a.version = 5_000
        a.clocks = Dictionary(uniqueKeysWithValues: changed.map { ($0, Int64(5_000)) })
        XCTAssertFalse(a.receive(fromB, 6_000))
        XCTAssertNotNil(a.state!.members[carl])
    }

    func testADoubleAcceptanceOfTheSameJoinRequestChangesNothing() {
        var start = base()
        start.members = [anna: member(admin: true)]
        let a = GroupDevice(primary: true, state: start, version: 100)
        let b = GroupDevice(primary: false, state: start, version: 100)
        let fromA = a.act(1_000) { var s = $0; s.members[self.carl] = GroupSync.Member(name: "Carl", admin: false, anonymous: false); return s }
        let fromB = b.act(1_002) { var s = $0; s.members[self.carl] = GroupSync.Member(name: "Carl", admin: false, anonymous: false); return s }
        let mergeA = GroupSync.merge(local: a.state, localClocks: a.clocks, localVersion: a.version, remote: fromB.state, remoteClocks: fromB.clocks,
                                     remoteVersion: fromB.version)
        XCTAssertTrue(mergeA.changed.isEmpty)
        XCTAssertTrue(mergeA.keptLocal.isEmpty)
        XCTAssertFalse(a.receive(fromB, 2_000))
        XCTAssertFalse(b.receive(fromA, 2_000))
        XCTAssertEqual(Set(a.state!.members.keys), [anna, carl])
        XCTAssertEqual(a.state!.members[carl]?.name, "Carl")
    }

    func testOnlyThePrimaryResendsAndOnlyWhenSomethingIsMissing() {
        let s = base()
        var more = s
        more.name = "x"
        XCTAssertFalse(GroupSync.needsRebroadcast(primary: true, merged: s, local: s, localVersion: 200, remote: more, remoteVersion: 100))
        XCTAssertTrue(GroupSync.needsRebroadcast(primary: true, merged: s, local: s, localVersion: 100, remote: more, remoteVersion: 200))
        XCTAssertFalse(GroupSync.needsRebroadcast(primary: false, merged: s, local: s, localVersion: 100, remote: more, remoteVersion: 200))
        XCTAssertFalse(GroupSync.needsRebroadcast(primary: true, merged: more, local: nil, localVersion: 0, remote: more, remoteVersion: 200))
    }

    func testJoinRequestsAreDecidedOnce() {
        XCTAssertEqual(GroupSync.joinAction(primary: true, bridged: false), .now)
        XCTAssertEqual(GroupSync.joinAction(primary: false, bridged: true), .primaryDecides)
        XCTAssertEqual(GroupSync.joinAction(primary: false, bridged: false), .afterDelay)
        XCTAssertEqual(GroupSync.joinAction(primary: true, bridged: false, ageMs: 60_000, otherDevices: true), .late)
        XCTAssertEqual(GroupSync.joinAction(primary: true, bridged: false, ageMs: 5_000, otherDevices: true), .now)
        XCTAssertEqual(GroupSync.joinAction(primary: true, bridged: false, ageMs: 60_000, otherDevices: false), .now)
        let now: Int64 = 10_000_000
        XCTAssertTrue(GroupSync.alreadyDecided(isMember: true, rejectedAt: nil, now: now))
        XCTAssertTrue(GroupSync.alreadyDecided(isMember: false, rejectedAt: now - 60_000, now: now))
        XCTAssertFalse(GroupSync.alreadyDecided(isMember: false, rejectedAt: now - GroupSync.rejectionWindowMs, now: now))
        XCTAssertFalse(GroupSync.alreadyDecided(isMember: false, rejectedAt: nil, now: now))
        XCTAssertTrue((5_000...60_000).contains(GroupSync.secondaryJoinDelayMs))
    }

    func testAnUnknownGroupIsTakenAsItIs() {
        var remote = base()
        remote.name = "Neu"
        let merge = GroupSync.merge(local: nil, localClocks: [:], localVersion: 0, remote: remote, remoteClocks: [GroupSync.name: 7, "unsinn": 9], remoteVersion: 50)
        XCTAssertEqual(merge.state, remote)
        XCTAssertEqual(merge.clocks, [GroupSync.name: 7])
    }

    func testGroupItemNamesAreValidated() {
        XCTAssertTrue(GroupSync.validItem(GroupSync.member(carl)))
        XCTAssertTrue(GroupSync.validItem(GroupSync.ban(carl)))
        XCTAssertFalse(GroupSync.validItem("g.m.xyz"))
        XCTAssertFalse(GroupSync.validItem("setting:readReceipts"))
        XCTAssertTrue(GroupSync.validItem(GroupSync.description))
        XCTAssertTrue(GroupSync.validItem(GroupSync.announce))
        XCTAssertTrue(GroupSync.validItem(GroupSync.community))
    }

    func testGroupNamesTravelWithTheWinner() {
        var local = base(), remote = base()
        local.members[dave] = GroupSync.Member(name: "", admin: false, anonymous: false)
        remote.members[dave] = GroupSync.Member(name: "Dave", admin: false, anonymous: false)
        let merge = GroupSync.merge(local: local, localClocks: [:], localVersion: 100, remote: remote, remoteClocks: [:], remoteVersion: 100)
        XCTAssertEqual(merge.state.members[dave]?.name, "Dave")
        XCTAssertTrue(merge.changed.isEmpty)
        XCTAssertNil(merge.state.bannerHash)
    }

    func testFormat2GroupItemsMergeLikeTheOthers() {
        let a = GroupDevice(primary: true, state: base(), version: 100)
        let b = GroupDevice(primary: false, state: base(), version: 100)
        let fromA = a.act(200) { var s = $0; s.description = "Wir wandern"; s.announce = true; return s }
        let fromB = b.act(201) { var s = $0; s.communityId = "c0ffee00-0000-8000-8000-000000000001"; return s }
        a.receive(fromB, 300)
        b.receive(fromA, 301)
        XCTAssertEqual(a.state, b.state)
        XCTAssertEqual(a.state!.description, "Wir wandern")
        XCTAssertEqual(a.state!.announce, true)
        XCTAssertEqual(a.state!.communityId, "c0ffee00-0000-8000-8000-000000000001")
        XCTAssertEqual(GroupSync.stateOf(a.state!.items()) { _ in "" }.description, a.state!.description)
        var off = base()
        off.announce = false
        XCTAssertEqual(GroupSync.stateOf(off.items()) { _ in "" }.announce, false)
    }

    // ---------------------------------------------------------------- Broadcast-Listen (BroadcastSyncTest)

    private final class ListDevice<S> {
        var state: S?
        var clocks: [String: Int64] = [:]
        let changed: (S?, S) -> Set<String>
        let merge: (S?, [String: Int64], S, [String: Int64]) -> (S, [String: Int64], Set<String>)

        init(changed: @escaping (S?, S) -> Set<String>, merge: @escaping (S?, [String: Int64], S, [String: Int64]) -> (S, [String: Int64], Set<String>)) {
            self.changed = changed
            self.merge = merge
        }

        func change(_ now: Int64, _ f: (S?) -> S) -> (S, [String: Int64]) {
            let after = f(state)
            let items = changed(state, after)
            let at = LogicalClock.next(now, previous: items.compactMap { clocks[$0] }.max())
            for i in items { clocks[i] = at }
            state = after
            return (after, clocks)
        }

        @discardableResult
        func receive(_ remote: (S, [String: Int64])) -> Set<String> {
            let m = merge(state, clocks, remote.0, remote.1)
            state = m.0
            clocks = m.1
            return m.2
        }
    }

    private func broadcastDevice() -> ListDevice<BroadcastSync.State> {
        ListDevice(changed: BroadcastSync.changedItems) { l, lc, r, rc in
            let m = BroadcastSync.merge(local: l, localClocks: lc, remote: r, remoteClocks: rc)
            return (m.state, m.clocks, m.changed)
        }
    }

    private func blist(_ name: String, _ keys: String...) -> BroadcastSync.State {
        BroadcastSync.State(name: name, recipients: Dictionary(uniqueKeysWithValues: keys.map { ($0, "") }))
    }

    func testABroadcastListCreatedOnOneDeviceAppearsOnTheOther() {
        let a = broadcastDevice(), b = broadcastDevice()
        let created = a.change(1_000) { _ in self.blist("", self.carl, self.dave) }
        b.receive(created)
        XCTAssertEqual(Set(b.state!.recipients.keys), [carl, dave])
        XCTAssertEqual(b.state!.name, "")
        XCTAssertTrue(BroadcastSync.merge(local: b.state, localClocks: b.clocks, remote: created.0, remoteClocks: created.1).changed.isEmpty)
    }

    func testBroadcastRenameAndRecipientsBothApply() {
        let a = broadcastDevice(), b = broadcastDevice()
        b.receive(a.change(1_000) { _ in self.blist("", self.carl, self.dave) })
        let renamed = a.change(2_000) { var s = $0!; s.name = "Familie"; return s }
        let edited = b.change(2_001) { var s = $0!; s.recipients[self.carl] = nil; s.recipients[self.eve] = "Eve"; return s }
        a.receive(edited)
        b.receive(renamed)
        for d in [a, b] {
            XCTAssertEqual(d.state!.name, "Familie")
            XCTAssertEqual(Set(d.state!.recipients.keys), [dave, eve])
        }
        XCTAssertEqual(a.state!.recipients[eve], "Eve")
    }

    func testTheLaterRecipientChangeWins() {
        let a = broadcastDevice(), b = broadcastDevice()
        b.receive(a.change(1_000) { _ in self.blist("Team", self.carl) })
        let removed = a.change(2_000) { var s = $0!; s.recipients = [:]; return s }
        let added = b.change(2_500) { var s = $0!; s.recipients[self.dave] = "Dave"; return s }
        a.receive(added)
        b.receive(removed)
        XCTAssertEqual(Set(a.state!.recipients.keys), [dave])
        XCTAssertEqual(Set(b.state!.recipients.keys), [dave])
        let readded = b.change(3_000) { var s = $0!; s.recipients[self.carl] = "Carl"; return s }
        a.receive(readded)
        a.receive(removed)
        b.receive(removed)
        XCTAssertEqual(Set(a.state!.recipients.keys), [carl, dave])
        XCTAssertEqual(Set(b.state!.recipients.keys), [carl, dave])
    }

    func testWithoutClocksTheLocalBroadcastListStays() {
        let merge = BroadcastSync.merge(local: blist("A", carl), localClocks: [:], remote: blist("B", dave), remoteClocks: [:])
        XCTAssertEqual(merge.state.name, "A")
        XCTAssertEqual(Set(merge.state.recipients.keys), [carl])
        XCTAssertTrue(merge.changed.isEmpty)
        XCTAssertTrue(BroadcastSync.validItem(BroadcastSync.name))
        XCTAssertTrue(BroadcastSync.validItem(BroadcastSync.recipient(carl)))
        XCTAssertFalse(BroadcastSync.validItem("bc.r.zz"))
        XCTAssertFalse(BroadcastSync.validItem(GroupSync.name))
    }

    // ---------------------------------------------------------------- Eigene Listen der Chatliste (ChatListSyncTest)

    private let listId = "0b8a9c1e-1111-4222-8333-944445555666"
    private let group = "1f2e3d4c-5b6a-4789-8abc-def012345678"
    private let wa = "x:ab12cd34:AbCdEf123"

    private func chatList(_ name: String, _ chats: String...) -> ChatListSync.State {
        ChatListSync.State(name: name, color: "blue", position: 1, chats: Set(chats))
    }

    private func chatListDevice() -> ListDevice<ChatListSync.State> {
        ListDevice(changed: ChatListSync.changedItems) { l, lc, r, rc in
            let m = ChatListSync.merge(local: l, localClocks: lc, remote: r, remoteClocks: rc)
            return (m.state, m.clocks, m.changed)
        }
    }

    func testAChatListCreatedOnOnePhoneAppearsOnTheOther() {
        let a = chatListDevice(), b = chatListDevice()
        let created = a.change(1_000) { _ in var s = self.chatList("Familie", self.carl, self.group, self.wa); s.emoji = "👪"; return s }
        b.receive(created)
        XCTAssertEqual(b.state!.chats, [carl, group, wa])
        XCTAssertEqual(b.state!.name, "Familie")
        XCTAssertEqual(b.state!.emoji, "👪")
        XCTAssertTrue(ChatListSync.merge(local: b.state, localClocks: b.clocks, remote: created.0, remoteClocks: created.1).changed.isEmpty)
    }

    func testChatListRenameAndChatsBothApply() {
        let a = chatListDevice(), b = chatListDevice()
        b.receive(a.change(1_000) { _ in self.chatList("Arbeit", self.carl) })
        let renamed = a.change(2_000) { var s = $0!; s.name = "Büro"; s.color = "teal"; s.emoji = "💼"; return s }
        let edited = b.change(2_001) { var s = $0!; s.chats.remove(self.carl); s.chats.formUnion([self.dave, self.wa]); return s }
        a.receive(edited)
        b.receive(renamed)
        for d in [a, b] {
            XCTAssertEqual(d.state!.name, "Büro")
            XCTAssertEqual(d.state!.color, "teal")
            XCTAssertEqual(d.state!.emoji, "💼")
            XCTAssertEqual(d.state!.chats, [dave, wa])
        }
    }

    func testTheLaterChangeOfAChatInAListWins() {
        let a = chatListDevice(), b = chatListDevice()
        b.receive(a.change(1_000) { _ in self.chatList("Verein", self.carl) })
        let removed = a.change(2_000) { var s = $0!; s.chats = []; return s }
        let added = b.change(2_500) { var s = $0!; s.chats.insert(self.dave); return s }
        a.receive(added)
        b.receive(removed)
        XCTAssertEqual(a.state!.chats, [dave])
        XCTAssertEqual(b.state!.chats, [dave])
        let readded = b.change(3_000) { var s = $0!; s.chats.insert(self.carl); return s }
        a.receive(readded)
        a.receive(removed)
        XCTAssertEqual(a.state!.chats, [carl, dave])
    }

    func testADeletedChatListStaysDeleted() {
        let a = chatListDevice(), b = chatListDevice()
        b.receive(a.change(1_000) { _ in self.chatList("Schule", self.carl) })
        let deleted = b.change(2_000) { var s = $0!; s.deleted = true; s.chats = []; return s }
        let renamed = a.change(3_000) { var s = $0!; s.name = "Schule 2"; s.chats.insert(self.dave); return s }
        let atB = b.receive(renamed)
        XCTAssertTrue(b.state!.deleted)
        XCTAssertTrue(b.state!.chats.isEmpty)
        XCTAssertTrue(atB.isEmpty, "hier ändert sich nichts")
        let atA = a.receive(deleted)
        XCTAssertTrue(a.state!.deleted)
        XCTAssertTrue(a.state!.chats.isEmpty)
        XCTAssertEqual(atA, [ChatListSync.deleted])
        XCTAssertEqual(a.clocks[ChatListSync.deleted], 2_000)
        var tomb = chatList("X")
        tomb.deleted = true
        XCTAssertTrue(ChatListSync.merge(local: chatList("X", carl), localClocks: [:], remote: tomb, remoteClocks: [:]).state.deleted)
    }

    func testWithoutClocksTheLocalChatListStays() {
        let merge = ChatListSync.merge(local: chatList("A"), localClocks: [:], remote: chatList("B", dave), remoteClocks: [:])
        XCTAssertEqual(merge.state.name, "A")
        XCTAssertTrue(merge.state.chats.isEmpty)
        XCTAssertTrue(merge.changed.isEmpty)
    }

    func testHiddenChatsStayWhenAScreenSaves() {
        let locked = String(repeating: "e", count: 64)
        XCTAssertEqual(ChatListSync.keepHidden(current: [carl, locked], shown: [carl, dave], chosen: [dave]), [locked, dave])
        XCTAssertEqual(ChatListSync.keepHidden(current: [], shown: [carl], chosen: [carl, "kaputt"]), [carl])
    }

    func testChatListNamesItemsAndClocks() {
        XCTAssertTrue(ChatListSync.validChat(carl))
        XCTAssertTrue(ChatListSync.validChat(group))
        XCTAssertTrue(ChatListSync.validChat(wa))
        XCTAssertFalse(ChatListSync.validChat("x:ab12:raum"))
        XCTAssertFalse(ChatListSync.validChat(String(repeating: "C", count: 64)))
        XCTAssertTrue(ChatListSync.validItem(ChatListSync.member(wa)))
        XCTAssertFalse(ChatListSync.validItem("l.m.kaputt"))
        XCTAssertFalse(ChatListSync.validItem(BroadcastSync.name))
        XCTAssertEqual(ChatListSync.parseClock(ChatListSync.clockItem(listId, ChatListSync.member(wa)))?.field, ChatListSync.member(wa))
        XCTAssertEqual(ChatListSync.parseClock("list:\(listId):l.name")?.id, listId)
        XCTAssertNil(ChatListSync.parseClock("chat:\(listId):l.name"))
        XCTAssertNil(ChatListSync.parseClock("list:kaputt:l.name"))
        XCTAssertEqual(ChatListSync.cleanName("  Später\nlesen "), "Später lesen")
        XCTAssertEqual(ChatListSync.cleanName(String(repeating: "x", count: 100)).count, ChatListSync.maxName)
        XCTAssertEqual(ChatListSync.cleanEmoji(" 👨‍👩‍👧 "), "👨‍👩‍👧")
        XCTAssertNil(ChatListSync.cleanEmoji("  "))
        XCTAssertEqual(ChatListSync.cleanColor("teal"), "teal")
        XCTAssertEqual(ChatListSync.cleanColor("ultraviolett"), ChatListSync.defaultColor)
        XCTAssertEqual(ChatListSync.colors.count, 10)
        // Farben wie ChatListColors der App (Index ↔ Name).
        XCTAssertEqual(ChatListSync.colorIndex(ChatListSync.colorName(3)), 3)
    }

    func testChatListClocksForTheWireKeepTheCurrentOnesFirst() {
        let clocks = [ChatListSync.name: Int64(5), ChatListSync.member(dave): 9, ChatListSync.member(carl): 3]
        XCTAssertEqual(ChatListSync.ordered(chatList("A", carl), clocks).map(\.0), [ChatListSync.name, ChatListSync.member(carl), ChatListSync.member(dave)])
    }

    private func ordered(_ current: [(String, Int64)], _ moves: [String: Int64]) -> [String] {
        current.map { ($0.0, moves[$0.0] ?? $0.1) }.sorted { ($0.1, $0.0) < ($1.1, $1.0) }.map(\.0)
    }

    func testMovingOneChatListChangesOnlyThatOne() {
        let now: [(String, Int64)] = [("a", 1_000), ("b", 2_000), ("c", 3_000), ("d", 4_000)]
        let front = ChatListSync.reorder(now, wanted: ["d", "a", "b", "c"])
        XCTAssertEqual(Set(front.keys), ["d"])
        XCTAssertEqual(ordered(now, front), ["d", "a", "b", "c"])
        XCTAssertEqual(ChatListSync.reorder(now, wanted: ["b", "c", "a", "d"]), ["a": 3_500])
        XCTAssertTrue(ChatListSync.reorder(now, wanted: ["a", "b", "c", "d"]).isEmpty)
    }

    func testWithoutRoomAllChatListsAreRenumbered() {
        let now: [(String, Int64)] = [("a", 10), ("b", 11), ("c", 12), ("d", 13)]
        let moves = ChatListSync.reorder(now, wanted: ["a", "c", "b", "d"])
        XCTAssertEqual(ordered(now, moves), ["a", "c", "b", "d"])
        XCTAssertEqual(moves["c"], ChatListSync.positionStep * 2)
        XCTAssertEqual(moves.count, 4)
    }

    func testUnknownListIdsFallAwayAndMissingOnesStayBehind() {
        let now: [(String, Int64)] = [("a", 100), ("b", 200), ("c", 300)]
        let moves = ChatListSync.reorder(now, wanted: ["c", "zz"])
        XCTAssertEqual(ordered(now, moves), ["c", "a", "b"])
        XCTAssertEqual(Set(moves.keys), ["c"])
        let tie: [(String, Int64)] = [("a", 5), ("b", 5)]
        XCTAssertEqual(ordered(tie, ChatListSync.reorder(tie, wanted: ["b", "a"])), ["b", "a"])
    }

    func testTheNewChatListOrderReachesTheOtherPhoneAndTheLaterMoveWins() {
        let a = chatListDevice(), b = chatListDevice()
        b.receive(a.change(1_000) { _ in self.chatList("Arbeit", self.carl) })
        let first = a.change(2_000) { var s = $0!; s.position = 50; return s }
        let later = b.change(3_000) { var s = $0!; s.position = 70; return s }
        a.receive(later)
        b.receive(first)
        XCTAssertEqual(a.state!.position, 70)
        XCTAssertEqual(b.state!.position, 70)
        var moved = chatList("Arbeit", carl)
        moved.position = 9
        XCTAssertEqual(ChatListSync.changedItems(chatList("Arbeit", carl), moved), [ChatListSync.position])
    }
}

private extension Array {
    var single: Element? { count == 1 ? first : nil }
}
