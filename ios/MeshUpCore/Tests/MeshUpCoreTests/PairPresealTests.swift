import Foundation
import XCTest
@testable import MeshUpCore

/// Vorab versiegeln für ein Gerät, das gerade gekoppelt wird (Mehrgeräte Phase 5b): Ab dem Schnappschuss bekommt das neue Gerät
/// am Hauptgerät Abgleich, Brücke und die laufenden Status vorab; sie kommen an, sobald es als Zweitgerät läuft. Eine Kopplung,
/// die nicht zustande kommt, nimmt ihre Umschläge mit; ein Versuch, der sich fortsetzen lässt, bekommt sie weiter (auch nach
/// einem Neustart). Zugestellt wird je Geräteschlüssel ohne Netz – bzw. im ganzen Ablauf über einen Speicher-Strom.
final class PairPresealTests: XCTestCase {
    struct Device {
        let keys: KeyPair
        let core: Messenger
        var key: String { keys.publicKey.hex }
    }

    private var main: Device!
    private var anna: Device!
    private var bert: Device!
    private let newDevice = KeyPair.generate()
    private var dirs: [URL] = []

    private static func core(_ keys: KeyPair, account: String? = nil, path: String? = nil, name: String) async throws -> Messenger {
        let m = try Messenger(identity: keys, account: account, mailboxSecret: Crypto.randomBytes(32),
                              configuration: MessengerConfiguration(databasePath: path, nodes: []))
        await m.setProfileName(name)
        return m
    }

    override func setUp() async throws {
        let a = KeyPair.generate()
        main = Device(keys: a, core: try await Self.core(a, name: "Ich"))
        let ak = KeyPair.generate()
        anna = Device(keys: ak, core: try await Self.core(ak, name: "Anna"))
        let bk = KeyPair.generate()
        bert = Device(keys: bk, core: try await Self.core(bk, name: "Bert"))
        for other in [anna!, bert!] {
            _ = await main.core.ensureContact(other.key, name: await other.core.profileName)
            main.core.store.saveContactFlag(other.key)
            _ = await other.core.ensureContact(main.key, name: "Ich")
            other.core.store.saveContactFlag(main.key)
        }
        main.core.store.setPeerFeatures(anna.key, Messenger.featureDeviceLists | Messenger.featureMultiDevice)
        await main.core.ensureOwnList()
        dropPending()
    }

    override func tearDown() {
        for d in dirs { try? FileManager.default.removeItem(at: d) }
        super.tearDown()
    }

    private func tempDir() throws -> URL {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("pair-preseal-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        dirs.append(d)
        return d
    }

    /// Wartende Umschläge aus dem Aufbau (Profil, Liste) verwerfen.
    private func dropPending() {
        for d in [main!, anna!, bert!] {
            for r in d.core.store.pendingRecipients(now: Store.now()) {
                for e in d.core.store.mailboxCandidates(recipient: r, now: Store.now()) { d.core.store.deleteEnvelope(e.id) }
            }
        }
    }

    private func pending(_ from: Device, to key: String) -> Int { from.core.store.mailboxCandidates(recipient: key, now: Store.now()).count }

    /// Alle Umschläge von [from] an das Gerät [to] öffnen und zustellen.
    @discardableResult
    private func deliver(_ from: Device, _ to: Device) async throws -> Int {
        let pending = from.core.store.mailboxCandidates(recipient: to.key, now: Store.now())
        for e in pending {
            let opened = try EnvelopeCrypto.open(to.keys, try Envelope.decode(e.data))
            let arrival = EnvelopeArrival(envelopeId: e.id, via: .relay, fromSender: true, hops: 1, expiresAt: e.expiresAt, mailbox: false, ack: nil)
            try? await to.core.envelopeOpened(sender: from.key, payload: opened.payload, arrival: arrival)
            await from.core.envelopeDelivered(e)
            from.core.store.deleteEnvelope(e.id)
        }
        return pending.count
    }

    private func textStory(_ id: String, author: String, text: String, viewed: Bool) -> Story {
        let now = Store.now()
        var s = Story(id: id, author: author, kind: StoryKind.text, createdAt: now, sentAt: now, expiresAt: now + 3_600_000)
        s.text = text
        s.viewed = viewed
        return s
    }

    /// Nach dem Schnappschuss Entstandenes – eigene Nachricht, Brücke von einem älteren Kontakt, laufende Status – kommt beim
    /// neuen Gerät an, sobald es als Zweitgerät läuft.
    func testWhatHappensAfterTheSnapshotArrivesOnceTheDeviceRuns() async throws {
        let d = newDevice.publicKey.hex
        XCTAssertTrue(main.core.store.insertStory(textStory("own-1", author: main.key, text: "mein Status", viewed: true), image: nil))
        XCTAssertTrue(main.core.store.insertStory(textStory("anna-1", author: anna.key, text: "Annas Status", viewed: true), image: nil))
        XCTAssertTrue(main.core.store.insertStory(textStory("anna-2", author: anna.key, text: "noch nicht gesehen", viewed: false), image: nil))

        await main.core.beginPairingDevice(d)
        let syncTargets = await main.core.syncDevices()
        XCTAssertEqual(syncTargets, [d])
        // Laufende Status: eigener als eigener, Annas über die Brücke samt „angesehen“ – ein Umschlag je Inhalt.
        XCTAssertEqual(pending(main, to: d), 4)

        let toAnna = try await main.core.send(OutgoingMessage(text: "nach dem Schnappschuss"), to: anna.key)
        let fromBert = try await bert.core.send(OutgoingMessage(text: "von Bert, ältere Version"), to: main.key)
        try await deliver(bert, main)
        XCTAssertNotNil(main.core.store.message(fromBert, chat: bert.key))
        XCTAssertGreaterThanOrEqual(pending(main, to: d), 6, "Abgleich der eigenen Nachricht und Brücke")

        // Die Kopplung gelingt: Gerät in der Liste, das Zweitgerät übernimmt sie und bekommt die Umschläge.
        let proof = try DeviceListBody.proof(deviceKeys: newDevice, account: main.keys.publicKey)
        let added = await main.core.addOwnDevice(key: newDevice.publicKey, kind: DeviceListBody.tablet, proof: proof)
        let list = try XCTUnwrap(added)
        await main.core.forgetPairingDevice(d)
        let stillThere = await main.core.syncDevices()
        XCTAssertEqual(stillThere, [d], "jetzt als eigenes Gerät")
        XCTAssertGreaterThanOrEqual(pending(main, to: d), 6, "als eigenes Gerät bleiben die Umschläge")
        let tablet = Device(keys: newDevice, core: try await Self.core(newDevice, account: main.key, name: "Ich"))
        await tablet.core.adoptOwnList(list)
        for other in [anna!, bert!] {
            _ = await tablet.core.ensureContact(other.key, name: await other.core.profileName)
            tablet.core.store.saveContactFlag(other.key)
        }
        try await deliver(main, tablet)
        XCTAssertEqual(tablet.core.store.message(toAnna, chat: anna.key)?.outgoing, true)
        XCTAssertEqual(tablet.core.store.message(fromBert, chat: bert.key)?.outgoing, false)
        XCTAssertEqual(tablet.core.store.story("own-1")?.author, main.key)
        XCTAssertEqual(tablet.core.store.story("anna-1")?.viewed, true)
        XCTAssertEqual(tablet.core.store.story("anna-2")?.viewed, false)
    }

    /// Kommt die Kopplung nicht zustande, fallen die vorab versiegelten Umschläge weg – und es entstehen keine neuen.
    func testAnAbandonedPairingDropsItsEnvelopes() async throws {
        let d = newDevice.publicKey.hex
        await main.core.beginPairingDevice(d)
        _ = try await main.core.send(OutgoingMessage(text: "vorab"), to: anna.key)
        XCTAssertEqual(pending(main, to: d), 1)
        await main.core.forgetPairingDevice(d)
        XCTAssertEqual(pending(main, to: d), 0)
        let none = await main.core.syncDevices()
        XCTAssertTrue(none.isEmpty)
        _ = try await main.core.send(OutgoingMessage(text: "danach"), to: anna.key)
        XCTAssertEqual(pending(main, to: d), 0)
        // Ein neues Gerät ersetzt das alte (dessen Datei ist damit weg) – auch dann sind dessen Umschläge überflüssig.
        await main.core.beginPairingDevice(d)
        _ = try await main.core.send(OutgoingMessage(text: "für das erste"), to: anna.key)
        let other = KeyPair.generate().publicKey.hex
        await main.core.beginPairingDevice(other)
        XCTAssertEqual(pending(main, to: d), 0)
        let targets = await main.core.syncDevices()
        XCTAssertEqual(targets, [other])
    }

    /// Ein abgebrochener Versuch, der sich fortsetzen lässt, bekommt nach einem Neustart weiter vorab; ist seine Datei veraltet,
    /// fällt sie samt Umschlägen weg.
    func testAResumableAttemptKeepsGettingThemAfterARestart() async throws {
        let dir = try tempDir()
        let d = newDevice.publicKey.hex
        let store = PairingStore(dir: dir.appendingPathComponent("pairing", isDirectory: true))
        try FileManager.default.createDirectory(at: store.dir, withIntermediateDirectories: true)
        try Data(repeating: 7, count: 1000).write(to: store.outFile)
        var meta = PairingStore.Outgoing(device: d, account: main.key, snapshot: Crypto.randomBytes(16).hex, createdAt: Store.now(), content: 0,
                                         size: 1000, savedAt: Store.now())
        try store.saveOutgoing(meta)

        let out = PairOutgoing(messenger: main.core, dataDirectory: dir, ownName: "iPhone", appVersion: "ios-test")
        await out.restore()
        let pairing = await main.core.pairings.pairingDevice
        XCTAssertEqual(pairing, d)
        _ = try await main.core.send(OutgoingMessage(text: "nach dem Neustart"), to: anna.key)
        XCTAssertEqual(pending(main, to: d), 1)

        // Zwei Tage später: veraltet – weg damit.
        meta.savedAt = Store.now() - PairProtocol.resumeMaxAgeMs - 1000
        try store.saveOutgoing(meta)
        await out.restore()
        XCTAssertEqual(pending(main, to: d), 0)
        let after = await main.core.pairings.pairingDevice
        XCTAssertNil(after)
        XCTAssertFalse(FileManager.default.fileExists(atPath: store.outFile.path))
    }

    /// Ganzer Ablauf über einen Speicher-Strom: Was am Hauptgerät nach dem Schnappschuss entsteht (hier, während das neue Gerät
    /// noch fragt), kommt an, sobald es als Zweitgerät läuft.
    func testPreSealedEnvelopesArriveAfterARealPairing() async throws {
        let root = try tempDir()
        let dirA = root.appendingPathComponent("a", isDirectory: true)
        let dirN = root.appendingPathComponent("n", isDirectory: true)
        try FileManager.default.createDirectory(at: dirA, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: dirN, withIntermediateDirectories: true)
        let secretsA = MemorySecretStore()
        let identitiesA = IdentityStore(secrets: secretsA)
        let keys = try identitiesA.create()
        let a = try Messenger(identity: keys, mailboxSecret: try identitiesA.mailboxSecret(),
                              configuration: MessengerConfiguration(databasePath: dirA.appendingPathComponent("meshup.sqlite").path, nodes: []))
        await a.setProfileName("Ich")
        _ = await a.ensureContact(anna.key, name: "Anna")
        a.store.saveContactFlag(anna.key)
        a.store.setPeerFeatures(anna.key, Messenger.featureDeviceLists | Messenger.featureMultiDevice)
        await a.ensureOwnList()
        await a.start()

        let secretsN = MemorySecretStore()
        let n = PairIncoming(dataDirectory: dirN, configuration: MessengerConfiguration(databasePath: nil, nodes: []), secrets: secretsN,
                             deviceName: "iPad", kind: DeviceListBody.tablet, appVersion: "ios-test")
        n.start()
        try await waitFor("Code") { n.state?.code != nil && n.messenger != nil }
        let code = try XCTUnwrap(n.state?.code)
        try await link(a, try XCTUnwrap(n.messenger))
        let out = PairOutgoing(messenger: a, dataDirectory: dirA, ownName: "iPhone", appVersion: "ios-test")
        out.start(code)
        try await waitFor("Rückfrage am Hauptgerät") { if case .confirm = out.state?.step { return true } else { return false } }
        out.answer(.previews)
        try await waitFor("Rückfrage am neuen Gerät") { if case .confirm = n.state?.step { return true } else { return false } }
        // Der Schnappschuss steht; was jetzt entsteht, ist nicht in der Datei.
        let late = try await a.send(OutgoingMessage(text: "nach dem Schnappschuss"), to: anna.key)
        XCTAssertGreaterThan(a.store.mailboxCandidates(recipient: code.deviceKey, now: Store.now()).count, 0, "vorab versiegelt")
        n.accept(true)
        try await waitFor("fertig am Hauptgerät") { if case .done = out.state?.step { return true } else { return false } }
        try await waitFor("fertig am neuen Gerät") { if case .done = n.state?.step { return true } else { return false } }
        try await waitFor("Ablauf beendet") { !out.running }
        let pairing = await a.pairings.pairingDevice
        XCTAssertNil(pairing, "vorbei – jetzt gilt die Liste")

        let pathN = dirN.appendingPathComponent("meshup.sqlite").path
        try await n.finish(databasePath: pathN)
        let sec = try XCTUnwrap(try Messenger.open(secrets: secretsN, configuration: MessengerConfiguration(databasePath: pathN, nodes: [])))
        XCTAssertNil(sec.store.message(late, chat: anna.key), "nicht im Schnappschuss")
        await sec.start()
        try await link(a, sec)
        try await waitFor("vorab Versiegeltes kommt an") { sec.store.message(late, chat: anna.key) != nil }
        XCTAssertEqual(sec.store.message(late, chat: anna.key)?.outgoing, true)
        await sec.stop()
        await a.stop()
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

    private func link(_ a: Messenger, _ b: Messenger) async throws {
        let (x, y) = MemoryStream.pair()
        let ea = await a.engine
        let eb = await b.engine
        async let one = ea.accept(stream: x, kind: .lan, initiator: true)
        async let two = eb.accept(stream: y, kind: .lan, initiator: false)
        _ = await (one, two)
    }
}
