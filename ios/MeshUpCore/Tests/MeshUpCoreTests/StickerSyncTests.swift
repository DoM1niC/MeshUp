import XCTest
@testable import MeshUpCore

/// Regeln des Sticker-Abgleichs (Devices/StickerSyncRules.swift) – die Fälle aus StickerSyncRulesTest.kt.
final class StickerSyncRulesTests: XCTestCase {
    private let a = String(repeating: "a", count: 64), b = String(repeating: "b", count: 64), c = String(repeating: "c", count: 64)
    private var clocks: [String: Int64] = [:]

    override func setUp() { clocks = [:] }

    private func local(_ items: [String], _ name: String = "Katzen") -> StickerSyncRules.LocalPack { .init(name: name, publisher: nil, items: items) }

    @discardableResult
    private func apply(_ e: OwnStickerPack, _ local: StickerSyncRules.LocalPack?, merge: Bool = false, keep: Bool = false) -> StickerSyncRules.PackUpdate? {
        let u = StickerSyncRules.applyPack(e, local, merge: merge) { clocks[$0] }
        if keep, let u { clocks.merge(u.clocks) { $1 } }
        return u
    }

    func testANewPackIsCreatedWithItsClocks() throws {
        let e = OwnStickerPack(id: "p1", at: 10, name: " Katzen ", nameAt: 10, items: [a, b.uppercased(), a, "kein"], itemsAt: 10)
        let u = try XCTUnwrap(apply(e, nil, keep: true))
        XCTAssertTrue(u.create)
        XCTAssertEqual(u.name, "Katzen")
        XCTAssertEqual(u.items, [a, b], "ungültige und doppelte fallen weg")
        XCTAssertEqual(u.clocks, ["stickerpack:p1": 10, "stickerpack:p1:name": 10, "stickerpack:p1:items": 10])
        XCTAssertNil(apply(e, local([a, b])), "schon bekannt")
        var bad = e
        bad.id = "a:b"
        XCTAssertNil(apply(bad, nil))
    }

    func testRenameAndItemsFollowTheLatestChange() throws {
        for item in ["stickerpack:p1", "stickerpack:p1:name", "stickerpack:p1:items"] { clocks[item] = 20 }
        XCTAssertNil(apply(OwnStickerPack(id: "p1", at: 5, name: "Alt", nameAt: 15, items: [c], itemsAt: 15), local([a, b])))
        var newer = OwnStickerPack(id: "p1", at: 5, name: "Hunde", nameAt: 25, items: [b, a], itemsAt: 25)
        let u = try XCTUnwrap(apply(newer, local([a, b]), keep: true))
        XCTAssertTrue(u.rename)
        XCTAssertEqual(u.name, "Hunde")
        XCTAssertEqual(u.items, [b, a], "Reihenfolge zählt")
        XCTAssertFalse(u.echo)
        XCTAssertNil(apply(newer, local([b, a], "Hunde")))
        newer.name = "Vögel"
        newer.items = [a]
        newer.itemsAt = 30
        let items = try XCTUnwrap(apply(newer, local([b, a], "Hunde")))
        XCTAssertFalse(items.rename)
        XCTAssertEqual(items.items, [a])
    }

    func testDeletedStaysDeletedUntilCreatedLaterElsewhere() throws {
        let delete = OwnStickerPack(id: "p1", at: 30, deleted: true)
        XCTAssertEqual(apply(delete, local([a]), keep: true)?.delete, true)
        func made(_ at: Int64) -> OwnStickerPack { OwnStickerPack(id: "p1", at: at, name: "Katzen", items: [a]) }
        let stale = try XCTUnwrap(apply(made(20), nil))
        XCTAssertFalse(stale.create)
        XCTAssertTrue(stale.echoDelete)
        XCTAssertEqual(apply(made(0), nil, merge: true)?.echoDelete, true)
        XCTAssertEqual(apply(made(40), nil)?.create, true)
        XCTAssertNil(apply(OwnStickerPack(id: "p1", at: 25, deleted: true), local([a])))
        XCTAssertNil(apply(OwnStickerPack(id: "p1", at: 99, deleted: true), local([a]), merge: true), "im Erstabgleich gibt es kein Löschen")
    }

    func testFirstSyncMergesInsteadOfReplacing() throws {
        var theirs = OwnStickerPack(id: "p1", at: 0, name: "Kätzchen", items: [a, c])
        let u = try XCTUnwrap(apply(theirs, local([a, b]), merge: true))
        XCTAssertEqual(u.items, [a, c, b])
        XCTAssertFalse(u.rename, "im Erstabgleich bleibt der eigene Name")
        XCTAssertTrue(u.echo, "hier ist mehr als dort: zurück")
        theirs.items = [a, b, c]
        let same = try XCTUnwrap(apply(theirs, local([a, b]), merge: true))
        XCTAssertEqual(same.items, [a, b, c])
        XCTAssertFalse(same.echo)
        theirs.items = [a]
        let subset = try XCTUnwrap(apply(theirs, local([a, b]), merge: true))
        XCTAssertNil(subset.items)
        XCTAssertTrue(subset.echo)
        XCTAssertEqual(StickerSyncRules.mergeItems([a, b], [b, a]), [a, b])
    }

    func testPackOrderAndFavorites() {
        XCTAssertEqual(StickerSyncRules.applyOrder(["p3", "x", "p1", "p3"], ["p1", "p2", "p3", "p4"]), ["p3", "p1", "p2", "p4"])
        func favorite(_ id: String, _ at: Int64, _ on: Bool) -> Bool? { StickerSyncRules.applyFavorite(OwnStickerFavorite(id: id, at: at, favorite: on)) { clocks[$0] } }
        XCTAssertEqual(favorite(a, 50, true), true)
        clocks[StickerSyncRules.favoriteItem(a)] = 50
        XCTAssertNil(favorite(a, 40, false))
        XCTAssertEqual(favorite(a, 60, false), false)
        XCTAssertNil(favorite("x", 60, true))
    }

    func testClockNamesAreRecognized() {
        for item in [StickerSyncRules.packItem("p1"), StickerSyncRules.packNameItem("p1"), StickerSyncRules.packItemsItem("p1")] {
            XCTAssertEqual(StickerSyncRules.packOf(item), "p1")
        }
        XCTAssertEqual(StickerSyncRules.favoriteOf(StickerSyncRules.favoriteItem(a)), a)
        XCTAssertTrue(StickerSyncRules.isItem(StickerSyncRules.order))
        XCTAssertFalse(StickerSyncRules.isItem(StickerSyncRules.snapshot), "das Merkzeichen vergleicht der Lückenfüller nicht")
        XCTAssertFalse(StickerSyncRules.isItem("chat:x:pinned"))
        XCTAssertNil(StickerSyncRules.packOf("stickerpacks:order"))
        XCTAssertEqual(StickerSyncRules.cleanItems((0..<200).map { String(format: "%064x", $0) }).count, StickerRules.maxPerPack)
    }
}

/// Sticker-Abgleich im Kern: dieses iPhone als Hauptgerät, das Tablet ist ein zweiter Schlüssel (wie OwnSyncMessengerTests).
final class StickerSyncMessengerTests: XCTestCase {
    private var main: SocialPeer!
    private var tablet: KeyPair!
    private var tabletKey: String { tablet.publicKey.hex }
    private var store: Store { main.core.store }

    override func setUp() async throws {
        main = try await SocialPeer.make("Ich")
        await main.core.ensureOwnList()
        tablet = KeyPair.generate()
        let proof = try DeviceListBody.proof(deviceKeys: tablet, account: main.keys.publicKey)
        let added = await main.core.addOwnDevice(key: tablet.publicKey, kind: DeviceListBody.tablet, proof: proof)
        XCTAssertNotNil(added)
        await main.core.syncStickers()
        _ = try sent()
    }

    private func receive(_ s: OwnStickers) async throws {
        let version = await main.core.ownListVersion
        let own = Payload.device(.own(OwnPayload(chat: nil, inner: try Payload.device(.ownStickers(s)).encode())))
        let hull = Payload.device(.fromDevice(listVersion: version, inner: try own.encode(), senderVersion: version))
        try await main.core.envelopeOpened(sender: tabletKey, payload: try hull.encode(), arrival: EnvelopeArrival(
            envelopeId: Crypto.randomBytes(16).hex, via: .relay, fromSender: true, hops: 1, expiresAt: Store.now() + Envelope.ttlMs, mailbox: false, ack: nil))
    }

    /// Sticker-Abgleich, der beim Tablet ankäme.
    private func sent() throws -> [OwnStickers] {
        var out = [OwnStickers]()
        for e in store.mailboxCandidates(recipient: tabletKey, now: Store.now()) {
            var p = try Payload.decode(try EnvelopeCrypto.open(tablet, try Envelope.decode(e.data)).payload)
            if case .multiDevice(_, let inner, _) = p { p = try Payload.decode(inner) }
            store.deleteEnvelope(e.id)
            if case .device(.own(let o)) = p, case .device(.ownStickers(let s)) = try Payload.decode(o.inner) { out.append(s) }
        }
        return out
    }

    private func packed(_ data: Data, still: Data? = nil) -> StickerData {
        StickerPacking.pack(id: Crypto.sha256(data).hex, mime: MediaSniffer.imageMime(data) ?? StickerPacking.lottieMime, data: data, still: still, emoji: "😀")!
    }

    func testPackAndLottieGoOutOnce() async throws {
        let pack = await main.core.createStickerPack("Bälle")
        let made = try XCTUnwrap(try sent().first?.packs.first)
        XCTAssertEqual(made.name, "Bälle")
        XCTAssertEqual(made.items, [])
        let ball = LottieTests.ball()
        let value = await main.core.addMySticker(ball, emoji: "⚽️", pack: pack)
        let s = try XCTUnwrap(value)
        XCTAssertTrue(s.lottie)
        let out = try sent()
        XCTAssertEqual(out.count, 1)
        XCTAssertEqual(out[0].packs.first?.items, [s.id])
        XCTAssertGreaterThan(out[0].packs[0].itemsAt, made.itemsAt)
        XCTAssertEqual(out[0].packs[0].nameAt, made.nameAt, "der Name hat sich nicht geändert")
        // Gepackt, mit hier gezeichnetem Standbild.
        let d = try XCTUnwrap(out[0].stickers.first)
        XCTAssertTrue(d.deflated)
        XCTAssertEqual(StickerPacking.unpack(d)?.data, ball)
        XCTAssertEqual(d.still.flatMap(MediaSniffer.imageMime), "image/png")
        // Ein weiterer Sticker: nur sein Medium geht mit.
        _ = await main.core.addMySticker(StickerTests.png(seed: 3), emoji: nil, pack: pack)
        XCTAssertEqual(try sent().flatMap(\.stickers).count, 1)
        // Gelöscht: nur das Bestehen bekommt eine neue Uhr.
        let before = store.ownClock(StickerSyncRules.packItemsItem(pack))
        await main.core.deleteStickerPack(pack)
        XCTAssertEqual(try sent().flatMap(\.packs).map(\.deleted), [true])
        XCTAssertEqual(store.ownClock(StickerSyncRules.packItemsItem(pack)), before)
    }

    func testOrderIsSentAndApplied() async throws {
        var ids = [String]()
        for n in ["A", "B", "C"] { ids.append(await main.core.createStickerPack(n)) }
        _ = try sent()
        await main.core.moveStickerPack(ids[2], up: true)
        var names = await main.core.myStickerPacks().map(\.name)
        XCTAssertEqual(names, ["A", "C", "B"])
        let out = try sent()
        XCTAssertEqual(out.map(\.order), [[ids[0], ids[2], ids[1]]])
        XCTAssertGreaterThan(out[0].orderAt, 0)
        // Vom Tablet: neuer gewinnt, älter nicht; Unbekanntes wird übergangen.
        try await receive(OwnStickers(order: [ids[1], "fremd", ids[0]], orderAt: out[0].orderAt + 5))
        names = await main.core.myStickerPacks().map(\.name)
        XCTAssertEqual(names, ["B", "A", "C"])
        try await receive(OwnStickers(order: ids, orderAt: out[0].orderAt + 1))
        names = await main.core.myStickerPacks().map(\.name)
        XCTAssertEqual(names, ["B", "A", "C"])
        // Am Rand passiert nichts.
        _ = try sent()
        await main.core.moveStickerPack(ids[1], up: true)
        XCTAssertTrue(try sent().isEmpty)
        // Der Lückenfüller nennt die Reihenfolge auch.
        let events = await main.core.stickerGapEvents([StickerSyncRules.order, StickerSyncRules.packItem(ids[0])])
        XCTAssertEqual(events.compactMap(\.order), [[ids[1], ids[0], ids[2]]])
        XCTAssertEqual(events.flatMap(\.packs).map(\.id), [ids[0]])
    }

    func testMissingStickersAreWantedAndAppearInPlace() async throws {
        let now = Store.now()
        let one = StickerTests.png(seed: 1), two = LottieTests.ball(), three = StickerFramesTests.animation(.gif)
        let ids = [one, two, three].map { Crypto.sha256($0).hex }
        // Das Paket nennt drei, nur eins kommt gleich mit; der Favorit fehlt noch ganz.
        try await receive(OwnStickers(packs: [OwnStickerPack(id: "p-1", at: now, name: "Katzen", publisher: "Ich", nameAt: now, items: ids, itemsAt: now)],
                                      favorites: [OwnStickerFavorite(id: ids[1], at: now, favorite: true)], stickers: [packed(one)]))
        var pack = await main.core.myStickerPacks().first
        XCTAssertEqual(pack?.stickers, [ids[0]], "was fehlt, zeigt die Oberfläche nicht")
        XCTAssertEqual(store.myStickerPack("p-1")?.stickers, ids, "steht aber im Paket")
        XCTAssertEqual(try sent().flatMap(\.want), [ids[1], ids[2]])
        XCTAssertNil(store.ownClock(StickerSyncRules.favoriteItem(ids[1])))
        // Dieselbe Bitte nicht gleich noch einmal.
        try await receive(OwnStickers(favorites: [OwnStickerFavorite(id: ids[1], at: now, favorite: true)]))
        XCTAssertTrue(try sent().isEmpty)
        // Die Antwort bringt Medien und Favorit.
        try await receive(OwnStickers(favorites: [OwnStickerFavorite(id: ids[1], at: now, favorite: true)], stickers: [packed(two), packed(three)]))
        pack = await main.core.myStickerPacks().first
        XCTAssertEqual(pack?.stickers, ids)
        XCTAssertEqual(store.mySticker(ids[1])?.favorite, true)
        XCTAssertEqual(store.mySticker(ids[1])?.lottie, true)
        XCTAssertEqual(store.mySticker(ids[2])?.mime, "image/gif")
        XCTAssertTrue(try sent().isEmpty, "nichts davon geht zurück")
        // Ein manipuliertes Medium wird nicht übernommen.
        var fake = packed(StickerTests.png(seed: 50))
        fake.id = Crypto.sha256(Data("x".utf8)).hex
        try await receive(OwnStickers(stickers: [fake]))
        XCTAssertNil(store.mySticker(fake.id))
    }

    func testAnswersAWantInSeveralEnvelopes() async throws {
        var ids = [String]()
        for i in 0..<5 {
            let s = await main.core.addMySticker(StickerTests.png(side: 250, seed: UInt8(i), noise: true), emoji: nil, favorite: i == 0)
            ids.append(try XCTUnwrap(s).id)
        }
        _ = try sent()
        try await receive(OwnStickers(want: ids + ["quatsch"]))
        let out = try sent()
        XCTAssertGreaterThan(out.count, 1)
        XCTAssertEqual(out.flatMap(\.stickers).map(\.id), ids)
        XCTAssertEqual(out.flatMap(\.favorites).map(\.id), [ids[0]])
        XCTAssertTrue(out.allSatisfy { $0.stickers.reduce(0) { $0 + StickerPacking.size($1) } <= 560 * 1024 })
        // Gleich noch einmal gefragt: nicht noch einmal geschickt.
        try await receive(OwnStickers(want: ids))
        XCTAssertTrue(try sent().isEmpty)
    }

    func testFirstSyncMergesAndAnswersOnce() async throws {
        let here = StickerTests.png(seed: 1), there = StickerTests.png(seed: 2)
        // Sammlung von vor dem Abgleich: ohne Uhren.
        store.insertMySticker(id: Crypto.sha256(here).hex, mime: "image/png", data: here, emoji: nil, favorite: true, at: 5)
        store.insertMyStickerPack(id: "p-1", name: "Hier", publisher: nil, at: 5)
        store.setMyStickerPackItems("p-1", [Crypto.sha256(here).hex])
        await main.core.catchUpStickers()
        let first = try sent()
        XCTAssertTrue(first.allSatisfy { $0.merge && !$0.reply })
        XCTAssertEqual(first.flatMap(\.packs).map(\.id), ["p-1"])
        XCTAssertEqual(first.flatMap(\.favorites).map(\.at), [5])
        await main.core.catchUpStickers()
        XCTAssertTrue(try sent().isEmpty, "nur einmal")
        try await receive(OwnStickers(packs: [OwnStickerPack(id: "p-1", at: 0, name: "Dort", items: [Crypto.sha256(there).hex])], stickers: [packed(there)], merge: true))
        let pack = try XCTUnwrap(store.myStickerPack("p-1"))
        XCTAssertEqual(pack.name, "Hier")
        XCTAssertEqual(pack.stickers, [there, here].map { Crypto.sha256($0).hex })
        let out = try sent()
        XCTAssertEqual(out.filter { !$0.merge }.flatMap(\.packs).map(\.items), [pack.stickers], "hier mehr als dort: zurück")
        XCTAssertEqual(out.filter(\.merge).map(\.reply), Array(repeating: true, count: out.filter(\.merge).count))
        XCTAssertFalse(out.filter(\.merge).isEmpty)
        // Auf eine Antwort folgt keine.
        try await receive(OwnStickers(packs: [OwnStickerPack(id: "p-1", at: 0, name: "Dort", items: pack.stickers)], merge: true, reply: true))
        XCTAssertTrue(try sent().isEmpty)
    }

    func testSweepKeepsWhatIsUsed() async throws {
        let old = Store.now() - 3_600_000
        func add(_ seed: UInt8, _ at: Int64) -> String {
            let d = StickerTests.png(seed: seed)
            store.insertMySticker(id: Crypto.sha256(d).hex, mime: "image/png", data: d, emoji: nil, favorite: false, at: at)
            return Crypto.sha256(d).hex
        }
        let loose = add(1, old), recent = add(2, old), packed = add(3, old), fresh = add(4, Store.now())
        store.setMyStickerUsed(recent, at: 7)
        let pack = await main.core.createStickerPack("P")
        await main.core.addStickerToPack(packed, pack: pack)
        await main.core.forgetRecentSticker("nichts")
        XCTAssertEqual([loose, recent, packed, fresh].map { store.mySticker($0) != nil }, [false, true, true, true])
        await main.core.removeStickerFromPack(packed, pack: pack)
        XCTAssertNil(store.mySticker(packed))
    }
}
