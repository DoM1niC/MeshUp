import Foundation
import XCTest
@testable import MeshUpCore

/// Alle Filter-Chips sortierbar wie bei WhatsApp (ChatFilterOrder): eingebaute, Netze und eigene Listen in einer Reihenfolge,
/// eingebaute und Netze ausblendbar, abgeglichen über die Konto-Einstellungen. Portiert aus ChatFilterOrderTest und
/// ChatFilterNetworksTest der App (ohne die Kopplungsdatei, die iOS dafür nicht liest).
final class ChatFilterOrderTests: XCTestCase {
    private let family = "0b8a9c1e-1111-4222-8333-944445555666"
    private let work = "1b8a9c1e-1111-4222-8333-944445555666"
    private let unread = ChatFilterOrder.unread
    private let favorites = ChatFilterOrder.favorites
    private let groups = ChatFilterOrder.groups
    private let wa = ChatFilterOrder.netKey("whatsapp")
    private let sig = ChatFilterOrder.netKey("signal")
    private let tg = ChatFilterOrder.netKey("telegram")
    private let nets = ["whatsapp", "signal"]

    /// Listen wie in der Datenbank: angelegt zur Uhrzeit (Zahl = Zeitpunkt).
    private var lists: [(String, Int64)] { [(family, 1_700_000_000_000), (work, 1_700_000_100_000)] }

    private func after(_ lists: [(String, Int64)], _ stored: [String: Int64], _ moves: ChatFilterOrder.Moves, networks: [String] = []) -> [String] {
        let l = lists.map { ($0.0, moves.lists[$0.0] ?? $0.1) }
        return ChatFilterOrder.order(l, stored: stored.merging(moves.fixed) { _, n in n }, networks: networks)
    }

    // ---------------------------------------------------------------- ChatFilterOrderTest

    func testWithoutAnyChangeTheBuiltinFiltersComeFirst() {
        XCTAssertEqual(ChatFilterOrder.order(lists, stored: [:]), [unread, favorites, groups, family, work])
        XCTAssertEqual(ChatFilterOrder.order([("a", 1024), ("b", 2048)], stored: [:]), [unread, favorites, groups, "a", "b"])
        XCTAssertEqual(ChatFilterOrder.order([], stored: [:]), [unread, favorites, groups])
    }

    func testASingleListCanMoveBeforeUnreadAndOnlyItGetsANewNumber() {
        let one: [(String, Int64)] = [(family, 1_700_000_000_000)]
        let moves = ChatFilterOrder.reorder(one, stored: [:], wanted: [family, unread, favorites, groups])
        XCTAssertEqual(Set(moves.lists.keys), [family])
        XCTAssertTrue(moves.fixed.isEmpty)
        XCTAssertLessThan(moves.lists[family]!, ChatFilterOrder.defaultPosition(unread))
        XCTAssertEqual(after(one, [:], moves), [family, unread, favorites, groups])
    }

    func testBuiltinFiltersMoveBetweenListsAndOnlyTheyGetANewNumber() {
        let moves = ChatFilterOrder.reorder(lists, stored: [:], wanted: [favorites, family, unread, work, groups])
        XCTAssertEqual(after(lists, [:], moves), [favorites, family, unread, work, groups])
        XCTAssertTrue(moves.lists.isEmpty)
        XCTAssertEqual(Set(moves.fixed.keys), [unread, groups])
        XCTAssertTrue(ChatFilterOrder.reorder(lists, stored: [:], wanted: [unread, favorites, groups, family, work]).isEmpty)
    }

    func testStoredNumbersWinOverTheDefaultAndUnknownKeysFallAway() {
        let stored = [groups: Int64(1_700_000_050_000)]
        XCTAssertEqual(ChatFilterOrder.order(lists, stored: stored), [unread, favorites, family, groups, work])
        let moves = ChatFilterOrder.reorder(lists, stored: stored, wanted: [work, "@archiv", "kaputt"])
        XCTAssertEqual(after(lists, stored, moves), [work, unread, favorites, family, groups])
    }

    func testNewListsGoBehindEverythingEvenBehindAMovedBuiltin() {
        let now: Int64 = 1_700_000_200_000
        XCTAssertEqual(ChatFilterOrder.newPosition(now: now, lists: lists.map(\.1), stored: [:]), now)
        XCTAssertEqual(ChatFilterOrder.newPosition(now: now, lists: lists.map(\.1), stored: [groups: now + 5_000]), now + 5_001)
    }

    func testHiddenFiltersAreNoChipsAndASelectedOneFallsBackToAll() {
        let order = [family, unread, favorites, groups, work]
        XCTAssertEqual(ChatFilterOrder.visible(order, hidden: [favorites, groups]), [family, unread, work])
        XCTAssertEqual(ChatFilterOrder.visible(order, hidden: [family]), order)
        XCTAssertEqual(ChatFilterOrder.effective(groups, hidden: [unread]), groups)
        XCTAssertNil(ChatFilterOrder.effective(groups, hidden: [groups]))
        XCTAssertNil(ChatFilterOrder.effective(nil, hidden: [groups]))
    }

    func testStoredTextSurvivesAndBrokenEntriesFallAway() {
        let positions: [String: Int64] = [unread: -5, groups: 1_700_000_050_000]
        XCTAssertEqual(ChatFilterOrder.decodePositions(ChatFilterOrder.encodePositions(positions.merging([family: 3]) { a, _ in a })), positions)
        XCTAssertEqual(ChatFilterOrder.decodePositions(["@unread=7", "@groups=x", "@archiv=3", "kaputt"]), [unread: 7])
        XCTAssertEqual(ChatFilterOrder.decodePositions(nil), [:])
        XCTAssertEqual(ChatFilterOrder.cleanHidden([groups, "@archiv", family]), [groups])
        XCTAssertTrue(ChatFilterOrder.validKey(unread) && ChatFilterOrder.validKey(family))
        XCTAssertFalse(ChatFilterOrder.validKey("@archiv") || ChatFilterOrder.validKey("list:x"))
    }

    func testOrderAndHiddenAreAccountSettingsPerFilter() throws {
        for f in ChatFilterOrder.builtin {
            XCTAssertTrue(AccountSync.isSynced(ChatFilterSync.posKey(f)))
            XCTAssertTrue(AccountSync.isSynced(ChatFilterSync.hiddenKey(f)))
        }
        XCTAssertFalse(AccountSync.isSynced(ChatFilterSync.posKey("@archiv")))
        XCTAssertFalse(AccountSync.isSynced(ChatFilterSync.hiddenKey(family)))
        // Nie verschoben: die Standardzahl geht mit – auf jedem Gerät dieselbe.
        let empty = try Store(path: nil)
        XCTAssertEqual(AccountSync.encode(empty, ChatFilterSync.posKey(favorites)), String(ChatFilterOrder.defaultPosition(favorites)))
        let changed = ChatFilterSettings(positions: [unread: 42, groups: -7], hidden: [favorites])
        let source = try Store(path: nil)
        source.setChatFilterSettings(changed)
        let target = try Store(path: nil)
        for key in ChatFilterSync.builtinKeys { XCTAssertTrue(AccountSync.decode(target, key, try XCTUnwrap(AccountSync.encode(source, key)))) }
        XCTAssertEqual(target.chatFilterSettings().hidden, changed.hidden)
        XCTAssertEqual(ChatFilterOrder.positions(target.chatFilterSettings().positions), ChatFilterOrder.positions(changed.positions))
        XCTAssertFalse(AccountSync.decode(target, ChatFilterSync.posKey(unread), "vorn"))
        XCTAssertFalse(AccountSync.decode(target, ChatFilterSync.hiddenKey(unread), "ja"))
    }

    func testTheLaterChangeWinsPerFilterAndDifferentFiltersBothApply() throws {
        // Handy A blendet „Gruppen“ aus, Handy B schiebt zugleich „Ungelesen“ – beides gilt überall.
        let fromA = OwnSetting(key: ChatFilterSync.hiddenKey(groups), value: "1", at: 10)
        let fromB = OwnSetting(key: ChatFilterSync.posKey(unread), value: "99", at: 10)
        let a = try Store(path: nil)
        a.setChatFilterSettings(ChatFilterSettings(hidden: [groups]))
        let b = try Store(path: nil)
        b.setChatFilterSettings(ChatFilterSettings(positions: [unread: 99]))
        _ = AccountSync.apply(a, [fromB], clock: { _ in nil })
        _ = AccountSync.apply(b, [fromA], clock: { _ in nil })
        XCTAssertEqual(a.chatFilterSettings(), b.chatFilterSettings())
        // Eine ältere Änderung, die noch unterwegs war, holt „Gruppen“ nicht zurück.
        let clocks = [ChatFilterSync.hiddenKey(groups): Int64(10)]
        let stale = AccountSync.apply(a, [OwnSetting(key: ChatFilterSync.hiddenKey(groups), value: "0", at: 9)], clock: { clocks[$0] })
        XCTAssertTrue(stale.isEmpty)
        XCTAssertEqual(a.chatFilterSettings().hidden, [groups])
        _ = AccountSync.apply(a, [OwnSetting(key: ChatFilterSync.hiddenKey(groups), value: "0", at: 11)], clock: { clocks[$0] })
        XCTAssertEqual(a.chatFilterSettings().hidden, [])
    }

    func testOlderDataKeepsItsListOrderAndUnknownNamesAreIgnored() throws {
        let stored = [groups: Int64(1_700_000_050_000)]
        let listMoves = ChatListSync.reorder(lists, wanted: [work, family])
        let l = lists.map { ($0.0, listMoves[$0.0] ?? $0.1) }
        let combined = ChatFilterOrder.order(l, stored: stored)
        XCTAssertEqual(combined.filter { !ChatFilterOrder.isBuiltin($0) }, [work, family])
        XCTAssertEqual(Array(combined.prefix(2)), [unread, favorites])
        XCTAssertTrue(ChatFilterOrder.reorder(l, stored: stored, wanted: combined).isEmpty)
        XCTAssertEqual(ChatFilterOrder.order(l, stored: [:]), [unread, favorites, groups, work, family])
        let s = try Store(path: nil)
        let won = AccountSync.apply(s, [OwnSetting(key: ChatFilterSync.posKey("@archiv"), value: "5", at: 5)], clock: { _ in nil })
        XCTAssertTrue(won.isEmpty)
        XCTAssertEqual(s.chatFilterSettings(), ChatFilterSettings())
    }

    // ---------------------------------------------------------------- ChatFilterNetworksTest

    func testKeysOfNetworkChips() {
        XCTAssertEqual(wa, "@net:whatsapp")
        XCTAssertEqual(ChatFilterOrder.networkOf(wa), "whatsapp")
        XCTAssertTrue(ChatFilterOrder.isNetwork(wa) && ChatFilterOrder.isFixed(wa) && ChatFilterOrder.validKey(wa))
        XCTAssertFalse(ChatFilterOrder.isBuiltin(wa))
        for bad in ["@net:", "@net:WhatsApp", "@net:what sapp", "@net:a:b", "net:whatsapp", "@whatsapp"] {
            XCTAssertNil(ChatFilterOrder.networkOf(bad), bad)
            XCTAssertFalse(ChatFilterOrder.validKey(bad), bad)
        }
    }

    func testWithoutStoredNumbersNetworksStayBehindTheLists() {
        XCTAssertEqual(ChatFilterOrder.order(lists, stored: [:], networks: nets), [unread, favorites, groups, family, work, wa, sig])
        XCTAssertEqual(ChatFilterOrder.order(lists, stored: [:], networks: ["signal", "whatsapp", "signal", "Bad!", ""]),
                       [unread, favorites, groups, family, work, sig, wa])
        XCTAssertEqual(ChatFilterOrder.order(lists, stored: [:]), [unread, favorites, groups, family, work])
        XCTAssertEqual(ChatFilterOrder.order([], stored: [:], networks: ["whatsapp"]), [unread, favorites, groups, wa])
        let far = [unread: Int64(1_700_000_500_000)]
        XCTAssertEqual(ChatFilterOrder.order(lists, stored: far, networks: nets), [favorites, groups, family, work, unread, wa, sig])
    }

    func testANetworkMovesBeforeUnreadAndOnlyItGetsANumber() {
        let wanted = [wa, unread, favorites, groups, family, work, sig]
        let moves = ChatFilterOrder.reorder(lists, stored: [:], wanted: wanted, networks: nets)
        XCTAssertEqual(Set(moves.fixed.keys), [wa])
        XCTAssertTrue(moves.lists.isEmpty)
        XCTAssertLessThan(moves.fixed[wa]!, ChatFilterOrder.defaultPosition(unread))
        XCTAssertEqual(after(lists, [:], moves, networks: nets), wanted)
        XCTAssertEqual(after(lists, [:], moves, networks: nets + ["telegram"]), wanted + [tg])
    }

    func testNetworksBetweenListsAndBuiltins() {
        let wanted = [unread, sig, favorites, family, wa, groups, work]
        let moves = ChatFilterOrder.reorder(lists, stored: [:], wanted: wanted, networks: nets)
        XCTAssertEqual(after(lists, [:], moves, networks: nets), wanted)
        let l = lists.map { ($0.0, moves.lists[$0.0] ?? $0.1) }
        XCTAssertTrue(ChatFilterOrder.reorder(l, stored: moves.fixed, wanted: wanted, networks: nets).isEmpty)
    }

    func testListsMovingAmongThemselvesLeaveNetworksWithoutNumber() {
        let wanted = [unread, favorites, groups, work, family, wa, sig]
        let moves = ChatFilterOrder.reorder(lists, stored: [:], wanted: wanted, networks: nets)
        XCTAssertTrue(moves.fixed.isEmpty)
        XCTAssertEqual(Set(moves.lists.keys), [family])
        XCTAssertEqual(after(lists, [:], moves, networks: nets), wanted)
    }

    func testSomethingBehindTheNetworksGivesThemTheirNumbersSoTheyStay() {
        let wanted = [unread, favorites, groups, family, wa, sig, work]
        let moves = ChatFilterOrder.reorder(lists, stored: [:], wanted: wanted, networks: nets)
        XCTAssertEqual(Set(moves.fixed.keys), [wa, sig])
        XCTAssertEqual(Set(moves.lists.keys), [work])
        XCTAssertEqual(after(lists, [:], moves, networks: nets), wanted)
        let stored = moves.fixed
        let l = lists.map { ($0.0, moves.lists[$0.0] ?? $0.1) }
        let now: Int64 = 1_700_000_200_000
        let fresh = ("2b8a9c1e-1111-4222-8333-944445555666", ChatFilterOrder.newPosition(now: now, lists: l.map(\.1), stored: stored))
        XCTAssertEqual(ChatFilterOrder.order(l + [fresh], stored: stored, networks: nets), wanted + [fresh.0])
        let swapped = [unread, favorites, groups, family, work, sig, wa]
        XCTAssertEqual(after(lists, [:], ChatFilterOrder.reorder(lists, stored: [:], wanted: swapped, networks: nets), networks: nets), swapped)
    }

    func testAComputerOrdersWithoutNetworksAndTheyKeepTheirPlace() {
        let stored = [wa: ChatFilterOrder.defaultBase - 4096]
        XCTAssertEqual(ChatFilterOrder.order(lists, stored: stored, networks: nets), [wa, unread, favorites, groups, family, work, sig])
        let moves = ChatFilterOrder.reorder(lists, stored: stored, wanted: [family, unread, favorites, groups, work], networks: nets)
        XCTAssertTrue(moves.fixed.isEmpty)
        XCTAssertEqual(Set(moves.lists.keys), [family])
        XCTAssertEqual(after(lists, stored, moves, networks: nets), [wa, family, unread, favorites, groups, work, sig])
        let listMoves = ChatListSync.reorder(lists, wanted: [work, family])
        let l = lists.map { ($0.0, listMoves[$0.0] ?? $0.1) }
        XCTAssertEqual(ChatFilterOrder.order(l, stored: stored, networks: nets), [wa, unread, favorites, groups, work, family, sig])
    }

    func testNetworksWithoutChatsHaveNoChipButKeepTheirNumber() {
        let stored = [tg: Int64(5)]
        XCTAssertEqual(ChatFilterOrder.order(lists, stored: stored, networks: nets), [unread, favorites, groups, family, work, wa, sig])
        let moves = ChatFilterOrder.reorder(lists, stored: stored, wanted: [tg, sig, unread, favorites, groups, family, work, wa], networks: nets)
        XCTAssertNil(moves.fixed[tg])
        XCTAssertEqual(after(lists, stored, moves, networks: nets), [sig, unread, favorites, groups, family, work, wa])
        XCTAssertEqual(ChatFilterOrder.order(lists, stored: stored, networks: nets + ["telegram"])[3], tg)
    }

    func testHiddenNetworkChipsAndASelectedOneFallsBackToAll() {
        let order = ChatFilterOrder.order(lists, stored: [:], networks: nets)
        XCTAssertEqual(ChatFilterOrder.visible(order, hidden: [wa, groups]), [unread, favorites, family, work, sig])
        XCTAssertNil(ChatFilterOrder.effective(wa, hidden: [wa]))
        XCTAssertEqual(ChatFilterOrder.effective(sig, hidden: [wa]), sig)
        XCTAssertEqual(ChatFilterOrder.cleanHidden([wa, "@net:Bad", "@net:", family, groups, "@archiv"]), [groups, wa])
    }

    func testStoredTextCarriesNetworksAndStaysBounded() {
        let positions: [String: Int64] = [unread: -5, wa: 7, sig: 1_700_000_050_000]
        XCTAssertEqual(ChatFilterOrder.decodePositions(ChatFilterOrder.encodePositions(positions)), positions)
        XCTAssertEqual(ChatFilterOrder.decodePositions(["@net:whatsapp=3", "@net:Bad=4", "@net:=5", "@net:x=y"]), [wa: 3])
        var many = [String: Int64]()
        for i in 0..<(ChatFilterOrder.maxNetworks + 10) { many[ChatFilterOrder.netKey("n\(i)")] = Int64(i) }
        many[groups] = 1
        let decoded = ChatFilterOrder.decodePositions(ChatFilterOrder.encodePositions(many))
        XCTAssertEqual(decoded.keys.filter(ChatFilterOrder.isNetwork).count, ChatFilterOrder.maxNetworks)
        XCTAssertEqual(decoded[groups], 1)
        XCTAssertEqual(ChatFilterOrder.cleanHidden(Set(many.keys)).count, ChatFilterOrder.maxNetworks + 1)
    }

    func testNewListsGoBehindAMovedNetwork() {
        let now: Int64 = 1_700_000_200_000
        XCTAssertEqual(ChatFilterOrder.newPosition(now: now, lists: lists.map(\.1), stored: [wa: now + 10]), now + 11)
        XCTAssertEqual(ChatFilterOrder.newPosition(now: now, lists: lists.map(\.1), stored: [wa: -5]), now)
    }

    func testOrderAndHiddenOfANetworkAreAccountSettings() throws {
        XCTAssertTrue(AccountSync.isSynced("chatFilterPos:@net:whatsapp"))
        XCTAssertTrue(AccountSync.isSynced("chatFilterHidden:@net:signal"))
        XCTAssertFalse(AccountSync.isSynced("chatFilterPos:@net:"))
        XCTAssertFalse(AccountSync.isSynced("chatFilterHidden:@net:Bad"))
        let empty = try Store(path: nil)
        XCTAssertNil(AccountSync.encode(empty, ChatFilterSync.posKey(wa)))
        XCTAssertEqual(AccountSync.encode(empty, ChatFilterSync.hiddenKey(wa)), "0")
        let changed = ChatFilterSettings(positions: [wa: -42], hidden: [sig])
        let source = try Store(path: nil)
        source.setChatFilterSettings(changed)
        let target = try Store(path: nil)
        for key in [ChatFilterSync.posKey(wa), ChatFilterSync.hiddenKey(wa), ChatFilterSync.hiddenKey(sig)] {
            XCTAssertTrue(AccountSync.decode(target, key, try XCTUnwrap(AccountSync.encode(source, key))))
        }
        XCTAssertEqual(target.chatFilterSettings(), changed)
        XCTAssertFalse(AccountSync.decode(target, ChatFilterSync.posKey(wa), "vorn"))
    }

    func testTheLaterChangeWinsPerNetworkAndUnknownNamesAreIgnored() throws {
        let a = try Store(path: nil)
        a.setChatFilterSettings(ChatFilterSettings(hidden: [wa]))
        let b = try Store(path: nil)
        b.setChatFilterSettings(ChatFilterSettings(positions: [sig: -99]))
        _ = AccountSync.apply(a, [OwnSetting(key: ChatFilterSync.posKey(sig), value: "-99", at: 10)], clock: { _ in nil })
        _ = AccountSync.apply(b, [OwnSetting(key: ChatFilterSync.hiddenKey(wa), value: "1", at: 10)], clock: { _ in nil })
        XCTAssertEqual(a.chatFilterSettings(), b.chatFilterSettings())
        let clocks = [ChatFilterSync.hiddenKey(wa): Int64(10)]
        XCTAssertTrue(AccountSync.apply(a, [OwnSetting(key: ChatFilterSync.hiddenKey(wa), value: "0", at: 9)], clock: { clocks[$0] }).isEmpty)
        let s = try Store(path: nil)
        XCTAssertTrue(AccountSync.apply(s, [OwnSetting(key: "chatFilterPos:@net:Neu!", value: "5", at: 5)], clock: { _ in nil }).isEmpty)
        XCTAssertEqual(s.chatFilterSettings(), ChatFilterSettings())
    }

    // ---------------------------------------------------------------- Messenger: ordnen, ausblenden, abgleichen

    func testReorderAndHideGoToOwnDevicesOnlyWhatChanged() async throws {
        let main = try await SocialPeer.make("Ich")
        await main.core.ensureOwnList()
        let tablet = KeyPair.generate()
        let proof = try DeviceListBody.proof(deviceKeys: tablet, account: main.keys.publicKey)
        _ = await main.core.addOwnDevice(key: tablet.publicKey, kind: DeviceListBody.tablet, proof: proof)
        let list = ChatList(id: family, name: "Familie", emoji: "", color: 0, position: await main.core.newChatListPosition(), chats: [])
        await main.core.saveChatList(list)
        func settingsSent() throws -> [OwnSetting] {
            var out = [OwnSetting]()
            for e in main.core.store.mailboxCandidates(recipient: tablet.publicKey.hex, now: Store.now()) {
                let opened = try EnvelopeCrypto.open(tablet, try Envelope.decode(e.data))
                var p = try Payload.decode(opened.payload)
                if case .multiDevice(_, let inner, _) = p { p = try Payload.decode(inner) }
                if case .device(.own(let o)) = p, case .device(.ownSettings(let entries)) = try Payload.decode(o.inner) { out += entries }
                main.core.store.deleteEnvelope(e.id)
            }
            return out
        }
        _ = try settingsSent()
        // „Familie“ vor „Ungelesen“: nur die Liste bekommt eine neue Zahl, keine Einstellung geht.
        await main.core.reorderChatFilters([family, unread, favorites, groups], networks: [])
        var sent = try settingsSent()
        XCTAssertTrue(sent.isEmpty)
        XCTAssertLessThan(main.core.store.chatLists().first!.position, Int(ChatFilterOrder.defaultPosition(unread)))
        // „Gruppen“ ganz nach vorn: nur sie.
        await main.core.reorderChatFilters([groups, family, unread, favorites], networks: [])
        sent = try settingsSent()
        XCTAssertEqual(sent.map(\.key), [ChatFilterSync.posKey(groups)])
        // WhatsApp ausblenden und wieder einblenden: „1“, dann „0“.
        await main.core.setChatFilterHidden(wa, true)
        sent = try settingsSent()
        XCTAssertEqual(sent.map(\.key), [ChatFilterSync.hiddenKey(wa)])
        XCTAssertEqual(sent.first?.value, "1")
        await main.core.setChatFilterHidden(wa, false)
        sent = try settingsSent()
        XCTAssertEqual(sent.first?.value, "0")
        let order = ChatFilterOrder.order(main.core.store.chatLists().map { ($0.id, Int64($0.position)) },
                                          stored: main.core.store.chatFilterSettings().positions)
        XCTAssertEqual(order, [groups, family, unread, favorites])
    }
}
