import Foundation
import XCTest
@testable import MeshUpCore

/// Regeln für anonyme Gruppen ohne Netz: Inventar über Verbindungen, die nicht in der Nähe sind (InventoryRulesTest.kt), Tarnabruf
/// mit Grenzen (CoverRulesTest.kt), die Größen vor dem Inventar, die Auswahl in der Engine, das Versiegeln der Pseudonyme und
/// zurückgehaltene Nachrichten je eigener Identität (PendingGroupMessagesTest.kt, „andere eigene Identität“).
final class AnonymousRulesTests: XCTestCase {
    private let me = String(repeating: "m", count: 32)
    private let myPseudonym = String(repeating: "p", count: 32)

    private func offer(_ i: Int, _ tag: String, _ size: Int?) -> CoverRules.Offer {
        CoverRules.Offer(id: String(format: "%032x", i), tag: tag, size: size)
    }

    private func tag(_ i: Int) -> String { String(format: "%032x", i) }

    // ------------------------------------------------------------ InventoryRules

    func testNearbyGetsEverythingAsBefore() {
        let pseudonymTag = String(repeating: "p", count: 32)
        XCTAssertTrue(InventoryRules.offer(own: true, tag: "a", nearby: true, ownDevice: false, hiddenTags: []))
        // Fremde Umschläge zum Weiterreichen nur in der Nähe.
        XCTAssertTrue(InventoryRules.offer(own: false, tag: "a", nearby: true, ownDevice: false, hiddenTags: []))
        XCTAssertFalse(InventoryRules.offer(own: false, tag: pseudonymTag, nearby: false, ownDevice: true, hiddenTags: [pseudonymTag]))
    }

    func testRemoteOnlyPseudonymsOrOwnDevices() {
        let pseudonymTag = String(repeating: "p", count: 32)
        let hidden: Set<String> = [pseudonymTag]
        // Eigener Umschlag an ein anderes Gerät (echter Schlüssel): über den Mesh-Node nützt sein Kopf niemandem.
        XCTAssertFalse(InventoryRules.offer(own: true, tag: "b", nearby: false, ownDevice: false, hiddenTags: hidden))
        // An ein Pseudonym: Das Gegenüber könnte es sein – weiter anbieten (Tarnung, siehe CoverRules).
        XCTAssertTrue(InventoryRules.offer(own: true, tag: pseudonymTag, nearby: false, ownDevice: false, hiddenTags: hidden))
        // Ein eigenes Gerät bekommt alles Eigene.
        XCTAssertTrue(InventoryRules.offer(own: true, tag: "b", nearby: false, ownDevice: true, hiddenTags: []))
    }

    func testGroupMessageOverTunnelsNoLongerQuadratic() {
        // Ankündigung an 306 Geräte, je ein Tunnel: bisher bekam jeder Tunnel die 305 anderen Köpfe im Inventar.
        let tags = (0..<306).map(tag)
        func offered(_ rule: (String, String) -> Bool) -> Int { tags.reduce(0) { sum, peer in sum + tags.filter { $0 != peer && rule($0, peer) }.count } }
        let before = offered { _, _ in true }
        let after = offered { t, _ in InventoryRules.offer(own: true, tag: t, nearby: false, ownDevice: false, hiddenTags: []) }
        XCTAssertEqual(before, 306 * 305)
        XCTAssertEqual(after, 0)
        XCTAssertEqual((before - after) * 32, 2_986_560)
    }

    /// iOS reicht nichts weiter: angeboten wird nur, was an Pseudonyme anderer geht – auch in der Nähe.
    func testIosOffersOnlyPseudonymEnvelopes() {
        let hidden: Set<String> = [myPseudonym]
        XCTAssertTrue(PseudonymRouting.offers(tag: myPseudonym, nearby: false, hidden: hidden))
        XCTAssertTrue(PseudonymRouting.offers(tag: myPseudonym, nearby: true, hidden: hidden))
        XCTAssertFalse(PseudonymRouting.offers(tag: "b", nearby: true, hidden: hidden))
        XCTAssertFalse(PseudonymRouting.offers(tag: "b", nearby: false, hidden: hidden))
    }

    // ------------------------------------------------------------ CoverRules

    func testWithoutPseudonymsOnlyOwnTag() {
        let offers = [offer(1, me, 300), offer(2, String(repeating: "x", count: 32), 300)]
        XCTAssertEqual(CoverRules.select(offers, open: [me], cover: false, metered: false, budgetLeft: .max), [offers[0].id])
    }

    func testMeteredSkipsLargeEnvelopesUniformly() {
        // Foto an 255 Mitglieder einer anonymen Gruppe: 254 fremde, einer an unser Pseudonym – alle 250 KB.
        let photo = 250 * 1024
        let offers = (0..<254).map { offer($0, tag(1000 + $0), photo) } + [offer(999, myPseudonym, photo), offer(1000, me, photo)]
        var random = SeededRandom(seed: 1)
        let mobile = CoverRules.select(offers, open: [me], cover: true, metered: true, budgetLeft: CoverRules.meteredDaily, random: &random)
        // Nur der an das Gerät selbst – auch das eigene Pseudonym-Foto wartet aufs WLAN (sonst verriete die Auswahl es).
        XCTAssertEqual(mobile, [offers.last!.id])
        // Kleines (Text an Pseudonyme) geht im Mobilfunk weiter vollständig, das eigene ist nicht herauszulesen.
        let texts = (0..<254).map { offer($0, tag(1000 + $0), 420) } + [offer(999, myPseudonym, 420)]
        XCTAssertEqual(CoverRules.select(texts, open: [me], cover: true, metered: true, budgetLeft: CoverRules.meteredDaily).count, 255)
    }

    func testUnmeteredTakesAllWithinDailyBudget() {
        let photo = 250 * 1024
        let offers = (0..<300).map { offer($0, tag(1000 + $0), photo) }
        let wlan = CoverRules.select(offers, open: [me], cover: true, metered: false, budgetLeft: CoverRules.unmeteredDaily)
        // 64 MB / 250 KB = 262 – der Rest kommt am nächsten Tag (oder in der Nähe).
        XCTAssertEqual(wlan.count, Int(CoverRules.unmeteredDaily / Int64(photo)))
        // Budget aufgebraucht: nichts mehr für Pseudonyme, das eigene Gerät bekommt weiter seins.
        let mine = offer(5000, me, photo)
        XCTAssertEqual(CoverRules.select(offers + [mine], open: [me], cover: true, metered: false, budgetLeft: 0), [mine.id])
    }

    func testUnknownSizesFromOlderSendersOnlyAFewOnMobile() {
        let offers = (0..<100).map { offer($0, tag(1000 + $0), nil) }
        var r7 = SeededRandom(seed: 7)
        let mobile = CoverRules.select(offers, open: [me], cover: true, metered: true, budgetLeft: CoverRules.meteredDaily, random: &r7)
        XCTAssertEqual(mobile.count, CoverRules.unknownPerInventory)
        // Zufällig: eine andere Runde wählt andere – über mehrere Verbindungen kommt alles (Fremdes wird nie erneut geholt).
        var r8 = SeededRandom(seed: 8)
        let other = CoverRules.select(offers, open: [me], cover: true, metered: true, budgetLeft: CoverRules.meteredDaily, random: &r8)
        XCTAssertNotEqual(Set(mobile), Set(other))
        XCTAssertEqual(CoverRules.select(offers, open: [me], cover: true, metered: false, budgetLeft: CoverRules.unmeteredDaily).count, 100)
    }

    func testBudgetRollsOverPerDayAndNetwork() {
        var budget = CoverRules.Budget(meteredDaily: 1000, unmeteredDaily: 5000)
        let day: Int64 = 24 * 3_600_000
        budget.spend(metered: true, bytes: 800, now: 10 * day + 5)
        XCTAssertEqual(budget.left(metered: true, now: 10 * day + 6), 200)
        XCTAssertEqual(budget.left(metered: false, now: 10 * day + 6), 5000)
        XCTAssertEqual(budget.left(metered: true, now: 11 * day), 1000)
    }

    // ------------------------------------------------------------ Engine: Größen, Auswahl, verworfene Tarnung

    func testSizesFrameRoundTripAndClamped() {
        let a = String(format: "%032x", 1), b = String(format: "%032x", 2)
        let body = PseudonymRouting.packSizes([(a, 420), (b, Int(UInt32.max))])
        XCTAssertEqual(body.count, 40)
        let back = PseudonymRouting.unpackSizes(body)
        XCTAssertEqual(back.map(\.0), [a, b])
        XCTAssertEqual(back[0].1, 420)
        XCTAssertEqual(back[1].1, Envelope.maxSize, "nie größer als ein Umschlag")
        // Nicht in der Nähe: erst die Größen, dann das Inventar; in der Nähe nur das Inventar.
        let entries = [(id: a, tag: tag(7), size: 420)]
        XCTAssertEqual(PseudonymRouting.inventoryFrames(entries, nearby: false).map(\.type), [PseudonymRouting.inventorySizes, FrameType.inventory])
        XCTAssertEqual(PseudonymRouting.inventoryFrames(entries, nearby: true).map(\.type), [FrameType.inventory])
        XCTAssertEqual(PseudonymRouting.inventoryFrames(entries, nearby: true).first?.body.count, 32)
    }

    func testEngineWantFollowsTheApp() {
        let foreign = (0..<10).map { (id: String(format: "%032x", $0), tag: tag(1000 + $0)) }
        let own = (id: String(format: "%032x", 99), tag: me)
        var r = PseudonymRouting()
        r.metered = { true }
        // Ohne Pseudonyme: nur, was an dieses Gerät geht.
        XCTAssertEqual(r.want(foreign + [own], myTag: me, nearby: false, sizes: [:], now: 0), [own.id])
        XCTAssertEqual(r.want(foreign + [own], myTag: me, nearby: true, sizes: [:], now: 0), [own.id])
        r.add(KeyPair.generate())
        // Mit Pseudonymen in der Nähe: alles (Tarnung wie bisher).
        XCTAssertEqual(Set(r.want(foreign + [own], myTag: me, nearby: true, sizes: [:], now: 0)), Set((foreign + [own]).map(\.id)))
        // Über den Mesh-Node im Mobilfunk: das eigene Gerät, Kleines und höchstens vier ohne Größe.
        var sizes = [String: Int]()
        for (i, f) in foreign.enumerated() where i < 5 { sizes[f.id] = i < 3 ? 400 : 200_000 }
        let remote = r.want(foreign + [own], myTag: me, nearby: false, sizes: sizes, now: 0)
        XCTAssertTrue(remote.contains(own.id))
        XCTAssertTrue(Set(foreign.prefix(3).map(\.id)).isSubset(of: Set(remote)))
        XCTAssertFalse(remote.contains(foreign[3].id))
        XCTAssertFalse(remote.contains(foreign[4].id))
        XCTAssertEqual(remote.count, 1 + 3 + CoverRules.unknownPerInventory)
        // Zur Tarnung geholt und verworfen: nie erneut.
        r.coverFetched(foreign[0].id, bytes: 400, nearby: false, now: 0)
        XCTAssertFalse(r.want(foreign, myTag: me, nearby: true, sizes: [:], now: 0).contains(foreign[0].id))
    }

    func testHiddenTagsAreCachedAndSkipOwnPseudonyms() {
        var r = PseudonymRouting()
        let mine = KeyPair.generate()
        let other = KeyPair.generate()
        r.add(mine)
        let tags = r.cacheHidden([mine.publicKey.hex, other.publicKey.hex, "kaputt"], now: 1000)
        XCTAssertEqual(tags, [EnvelopeCrypto.tagFor(other.publicKey).hex])
        XCTAssertEqual(r.cachedHidden(now: 1000 + PseudonymRouting.hiddenTagsMs - 1), tags)
        XCTAssertNil(r.cachedHidden(now: 1000 + PseudonymRouting.hiddenTagsMs))
        XCTAssertEqual(r.owner(EnvelopeCrypto.tagFor(mine.publicKey).hex), mine)
    }

    // ------------------------------------------------------------ Pseudonyme versiegeln

    func testPseudonymSealOpensOnlyWithTheOwnIdentity() throws {
        let identity = KeyPair.generate()
        let p = KeyPair.generate()
        let sealed = try PseudonymSeal.seal(p, identity: identity)
        XCTAssertFalse(sealed.range(of: p.privateKey) != nil, "nie im Klartext")
        XCTAssertEqual(PseudonymSeal.open(sealed, publicKey: p.publicKey, identity: identity), p)
        XCTAssertNil(PseudonymSeal.open(sealed, publicKey: p.publicKey, identity: KeyPair.generate()), "andere Identität")
        XCTAssertNil(PseudonymSeal.open(sealed, publicKey: KeyPair.generate().publicKey, identity: identity), "anderes Pseudonym")
        var broken = sealed
        broken[broken.count - 1] ^= 1
        XCTAssertNil(PseudonymSeal.open(broken, publicKey: p.publicKey, identity: identity))
    }

    // ------------------------------------------------------------ Zurückgehaltene Nachrichten je Identität

    func testHeldMessagesAreTakenOnlyForTheirOwnIdentity() {
        let group = "11111111-2222-3333-4444-555555555555"
        let now: Int64 = 1_800_000_000_000
        var p = PendingGroupMessages()
        p.add(.init(groupId: group, senderKey: "cara", messageId: "m1", payload: Data([1]), receivedAt: now, selfKey: "pseudonym"), now: now)
        p.add(.init(groupId: group, senderKey: "cara", messageId: "m2", payload: Data([2]), receivedAt: now), now: now)
        XCTAssertEqual(p.take(group, members: ["cara"], banned: [], now: now + 1).map(\.messageId), ["m2"], "Hauptidentität")
        XCTAssertTrue(p.take(group, selfKey: "anderes", members: ["cara"], banned: [], now: now + 1).isEmpty, "andere eigene Identität")
        XCTAssertEqual(p.take(group, selfKey: "pseudonym", members: ["cara"], banned: [], now: now + 1).map(\.messageId), ["m1"])
        // Ältere Einträge ohne Identität gelten als an die Hauptidentität.
        let legacy = Data(#"[{"groupId":"\#(group)","senderKey":"cara","messageId":"m3","payload":"AQ==","receivedAt":\#(now),"quiet":false}]"#.utf8)
        var decoded = PendingGroupMessages.decode(legacy, now: now)
        XCTAssertEqual(decoded.take(group, members: ["cara"], banned: [], now: now).map(\.messageId), ["m3"])
    }
}
