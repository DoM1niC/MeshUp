import Foundation
import XCTest
@testable import MeshUpCore

/// Hauptgerät übertragen und übernehmen, Regeln ohne Verbindungen (HandoverTest der App): neue Liste beim Übertragen und
/// Übernehmen, Version der Übernahme, woran man eine abgeschlossene Übertragung erkennt, Namen danach und wie ein abgebrochener
/// Versuch sich klärt.
final class HandoverRulesTests: XCTestCase {
    private let a = KeyPair.generate()
    private let n = KeyPair.generate()
    private let d3 = KeyPair.generate()
    private let fresh = KeyPair.generate()
    private let old = KeyPair.generate()
    private var id: String { a.publicKey.hex }

    private func proof(_ k: KeyPair) -> Data { try! DeviceListBody.proof(deviceKeys: k, account: a.publicKey) }

    private func current() -> DeviceListBody {
        DeviceListBody(account: a.publicKey, version: 5, issuedAt: 1, devices: [
            .init(key: a.publicKey, kind: DeviceListBody.phone, flags: DeviceListBody.primaryFlag, addedAt: 1_000),
            .init(key: n.publicKey, kind: DeviceListBody.tablet, addedAt: 2_000, proof: proof(n)),
            .init(key: d3.publicKey, kind: DeviceListBody.phone, addedAt: 3_000, proof: proof(d3)),
        ], revoked: [old.publicKey])
    }

    private func verify(_ body: DeviceListBody) -> VerifiedDeviceList {
        let bytes = body.encode()
        guard case .success(let list) = DeviceListRules.check(account: id, body: bytes, sig: try! DeviceListBody.sign(bytes, accountKeys: a)) else {
            XCTFail("Liste ungültig")
            fatalError()
        }
        return list
    }

    func testTransferMovesAToTheTargetAndGivesTheOldPrimaryAFreshKey() throws {
        let body = try XCTUnwrap(Handover.transferBody(current(), target: n.publicKey, newKey: fresh.publicKey, newProof: proof(fresh), now: 9_000))
        let list = verify(body)
        XCTAssertEqual(list.version, 6)
        XCTAssertEqual(list.issuedAt, 9_000)
        // A ist Hauptgerät – mit Art und „hinzugefügt am“ des Tablets, das es jetzt ist.
        let primary = try XCTUnwrap(list.devices.first(where: \.primary))
        XCTAssertEqual(primary.key, id)
        XCTAssertEqual(primary.kind, DeviceListBody.tablet)
        XCTAssertEqual(primary.addedAt, 2_000)
        // Das bisherige Hauptgerät bleibt mit frischem Schlüssel, Art und Datum bleiben beim Handy.
        let moved = try XCTUnwrap(list.devices.first { $0.key == fresh.publicKey.hex })
        XCTAssertFalse(moved.primary)
        XCTAssertEqual(moved.kind, DeviceListBody.phone)
        XCTAssertEqual(moved.addedAt, 1_000)
        // Der bisherige Schlüssel des Ziels ist widerrufen, alte Widerrufe bleiben, die übrigen Geräte auch.
        XCTAssertTrue(list.revoked.contains(n.publicKey.hex))
        XCTAssertTrue(list.revoked.contains(old.publicKey.hex))
        XCTAssertTrue(list.devices.contains { $0.key == d3.publicKey.hex })
        XCTAssertEqual(list.devices.count, 3)
        XCTAssertTrue(Handover.confirmsTransfer(list, newKey: fresh.publicKey.hex, target: n.publicKey.hex))
    }

    func testTransferOnlyToASecondaryOfTheListAndWithANewKey() {
        XCTAssertNil(Handover.transferBody(current(), target: KeyPair.generate().publicKey, newKey: fresh.publicKey, newProof: proof(fresh), now: 1))
        XCTAssertNil(Handover.transferBody(current(), target: a.publicKey, newKey: fresh.publicKey, newProof: proof(fresh), now: 1))
        XCTAssertNil(Handover.transferBody(current(), target: n.publicKey, newKey: d3.publicKey, newProof: proof(d3), now: 1))
        XCTAssertNil(Handover.transferBody(current(), target: n.publicKey, newKey: old.publicKey, newProof: proof(old), now: 1))
        XCTAssertNil(Handover.transferBody(current(), target: n.publicKey, newKey: n.publicKey, newProof: proof(n), now: 1))
        // Ohne A als Hauptgerät (etwa die Liste eines Zweitgeräts mit fremdem Hauptgerät) geht es nicht.
        var noPrimary = current()
        noPrimary.devices = noPrimary.devices.map { var d = $0; d.flags = 0; return d }
        XCTAssertNil(Handover.transferBody(noPrimary, target: n.publicKey, newKey: fresh.publicKey, newProof: proof(fresh), now: 1))
    }

    func testTakeoverMakesThisPhoneAAndRevokesItsOldKey() {
        let version = Handover.takeoverVersion(known: 6, now: 1_790_000_000_000)
        let body = Handover.becomePrimaryBody(base: current(), account: a.publicKey, kind: DeviceListBody.tablet, addedAt: 2_000,
                                              previous: n.publicKey, version: version, now: 1_790_000_000_000)
        let list = verify(body)
        XCTAssertEqual(list.version, 1_790_000_000)
        XCTAssertEqual(list.devices.filter(\.primary).map(\.key), [id])
        XCTAssertEqual(list.devices.first(where: \.primary)?.kind, DeviceListBody.tablet)
        XCTAssertTrue(list.revoked.contains(n.publicKey.hex))
        XCTAssertTrue(list.devices.contains { $0.key == d3.publicKey.hex })
        XCTAssertEqual(list.devices.count, 2)
        // Ohne bekannte Liste: nur A.
        let bare = verify(Handover.becomePrimaryBody(base: nil, account: a.publicKey, kind: DeviceListBody.phone, addedAt: 1, previous: nil, version: 1, now: 1))
        XCTAssertEqual(bare.devices.map(\.key), [id])
    }

    func testTakeoverVersionBeatsEverythingTheOldPrimaryCouldStillSign() {
        let now: Int64 = 1_790_000_000_000
        // Das Backup kannte Version 5, das alte Hauptgerät hat danach noch ein paar Geräte gekoppelt.
        let takeover = Handover.takeoverVersion(known: 5, now: now)
        XCTAssertGreaterThan(takeover, 5 + 1000)
        // Eine spätere Übernahme überholt die frühere, auch in derselben Sekunde.
        XCTAssertGreaterThan(Handover.takeoverVersion(known: takeover, now: now), takeover)
        XCTAssertGreaterThan(Handover.takeoverVersion(known: takeover, now: now + 60_000), takeover)
        // Bei Kontakten gilt die Übernahme, eine spätere Liste des alten Hauptgeräts mit kleiner Version nicht mehr.
        let taken = verify(DeviceListBody(account: a.publicKey, version: takeover, issuedAt: now, devices: [
            .init(key: a.publicKey, kind: DeviceListBody.tablet, flags: DeviceListBody.primaryFlag, addedAt: 1),
        ]))
        let stale = verify(DeviceListBody(account: a.publicKey, version: 7, issuedAt: now, devices: [
            .init(key: a.publicKey, kind: DeviceListBody.phone, flags: DeviceListBody.primaryFlag, addedAt: 1),
            .init(key: d3.publicKey, kind: DeviceListBody.phone, addedAt: 2, proof: proof(d3)),
        ]))
        XCTAssertEqual(DeviceListRules.decide(stale, current: taken, revoked: [], ownerOf: { _ in nil }), .outdated)
    }

    func testAListConfirmsTheTransferOnlyWithTheFreshKeyAndWithoutTheTarget() throws {
        let before = verify(current())
        XCTAssertFalse(Handover.confirmsTransfer(before, newKey: fresh.publicKey.hex, target: n.publicKey.hex))
        let transfer = try XCTUnwrap(Handover.transferBody(current(), target: n.publicKey, newKey: fresh.publicKey, newProof: proof(fresh), now: 1))
        XCTAssertTrue(Handover.confirmsTransfer(verify(transfer), newKey: fresh.publicKey.hex, target: n.publicKey.hex))
        // Eine Übernahme auf Grundlage der Liste der Übertragung nennt den frischen Schlüssel weiter.
        let forced = verify(Handover.becomePrimaryBody(base: transfer, account: a.publicKey, kind: DeviceListBody.tablet, addedAt: 2_000,
                                                       previous: n.publicKey, version: 99, now: 1))
        XCTAssertTrue(Handover.confirmsTransfer(forced, newKey: fresh.publicKey.hex, target: n.publicKey.hex))
        // Eine Liste, die das Ziel weiter nennt, bestätigt nichts.
        XCTAssertFalse(Handover.confirmsTransfer(before, newKey: d3.publicKey.hex, target: n.publicKey.hex))
    }

    func testNamesFollowThePhones() {
        let target = n.publicKey.hex
        let newKey = fresh.publicKey.hex
        let names = [id: "Pixel 8", target: "Tablet", d3.publicKey.hex: "Alt"]
        // Am neuen Hauptgerät: A ist jetzt das Tablet, der frische Schlüssel das Pixel.
        let renamed = Handover.rekeyNames(names, account: id, moved: target, newKey: newKey, this: id, selfName: "Tablet")
        XCTAssertEqual(renamed[id], "Tablet")
        XCTAssertEqual(renamed[newKey], "Pixel 8")
        XCTAssertNil(renamed[target])
        XCTAssertEqual(renamed[d3.publicKey.hex], "Alt")
        // Eigene Namen (nur auf diesem Gerät) wandern ebenso mit.
        let custom = Handover.rekeyNames([target: "Wohnzimmer"], account: id, moved: target, newKey: newKey)
        XCTAssertEqual(custom, [id: "Wohnzimmer"])
        // Am bisherigen Hauptgerät ohne eigenen Eintrag: der eigene Name für den frischen Schlüssel.
        var withoutA = names
        withoutA[id] = nil
        let atOld = Handover.rekeyNames(withoutA, account: id, moved: target, newKey: newKey, this: newKey, selfName: "Pixel 8")
        XCTAssertEqual(atOld[newKey], "Pixel 8")
        XCTAssertEqual(atOld[id], "Tablet")
    }

    func testAnInterruptedHandoverSettlesWithoutTwoOrNoPrimary() {
        typealias K = Handover.Kind
        // Bisheriges Hauptgerät, KEY war unterwegs (PENDING): Das Ziel hat die Kopie → abschließen; hat es nichts → vergessen.
        XCTAssertEqual(Handover.oldReply(.pending, matches: true, type: K.staged), .commitAndDone)
        XCTAssertEqual(Handover.oldReply(.pending, matches: true, type: K.query), .commitAndDone)
        XCTAssertEqual(Handover.oldReply(.pending, matches: true, type: K.abort), .forget)
        // Abgeschlossen: Wer fragt, bekommt DONE; meldet das Ziel „nichts hier“, ist die Kopie verloren.
        XCTAssertEqual(Handover.oldReply(.committed, matches: true, type: K.query), .done)
        XCTAssertEqual(Handover.oldReply(.committed, matches: true, type: K.staged), .done)
        XCTAssertEqual(Handover.oldReply(.committed, matches: true, type: K.abort), .lost)
        // Abgebrochen: eine verspätete Bestätigung bewirkt nichts mehr, das Ziel soll verwerfen.
        XCTAssertEqual(Handover.oldReply(.aborted, matches: true, type: K.staged), .abort)
        XCTAssertEqual(Handover.oldReply(.aborted, matches: true, type: K.abort), .forget)
        // Unbekannter Versuch oder gar kein Stand: verwerfen lassen.
        XCTAssertEqual(Handover.oldReply(.pending, matches: false, type: K.staged), .abort)
        XCTAssertEqual(Handover.oldReply(nil, matches: false, type: K.query), .abort)
        XCTAssertEqual(Handover.oldReply(nil, matches: false, type: K.abort), Handover.Reply.none)
        // Ziel mit Kopie: DONE schließt ab, ABORT verwirft (und quittiert), Rückfrage → „habe sie“.
        XCTAssertEqual(Handover.newReply(staged: true, matches: true, type: K.done), .commit)
        XCTAssertEqual(Handover.newReply(staged: true, matches: true, type: K.abort), .discardAndAbort)
        XCTAssertEqual(Handover.newReply(staged: true, matches: true, type: K.query), .staged)
        // Ziel ohne Kopie: nie abschließen; auf Rückfrage und Abbruch „nichts hier“.
        XCTAssertEqual(Handover.newReply(staged: false, matches: false, type: K.done), Handover.Reply.none)
        XCTAssertEqual(Handover.newReply(staged: true, matches: false, type: K.done), Handover.Reply.none)
        XCTAssertEqual(Handover.newReply(staged: false, matches: false, type: K.query), .abort)
        XCTAssertEqual(Handover.newReply(staged: false, matches: false, type: K.abort), .abort)
    }

    func testAnAbortWithoutStateIsAcknowledgedOnlyOnceInAWhile() {
        // Zwei Geräte ohne Stand quittierten einander sonst jeden ABORT endlos.
        var acks = Handover.AbortAcks(windowMs: 1_000)
        XCTAssertTrue(acks.allow(peer: "peer", sid: "sid", now: 10_000))
        XCTAssertFalse(acks.allow(peer: "peer", sid: "sid", now: 10_001))
        XCTAssertFalse(acks.allow(peer: "peer", sid: "sid", now: 10_999))
        // Ein anderer Versuch bzw. ein anderes Gerät ist davon unberührt.
        XCTAssertTrue(acks.allow(peer: "peer", sid: "other", now: 10_001))
        XCTAssertTrue(acks.allow(peer: "peer2", sid: "sid", now: 10_001))
        // Nach der Frist wieder: Wer die Quittung verpasst hat, bekommt sie beim nächsten Verbinden.
        XCTAssertTrue(acks.allow(peer: "peer", sid: "sid", now: 11_000))
        // Uhr zurückgestellt: nicht für immer gesperrt.
        XCTAssertTrue(acks.allow(peer: "peer", sid: "sid", now: 5_000))
        // Nie mehr als 64 fremde Versuche merken.
        var many = Handover.AbortAcks()
        for i in 0..<64 { XCTAssertTrue(many.allow(peer: "p", sid: "\(i)", now: 1)) }
        XCTAssertFalse(many.allow(peer: "p", sid: "x", now: 1))
    }

    func testTheTransferListIsAcceptedByContactsAndOtherSecondaries() throws {
        let v5 = verify(current())
        let v6 = verify(try XCTUnwrap(Handover.transferBody(current(), target: n.publicKey, newKey: fresh.publicKey, newProof: proof(fresh), now: 1)))
        guard case .accept(let devices, let newlyRevoked, _) = DeviceListRules.decide(v6, current: v5, revoked: [old.publicKey.hex], ownerOf: { _ in nil }) else {
            return XCTFail("nicht angenommen")
        }
        XCTAssertEqual(newlyRevoked, [n.publicKey.hex])
        XCTAssertEqual(devices.filter { $0.key == fresh.publicKey.hex }.count, 1)
    }

    func testExtrasLikeKotlinx() throws {
        // Vorgaben fehlen (kotlinx ohne encodeDefaults), Unbekanntes wird ignoriert.
        XCTAssertEqual(HandoverExtras().json(), "{}")
        let full = HandoverExtras(discoverable: false, discoveryPhone: "+4917012345678", discoveryPhoneId: "ab", discoveryNodes: ["node.example:7777"],
                                  names: ["aa": "Pixel"])
        let parsed = try XCTUnwrap(HandoverExtras.parse(full.json()))
        XCTAssertEqual(parsed, full)
        XCTAssertEqual(HandoverExtras.parse(#"{"discoveryEmail":"a@b.de","future":1}"#)?.discoveryEmail, "a@b.de")
        XCTAssertEqual(HandoverExtras.parse(#"{"discoveryEmail":"a@b.de"}"#)?.discoverable, true)
    }
}

/// „Mit anderem Konto verknüpfen“: was dieses Gerät vorher klären muss (RelinkTest der App).
final class RelinkTests: XCTestCase {
    private let this = String(repeating: "aa", count: 32)
    private let phone = ListedDevice(key: String(repeating: "bb", count: 32), kind: DeviceListBody.phone, flags: 0, addedAt: 2_000)
    private let tablet = ListedDevice(key: String(repeating: "cc", count: 32), kind: DeviceListBody.tablet, flags: 0, addedAt: 3_000)
    private let desktop = ListedDevice(key: String(repeating: "dd", count: 32), kind: DeviceListBody.desktop, flags: 0, addedAt: 4_000)
    private var me: ListedDevice { ListedDevice(key: this, kind: DeviceListBody.phone, flags: DeviceListBody.primaryFlag, addedAt: 1_000) }

    private func decide(primary: Bool = true, devices: [ListedDevice] = [], replaced: Bool = false, busy: Bool = false,
                        backupRunning: Bool = false) -> Relink.Decision {
        Relink.decide(primary: primary, this: this, devices: devices, replaced: replaced, busy: busy, backupRunning: backupRunning)
    }

    func testAloneWithoutListOrOnlyItself() {
        // Ein Konto, das nie ein weiteres Gerät hatte, hat gar keine eigene Liste.
        for devices in [[], [me]] {
            let d = decide(devices: devices)
            XCTAssertEqual(d.kind, .alone)
            XCTAssertTrue(d.allowed)
            XCTAssertTrue(d.lastDevice)
            XCTAssertFalse(d.leaveFirst)
            XCTAssertEqual(d.desktops, 0)
        }
    }

    func testComputersDoNotBlockButAreCounted() {
        let d = decide(devices: [me, desktop])
        XCTAssertEqual(d.kind, .alone)
        XCTAssertEqual(d.desktops, 1)
        XCTAssertTrue(d.allowed)
    }

    func testPrimaryWithFurtherPhonesIsBlocked() {
        for others in [[phone], [tablet], [phone, tablet, desktop]] {
            let d = decide(devices: [me] + others)
            XCTAssertEqual(d.kind, .hasDevices)
            XCTAssertFalse(d.allowed)
            XCTAssertEqual(d.phones, others.filter { !$0.desktop }.count)
        }
    }

    func testSecondaryLeavesFirst() {
        let primary = ListedDevice(key: String(repeating: "ee", count: 32), kind: DeviceListBody.phone, flags: DeviceListBody.primaryFlag, addedAt: 1_000)
        let mine = ListedDevice(key: this, kind: DeviceListBody.phone, flags: 0, addedAt: 2_000)
        // Weitere Geräte des Kontos sind für ein Zweitgerät kein Hindernis – das Konto bleibt beim Hauptgerät.
        for devices in [[primary, mine], [primary, mine, phone], []] {
            let d = decide(primary: false, devices: devices)
            XCTAssertEqual(d.kind, .secondary)
            XCTAssertTrue(d.allowed)
            XCTAssertTrue(d.leaveFirst)
            XCTAssertFalse(d.lastDevice)
        }
    }

    func testReplacedPrimaryOnlyDeletes() {
        // Ein ersetztes Hauptgerät sieht in seiner Liste womöglich noch andere Handys – das Konto läuft aber anderswo weiter.
        let d = decide(devices: [me, phone], replaced: true)
        XCTAssertEqual(d.kind, .replaced)
        XCTAssertTrue(d.allowed)
        XCTAssertFalse(d.leaveFirst)
        XCTAssertFalse(d.lastDevice)
        // Auch eine liegengebliebene Übertragung hält es nicht auf.
        XCTAssertEqual(decide(devices: [me, phone], replaced: true, busy: true).kind, .replaced)
    }

    func testBusyBlocksEveryRole() {
        XCTAssertEqual(decide(busy: true).kind, .busy)
        XCTAssertEqual(decide(primary: false, busy: true).kind, .busy)
        XCTAssertEqual(decide(devices: [me, phone], busy: true).kind, .busy)
        XCTAssertFalse(decide(busy: true).allowed)
    }

    func testRunningBackupWaitsButDevicesComeFirst() {
        XCTAssertEqual(decide(backupRunning: true).kind, .backupRunning)
        XCTAssertEqual(decide(primary: false, backupRunning: true).kind, .backupRunning)
        XCTAssertEqual(decide(replaced: true, backupRunning: true).kind, .backupRunning)
        XCTAssertFalse(decide(backupRunning: true).allowed)
        // Erst das grundsätzliche Hindernis: weitere Handys bzw. eine laufende Übertragung.
        XCTAssertEqual(decide(devices: [me, phone], backupRunning: true).kind, .hasDevices)
        XCTAssertEqual(decide(busy: true, backupRunning: true).kind, .busy)
    }

    func testBusyMeansAnyOpenTransferOrPairing() {
        XCTAssertFalse(Relink.busy(transfer: false, offer: false, pendingOutgoing: false, pendingIncoming: false, restartPending: false, adding: false, linking: false))
        for i in 0..<7 {
            let f = (0..<7).map { $0 == i }
            XCTAssertTrue(Relink.busy(transfer: f[0], offer: f[1], pendingOutgoing: f[2], pendingIncoming: f[3], restartPending: f[4], adding: f[5], linking: f[6]), "Schalter \(i)")
        }
    }
}
