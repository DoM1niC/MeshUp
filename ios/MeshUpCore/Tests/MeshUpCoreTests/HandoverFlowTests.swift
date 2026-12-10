import Foundation
import XCTest
@testable import MeshUpCore

/// Hauptgerät übertragen, übernehmen und ersetzt werden zwischen echten Kernen (Datenbank auf der Platte, Schlüsselbund im
/// Speicher), verbunden über Speicher-Ströme. „Neustart“ heißt hier wie in der App: Kern anhalten, beim Start die Marken
/// anwenden (AccountReset.applyPending, HandoverStore.applyIdentity) und den Kern aus dem Schlüsselbund neu öffnen.
final class HandoverFlowTests: XCTestCase {
    private var dirs: [URL] = []
    private let fast = PairTimeouts(info: 5, confirm: 10, finish: 5)

    override func tearDown() {
        for d in dirs { try? FileManager.default.removeItem(at: d) }
        super.tearDown()
    }

    private struct WaitTimeout: Error {}

    private func waitFor(_ what: String, timeout: TimeInterval = 30, _ condition: () async -> Bool) async throws {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if await condition() { return }
            try await Task.sleep(nanoseconds: 20_000_000)
        }
        XCTFail("Zeitüberschreitung: \(what)")
        throw WaitTimeout()
    }

    /// Ein Gerät: Datenordner, Schlüsselbund, Kern.
    private final class Phone {
        let dir: URL
        let secrets = MemorySecretStore()
        let name: String
        var core: Messenger!
        var path: String { dir.appendingPathComponent("meshup.sqlite").path }

        init(dir: URL, name: String) {
            self.dir = dir
            self.name = name
        }

        var configuration: MessengerConfiguration { MessengerConfiguration(databasePath: path, nodes: []) }

        /// Start wie in der App (AppModel.load, prepareLaunch der Modelle) – ohne die Netze.
        func launch(timeouts: PairTimeouts) async throws {
            AccountReset.applyPending(dataDirectory: dir, secrets: secrets)
            HandoverStore(dataDirectory: dir, secrets: secrets).applyIdentity()
            let m = try XCTUnwrap(try Messenger.open(secrets: secrets, configuration: configuration))
            await m.setHandoverSecrets(secrets, deviceName: name)
            let runtime = await m.handovers
            runtime.timeouts = timeouts
            runtime.connectTimeout = 5
            runtime.doneGrace = 0.2
            await m.start()
            core = m
        }

        /// Neu starten (die App lädt den Kern neu).
        func restart(timeouts: PairTimeouts) async throws {
            await core.stop()
            core = nil
            try await launch(timeouts: timeouts)
        }
    }

    private func phone(_ name: String) throws -> Phone {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("handover-flow-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        dirs.append(d)
        return Phone(dir: d, name: name)
    }

    /// Beide Engines über einen Speicher-Strom verbinden ([kind] = Technik, beide Seiten gleich).
    @discardableResult
    private func link(_ a: Messenger, _ b: Messenger, kind: TransportKind = .lan, aInitiates: Bool = true) async -> (String?, String?) {
        let (x, y) = MemoryStream.pair()
        let ea = await a.engine
        let eb = await b.engine
        async let one = ea.accept(stream: x, kind: kind, initiator: aInitiates)
        async let two = eb.accept(stream: y, kind: kind, initiator: !aInitiates)
        return await (one, two)
    }

    private func linked(_ m: Messenger) async -> Set<String> {
        let e = await m.engine
        return await e.linkedKeys
    }

    /// Hauptgerät H mit Konto A und gekoppeltem Zweitgerät N (Tablet), beide gestartet.
    private func pairedPhones() async throws -> (h: Phone, n: Phone, account: KeyPair, device: KeyPair) {
        let h = try phone("iPhone")
        let account = try IdentityStore(secrets: h.secrets).create()
        let n = try phone("iPad")
        let device = KeyPair.generate()
        try IdentityStore(secrets: n.secrets).saveSecondary(device: device, account: account.publicKey)
        try await h.launch(timeouts: fast)
        try await n.launch(timeouts: fast)
        await h.core.setProfileName("Ich")
        await n.core.setProfileName("Ich")
        await h.core.setOwnDeviceKind(tablet: false)
        await n.core.setOwnDeviceKind(tablet: true)
        let proof = try DeviceListBody.proof(deviceKeys: device, account: account.publicKey)
        let added = await h.core.addOwnDevice(key: device.publicKey, kind: DeviceListBody.tablet, proof: proof)
        await n.core.adoptOwnList(try XCTUnwrap(added))
        await h.core.setOwnDeviceName(device.publicKey.hex, "iPad")
        return (h, n, account, device)
    }

    /// iPhone (Hauptgerät) → iPad (Zweitgerät): Angebot, Rückfrage, Schlüssel, Bestätigung; beide halten an und starten neu – das
    /// iPad mit A als Hauptgerät, das iPhone als Zweitgerät mit frischem Schlüssel. Beide kennen danach Liste 3, Namen wandern mit.
    func testHandoverBetweenTwoCoresSwapsRolesAfterRestart() async throws {
        let (h, n, account, device) = try await pairedPhones()
        let a = account.publicKey.hex
        await link(h.core, n.core)
        await h.core.startHandover(to: device.publicKey.hex)
        try await waitFor("Rückfrage am iPad") { await n.core.handoverStatus().offer?.step == .confirm }
        let offer = await n.core.handoverStatus().offer
        XCTAssertEqual(offer?.peer, a)
        await n.core.answerHandoverOffer(true)
        try await waitFor("beide halten an") {
            let hs = await h.core.handoverStatus()
            let ns = await n.core.handoverStatus()
            return hs.restartPending && ns.restartPending
        }
        let transfer = await h.core.handoverStatus().transfer
        XCTAssertEqual(transfer?.step, .done)
        // Bis zum Neustart: halten (die Erweiterungen sehen die Marke).
        XCTAssertTrue(MoveMarkers.blocks(h.path))
        XCTAssertTrue(MoveMarkers.blocks(n.path))
        let holding = await h.core.moveHolding
        XCTAssertTrue(holding)

        try await h.restart(timeouts: fast)
        try await n.restart(timeouts: fast)
        XCTAssertFalse(MoveMarkers.blocks(h.path))
        // Das iPad ist Hauptgerät (D0 = A), Liste 3 mit A als Tablet, sein alter Schlüssel ist widerrufen.
        let np = await n.core.isPrimaryDevice
        XCTAssertTrue(np)
        XCTAssertEqual(n.core.myKey, a)
        let nStored = await n.core.ownList()
        let nList = try XCTUnwrap(nStored)
        XCTAssertEqual(nList.version, 3)
        XCTAssertEqual(nList.devices.first(where: \.primary)?.key, a)
        XCTAssertEqual(nList.devices.first(where: \.primary)?.kind, DeviceListBody.tablet)
        XCTAssertTrue(nList.revoked.contains(device.publicKey.hex))
        let nNotice = await n.core.handoverStatus().notice
        XCTAssertEqual(nNotice, .becamePrimary)
        // Das iPhone ist Zweitgerät mit dem frischen Schlüssel, nicht „entfernt“.
        let hp = await h.core.isPrimaryDevice
        XCTAssertFalse(hp)
        XCTAssertEqual(h.core.myKey, a)
        let fresh = await h.core.myDevice
        XCTAssertNotEqual(fresh, a)
        XCTAssertTrue(nList.devices.contains { $0.key == fresh && !$0.primary && $0.kind == DeviceListBody.phone })
        let hVersion = await h.core.ownListVersion
        XCTAssertEqual(hVersion, 3)
        let removed = await h.core.removedFromAccount
        XCTAssertFalse(removed)
        let hNotice = await h.core.handoverStatus().notice
        XCTAssertEqual(hNotice, .becameSecondary)
        let primary = await h.core.primaryDevice()
        XCTAssertEqual(primary, a)
        // Namen: A heißt jetzt „iPad“, der frische Schlüssel „iPhone“ – auf beiden Geräten.
        let nNames = await n.core.ownDeviceNames()
        XCTAssertEqual(nNames[a], "iPad")
        XCTAssertEqual(nNames[fresh], "iPhone")
        let hNames = await h.core.ownDeviceNames()
        XCTAssertEqual(hNames[a], "iPad")
        XCTAssertEqual(hNames[fresh], "iPhone")
        // Wieder verbunden: Das iPhone sieht A und vergisst den Stand der Übertragung.
        await link(h.core, n.core)
        try await waitFor("Stand vergessen") { HandoverStore(dataDirectory: h.dir, secrets: h.secrets).outgoing() == nil }
        XCTAssertNil(HandoverStore(dataDirectory: n.dir, secrets: n.secrets).incoming())
        XCTAssertNil(HandoverStore(dataDirectory: n.dir, secrets: n.secrets).accountKey())
        await h.core.stop()
        await n.core.stop()
    }

    /// Zielgerät lehnt ab: nichts ändert sich, das iPhone bleibt Hauptgerät.
    func testDeclinedHandoverChangesNothing() async throws {
        let (h, n, _, device) = try await pairedPhones()
        await link(h.core, n.core)
        await h.core.startHandover(to: device.publicKey.hex)
        try await waitFor("Rückfrage am iPad") { await n.core.handoverStatus().offer?.step == .confirm }
        await n.core.answerHandoverOffer(false)
        try await waitFor("abgelehnt") {
            if case .failed(let reason, true)? = await h.core.handoverStatus().transfer?.step { return reason == PairProtocol.Reason.declined }
            return false
        }
        let hs = await h.core.handoverStatus()
        XCTAssertFalse(hs.restartPending)
        XCTAssertNil(hs.pendingOut)
        let ns = await n.core.handoverStatus()
        XCTAssertNil(ns.offer)
        XCTAssertNil(ns.pendingIn)
        let version = await h.core.ownListVersion
        XCTAssertEqual(version, 2)
        await h.core.stop()
        await n.core.stop()
    }

    /// Nur über den Mesh-Node verbunden: Der Kontoschlüssel geht nicht los.
    func testHandoverRefusesTheMeshNode() async throws {
        let (h, n, _, device) = try await pairedPhones()
        await link(h.core, n.core, kind: .relay)
        await h.core.startHandover(to: device.publicKey.hex)
        try await waitFor("nur Mesh-Node", timeout: 15) {
            if case .failed(let reason, _)? = await h.core.handoverStatus().transfer?.step { return reason == PairProtocol.Reason.relayOnly }
            return false
        }
        let offer = await n.core.handoverStatus().offer
        XCTAssertNil(offer)
        await h.core.stop()
        await n.core.stop()
    }

    /// Hauptgerät verloren: Das iPad übernimmt mit dem Kontoschlüssel aus einem Backup des iPhones (Version über allem Bekannten).
    /// Eine Kontaktin hat die neue Liste; taucht das iPhone wieder auf – auch neben einer bestehenden Verbindung zum iPad –, gibt
    /// sie ihm die neue Liste, und es erkennt, dass es ersetzt ist: Es verbindet sich nicht mehr, auch nach einem Neustart.
    func testTakeoverFromBackupAndTheReplacedPrimaryStops() async throws {
        let (h, n, account, device) = try await pairedPhones()
        let a = account.publicKey.hex
        let anna = try phone("Anna")
        _ = try IdentityStore(secrets: anna.secrets).create()
        try await anna.launch(timeouts: fast)
        await anna.core.setProfileName("Anna")
        let annaKey = anna.core.myKey
        _ = await anna.core.ensureContact(a, name: "Ich")
        anna.core.store.saveContactFlag(a)
        for p in [h, n] {
            _ = await p.core.ensureContact(annaKey, name: "Anna")
            p.core.store.saveContactFlag(annaKey)
        }
        // Anna kennt die Liste des iPhones (Version 2).
        await link(h.core, anna.core)
        try await waitFor("Anna kennt Liste 2") { anna.core.store.deviceListVersion(a) == 2 }

        // Backup des iPhones (Passwort, kleine Kosten für den Test).
        let password = "Ein sicheres Passwort 1"
        let recipient = try BackupFormat.recipient(for: password, kdf: KdfParams(memoryKiB: 8 * 1024, iterations: 1, parallelism: 1))
        var file = Data()
        _ = try await AccountBackup.write(messenger: h.core, secrets: h.secrets, recipient: recipient, includeMedia: false) { file.append($0) }
        func source(_ data: Data) -> (Int) throws -> Data {
            var rest = data
            return { n in
                let part = rest.prefix(n)
                rest = rest.dropFirst(part.count)
                return Data(part)
            }
        }
        // Falsches Passwort, falsches Konto: nichts.
        XCTAssertThrowsError(try AccountBackup.readAccountKey(source: source(file), password: "falsch", account: a)) {
            XCTAssertEqual(($0 as? BackupError)?.reason, .wrongPassword)
        }
        XCTAssertThrowsError(try AccountBackup.readAccountKey(source: source(file), password: password, account: annaKey)) {
            XCTAssertEqual($0 as? HandoverBackupError, .otherAccount)
        }
        let (manifest, key) = try AccountBackup.readAccountKey(source: source(file), password: password, account: a)
        XCTAssertEqual(manifest.publicKey, a)
        XCTAssertEqual(key, account)

        // Das iPhone ist „verloren“ (aus); das iPad übernimmt und startet neu.
        await h.core.stop()
        // Ein Speicher-Strom meldet das Ende nicht der Gegenseite: Anna trennt selbst.
        let annaEngine = await anna.core.engine
        await annaEngine.disconnect(a)
        try await waitFor("Anna merkt, dass das iPhone weg ist") { await !self.linked(anna.core).contains(a) }
        try await n.core.prepareTakeover(accountKey: key)
        await n.core.finishTakeover()
        let pending = await n.core.handoverStatus().restartPending
        XCTAssertTrue(pending)
        try await n.restart(timeouts: fast)
        let np = await n.core.isPrimaryDevice
        XCTAssertTrue(np)
        let nStored = await n.core.ownList()
        let nList = try XCTUnwrap(nStored)
        XCTAssertGreaterThanOrEqual(nList.version, Store.now() / 1000 - 60)
        XCTAssertEqual(nList.devices.map(\.key), [a], "das alte iPhone fällt aus der Liste, der alte Schlüssel des iPads auch")
        XCTAssertTrue(nList.revoked.contains(device.publicKey.hex))
        let notice = await n.core.handoverStatus().notice
        XCTAssertEqual(notice, .tookOver)
        let names = await n.core.ownDeviceNames()
        XCTAssertEqual(names[a], "iPad")
        // Anna holt sich die neue Liste beim Verbinden.
        await link(n.core, anna.core, kind: .lan)
        try await waitFor("Anna kennt die Übernahme") { anna.core.store.deviceListVersion(a) == nList.version }

        // Das alte iPhone taucht wieder auf (über den Mesh-Node, neben der WLAN-Verbindung Annas zum iPad).
        h.core = try XCTUnwrap(try Messenger.open(secrets: h.secrets, configuration: h.configuration))
        await h.core.setHandoverSecrets(h.secrets, deviceName: h.name)
        await h.core.start()
        let (fromH, fromAnna) = await link(h.core, anna.core, kind: .relay)
        XCTAssertEqual(fromH, annaKey)
        XCTAssertEqual(fromAnna, a, "Anna nimmt die zweite Verbindung an, behält aber die zum iPad")
        try await waitFor("iPhone erkennt: ersetzt") { await h.core.handoverStatus().replaced }
        let hList = await h.core.ownListVersion
        XCTAssertLessThan(hList, nList.version, "ein Hauptgerät übernimmt nie eine fremde Liste")
        try await waitFor("iPhone getrennt") { await self.linked(h.core).isEmpty }
        let annaLinked = await linked(anna.core)
        XCTAssertTrue(annaLinked.contains(a), "Annas Verbindung zum iPad bleibt")
        let relink = await h.core.relinkDecision(busyElsewhere: false, backupRunning: false)
        XCTAssertEqual(relink.kind, .replaced)
        // Auch nach einem Neustart bleibt es dabei: kein Verbinden.
        await h.core.stop()
        try await h.launch(timeouts: fast)
        let replaced = await h.core.handoverStatus().replaced
        XCTAssertTrue(replaced)
        let (again, _) = await link(h.core, anna.core, kind: .relay)
        XCTAssertNil(again, "ersetztes Hauptgerät verbindet sich nicht")
        for p in [h, n, anna] { await p.core.stop() }
    }

    /// Wiederhergestellt (Merker „devices.takeover“): Was zur Übertragung festgehalten war und ein altes „ersetzt“ gelten nicht
    /// mehr; die neue Liste stellt der Start aus.
    func testRestoredBackupClearsHandoverStateAndReplaced() async throws {
        let (h, n, _, device) = try await pairedPhones()
        let files = HandoverStore(dataDirectory: h.dir, secrets: h.secrets)
        try files.saveOutgoing(.init(id: String(repeating: "00", count: 16), account: h.core.myKey, target: device.publicKey.hex, phase: .pending,
                                     listBody: "00", listSig: "00", version: 3, newKey: String(repeating: "11", count: 32), at: 1))
        h.core.store.setSetting("devices.replaced", "99")
        h.core.store.setSetting("devices.takeover", "1")
        try await h.restart(timeouts: fast)
        XCTAssertNil(files.outgoing())
        let status = await h.core.handoverStatus()
        XCTAssertFalse(status.replaced)
        XCTAssertEqual(status.notice, .reissued)
        let version = await h.core.ownListVersion
        XCTAssertGreaterThan(version, 1000)
        await h.core.stop()
        await n.core.stop()
    }
}
