import Foundation
import XCTest
@testable import MeshUpCore

/// Ein Kern als Zweitgerät (eigener Geräteschlüssel neben dem Konto): Hauptgerät und Zweitgerät desselben Kontos, eine Kontaktin
/// mit Mehrgeräte-Version (Anna) und ein älterer Kontakt (Bert). Zugestellt wird je Geräteschlüssel ohne Netz – so läuft der echte
/// Code beider Seiten: Absender-Hülle „mdd“ samt Liste, Weg über das Hauptgerät, Umschläge je Gerät („md“), Brücke, Abmelden.
final class SecondaryRoutingTests: XCTestCase {
    /// Ein Gerät: Kern und Geräteschlüssel (beim Hauptgerät = Konto).
    struct Device {
        let keys: KeyPair
        let core: Messenger
        var key: String { keys.publicKey.hex }
        var account: String { core.myKey }
    }

    private var main: Device!
    private var tablet: Device!
    private var anna: Device!
    private var bert: Device!

    private static func core(_ keys: KeyPair, account: String? = nil, name: String) async throws -> Messenger {
        let m = try Messenger(identity: keys, account: account, mailboxSecret: Crypto.randomBytes(32),
                              configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await m.setProfileName(name)
        return m
    }

    override func setUp() async throws {
        let a = KeyPair.generate()
        main = Device(keys: a, core: try await Self.core(a, name: "Ich"))
        let d = KeyPair.generate()
        tablet = Device(keys: d, core: try await Self.core(d, account: a.publicKey.hex, name: "Ich"))
        let ak = KeyPair.generate()
        anna = Device(keys: ak, core: try await Self.core(ak, name: "Anna"))
        let bk = KeyPair.generate()
        bert = Device(keys: bk, core: try await Self.core(bk, name: "Bert"))
        // Kontakte: das Konto kennt Anna und Bert auf beiden Geräten, beide kennen das Konto.
        for me in [main!, tablet!] {
            for other in [anna!, bert!] {
                _ = await me.core.ensureContact(other.account, name: await other.core.profileName)
                me.core.store.saveContactFlag(other.account)
            }
        }
        for other in [anna!, bert!] {
            _ = await other.core.ensureContact(main.account, name: "Ich")
            other.core.store.saveContactFlag(main.account)
        }
        // Liste: Hauptgerät plus Tablet mit dessen Zustimmung; das Tablet übernimmt sie.
        await main.core.ensureOwnList()
        let proof = try DeviceListBody.proof(deviceKeys: d, account: a.publicKey)
        let added = await main.core.addOwnDevice(key: d.publicKey, kind: DeviceListBody.tablet, proof: proof)
        let list = try XCTUnwrap(added)
        await tablet.core.adoptOwnList(list)
        // Anna versteht „mdd“ (Hello bzw. Hülle), Bert ist eine ältere Version.
        for me in [main!, tablet!] { me.core.store.setPeerFeatures(anna.account, Messenger.featureDeviceLists | Messenger.featureMultiDevice) }
        settleRaw()
    }

    /// Wartende Umschläge eines Kerns verwerfen (Liste, Profil usw. aus dem Aufbau).
    private func settleRaw() {
        for d in [main!, tablet!, anna!, bert!] {
            for r in d.core.store.pendingRecipients(now: Store.now()) {
                for e in d.core.store.mailboxCandidates(recipient: r, now: Store.now()) { d.core.store.deleteEnvelope(e.id) }
            }
        }
    }

    private func pendingCount(_ d: Device) -> Int {
        d.core.store.pendingRecipients(now: Store.now()).reduce(0) { $0 + d.core.store.mailboxCandidates(recipient: $1, now: Store.now()).count }
    }

    /// Alle Umschläge von [from] an das Gerät [to] öffnen und zustellen.
    @discardableResult
    private func deliver(_ from: Device, _ to: Device) async throws -> Int {
        let pending = from.core.store.mailboxCandidates(recipient: to.key, now: Store.now())
        for e in pending {
            let opened = try EnvelopeCrypto.open(to.keys, try Envelope.decode(e.data))
            XCTAssertEqual(opened.senderKey.hex, from.key)
            let arrival = EnvelopeArrival(envelopeId: e.id, via: .relay, fromSender: true, hops: 1, expiresAt: e.expiresAt, mailbox: false, ack: nil)
            try? await to.core.envelopeOpened(sender: from.key, payload: opened.payload, arrival: arrival)
            await from.core.envelopeDelivered(e)
            from.core.store.deleteEnvelope(e.id)
        }
        return pending.count
    }

    private func settle() async throws {
        let all = [main!, tablet!, anna!, bert!]
        for _ in 0..<12 {
            var moved = 0
            for a in all { for b in all where a.key != b.key { moved += try await deliver(a, b) } }
            if moved == 0 { return }
        }
        XCTFail("Zustellung kommt nicht zur Ruhe")
    }

    /// Nur Nachrichten (ohne Profil und Liste davor), ausgepackt aus „md“ bzw. „mdd“.
    private func messages(_ from: Device, to key: String) throws -> [Payload] {
        try payloads(from, to: key).filter { p in
            var inner = p
            if case .multiDevice(_, let i, _) = p { inner = try Payload.decode(i) }
            if case .device(.fromDevice(_, let i, _, _, _, _, _)) = p { inner = try Payload.decode(i) }
            if case .message = inner { return true }
            if case .device(.own(let o)) = inner, case .message = try Payload.decode(o.inner) { return true }
            return false
        }
    }

    private func payloads(_ from: Device, to key: String) throws -> [Payload] {
        try from.core.store.mailboxCandidates(recipient: key, now: Store.now()).map { e in
            try Payload.decode(EnvelopeCrypto.open(key == anna.key ? anna.keys : key == bert.key ? bert.keys : key == main.key ? main.keys : tablet.keys,
                                                   try Envelope.decode(e.data)).payload)
        }
    }

    // ---------------------------------------------------------------- Rolle

    func testSecondaryKnowsAccountAndDeviceApart() async throws {
        let primary = await main.core.isPrimary
        let secondary = await tablet.core.isPrimary
        XCTAssertTrue(primary)
        XCTAssertFalse(secondary)
        XCTAssertEqual(tablet.core.myKey, main.key)
        let device = await tablet.core.myDevice
        XCTAssertEqual(device, tablet.key)
        let primaryDevice = await tablet.core.primaryDevice()
        XCTAssertEqual(primaryDevice, main.key)
        let hello = await tablet.core.currentHello()
        XCTAssertEqual(hello.account?.hex, main.key, "ein Zweitgerät nennt sein Konto im Hello")
        // Kontaktkarte und Chats nennen das Konto.
        let card = await tablet.core.contactCard()
        XCTAssertEqual(card.key, main.key)
        // Signieren kann nur das Hauptgerät.
        let signed = await tablet.core.addOwnDevice(key: KeyPair.generate().publicKey, kind: 1, proof: Data(count: 64))
        XCTAssertNil(signed)
    }

    func testSecondaryIdentityIsStoredAndOpenedAsSecondary() async throws {
        let secrets = MemorySecretStore()
        let identities = IdentityStore(secrets: secrets)
        _ = try identities.create()
        try identities.saveSecondary(device: tablet.keys, account: main.keys.publicKey)
        XCTAssertNil(try identities.load(), "die frühere eigene Identität fällt weg")
        let m = try XCTUnwrap(try Messenger.open(secrets: secrets, configuration: MessengerConfiguration(databasePath: nil, nodes: [])))
        XCTAssertEqual(m.myKey, main.key)
        let device = await m.myDevice
        XCTAssertEqual(device, tablet.key)
        try identities.reset()
        XCTAssertNil(try identities.loadSecondary())
    }

    // ---------------------------------------------------------------- Senden

    func testSecondaryWritesModernContactInSenderHullWithList() async throws {
        let id = try await tablet.core.send(OutgoingMessage(text: "Hallo Anna vom Tablet"), to: anna.account)
        let toAnna = try messages(tablet, to: anna.key)
        XCTAssertEqual(toAnna.count, 1)
        guard case .device(.fromDevice(_, _, let senderVersion, let listBody, _, _, let features)) = toAnna.first else {
            return XCTFail("keine Absender-Hülle: \(toAnna)")
        }
        let version = await main.core.ownListVersion
        XCTAssertEqual(senderVersion, version)
        XCTAssertNotNil(listBody, "bis zur Bestätigung mit der eigenen Liste")
        XCTAssertNotEqual(features & Messenger.featureMultiDevice, 0)
        try await settle()
        // Bei Anna im Chat des Kontos, das Tablet gehört dazu.
        let got = try XCTUnwrap(anna.core.store.message(id, chat: main.account))
        XCTAssertFalse(got.outgoing)
        XCTAssertEqual(anna.core.store.deviceOwner(tablet.key), main.account)
        // Auf dem Hauptgerät als eigene Nachricht (Abgleich).
        XCTAssertEqual(main.core.store.message(id, chat: anna.account)?.outgoing, true)
        // Die Liste gilt bei Anna nun als bestätigt: die nächste Hülle trägt sie nicht mehr.
        _ = try await tablet.core.send(OutgoingMessage(text: "noch eine"), to: anna.account)
        let next = try messages(tablet, to: anna.key)
        guard case .device(.fromDevice(_, _, _, let again, _, _, _)) = next.first else { return XCTFail("keine Hülle") }
        XCTAssertNil(again)
    }

    func testSecondaryWritesOlderContactViaPrimary() async throws {
        let id = try await tablet.core.send(OutgoingMessage(text: "Hallo Bert"), to: bert.account)
        XCTAssertTrue(try payloads(tablet, to: bert.key).isEmpty, "nichts direkt an eine ältere Version")
        let toMain = try payloads(tablet, to: main.key)
        let relay = toMain.compactMap { p -> OwnPayload? in
            if case .device(.fromDevice(_, let inner, _, _, _, _, _)) = p, case .device(.own(let o)) = try? Payload.decode(inner), o.tag == id, !o.relay.isEmpty { return o }
            return nil
        }
        XCTAssertEqual(relay.first?.relay, [bert.account])
        XCTAssertEqual(relay.first?.tag, id)
        // „Wartet auf dein Hauptgerät“, bis es den Umschlag abgeholt hat – dann übergeben (✓).
        let sent = try XCTUnwrap(tablet.core.store.message(id, chat: bert.account))
        let waiting = await tablet.core.messageInfo(sent).waitingForPrimary
        XCTAssertEqual(waiting, [bert.account])
        try await deliver(tablet, main)
        let picked = try XCTUnwrap(tablet.core.store.message(id, chat: bert.account))
        let after = await tablet.core.messageInfo(picked)
        XCTAssertTrue(after.waitingForPrimary.isEmpty)
        XCTAssertGreaterThanOrEqual(picked.status, .sent)
        XCTAssertGreaterThan(after.entries.first?.receipt.sentAt ?? 0, 0)
        let onMain = await main.core.messageInfo(try XCTUnwrap(main.core.store.message(id, chat: bert.account)))
        XCTAssertTrue(onMain.waitingForPrimary.isEmpty, "nur auf einem Zweitgerät")
        try await settle()
        // Bert bekommt sie vom Konto, als wäre sie vom Hauptgerät.
        XCTAssertNotNil(bert.core.store.message(id, chat: main.account))
        // Das Hauptgerät meldet die Zustellung zurück: auch auf dem Tablet zugestellt.
        XCTAssertEqual(tablet.core.store.message(id, chat: bert.account)?.status, .delivered)
        XCTAssertEqual(main.core.store.message(id, chat: bert.account)?.outgoing, true)
    }

    // ---------------------------------------------------------------- Empfangen

    func testModernContactReachesBothDevices() async throws {
        // Anna lernt die Liste des Kontos (vom Tablet), dann schreibt sie dem Konto: ein Umschlag je Gerät.
        _ = try await tablet.core.send(OutgoingMessage(text: "Hi"), to: anna.account)
        try await settle()
        let id = try await anna.core.send(OutgoingMessage(text: "an alle deine Geräte"), to: main.account)
        let toMain = try messages(anna, to: main.key)
        let toTablet = try messages(anna, to: tablet.key)
        XCTAssertEqual(toMain.count, 1)
        XCTAssertEqual(toTablet.count, 1)
        try await settle()
        XCTAssertEqual(main.core.store.message(id, chat: anna.account)?.outgoing, false)
        XCTAssertEqual(tablet.core.store.message(id, chat: anna.account)?.outgoing, false)
    }

    func testOlderContactReachesSecondaryOverTheBridge() async throws {
        let id = try await bert.core.send(OutgoingMessage(text: "nur ans Konto"), to: main.account)
        XCTAssertEqual(try messages(bert, to: main.key).count, 1)
        try await settle()
        XCTAssertNotNil(main.core.store.message(id, chat: bert.account))
        let bridged = try XCTUnwrap(tablet.core.store.message(id, chat: bert.account), "Brücke vom Hauptgerät")
        XCTAssertFalse(bridged.outgoing)
        XCTAssertEqual(bridged.text, "nur ans Konto")
    }

    func testSecondaryDoesNotDecideJoinRequestsAtOnce() async throws {
        let g = try await main.core.createGroup(name: "Runde", members: [anna.account])
        try await settle()
        // Ein Zweitgerät wartet erst, ob ein anderes eigenes Gerät entscheidet (GroupSync.joinAction, SecondaryGroupsTests):
        // sofort geht nichts hinaus.
        let before = pendingCount(tablet)
        await tablet.core.onJoinRequest(bert.account, JoinRequest(groupId: g, secret: Data(count: 16), name: "Bert"), me: main.account)
        XCTAssertEqual(pendingCount(tablet), before)
    }

    // ---------------------------------------------------------------- Sammel-Ablage

    /// Wie in der App legt auch ein Zweitgerät Inhalte für mehrere in die Sammel-Ablage: der Blob einmal, der kleine Verweis in
    /// derselben Absender-Hülle wie der Umschlag. Was über das Hauptgerät geht (ältere Gegenüber), bleibt wie bisher.
    func testSecondaryUsesSharedContentInItsSenderHull() async throws {
        let payload = Payload.message(MessagePayload(id: "fan-1", sentAt: Store.now(), text: "an viele"))
        let id = try await tablet.core.sealRouted(payload, to: anna.account, messageId: "fan-1", ttlMs: Envelope.ttlMs, fan: true)
        let fans = await tablet.core.mailbox.fans
        let ref = try XCTUnwrap(fans.ref(id), "Verweis für Annas Gerät gemerkt")
        guard case .device(.fromDevice(_, let inner, _, _, _, _, _)) = try Payload.decode(ref.payload), case .shared = try Payload.decode(inner) else {
            return XCTFail("Verweis nicht in der Absender-Hülle")
        }
        // Anna holt den kleinen Umschlag samt Blob aus dem Postfach: die Nachricht gilt wie vom Konto, nur einmal.
        let box = await tablet.core.mailbox
        let sealed = await box.sealShared(ref, now: Store.now())
        let small = try XCTUnwrap(sealed)
        let blob = try XCTUnwrap(fans.content(ref.content)).blob.data
        // Ohne start(): Die Engine braucht ihren Delegierten, damit Umschläge aus dem „Postfach“ verarbeitet werden.
        await anna.core.engine.setDelegate(anna.core)
        let intake = await anna.core.engine.receiveFromMailbox(small, blob: blob)
        XCTAssertEqual(intake, .accepted)
        XCTAssertEqual(anna.core.store.message("fan-1", chat: main.account)?.text, "an viele")
        XCTAssertEqual(anna.core.store.deviceOwner(tablet.key), main.account)
        let relayed = try await tablet.core.sealRouted(payload, to: bert.account, messageId: "fan-2", ttlMs: Envelope.ttlMs, fan: true)
        XCTAssertNil(fans.ref(relayed), "über das Hauptgerät ohne Sammel-Ablage")
    }

    // ---------------------------------------------------------------- Abmelden

    func testSignOffRemovesTheDeviceOnThePrimary() async throws {
        // Ohne Verbindung keine Zustellquittung: „nicht erreichbar“ (die App zeigt den Hinweis und löscht trotzdem).
        let ok = await tablet.core.signOffSecondary(timeoutMs: 300)
        XCTAssertFalse(ok)
        try await settle()
        // Die neue Liste verteilt das Hauptgerät im Hintergrund.
        try await Task.sleep(nanoseconds: 300_000_000)
        try await settle()
        let listed = main.core.store.listedDevices(main.account).map(\.key)
        XCTAssertFalse(listed.contains(tablet.key))
        XCTAssertTrue(main.core.store.revokedDevices(main.account).contains(tablet.key))
        let removed = await tablet.core.removedFromAccount
        XCTAssertTrue(removed, "die neue Liste ohne das Tablet erreicht es noch – es setzt sich zurück")
        let primaryRemoved = await main.core.removedFromAccount
        XCTAssertFalse(primaryRemoved)
    }
}
