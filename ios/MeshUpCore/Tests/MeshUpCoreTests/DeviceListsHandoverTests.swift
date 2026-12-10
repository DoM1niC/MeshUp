import Foundation
import XCTest
@testable import MeshUpCore

/// Eigene Listen bei Übertragung, Übernahme und ersetztem Hauptgerät im Kern (DeviceListsHandoverTest und
/// DeviceListsDuplicateLinkTest der App): Liste der Übertragung signiert, aber nicht übernommen; andere Zweitgeräte folgen; das
/// Zielgerät schließt an der Liste ab statt „entfernt“ zu sein; ein Hauptgerät übernimmt nie eine fremde höhere Liste (ersetzt);
/// eine zweite Verbindung mit älterer Liste bekommt die gespeicherte zurück.
final class DeviceListsHandoverTests: XCTestCase {
    private let account = KeyPair.generate()
    private var accountId: String { account.publicKey.hex }
    private let n = KeyPair.generate()
    private var nId: String { n.publicKey.hex }
    private let d3 = KeyPair.generate()
    private var d3Id: String { d3.publicKey.hex }
    private var cores = [Messenger]()

    override func tearDown() async throws {
        for m in cores { try? FileManager.default.removeItem(at: await m.handoverDataDirectory) }
    }

    private func core(_ keys: KeyPair, account: String? = nil) throws -> Messenger {
        let m = try Messenger(identity: keys, account: account, mailboxSecret: Crypto.randomBytes(32),
                              configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        cores.append(m)
        return m
    }

    private func unwrap<T>(_ value: T?, file: StaticString = #filePath, line: UInt = #line) throws -> T {
        try XCTUnwrap(value, file: file, line: line)
    }

    private func proof(_ k: KeyPair) -> Data { try! DeviceListBody.proof(deviceKeys: k, account: account.publicKey) }

    /// Hauptgerät mit Tablet N und Handy D3: Liste 3.
    private func family() async throws -> (h: Messenger, v3: VerifiedDeviceList) {
        let h = try core(account)
        await h.ensureOwnList()
        _ = await h.addOwnDevice(key: n.publicKey, kind: DeviceListBody.tablet, proof: proof(n))
        let v3 = try unwrap(await h.addOwnDevice(key: d3.publicKey, kind: DeviceListBody.phone, proof: proof(d3)))
        XCTAssertEqual(v3.version, 3)
        return (h, v3)
    }

    func testTheTransferListIsSignedButNotAdoptedBeforeTheTargetConfirms() async throws {
        let (h, _) = try await family()
        let fresh = KeyPair.generate()
        let list = try unwrap(await h.transferList(target: nId, newKey: fresh.publicKey, newProof: proof(fresh)))
        XCTAssertEqual(list.version, 4)
        let own = await h.ownListVersion
        XCTAssertEqual(own, 3)
        XCTAssertEqual(list.devices.first(where: \.primary)?.kind, DeviceListBody.tablet)
        XCTAssertTrue(list.revoked.contains(nId))
        // Nur an ein Handy oder Tablet der Liste, nie an das Hauptgerät selbst oder ein fremdes Gerät.
        let toSelf = await h.transferList(target: accountId, newKey: fresh.publicKey, newProof: proof(fresh))
        XCTAssertNil(toSelf)
        let toStranger = await h.transferList(target: KeyPair.generate().publicKey.hex, newKey: fresh.publicKey, newProof: proof(fresh))
        XCTAssertNil(toStranger)
        // Ein Zweitgerät kann nicht übertragen.
        let secondary = try core(n, account: accountId)
        let fromSecondary = await secondary.transferList(target: d3Id, newKey: fresh.publicKey, newProof: proof(fresh))
        XCTAssertNil(fromSecondary)
    }

    func testAnotherSecondaryFollowsTheTransferWithoutNoticing() async throws {
        let (h, v3) = try await family()
        let fresh = KeyPair.generate()
        let v4 = try unwrap(await h.transferList(target: nId, newKey: fresh.publicKey, newProof: proof(fresh)))
        let other = try core(d3, account: accountId)
        await other.setHandoverSecrets(MemorySecretStore(), deviceName: "D3")
        await other.adoptOwnList(v3)
        // Das bisherige Hauptgerät meldet sich mit dem frischen Schlüssel und überbringt die neue Liste.
        await other.receiveOwnList(from: fresh.publicKey.hex, body: v4.body, sig: v4.sig)
        let version = await other.ownListVersion
        XCTAssertEqual(version, 4)
        let removed = await other.removedFromAccount
        XCTAssertFalse(removed)
        // Hauptgerät ist weiter A – jetzt auf dem Tablet; das bisherige ist ein Gerät des Kontos, das alte Tablet widerrufen.
        let primary = await other.primaryDevice()
        XCTAssertEqual(primary, accountId)
        let own = await other.isOwnDevice(fresh.publicKey.hex)
        XCTAssertTrue(own)
        XCTAssertTrue(other.store.revokedDevices(accountId).contains(nId))
    }

    func testTheTargetCompletesAtTheTransferListInsteadOfBeingRemoved() async throws {
        let (h, v3) = try await family()
        let fresh = KeyPair.generate()
        let v4 = try unwrap(await h.transferList(target: nId, newKey: fresh.publicKey, newProof: proof(fresh)))
        let target = try core(n, account: accountId)
        let secrets = MemorySecretStore()
        await target.setHandoverSecrets(secrets, deviceName: "Tablet")
        await target.adoptOwnList(v3)
        // Die Kopie liegt bereit (STAGED), die Bestätigung fehlt; ein Kontakt überbringt die neue Liste.
        let files = HandoverStore(dataDirectory: await target.handoverDataDirectory, secrets: secrets)
        try files.saveAccountKey(account.privateKey)
        try files.saveIncoming(.init(id: String(repeating: "ab", count: 16), from: accountId, newKey: fresh.publicKey.hex, previous: nId,
                                     listBody: v4.body.hex, listSig: v4.sig.hex, version: 4, at: 1))
        await target.receiveOwnList(from: KeyPair.generate().publicKey.hex, body: v4.body, sig: v4.sig)
        try await waitFor { await target.handoverStatus().restartPending }
        XCTAssertEqual(files.incoming()?.committed, true)
        let version = await target.ownListVersion
        XCTAssertEqual(version, 3, "die Liste übernimmt erst der Start als Hauptgerät")
        let removed = await target.removedFromAccount
        XCTAssertFalse(removed)
        // Ohne Kopie wäre es „entfernt“ wie bisher.
        let plain = try core(n, account: accountId)
        await plain.adoptOwnList(v3)
        await plain.receiveOwnList(from: fresh.publicKey.hex, body: v4.body, sig: v4.sig)
        let plainRemoved = await plain.removedFromAccount
        XCTAssertTrue(plainRemoved)
    }

    func testAPrimaryNeverAdoptsAHigherOwnListAndIsReplaced() async throws {
        let (h, _) = try await family()
        // Ein anderes Gerät hat mit A übernommen (Version aus der Uhrzeit); ein Kontakt überbringt die Liste.
        let stored = await h.ownList()
        let base = try DeviceListBody.decode(try XCTUnwrap(stored).body)
        let takeover = Handover.becomePrimaryBody(base: base, account: account.publicKey, kind: DeviceListBody.tablet, addedAt: 1,
                                                  previous: n.publicKey, version: 1_790_000_000, now: Store.now()).encode()
        let sig = try DeviceListBody.sign(takeover, accountKeys: account)
        // Gefälschte und ältere Listen erreichen den Wächter gar nicht.
        let forgedSig = try DeviceListBody.sign(takeover, accountKeys: KeyPair.generate())
        await h.receiveOwnList(from: d3Id, body: takeover, sig: forgedSig)
        await h.receiveOwnList(from: d3Id, body: try XCTUnwrap(stored).body, sig: try XCTUnwrap(stored).sig)
        var status = await h.handoverStatus()
        XCTAssertFalse(status.replaced)
        await h.receiveOwnList(from: KeyPair.generate().publicKey.hex, body: takeover, sig: sig)
        status = await h.handoverStatus()
        XCTAssertTrue(status.replaced)
        // Die eigene Liste bleibt die eigene.
        let version = await h.ownListVersion
        XCTAssertEqual(version, 3)
        let relink = await h.relinkDecision(busyElsewhere: false, backupRunning: false)
        XCTAssertEqual(relink.kind, .replaced)
    }

    func testAPrimaryBecomesSecondaryWhenTheListConfirmsItsOwnTransfer() async throws {
        let (h, _) = try await family()
        let secrets = MemorySecretStore()
        await h.setHandoverSecrets(secrets, deviceName: "iPhone")
        let fresh = KeyPair.generate()
        let v4 = try unwrap(await h.transferList(target: nId, newKey: fresh.publicKey, newProof: proof(fresh)))
        // KEY war unterwegs (PENDING), die Bestätigung fehlt – das neue Hauptgerät verteilt schon Liste 4.
        let files = HandoverStore(dataDirectory: await h.handoverDataDirectory, secrets: secrets)
        try files.saveFreshKey(fresh.privateKey)
        try files.saveOutgoing(.init(id: String(repeating: "cd", count: 16), account: accountId, target: nId, phase: .pending, listBody: v4.body.hex,
                                     listSig: v4.sig.hex, version: 4, newKey: fresh.publicKey.hex, at: 1))
        await h.receiveOwnList(from: d3Id, body: v4.body, sig: v4.sig)
        try await waitFor { await h.handoverStatus().restartPending }
        XCTAssertEqual(files.outgoing()?.phase, .committed)
        let status = await h.handoverStatus()
        XCTAssertFalse(status.replaced, "die eigene Übertragung ist kein Ersetzen")
    }

    func testAForcedTakeoverKeepsTheFreshKeyOfTheOldPrimary() async throws {
        let (h, v3) = try await family()
        let fresh = KeyPair.generate()
        let v4 = try unwrap(await h.transferList(target: nId, newKey: fresh.publicKey, newProof: proof(fresh)))
        // Nach dem Neustart mit A aus der Kopie: Hauptgerät (D0 = A) auf der Datenbank des Tablets.
        let tablet = try core(n, account: accountId)
        await tablet.adoptOwnList(v3)
        let taker = try Messenger(identity: account, mailboxSecret: Crypto.randomBytes(32),
                                  configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        cores.append(taker)
        await taker.adoptOwnList(v3)
        let list = try unwrap(await taker.becomePrimaryList(base: (v4.body, v4.sig), previous: nId))
        XCTAssertGreaterThan(list.version, v4.version)
        XCTAssertTrue(list.devices.contains { $0.key == fresh.publicKey.hex })
        XCTAssertTrue(Handover.confirmsTransfer(list, newKey: fresh.publicKey.hex, target: nId))
        XCTAssertEqual(list.devices.first(where: \.primary)?.addedAt, v3.devices.first { $0.key == nId }?.addedAt)
    }

    // ---------------------------------------------------------------- Zweite Verbindung

    func testADuplicateConnectionWithAnOlderListGetsTheStoredOneOverThatVeryConnection() async throws {
        let (h, _) = try await family()
        let v3 = try unwrap(await h.ownList())
        let contact = try core(KeyPair.generate())
        _ = await contact.ensureContact(accountId, name: "A")
        contact.store.saveContactFlag(accountId)
        let accepted = await contact.receiveDeviceList(from: accountId, body: v3.body, sig: v3.sig)
        XCTAssertTrue(accepted)
        let sent = Sent()
        func hello(_ devices: Int64, lists: Bool = true) -> Hello {
            var h = Hello(name: "A")
            h.devices = devices
            h.features = lists ? Messenger.featureDeviceLists : 0
            return h
        }
        // Zweite Verbindung desselben Schlüssels mit Liste 1 (das ersetzte Hauptgerät): über genau diese Verbindung zurück.
        await contact.duplicateLinkUp(accountId, hello: hello(1), send: sent.send)
        let frames = sent.frames
        XCTAssertEqual(frames.map(\.0), [Messenger.deviceFrameList])
        XCTAssertEqual(DeviceListFrame.decode(try XCTUnwrap(frames.first).1)?.body, v3.body)
        // Nicht ständig.
        sent.clear()
        await contact.duplicateLinkUp(accountId, hello: hello(1), send: sent.send)
        XCTAssertTrue(sent.frames.isEmpty)
        // Gleiche Version (ein Gerät, zwei Verbindungen) oder ohne Gerätelisten: nichts.
        await contact.duplicateLinkUp(accountId, hello: hello(3), send: sent.send)
        await contact.duplicateLinkUp(accountId, hello: hello(2, lists: false), send: sent.send)
        XCTAssertTrue(sent.frames.isEmpty)
        // Eine neuere: dort anfragen, und was über diese Verbindung kommt, gilt.
        await contact.duplicateLinkUp(accountId, hello: hello(4), send: sent.send)
        XCTAssertEqual(sent.frames.map(\.0), [Messenger.deviceFrameRequest])
        let fresh = KeyPair.generate()
        let v4 = try unwrap(await h.transferList(target: nId, newKey: fresh.publicKey, newProof: proof(fresh)))
        await contact.duplicateFrame(accountId, type: Messenger.deviceFrameList, body: DeviceListFrame.encode(body: v4.body, sig: v4.sig), send: sent.send)
        XCTAssertEqual(contact.store.deviceListVersion(accountId), 4)
        // Unbekannte bekommen nichts.
        sent.clear()
        let stranger = try core(KeyPair.generate())
        await stranger.duplicateLinkUp(accountId, hello: hello(1), send: sent.send)
        XCTAssertTrue(sent.frames.isEmpty)
    }

    func testOnlyADifferentListVersionKeepsTheDuplicateOpen() {
        var a = Hello(name: "A")
        a.devices = 3
        a.features = Messenger.featureDeviceLists
        var b = a
        XCTAssertFalse(MeshEngine.comparesLists(new: b, existing: a))
        b.devices = 1
        XCTAssertTrue(MeshEngine.comparesLists(new: b, existing: a))
        b.features = 0
        XCTAssertFalse(MeshEngine.comparesLists(new: b, existing: a))
    }

    private final class Sent: @unchecked Sendable {
        private let lock = NSLock()
        private var _frames = [(UInt8, Data)]()
        var frames: [(UInt8, Data)] { lock.withLock { _frames } }
        func clear() { lock.withLock { _frames = [] } }
        var send: @Sendable (UInt8, Data) -> Bool {
            { [self] type, body in
                lock.withLock { _frames.append((type, body)) }
                return true
            }
        }
    }

    private func waitFor(timeout: TimeInterval = 10, _ condition: () async -> Bool) async throws {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if await condition() { return }
            try await Task.sleep(nanoseconds: 20_000_000)
        }
        XCTFail("Zeitüberschreitung")
    }
}
