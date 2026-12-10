import Foundation
import XCTest
@testable import MeshUpCore

/// Ganze Kopplung zwischen zwei Kernen über einen Speicher-Strom (als WLAN): Hauptgerät [PairOutgoing], neues Gerät [PairIncoming]
/// – Code, Rückfragen, Kopplungsdatei, neue Liste, Übernehmen als Zweitgerät. Danach läuft das Zweitgerät mit dem echten Code
/// beider Seiten: eine Kontaktin mit Mehrgeräte-Version (Anna) erreicht beide Geräte, ein älterer Kontakt (Bert) das Zweitgerät
/// über die Brücke, das Zweitgerät schreibt beiden, der Lückenfüller holt nach, was nach dem Schnappschuss kam, und es meldet sich ab.
final class PairFlowTests: XCTestCase {
    private var dirs: [URL] = []

    override func tearDown() {
        for d in dirs { try? FileManager.default.removeItem(at: d) }
        super.tearDown()
    }

    private func tempDir() throws -> URL {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("pair-flow-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        dirs.append(d)
        return d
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

    /// Beide Engines über einen Speicher-Strom verbinden – als WLAN (direkt).
    private func link(_ a: Messenger, _ b: Messenger) async throws {
        let (x, y) = MemoryStream.pair()
        let ea = await a.engine
        let eb = await b.engine
        async let one = ea.accept(stream: x, kind: .lan, initiator: true)
        async let two = eb.accept(stream: y, kind: .lan, initiator: false)
        let (k1, k2) = await (one, two)
        let (db, da) = (await b.myDevice, await a.myDevice)
        XCTAssertEqual(k1, db)
        XCTAssertEqual(k2, da)
    }

    /// Ein Gerät für die Zustellung ohne Netz: Kern und Schlüssel, an den gesiegelt wird.
    private struct Device {
        let keys: KeyPair
        let core: Messenger
        var key: String { keys.publicKey.hex }
    }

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

    private func settle(_ all: [Device]) async throws {
        for _ in 0..<12 {
            var moved = 0
            for a in all { for b in all where a.key != b.key { moved += try await deliver(a, b) } }
            if moved == 0 { return }
        }
        XCTFail("Zustellung kommt nicht zur Ruhe")
    }

    private func isConfirm(_ s: PairPrimaryState?) -> Bool {
        if case .confirm = s { return true }
        return false
    }

    private func isDone(_ s: PairPrimaryState?) -> Bool {
        if case .done = s { return true }
        return false
    }

    private func isConfirm(_ s: PairSecondaryState?) -> Bool {
        if case .confirm = s { return true }
        return false
    }

    private func isDone(_ s: PairSecondaryState?) -> Bool {
        if case .done = s { return true }
        return false
    }

    private static func message(_ id: String, chat: String, outgoing: Bool, text: String, at: Int64) -> ChatMessage {
        ChatMessage(id: id, chat: chat, outgoing: outgoing, kind: .text, text: text, sentAt: at, receivedAt: at, status: .sent, read: true,
                    replyTo: nil, expiresAt: 0, edited: false, deleted: false)
    }

    func testPairIphoneAsSecondaryAndRunIt() async throws {
        let root = try tempDir()
        let dirA = root.appendingPathComponent("a", isDirectory: true)
        let dirN = root.appendingPathComponent("n", isDirectory: true)
        try FileManager.default.createDirectory(at: dirA, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: dirN, withIntermediateDirectories: true)

        // Hauptgerät mit Konto, Kontakten (Anna modern, Bert älter), Chat mit Foto und Sprachnachricht, Entwurf und Stern.
        let secretsA = MemorySecretStore()
        let identitiesA = IdentityStore(secrets: secretsA)
        let keys = try identitiesA.create()
        let pathA = dirA.appendingPathComponent("meshup.sqlite").path
        let a = try Messenger(identity: keys, mailboxSecret: try identitiesA.mailboxSecret(), configuration: MessengerConfiguration(databasePath: pathA, nodes: []))
        await a.setProfileName("Ich")
        let annaKeys = KeyPair.generate()
        let anna = try Messenger(identity: annaKeys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await anna.setProfileName("Anna")
        let bertKeys = KeyPair.generate()
        let bert = try Messenger(identity: bertKeys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await bert.setProfileName("Bert")
        for other in [anna, bert] {
            _ = await a.ensureContact(other.myKey, name: await other.profileName)
            a.store.saveContactFlag(other.myKey)
            _ = await other.ensureContact(a.myKey, name: "Ich")
            other.store.saveContactFlag(a.myKey)
        }
        a.store.setPeerFeatures(anna.myKey, Messenger.featureDeviceLists | Messenger.featureMultiDevice)
        XCTAssertTrue(a.store.insert(Self.message("m1", chat: bert.myKey, outgoing: false, text: "Hallo", at: 5)))
        a.store.setImage(chat: bert.myKey, id: "m1", data: Data([1, 2, 3]), width: 1, height: 1)
        a.store.setSetting("devices.customNames", "{}")
        a.store.setSetting("backup.tag", "x")
        await a.ensureOwnList()
        await a.start()

        // Neues Gerät: wartet mit Code.
        let secretsN = MemorySecretStore()
        let n = PairIncoming(dataDirectory: dirN, configuration: MessengerConfiguration(databasePath: nil, nodes: []), secrets: secretsN,
                             deviceName: "iPad", kind: DeviceListBody.tablet, appVersion: "ios-test")
        n.start()
        try await waitFor("Code") { n.state?.code != nil && n.messenger != nil }
        let code = try XCTUnwrap(n.state?.code)
        XCTAssertEqual(PairCode.parse(code.toUri()), code)
        let nm = try XCTUnwrap(n.messenger)
        let holding = await nm.engine.holding
        XCTAssertTrue(holding, "der Übergangs-Kern nimmt nichts an")
        try await link(a, nm)

        let out = PairOutgoing(messenger: a, dataDirectory: dirA, ownName: "iPhone", appVersion: "ios-test")
        let refusal = await out.refusal(code)
        XCTAssertNil(refusal)
        out.start(code)
        try await waitFor("Rückfrage am Hauptgerät") { isConfirm(out.state?.step) }
        if case .confirm(let name, let kind, let request) = out.state?.step {
            XCTAssertEqual(name, "iPad")
            XCTAssertEqual(kind, DeviceListBody.tablet)
            XCTAssertFalse(request.relay)
            XCTAssertNil(request.resume)
        }
        out.answer(.previews)
        try await waitFor("Rückfrage am neuen Gerät") { isConfirm(n.state?.step) }
        if case .confirm(let accountName, let account, let offer) = n.state?.step {
            XCTAssertEqual(accountName, "Ich")
            XCTAssertEqual(account, a.myKey)
            XCTAssertEqual(offer.media, PairContent.previews.wire)
        }
        n.accept(true)
        try await waitFor("fertig am Hauptgerät") { isDone(out.state?.step) }
        try await waitFor("fertig am neuen Gerät") { isDone(n.state?.step) }
        guard case .done(let name, let list, _, let snapshotAt) = out.state?.step else { return XCTFail("nicht fertig") }
        XCTAssertEqual(name, "iPad")
        XCTAssertTrue(list.devices.contains { $0.key == code.deviceKey && !$0.primary && $0.kind == DeviceListBody.tablet })
        XCTAssertGreaterThan(snapshotAt, 0)
        let devicesA = await a.ownDevices()
        XCTAssertEqual(devicesA.first { $0.key == code.deviceKey }?.name, "iPad")
        XCTAssertEqual(Messenger.pairedSince(a.store)[code.deviceKey], snapshotAt)
        // Die Kopplungsdatei ist bestätigt und damit weg.
        XCTAssertNil(PairingStore(dir: dirA.appendingPathComponent("pairing")).outgoing())

        // Neues Gerät übernimmt als Zweitgerät.
        let pathN = dirN.appendingPathComponent("meshup.sqlite").path
        try await n.finish(databasePath: pathN)
        XCTAssertNil(try secretsN.read(IdentityStore.identityName))
        XCTAssertNil(try secretsN.read(PairingArchive.pendingDeviceName))
        let sec = try XCTUnwrap(try Messenger.open(secrets: secretsN, configuration: MessengerConfiguration(databasePath: pathN, nodes: [])))
        XCTAssertEqual(sec.myKey, a.myKey)
        let secPrimary = await sec.isPrimary
        XCTAssertFalse(secPrimary)
        let secDevice = await sec.myDevice
        XCTAssertEqual(secDevice, code.deviceKey)
        let notice = await sec.takePairNotice()
        XCTAssertTrue(notice)
        XCTAssertEqual(sec.store.contact(bert.myKey)?.name, "Bert")
        XCTAssertEqual(sec.store.messages(chat: bert.myKey).map(\.text), ["Hallo"])
        XCTAssertEqual(sec.store.image(chat: bert.myKey, id: "m1"), Data([1, 2, 3]))
        XCTAssertNil(sec.store.setting("backup.tag"), "Einstellungen nur des Hauptgeräts bleiben dort")
        XCTAssertNil(sec.store.setting("devices.customNames"))
        XCTAssertEqual(sec.store.listedDevices(a.myKey).map(\.key).sorted(), [a.myKey, code.deviceKey].sorted())
        let primaryOfSec = await sec.primaryDevice()
        XCTAssertEqual(primaryOfSec, a.myKey)
        XCTAssertEqual(Messenger.pairedSince(sec.store)[a.myKey], snapshotAt)
        let secDevices = await sec.ownDevices()
        XCTAssertEqual(secDevices.first { $0.key == a.myKey }?.name, "iPhone")

        // Zustellung je Geräteschlüssel ohne Netz.
        let main = Device(keys: keys, core: a)
        let tablet = Device(keys: try KeyPair.fromPrivate(try XCTUnwrap(try secretsN.read(IdentityStore.deviceName))), core: sec)
        let annaD = Device(keys: annaKeys, core: anna)
        let bertD = Device(keys: bertKeys, core: bert)
        let all = [main, tablet, annaD, bertD]
        try await settle(all)
        // Anna kennt jetzt die Liste des Kontos: ein Umschlag je Gerät.
        XCTAssertEqual(anna.store.listedDevices(a.myKey).count, 2)
        let fromAnna = try await anna.send(OutgoingMessage(text: "an alle deine Geräte"), to: a.myKey)
        try await settle(all)
        XCTAssertEqual(a.store.message(fromAnna, chat: anna.myKey)?.outgoing, false)
        XCTAssertEqual(sec.store.message(fromAnna, chat: anna.myKey)?.outgoing, false)
        // Bert (ältere Version) schreibt nur ans Konto: das Zweitgerät bekommt es über die Brücke.
        let fromBert = try await bert.send(OutgoingMessage(text: "nur ans Konto"), to: a.myKey)
        try await settle(all)
        XCTAssertNotNil(sec.store.message(fromBert, chat: bert.myKey), "Brücke vom Hauptgerät")
        // Das Zweitgerät schreibt beiden: Anna direkt (Absender-Hülle), Bert über das Hauptgerät.
        let toAnna = try await sec.send(OutgoingMessage(text: "Hallo Anna vom iPad"), to: anna.myKey)
        let toBert = try await sec.send(OutgoingMessage(text: "Hallo Bert vom iPad"), to: bert.myKey)
        try await settle(all)
        XCTAssertEqual(anna.store.message(toAnna, chat: a.myKey)?.outgoing, false)
        XCTAssertEqual(bert.store.message(toBert, chat: a.myKey)?.outgoing, false)
        XCTAssertEqual(a.store.message(toAnna, chat: anna.myKey)?.outgoing, true, "Abgleich aufs Hauptgerät")
        XCTAssertEqual(sec.store.message(toBert, chat: bert.myKey)?.status, .delivered)

        // Lückenfüller: Was das Hauptgerät nach dem Schnappschuss hat (hier ohne Umschlag eingetragen), holt das Zweitgerät nach.
        XCTAssertTrue(a.store.insert(Self.message("late", chat: bert.myKey, outgoing: false, text: "kam später", at: Store.now())))
        await sec.start()
        try await link(a, sec)
        try await waitFor("Lückenfüller", timeout: 60) { sec.store.message("late", chat: bert.myKey) != nil }
        try await waitFor("Runde gemerkt") { await a.lastGapRound(code.deviceKey) > 0 }

        // Abmelden: Das Hauptgerät nimmt das Gerät aus der Liste, das Zweitgerät erfährt es.
        let left = await sec.signOffSecondary()
        XCTAssertTrue(left)
        try await waitFor("vom Hauptgerät entfernt") { !a.store.listedDevices(a.myKey).contains { $0.key == code.deviceKey } }
        XCTAssertTrue(a.store.revokedDevices(a.myKey).contains(code.deviceKey))
        try await waitFor("Zweitgerät weiß es") { await sec.removedFromAccount }
        await sec.stop()
        await a.stop()
    }

    /// Ein Android-Gerät als neues: Das iPhone lehnt nach INFO ab (es könnte die iOS-Datenbank nicht lesen) – hinüber geht FAILED,
    /// die Liste bleibt unverändert.
    func testIphoneRefusesAndroidDevice() async throws {
        let root = try tempDir()
        let keys = KeyPair.generate()
        let a = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await a.ensureOwnList()
        await a.start()
        let n = PairIncoming(dataDirectory: root, configuration: MessengerConfiguration(databasePath: nil, nodes: []), secrets: MemorySecretStore(),
                             deviceName: "Pixel", appVersion: "1.9.0")
        n.start()
        try await waitFor("Code") { n.state?.code != nil && n.messenger != nil }
        let code = try XCTUnwrap(n.state?.code)
        try await link(a, try XCTUnwrap(n.messenger))
        let out = PairOutgoing(messenger: a, dataDirectory: root, ownName: "iPhone", appVersion: "ios-test")
        out.start(code)
        try await waitFor("abgelehnt") {
            if case .failed(let reason, false) = out.state?.step { return reason == PairOutgoing.otherPlatform }
            return false
        }
        try await waitFor("Gegenseite erfährt FAILED") {
            if case .failed(let reason, true) = n.state?.step { return reason == PairProtocol.Reason.failed }
            return false
        }
        let listed = a.store.listedDevices(a.myKey).map(\.key)
        XCTAssertEqual(listed, [a.myKey])
        await n.dismiss()
        await a.stop()
    }

    /// Abgelehnt am neuen Gerät: Das Hauptgerät erfährt „abgelehnt“, die Kopplungsdatei kommt weg, nichts ist übernommen.
    func testDeclinedOnNewDevice() async throws {
        let root = try tempDir()
        let keys = KeyPair.generate()
        let a = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await a.ensureOwnList()
        await a.start()
        let n = PairIncoming(dataDirectory: root.appendingPathComponent("n"), configuration: MessengerConfiguration(databasePath: nil, nodes: []),
                             secrets: MemorySecretStore(), deviceName: "iPad", appVersion: "ios-test")
        n.start()
        try await waitFor("Code") { n.state?.code != nil && n.messenger != nil }
        let code = try XCTUnwrap(n.state?.code)
        try await link(a, try XCTUnwrap(n.messenger))
        let out = PairOutgoing(messenger: a, dataDirectory: root.appendingPathComponent("a"), ownName: "iPhone", appVersion: "ios-test")
        out.start(code)
        try await waitFor("Rückfrage am Hauptgerät") { isConfirm(out.state?.step) }
        out.answer(.full)
        try await waitFor("Rückfrage am neuen Gerät") { isConfirm(n.state?.step) }
        n.accept(false)
        try await waitFor("abgelehnt") {
            if case .failed(let reason, true) = out.state?.step { return reason == PairProtocol.Reason.declined }
            return false
        }
        XCTAssertNil(PairingStore(dir: root.appendingPathComponent("a/pairing")).outgoing())
        XCTAssertFalse(PairIncoming.applyPending(dataDirectory: root.appendingPathComponent("n"), databasePath: root.appendingPathComponent("n/db.sqlite").path,
                                                 secrets: MemorySecretStore()))
        await a.stop()
    }
}
